import { ChildProcessWithoutNullStreams, spawn } from 'child_process';
import crypto from 'crypto';
import fs from 'fs';
import https from 'https';
import os from 'os';
import path from 'path';
import { WebSocket } from 'ws';
import { duoLogger } from './duoLogger';
import { getScreenBounds } from './win32Input';

export interface InternetRemoteStatus {
  enabled: boolean;
  ready: boolean;
  state: 'disabled' | 'downloading' | 'connecting' | 'ready' | 'error';
  deviceId: string;
  formattedDeviceId: string;
  password: string;
  keepAwake: boolean;
  tunnelUrl: string;
  irohAddr?: string;
  brokersConnected: number;
  statusMessage: string;
  lastError?: string;
}

export interface DirectHostEndpoint {
  host: string;
  port: number;
  kind: 'vpn' | 'lan';
}

export interface RdpBeaconInfo {
  enabled: boolean;
  port: number;
  username: string;
  directHosts: DirectHostEndpoint[];
}

export interface InternetResolveResult {
  ok: boolean;
  url?: string;
  irohAddr?: string;
  token?: string;
  deviceName?: string;
  os?: 'windows' | 'android';
  screenWidth?: number;
  screenHeight?: number;
  rdpEnabled?: boolean;
  rdpPort?: number;
  rdpUser?: string;
  directHosts?: DirectHostEndpoint[];
  errorCode?: 'wrong_password' | 'offline' | 'invalid_input' | 'network';
  error?: string;
}

const MQTT_BROKERS = [
  'wss://broker.emqx.io:8084/mqtt',
  'wss://broker.hivemq.com:8884/mqtt',
];

const CLOUDFLARED_WIN_URL =
  'https://github.com/cloudflare/cloudflared/releases/latest/download/cloudflared-windows-amd64.exe';

export function normalizeDeviceIdDigits(raw: string): string {
  return String(raw || '').replace(/[^0-9]/g, '');
}

export function formatDeviceIdSpaced(raw: string): string {
  const d = normalizeDeviceIdDigits(raw);
  if (d.length === 9) return `${d.slice(0, 3)} ${d.slice(3, 6)} ${d.slice(6, 9)}`;
  return raw.trim();
}

export function generateRemotePassword(length = 10): string {
  const alphabet = 'abcdefghjkmnpqrstuvwxyz23456789';
  let out = '';
  for (let i = 0; i < length; i++) {
    out += alphabet[crypto.randomInt(0, alphabet.length)];
  }
  return out;
}

export function computeRendezvousTopicHash(deviceId: string): string {
  const clean = normalizeDeviceIdDigits(deviceId);
  return crypto.createHash('sha256').update(`duo-inet-topic-v1:${clean}`).digest('hex').slice(0, 32);
}

export function deriveEncryptionKey(deviceId: string, password: string): Buffer {
  const clean = normalizeDeviceIdDigits(deviceId);
  return crypto.createHash('sha256').update(`duo-inet-key-v1:${clean}:${password.trim()}`).digest();
}

export function encryptBeaconPayload(
  deviceId: string,
  password: string,
  payload: Record<string, unknown>
): string {
  const key = deriveEncryptionKey(deviceId, password);
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const plaintext = Buffer.from(JSON.stringify(payload), 'utf8');
  const ct = Buffer.concat([cipher.update(plaintext), cipher.final()]);
  const tag = cipher.getAuthTag();
  return JSON.stringify({
    v: 1,
    iv: iv.toString('base64'),
    ct: ct.toString('base64'),
    tag: tag.toString('base64'),
    ts: Date.now(),
  });
}

export function decryptBeaconPayload(
  deviceId: string,
  password: string,
  envelopeText: string
): { ok: true; data: Record<string, unknown> } | { ok: false; reason: 'wrong_password' | 'invalid' } {
  try {
    const env = JSON.parse(envelopeText) as {
      v?: number;
      iv?: string;
      ct?: string;
      tag?: string;
    };
    if (!env || env.v !== 1 || !env.iv || !env.ct || !env.tag) {
      return { ok: false, reason: 'invalid' };
    }
    const key = deriveEncryptionKey(deviceId, password);
    const iv = Buffer.from(env.iv, 'base64');
    const ct = Buffer.from(env.ct, 'base64');
    const tag = Buffer.from(env.tag, 'base64');
    const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
    decipher.setAuthTag(tag);
    const pt = Buffer.concat([decipher.update(ct), decipher.final()]).toString('utf8');
    const data = JSON.parse(pt) as Record<string, unknown>;
    return { ok: true, data };
  } catch {
    return { ok: false, reason: 'wrong_password' };
  }
}

// ===== Minimal Zero-Dependency MQTT 3.1.1 over WebSocket Codec =====

function encodeRemainingLength(len: number): Buffer {
  const bytes: number[] = [];
  let x = len;
  do {
    let digit = x % 128;
    x = Math.floor(x / 128);
    if (x > 0) digit |= 0x80;
    bytes.push(digit);
  } while (x > 0);
  return Buffer.from(bytes);
}

function encodeMqttUtf8(str: string): Buffer {
  const buf = Buffer.from(str, 'utf8');
  const out = Buffer.allocUnsafe(2 + buf.length);
  out.writeUInt16BE(buf.length, 0);
  buf.copy(out, 2);
  return out;
}

