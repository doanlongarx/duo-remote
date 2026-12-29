import crypto from 'crypto';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { WebSocket } from 'ws';
import { duoLogger } from './duoLogger';
import { DirectHostEndpoint } from './internetRemote';

export type AccountLoginType = 'email' | 'phone';

export interface AccountProfile {
  type: AccountLoginType;
  identifier: string; // display value e.g. user@gmail.com or 0901234567
  canonicalId: string; // normalized canonical identifier
  syncPassword: string; // stored locally to encrypt/decrypt account topics
  signedInAt: number;
}

export interface SyncedAccountDevice {
  deviceKey: string;
  deviceId: string;
  deviceName: string;
  os: 'windows' | 'android';
  lanIp: string;
  port: number;
  screenWidth: number;
  screenHeight: number;
  tunnelUrl?: string;
  irohAddr?: string;
  internetToken?: string;
  internetPassword?: string;
  rdpEnabled?: boolean;
  rdpPort?: number;
  rdpUser?: string;
  directHosts?: DirectHostEndpoint[];
  updatedAt: number;
  online: boolean;
  isSelf?: boolean;
}

export interface SyncedSavedPeer {
  deviceId: string;
  password: string;
  deviceName?: string;
  savedAt: number;
}

export interface SyncedRdpCred {
  credKey: string;
  deviceName?: string;
  username: string;
  password: string;
  updatedAt: number;
}

export interface SyncedAppSettings {
  themeMode?: 'light' | 'dark';
  uiMode?: 'minimal' | 'advanced';
  language?: string;
  showBatteryOverlay?: boolean;
  keepAwakeEnabled?: boolean;
  spatialCardOpacity?: number;
  streamSettings?: {
    mode?: string;
    fps?: number;
    bitrateMbps?: number;
    includeAudio?: boolean;
  };
  kvmMouseSettings?: {
    pointerSpeed?: number;
    scrollSpeed?: number;
    bindings?: unknown[];
  };
  displayAliases?: Record<string, string>;
  savedInternetPeers?: SyncedSavedPeer[];
  savedRdpCreds?: SyncedRdpCred[];
  updatedAt: number;
  updatedBy: string;
}

export interface AccountSyncSnapshot {
  signedIn: boolean;
  accountType?: AccountLoginType;
  identifier?: string;
  canonicalId?: string;
  brokersConnected: number;
  syncing: boolean;
  lastSyncedAt: number;
  statusMessage: string;
  lastError?: string;
  devices: SyncedAccountDevice[];
  settings: SyncedAppSettings | null;
}

const MQTT_BROKERS = [
  'wss://broker.emqx.io:8084/mqtt',
  'wss://broker.hivemq.com:8884/mqtt',
];

const DEVICE_ONLINE_WINDOW_MS = 10 * 60_000;

export function normalizeAccountIdentifier(
  type: AccountLoginType,
  raw: string
): { ok: true; canonical: string; display: string } | { ok: false; error: string } {
  const trimmed = String(raw || '').trim();
  if (!trimmed) {
    return { ok: false, error: type === 'email' ? 'Vui lòng nhập địa chỉ Gmail / Email.' : 'Vui lòng nhập số điện thoại.' };
  }
  if (type === 'email') {
    const lower = trimmed.toLowerCase();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(lower)) {
      return { ok: false, error: 'Địa chỉ Gmail / Email không hợp lệ.' };
    }
    return { ok: true, canonical: `email:${lower}`, display: lower };
  }
  // Normalize Vietnamese & international phone numbers consistently:
  // "0901 234 567" == "+84 901 234 567" == "84901234567" -> "phone:84901234567"
  let digits = trimmed.replace(/[^0-9]/g, '');
  if (digits.startsWith('00')) digits = digits.slice(2);
  if (digits.startsWith('0') && digits.length >= 9 && digits.length <= 11) {
    digits = '84' + digits.slice(1);
  }
  if (digits.length < 8 || digits.length > 15) {
    return { ok: false, error: 'Số điện thoại không hợp lệ (8–15 chữ số).' };
  }
  return { ok: true, canonical: `phone:${digits}`, display: trimmed };
}

export function computeAccountTopicHash(canonicalId: string): string {
  return crypto.createHash('sha256').update(`duo-acct-topic-v1:${canonicalId}`).digest('hex').slice(0, 32);
}

