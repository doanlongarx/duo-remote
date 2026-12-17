import crypto from 'crypto';
import { Notification, shell } from 'electron';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { duoLogger } from './duoLogger';
import { APP_VERSION, GITHUB_REPO } from './updater';

export interface InstallerPushOffer {
  offerId: string;
  fromDeviceName: string;
  fromOs: 'windows' | 'android';
  fromIp: string;
  fromPort: number;
  targetOs: 'windows' | 'android';
  version: string;
  fileName: string;
  sizeBytes: number;
  downloadUrl: string;
  fallbackUrl: string;
  createdAt: number;
}

export interface LocalInstallerFile {
  filePath: string;
  fileName: string;
  sizeBytes: number;
  version: string;
}

export interface InstallerDownloadProgress {
  offerId: string;
  fileName: string;
  status: 'downloading' | 'launching' | 'done' | 'error' | 'declined';
  percent: number;
  receivedBytes: number;
  totalBytes: number;
  speedBps: number;
  savedPath?: string;
  error?: string;
}

/**
 * Resolves the newest local installer file (.apk for Android, .exe for Windows)
 * so DUO can push installers directly over high-speed LAN without needing internet.
 */
export function resolveLocalInstaller(targetOs: 'android' | 'windows'): LocalInstallerFile | null {
  const dirs = [
    path.resolve(__dirname, '..', 'release'),
    path.resolve(__dirname, '..', '..', 'windows-app', 'release'),
    path.join(process.resourcesPath || '', 'installers'),
    path.join(os.homedir(), 'Downloads', 'DUO'),
    path.join(os.homedir(), 'Downloads'),
    'd:\\Remote Desktop - Android\\windows-app\\release',
    'd:\\Remote Desktop - Android\\android-app\\app\\build\\outputs\\apk\\debug',
  ];

  const candidates: { full: string; name: string; mtime: number; size: number; prio: number }[] = [];

  for (const dir of dirs) {
    if (!dir || !fs.existsSync(dir)) continue;
    try {
      const files = fs.readdirSync(dir);
      for (const name of files) {
        const lower = name.toLowerCase();
        const isMatch =
          targetOs === 'android'
            ? lower.endsWith('.apk') && (lower.includes('duo') || lower === 'app-debug.apk')
            : lower.endsWith('.exe') &&
              lower.includes('duo') &&
              !lower.includes('uninstaller') &&
              (lower.includes('setup') || lower.includes('portable'));
        if (!isMatch) continue;
        const full = path.join(dir, name);
        const st = fs.statSync(full);
        if (!st.isFile() || st.size < 100_000) continue;
        // Prefer Setup .exe over Portable .exe, and named DUO-v*.apk over app-debug.apk
        let prio = 1;
        if (targetOs === 'windows' && lower.includes('setup')) prio = 3;
        else if (targetOs === 'android' && lower.startsWith('duo-v')) prio = 3;
        if (lower.includes(APP_VERSION.toLowerCase())) prio += 2;
        candidates.push({ full, name, mtime: st.mtimeMs, size: st.size, prio });
      }
    } catch {
      // ignore unreadable dirs
    }
  }

  if (candidates.length === 0) return null;
  candidates.sort((a, b) => b.prio - a.prio || b.mtime - a.mtime);
  const best = candidates[0];
  const verMatch = best.name.match(/(\d+\.\d+\.\d+)/);
  return {
    filePath: best.full,
    fileName:
      best.name === 'app-debug.apk' ? `DUO-v${APP_VERSION}.apk` : best.name,
    sizeBytes: best.size,
    version: verMatch?.[1] || APP_VERSION,
  };
}