function buildMqttConnect(clientId: string, keepAliveSec = 45): Buffer {
  const varHeader = Buffer.concat([
    encodeMqttUtf8('MQTT'),
    Buffer.from([0x04, 0x02]), // Protocol Level 4 (3.1.1), CleanSession = 1
    Buffer.from([(keepAliveSec >> 8) & 0xff, keepAliveSec & 0xff]),
  ]);
  const payload = encodeMqttUtf8(clientId);
  const body = Buffer.concat([varHeader, payload]);
  return Buffer.concat([Buffer.from([0x10]), encodeRemainingLength(body.length), body]);
}

function buildMqttSubscribe(packetId: number, topic: string): Buffer {
  const body = Buffer.concat([
    Buffer.from([(packetId >> 8) & 0xff, packetId & 0xff]),
    encodeMqttUtf8(topic),
    Buffer.from([0x00]), // QoS 0
  ]);
  return Buffer.concat([Buffer.from([0x82]), encodeRemainingLength(body.length), body]);
}

function buildMqttPublish(topic: string, payload: Buffer | string, retain = false): Buffer {
  const payloadBuf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, 'utf8');
  const body = Buffer.concat([encodeMqttUtf8(topic), payloadBuf]);
  const headerByte = retain ? 0x31 : 0x30; // QoS 0, optional retain bit
  return Buffer.concat([Buffer.from([headerByte]), encodeRemainingLength(body.length), body]);
}

function buildMqttPingreq(): Buffer {
  return Buffer.from([0xc0, 0x00]);
}

interface ParsedMqttPacket {
  type: number;
  topic?: string;
  payload?: Buffer;
}

function parseMqttPackets(buf: Buffer): { packets: ParsedMqttPacket[]; rest: Buffer } {
  const packets: ParsedMqttPacket[] = [];
  let off = 0;
  while (off + 2 <= buf.length) {
    const header = buf[off];
    const type = (header >> 4) & 0x0f;
    let mul = 1;
    let remLen = 0;
    let pos = off + 1;
    let completeLen = false;
    while (pos < buf.length && pos < off + 5) {
      const b = buf[pos++];
      remLen += (b & 0x7f) * mul;
      if ((b & 0x80) === 0) {
        completeLen = true;
        break;
      }
      mul *= 128;
    }
    if (!completeLen) break;
    const total = pos - off + remLen;
    if (off + total > buf.length) break;

    if (type === 3) {
      // PUBLISH
      const qos = (header >> 1) & 0x03;
      if (pos + 2 <= off + total) {
        const tLen = buf.readUInt16BE(pos);
        const tStart = pos + 2;
        const tEnd = tStart + tLen;
        if (tEnd <= off + total) {
          const topic = buf.subarray(tStart, tEnd).toString('utf8');
          const pStart = qos > 0 ? tEnd + 2 : tEnd;
          const payload = buf.subarray(pStart, off + total);
          packets.push({ type, topic, payload });
        }
      }
    } else {
      packets.push({ type });
    }
    off += total;
  }
  return { packets, rest: off > 0 ? buf.subarray(off) : buf };
}

/**
 * Resolves a remote DUO Host's live Cloudflare Quick Tunnel URL + access token
 * using ONLY the 9-digit Device ID + Password over zero-config encrypted MQTT rendezvous!
 */