export function deriveAccountKey(canonicalId: string, syncPassword: string): Buffer {
  return crypto.createHash('sha256').update(`duo-acct-key-v1:${canonicalId}:${syncPassword.trim()}`).digest();
}

export function encryptAccountEnvelope(
  canonicalId: string,
  syncPassword: string,
  payload: unknown
): string {
  const key = deriveAccountKey(canonicalId, syncPassword);
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  const pt = Buffer.from(JSON.stringify(payload), 'utf8');
  const ct = Buffer.concat([cipher.update(pt), cipher.final()]);
  const tag = cipher.getAuthTag();
  return JSON.stringify({
    v: 1,
    iv: iv.toString('base64'),
    ct: ct.toString('base64'),
    tag: tag.toString('base64'),
    ts: Date.now(),
  });
}

export function decryptAccountEnvelope<T = Record<string, unknown>>(
  canonicalId: string,
  syncPassword: string,
  text: string
): { ok: true; data: T } | { ok: false; reason: 'wrong_password' | 'invalid' } {
  let env: { v?: number; iv?: string; ct?: string; tag?: string };
  try {
    env = JSON.parse(text) as { v?: number; iv?: string; ct?: string; tag?: string };
  } catch {
    return { ok: false, reason: 'invalid' };
  }
  if (!env || env.v !== 1 || !env.iv || !env.ct || !env.tag) {
    return { ok: false, reason: 'invalid' };
  }
  try {
    const key = deriveAccountKey(canonicalId, syncPassword);
    const iv = Buffer.from(env.iv, 'base64');
    const ct = Buffer.from(env.ct, 'base64');
    const tag = Buffer.from(env.tag, 'base64');
    const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
    decipher.setAuthTag(tag);
    const pt = Buffer.concat([decipher.update(ct), decipher.final()]).toString('utf8');
    return { ok: true, data: JSON.parse(pt) as T };
  } catch {
    return { ok: false, reason: 'wrong_password' };
  }
}

// ===== Minimal MQTT 3.1.1 Codec =====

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
  const body = Buffer.concat([
    encodeMqttUtf8('MQTT'),
    Buffer.from([0x04, 0x02, (keepAliveSec >> 8) & 0xff, keepAliveSec & 0xff]),
    encodeMqttUtf8(clientId),
  ]);
  return Buffer.concat([Buffer.from([0x10]), encodeRemainingLength(body.length), body]);
}

function buildMqttSubscribe(packetId: number, topics: string[]): Buffer {
  const parts: Buffer[] = [Buffer.from([(packetId >> 8) & 0xff, packetId & 0xff])];
  for (const t of topics) {
    parts.push(encodeMqttUtf8(t), Buffer.from([0x00]));
  }
  const body = Buffer.concat(parts);
  return Buffer.concat([Buffer.from([0x82]), encodeRemainingLength(body.length), body]);
}

function buildMqttPublish(topic: string, payload: Buffer | string, retain = true): Buffer {
  const payloadBuf = Buffer.isBuffer(payload) ? payload : Buffer.from(payload, 'utf8');
  const body = Buffer.concat([encodeMqttUtf8(topic), payloadBuf]);
  return Buffer.concat([Buffer.from([retain ? 0x31 : 0x30]), encodeRemainingLength(body.length), body]);
}

function buildMqttPingreq(): Buffer {
  return Buffer.from([0xc0, 0x00]);
}

interface MqttPacket {
  type: number;
  topic?: string;
  payload?: Buffer;
}

function parseMqttPackets(buf: Buffer): { packets: MqttPacket[]; rest: Buffer } {
  const packets: MqttPacket[] = [];
  let off = 0;
  while (off + 2 <= buf.length) {
    const header = buf[off];
    const type = (header >> 4) & 0x0f;
    let mul = 1;
    let remLen = 0;
    let pos = off + 1;
    let complete = false;
    while (pos < buf.length && pos < off + 5) {
      const b = buf[pos++];
      remLen += (b & 0x7f) * mul;
      if ((b & 0x80) === 0) {
        complete = true;
        break;
      }
      mul *= 128;
    }
    if (!complete) break;
    const total = pos - off + remLen;
    if (off + total > buf.length) break;

    if (type === 3) {
      const qos = (header >> 1) & 0x03;
      if (pos + 2 <= off + total) {
        const tLen = buf.readUInt16BE(pos);
        const tStart = pos + 2;
        const tEnd = tStart + tLen;
        if (tEnd <= off + total) {
          const topic = buf.subarray(tStart, tEnd).toString('utf8');
          const pStart = qos > 0 ? tEnd + 2 : tEnd;
          packets.push({ type, topic, payload: buf.subarray(pStart, off + total) });
        }
      }
    } else {
      packets.push({ type });
    }
    off += total;
  }
  return { packets, rest: off > 0 ? buf.subarray(off) : buf };
}