export function buildInstallerOffer(opts: {
  fromIp: string;
  fromPort: number;
  targetOs: 'android' | 'windows';
}): InstallerPushOffer {
  const local = resolveLocalInstaller(opts.targetOs);
  const version = local?.version || APP_VERSION;
  const fileName =
    local?.fileName ||
    (opts.targetOs === 'android' ? `DUO-v${version}.apk` : `DUO-Setup-${version}.exe`);
  const fallbackUrl =
    opts.targetOs === 'android'
      ? `https://github.com/${GITHUB_REPO}/releases/download/v${version}/DUO-v${version}.apk`
      : `https://github.com/${GITHUB_REPO}/releases/download/v${version}/DUO-Setup-${version}.exe`;
  const downloadUrl = local
    ? `http://${opts.fromIp}:${opts.fromPort}/api/installer/download/${opts.targetOs}`
    : fallbackUrl;

  return {
    offerId: `inst_${crypto.randomBytes(4).toString('hex')}`,
    fromDeviceName: os.hostname(),
    fromOs: 'windows',
    fromIp: opts.fromIp,
    fromPort: opts.fromPort,
    targetOs: opts.targetOs,
    version,
    fileName,
    sizeBytes: local?.sizeBytes || 0,
    downloadUrl,
    fallbackUrl,
    createdAt: Date.now(),
  };
}

/**
 * Push an installer consent offer directly to a target device's HTTP API
 * (:19843 for Android Peer Hub, :19840 for Windows Hub).
 */
export async function postInstallerOfferHttp(
  targetIp: string,
  targetPort: number,
  offer: InstallerPushOffer
): Promise<{ delivered: boolean; error?: string }> {
  if (!targetIp || targetIp === '127.0.0.1' || targetIp === 'global-relay') {
    return { delivered: false, error: 'Invalid target IP' };
  }
  try {
    const res = await fetch(`http://${targetIp}:${targetPort}/api/installer/offer`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(offer),
      signal: AbortSignal.timeout(3500),
    });
    if (res.ok) {
      duoLogger.info('system', `Sent installer push offer (${offer.fileName}) to ${targetIp}:${targetPort}`, {
        offerId: offer.offerId,
        targetOs: offer.targetOs,
      });
      return { delivered: true };
    }
    return { delivered: false, error: `HTTP ${res.status}` };
  } catch (err) {
    return { delivered: false, error: err instanceof Error ? err.message : String(err) };
  }
}

export async function reportInstallerDecisionToSender(
  offer: InstallerPushOffer,
  accepted: boolean,
  status: 'accepted' | 'declined' | 'downloading' | 'done' | 'error',
  extra?: { percent?: number; error?: string }
): Promise<void> {
  if (!offer.fromIp || !offer.fromPort) return;
  try {
    await fetch(`http://${offer.fromIp}:${offer.fromPort}/api/installer/decision`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        offerId: offer.offerId,
        accepted,
        status,
        deviceName: os.hostname(),
        os: 'windows',
        percent: extra?.percent ?? (status === 'done' ? 100 : 0),
        error: extra?.error || '',
      }),
      signal: AbortSignal.timeout(4000),
    });
  } catch {
    // non-fatal
  }
}

export function showWindowsInstallerNotification(offer: InstallerPushOffer, onClick: () => void): void {
  try {
    if (!Notification.isSupported()) return;
    const sizeMb = offer.sizeBytes > 0 ? ` (${(offer.sizeBytes / 1048576).toFixed(1)} MB)` : '';
    const n = new Notification({
      title: `DUO · ${offer.fromDeviceName} muốn gửi bộ cài đặt`,
      body: `${offer.fileName}${sizeMb} — Bấm để đồng ý nhận file và cài đặt.`,
      silent: false,
    });
    n.on('click', onClick);
    n.show();
  } catch {
    // ignore if notification service unavailable
  }
}

/**
 * Called ONLY after the receiving Windows user explicitly accepts the installer push offer.
 * Downloads the .exe at max LAN speed (1 MB write buffer) and opens the installer.
 */