export async function resolveInternetRemotePeer(
  rawDeviceId: string,
  rawPassword: string,
  timeoutMs = 7500
): Promise<InternetResolveResult> {
  const cleanId = normalizeDeviceIdDigits(rawDeviceId);
  const password = String(rawPassword || '').trim();
  if (cleanId.length < 6 || !password) {
    return {
      ok: false,
      errorCode: 'invalid_input',
      error: 'Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu.',
    };
  }

  const hash = computeRendezvousTopicHash(cleanId);
  const infoTopic = `duo/r/v1/${hash}/info`;
  const reqTopic = `duo/r/v1/${hash}/req`;

  return new Promise<InternetResolveResult>((resolve) => {
    let settled = false;
    let sawWrongPassword = false;
    let anyBrokerOpened = false;
    const sockets: WebSocket[] = [];
    let wrongPassGraceTimer: NodeJS.Timeout | null = null;

    const finish = (res: InternetResolveResult) => {
      if (settled) return;
      settled = true;
      clearTimeout(overallTimer);
      if (wrongPassGraceTimer) clearTimeout(wrongPassGraceTimer);
      for (const s of sockets) {
        try { s.close(); } catch { /* ignore */ }
      }
      resolve(res);
    };

    const overallTimer = setTimeout(() => {
      if (sawWrongPassword) {
        finish({
          ok: false,
          errorCode: 'wrong_password',
          error: 'Sai mật khẩu máy đích. Vui lòng kiểm tra lại mật khẩu!',
        });
      } else if (!anyBrokerOpened) {
        finish({
          ok: false,
          errorCode: 'network',
          error: 'Không thể kết nối mạng Internet. Vui lòng kiểm tra kết nối mạng.',
        });
      } else {
        finish({
          ok: false,
          errorCode: 'offline',
          error: 'Máy đích chưa bật "Cho phép điều khiển máy này" hoặc đang ngoại tuyến.',
        });
      }
    }, timeoutMs);

    for (const brokerUrl of MQTT_BROKERS) {
      try {
        const ws = new WebSocket(brokerUrl, 'mqtt', {
          perMessageDeflate: false,
          handshakeTimeout: 5000,
        });
        sockets.push(ws);
        let rxBuf = Buffer.alloc(0);

        ws.on('open', () => {
          anyBrokerOpened = true;
          const cid = `duo-c-${crypto.randomBytes(6).toString('hex')}`;
          ws.send(buildMqttConnect(cid, 30));
        });

        ws.on('message', (data) => {
          if (settled) return;
          const chunk = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
          rxBuf = Buffer.concat([rxBuf, chunk]);
          const parsed = parseMqttPackets(rxBuf);
          rxBuf = Buffer.from(parsed.rest);

          for (const pkt of parsed.packets) {
            if (pkt.type === 2) {
              // CONNACK -> subscribe to /info and nudge /req so host publishes fresh beacon immediately
              ws.send(buildMqttSubscribe(1, infoTopic));
              setTimeout(() => {
                if (!settled && ws.readyState === WebSocket.OPEN) {
                  ws.send(buildMqttPublish(reqTopic, JSON.stringify({ t: Date.now() }), false));
                }
              }, 120);
            } else if (pkt.type === 3 && pkt.topic === infoTopic && pkt.payload && pkt.payload.length > 0) {
              const text = pkt.payload.toString('utf8');
              const dec = decryptBeaconPayload(cleanId, password, text);
              if (dec.ok) {
                const d = dec.data;
                const url = String(d.url || '').trim();
                const irohAddr = String(d.irohAddr || '').trim();
                const token = String(d.token || '').trim();
                const ts = Number(d.ts || 0);
                // Accept beacon when either Iroh P2P QUIC addr OR Cloudflare HTTPS tunnel is present
                if ((url.startsWith('https://') || irohAddr.length > 20) && token.length >= 16 && (!ts || Date.now() - ts < 24 * 3600_000)) {
                  const rawDirect = Array.isArray(d.directHosts) ? d.directHosts : [];
                  const directHosts: DirectHostEndpoint[] = rawDirect
                    .filter((x): x is Record<string, unknown> => Boolean(x && typeof x === 'object'))
                    .map((x) => ({
                      host: String(x.host || '').trim(),
                      port: Number(x.port || 3389),
                      kind: (x.kind === 'vpn' ? 'vpn' : 'lan') as 'vpn' | 'lan',
                    }))
                    .filter((x) => x.host.length > 0 && x.port > 0);
                  finish({
                    ok: true,
                    url,
                    irohAddr: irohAddr || undefined,
                    token,
                    deviceName: String(d.deviceName || 'Windows PC'),
                    os: d.os === 'android' ? 'android' : 'windows',
                    screenWidth: Number(d.screenWidth || 1920),
                    screenHeight: Number(d.screenHeight || 1080),
                    rdpEnabled: typeof d.rdpEnabled === 'boolean' ? d.rdpEnabled : undefined,
                    rdpPort: typeof d.rdpPort === 'number' ? d.rdpPort : 3389,
                    rdpUser: typeof d.rdpUser === 'string' ? d.rdpUser : '',
                    directHosts,
                  });
                  return;
                }
              } else if (dec.reason === 'wrong_password') {
                sawWrongPassword = true;
                // Wait briefly in case a newer beacon arrives from /req (e.g. host just rotated password), then report wrong password cleanly!
                if (!wrongPassGraceTimer) {
                  wrongPassGraceTimer = setTimeout(() => {
                    finish({
                      ok: false,
                      errorCode: 'wrong_password',
                      error: 'Sai mật khẩu máy đích. Vui lòng kiểm tra lại mật khẩu!',
                    });
                  }, 1500);
                }
              }
            }
          }
        });

        ws.on('error', () => {
          // other broker handles redundancy
        });
      } catch {
        // ignore
      }
    }
  });
}

interface BrokerLink {
  url: string;
  ws: WebSocket | null;
  connected: boolean;
  pingTimer: NodeJS.Timeout | null;
  reconnectTimer: NodeJS.Timeout | null;
}

/**
 * Zero-Config Internet Remote Host Engine for Windows DUO:
 * - Auto-provisions `cloudflared.exe` (downloads once into `%APPDATA%/duo-windows/bin/`).
 * - Opens a free TLS Cloudflare Quick Tunnel (`--protocol http2`) to local DUO Hub (:19840).
 * - Publishes AES-256-GCM encrypted `{ url, token }` to redundant public MQTT-over-WSS rendezvous brokers
 *   using only the 9-digit Device ID + Password (ZERO VPS, ZERO account, ZERO router port-forwarding!).
 * - Protects all tunneled traffic with a rotating cryptographic `accessToken` enforced by `DuoHubServer`.
 */
export class DuoInternetRemoteManager {
  private dataDir: string;
  private hubPort: number;
  private deviceId: string;
  private password: string;
  private enabled: boolean;
  private keepAwake: boolean;

  private state: InternetRemoteStatus['state'] = 'disabled';
  private statusMessage = 'Đã tắt điều khiển từ xa qua Internet';
  private lastError: string | undefined;
  private tunnelUrl = '';
  private irohAddr = '';
  private accessToken = crypto.randomBytes(24).toString('hex');

  private tunnelProc: ChildProcessWithoutNullStreams | null = null;
  private irohProc: ChildProcessWithoutNullStreams | null = null;
  private irohDialProc: ChildProcessWithoutNullStreams | null = null;
  private irohRestartTimer: NodeJS.Timeout | null = null;
  private irohStdoutBuf = '';
  private tunnelRestartTimer: NodeJS.Timeout | null = null;
  private tunnelExitStreak = 0;
  private tunnelWatchdogTimer: NodeJS.Timeout | null = null;
  private tunnelHealthFailCount = 0;
  private lastNetworkSig = '';
  private republishTimer: NodeJS.Timeout | null = null;
  private brokers: BrokerLink[] = [];
  private downloading = false;
  private disposed = false;
  private rdpInfo: RdpBeaconInfo = {
    enabled: false,
    port: 3389,
    username: '',
    directHosts: [],
  };