interface BrokerLink {
  url: string;
  ws: WebSocket | null;
  connected: boolean;
  pingTimer: NodeJS.Timeout | null;
  reconnectTimer: NodeJS.Timeout | null;
}

/**
 * Zero-Config End-to-End Encrypted Account Sync Manager (Gmail or Phone + Sync Password):
 * - Completely OPTIONAL: when signed out, LAN / Hotspot / USB Type-C work 100% locally with zero login gate!
 * - When signed in with Gmail or Phone + Sync Password:
 *   1. Publishes this device's live presence, LAN IP, Internet tunnel, RDP info & machine password
 *      (AES-256-GCM encrypted) so all devices in the same account appear automatically for 1-click connect.
 *   2. Synchronizes app settings (theme, language, battery overlay, KVM mouse, aliases, saved Internet peers)
 *      across Windows & Android with LWW conflict resolution.
 */
export class DuoAccountSyncManager {
  private profilePath: string;
  private profile: AccountProfile | null = null;
  private selfDeviceKey: string;
  private selfDeviceProvider: () => Omit<SyncedAccountDevice, 'deviceKey' | 'updatedAt' | 'online' | 'isSelf'>;

  private brokers: BrokerLink[] = [];
  private heartbeatTimer: NodeJS.Timeout | null = null;
  private devices = new Map<string, SyncedAccountDevice>();
  private syncedSettings: SyncedAppSettings | null = null;
  private lastSyncedAt = 0;
  private lastError: string | undefined;
  private disposed = false;

  private onSnapshotChanged?: (snap: AccountSyncSnapshot) => void;
  private onRemoteSettingsApplied?: (settings: SyncedAppSettings) => void;
  private onRemoteWakeReceived?: (fromDevice: string) => void;