export async function acceptAndDownloadWindowsInstaller(
  offer: InstallerPushOffer,
  onProgress: (p: InstallerDownloadProgress) => void
): Promise<{ ok: boolean; savedPath?: string; error?: string }> {
  void reportInstallerDecisionToSender(offer, true, 'accepted');

  const downloadsDir = path.join(os.homedir(), 'Downloads', 'DUO');
  fs.mkdirSync(downloadsDir, { recursive: true });
  const safeName = (offer.fileName || `DUO-Setup-${offer.version}.exe`).replace(/[<>:"/\\|?*]+/g, '_');
  const destPath = path.join(downloadsDir, safeName);

  const urls = [offer.downloadUrl, offer.fallbackUrl].filter((u, idx, arr) => Boolean(u) && arr.indexOf(u) === idx);
  let lastErr = 'Download failed';

  for (const url of urls) {
    try {
      const res = await fetch(url, { redirect: 'follow', signal: AbortSignal.timeout(120_000) });
      if (!res.ok || !res.body) {
        lastErr = `HTTP ${res.status}`;
        continue;
      }
      const totalBytes = Number(res.headers.get('content-length') || offer.sizeBytes || 0);
      const out = fs.createWriteStream(destPath, { highWaterMark: 1024 * 1024 });
      const reader = res.body.getReader();
      let receivedBytes = 0;
      const startTs = Date.now();
      let lastEmit = 0;

      onProgress({
        offerId: offer.offerId,
        fileName: safeName,
        status: 'downloading',
        percent: 0,
        receivedBytes: 0,
        totalBytes,
        speedBps: 0,
      });

      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          out.write(Buffer.from(value));
          receivedBytes += value.byteLength;
          const now = Date.now();
          if (now - lastEmit > 120) {
            lastEmit = now;
            const elapsed = Math.max(0.05, (now - startTs) / 1000);
            const speedBps = Math.round(receivedBytes / elapsed);
            const pct = totalBytes > 0 ? Math.min(99, Math.round((receivedBytes * 100) / totalBytes)) : 0;
            onProgress({
              offerId: offer.offerId,
              fileName: safeName,
              status: 'downloading',
              percent: pct,
              receivedBytes,
              totalBytes,
              speedBps,
            });
          }
        }
      }

      await new Promise<void>((resolve, reject) => {
        out.end(() => resolve());
        out.on('error', reject);
      });

      const elapsed = Math.max(0.05, (Date.now() - startTs) / 1000);
      const speedBps = Math.round(receivedBytes / elapsed);
      duoLogger.info(
        'files',
        `Downloaded pushed installer ${safeName} (${(receivedBytes / 1048576).toFixed(1)} MB @ ${(speedBps / 1048576).toFixed(1)} MB/s)`
      );

      onProgress({
        offerId: offer.offerId,
        fileName: safeName,
        status: 'launching',
        percent: 100,
        receivedBytes,
        totalBytes: totalBytes || receivedBytes,
        speedBps,
        savedPath: destPath,
      });

      const openErr = await shell.openPath(destPath);
      if (openErr) {
        shell.showItemInFolder(destPath);
      }

      void reportInstallerDecisionToSender(offer, true, 'done', { percent: 100 });
      onProgress({
        offerId: offer.offerId,
        fileName: safeName,
        status: 'done',
        percent: 100,
        receivedBytes,
        totalBytes: totalBytes || receivedBytes,
        speedBps,
        savedPath: destPath,
      });
      return { ok: true, savedPath: destPath };
    } catch (err) {
      lastErr = err instanceof Error ? err.message : String(err);
    }
  }

  duoLogger.error('files', `Failed to download pushed installer ${safeName}: ${lastErr}`);
  void reportInstallerDecisionToSender(offer, true, 'error', { error: lastErr });
  onProgress({
    offerId: offer.offerId,
    fileName: safeName,
    status: 'error',
    percent: 0,
    receivedBytes: 0,
    totalBytes: offer.sizeBytes || 0,
    speedBps: 0,
    error: lastErr,
  });
  return { ok: false, error: lastErr };
}