  private onStatusChanged?: (status: InternetRemoteStatus) => void;
  private onAccessGateChanged?: (enabled: boolean, token: string, kickActive: boolean) => void;

  constructor(opts: {
    dataDir: string;
    hubPort: number;
    deviceId: string;
    password: string;
    enabled: boolean;
    keepAwake: boolean;
    onStatusChanged?: (status: InternetRemoteStatus) => void;
    onAccessGateChanged?: (enabled: boolean, token: string, kickActive: boolean) => void;
  }) {
    this.dataDir = opts.dataDir;
    this.hubPort = opts.hubPort;
    this.deviceId = opts.deviceId;
    this.password = opts.password;
    this.enabled = opts.enabled;
    this.keepAwake = opts.keepAwake;
    this.onStatusChanged = opts.onStatusChanged;
    this.onAccessGateChanged = opts.onAccessGateChanged;
  }

  public getAccessToken(): string {
    return this.enabled ? this.accessToken : '';
  }

  public getRdpBeaconInfo(): RdpBeaconInfo {
    return this.rdpInfo;
  }

  public getIrohAddr(): string {
    return this.enabled ? this.irohAddr : '';
  }

  public getStatus(): InternetRemoteStatus {
    const brokersConnected = this.brokers.filter((b) => b.connected).length;
    const ready = this.enabled && Boolean(this.irohAddr || this.tunnelUrl) && brokersConnected > 0;
    return {
      enabled: this.enabled,
      ready,
      state: ready ? 'ready' : this.state,
      deviceId: this.deviceId,
      formattedDeviceId: formatDeviceIdSpaced(this.deviceId),
      password: this.password,
      keepAwake: this.keepAwake,
      tunnelUrl: this.tunnelUrl,
      irohAddr: this.irohAddr || undefined,
      brokersConnected,
      statusMessage: ready
        ? this.irohAddr
          ? 'Sẵn sàng nhận kết nối (Iroh P2P QUIC + 4G)'
          : 'Sẵn sàng nhận kết nối'
        : this.statusMessage,
      lastError: this.lastError,
    };
  }

  public start(): void {
    this.disposed = false;
    if (this.enabled) {
      this.onAccessGateChanged?.(true, this.accessToken, false);
      void this.bringOnline();
    } else {
      this.onAccessGateChanged?.(false, '', false);
      this.emitStatus();
    }
  }

  public setEnabled(enabled: boolean): InternetRemoteStatus {
    if (this.enabled === enabled) return this.getStatus();
    this.enabled = enabled;
    if (enabled) {
      this.accessToken = crypto.randomBytes(24).toString('hex');
      this.onAccessGateChanged?.(true, this.accessToken, false);
      void this.bringOnline();
    } else {
      this.clearRetainedBeacons();
      this.onAccessGateChanged?.(false, '', true);
      this.stopTunnelAndBrokers();
      this.state = 'disabled';
      this.lastError = undefined;
      this.statusMessage = 'Đã tắt cho phép điều khiển máy này';
      this.emitStatus();
    }
    return this.getStatus();
  }

  public setKeepAwakeState(keepAwake: boolean): InternetRemoteStatus {
    this.keepAwake = keepAwake;
    this.emitStatus();
    return this.getStatus();
  }

  public setRdpBeaconInfo(info: RdpBeaconInfo): void {
    this.rdpInfo = info;
    if (this.irohProc && info.port > 0) {
      try {
        this.irohProc.stdin.write(`SET_RDP_PORT ${info.port}\n`);
      } catch {
        // ignore
      }
    }
    if (this.enabled && (this.irohAddr || this.tunnelUrl)) {
      this.publishBeaconToAll();
    }
  }

  public rotatePassword(newPassword?: string): InternetRemoteStatus {
    this.password = (newPassword || generateRemotePassword(10)).trim();
    this.accessToken = crypto.randomBytes(24).toString('hex');
    if (this.irohProc) {
      try {
        this.irohProc.stdin.write(`SET_TOKEN ${this.accessToken}\n`);
      } catch {
        // ignore
      }
    }
    if (this.enabled) {
      // Kick any previously authenticated Internet clients since password changed!
      this.onAccessGateChanged?.(true, this.accessToken, true);
      this.publishBeaconToAll();
    }
    this.emitStatus();
    return this.getStatus();
  }

  public stop(): void {
    this.disposed = true;
    this.clearRetainedBeacons();
    this.onAccessGateChanged?.(false, '', false);
    this.stopTunnelAndBrokers();
  }

  private emitStatus(): void {
    this.onStatusChanged?.(this.getStatus());
  }

  private getCloudflaredBinaryPath(): string {
    return path.join(this.dataDir, 'bin', process.platform === 'win32' ? 'cloudflared.exe' : 'cloudflared');
  }

  private findExistingCloudflared(): string | null {
    const localBin = this.getCloudflaredBinaryPath();
    if (fs.existsSync(localBin) && fs.statSync(localBin).size > 5 * 1024 * 1024) {
      return localBin;
    }
    const candidates = [
      path.join(process.resourcesPath || '', 'bin', 'cloudflared.exe'),
      'C:\\Program Files\\cloudflared\\cloudflared.exe',
      'C:\\Program Files (x86)\\cloudflared\\cloudflared.exe',
    ];
    for (const c of candidates) {
      if (c && fs.existsSync(c)) return c;
    }
    return null;
  }

