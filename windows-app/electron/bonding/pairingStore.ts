import crypto from 'crypto';
import fs from 'fs';
import os from 'os';
import path from 'path';
import QRCode from 'qrcode';

export const DEFAULT_BONDING_PORT = 19846;

export interface BondingPairedPeer {
  peerId: string;
  deviceName: string;
  os: 'android' | 'windows';
  secretHex: string;
  pairedAtMs: number;
  method: 'host_consent' | 'qr_fallback';
}

export interface BondingPairPrompt {
  requestId: string;
  peerId: string;
  deviceName: string;
  os: 'android' | 'windows';
  remoteIp: string;
  requestedAtMs: number;
}

export interface BondingPairQrSnapshot {
  uri: string;
  qrDataUrl: string;
  tokenId: string;
  hostIp: string;
  bondingPort: number;
  expiresAt: number;
}

interface PendingConsentEntry {
  prompt: BondingPairPrompt;
  timer: NodeJS.Timeout;
  resolve: (result: { approved: boolean; secretHex?: string; bondingPort?: number; error?: string }) => void;
}

interface PendingQrEntry {
  tokenId: string;
  secretHex: string;
  expiresAt: number;
}

/**
 * Persists DUO Adaptive Bonding 256-bit pairingSecrets (`bonding-trust.json`)
 * and orchestrates 1-tap Host Consent ("Cho phép ghép mạng") + short-lived QR fallback.
 * Strictly isolated from legacy DuoNetMesh, Wintun, and OS routing tables.
 */
export class BondingPairingStore {
  private filePath: string;
  private peers = new Map<string, BondingPairedPeer>();
  private pendingConsents = new Map<string, PendingConsentEntry>();
  private pendingQrs = new Map<string, PendingQrEntry>();
  private onPromptChanged?: (prompt: BondingPairPrompt | null) => void;
  private onPeerApproved?: (peer: BondingPairedPeer) => void;

  constructor(
    dataDir: string,
    onPromptChanged?: (prompt: BondingPairPrompt | null) => void,
    onPeerApproved?: (peer: BondingPairedPeer) => void
  ) {
    fs.mkdirSync(dataDir, { recursive: true });
    this.filePath = path.join(dataDir, 'bonding-trust.json');
    this.onPromptChanged = onPromptChanged;
    this.onPeerApproved = onPeerApproved;
    this.load();
  }

  public setOnPeerApproved(cb: (peer: BondingPairedPeer) => void): void {
    this.onPeerApproved = cb;
  }

  public listPeersWithSecrets(): BondingPairedPeer[] {
    return Array.from(this.peers.values());
  }

  public getTrustFilePath(): string {
    return this.filePath;
  }

  public listPeersRedacted(): Array<Omit<BondingPairedPeer, 'secretHex'>> {
    return Array.from(this.peers.values()).map(({ secretHex: _redacted, ...rest }) => rest);
  }

  public getSecretHex(peerId: string): string | null {
    return this.peers.get(peerId)?.secretHex || null;
  }

  public getActivePrompt(): BondingPairPrompt | null {
    const first = this.pendingConsents.values().next().value as PendingConsentEntry | undefined;
    return first ? first.prompt : null;
  }

  public approvePeer(opts: {
    peerId: string;
    deviceName: string;
    os: 'android' | 'windows';
    method: 'host_consent' | 'qr_fallback';
    existingSecretHex?: string;
  }): BondingPairedPeer {
    const secretHex =
      opts.existingSecretHex && /^[0-9a-fA-F]{64}$/.test(opts.existingSecretHex)
        ? opts.existingSecretHex.toLowerCase()
        : crypto.randomBytes(32).toString('hex');
    const rec: BondingPairedPeer = {
      peerId: opts.peerId,
      deviceName: opts.deviceName || opts.peerId,
      os: opts.os || 'android',
      secretHex,
      pairedAtMs: Date.now(),
      method: opts.method,
    };
    this.peers.set(rec.peerId, rec);
    this.save();
    this.onPeerApproved?.(rec);
    return rec;
  }

  public revokePeer(peerId: string): boolean {
    const existed = this.peers.delete(peerId);
    if (existed) this.save();
    return existed;
  }