  constructor(opts: {
    dataDir: string;
    selfDeviceKey: string;
    selfDeviceProvider: () => Omit<SyncedAccountDevice, 'deviceKey' | 'updatedAt' | 'online' | 'isSelf'>;
    onSnapshotChanged?: (snap: AccountSyncSnapshot) => void;
    onRemoteSettingsApplied?: (settings: SyncedAppSettings) => void;
    onRemoteWakeReceived?: (fromDevice: string) => void;
  }) {
    fs.mkdirSync(opts.dataDir, { recursive: true });
    this.profilePath = path.join(opts.dataDir, 'duo-account-sync.json');
    this.selfDeviceKey = opts.selfDeviceKey.replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 32) || 'win-host';
    this.selfDeviceProvider = opts.selfDeviceProvider;
    this.onSnapshotChanged = opts.onSnapshotChanged;
    this.onRemoteSettingsApplied = opts.onRemoteSettingsApplied;
    this.onRemoteWakeReceived = opts.onRemoteWakeReceived;
    this.loadPersisted();
  }

  private loadPersisted(): void {
    try {
      if (!fs.existsSync(this.profilePath)) return;
      const raw = JSON.parse(fs.readFileSync(this.profilePath, 'utf8')) as {
        profile?: AccountProfile | null;
        settings?: SyncedAppSettings | null;
      };
      if (raw.profile && raw.profile.canonicalId && raw.profile.syncPassword) {
        this.profile = raw.profile;
      }
      if (raw.settings && typeof raw.settings === 'object') {
        this.syncedSettings = raw.settings;
      }
    } catch {
      // ignore corrupted file
    }
  }

  private savePersisted(): void {
    try {
      fs.writeFileSync(
        this.profilePath,
        JSON.stringify({ profile: this.profile, settings: this.syncedSettings }, null, 2)
      );
    } catch {
      // ignore
    }
  }

  public start(): void {
    this.disposed = false;
    if (this.profile) {
      this.connectBrokers();
    }
    this.emitSnapshot();
  }

  public stop(): void {
    this.disposed = true;
    this.disconnectBrokers();
  }

  public getSnapshot(): AccountSyncSnapshot {
    const now = Date.now();
    const brokersConnected = this.brokers.filter((b) => b.connected).length;
    const list: SyncedAccountDevice[] = [];
    for (const dev of this.devices.values()) {
      const isSelf = dev.deviceKey === this.selfDeviceKey;
      list.push({
        ...dev,
        isSelf,
        online: isSelf || now - dev.updatedAt < DEVICE_ONLINE_WINDOW_MS,
      });
    }
    list.sort((a, b) => {
      if (a.isSelf !== b.isSelf) return a.isSelf ? -1 : 1;
      if (a.online !== b.online) return a.online ? -1 : 1;
      return b.updatedAt - a.updatedAt;
    });

    if (!this.profile) {
      return {
        signedIn: false,
        brokersConnected: 0,
        syncing: false,
        lastSyncedAt: 0,
        statusMessage: 'Chưa đăng nhập — đang dùng chế độ nội bộ (LAN / Hotspot / USB)',
        devices: [],
        settings: null,
      };
    }

    return {
      signedIn: true,
      accountType: this.profile.type,
      identifier: this.profile.identifier,
      canonicalId: this.profile.canonicalId,
      brokersConnected,
      syncing: brokersConnected === 0 && !this.lastError,
      lastSyncedAt: this.lastSyncedAt,
      statusMessage: this.lastError
        ? this.lastError
        : brokersConnected > 0
          ? `Đã đồng bộ tài khoản (${list.filter((d) => d.online).length} thiết bị trực tuyến)`
          : 'Đang kết nối máy chủ đồng bộ tài khoản...',
      lastError: this.lastError,
      devices: list,
      settings: this.syncedSettings,
    };
  }

  public signIn(
    type: AccountLoginType,
    identifier: string,
    syncPassword: string
  ): { ok: boolean; snapshot: AccountSyncSnapshot; error?: string } {
    const norm = normalizeAccountIdentifier(type, identifier);
    if (!norm.ok) {
      return { ok: false, snapshot: this.getSnapshot(), error: norm.error };
    }
    const cleanPw = String(syncPassword || '').trim();
    if (cleanPw.length < 4) {
      return {
        ok: false,
        snapshot: this.getSnapshot(),
        error: 'Mật khẩu đồng bộ cần tối thiểu 4 ký tự.',
      };
    }

    this.disconnectBrokers();
    this.devices.clear();
    this.lastError = undefined;
    this.profile = {
      type,
      identifier: norm.display,
      canonicalId: norm.canonical,
      syncPassword: cleanPw,
      signedInAt: Date.now(),
    };
    this.savePersisted();
    duoLogger.info('system', `Account Sync signed in (${norm.display})`);
    this.connectBrokers();
    const snap = this.getSnapshot();
    this.emitSnapshot();
    return { ok: true, snapshot: snap };
  }

  public signOut(): AccountSyncSnapshot {
    this.disconnectBrokers();
    this.profile = null;
    this.devices.clear();
    this.lastError = undefined;
    this.lastSyncedAt = 0;
    this.savePersisted();
    duoLogger.info('system', 'Account Sync signed out (local LAN/Hotspot/USB mode active)');
    const snap = this.getSnapshot();
    this.emitSnapshot();
    return snap;
  }

  public publishSelfPresenceNow(): void {
    if (!this.profile) return;
    const base = this.selfDeviceProvider();
    const selfDev: SyncedAccountDevice = {
      ...base,
      deviceKey: this.selfDeviceKey,
      updatedAt: Date.now(),
      online: true,
      isSelf: true,
    };
    this.devices.set(this.selfDeviceKey, selfDev);
    const hash = computeAccountTopicHash(this.profile.canonicalId);
    const topic = `duo/acct/v1/${hash}/dev/${this.selfDeviceKey}`;
    const env = encryptAccountEnvelope(this.profile.canonicalId, this.profile.syncPassword, selfDev);
    let published = false;
    for (const link of this.brokers) {
      if (link.connected && link.ws && link.ws.readyState === WebSocket.OPEN) {
        try {
          link.ws.send(buildMqttPublish(topic, env, true));
          published = true;
        } catch {
          // ignore
        }
      }
    }
    if (published) {
      this.lastSyncedAt = Date.now();
    }
    this.emitSnapshot();
  }

  public pushSettings(partial: Omit<SyncedAppSettings, 'updatedAt' | 'updatedBy'>): AccountSyncSnapshot {
    const merged: SyncedAppSettings = {
      ...(this.syncedSettings || {}),
      ...partial,
      updatedAt: Date.now(),
      updatedBy: this.selfDeviceKey,
    };
    this.syncedSettings = merged;
    this.savePersisted();

    if (this.profile) {
      const hash = computeAccountTopicHash(this.profile.canonicalId);
      const topic = `duo/acct/v1/${hash}/settings`;
      const env = encryptAccountEnvelope(this.profile.canonicalId, this.profile.syncPassword, merged);
      for (const link of this.brokers) {
        if (link.connected && link.ws && link.ws.readyState === WebSocket.OPEN) {
          try {
            link.ws.send(buildMqttPublish(topic, env, true));
            this.lastSyncedAt = Date.now();
          } catch {
            // ignore
          }
        }
      }
    }
    const snap = this.getSnapshot();
    this.emitSnapshot();
    return snap;
  }

  public sendWakeToDevice(targetDeviceKey: string): boolean {
    if (!this.profile) return false;
    const cleanKey = String(targetDeviceKey || '').replace(/[^a-zA-Z0-9_-]/g, '').slice(0, 32);
    if (!cleanKey) return false;
    const hash = computeAccountTopicHash(this.profile.canonicalId);
    const topic = `duo/acct/v1/${hash}/wake/${cleanKey}`;
    const payload = encryptAccountEnvelope(this.profile.canonicalId, this.profile.syncPassword, {
      action: 'wake',
      from: this.selfDeviceKey,
      ts: Date.now(),
    });
    let sent = false;
    for (const link of this.brokers) {
      if (link.connected && link.ws && link.ws.readyState === WebSocket.OPEN) {
        try {
          link.ws.send(buildMqttPublish(topic, payload, false));
          sent = true;
        } catch {
          // ignore
        }
      }
    }
    return sent;
  }

  public syncNow(): AccountSyncSnapshot {
    if (!this.profile) return this.getSnapshot();
    this.lastError = undefined;
    if (this.brokers.length === 0) {
      this.connectBrokers();
    } else {
      this.publishSelfPresenceNow();
      const hash = computeAccountTopicHash(this.profile.canonicalId);
      const pingTopic = `duo/acct/v1/${hash}/ping`;
      for (const link of this.brokers) {
        if (link.connected && link.ws && link.ws.readyState === WebSocket.OPEN) {
          try {
            link.ws.send(buildMqttPublish(pingTopic, JSON.stringify({ t: Date.now() }), false));
          } catch {
            // ignore
          }
        }
      }
    }
    const snap = this.getSnapshot();
    this.emitSnapshot();
    return snap;
  }

  private emitSnapshot(): void {
    this.onSnapshotChanged?.(this.getSnapshot());
  }

  private connectBrokers(): void {
    if (!this.profile || this.disposed) return;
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

    if (this.heartbeatTimer) clearInterval(this.heartbeatTimer);
    this.heartbeatTimer = setInterval(() => {
      if (!this.disposed && this.profile) {
        this.publishSelfPresenceNow();
      }
    }, 3 * 60_000);
  }

  private openBrokerLink(link: BrokerLink): void {
    const prof = this.profile;
    if (!prof || this.disposed) return;
    const hash = computeAccountTopicHash(prof.canonicalId);
    const devWildcard = `duo/acct/v1/${hash}/dev/+`;
    const settingsTopic = `duo/acct/v1/${hash}/settings`;
    const pingTopic = `duo/acct/v1/${hash}/ping`;
    const wakeTopic = `duo/acct/v1/${hash}/wake/${this.selfDeviceKey}`;

    try {
      const ws = new WebSocket(link.url, 'mqtt', {
        perMessageDeflate: false,
        handshakeTimeout: 6000,
      });
      link.ws = ws;
      let rxBuf = Buffer.alloc(0);

      ws.on('open', () => {
        if (link.ws !== ws) return;
        const cid = `duo-ac-${hash.slice(0, 10)}-${crypto.randomBytes(3).toString('hex')}`;
        ws.send(buildMqttConnect(cid, 45));
      });

      ws.on('message', (data) => {
        if (link.ws !== ws || !this.profile) return;
        const chunk = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        rxBuf = Buffer.concat([rxBuf, chunk]);
        const parsed = parseMqttPackets(rxBuf);
        rxBuf = Buffer.from(parsed.rest);

        for (const pkt of parsed.packets) {
          if (pkt.type === 2) {
            link.connected = true;
            ws.send(buildMqttSubscribe(1, [devWildcard, settingsTopic, pingTopic, wakeTopic]));
            this.publishSelfPresenceNow();
            if (this.syncedSettings) {
              const env = encryptAccountEnvelope(this.profile.canonicalId, this.profile.syncPassword, this.syncedSettings);
              ws.send(buildMqttPublish(settingsTopic, env, true));
            }
            if (link.pingTimer) clearInterval(link.pingTimer);
            link.pingTimer = setInterval(() => {
              if (ws.readyState === WebSocket.OPEN) ws.send(buildMqttPingreq());
            }, 30_000);
            this.emitSnapshot();
          } else if (pkt.type === 3 && pkt.topic && pkt.payload && pkt.payload.length > 0) {
            this.handleIncomingTopic(pkt.topic, pkt.payload.toString('utf8'));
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
        this.emitSnapshot();
        if (!this.disposed && this.profile) {
          link.reconnectTimer = setTimeout(() => this.openBrokerLink(link), 5000);
        }
      });
    } catch {
      if (!this.disposed && this.profile) {
        link.reconnectTimer = setTimeout(() => this.openBrokerLink(link), 6000);
      }
    }
  }

  private handleIncomingTopic(topic: string, text: string): void {
    const prof = this.profile;
    if (!prof) return;
    const hash = computeAccountTopicHash(prof.canonicalId);
    const devPrefix = `duo/acct/v1/${hash}/dev/`;
    const settingsTopic = `duo/acct/v1/${hash}/settings`;
    const pingTopic = `duo/acct/v1/${hash}/ping`;
    const wakeTopic = `duo/acct/v1/${hash}/wake/${this.selfDeviceKey}`;

    if (topic === wakeTopic) {
      const dec = decryptAccountEnvelope<{ from?: string }>(prof.canonicalId, prof.syncPassword, text);
      if (dec.ok) {
        duoLogger.info('system', `Account Sync remote WAKE received from ${dec.data.from || 'peer'}`);
        this.onRemoteWakeReceived?.(dec.data.from || '');
        this.publishSelfPresenceNow();
      }
      return;
    }

    if (topic === pingTopic) {
      this.publishSelfPresenceNow();
      return;
    }

    if (topic === settingsTopic) {
      const dec = decryptAccountEnvelope<SyncedAppSettings>(prof.canonicalId, prof.syncPassword, text);
      if (dec.ok) {
        this.lastError = undefined;
        const incoming = dec.data;
        const localTs = this.syncedSettings?.updatedAt || 0;
        if (incoming.updatedAt > localTs && incoming.updatedBy !== this.selfDeviceKey) {
          this.syncedSettings = incoming;
          this.lastSyncedAt = Date.now();
          this.savePersisted();
          this.onRemoteSettingsApplied?.(incoming);
          this.emitSnapshot();
        }
      } else if (dec.reason === 'wrong_password') {
        this.lastError = 'Mật khẩu đồng bộ không khớp với thiết bị khác trong tài khoản này.';
        this.emitSnapshot();
      }
      return;
    }

    if (topic.startsWith(devPrefix)) {
      const dec = decryptAccountEnvelope<SyncedAccountDevice>(prof.canonicalId, prof.syncPassword, text);
      if (dec.ok) {
        this.lastError = undefined;
        const dev = dec.data;
        if (dev.deviceKey) {
          const prev = this.devices.get(dev.deviceKey);
          if (!prev || dev.updatedAt >= prev.updatedAt) {
            this.devices.set(dev.deviceKey, dev);
            this.lastSyncedAt = Date.now();
            this.emitSnapshot();
          }
        }
      } else if (dec.reason === 'wrong_password') {
        this.lastError = 'Mật khẩu đồng bộ không khớp với thiết bị khác trong tài khoản này.';
        this.emitSnapshot();
      }
    }
  }

  private disconnectBrokers(): void {
    if (this.heartbeatTimer) {
      clearInterval(this.heartbeatTimer);
      this.heartbeatTimer = null;
    }
    for (const link of this.brokers) {
      if (link.pingTimer) clearInterval(link.pingTimer);
      if (link.reconnectTimer) clearTimeout(link.reconnectTimer);
      try { link.ws?.close(); } catch { /* ignore */ }
    }
    this.brokers = [];
  }
}