  private async ensureCloudflaredBinary(): Promise<string | null> {
    const existing = this.findExistingCloudflared();
    if (existing) return existing;
    if (this.downloading) return null;
    this.downloading = true;
    this.state = 'downloading';
    this.statusMessage = 'Đang tải thành phần kết nối 4G/Internet (chỉ 1 lần)...';
    this.lastError = undefined;
    this.emitStatus();

    const dest = this.getCloudflaredBinaryPath();
    const tmp = `${dest}.part`;
    fs.mkdirSync(path.dirname(dest), { recursive: true });

    const downloadUrl = (url: string, redirectsLeft = 6): Promise<boolean> =>
      new Promise((resolve) => {
        if (redirectsLeft <= 0 || this.disposed || !this.enabled) {
          resolve(false);
          return;
        }
        const req = https.get(
          url,
          { headers: { 'User-Agent': 'DUO-Remote/6.11' }, timeout: 30_000 },
          (res) => {
            if (res.statusCode && res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
              res.resume();
              void downloadUrl(res.headers.location, redirectsLeft - 1).then(resolve);
              return;
            }
            if (res.statusCode !== 200) {
              res.resume();
              resolve(false);
              return;
            }
            const totalBytes = Number(res.headers['content-length'] || 0);
            let received = 0;
            let lastPct = -1;
            const out = fs.createWriteStream(tmp);
            res.on('data', (chunk: Buffer) => {
              received += chunk.length;
              if (totalBytes > 0) {
                const pct = Math.min(99, Math.round((received / totalBytes) * 100));
                if (pct - lastPct >= 5) {
                  lastPct = pct;
                  this.statusMessage = `Đang tải thành phần Internet (${pct}%)...`;
                  this.emitStatus();
                }
              }
            });
            res.pipe(out);
            out.on('finish', () => {
              out.close(() => {
                try {
                  if (fs.existsSync(tmp) && fs.statSync(tmp).size > 5 * 1024 * 1024) {
                    fs.renameSync(tmp, dest);
                    resolve(true);
                  } else {
                    try { fs.unlinkSync(tmp); } catch { /* ignore */ }
                    resolve(false);
                  }
                } catch {
                  resolve(false);
                }
              });
            });
            out.on('error', () => {
              try { fs.unlinkSync(tmp); } catch { /* ignore */ }
              resolve(false);
            });
          }
        );
        req.on('error', () => resolve(false));
        req.on('timeout', () => {
          req.destroy();
          resolve(false);
        });
      });

    try {
      const ok = await downloadUrl(CLOUDFLARED_WIN_URL);
      if (ok && fs.existsSync(dest)) {
        duoLogger.info('network', `Downloaded cloudflared binary to ${dest}`);
        return dest;
      }
      this.state = 'error';
      this.lastError = 'Không tải được thành phần kết nối Internet. Kiểm tra lại mạng.';
      this.statusMessage = this.lastError;
      this.emitStatus();
      return null;
    } finally {
      this.downloading = false;
    }
  }

  private findIrohBinary(): string | null {
    const candidates = [
      path.join(process.resourcesPath || '', 'iroh', 'duo-iroh.exe'),
      path.join(__dirname, '..', '..', 'core-iroh', 'dist', 'windows', 'duo-iroh.exe'),
      path.join(__dirname, '..', '..', '..', 'core-iroh', 'dist', 'windows', 'duo-iroh.exe'),
      path.join(this.dataDir, 'bin', 'duo-iroh.exe'),
    ];
    for (const c of candidates) {
      try {
        if (c && fs.existsSync(c) && fs.statSync(c).size > 200_000) return c;
      } catch {
        // ignore
      }
    }
    return null;
  }