  /**
   * Called when a discovered Worker requests 1-tap bonding pairing on Host.
   * Waits up to 45s for the user to tap "Cho phép ghép mạng" or "Từ chối" on Host UI.
   */
  public requestHostConsent(info: {
    peerId: string;
    deviceName: string;
    os: 'android' | 'windows';
    remoteIp: string;
  }): Promise<{ approved: boolean; secretHex?: string; bondingPort?: number; error?: string }> {
    const existing = this.peers.get(info.peerId);
    if (existing) {
      return Promise.resolve({
        approved: true,
        secretHex: existing.secretHex,
        bondingPort: DEFAULT_BONDING_PORT,
      });
    }

    const requestId = crypto.randomBytes(8).toString('hex');
    const prompt: BondingPairPrompt = {
      requestId,
      peerId: info.peerId,
      deviceName: info.deviceName || info.peerId,
      os: info.os || 'android',
      remoteIp: info.remoteIp,
      requestedAtMs: Date.now(),
    };

    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        if (this.pendingConsents.delete(requestId)) {
          this.onPromptChanged?.(this.getActivePrompt());
          resolve({ approved: false, error: 'Hết thời gian chờ xác nhận trên Host (45s)' });
        }
      }, 45_000);

      this.pendingConsents.set(requestId, { prompt, timer, resolve });
      this.onPromptChanged?.(this.getActivePrompt());
    });
  }

  public resolveConsent(requestId: string, approved: boolean): { ok: boolean; peer?: Omit<BondingPairedPeer, 'secretHex'> } {
    const entry = this.pendingConsents.get(requestId);
    if (!entry) return { ok: false };
    clearTimeout(entry.timer);
    this.pendingConsents.delete(requestId);
    this.onPromptChanged?.(this.getActivePrompt());

    if (!approved) {
      entry.resolve({ approved: false, error: 'Host đã từ chối yêu cầu ghép mạng' });
      return { ok: true };
    }
    const rec = this.approvePeer({
      peerId: entry.prompt.peerId,
      deviceName: entry.prompt.deviceName,
      os: entry.prompt.os,
      method: 'host_consent',
    });
    entry.resolve({
      approved: true,
      secretHex: rec.secretHex,
      bondingPort: DEFAULT_BONDING_PORT,
    });
    const { secretHex: _redacted, ...pub } = rec;
    return { ok: true, peer: pub };
  }

  public async createQrFallback(hostIp: string, hostId: string, ttlSec = 180): Promise<BondingPairQrSnapshot> {
    this.pruneExpiredQrs();
    const secretBytes = crypto.randomBytes(32);
    const secretHex = secretBytes.toString('hex');
    const tokenId = crypto.randomBytes(8).toString('hex');
    const expiresAt = Math.floor(Date.now() / 1000) + Math.max(30, ttlSec);

    const secretB64Url = secretBytes
      .toString('base64')
      .replace(/\+/g, '-')
      .replace(/\//g, '_')
      .replace(/=+$/g, '');

    const params = new URLSearchParams({
      host: hostIp,
      port: String(DEFAULT_BONDING_PORT),
      id: hostId,
      name: os.hostname(),
      t: tokenId,
      s: secretB64Url,
      exp: String(expiresAt),
    });
    const uri = `duo-pair://v1?${params.toString()}`;
    const qrDataUrl = await QRCode.toDataURL(uri, { width: 220, margin: 1 }).catch(() => '');

    this.pendingQrs.set(tokenId, { tokenId, secretHex, expiresAt });
    return {
      uri,
      qrDataUrl,
      tokenId,
      hostIp,
      bondingPort: DEFAULT_BONDING_PORT,
      expiresAt,
    };
  }

  public redeemQr(tokenId: string, peerId: string, deviceName: string, osName: 'android' | 'windows'): {
    ok: boolean;
    secretHex?: string;
    bondingPort?: number;
    error?: string;
  } {
    this.pruneExpiredQrs();
    const qr = this.pendingQrs.get(tokenId);
    if (!qr || Math.floor(Date.now() / 1000) > qr.expiresAt) {
      return { ok: false, error: 'Mã QR không hợp lệ hoặc đã hết hạn' };
    }
    this.pendingQrs.delete(tokenId);
    const rec = this.approvePeer({
      peerId,
      deviceName,
      os: osName,
      method: 'qr_fallback',
      existingSecretHex: qr.secretHex,
    });
    return { ok: true, secretHex: rec.secretHex, bondingPort: DEFAULT_BONDING_PORT };
  }

  private pruneExpiredQrs(): void {
    const now = Math.floor(Date.now() / 1000);
    for (const [k, v] of this.pendingQrs.entries()) {
      if (now > v.expiresAt) this.pendingQrs.delete(k);
    }
  }

  private load(): void {
    try {
      if (!fs.existsSync(this.filePath)) return;
      const parsed = JSON.parse(fs.readFileSync(this.filePath, 'utf8')) as { peers?: BondingPairedPeer[] };
      for (const p of parsed.peers || []) {
        if (p.peerId && p.secretHex) this.peers.set(p.peerId, p);
      }
    } catch {
      // ignore corrupted file
    }
  }

  private save(): void {
    try {
      const payload = JSON.stringify({ version: 1, peers: Array.from(this.peers.values()) }, null, 2);
      const tmp = `${this.filePath}.tmp`;
      fs.writeFileSync(tmp, payload, { mode: 0o600 });
      fs.renameSync(tmp, this.filePath);
    } catch {
      // ignore write error
    }
  }
}