  private spawnIrohHost(): void {
    this.killIrohProc();
    if (this.disposed || !this.enabled) return;
    const bin = this.findIrohBinary();
    if (!bin) {
      duoLogger.info('network', 'duo-iroh.exe not bundled; using Cloudflare Quick Tunnel + Direct LAN/VPN');
      return;
    }
    try {
      const proc = spawn(
        bin,
        [
          'serve',
          '--token',
          this.accessToken,
          '--rdp-port',
          String(this.rdpInfo.port || 3389),
          '--hub-port',
          String(this.hubPort),
        ],
        {
          windowsHide: true,
          stdio: ['pipe', 'pipe', 'pipe'],
        }
      );
      this.irohProc = proc;
      this.irohStdoutBuf = '';

      proc.stdout.on('data', (chunk: Buffer) => {
        this.irohStdoutBuf += chunk.toString('utf8');
        let idx = this.irohStdoutBuf.indexOf('\n');
        while (idx >= 0) {
          const line = this.irohStdoutBuf.slice(0, idx).trim();
          this.irohStdoutBuf = this.irohStdoutBuf.slice(idx + 1);
          if (line.startsWith('IROH_ADDR ')) {
            const addrJson = line.slice('IROH_ADDR '.length).trim();
            if (addrJson.startsWith('{') && addrJson !== this.irohAddr) {
              this.irohAddr = addrJson;
              duoLogger.info('network', `Iroh P2P QUIC host READY (${addrJson.slice(0, 72)}...)`);
              this.publishBeaconToAll();
              this.emitStatus();
            }
          } else if (line.startsWith('IROH_ERR ')) {
            duoLogger.warn('network', `Iroh host error: ${line.slice('IROH_ERR '.length)}`);
          }
          idx = this.irohStdoutBuf.indexOf('\n');
        }
      });

      proc.on('exit', (code) => {
        if (this.irohProc !== proc) return;
        this.irohProc = null;
        this.irohAddr = '';
        if (!this.disposed && this.enabled) {
          duoLogger.warn('network', `duo-iroh exited (code=${code}) — restarting in 4s`);
          if (this.irohRestartTimer) clearTimeout(this.irohRestartTimer);
          this.irohRestartTimer = setTimeout(() => {
            if (!this.disposed && this.enabled) this.spawnIrohHost();
          }, 4000);
        }
      });
    } catch (err) {
      duoLogger.warn('network', `Failed to spawn duo-iroh: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  public stopIrohHubProxy(): void {
    if (this.irohDialProc) {
      try {
        this.irohDialProc.stdin.write('QUIT\n');
      } catch {
        // ignore
      }
      try {
        this.irohDialProc.kill();
      } catch {
        // ignore
      }
      this.irohDialProc = null;
    }
  }

  public async startIrohHubProxy(
    irohAddr: string,
    token: string
  ): Promise<{ ok: boolean; url?: string; port?: number; error?: string }> {
    const cleanAddr = String(irohAddr || '').trim();
    const cleanToken = String(token || '').trim();
    if (!cleanAddr || !cleanToken) {
      return { ok: false, error: 'Thiếu địa chỉ Iroh P2P hoặc mã truy cập.' };
    }
    const bin = this.findIrohBinary();
    if (!bin) {
      return { ok: false, error: 'Không tìm thấy duo-iroh.exe để kết nối P2P QUIC.' };
    }
    this.stopIrohHubProxy();

    return new Promise((resolve) => {
      let settled = false;
      const done = (res: { ok: boolean; url?: string; port?: number; error?: string }) => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        resolve(res);
      };

      let proc: ChildProcessWithoutNullStreams;
      try {
        proc = spawn(
          bin,
          ['dial', '--addr', cleanAddr, '--token', cleanToken, '--target', 'hub', '--listen-port', '0'],
          { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] }
        );
      } catch (err) {
        done({ ok: false, error: err instanceof Error ? err.message : String(err) });
        return;
      }

      this.irohDialProc = proc;
      let stdoutBuf = '';
      const timer = setTimeout(() => {
        if (this.irohDialProc === proc) this.stopIrohHubProxy();
        done({ ok: false, error: 'Quá thời gian khởi tạo kênh P2P QUIC tới thiết bị.' });
      }, 15_000);

      proc.stdout.on('data', (chunk: Buffer) => {
        stdoutBuf += chunk.toString('utf8');
        let idx = stdoutBuf.indexOf('\n');
        while (idx >= 0) {
          const line = stdoutBuf.slice(0, idx).trim();
          stdoutBuf = stdoutBuf.slice(idx + 1);
          if (line.startsWith('IROH_LISTEN ')) {
            const port = Number(line.slice('IROH_LISTEN '.length).trim());
            if (port > 0) {
              duoLogger.info('network', `Iroh P2P QUIC dial proxy ready on 127.0.0.1:${port}`);
              done({ ok: true, url: `http://127.0.0.1:${port}`, port });
            }
          } else if (line.startsWith('IROH_ERR ')) {
            done({ ok: false, error: line.slice('IROH_ERR '.length).trim() });
          }
          idx = stdoutBuf.indexOf('\n');
        }
      });

      proc.on('exit', (code) => {
        if (this.irohDialProc === proc) {
          this.irohDialProc = null;
        }
        if (!settled) {
          done({ ok: false, error: `Kênh Iroh P2P đã đóng (mã ${code ?? 'unknown'}).` });
        }
      });
    });
  }

  private killIrohProc(): void {
    this.stopIrohHubProxy();
    if (this.irohRestartTimer) {
      clearTimeout(this.irohRestartTimer);
      this.irohRestartTimer = null;
    }
    if (this.irohProc) {
      try {
        this.irohProc.stdin.write('QUIT\n');
      } catch {
        // ignore
      }
      try {
        this.irohProc.kill();
      } catch {
        // ignore
      }
      this.irohProc = null;
    }
    this.irohAddr = '';
  }

  private async bringOnline(): Promise<void> {
    if (this.disposed || !this.enabled) return;
    this.state = 'connecting';
    this.statusMessage = 'Đang khởi tạo kênh P2P QUIC (Iroh) & Internet...';
    this.lastError = undefined;
    this.emitStatus();

    this.connectBrokers();
    // Primary zero-VPS P2P QUIC transport (UDP Hole Punching + UPnP/IGD + n0 Relay)
    this.spawnIrohHost();

    // Secondary HTTPS fallback tunnel (Cloudflare Quick Tunnel)
    const bin = await this.ensureCloudflaredBinary();
    if (!bin || this.disposed || !this.enabled) return;
    this.spawnTunnel(bin);
  }

  private spawnTunnel(binPath: string): void {
    this.killTunnelProc();
    if (this.disposed || !this.enabled) return;

    this.state = 'connecting';
    this.statusMessage = 'Đang tạo kênh kết nối xuyên 4G/NAT...';
    this.tunnelUrl = '';
    this.emitStatus();

    try {
      const proc = spawn(
        binPath,
        [
          'tunnel',
          '--url',
          `http://127.0.0.1:${this.hubPort}`,
          '--no-autoupdate',
          '--protocol',
          'http2',
        ],
        {
          windowsHide: true,
          stdio: ['pipe', 'pipe', 'pipe'],
        }
      );
      this.tunnelProc = proc;

      const handleOutput = (chunk: Buffer) => {
        const text = chunk.toString('utf8');
        const m = text.match(/https:\/\/[a-z0-9-]+\.trycloudflare\.com/i);
        if (m && m[0] !== this.tunnelUrl) {
          this.tunnelUrl = m[0];
          this.tunnelExitStreak = 0;
          this.tunnelHealthFailCount = 0;
          this.lastNetworkSig = this.computeNetworkSignature();
          this.lastError = undefined;
          duoLogger.info('network', `Zero-config Internet tunnel READY (${this.tunnelUrl})`);
          this.publishBeaconToAll();
          this.emitStatus();
          this.startTunnelWatchdog();
        }
      };

      proc.stdout.on('data', handleOutput);
      proc.stderr.on('data', handleOutput);

      proc.on('error', (err) => {
        if (this.tunnelProc !== proc) return;
        this.lastError = `Lỗi khởi chạy tunnel: ${err.message}`;
        this.state = 'error';
        this.statusMessage = this.lastError;
        this.emitStatus();
      });

      proc.on('exit', (code) => {
        if (this.tunnelProc !== proc) return;
        this.tunnelProc = null;
        this.tunnelUrl = '';
        if (!this.disposed && this.enabled) {
          this.tunnelExitStreak += 1;
          const backoffMs = Math.min(120_000, 4000 * Math.pow(2, Math.min(5, this.tunnelExitStreak - 1)));
          if (this.tunnelExitStreak <= 2 || this.tunnelExitStreak % 5 === 0) {
            duoLogger.warn('network', `Internet tunnel exited (code=${code}) — auto-reconnecting in ${Math.round(backoffMs / 1000)}s`);
          }
          if (!this.irohAddr) {
            this.state = 'connecting';
            this.statusMessage = 'Đang kết nối lại kênh Internet...';
          }
          this.emitStatus();
          if (this.tunnelRestartTimer) clearTimeout(this.tunnelRestartTimer);
          this.tunnelRestartTimer = setTimeout(() => {
            if (!this.disposed && this.enabled) {
              const b = this.findExistingCloudflared();
              if (b) this.spawnTunnel(b);
            }
          }, backoffMs);
        }
      });
    } catch (err) {
      this.state = 'error';
      this.lastError = err instanceof Error ? err.message : String(err);
      this.statusMessage = `Không mở được đường hầm: ${this.lastError}`;
      this.emitStatus();
    }
  }

  private connectBrokers(): void {
    if (this.brokers.length > 0) return;
    for (const url of MQTT_BROKERS) {
      const link: BrokerLink = {
        url,
        ws: null,
        connected: false,
        pingTimer: null,
        reconnectTimer: null,
      };
      this.brokers.push(link);
      this.openBrokerLink(link);
    }
    if (this.republishTimer) clearInterval(this.republishTimer);
    this.republishTimer = setInterval(() => {
      if (!this.disposed && this.enabled && this.tunnelUrl) {
        this.publishBeaconToAll();
      }
    }, 5 * 60_000);
  }

  private openBrokerLink(link: BrokerLink): void {
    if (this.disposed || !this.enabled) return;
    try {
      const ws = new WebSocket(link.url, 'mqtt', {
        perMessageDeflate: false,
        handshakeTimeout: 6000,
      });
      link.ws = ws;
      let rxBuf = Buffer.alloc(0);
      const hash = computeRendezvousTopicHash(this.deviceId);
      const reqTopic = `duo/r/v1/${hash}/req`;

      ws.on('open', () => {
        if (link.ws !== ws) return;
        const cid = `duo-h-${hash.slice(0, 12)}-${crypto.randomBytes(3).toString('hex')}`;
        ws.send(buildMqttConnect(cid, 45));
      });

      ws.on('message', (data) => {
        if (link.ws !== ws) return;
        const chunk = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        rxBuf = Buffer.concat([rxBuf, chunk]);
        const parsed = parseMqttPackets(rxBuf);
        rxBuf = Buffer.from(parsed.rest);

        for (const pkt of parsed.packets) {
          if (pkt.type === 2) {
            // CONNACK
            link.connected = true;
            ws.send(buildMqttSubscribe(1, reqTopic));
            if (this.tunnelUrl) {
              this.publishBeaconToLink(link);
            }
            if (link.pingTimer) clearInterval(link.pingTimer);
            link.pingTimer = setInterval(() => {
              if (ws.readyState === WebSocket.OPEN) {
                ws.send(buildMqttPingreq());
              }
            }, 30_000);
            this.emitStatus();
          } else if (pkt.type === 3 && pkt.topic === reqTopic) {
            // A remote client is knocking -> immediately publish a fresh encrypted beacon!
            if (this.tunnelUrl) {
              this.publishBeaconToLink(link);
            }
          }
        }
      });

      ws.on('error', () => {
        // handled on close
      });

      ws.on('close', () => {
        if (link.ws !== ws) return;
        link.connected = false;
        link.ws = null;
        if (link.pingTimer) {
          clearInterval(link.pingTimer);
          link.pingTimer = null;
        }
        this.emitStatus();
        if (!this.disposed && this.enabled) {
          link.reconnectTimer = setTimeout(() => this.openBrokerLink(link), 5000);
        }
      });
    } catch {
      if (!this.disposed && this.enabled) {
        link.reconnectTimer = setTimeout(() => this.openBrokerLink(link), 6000);
      }
    }
  }

  private buildEncryptedBeacon(): string {
    const bounds = getScreenBounds();
    return encryptBeaconPayload(this.deviceId, this.password, {
      v: 1,
      url: this.tunnelUrl,
      irohAddr: this.irohAddr || undefined,
      token: this.accessToken,
      deviceName: os.hostname(),
      os: 'windows',
      screenWidth: bounds.width,
      screenHeight: bounds.height,
      rdpEnabled: this.rdpInfo.enabled,
      rdpPort: this.rdpInfo.port || 3389,
      rdpUser: this.rdpInfo.username || '',
      directHosts: this.rdpInfo.directHosts || [],
      ts: Date.now(),
    });
  }

  private publishBeaconToLink(link: BrokerLink): void {
    if (!link.connected || !link.ws || link.ws.readyState !== WebSocket.OPEN || (!this.irohAddr && !this.tunnelUrl)) return;
    const hash = computeRendezvousTopicHash(this.deviceId);
    const infoTopic = `duo/r/v1/${hash}/info`;
    try {
      link.ws.send(buildMqttPublish(infoTopic, this.buildEncryptedBeacon(), true));
    } catch {
      // ignore
    }
  }

  private publishBeaconToAll(): void {
    for (const link of this.brokers) {
      this.publishBeaconToLink(link);
    }
  }

  private clearRetainedBeacons(): void {
    const hash = computeRendezvousTopicHash(this.deviceId);
    const infoTopic = `duo/r/v1/${hash}/info`;
    for (const link of this.brokers) {
      if (link.ws && link.ws.readyState === WebSocket.OPEN) {
        try {
          link.ws.send(buildMqttPublish(infoTopic, Buffer.alloc(0), true));
        } catch {
          // ignore
        }
      }
    }
  }

  private computeNetworkSignature(): string {
    try {
      const ifaces = os.networkInterfaces();
      const ips: string[] = [];
      for (const list of Object.values(ifaces)) {
        for (const info of list || []) {
          if (info.family === 'IPv4' && !info.internal && !info.address.startsWith('169.254.')) {
            ips.push(info.address);
          }
        }
      }
      return ips.sort().join(',');
    } catch {
      return '';
    }
  }

  private probeTunnelAlive(url: string): Promise<boolean> {
    return new Promise((resolve) => {
      if (!url || !url.startsWith('https://')) {
        resolve(false);
        return;
      }
      let done = false;
      const finish = (ok: boolean) => {
        if (done) return;
        done = true;
        resolve(ok);
      };
      try {
        const req = https.get(
          `${url.replace(/\/+$/, '')}/api/host`,
          {
            headers: { 'X-Duo-Internet-Token': this.accessToken },
            timeout: 5000,
          },
          (res) => {
            res.resume();
            finish(res.statusCode === 200);
          }
        );
        req.on('error', () => finish(false));
        req.on('timeout', () => {
          req.destroy();
          finish(false);
        });
      } catch {
        finish(false);
      }
    });
  }

  private startTunnelWatchdog(): void {
    if (this.tunnelWatchdogTimer) clearInterval(this.tunnelWatchdogTimer);
    const intervalMs = this.irohAddr ? 90_000 : 35_000;
    this.tunnelWatchdogTimer = setInterval(() => {
      if (this.disposed || !this.enabled || !this.tunnelUrl) return;
      const curSig = this.computeNetworkSignature();
      const netChanged = Boolean(curSig && this.lastNetworkSig && curSig !== this.lastNetworkSig);
      if (netChanged) {
        this.lastNetworkSig = curSig;
        // Update direct LAN/VPN hosts immediately on network switch
        this.rdpInfo = {
          ...this.rdpInfo,
          directHosts: curSig
            .split(',')
            .filter(Boolean)
            .map((ip) => ({
              host: ip,
              port: this.rdpInfo.port || 3389,
              kind: ip.startsWith('100.') || ip.startsWith('10.147.') || ip.startsWith('10.244.') ? 'vpn' : 'lan',
            })),
        };
        this.publishBeaconToAll();
        this.emitStatus();
      }
      void this.probeTunnelAlive(this.tunnelUrl).then((alive) => {
        if (this.disposed || !this.enabled) return;
        if (alive) {
          this.tunnelHealthFailCount = 0;
          return;
        }
        this.tunnelHealthFailCount += netChanged ? 3 : 1;
        const failThreshold = this.irohAddr ? 3 : 2;
        if (this.tunnelHealthFailCount >= failThreshold) {
          duoLogger.warn(
            'network',
            `Cloudflare Quick Tunnel unreachable/expired (${this.tunnelUrl}) — auto-respawning fresh tunnel!`
          );
          this.tunnelHealthFailCount = 0;
          const b = this.findExistingCloudflared();
          if (b) this.spawnTunnel(b);
        }
      });
    }, intervalMs);
  }

  private killTunnelProc(): void {
    if (this.tunnelRestartTimer) {
      clearTimeout(this.tunnelRestartTimer);
      this.tunnelRestartTimer = null;
    }
    if (this.tunnelWatchdogTimer) {
      clearInterval(this.tunnelWatchdogTimer);
      this.tunnelWatchdogTimer = null;
    }
    if (this.tunnelProc) {
      try {
        this.tunnelProc.kill();
      } catch {
        // ignore
      }
      this.tunnelProc = null;
    }
    this.tunnelUrl = '';
  }

  private stopTunnelAndBrokers(): void {
    this.killIrohProc();
    this.killTunnelProc();
    if (this.republishTimer) {
      clearInterval(this.republishTimer);
      this.republishTimer = null;
    }
    for (const link of this.brokers) {
      if (link.pingTimer) clearInterval(link.pingTimer);
      if (link.reconnectTimer) clearTimeout(link.reconnectTimer);
      try { link.ws?.close(); } catch { /* ignore */ }
    }
    this.brokers = [];
  }
}
