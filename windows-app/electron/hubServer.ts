import { execFile } from 'child_process';
import crypto from 'crypto';
import { clipboard, nativeImage } from 'electron';
import dgram from 'dgram';
import fs from 'fs';
import http from 'http';
import net from 'net';
import os from 'os';
import path from 'path';
import { URL } from 'url';
import { WebSocket, WebSocketServer } from 'ws';
import {
  checkAndPromptInstallViaAdb,
  enableUsbBridge,
  ensureAndroidAccessibilityViaAdb,
  executeAndroidPowerViaAdb,
  forwardPortToHost,
  getAllUsbPortMappings,
  getUsbPortMapping,
  injectAndroidInputViaAdb,
  installApkOverUsbAdb,
  rotateAndroidScreenViaAdb,
  wakeAndroidViaAdb,
} from './adbBridge';
import { AuthChannel, WindowsAuthStore } from './authStore';
import { duoLogger, LogCategory, LogLevel } from './duoLogger';
import { DisplayNode, ExtendedDisplayManager, ProjectMode } from './extendedDisplay';
import {
  KvmController,
  KvmFocusState,
  KvmMouseSettings,
} from './kvmController';
import {
  buildInstallerOffer,
  InstallerPushOffer,
  postInstallerOfferHttp,
  resolveLocalInstaller,
} from './installerPush';
import {
  BluetoothTarget,
  copyFilesToWindowsClipboard,
  generateInstallBaitHtml,
  getCachedBluetoothDevices,
  launchWindowsBluetoothSend,
  openWindowsNearbyShare,
  scanBluetoothDevices,
} from './bluetoothInstaller';
import { DuoLogExporter } from './logExporter';
import { APP_VERSION } from './updater';
import { DuoMdnsServer } from './mdnsServer';
import { getPwaHtml, getPwaManifestJson, getPwaServiceWorkerJs } from './pwaApp';
import { UsbAttachEvent, UsbHotplugMonitor } from './usbMonitor';
import { WifiDirectApSnapshot, WindowsWifiSoftAp } from './wifiSoftAp';
import { MusicLibrary, MusicTrack, transcodeDsdToWavFileAsync } from './musicScanner';
import { ANDROID_MESH_PROXY_PORT, DuoNetMesh, MeshMode, MeshSnapshot } from './netMesh';
import { BondingPairingStore } from './bonding/pairingStore';
import { isAdaptiveBondingEnabled } from './bonding/featureFlag';
import { getHostMonoUs, PtpClockServer } from './ptpClockServer';
import {
  applyTextDelta,
  getDisplayOrientation,
  getScreenBounds,
  getWin32CursorPos,
  getWindowsFocusedTextSnapshot,
  getWindowsMasterVolume,
  getWindowsTextInputFocused,
  InputTargetRect,
  isWin32CursorIBeam,
  keyEvent,
  mouseButton,
  mouseScroll,
  moveMouseNormalized,
  moveMouseRelative,
  rotatePrimaryDisplay,
  sendWakeOnLanPacket,
  setWindowsMasterMute,
  setWindowsMasterVolume,
  stepWindowsMasterVolume,
  triggerWinShortcut,
  typeUnicodeText,
  wakeWindowsDisplay,
  warmUpWin32Helper,
} from './win32Input';

export const HUB_PORT = 19840;
export const WEB_ALIAS_PORT = 8080;
export const ANDROID_MEDIA_PORT = 19841;
export const DISCOVERY_PORT = 19842;

export interface PeerInfo {
  peerId: string;
  connected: boolean;
  deviceName: string;
  os: 'android' | 'windows';
  screenWidth: number;
  screenHeight: number;
  refreshRate?: number;
  rotation: number; // 0, 1, 2, 3
  remoteIp: string;
  usbSerial?: string;
  hardwareSerial?: string;
  deviceModel?: string;
  androidHttpPort: number;
  meshProxyPort: number;
  transport: 'usb' | 'lan' | 'p2p' | 'cloud';
  displaySlot: number; // 2 = Monitor #2, 3 = Monitor #3, ...
  displayMode: 'mirror' | 'extend';
  projectMode: ProjectMode;
  audioSyncEnabled: boolean;
  audioSyncLagSkipped?: boolean;
  audioSyncLagReason?: string;
  audioSyncDriftMs?: number;
  audioSyncErrorUs?: number;
  audioSyncSkewPpm?: number;
  audioSyncPtpRttUs?: number;
  volumeLevel?: number;
  volumeMuted?: boolean;
  cachedTracks: Record<string, number>; // trackId -> 0..100
  clockOffsetMs: number;
  rttMs: number;
  netInterfaces: string[];
  estimatedMbps: number;
  accessibilityEnabled: boolean;
  accessibilitySettingsEnabled?: boolean;
  adbInputFallbackActive?: boolean;
  version?: string;
  connectedAt: number;
}

interface PeerConnection {
  info: PeerInfo;
  controlWs: WebSocket | null;
  videoWs: WebSocket | null;
  audioWs: WebSocket | null;
}

export interface FileTransferRecord {
  id: string;
  name: string;
  size: number;
  transferred: number;
  direction: 'outgoing' | 'incoming';
  status: 'queued' | 'transferring' | 'paused' | 'done' | 'error';
  localPath: string;
  speedBps: number;
  createdAt: number;
  error?: string;
  targetPeerId?: string;
}

export interface DiscoveredDevice {
  id: string; // peerId or deviceId or ip
  name: string;
  ip: string;
  port: number;
  os: 'android' | 'windows';
  mac?: string;
  hardwareSerial?: string;
  deviceModel?: string;
  transport?: 'usb' | 'lan' | 'p2p' | 'cloud';
  screenWidth: number;
  screenHeight: number;
  screenOn: boolean;
  online: boolean;
  connected: boolean;
  version?: string;
  duoInstalled?: boolean;
  firstSeenMs?: number;
  lastSeenMs: number;
}
export type DiscoveredAndroidDevice = DiscoveredDevice;

function getLocalNetworkInterfaces(): { ip: string; broadcast: string; name: string; mac: string }[] {
  const result: { ip: string; broadcast: string; name: string; mac: string }[] = [];
  const ifaces = os.networkInterfaces();
  for (const [name, entries] of Object.entries(ifaces)) {
    if (!entries) continue;
    const lower = name.toLowerCase();
    if (lower.includes('loopback') || lower.includes('vethernet') || lower.includes('wsl') || lower.includes('virtual')) {
      continue;
    }
    for (const entry of entries) {
      if (entry.family !== 'IPv4' || entry.internal) continue;
      if (entry.address.startsWith('169.254.')) continue;
      const ipParts = entry.address.split('.').map(Number);
      const maskParts = entry.netmask.split('.').map(Number);
      const bcastParts = ipParts.map((p, i) => (p | (~maskParts[i] & 255)) & 255);
      result.push({
        ip: entry.address,
        broadcast: bcastParts.join('.'),
        name,
        mac: entry.mac && entry.mac !== '00:00:00:00:00:00' ? entry.mac.toUpperCase() : '',
      });
    }
  }
  result.sort((a, b) => {
    const score = (x: { ip: string; name: string }) => {
      const n = x.name.toLowerCase();
      if (n.includes('wi-fi') || n.includes('wlan') || n.includes('ethernet')) return 0;
      if (x.ip.startsWith('192.168.')) return 1;
      if (x.ip.startsWith('10.')) return 2;
      return 3;
    };
    return score(a) - score(b);
  });
  return result;
}

function sanitizeFileName(raw: string): string {
  const base = path.basename(raw.replace(/[/\\:*?"<>|]/g, '_')).trim();
  return base || `file_${Date.now()}`;
}

function uniqueFilePath(dir: string, fileName: string): string {
  const ext = path.extname(fileName);
  const stem = path.basename(fileName, ext);
  let candidate = path.join(dir, fileName);
  let idx = 1;
  while (fs.existsSync(candidate)) {
    candidate = path.join(dir, `${stem} (${idx})${ext}`);
    idx++;
  }
  return candidate;
}

function normalizeRemoteIp(raw?: string): string {
  if (!raw) return '127.0.0.1';
  if (raw.startsWith('::ffff:')) return raw.slice(7);
  if (raw === '::1') return '127.0.0.1';
  return raw;
}

export class DuoHubServer {
  private server: http.Server;
  private webAliasServer: http.Server | null = null;
  private webAliasPort: number | null = null;
  private wssControl: WebSocketServer;
  private wssVideo: WebSocketServer;
  private wssAudio: WebSocketServer;
  private wssWeb: WebSocketServer;
  private wssRdp: WebSocketServer;
  private rdpTargetPort = 3389;
  private activeRdpSockets = new Set<WebSocket>();
  private udpSocket: dgram.Socket | null = null;
  private beaconTimer: NodeJS.Timeout | null = null;
  private mdnsServer: DuoMdnsServer;
  private ptpClockServer: PtpClockServer = new PtpClockServer();
  private softAp: WindowsWifiSoftAp;
  private usbMonitor: UsbHotplugMonitor;

  private localControls = new Set<WebSocket>();
  private localVideoSockets = new Map<string, WebSocket>(); // 'default' or peerId
  private localAudio: WebSocket | null = null;
  private localWebSource: WebSocket | null = null;
  private webViewers = new Set<WebSocket>();
  private pwaStreamConfig = { maxWidth: 1440, fps: 60, quality: 0.76 };
  private imeCheckTimers = new Map<string, NodeJS.Timeout[]>();
  private cursorProbeTimers = new Map<string, NodeJS.Timeout>();
  private imeSeq = 0;
  private clipboardPollTimer: NodeJS.Timeout | null = null;
  private lastSyncedClipboardText = '';
  private lastSyncedClipboardKey = '';
  private lastRemoteClipboardTs = 0;
  private clipboardHostedFiles = new Map<string, { filePath: string; name: string; mime: string; size: number }>();

  private guessMimeType(filePathOrName: string): string {
    const ext = path.extname(filePathOrName).toLowerCase();
    switch (ext) {
      case '.png': return 'image/png';
      case '.jpg':
      case '.jpeg': return 'image/jpeg';
      case '.webp': return 'image/webp';
      case '.gif': return 'image/gif';
      case '.bmp': return 'image/bmp';
      case '.apk': return 'application/vnd.android.package-archive';
      case '.exe':
      case '.msi': return 'application/octet-stream';
      case '.pdf': return 'application/pdf';
      case '.mp4': return 'video/mp4';
      case '.mp3': return 'audio/mpeg';
      case '.zip': return 'application/zip';
      case '.txt': return 'text/plain';
      default: return 'application/octet-stream';
    }
  }

  private getElectronClipboard() {
    return clipboard as unknown as {
      readBuffer: (format: string) => Buffer;
      readImage: () => Electron.NativeImage;
      writeImage: (img: Electron.NativeImage) => void;
      readText: () => string;
      writeText: (text: string) => void;
    };
  }

  private readWindowsClipboardFiles(): { files: string[]; mode: 'copy' | 'cut' } {
    if (process.platform !== 'win32') return { files: [], mode: 'copy' };
    try {
      const eClip = this.getElectronClipboard();
      const hdrop = eClip.readBuffer('CF_HDROP');
      if (!hdrop || hdrop.length <= 20) return { files: [], mode: 'copy' };
      const pFiles = hdrop.readUInt32LE(0);
      const fWide = hdrop.readUInt32LE(16) !== 0;
      if (pFiles < 20 || pFiles >= hdrop.length) return { files: [], mode: 'copy' };

      const raw = hdrop.subarray(pFiles);
      const parsed: string[] = [];
      if (fWide) {
        const decoded = raw.toString('utf16le');
        for (const part of decoded.split('\u0000')) {
          if (!part) break;
          parsed.push(part);
        }
      } else {
        const decoded = raw.toString('latin1');
        for (const part of decoded.split('\u0000')) {
          if (!part) break;
          parsed.push(part);
        }
      }
      const files = parsed.filter((p) => {
        try {
          return Boolean(p) && fs.existsSync(p) && fs.statSync(p).isFile();
        } catch {
          return false;
        }
      });
      if (files.length === 0) return { files: [], mode: 'copy' };
      let mode: 'copy' | 'cut' = 'copy';
      try {
        const eff = eClip.readBuffer('Preferred DropEffect');
        if (eff && eff.length >= 4 && (eff.readUInt32LE(0) & 2) !== 0) {
          mode = 'cut';
        }
      } catch {
        // default copy
      }
      return { files, mode };
    } catch {
      return { files: [], mode: 'copy' };
    }
  }

  private registerClipboardHostedFile(filePath: string, name?: string, mime?: string): {
    token: string;
    name: string;
    mime: string;
    size: number;
    downloadPath: string;
  } | null {
    try {
      const stat = fs.statSync(filePath);
      if (!stat.isFile()) return null;
      const safeName = name || path.basename(filePath);
      const resolvedMime = mime || this.guessMimeType(safeName);
      const token = crypto
        .createHash('sha1')
        .update(`${filePath}:${stat.size}:${stat.mtimeMs}`)
        .digest('hex')
        .slice(0, 16);
      if (this.clipboardHostedFiles.size > 60) {
        const oldestKey = this.clipboardHostedFiles.keys().next().value;
        if (oldestKey) this.clipboardHostedFiles.delete(oldestKey);
      }
      this.clipboardHostedFiles.set(token, {
        filePath,
        name: safeName,
        mime: resolvedMime,
        size: stat.size,
      });
      return {
        token,
        name: safeName,
        mime: resolvedMime,
        size: stat.size,
        downloadPath: `/api/clipboard/file/${token}`,
      };
    } catch {
      return null;
    }
  }

  private getClipboardStageDir(): string {
    const dir = path.join(this.downloadsDir, 'Clipboard');
    fs.mkdirSync(dir, { recursive: true });
    return dir;
  }

  private async downloadHttpToFile(urlStr: string, destPath: string): Promise<boolean> {
    try {
      const res = await fetch(urlStr, { signal: AbortSignal.timeout(30_000) });
      if (!res.ok || !res.body) return false;
      const arrBuf = await res.arrayBuffer();
      fs.writeFileSync(destPath, Buffer.from(arrBuf));
      return true;
    } catch {
      return false;
    }
  }

  private applyRemoteClipboardText(text: string, fromPeerId?: string): void {
    if (!text) return;
    const clipped = text.length > 524288 ? text.slice(0, 524288) : text;
    const key = `text:${crypto.createHash('sha1').update(clipped).digest('hex')}`;
    if (key === this.lastSyncedClipboardKey && Date.now() - this.lastRemoteClipboardTs < 1200) {
      return;
    }
    this.lastSyncedClipboardText = clipped;
    this.lastSyncedClipboardKey = key;
    this.lastRemoteClipboardTs = Date.now();
    try {
      clipboard.writeText(clipped);
    } catch {
      // ignore
    }
    // Fan-out to other connected peers (mesh clipboard sync)
    for (const [pid, p] of this.peers.entries()) {
      if (pid === fromPeerId) continue;
      this.sendToSpecificPeer(p, {
        type: 'clipboard_sync',
        kind: 'text',
        clipId: key,
        text: clipped,
        origin: fromPeerId || 'windows-host',
        ts: Date.now(),
      });
    }
  }

  private async applyRemoteClipboardPayload(
    msg: Record<string, unknown>,
    fromPeer?: PeerConnection
  ): Promise<void> {
    const fromPeerId = fromPeer?.info.peerId;
    const kind = String(msg.kind || (typeof msg.dataBase64 === 'string' && msg.dataBase64 ? 'image' : Array.isArray(msg.items) && msg.items.length > 0 ? 'files' : 'text'));
    const clipId = String(msg.clipId || '');
    if (clipId && clipId === this.lastSyncedClipboardKey && Date.now() - this.lastRemoteClipboardTs < 1500) {
      return;
    }

    if (kind === 'text') {
      const text = typeof msg.text === 'string' ? msg.text : '';
      if (text) this.applyRemoteClipboardText(text, fromPeerId);
      return;
    }

    const resolvePeerDownloadUrl = (downloadPath: string, sourceHttpBase?: string): string => {
      if (downloadPath.startsWith('http://') || downloadPath.startsWith('https://')) return downloadPath;
      if (sourceHttpBase && sourceHttpBase.startsWith('http')) {
        return `${sourceHttpBase.replace(/\/$/, '')}${downloadPath.startsWith('/') ? '' : '/'}${downloadPath}`;
      }
      if (fromPeer?.info.remoteIp) {
        const port = fromPeer.info.os === 'android' ? 19843 : HUB_PORT;
        return `http://${fromPeer.info.remoteIp}:${port}${downloadPath.startsWith('/') ? '' : '/'}${downloadPath}`;
      }
      return '';
    };

    if (kind === 'image') {
      try {
        let imgBuf: Buffer | null = null;
        if (typeof msg.dataBase64 === 'string' && msg.dataBase64.length > 0) {
          imgBuf = Buffer.from(msg.dataBase64, 'base64');
        } else if (typeof msg.downloadPath === 'string' && msg.downloadPath.length > 0) {
          const url = resolvePeerDownloadUrl(msg.downloadPath, typeof msg.sourceHttpBase === 'string' ? msg.sourceHttpBase : undefined);
          if (url) {
            const resp = await fetch(url, { signal: AbortSignal.timeout(20_000) });
            if (resp.ok) imgBuf = Buffer.from(await resp.arrayBuffer());
          }
        }
        if (!imgBuf || imgBuf.length === 0) return;
        const hash = crypto.createHash('sha1').update(imgBuf).digest('hex');
        const key = clipId || `image:${hash}`;
        if (key === this.lastSyncedClipboardKey && Date.now() - this.lastRemoteClipboardTs < 1500) return;
        this.lastSyncedClipboardKey = key;
        this.lastRemoteClipboardTs = Date.now();

        const img = nativeImage.createFromBuffer(imgBuf);
        if (!img.isEmpty()) {
          this.getElectronClipboard().writeImage(img);
        }
        const safeName = path.basename(String(msg.fileName || `duo-clip-${Date.now()}.png`)).replace(/[<>:"/\\|?*]/g, '_');
        const outPath = path.join(this.getClipboardStageDir(), safeName);
        fs.writeFileSync(outPath, imgBuf);
        const hosted = this.registerClipboardHostedFile(outPath, safeName, String(msg.mime || 'image/png'));

        // Fan-out image to ALL OTHER connected devices (mesh universal clipboard!)
        const primaryIp = getLocalNetworkInterfaces()[0]?.ip || '127.0.0.1';
        const fanPayload: Record<string, unknown> = {
          type: 'clipboard_sync',
          kind: 'image',
          clipId: key,
          fileName: safeName,
          mime: String(msg.mime || 'image/png'),
          size: imgBuf.length,
          origin: fromPeerId || 'windows-host',
          sourceHttpBase: `http://${primaryIp}:${HUB_PORT}`,
          downloadPath: hosted?.downloadPath || '',
          ts: Date.now(),
        };
        if (imgBuf.length <= 1_400_000) {
          fanPayload.dataBase64 = imgBuf.toString('base64');
        }
        for (const [pid, p] of this.peers.entries()) {
          if (pid === fromPeerId) continue;
          this.sendToSpecificPeer(p, fanPayload);
        }
        duoLogger.info('control', `Universal Clipboard synced image (${Math.round(imgBuf.length / 1024)} KB)`, { from: fromPeer?.info.deviceName || 'peer' });
      } catch (err) {
        duoLogger.warn('control', 'Failed to apply remote clipboard image', { err: err instanceof Error ? err.message : String(err) });
      }
      return;
    }

    if (kind === 'files' && Array.isArray(msg.items) && msg.items.length > 0) {
      try {
        const mode: 'copy' | 'cut' = msg.mode === 'cut' ? 'cut' : 'copy';
        const stageDir = this.getClipboardStageDir();
        const downloadedPaths: string[] = [];
        const hostedItems: Array<{ name: string; size: number; mime: string; downloadPath: string }> = [];
        const srcBase = typeof msg.sourceHttpBase === 'string' ? msg.sourceHttpBase : undefined;

        for (const rawItem of msg.items as Array<Record<string, unknown>>) {
          const itemName = path.basename(String(rawItem.name || `clip-${Date.now()}`)).replace(/[<>:"/\\|?*]/g, '_');
          const dlPath = String(rawItem.downloadPath || '');
          const url = dlPath ? resolvePeerDownloadUrl(dlPath, srcBase) : '';
          if (!url) continue;
          const destPath = path.join(stageDir, itemName);
          const ok = await this.downloadHttpToFile(url, destPath);
          if (ok) {
            downloadedPaths.push(destPath);
            const h = this.registerClipboardHostedFile(destPath, itemName, String(rawItem.mime || this.guessMimeType(itemName)));
            if (h) {
              hostedItems.push({ name: h.name, size: h.size, mime: h.mime, downloadPath: h.downloadPath });
            }
          }
        }
        if (downloadedPaths.length === 0) return;

        const key = clipId || `files:${mode}:${downloadedPaths.map((p) => path.basename(p)).join('|')}`;
        this.lastSyncedClipboardKey = key;
        this.lastRemoteClipboardTs = Date.now();

        // Put files directly onto native Windows CF_HDROP Clipboard (Ctrl+V works everywhere in Explorer/Zalo/Desktop!)
        await copyFilesToWindowsClipboard(downloadedPaths, mode);
        this.lastRemoteClipboardTs = Date.now();

        const primaryIp = getLocalNetworkInterfaces()[0]?.ip || '127.0.0.1';
        const fanPayload = {
          type: 'clipboard_sync',
          kind: 'files',
          mode,
          clipId: key,
          origin: fromPeerId || 'windows-host',
          sourceHttpBase: `http://${primaryIp}:${HUB_PORT}`,
          items: hostedItems,
          ts: Date.now(),
        };
        for (const [pid, p] of this.peers.entries()) {
          if (pid === fromPeerId) continue;
          this.sendToSpecificPeer(p, fanPayload);
        }
        duoLogger.info('control', `Universal Clipboard synced ${downloadedPaths.length} file(s) (${mode})`, {
          from: fromPeer?.info.deviceName || 'peer',
          files: downloadedPaths.map((p) => path.basename(p)),
        });
      } catch (err) {
        duoLogger.warn('control', 'Failed to apply remote clipboard files', { err: err instanceof Error ? err.message : String(err) });
      }
    }
  }

  private async pushCurrentClipboardToPeer(peer?: PeerConnection, force = false): Promise<void> {
    try {
      const eClip = this.getElectronClipboard();
      const primaryIp = getLocalNetworkInterfaces()[0]?.ip || '127.0.0.1';
      const baseUrl = `http://${primaryIp}:${HUB_PORT}`;

      // Priority 1: Native Windows Files / Apps / Folders (CF_HDROP Copy or Cut)
      const { files, mode } = this.readWindowsClipboardFiles();
      if (files.length > 0) {
        const items: Array<{ name: string; size: number; mime: string; downloadPath: string }> = [];
        const sigParts: string[] = [];
        for (const fp of files.slice(0, 20)) {
          const h = this.registerClipboardHostedFile(fp);
          if (h) {
            items.push({ name: h.name, size: h.size, mime: h.mime, downloadPath: h.downloadPath });
            sigParts.push(`${h.token}:${h.size}`);
          }
        }
        if (items.length > 0) {
          const key = `files:${mode}:${sigParts.join(',')}`;
          if (!force && key === this.lastSyncedClipboardKey) return;
          this.lastSyncedClipboardKey = key;
          const payload = {
            type: 'clipboard_sync',
            kind: 'files',
            mode,
            clipId: key,
            origin: 'windows-host',
            sourceHttpBase: baseUrl,
            items,
            ts: Date.now(),
          };
          if (peer) this.sendToSpecificPeer(peer, payload);
          else {
            if (this.peers.size > 0) this.broadcastToPeers(payload);
            if (this.localControls.size > 0) this.sendToLocal(payload);
          }
          return;
        }
      }

      // Priority 2: Native Clipboard Image (Screenshot, copied photo from Chrome/Paint/Zalo/Word...)
      const img = eClip.readImage();
      if (img && !img.isEmpty()) {
        const pngBuf = img.toPNG();
        if (pngBuf.length > 0) {
          const hash = crypto.createHash('sha1').update(pngBuf).digest('hex');
          const key = `image:${hash}`;
          if (!force && key === this.lastSyncedClipboardKey) return;
          this.lastSyncedClipboardKey = key;
          const fileName = `duo-clip-${hash.slice(0, 8)}.png`;
          const stagePath = path.join(this.getClipboardStageDir(), fileName);
          fs.writeFileSync(stagePath, pngBuf);
          const hosted = this.registerClipboardHostedFile(stagePath, fileName, 'image/png');
          const payload: Record<string, unknown> = {
            type: 'clipboard_sync',
            kind: 'image',
            clipId: key,
            fileName,
            mime: 'image/png',
            size: pngBuf.length,
            origin: 'windows-host',
            sourceHttpBase: baseUrl,
            downloadPath: hosted?.downloadPath || '',
            ts: Date.now(),
          };
          if (pngBuf.length <= 1_400_000) {
            payload.dataBase64 = pngBuf.toString('base64');
          }
          if (peer) this.sendToSpecificPeer(peer, payload);
          else {
            if (this.peers.size > 0) this.broadcastToPeers(payload);
            if (this.localControls.size > 0) this.sendToLocal(payload);
          }
          return;
        }
      }

      // Priority 3: Plain Text
      const raw = await Promise.resolve(clipboard.readText());
      const text = typeof raw === 'string' ? raw : '';
      if (!text) return;
      const clipped = text.length > 524288 ? text.slice(0, 524288) : text;
      const key = `text:${crypto.createHash('sha1').update(clipped).digest('hex')}`;
      if (!force && key === this.lastSyncedClipboardKey) return;
      this.lastSyncedClipboardText = clipped;
      this.lastSyncedClipboardKey = key;
      const payload = {
        type: 'clipboard_sync',
        kind: 'text',
        clipId: key,
        text: clipped,
        origin: 'windows-host',
        ts: Date.now(),
      };
      if (peer) {
        this.sendToSpecificPeer(peer, payload);
      } else {
        if (this.peers.size > 0) this.broadcastToPeers(payload);
        if (this.localControls.size > 0) this.sendToLocal(payload);
      }
    } catch {
      // ignore
    }
  }

  private scheduleClipboardPushAfterCopy(peer: PeerConnection): void {
    setTimeout(() => { void this.pushCurrentClipboardToPeer(peer, true); }, 90);
    setTimeout(() => { void this.pushCurrentClipboardToPeer(peer, true); }, 260);
  }

  private startClipboardSyncWatcher(): void {
    if (this.clipboardPollTimer) return;
    // Seed initial clipboard key so we don't blast old content on startup
    try {
      const { files, mode } = this.readWindowsClipboardFiles();
      if (files.length > 0) {
        this.lastSyncedClipboardKey = `files:${mode}:init:${files.join('|')}`;
      } else {
        const img = this.getElectronClipboard().readImage();
        if (img && !img.isEmpty()) {
          const hash = crypto.createHash('sha1').update(img.toPNG()).digest('hex');
          this.lastSyncedClipboardKey = `image:${hash}`;
        } else {
          const t = clipboard.readText();
          if (typeof t === 'string' && t) {
            this.lastSyncedClipboardText = t;
            this.lastSyncedClipboardKey = `text:${crypto.createHash('sha1').update(t).digest('hex')}`;
          }
        }
      }
    } catch {
      // ignore
    }
    this.clipboardPollTimer = setInterval(() => {
      if (this.peers.size === 0 && this.localControls.size === 0) return;
      if (Date.now() - this.lastRemoteClipboardTs < 1000) return;
      void this.pushCurrentClipboardToPeer(undefined, false);
    }, 500);
  }

  private schedulePeerImeFocusCheck(
    peer: PeerConnection,
    retrigger = true,
    tapPos?: { x: number; y: number } | null,
    textOnly = false
  ): void {
    warmUpWin32Helper();
    const pid = peer.info.peerId;
    const prev = this.imeCheckTimers.get(pid);
    if (prev) prev.forEach((t) => clearTimeout(t));

    // Capture exact physical cursor coordinate right after click for Windows Tablet Mode hit-testing
    const pos = textOnly ? null : (tapPos ?? getWin32CursorPos());
    let t1Sig: string | null = null;

    const runCheck = async (isFollowUp: boolean) => {
      try {
        // Use Per-Monitor-V2 cursor coordinates inside PowerShell for click checks (zero DPI mismatch!)
        const snap = textOnly
          ? await getWindowsFocusedTextSnapshot()
          : await getWindowsFocusedTextSnapshot(undefined, undefined, false, true);
        const sig = `${snap.active ? 1 : 0}|${snap.hasText ? 1 : 0}|${snap.isPassword ? 1 : 0}|${snap.selStart}:${snap.selEnd}|${snap.rectTop}:${snap.rectBottom}|${snap.text}`;
        // On follow-up (210ms), send ONLY if state or text actually changed (catches both late focus AND late blur!)
        if (isFollowUp && t1Sig !== null && sig === t1Sig) return;
        if (!isFollowUp) t1Sig = sig;
        this.imeSeq += 1;
        this.sendToSpecificPeer(peer, {
          type: 'remote_ime_state',
          active: snap.active,
          retrigger: snap.active && retrigger && !textOnly,
          textOnly,
          hasText: snap.hasText,
          isPassword: snap.isPassword,
          text: snap.isPassword ? '' : snap.text,
          selStart: snap.selStart,
          selEnd: snap.selEnd,
          rectLeft: snap.rectLeft,
          rectTop: snap.rectTop,
          rectRight: snap.rectRight,
          rectBottom: snap.rectBottom,
          seq: this.imeSeq,
        });
      } catch {
        // ignore
      }
    };

    if (textOnly) {
      const t = setTimeout(() => { void runCheck(false); }, 35);
      this.imeCheckTimers.set(pid, [t]);
      return;
    }

    const t1 = setTimeout(() => { void runCheck(false); }, 65);
    const t2 = setTimeout(() => { void runCheck(true); }, 215);
    this.imeCheckTimers.set(pid, [t1, t2]);
  }
  private pwaIconCache: Buffer | null = null;

  // True Multi-Device Peer Registry (supports Monitor #2, #3, ..., #N + Multi-Room Sync simultaneously!)
  private peers = new Map<string, PeerConnection>();
  private pendingPeerVideoSockets = new Map<string, WebSocket>();
  private pendingPeerAudioSockets = new Map<string, WebSocket>();
  private activePeerId: string | null = null;
  private activeAudioSourcePeerId: string | null = null;
  private syncPrepareTrackId: string = '';
  private syncReadyPeers = new Set<string>();
  private syncReadyResolve: (() => void) | null = null;
  private lastLocalAudioTxMs = 0;
  private lastVolumeLogMs = 0;
  private winVolumeSeq = 0;
  private usbSessionHostRole: 'none' | 'self' | 'peer' = 'none';
  private usbSessionHostName: string = '';
  private pendingUsbModeChooser = false;
  // Tracks peerIds / USB serials / hardware serials proactively disconnected by the user on either side.
  // Prevents UsbHotplugMonitor, Android's USB probe loop, and stale WebSocket retries from auto-reconnecting.
  private userDisconnectedAt = new Map<string, number>();
  private static readonly USER_DISCONNECT_LEGACY_GRACE_MS = 4500;
  private discoveredDevices = new Map<string, DiscoveredDevice>();
  private dismissedDeviceKeys = new Set<string>();
  private knownDevicesPath = path.join(os.homedir(), '.duo-known-devices.json');

  // Global Cloud Relay uplink sockets
  private relayControl: WebSocket | null = null;
  private relayVideo: WebSocket | null = null;
  private relayAudio: WebSocket | null = null;
  private relayRoomKey = '';
  private internetGateEnabled = false;
  private internetGateToken = '';

  public readonly musicLibrary: MusicLibrary;
  public downloadsDir: string;
  public readonly dsdCacheDir: string;
  public readonly netMesh: DuoNetMesh;
  public readonly bondingPairing: BondingPairingStore;
  private authStore?: WindowsAuthStore;
  private transfers = new Map<string, FileTransferRecord>();
  private androidTracks = new Map<string, MusicTrack[]>(); // peerId -> tracks
  private droppedVideoFrames = 0;
  private onStateChanged?: () => void;
  private extendedRectResolver?: (peerId: string) => InputTargetRect | undefined;
  private secureDesktopInputInterceptor?: (msg: Record<string, unknown>) => boolean;
  private displayManager?: ExtendedDisplayManager;
  private onPeerDisconnectedCb?: (peerId: string) => void;
  private logExporter?: DuoLogExporter;
  private onIncomingInstallerOffer?: (offer: InstallerPushOffer) => void;
  private pendingInstallerOffers = new Map<string, InstallerPushOffer>();
  private lastAudioDropWarnTs = 0;
  private adbFallbackLastPing = new Map<string, number>();
  private kvm: KvmController;

  private dispatchAdbFallbackInput(peer: PeerConnection, msg: Record<string, unknown>): void {
    void injectAndroidInputViaAdb(
      peer.info.usbSerial || peer.info.remoteIp,
      msg,
      peer.info.screenWidth,
      peer.info.screenHeight
    ).then((ok) => {
      if (!ok) return;
      const now = Date.now();
      const changed = !peer.info.adbInputFallbackActive;
      peer.info.adbInputFallbackActive = true;
      if (changed) this.emitPeersState();
      const lastPing = this.adbFallbackLastPing.get(peer.info.peerId) || 0;
      if (changed || now - lastPing > 10_000) {
        this.adbFallbackLastPing.set(peer.info.peerId, now);
        this.sendToSpecificPeer(peer, { type: 'kvm_adb_fallback_active', active: true });
      }
    });
  }

  public setRdpBridgePort(port: number): void {
    if (Number.isFinite(port) && port > 0 && port <= 65535) {
      this.rdpTargetPort = Math.round(port);
    }
  }

  public setInternetAccessGate(enabled: boolean, token: string, kickActive = false): void {
    this.internetGateEnabled = enabled;
    this.internetGateToken = token;
    if (kickActive) {
      for (const rws of Array.from(this.activeRdpSockets)) {
        try { rws.close(4001, 'Access rotated'); } catch { /* ignore */ }
      }
      this.activeRdpSockets.clear();
      for (const [pid, conn] of Array.from(this.peers.entries())) {
        if (conn.info.transport === 'cloud') {
          try { conn.controlWs?.close(); } catch { /* ignore */ }
          try { conn.videoWs?.close(); } catch { /* ignore */ }
          try { conn.audioWs?.close(); } catch { /* ignore */ }
          this.unregisterPeer(pid);
        }
      }
    }
  }

  private isTunneledInternetRequest(req: http.IncomingMessage): boolean {
    const host = String(req.headers.host || '').toLowerCase();
    return Boolean(
      req.headers['cf-connecting-ip'] ||
        req.headers['cf-ray'] ||
        host.endsWith('.trycloudflare.com')
    );
  }

  private isAuthorizedInternetRequest(req: http.IncomingMessage, parsed: URL): boolean {
    if (!this.isTunneledInternetRequest(req)) return true;
    if (!this.internetGateEnabled || !this.internetGateToken) return false;
    const supplied =
      parsed.searchParams.get('itoken') ||
      String(req.headers['x-duo-internet-token'] || '').trim();
    return Boolean(supplied && supplied === this.internetGateToken);
  }

  public setDisplayManager(dm: ExtendedDisplayManager): void {
    this.displayManager = dm;
    dm.setExtendCursorHandler((peerId, payload) => {
      const p = this.peers.get(peerId);
      if (p) {
        this.sendToSpecificPeer(p, {
          type: 'kvm_cursor',
          visible: payload.visible,
          nx: payload.nx,
          ny: payload.ny,
          shape: payload.shape,
          scale: payload.scale,
          extendOverlay: true,
        });
      }
    });
  }

  public setPeerDisconnectedHandler(cb: (peerId: string) => void): void {
    this.onPeerDisconnectedCb = cb;
  }

  private peerLiveStats = new Map<string, { liveFps: number; streamWidth: number; streamHeight: number; updatedAt: number }>();

  public async getDisplayLayoutNodes(): Promise<DisplayNode[]> {
    if (!this.displayManager) return [];
    const peers = this.getPeers();
    const nodes = await this.displayManager.buildDisplayLayout(peers);
    const now = Date.now();
    return nodes.map((n) => {
      const st = this.peerLiveStats.get(n.deviceId);
      const fresh = st && now - st.updatedAt < 4500 ? st : undefined;
      return {
        ...n,
        liveFps: fresh?.liveFps,
        streamWidth: fresh?.streamWidth,
        streamHeight: fresh?.streamHeight,
      };
    });
  }

  public async setDisplayMinFps(
    deviceId: string,
    minFps: number
  ): Promise<{ ok: boolean; deviceId: string; minFps: number; nodes: DisplayNode[] }> {
    const res = this.displayManager
      ? this.displayManager.setDisplayMinFps(deviceId, minFps)
      : { ok: false, deviceId, minFps };
    const nodes = await this.broadcastDisplayLayout();
    this.sendToLocal({ type: 'display_min_fps', deviceId, minFps: res.minFps });
    return { ...res, nodes };
  }

  public async broadcastDisplayLayout(): Promise<DisplayNode[]> {
    const nodes = await this.getDisplayLayoutNodes();
    this.kvm.updateLayout(nodes);
    const kvmState = this.kvm.getStatus();
    const payload = { type: 'display_layout_state', nodes, displays: nodes, kvm: kvmState };
    this.sendToLocal(payload);
    for (const p of this.peers.values()) {
      this.sendToSpecificPeer(p, payload);
    }
    return nodes;
  }

  public getKvmStatus(): KvmFocusState {
    return this.kvm.getStatus();
  }

  public focusKvmPeer(peerId: string | null): KvmFocusState {
    this.kvm.focusPeer(peerId);
    return this.kvm.getStatus();
  }

  public setKvmMouseSpeed(speed: number, peerId?: string): number {
    return this.kvm.setMouseSpeed(speed, peerId);
  }

  public getKvmMouseSpeed(peerId?: string): number {
    return this.kvm.getMouseSpeed(peerId);
  }

  public getKvmMouseSettings(): KvmMouseSettings {
    return this.kvm.getMouseSettings();
  }

  public setKvmMouseSettings(settings: Partial<KvmMouseSettings>): KvmMouseSettings {
    return this.kvm.setMouseSettings(settings);
  }

  public startLearnKvmButton(cb: (res: { buttonId: string; label: string } | null) => void): void {
    this.kvm.startLearnButton(cb);
  }

  public stopLearnKvmButton(): void {
    this.kvm.stopLearnButton();
  }

  public async identifyAllDisplays(durationMs = 3000): Promise<DisplayNode[]> {
    const nodes = await this.getDisplayLayoutNodes();
    if (this.displayManager) {
      await this.displayManager.showIdentifyOverlays(nodes, durationMs);
    }
    for (const p of this.peers.values()) {
      const node = nodes.find((n) => n.deviceId === p.info.peerId);
      this.sendToSpecificPeer(p, {
        type: 'identify_display',
        displayIndex: node?.displayIndex ?? p.info.displaySlot,
        customName: node?.customName || p.info.deviceName,
        deviceName: p.info.deviceName,
        width: node?.width ?? p.info.screenWidth,
        height: node?.height ?? p.info.screenHeight,
        refreshRate: node?.refreshRate ?? 60,
        durationMs,
      });
    }
    duoLogger.info('project', `Identify overlay triggered across ${nodes.length} displays (${durationMs}ms)`);
    return nodes;
  }

  public setIncomingInstallerOfferHandler(cb: (offer: InstallerPushOffer) => void): void {
    this.onIncomingInstallerOffer = cb;
  }

  public getPendingInstallerOffer(offerId: string): InstallerPushOffer | undefined {
    return this.pendingInstallerOffers.get(offerId);
  }

  public clearPendingInstallerOffer(offerId: string): void {
    this.pendingInstallerOffers.delete(offerId);
  }

  private handleReceivedInstallerOffer(raw: Partial<InstallerPushOffer>, fallbackIp: string): InstallerPushOffer | null {
    if (!raw || !raw.offerId) return null;
    if (this.pendingInstallerOffers.has(raw.offerId)) {
      return this.pendingInstallerOffers.get(raw.offerId)!;
    }
    const offer: InstallerPushOffer = {
      offerId: String(raw.offerId),
      fromDeviceName: String(raw.fromDeviceName || 'DUO Device'),
      fromOs: raw.fromOs === 'android' ? 'android' : 'windows',
      fromIp: String(raw.fromIp || fallbackIp || ''),
      fromPort: Number(raw.fromPort || (raw.fromOs === 'android' ? 19843 : HUB_PORT)),
      targetOs: 'windows',
      version: String(raw.version || '3.5.0'),
      fileName: String(raw.fileName || `DUO-Setup-${raw.version || '3.5.0'}.exe`),
      sizeBytes: Number(raw.sizeBytes || 0),
      downloadUrl: String(raw.downloadUrl || ''),
      fallbackUrl: String(
        raw.fallbackUrl ||
          `https://github.com/doanlongarx/duo-remote/releases/download/v${raw.version || '3.5.0'}/DUO-Setup-${raw.version || '3.5.0'}.exe`
      ),
      createdAt: Number(raw.createdAt || Date.now()),
    };
    this.pendingInstallerOffers.set(offer.offerId, offer);
    duoLogger.info('system', `Incoming installer push offer from ${offer.fromDeviceName} (${offer.fileName})`, {
      offerId: offer.offerId,
      fromIp: offer.fromIp,
    });
    this.sendToLocal({ type: 'installer_push_offer', offer });
    this.onIncomingInstallerOffer?.(offer);
    return offer;
  }

  /**
   * Sends a consent-based installer push offer to a target Windows or Android device.
   * The target device displays a prompt/notification; the file is ONLY downloaded & opened when the user agrees!
   */
  public async pushInstallerOfferToDevice(opts: {
    targetIp: string;
    targetOs: 'android' | 'windows';
    targetPort?: number;
    peerId?: string;
    allowAdbBrowserFallback?: boolean;
  }): Promise<{ ok: boolean; delivered: boolean; channel: string; offer: InstallerPushOffer; error?: string }> {
    // 1. Live WebSocket control channel if already connected to this Windows Hub
    const peer =
      (opts.peerId && this.peers.get(opts.peerId)) ||
      Array.from(this.peers.values()).find((p) => p.info.remoteIp === opts.targetIp);
    const isUsbTarget = peer?.info.transport === 'usb' || opts.targetIp === '127.0.0.1';
    const ifaces = getLocalNetworkInterfaces();
    const hostIp = isUsbTarget ? '127.0.0.1' : (ifaces[0]?.ip || '127.0.0.1');
    const offer = buildInstallerOffer({ fromIp: hostIp, fromPort: HUB_PORT, targetOs: opts.targetOs });

    if (peer) {
      this.sendToSpecificPeer(peer, { type: 'installer_push_offer', offer });
    }

    // 2. Direct HTTP POST /api/installer/offer (:19843 for Android Peer Hub, :19840 for Windows Hub)
    const targetPort = opts.targetPort || (opts.targetOs === 'android' ? 19843 : HUB_PORT);
    const httpRes = await postInstallerOfferHttp(opts.targetIp, targetPort, offer);
    if (httpRes.delivered) {
      this.sendToLocal({
        type: 'installer_push_status',
        offerId: offer.offerId,
        targetIp: opts.targetIp,
        targetOs: opts.targetOs,
        fileName: offer.fileName,
        status: 'sent',
        message: `Đã gửi thông báo cài đặt ${offer.fileName} tới ${opts.targetIp} — đang chờ thiết bị đồng ý.`,
      });
      return { ok: true, delivered: true, channel: 'http', offer };
    }

    // 3. UDP direct offer packet on :19842 (for devices waking up / Peer Hub starting)
    try {
      const udpBuf = Buffer.from(JSON.stringify({ magic: 'DUO_INSTALL_OFFER_V1', offer }));
      if (this.udpSocket && opts.targetIp && opts.targetIp !== '127.0.0.1') {
        this.udpSocket.send(udpBuf, DISCOVERY_PORT, opts.targetIp);
      }
    } catch {
      // ignore
    }

    // 4. For brand-new Android devices without DUO installed yet: open consent landing page in browser if ADB reachable
    if (opts.targetOs === 'android' && opts.allowAdbBrowserFallback !== false) {
      const pageUrl = `http://${hostIp}:${HUB_PORT}/install?from=${encodeURIComponent(os.hostname())}&offer=${encodeURIComponent(offer.offerId)}`;
      const adbPrompt = await checkAndPromptInstallViaAdb(opts.targetIp, pageUrl);
      if (adbPrompt.prompted) {
        duoLogger.info('system', `Opened consent-based installer page on fresh Android ${opts.targetIp}`);
        this.sendToLocal({
          type: 'installer_push_status',
          offerId: offer.offerId,
          targetIp: opts.targetIp,
          targetOs: opts.targetOs,
          fileName: offer.fileName,
          status: 'browser_prompt',
          message: `Đã mở trang xác nhận tải ${offer.fileName} trên trình duyệt ${opts.targetIp} — chờ người dùng bấm Đồng ý.`,
        });
        return { ok: true, delivered: true, channel: 'adb_browser_prompt', offer };
      }
    }

    if (peer) {
      this.sendToLocal({
        type: 'installer_push_status',
        offerId: offer.offerId,
        targetIp: opts.targetIp,
        targetOs: opts.targetOs,
        fileName: offer.fileName,
        status: 'sent',
        message: `Đã gửi thông báo cài đặt ${offer.fileName} qua WebSocket tới ${opts.targetIp}.`,
      });
      return { ok: true, delivered: true, channel: 'ws', offer };
    }

    const installUrl = `http://${hostIp}:${HUB_PORT}/install`;
    this.sendToLocal({
      type: 'installer_push_status',
      offerId: offer.offerId,
      targetIp: opts.targetIp,
      targetOs: opts.targetOs,
      fileName: offer.fileName,
      status: 'pending_manual_url',
      message: `Đã gửi tín hiệu đánh thức tới ${opts.targetIp}. Nếu máy chưa cài DUO, hãy mở ${installUrl} trên máy đó để đồng ý tải ${offer.fileName}.`,
    });
    return {
      ok: true,
      delivered: false,
      channel: 'udp_only',
      offer,
      error: httpRes.error,
    };
  }

  public setExtendedRectResolver(resolver: (peerId: string) => InputTargetRect | undefined): void {
    this.extendedRectResolver = resolver;
  }

  public setSecureDesktopInputInterceptor(interceptor: (msg: Record<string, unknown>) => boolean): void {
    this.secureDesktopInputInterceptor = interceptor;
  }

  public setLogExporter(exporter: DuoLogExporter): void {
    this.logExporter = exporter;
    exporter.setPeerLogFetcher(() => this.fetchConnectedPeerLogs());
  }

  public async fetchConnectedPeerLogs(): Promise<
    { deviceName: string; ip: string; os: string; text: string; errorCount: number; warnCount: number }[]
  > {
    const results: { deviceName: string; ip: string; os: string; text: string; errorCount: number; warnCount: number }[] = [];
    const peers = this.getPeers();
    await Promise.all(
      peers.map(async (p) => {
        if (!p.remoteIp || p.remoteIp === 'global-relay') return;
        if (p.remoteIp === '127.0.0.1' && p.transport !== 'usb') return;
        const port = p.os === 'android' ? p.meshProxyPort || 19843 : HUB_PORT;
        try {
          const res = await fetch(`http://${p.remoteIp}:${port}/api/logs?limit=250`, {
            signal: AbortSignal.timeout(3000),
          });
          if (!res.ok) return;
          const json = (await res.json()) as {
            device?: string;
            os?: string;
            logs?: Array<{ ts: number; level: string; category: string; message: string; detail?: string; data?: Record<string, unknown> }>;
          };
          const logs = Array.isArray(json.logs) ? json.logs : [];
          let errorCount = 0;
          let warnCount = 0;
          const lines = logs.map((e) => {
            if (e.level === 'error') errorCount++;
            if (e.level === 'warn') warnCount++;
            const d = new Date(e.ts || Date.now());
            const pad = (n: number, l = 2) => String(n).padStart(l, '0');
            const tsStr = `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`;
            const extra = e.detail ? ` | ${e.detail}` : e.data ? ` | ${JSON.stringify(e.data)}` : '';
            return `[${tsStr}] [${String(e.level || 'info').toUpperCase()}] [${e.category || 'system'}] ${e.message || ''}${extra}`;
          });
          results.push({
            deviceName: json.device || p.deviceName,
            ip: p.remoteIp,
            os: json.os || p.os,
            text: lines.join('\n') || '(no logs)',
            errorCount,
            warnCount,
          });
        } catch {
          // non-fatal if peer port temporarily unreachable
        }
      })
    );
    return results;
  }

  constructor(onStateChanged?: () => void, authStore?: WindowsAuthStore) {
    this.onStateChanged = onStateChanged;
    this.authStore = authStore;
    this.musicLibrary = new MusicLibrary();
    const savedDownloads = authStore?.getCustomDownloadsDir?.() || '';
    this.downloadsDir = savedDownloads || path.join(os.homedir(), 'Downloads', 'DUO');
    this.dsdCacheDir = path.join(os.tmpdir(), 'duo_dsd_pcm_cache');
    try {
      fs.mkdirSync(this.downloadsDir, { recursive: true });
    } catch {
      this.downloadsDir = path.join(os.homedir(), 'Downloads', 'DUO');
      fs.mkdirSync(this.downloadsDir, { recursive: true });
    }
    fs.mkdirSync(this.dsdCacheDir, { recursive: true });
    this.loadKnownDevices();

    this.netMesh = new DuoNetMesh((snap) => {
      this.sendToLocal({ type: 'mesh_state', mesh: snap });
    });

    const bondingDataDir = path.join(os.homedir(), '.duo-bonding');
    this.bondingPairing = new BondingPairingStore(bondingDataDir, (prompt) => {
      this.sendToLocal({ type: 'bonding_pair_prompt', prompt });
    });

    this.kvm = new KvmController({
      sendToPeer: (peerId, msg) => {
        const p = this.peers.get(peerId);
        if (!p) return;
        this.sendToSpecificPeer(p, msg);
        // Seamless ADB fallback for KVM Mouse & Keyboard when Android AccessibilityService is OS-unbound
        // (e.g. Android 9 CR FGSA DEAD / HarmonyOS / MIUI delayed bind) — keeps KVM 100% functional with ZERO nag!
        if (
          p.info.os === 'android' &&
          !p.info.accessibilityEnabled &&
          p.info.transport !== 'cloud' &&
          msg.type === 'kvm_input' &&
          !(msg.kind === 'mouse_move' && !msg.dragging)
        ) {
          this.dispatchAdbFallbackInput(p, msg);
        }
      },
      getPeerOs: (peerId) => this.peers.get(peerId)?.info.os,
      onFocusChanged: (kvmState) => {
        this.sendToLocal({ type: 'kvm_focus_state', kvm: kvmState });
      },
    });

    // Forward every live log entry to Windows renderer Logs tab in real time
    duoLogger.subscribe((entry) => {
      this.sendToLocal({ type: 'log_entry', entry });
    });

    this.wssControl = new WebSocketServer({ noServer: true, perMessageDeflate: false });
    this.wssVideo = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 16 * 1024 * 1024 });
    this.wssAudio = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 1024 * 1024 });
    this.wssWeb = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 8 * 1024 * 1024 });
    this.wssRdp = new WebSocketServer({ noServer: true, perMessageDeflate: false, maxPayload: 4 * 1024 * 1024 });

    this.server = http.createServer((req, res) => this.handleHttp(req, res));
    this.server.on('connection', (socket) => {
      socket.setNoDelay(true);
      socket.setKeepAlive(true, 10000);
    });

    const handleUpgradeReq = (req: http.IncomingMessage, socket: import('net').Socket | import('stream').Duplex, head: Buffer) => {
      if ('setNoDelay' in socket && typeof socket.setNoDelay === 'function') {
        socket.setNoDelay(true);
      }
      const parsed = new URL(req.url || '/', `http://localhost:${HUB_PORT}`);
      const isInternetTunnel = this.isTunneledInternetRequest(req);
      if (!this.isAuthorizedInternetRequest(req, parsed)) {
        try {
          socket.write('HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n');
        } catch { /* ignore */ }
        socket.destroy();
        return;
      }
      const role = !isInternetTunnel && parsed.searchParams.get('role') === 'local' ? 'local' : 'peer';
      const cfIp = String(req.headers['cf-connecting-ip'] || '').trim();
      const remoteIp = isInternetTunnel ? (cfIp || 'internet-tunnel') : normalizeRemoteIp(req.socket.remoteAddress);
      const paramPeerId = parsed.searchParams.get('peerId') || parsed.searchParams.get('clientId') || '';
      const paramOs: 'android' | 'windows' = parsed.searchParams.get('os') === 'windows' ? 'windows' : 'android';

      if (parsed.pathname === '/ws/control') {
        const connectMode: 'manual' | 'auto' | 'legacy' =
          parsed.searchParams.get('auto') === '1'
            ? 'auto'
            : parsed.searchParams.get('manual') === '1'
              ? 'manual'
              : 'legacy';
        this.wssControl.handleUpgrade(req, socket, head, (ws) =>
          this.handleControlSocket(ws, role, remoteIp, paramPeerId, paramOs, isInternetTunnel, connectMode)
        );
      } else if (parsed.pathname === '/ws/video') {
        this.wssVideo.handleUpgrade(req, socket, head, (ws) =>
          this.handleVideoSocket(ws, role, remoteIp, paramPeerId)
        );
      } else if (parsed.pathname === '/ws/audio') {
        this.wssAudio.handleUpgrade(req, socket, head, (ws) =>
          this.handleAudioSocket(ws, role, remoteIp, paramPeerId)
        );
      } else if (parsed.pathname === '/ws/web') {
        this.wssWeb.handleUpgrade(req, socket, head, (ws) =>
          this.handleWebSocket(ws, parsed, remoteIp)
        );
      } else if (parsed.pathname === '/ws/rdp') {
        this.wssRdp.handleUpgrade(req, socket, head, (ws) =>
          this.handleRdpTunnelSocket(ws, remoteIp)
        );
      } else {
        socket.destroy();
      }
    };

    this.server.on('upgrade', handleUpgradeReq);

    this.mdnsServer = new DuoMdnsServer(HUB_PORT);
    this.softAp = new WindowsWifiSoftAp(HUB_PORT, (snap) => {
      this.sendToLocal({ type: 'softap_state', softAp: snap });
    });
    this.usbMonitor = new UsbHotplugMonitor({
      httpPort: HUB_PORT,
      hasUsbPeerConnected: (serial: string) => {
        const usbPeers = Array.from(this.peers.values()).filter((p) => p.info.transport === 'usb' && p.info.connected);
        if (usbPeers.length === 0) return false;
        if (serial && usbPeers.some((p) => p.info.usbSerial === serial)) return true;
        // Match by mapped port if serial wasn't reported explicitly yet
        const mapped = getUsbPortMapping(serial);
        if (mapped && usbPeers.some((p) => p.info.meshProxyPort === mapped.localHubPort)) return true;
        return usbPeers.length >= Math.max(1, getAllUsbPortMappings().length);
      },
      isHostLocked: () => this.usbSessionHostRole !== 'none' || this.peers.size > 0,
      onTopologyChanged: () => {
        if (this.peers.size === 0 && getAllUsbPortMappings().length === 0 && this.usbSessionHostRole !== 'none') {
          this.usbSessionHostRole = 'none';
          this.usbSessionHostName = '';
        }
        this.emitNetworkConnectivitySnapshot(true);
      },
      onUsbSerialUnplugged: (serial: string) => {
        const tokens: Array<string | undefined> = [serial];
        const norm = serial.trim().toLowerCase();
        for (const dev of this.discoveredDevices.values()) {
          if ((dev.hardwareSerial || '').trim().toLowerCase() === norm) {
            tokens.push(dev.id);
          }
        }
        this.clearUserDisconnected(tokens);
      },
      onEvent: (ev: UsbAttachEvent) => {
        this.emitNetworkConnectivitySnapshot(true);
        // Once ANY Host has already been chosen (or Windows already serves active peers), any newly plugged
        // USB/Type-C device automatically joins silently as a Secondary Display with ZERO re-prompting!
        if (this.usbSessionHostRole !== 'none' || this.peers.size > 0) {
          if (this.usbSessionHostRole === 'none') {
            this.usbSessionHostRole = 'self';
            this.usbSessionHostName = os.hostname();
          }
          if (ev.serial) this.usbMonitor.markHandled(ev.serial);
          duoLogger.info(
            'network',
            `USB/Type-C ${ev.model || ev.serial} auto-assigned as Secondary Display (Host locked: ${this.usbSessionHostName || this.usbSessionHostRole})`
          );
          const claimedRole = this.usbSessionHostRole === 'peer' ? 'host_by_peer' : 'host_by_windows';
          this.broadcastToPeers(
            { type: 'usb_role_claimed', role: claimedRole, hostName: this.usbSessionHostName || os.hostname() },
            false
          );
          if (ev.status === 'prompting_connect') {
            this.sendToLocal({
              type: 'usb_device_event',
              event: { ...ev, status: 'auto_secondary' },
              autoSecondary: true,
            });
            return;
          }
          if (ev.status === 'connected') {
            this.sendToLocal({ type: 'usb_device_event', event: ev, autoSecondary: true });
            return;
          }
        }
        this.sendToLocal({ type: 'usb_device_event', event: ev });
        // Also nudge any already-connected local USB peer control socket if prompting connect
        if (ev.status === 'prompting_connect') {
          for (const p of this.peers.values()) {
            if (p.info.transport === 'usb' && p.controlWs?.readyState === WebSocket.OPEN) {
              this.sendToSpecificPeer(p, {
                type: 'usb_connect_prompt',
                hostName: os.hostname(),
                hostIp: '127.0.0.1',
                usbSerial: ev.serial,
              });
            }
          }
        }
      },
    });
    this.setupWebAliasServer(handleUpgradeReq);
  }

  private setupWebAliasServer(
    onUpgrade: (req: http.IncomingMessage, socket: import('net').Socket | import('stream').Duplex, head: Buffer) => void
  ): void {
    try {
      const alias = http.createServer((req, res) => this.handleHttp(req, res));
      alias.on('connection', (socket) => {
        socket.setNoDelay(true);
        socket.setKeepAlive(true, 10000);
      });
      alias.on('upgrade', onUpgrade);
      alias.on('error', () => {
        // Port 8080 may be in use on some systems — :19840 always remains primary
        this.webAliasPort = null;
        this.webAliasServer = null;
      });
      alias.listen(WEB_ALIAS_PORT, '0.0.0.0', () => {
        this.webAliasServer = alias;
        this.webAliasPort = WEB_ALIAS_PORT;
        this.softAp.setWebAliasPort(WEB_ALIAS_PORT);
        duoLogger.info('network', `Web PWA & mDNS alias active on :${WEB_ALIAS_PORT} (http://duo.local:${WEB_ALIAS_PORT})`);
      });
    } catch {
      this.webAliasPort = null;
    }
  }

  public async start(): Promise<void> {
    if (!isAdaptiveBondingEnabled()) {
      await this.netMesh.start();
    }
    const ifaces = getLocalNetworkInterfaces();
    this.netMesh.refreshWindowsNode(ifaces[0]?.ip || '127.0.0.1');
    this.startClipboardSyncWatcher();
    warmUpWin32Helper();

    return new Promise((resolve, reject) => {
      const onStartError = (err: Error) => {
        reject(err);
      };
      this.server.once('error', onStartError);
      this.server.listen(HUB_PORT, '0.0.0.0', () => {
        this.server.removeListener('error', onStartError);
        this.server.on('error', (err) => {
          duoLogger.error('network', `Hub HTTP server error: ${err.message}`);
        });
        duoLogger.info('system', `DUO Hub started on :${HUB_PORT}`, { primaryIp: ifaces[0]?.ip || '127.0.0.1' });
        this.startDiscoveryBeacon();
        this.mdnsServer.start();
        this.ptpClockServer.start();
        this.usbMonitor.start();
        this.startNetworkConnectivityMonitor();
        resolve();
      });
    });
  }

  private netStatusTimer: NodeJS.Timeout | null = null;
  private lastHasExternalNetwork: boolean | null = null;
  private lastUsbAttachedCount: number = -1;

  public getNetworkConnectivitySnapshot(): {
    hasExternalNetwork: boolean;
    softApActive: boolean;
    activeInterfaces: string[];
    usbAttachedCount: number;
    usbSessionHostRole: 'none' | 'self' | 'peer';
  } {
    const softApActive = Boolean(this.softAp?.getSnapshot().active);
    const activeInterfaces: string[] = [];
    const nics = os.networkInterfaces();
    for (const [name, list] of Object.entries(nics)) {
      if (!list) continue;
      if (/wintun|loopback|vethernet|wsl|hyper-v|vmware|virtualbox|duo-vps|tailscale|zerotier/i.test(name)) {
        continue;
      }
      for (const entry of list) {
        if (entry.family !== 'IPv4' || entry.internal) continue;
        const ip = entry.address;
        if (ip.startsWith('127.') || ip.startsWith('169.254.')) continue;
        // 192.168.137.x is our own Windows HotspotSync / ICS SoftAP subnet — not an external router/WAN!
        if (ip.startsWith('192.168.137.')) continue;
        if (ip.startsWith('10.250.') || ip.startsWith('10.251.')) continue;
        activeInterfaces.push(`${name} (${ip})`);
      }
    }
    const usbPeerCount = Array.from(this.peers.values()).filter((p) => p.info.transport === 'usb').length;
    const usbAttachedCount = Math.max(getAllUsbPortMappings().length, usbPeerCount);
    return {
      hasExternalNetwork: activeInterfaces.length > 0,
      softApActive,
      activeInterfaces,
      usbAttachedCount,
      usbSessionHostRole: this.usbSessionHostRole,
    };
  }

  private emitNetworkConnectivitySnapshot(force = false): void {
    const snap = this.getNetworkConnectivitySnapshot();
    if (
      force ||
      this.lastHasExternalNetwork !== snap.hasExternalNetwork ||
      this.lastUsbAttachedCount !== snap.usbAttachedCount
    ) {
      this.lastHasExternalNetwork = snap.hasExternalNetwork;
      this.lastUsbAttachedCount = snap.usbAttachedCount;
      this.sendToLocal({ type: 'network_status', ...snap });
    }
  }

  private lockWindowsAsHost(reason: string): void {
    if (this.usbSessionHostRole !== 'none') return;
    this.usbSessionHostRole = 'self';
    this.usbSessionHostName = os.hostname();
    duoLogger.info('network', `USB/Type-C HOST auto-locked to THIS Windows PC (${this.usbSessionHostName}) [${reason}]`);
    this.broadcastToPeers(
      { type: 'usb_role_claimed', role: 'host_by_windows', hostName: this.usbSessionHostName },
      false
    );
    this.sendToLocal({ type: 'usb_role_claimed', role: 'host_by_windows', hostName: this.usbSessionHostName });
  }

  private startNetworkConnectivityMonitor(): void {
    if (this.netStatusTimer) return;
    setTimeout(() => this.emitNetworkConnectivitySnapshot(true), 1200);
    this.netStatusTimer = setInterval(() => this.emitNetworkConnectivitySnapshot(false), 3500);
  }

  public stop(): void {
    if (this.beaconTimer) clearInterval(this.beaconTimer);
    if (this.clipboardPollTimer) {
      clearInterval(this.clipboardPollTimer);
      this.clipboardPollTimer = null;
    }
    if (this.netStatusTimer) {
      clearInterval(this.netStatusTimer);
      this.netStatusTimer = null;
    }
    try {
      this.udpSocket?.close();
    } catch {
      // ignore
    }
    this.mdnsServer.stop();
    this.ptpClockServer.stop();
    this.usbMonitor.stop();
    void this.softAp.stop();
    try {
      this.webAliasServer?.close();
    } catch {
      // ignore
    }
    this.kvm.dispose();
    this.netMesh.stop();
    this.wssControl.close();
    this.wssVideo.close();
    this.wssAudio.close();
    this.wssWeb.close();
    this.wssRdp.close();
    this.server.close();
  }

  /**
   * Token-authenticated WebSocket <-> Native Windows RDP (127.0.0.1:3389) TCP Bridge.
   * Allows native Microsoft Remote Desktop (GDI/DirectX/AVC444 + Lock Screen + UAC)
   * over 4G/5G/Internet through DUO's encrypted tunnel without exposing port 3389 raw!
   */
  private handleRdpTunnelSocket(ws: WebSocket, remoteIp: string): void {
    this.activeRdpSockets.add(ws);
    const tcp = net.connect({ host: '127.0.0.1', port: this.rdpTargetPort });
    tcp.setNoDelay(true);
    tcp.setKeepAlive(true, 10_000);
    duoLogger.info('network', `RDP tunnel bridge opened from ${remoteIp} -> 127.0.0.1:${this.rdpTargetPort}`);

    const cleanup = () => {
      this.activeRdpSockets.delete(ws);
      try { tcp.destroy(); } catch { /* ignore */ }
      try {
        if (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING) ws.close();
      } catch { /* ignore */ }
    };

    tcp.on('data', (chunk: Buffer) => {
      if (ws.readyState === WebSocket.OPEN) {
        if (ws.bufferedAmount > 4 * 1024 * 1024) {
          tcp.pause();
          const checkDrain = setInterval(() => {
            if (ws.readyState !== WebSocket.OPEN || ws.bufferedAmount < 512 * 1024) {
              clearInterval(checkDrain);
              if (!tcp.destroyed) tcp.resume();
            }
          }, 15);
        }
        ws.send(chunk, { binary: true, compress: false });
      }
    });

    ws.on('message', (data, isBinary) => {
      if (!isBinary || tcp.destroyed) return;
      const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
      tcp.write(buf);
    });

    tcp.on('close', cleanup);
    tcp.on('error', (err) => {
      duoLogger.warn('network', `RDP local TCP (:${this.rdpTargetPort}) error: ${err.message}`);
      cleanup();
    });
    ws.on('close', cleanup);
    ws.on('error', cleanup);
  }

  public getPeers(): PeerInfo[] {
    return Array.from(this.peers.values())
      .map((p) => p.info)
      .sort((a, b) => a.displaySlot - b.displaySlot);
  }

  public getActivePeer(): PeerInfo | null {
    if (this.activePeerId && this.peers.has(this.activePeerId)) {
      return this.peers.get(this.activePeerId)!.info;
    }
    const first = this.getPeers()[0] || null;
    if (first) this.activePeerId = first.peerId;
    return first;
  }

  public setActivePeer(peerId: string): PeerInfo | null {
    if (this.peers.has(peerId)) {
      this.activePeerId = peerId;
      this.emitPeersState();
    }
    return this.getActivePeer();
  }

  public setPeerDisplayMode(peerId: string, mode: 'mirror' | 'extend'): PeerInfo[] {
    const conn = this.peers.get(peerId);
    if (conn) {
      conn.info.displayMode = mode;
      conn.info.projectMode = mode === 'extend' ? 'extend' : 'duplicate';
      this.lockWindowsAsHost(`display_mode:${mode}`);
      this.emitPeersState();
      void this.broadcastDisplayLayout();
    }
    return this.getPeers();
  }

  public setPeerProjectMode(
    peerId: string,
    projectMode: ProjectMode
  ): PeerInfo[] {
    const conn = this.peers.get(peerId);
    if (conn) {
      conn.info.projectMode = projectMode;
      conn.info.displayMode = projectMode === 'extend' ? 'extend' : 'mirror';
      if (projectMode !== 'source_only') {
        this.lockWindowsAsHost(`project_mode:${projectMode}`);
      }
      this.displayManager?.syncSlotMode(peerId, projectMode);
      if (projectMode !== 'extend') {
        const ded = this.localVideoSockets.get(peerId);
        if (ded) {
          this.localVideoSockets.delete(peerId);
          try { ded.close(); } catch { /* ignore */ }
        }
      }
      this.emitPeersState();
      void this.broadcastDisplayLayout();
    }
    return this.getPeers();
  }

  public setPeerAudioSync(peerId: string, enabled: boolean): PeerInfo[] {
    const conn = this.peers.get(peerId);
    if (conn) {
      conn.info.audioSyncEnabled = enabled;
      this.emitPeersState();
    }
    return this.getPeers();
  }

  private normalizeIdentityName(name: string): string {
    const cleaned = (name || '')
      .replace(/\s*[·•-]\s*USB(?:-C)?(?:\s*0ms)?$/i, '')
      .replace(/\s*\(USB(?:-C)?\)$/i, '')
      .trim();
    if (!cleaned) return '';
    const lower = cleaned.toLowerCase();
    if (
      lower === 'android' ||
      lower === 'windows pc' ||
      lower === 'remote host' ||
      lower.startsWith('android (') ||
      lower.startsWith('windows pc (') ||
      /^\d{1,3}(\.\d{1,3}){3}$/.test(cleaned)
    ) {
      return '';
    }
    return lower.replace(/[^a-z0-9]/g, '');
  }

  private normalizeMac(mac?: string): string {
    return (mac || '').toLowerCase().replace(/[^a-f0-9]/g, '');
  }

  private isPlaceholderDeviceId(id?: string): boolean {
    const s = (id || '').trim().toLowerCase();
    return !s || s.startsWith('ip-') || s.startsWith('lan-') || s.startsWith('usb-') || /^\d{1,3}(\.\d{1,3}){3}$/.test(s);
  }

  private inferDeviceTransport(ip: string, explicit?: 'usb' | 'lan' | 'p2p' | 'cloud'): 'usb' | 'lan' | 'p2p' | 'cloud' {
    if (explicit) return explicit;
    const clean = (ip || '').trim();
    if (!clean || clean === '127.0.0.1' || clean === 'localhost' || clean.startsWith('192.168.42.')) return 'usb';
    if (clean.startsWith('192.168.137.') || clean.startsWith('192.168.43.') || clean.startsWith('192.168.49.')) return 'p2p';
    return 'lan';
  }

  public getDiscoveredDevices(): DiscoveredDevice[] {
    const now = Date.now();
    const activePeers = Array.from(this.peers.values());
    const connectedIds = new Set(activePeers.map((p) => p.info.peerId));
    const list: DiscoveredDevice[] = [];
    for (const dev of this.discoveredDevices.values()) {
      const devHasRealId = !this.isPlaceholderDeviceId(dev.id);
      const normName = this.normalizeIdentityName(dev.name);
      const normModel = this.normalizeIdentityName(dev.deviceModel || '');
      const devNonLoopIp =
        dev.ip && dev.ip !== '127.0.0.1' && dev.ip !== 'localhost' ? dev.ip : '';

      const matchedPeer = activePeers.find((p) => {
        if (p.info.peerId === dev.id) return true;
        const peerHasRealId = !this.isPlaceholderDeviceId(p.info.peerId);
        // CRITICAL: Two devices with DIFFERENT real peerIds (e.g. two HTC 5G Hubs!) are NEVER the same device!
        if (devHasRealId && peerHasRealId && p.info.peerId !== dev.id) return false;
        const peerNonLoopIp =
          p.info.remoteIp && p.info.remoteIp !== '127.0.0.1' && p.info.remoteIp !== 'localhost'
            ? p.info.remoteIp
            : '';
        if (devNonLoopIp && peerNonLoopIp) {
          return devNonLoopIp === peerNonLoopIp;
        }
        // Only fall back to model/name matching when one side is a placeholder/loopback USB entry (not two distinct LAN IPs!)
        return (
          p.info.os === dev.os &&
          Boolean(
            (normModel && this.normalizeIdentityName(p.info.deviceModel || '') === normModel) ||
              (normName && this.normalizeIdentityName(p.info.deviceName || '') === normName)
          )
        );
      });
      const isConn = Boolean(matchedPeer) || connectedIds.has(dev.id);
      const isOnline = isConn || now - dev.lastSeenMs < 14_000;
      const fixedName = this.displayManager?.getAlias(dev.id, dev.name) || dev.name;
      list.push({
        ...dev,
        name: fixedName,
        transport: matchedPeer?.info.transport || this.inferDeviceTransport(dev.ip, dev.transport),
        connected: isConn,
        online: isOnline,
      });
    }
    // Stable ordering: connected devices FIRST, disconnected AFTER, strictly preserving firstSeenMs so cards NEVER jump!
    return list.sort(
      (a, b) =>
        Number(b.connected) - Number(a.connected) ||
        (a.firstSeenMs || Number.MAX_SAFE_INTEGER) - (b.firstSeenMs || Number.MAX_SAFE_INTEGER) ||
        a.id.localeCompare(b.id)
    );
  }

  private isGenericDeviceName(name: string, ip: string): boolean {
    const n = (name || '').trim();
    return (
      !n ||
      n === ip ||
      n === 'Android' ||
      n === 'Windows PC' ||
      n.startsWith('Android (') ||
      n.startsWith('Windows PC (')
    );
  }

  private loadKnownDevices(): void {
    try {
      if (!fs.existsSync(this.knownDevicesPath)) return;
      const parsed = JSON.parse(fs.readFileSync(this.knownDevicesPath, 'utf8')) as
        | unknown[]
        | { devices?: unknown[]; dismissedKeys?: unknown[] };
      const rawDevices = Array.isArray(parsed)
        ? parsed
        : Array.isArray(parsed?.devices)
          ? parsed.devices
          : [];
      const rawDismissed = !Array.isArray(parsed) && Array.isArray(parsed?.dismissedKeys)
        ? parsed.dismissedKeys
        : [];
      for (const dk of rawDismissed) {
        const s = String(dk || '').trim();
        if (s) this.dismissedDeviceKeys.add(s);
      }
      let idx = 0;
      for (const rawItem of rawDevices) {
        const item = rawItem as Record<string, unknown>;
        idx++;
        if (item && item.id && item.ip) {
          const idStr = String(item.id);
          const ipStr = String(item.ip);
          if (this.dismissedDeviceKeys.has(idStr) || this.dismissedDeviceKeys.has(ipStr)) continue;
          const devOs: 'android' | 'windows' = item.os === 'windows' ? 'windows' : 'android';
          this.mergeKnownDeviceEntry({
            id: idStr,
            name: String(item.name || (devOs === 'windows' ? 'Windows PC' : 'Android')),
            ip: ipStr,
            port: Number(item.port || HUB_PORT),
            os: devOs,
            mac: item.mac ? String(item.mac) : undefined,
            deviceModel: item.deviceModel ? String(item.deviceModel) : undefined,
            transport:
              item.transport === 'usb' || item.transport === 'lan' || item.transport === 'p2p' || item.transport === 'cloud'
                ? item.transport
                : this.inferDeviceTransport(ipStr),
            screenWidth: Number(item.screenWidth || (devOs === 'windows' ? 1920 : 1080)),
            screenHeight: Number(item.screenHeight || (devOs === 'windows' ? 1080 : 2400)),
            screenOn: false,
            online: false,
            connected: false,
            version: item.version ? String(item.version) : undefined,
            duoInstalled: typeof item.duoInstalled === 'boolean' ? item.duoInstalled : undefined,
            firstSeenMs: Number(item.firstSeenMs || item.lastSeenMs || idx),
            lastSeenMs: Number(item.lastSeenMs || 0),
          });
        }
      }
      this.saveKnownDevices();
    } catch {
      // ignore
    }
  }

  private normalizeHardwareSerial(raw?: string): string {
    const s = String(raw || '').trim().toLowerCase();
    if (!s || s === 'unknown' || s === 'none' || /^\d{1,3}(?:\.\d{1,3}){3}:\d+$/.test(s)) return '';
    return s.replace(/[^a-z0-9]/g, '');
  }

  private mergeKnownDeviceEntry(incoming: DiscoveredDevice): { key: string; changed: boolean } {
    const incomingRealId = !this.isPlaceholderDeviceId(incoming.id) ? incoming.id : '';
    const incomingMac = this.normalizeMac(incoming.mac);
    const incomingSerial = this.normalizeHardwareSerial(incoming.hardwareSerial);
    const incomingNormName = this.normalizeIdentityName(incoming.name);
    const incomingNormModel = this.normalizeIdentityName(incoming.deviceModel || '');
    const incomingNonLoopIp =
      incoming.ip && incoming.ip !== '127.0.0.1' && incoming.ip !== 'localhost' ? incoming.ip : '';

    const matchedKeys: string[] = [];
    for (const [k, existing] of this.discoveredDevices.entries()) {
      const exSerial = this.normalizeHardwareSerial(existing.hardwareSerial);
      const conflictingSerials = Boolean(incomingSerial && exSerial && incomingSerial !== exSerial);
      if (conflictingSerials) continue;

      const exRealId = !this.isPlaceholderDeviceId(existing.id) ? existing.id : '';
      const conflictingRealIds = Boolean(incomingRealId && exRealId && incomingRealId !== exRealId);
      if (conflictingRealIds) continue;

      const exMac = this.normalizeMac(existing.mac);
      const conflictingMacs = Boolean(incomingMac && exMac && incomingMac !== exMac);
      if (conflictingMacs) continue;

      const exNormName = this.normalizeIdentityName(existing.name);
      const exNormModel = this.normalizeIdentityName(existing.deviceModel || '');
      const exNonLoopIp =
        existing.ip && existing.ip !== '127.0.0.1' && existing.ip !== 'localhost' ? existing.ip : '';
      const distinctLanIps = Boolean(incomingNonLoopIp && exNonLoopIp && incomingNonLoopIp !== exNonLoopIp);

      const sameSerial = Boolean(incomingSerial && exSerial && incomingSerial === exSerial);
      const sameId = Boolean(k === incoming.id || (incomingRealId && exRealId && incomingRealId === exRealId));
      const sameMac = Boolean(incomingMac && exMac && incomingMac === exMac);
      // NEVER merge two identical hardware models (e.g. 2x HTC 5G Hub) that have distinct LAN IPs unless they share real serial, peerId, or MAC!
      const sameOsModelOrName =
        !distinctLanIps &&
        existing.os === incoming.os &&
        Boolean(
          (incomingNormModel && exNormModel && incomingNormModel === exNormModel) ||
            (incomingNormModel && exNormName && incomingNormModel === exNormName) ||
            (incomingNormName && exNormModel && incomingNormName === exNormModel) ||
            (incomingNormName && exNormName && incomingNormName === exNormName)
        );
      const sameIp = Boolean(incomingNonLoopIp && exNonLoopIp && incomingNonLoopIp === exNonLoopIp);

      if (sameSerial || sameId || sameMac || sameOsModelOrName || sameIp) {
        matchedKeys.push(k);
      }
    }

    const matchedEntries = matchedKeys.map((k) => this.discoveredDevices.get(k)!).filter(Boolean);
    const prev = matchedEntries[0];
    const preferredRealId =
      incomingRealId ||
      matchedEntries.map((e) => e.id).find((id) => !this.isPlaceholderDeviceId(id)) ||
      incoming.id ||
      `ip-${incoming.ip}`;

    const earliestFirstSeen = matchedEntries.reduce(
      (minVal, e) => (e.firstSeenMs && e.firstSeenMs < minVal ? e.firstSeenMs : minVal),
      incoming.firstSeenMs || Date.now()
    );
    const mergedMac = incoming.mac || matchedEntries.map((e) => e.mac).find(Boolean);
    const mergedSerial = incoming.hardwareSerial || matchedEntries.map((e) => e.hardwareSerial).find(Boolean);
    const mergedModel = incoming.deviceModel || matchedEntries.map((e) => e.deviceModel).find(Boolean);
    const mergedVersion = incoming.version || matchedEntries.map((e) => e.version).find(Boolean);
    const mergedInstalled =
      incoming.duoInstalled ?? matchedEntries.map((e) => e.duoInstalled).find((v) => typeof v === 'boolean') ?? (mergedVersion ? true : undefined);

    const bestExistingName = matchedEntries
      .map((e) => e.name)
      .find((n) => !this.isGenericDeviceName(n, incoming.ip));
    const cleanIncomingName = (incoming.name || '')
      .replace(/\s*[·•-]\s*USB(?:-C)?(?:\s*0ms)?$/i, '')
      .trim();
    const resolvedRawName =
      bestExistingName && this.isGenericDeviceName(cleanIncomingName, incoming.ip)
        ? bestExistingName
        : cleanIncomingName || bestExistingName || (incoming.os === 'windows' ? 'Windows PC' : 'Android');
    const resolvedName = this.displayManager?.getAlias(preferredRealId, resolvedRawName) || resolvedRawName;

    const merged: DiscoveredDevice = {
      id: preferredRealId,
      name: resolvedName,
      ip: incoming.ip || prev?.ip || '127.0.0.1',
      port: incoming.port || prev?.port || HUB_PORT,
      os: incoming.os || prev?.os || 'android',
      mac: mergedMac,
      hardwareSerial: mergedSerial,
      deviceModel: mergedModel,
      transport: this.inferDeviceTransport(incoming.ip || prev?.ip || '', incoming.transport),
      screenWidth: incoming.screenWidth || prev?.screenWidth || (incoming.os === 'windows' ? 1920 : 1080),
      screenHeight: incoming.screenHeight || prev?.screenHeight || (incoming.os === 'windows' ? 1080 : 2400),
      screenOn: incoming.screenOn,
      online: incoming.online,
      connected: incoming.connected || this.peers.has(preferredRealId),
      version: mergedVersion,
      duoInstalled: mergedInstalled,
      firstSeenMs: earliestFirstSeen,
      lastSeenMs: Math.max(incoming.lastSeenMs, prev?.lastSeenMs || 0),
    };

    for (const k of matchedKeys) {
      if (k !== preferredRealId) {
        this.discoveredDevices.delete(k);
      }
    }
    const changed =
      !prev ||
      matchedKeys.length > 1 ||
      prev.id !== merged.id ||
      prev.name !== merged.name ||
      prev.ip !== merged.ip ||
      prev.port !== merged.port ||
      prev.transport !== merged.transport ||
      prev.os !== merged.os ||
      prev.screenOn !== merged.screenOn ||
      prev.version !== merged.version ||
      prev.duoInstalled !== merged.duoInstalled ||
      prev.online !== merged.online;
    this.discoveredDevices.set(preferredRealId, merged);
    return { key: preferredRealId, changed };
  }

  private saveKnownDevices(): void {
    try {
      const payload = {
        devices: Array.from(this.discoveredDevices.values()).slice(0, 20),
        dismissedKeys: Array.from(this.dismissedDeviceKeys).slice(0, 64),
      };
      fs.writeFileSync(this.knownDevicesPath, JSON.stringify(payload, null, 2), 'utf8');
    } catch {
      // ignore
    }
  }

  public applyAliasToKnownDevices(deviceId: string, customName: string): void {
    const cleanId = String(deviceId || '').trim();
    const cleanName = String(customName || '').trim();
    if (!cleanId) return;
    let changed = false;

    for (const [k, d] of this.discoveredDevices.entries()) {
      if (d.id === cleanId || k === cleanId || d.ip === cleanId) {
        const nextName = cleanName || d.deviceModel || d.name;
        if (d.name !== nextName) {
          d.name = nextName;
          changed = true;
        }
      }
    }

    let peerChanged = false;
    for (const p of this.peers.values()) {
      if (p.info.peerId === cleanId || p.info.remoteIp === cleanId) {
        const nextName = cleanName || p.info.deviceModel || p.info.deviceName;
        if (p.info.deviceName !== nextName) {
          p.info.deviceName = nextName;
          peerChanged = true;
        }
      }
    }

    if (changed) {
      this.saveKnownDevices();
      this.sendToLocal({ type: 'discovered_devices', devices: this.getDiscoveredDevices() });
    }
    if (peerChanged) {
      this.emitPeersState();
    }
  }

  public removeDiscoveredDevice(idOrIp: string): { ok: boolean; removed: boolean } {
    const clean = String(idOrIp || '').trim();
    if (!clean) return { ok: false, removed: false };
    let removed = false;
    for (const [k, d] of Array.from(this.discoveredDevices.entries())) {
      if (d.id === clean || d.ip === clean) {
        this.discoveredDevices.delete(k);
        this.dismissedDeviceKeys.add(d.id);
        this.dismissedDeviceKeys.add(d.ip);
        removed = true;
      }
    }
    this.dismissedDeviceKeys.add(clean);
    const matchedPeer =
      this.peers.get(clean) ||
      Array.from(this.peers.values()).find((p) => p.info.remoteIp === clean);
    if (matchedPeer) {
      this.dismissedDeviceKeys.add(matchedPeer.info.peerId);
      if (matchedPeer.info.remoteIp) this.dismissedDeviceKeys.add(matchedPeer.info.remoteIp);
      try {
        matchedPeer.controlWs?.close();
      } catch {
        // ignore
      }
      removed = true;
    }
    this.saveKnownDevices();
    this.sendToLocal({ type: 'discovered_devices', devices: this.getDiscoveredDevices() });
    return { ok: true, removed };
  }

  public clearDismissedDevices(): DiscoveredDevice[] {
    if (this.dismissedDeviceKeys.size > 0) {
      this.dismissedDeviceKeys.clear();
      this.saveKnownDevices();
    }
    const list = this.getDiscoveredDevices();
    this.sendToLocal({ type: 'discovered_devices', devices: list });
    return list;
  }

  private upsertDiscoveredDevice(dev: {
    id: string;
    name: string;
    ip: string;
    os?: 'android' | 'windows';
    port?: number;
    mac?: string;
    hardwareSerial?: string;
    deviceModel?: string;
    transport?: 'usb' | 'lan' | 'p2p' | 'cloud';
    screenWidth?: number;
    screenHeight?: number;
    screenOn?: boolean;
    version?: string;
    duoInstalled?: boolean;
  }): void {
    if (!dev.ip || dev.ip === 'global-relay') return;
    const key = dev.id || `ip-${dev.ip}`;
    if (this.dismissedDeviceKeys.has(key) || (dev.ip !== '127.0.0.1' && this.dismissedDeviceKeys.has(dev.ip))) return;
    const resolvedOs: 'android' | 'windows' = dev.os || 'android';
    const { changed } = this.mergeKnownDeviceEntry({
      id: key,
      name: (dev.name || '').trim() || (resolvedOs === 'windows' ? 'Windows PC' : 'Android'),
      ip: dev.ip,
      port: dev.port || HUB_PORT,
      os: resolvedOs,
      mac: dev.mac,
      hardwareSerial: dev.hardwareSerial,
      deviceModel: dev.deviceModel,
      transport: this.inferDeviceTransport(dev.ip, dev.transport),
      screenWidth: dev.screenWidth || (resolvedOs === 'windows' ? 1920 : 1080),
      screenHeight: dev.screenHeight || (resolvedOs === 'windows' ? 1080 : 2400),
      screenOn: dev.screenOn ?? true,
      online: true,
      connected: this.peers.has(key),
      version: dev.version,
      duoInstalled: dev.duoInstalled,
      firstSeenMs: Date.now(),
      lastSeenMs: Date.now(),
    });
    if (changed) {
      this.saveKnownDevices();
      this.sendToLocal({ type: 'discovered_devices', devices: this.getDiscoveredDevices() });
    }
  }

  public async probeDeviceStatus(
    targetIdOrIp: string,
    hintOs?: 'android' | 'windows'
  ): Promise<{ duoInstalled: boolean; version: string; os: 'android' | 'windows'; name: string; ip: string }> {
    const peer =
      this.peers.get(targetIdOrIp) ||
      Array.from(this.peers.values()).find((p) => p.info.remoteIp === targetIdOrIp);
    const known =
      this.discoveredDevices.get(targetIdOrIp) ||
      Array.from(this.discoveredDevices.values()).find((d) => d.ip === targetIdOrIp);
    const targetIp = peer?.info.remoteIp || known?.ip || targetIdOrIp;
    const baseOs: 'android' | 'windows' = hintOs || peer?.info.os || known?.os || 'android';
    const baseName = peer?.info.deviceName || known?.name || targetIp;

    if (peer?.info.version) {
      return {
        duoInstalled: true,
        version: peer.info.version,
        os: peer.info.os,
        name: peer.info.deviceName,
        ip: targetIp,
      };
    }
    if (known?.duoInstalled && known.version) {
      return {
        duoInstalled: true,
        version: known.version,
        os: known.os,
        name: this.displayManager?.getAlias(known.id, known.name) || known.name,
        ip: targetIp,
      };
    }

    if (targetIp && targetIp !== '127.0.0.1' && targetIp !== 'global-relay') {
      const ports = baseOs === 'windows' ? [HUB_PORT, ANDROID_MESH_PROXY_PORT] : [ANDROID_MESH_PROXY_PORT, HUB_PORT];
      for (const port of ports) {
        try {
          const res = await fetch(`http://${targetIp}:${port}/api/info`, {
            signal: AbortSignal.timeout(1100),
          });
          if (!res.ok) continue;
          const json = (await res.json()) as Record<string, unknown>;
          if (json && typeof json.version === 'string' && json.version.trim()) {
            const detOs: 'android' | 'windows' = json.os === 'windows' ? 'windows' : 'android';
            const detName = String(json.deviceName || baseName);
            const detVer = json.version.trim();
            this.upsertDiscoveredDevice({
              id: known?.id || peer?.info.peerId || `${detOs === 'windows' ? 'win' : 'and'}-${targetIp}`,
              name: detName,
              ip: targetIp,
              os: detOs,
              port,
              version: detVer,
              duoInstalled: true,
            });
            return { duoInstalled: true, version: detVer, os: detOs, name: detName, ip: targetIp };
          }
        } catch {
          // probe next port
        }
      }
    }

    return {
      duoInstalled: Boolean(known?.duoInstalled || peer),
      version: peer?.info.version || known?.version || '',
      os: baseOs,
      name: baseName,
      ip: targetIp,
    };
  }

  /**
   * 1-Click Wake ANY Device (PC-PC via IEEE Wake-on-LAN + UDP + WS; PC-Android via WS + UDP + ADB)!
   */
  public async wakeDevice(
    targetIdOrIp: string,
    opts?: { pushInstaller?: boolean; targetOs?: 'android' | 'windows' }
  ): Promise<{ ok: boolean; method: string; installerPush?: { delivered: boolean; channel: string; fileName: string; installUrl: string } }> {
    const ifaces = getLocalNetworkInterfaces();
    const hostIp = ifaces[0]?.ip || '127.0.0.1';
    const peer = this.peers.get(targetIdOrIp) || Array.from(this.peers.values()).find((p) => p.info.remoteIp === targetIdOrIp);
    const known = this.discoveredDevices.get(targetIdOrIp) || Array.from(this.discoveredDevices.values()).find((d) => d.ip === targetIdOrIp);
    this.clearUserDisconnected([
      targetIdOrIp,
      peer?.info.peerId,
      peer?.info.usbSerial,
      peer?.info.hardwareSerial,
      known?.id,
      known?.hardwareSerial,
    ]);
    const targetIp = peer?.info.remoteIp || known?.ip || targetIdOrIp;
    const targetOs: 'android' | 'windows' = opts?.targetOs || peer?.info.os || known?.os || 'android';
    const installedVersion = peer?.info.version || known?.version || '';
    const isUpToDate =
      Boolean(installedVersion) &&
      (() => {
        const parse = (v: string) => v.replace(/^v/i, '').split('.').map((x) => parseInt(x, 10) || 0);
        const [a0, a1, a2] = parse(installedVersion);
        const [b0, b1, b2] = parse(APP_VERSION);
        return a0 > b0 || (a0 === b0 && (a1 > b1 || (a1 === b1 && a2 >= b2)));
      })();
    const shouldPush =
      opts?.pushInstaller === true ||
      (opts?.pushInstaller !== false && !isUpToDate);
    const installUrl = `http://${hostIp}:${HUB_PORT}/install`;

    if (targetOs === 'windows') {
      let wolOk = false;
      if (known?.mac) {
        wolOk = await sendWakeOnLanPacket(known.mac, targetIp);
      }
      if (peer) {
        this.sendToSpecificPeer(peer, { type: 'wake_host', hostIp, port: HUB_PORT });
      }
      try {
        const wakeBuf = Buffer.from(
          JSON.stringify({
            magic: 'DUO_WAKE_V1',
            hostIp,
            port: HUB_PORT,
            hostName: os.hostname(),
            targetOs: 'windows',
            targetPeerId: known?.id || '',
          })
        );
        if (this.udpSocket && targetIp && targetIp !== '127.0.0.1') {
          this.udpSocket.send(wakeBuf, DISCOVERY_PORT, targetIp);
        }
      } catch {
        // ignore
      }

      let installerPush: { delivered: boolean; channel: string; fileName: string; installUrl: string } | undefined;
      if (shouldPush && targetIp && targetIp !== '127.0.0.1') {
        const pr = await this.pushInstallerOfferToDevice({
          targetIp,
          targetOs: 'windows',
          targetPort: known?.port || HUB_PORT,
          peerId: peer?.info.peerId || known?.id,
        });
        installerPush = { delivered: pr.delivered, channel: pr.channel, fileName: pr.offer.fileName, installUrl };
        // If target Windows PC is just waking up from Sleep, also retry offer cleanly once after 4s!
        if (!pr.delivered && wolOk) {
          setTimeout(() => {
            void this.pushInstallerOfferToDevice({ targetIp, targetOs: 'windows', targetPort: known?.port || HUB_PORT });
          }, 4000);
        }
      }
      return { ok: Boolean(wolOk || peer || targetIp), method: wolOk ? 'wol+udp' : 'udp', installerPush };
    }

    // 1. Live WebSocket wake if already connected
    if (peer) {
      this.sendToSpecificPeer(peer, { type: 'wake_device', hostIp, port: HUB_PORT });
    }

    // 2. Direct UDP Wake + Auto-Connect packet on port 19842
    try {
      const targetPeerId = peer?.info.peerId || known?.id || '';
      const wakeBuf = Buffer.from(
        JSON.stringify({
          magic: 'DUO_WAKE_V1',
          hostIp,
          port: HUB_PORT,
          hostName: os.hostname(),
          targetPeerId,
        })
      );
      if (this.udpSocket) {
        if (targetIp && targetIp !== '127.0.0.1') {
          this.udpSocket.send(wakeBuf, DISCOVERY_PORT, targetIp);
        }
        // Only broadcast when targetPeerId is set so unrelated / manually-disconnected devices never auto-connect!
        if (targetPeerId) {
          this.udpSocket.send(wakeBuf, DISCOVERY_PORT, '255.255.255.255');
        }
      }
    } catch {
      // ignore
    }

    // 3. ADB Wakeup + Auto-Connect fallback (works even if screen was fully off / Dozed!)
    const adbRes = await wakeAndroidViaAdb(targetIp, hostIp);

    // 4. Automatically send consent-based installer push offer to the newly selected / awakened Android device!
    let installerPush: { delivered: boolean; channel: string; fileName: string; installUrl: string } | undefined;
    if (shouldPush && targetIp && targetIp !== '127.0.0.1') {
      const pr = await this.pushInstallerOfferToDevice({
        targetIp,
        targetOs: 'android',
        targetPort: peer?.info.meshProxyPort || 19843,
        peerId: peer?.info.peerId || known?.id,
        allowAdbBrowserFallback: true,
      });
      installerPush = { delivered: pr.delivered, channel: pr.channel, fileName: pr.offer.fileName, installUrl };
    }

    return {
      ok: Boolean(peer || adbRes.ok || targetIp),
      method: adbRes.ok ? 'udp+adb' : peer ? 'ws+udp' : 'udp',
      installerPush,
    };
  }

  /**
   * 1-Click Invite Nearby Android Device to Auto-Connect to this Windows PC (Zero taps on Android!)
   */
  public async inviteDeviceToConnect(ip: string, peerId?: string): Promise<{ ok: boolean }> {
    const knownByIp = Array.from(this.discoveredDevices.values()).find((d) => d.ip === ip || (peerId && d.id === peerId));
    this.clearUserDisconnected([peerId, knownByIp?.id, knownByIp?.hardwareSerial]);
    const ifaces = getLocalNetworkInterfaces();
    const hostIp = ifaces[0]?.ip || '127.0.0.1';
    try {
      const inviteBuf = Buffer.from(
        JSON.stringify({
          magic: 'DUO_CONNECT_ME',
          hostIp,
          port: HUB_PORT,
          hostName: os.hostname(),
          targetPeerId: peerId || '',
        })
      );
      if (this.udpSocket && ip && ip !== '127.0.0.1') {
        this.udpSocket.send(inviteBuf, DISCOVERY_PORT, ip);
      }
    } catch {
      // ignore
    }
    void wakeAndroidViaAdb(ip, hostIp);
    return { ok: true };
  }

  public getHostInfo() {
    const ifaces = getLocalNetworkInterfaces();
    const bounds = getScreenBounds();
    const orient = getDisplayOrientation();
    const peers = this.getPeers();
    return {
      deviceName: os.hostname(),
      deviceId: this.authStore?.getDeviceId() || '000-000-000',
      relayUrl: this.authStore?.getRelayUrl() || '',
      os: 'windows' as const,
      version: APP_VERSION,
      port: HUB_PORT,
      webAliasPort: this.webAliasPort,
      mdnsHostnames: this.mdnsServer.getHostnames(),
      softAp: this.softAp.getSnapshot(),
      androidMediaPort: ANDROID_MEDIA_PORT,
      ips: ifaces.map((i) => i.ip),
      primaryIp: ifaces[0]?.ip || '127.0.0.1',
      mac: ifaces[0]?.mac || '',
      screenWidth: bounds.width,
      screenHeight: bounds.height,
      orientation: orient.orientation,
      downloadsDir: this.downloadsDir,
      peer: this.getActivePeer(),
      peers,
      discoveredDevices: this.getDiscoveredDevices(),
      activePeerId: this.activePeerId,
      mesh: this.netMesh.getSnapshot(),
      droppedVideoFrames: this.droppedVideoFrames,
      musicTrackCount: this.musicLibrary.getTracks().length,
      usbSessionHostRole: this.usbSessionHostRole,
      usbSessionHostName: this.usbSessionHostName,
      usbHostLocked: this.usbSessionHostRole !== 'none',
      manuallyDisconnectedPeers: Array.from(this.userDisconnectedAt.keys()),
      suppressedUsbSerials: this.usbMonitor.getSuppressedSerials(),
      usbAttachedCount: Math.max(
        getAllUsbPortMappings().length,
        peers.filter((p) => p.transport === 'usb').length
      ),
    };
  }

  public getMeshSnapshot(): MeshSnapshot {
    return this.netMesh.getSnapshot();
  }

  public getTransfers(): FileTransferRecord[] {
    return Array.from(this.transfers.values()).sort((a, b) => b.createdAt - a.createdAt);
  }

  public setDownloadsDir(dirPath?: string): string {
    const next = (dirPath || '').trim() || path.join(os.homedir(), 'Downloads', 'DUO');
    fs.mkdirSync(next, { recursive: true });
    this.downloadsDir = next;
    this.authStore?.setCustomDownloadsDir?.(dirPath ? next : '');
    this.sendToLocal({ type: 'downloads_dir_updated', downloadsDir: next });
    return next;
  }

  private getPartsDir(): string {
    const dir = path.join(this.downloadsDir, '.duo-parts');
    fs.mkdirSync(dir, { recursive: true });
    return dir;
  }

  private getUploadPartPaths(id: string): { partPath: string; metaPath: string } {
    const safeId = id.replace(/[^a-zA-Z0-9._-]/g, '_').slice(0, 64) || 'tx';
    const dir = this.getPartsDir();
    return {
      partPath: path.join(dir, `${safeId}.duo.part`),
      metaPath: path.join(dir, `${safeId}.duo.meta.json`),
    };
  }

  private cleanupUploadPart(id: string): void {
    try {
      const { partPath, metaPath } = this.getUploadPartPaths(id);
      if (fs.existsSync(partPath)) fs.unlinkSync(partPath);
      if (fs.existsSync(metaPath)) fs.unlinkSync(metaPath);
    } catch {
      // ignore cleanup errors
    }
  }

  public deleteTransfers(ids: string[], deleteLocalFiles = true): FileTransferRecord[] {
    const idSet = new Set(ids || []);
    const resolvedDir = path.resolve(this.downloadsDir);
    for (const id of idSet) {
      this.cleanupUploadPart(id);
      const rec = this.transfers.get(id);
      if (rec && deleteLocalFiles && rec.direction === 'incoming' && rec.localPath) {
        try {
          const resolvedFile = path.resolve(rec.localPath);
          if (resolvedFile.startsWith(resolvedDir) && fs.existsSync(resolvedFile)) {
            fs.unlinkSync(resolvedFile);
          }
        } catch {
          // ignore unlink errors
        }
      }
      this.transfers.delete(id);
    }
    const remaining = this.getTransfers();
    this.sendToLocal({ type: 'transfers_sync', transfers: remaining });
    return remaining;
  }

  public reofferPausedTransfers(specificPeer?: PeerConnection): void {
    const targets = specificPeer ? [specificPeer] : Array.from(this.peers.values());
    if (targets.length === 0) return;
    for (const rec of this.transfers.values()) {
      if (rec.direction !== 'outgoing') continue;
      if (rec.status !== 'paused' && rec.status !== 'queued') continue;
      if (!rec.localPath || !fs.existsSync(rec.localPath)) continue;
      for (const peer of targets) {
        if (rec.targetPeerId && rec.targetPeerId !== peer.info.peerId) continue;
        const downloadPath =
          peer.info.transport === 'cloud' && this.relayRoomKey
            ? `/relay/proxy/${this.relayRoomKey}/api/files/download/${rec.id}`
            : `/api/files/download/${rec.id}`;
        this.sendToSpecificPeer(peer, {
          type: 'file_offer',
          id: rec.id,
          name: rec.name,
          size: rec.size,
          from: 'windows',
          downloadPath,
        });
      }
    }
  }

  public resumeOutgoingTransfer(id: string): boolean {
    const rec = this.transfers.get(id);
    if (!rec || rec.direction !== 'outgoing' || !rec.localPath || !fs.existsSync(rec.localPath)) return false;
    rec.status = 'queued';
    rec.error = undefined;
    this.notifyLocal({ type: 'file_transfer_update', transfer: { ...rec } });
    const specificPeer = rec.targetPeerId ? this.peers.get(rec.targetPeerId) : undefined;
    this.reofferPausedTransfers(specificPeer);
    return true;
  }

  public clearTransfers(deleteLocalFiles = true): FileTransferRecord[] {
    return this.deleteTransfers(Array.from(this.transfers.keys()), deleteLocalFiles);
  }

  public getAndroidTracks(): MusicTrack[] {
    const combined: MusicTrack[] = [];
    for (const list of this.androidTracks.values()) {
      combined.push(...list);
    }
    return combined;
  }

  public queueOutgoingFilesMulti(filePaths: string[], targetPeerIds?: string[]): FileTransferRecord[] {
    const out: FileTransferRecord[] = [];
    const targets =
      Array.isArray(targetPeerIds) && targetPeerIds.length > 0
        ? targetPeerIds
        : [undefined];
    for (const pid of targets) {
      for (const fp of filePaths) {
        const rec = this.queueOutgoingFile(fp, pid);
        if (rec) out.push(rec);
      }
    }
    return out;
  }

  public async scanBluetoothTargets(): Promise<BluetoothTarget[]> {
    return scanBluetoothDevices();
  }

  public getCachedBluetoothTargets(): BluetoothTarget[] {
    return getCachedBluetoothDevices();
  }

  public async sendInstallerSmart(opts: {
    targetOs: 'android' | 'windows' | 'auto';
    method: 'auto' | 'nearby' | 'quickshare' | 'bluetooth_bait' | 'duo_lan';
    targetIp?: string;
    targetPort?: number;
    peerId?: string;
    targetName?: string;
    btAddress?: string;
  }): Promise<{ ok: boolean; methodUsed: string; fileName: string; message: string; installUrl: string }> {
    const hostIp = getLocalNetworkInterfaces()[0]?.ip || '127.0.0.1';
    const hostName = os.hostname();
    const resolvedOs: 'android' | 'windows' = opts.targetOs === 'windows' ? 'windows' : 'android';
    const inst = resolveLocalInstaller(resolvedOs);
    const fileName = inst?.fileName || (resolvedOs === 'windows' ? 'DUO-Setup-5.3.0.exe' : 'DUO-v5.3.0.apk');
    const targetName = opts.targetName || opts.targetIp || 'Thiết bị nhận';
    const installUrl = `http://${hostIp}:${HUB_PORT}/dl`;

    // 1. Direct DUO LAN push if peer IP is known & reachable via DUO / ADB
    if (opts.method === 'duo_lan' && opts.targetIp) {
      const pr = await this.pushInstallerOfferToDevice({
        targetIp: opts.targetIp,
        targetOs: resolvedOs,
        targetPort: opts.targetPort || (resolvedOs === 'android' ? 19843 : HUB_PORT),
        peerId: opts.peerId,
        allowAdbBrowserFallback: resolvedOs === 'android',
      });
      const msg = `Đang gửi ${fileName} tới ${targetName} qua DUO LAN (${pr.channel})`;
      this.sendToLocal({
        type: 'installer_send_progress',
        active: true,
        percent: 5,
        fileName,
        targetName,
        method: `DUO LAN (${pr.channel})`,
        message: msg,
      });
      return { ok: pr.ok, methodUsed: pr.channel, fileName, message: msg, installUrl };
    }

    // 2. Windows -> Windows Nearby Sharing
    if (opts.method === 'nearby' || (opts.method === 'auto' && opts.targetOs === 'windows' && !opts.btAddress)) {
      const nr = await openWindowsNearbyShare(inst?.filePath);
      const msg = `Đang mở Nearby Sharing (Chia sẻ lân cận) để gửi ${fileName} tới ${targetName} (Windows → Windows)`;
      this.sendToLocal({
        type: 'installer_push_status',
        status: 'sent',
        fileName,
        deviceName: targetName,
        message: msg,
      });
      return { ok: nr.ok, methodUsed: 'Windows Nearby Sharing', fileName, message: msg, installUrl };
    }

    // 3. Bluetooth Bait (install.html < 1KB) + LAN HTTP User-Agent auto-serve (Direct RFCOMM OBEX when MAC given!)
    const bait = generateInstallBaitHtml({
      hostIp,
      port: HUB_PORT,
      hostName,
      targetOsHint: opts.targetOs,
    });
    if (opts.btAddress) {
      this.sendToLocal({
        type: 'installer_send_progress',
        active: true,
        percent: 5,
        fileName,
        targetName,
        method: 'Bluetooth OBEX trực tiếp',
        message: `Đang kết nối Bluetooth OBEX tới ${targetName} (${opts.btAddress})...`,
      });
    }
    const btRes = await launchWindowsBluetoothSend(bait.filePath, opts.btAddress, (ev) => {
      if (ev.type === 'progress') {
        const displayPct = ev.state === 'awaiting_accept' ? 100 : ev.percent;
        const donePrompt = ev.state === 'awaiting_accept';
        this.sendToLocal({
          type: 'installer_send_progress',
          active: !donePrompt,
          completed: donePrompt,
          percent: displayPct,
          fileName,
          targetName,
          method: 'Bluetooth OBEX',
          message: donePrompt
            ? `Đã đẩy thẳng install.html (100%) tới ${targetName} — hãy bấm Chấp nhận trên thiết bị nhận!`
            : `Đang đẩy install.html qua Bluetooth OBEX (${displayPct}%) tới ${targetName}...`,
        });
      } else if (ev.type === 'done') {
        this.sendToLocal({
          type: 'installer_send_progress',
          active: false,
          completed: Boolean(ev.ok),
          percent: ev.ok ? 100 : 0,
          fileName,
          targetName,
          method: 'Bluetooth OBEX',
          message: ev.ok
            ? `${targetName} đã CHẤP NHẬN nhận install.html — mở file để tải ${fileName} qua LAN!`
            : ev.declined
              ? `${targetName} đã từ chối nhận tệp Bluetooth.`
              : `Bluetooth OBEX (${targetName}): ${ev.error || 'Hoàn tất phiên'}`,
        });
      }
    });
    const msg = btRes.ok
      ? opts.btAddress
        ? `Đã đẩy thẳng install.html qua Bluetooth OBEX tới ${targetName} — bấm Chấp nhận trên ${targetName} để tải ${fileName} qua LAN!`
        : `Đang gửi install.html qua Bluetooth mồi → tải ${fileName} qua LAN HTTP (${bait.targetUrl}) tới ${targetName}`
      : `Bluetooth OBEX (${targetName}): ${btRes.error || 'Không kết nối được'} — hãy ghép đôi Bluetooth hoặc quét mã QR bên cạnh.`;
    this.sendToLocal({
      type: 'installer_push_status',
      status: btRes.ok ? 'sent' : 'error',
      fileName,
      deviceName: targetName,
      message: msg,
    });
    return {
      ok: btRes.ok,
      methodUsed: btRes.channel === 'bt_obex_direct' ? 'Bluetooth OBEX trực tiếp + LAN HTTP' : 'Bluetooth mồi + LAN HTTP',
      fileName,
      message: msg,
      installUrl: bait.targetUrl,
    };
  }

  public queueOutgoingFile(filePath: string, targetPeerId?: string): FileTransferRecord | null {
    if (!fs.existsSync(filePath)) return null;
    const stat = fs.statSync(filePath);
    if (!stat.isFile()) return null;

    const id = crypto.randomBytes(8).toString('hex');
    const name = path.basename(filePath);
    const record: FileTransferRecord = {
      id,
      name,
      size: stat.size,
      transferred: 0,
      direction: 'outgoing',
      status: 'queued',
      localPath: filePath,
      speedBps: 0,
      createdAt: Date.now(),
      targetPeerId,
    };
    this.transfers.set(id, record);
    this.notifyLocal({ type: 'file_transfer_update', transfer: record });

    const targets = targetPeerId
      ? [this.peers.get(targetPeerId)].filter((p): p is PeerConnection => Boolean(p))
      : this.activePeerId && this.peers.has(this.activePeerId)
        ? [this.peers.get(this.activePeerId)!]
        : Array.from(this.peers.values());

    for (const peer of targets) {
      const downloadPath =
        peer.info.transport === 'cloud' && this.relayRoomKey
          ? `/relay/proxy/${this.relayRoomKey}/api/files/download/${id}`
          : `/api/files/download/${id}`;
      this.sendToSpecificPeer(peer, {
        type: 'file_offer',
        id,
        name,
        size: stat.size,
        from: 'windows',
        downloadPath,
      });
    }
    return record;
  }

  public syncWindowsMusicToPeer(specificPeer?: PeerConnection): void {
    const targets = specificPeer ? [specificPeer] : Array.from(this.peers.values());
    const rawTracks = this.musicLibrary.getTracks();
    for (const peer of targets) {
      const prefix = peer.info.transport === 'cloud' && this.relayRoomKey ? `/relay/proxy/${this.relayRoomKey}` : '';
      const tracks = rawTracks.map((t) => ({
        id: t.id,
        title: t.title,
        artist: t.artist,
        album: t.album,
        ext: t.ext,
        mime: t.mime,
        size: t.size,
        durationMs: t.durationMs,
        sampleRateHz: t.sampleRateHz,
        bitDepth: t.bitDepth,
        channels: t.channels,
        isLossless: t.isLossless,
        isDsd: t.isDsd,
        formatBadge: t.formatBadge,
        source: 'windows',
        streamPath: `${prefix}${t.streamPath}`,
        pcmStreamPath: `${prefix}${t.pcmStreamPath || t.streamPath}`,
      }));
      this.sendToSpecificPeer(peer, {
        type: 'music_library_sync',
        source: 'windows',
        tracks,
      });
    }
  }

  /**
   * Predictive Pre-Cache: Sends track metadata & download path ahead of playback
   * so EVERY receiving Android device caches the full Hi-Res/FLAC/DSD file locally before play!
   */
  public broadcastMusicPrecache(trackIds: string[]): void {
    const winTracks = this.musicLibrary.getTracks();
    const andTracks = this.getAndroidTracks();
    const tracks = trackIds
      .map((id) => winTracks.find((t) => t.id === id) || andTracks.find((t) => t.id === id))
      .filter((t): t is MusicTrack => Boolean(t));
    if (tracks.length === 0) return;

    for (const peer of this.peers.values()) {
      if (!peer.info.audioSyncEnabled) continue;
      const prefix = peer.info.transport === 'cloud' && this.relayRoomKey ? `/relay/proxy/${this.relayRoomKey}` : '';
      this.sendToSpecificPeer(peer, {
        type: 'music_precache',
        tracks: tracks.map((t) => ({
          id: t.id,
          source: t.source || 'windows',
          title: t.title,
          artist: t.artist,
          ext: t.ext,
          size: t.size,
          sampleRateHz: t.sampleRateHz,
          bitDepth: t.bitDepth,
          isDsd: t.isDsd,
          formatBadge: t.formatBadge,
          streamPath: `${prefix}${t.streamPath}`,
          pcmStreamPath: `${prefix}${t.pcmStreamPath || t.streamPath}`,
        })),
      });
    }
  }

  public async broadcastMusicSyncPlay(opts: {
    trackId: string;
    source: 'windows' | 'android';
    streamPath?: string;
    positionMs: number;
    qualityMode: string;
    leadTimeMs?: number;
    volume?: number;
  }): Promise<{ startAtServerMs: number }> {
    const track =
      opts.source === 'windows'
        ? this.musicLibrary.getTrackById(opts.trackId)
        : (opts.streamPath
            ? this.getAndroidTracks().find((t) => t.streamPath === opts.streamPath)
            : undefined) || this.getAndroidTracks().find((t) => t.id === opts.trackId);

    const streamBase = opts.streamPath || track?.streamPath || (opts.source === 'android'
      ? `/api/android-music/stream/${opts.trackId}`
      : `/api/music/stream/${opts.trackId}`);

    const eligiblePeers = [...this.peers.values()].filter((p) => p.info.audioSyncEnabled);
    // Reset prior lag-skip badges when starting a fresh track
    for (const p of eligiblePeers) {
      p.info.audioSyncLagSkipped = false;
      p.info.audioSyncLagReason = '';
      p.info.audioSyncDriftMs = 0;
    }

    // Step 1: Broadcast music_prepare barrier so every receiver caches/prepares & seeks to beat 1 FIRST!
    this.syncPrepareTrackId = opts.trackId;
    this.syncReadyPeers.clear();
    const expectedIds = new Set<string>();
    for (const peer of eligiblePeers) {
      if (!peer.controlWs || peer.controlWs.readyState !== WebSocket.OPEN) continue;
      expectedIds.add(peer.info.peerId);
      const prefix = peer.info.transport === 'cloud' && this.relayRoomKey ? `/relay/proxy/${this.relayRoomKey}` : '';
      const streamPath = `${prefix}${streamBase}`;
      this.sendToSpecificPeer(peer, {
        type: 'music_prepare',
        trackId: opts.trackId,
        source: opts.source,
        title: track?.title || 'Hi-Res Stream',
        artist: track?.artist || 'DUO Studio',
        ext: track?.ext || '.flac',
        isDsd: Boolean(track?.isDsd),
        sampleRateHz: track?.sampleRateHz || 48000,
        bitDepth: track?.bitDepth || 24,
        formatBadge: track?.formatBadge || 'Lossless',
        streamPath,
        positionMs: opts.positionMs,
        qualityMode: opts.qualityMode,
        volume: opts.volume ?? 0.85,
      });
    }

    if (expectedIds.size > 0) {
      // Wait until ALL devices report ready (typically 100-400ms), or max 2800ms before skipping slow ones!
      const barrierTimeoutMs = Math.min(3200, Math.max(2200, opts.leadTimeMs ? opts.leadTimeMs * 4 : 2800));
      await new Promise<void>((resolve) => {
        const timer = setTimeout(() => {
          this.syncReadyResolve = null;
          resolve();
        }, barrierTimeoutMs);
        this.syncReadyResolve = () => {
          if ([...expectedIds].every((id) => this.syncReadyPeers.has(id))) {
            clearTimeout(timer);
            this.syncReadyResolve = null;
            resolve();
          }
        };
      });
    }

    // Mark any peer that failed to prepare in time as temporarily lag-skipped (RED bar!)
    const skippedNames: string[] = [];
    for (const peer of eligiblePeers) {
      if (!expectedIds.has(peer.info.peerId)) continue;
      if (!this.syncReadyPeers.has(peer.info.peerId)) {
        peer.info.audioSyncLagSkipped = true;
        peer.info.audioSyncLagReason = 'prepare_timeout';
        skippedNames.push(peer.info.deviceName);
      }
    }

    // Step 2: Synchronized GO timestamp (260ms future — everyone is already prepared & paused at beat 1!)
    const startAtServerMs = Date.now() + 260;
    let sentCount = 0;
    for (const peer of eligiblePeers) {
      if (peer.info.audioSyncLagSkipped) continue;
      this.sendToSpecificPeer(peer, {
        type: 'music_sync_go',
        trackId: opts.trackId,
        source: opts.source,
        positionMs: opts.positionMs,
        startAtServerMs,
        serverNow: Date.now(),
      });
      sentCount++;
    }
    this.emitPeersState();
    duoLogger.info('audio', `Music sync GO -> ${sentCount}/${eligiblePeers.length} ready peers${skippedNames.length ? ` (lag-skipped: ${skippedNames.join(', ')})` : ''}`, {
      trackId: opts.trackId,
      source: opts.source,
      title: track?.title || 'unknown',
      streamBase,
      posMs: opts.positionMs,
    });
    return { startAtServerMs };
  }

  public attachRelayUplink(
    controlWs: WebSocket,
    videoWs: WebSocket,
    audioWs: WebSocket,
    _relayHttpBase: string,
    roomKey: string
  ): void {
    this.detachRelayUplink();
    this.relayControl = controlWs;
    this.relayVideo = videoWs;
    this.relayAudio = audioWs;
    this.relayRoomKey = roomKey;

    const cloudPeerId = 'cloud-peer';

    controlWs.on('message', (data) => {
      const text = data.toString();
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(text);
      } catch {
        return;
      }
      const type = String(msg.type || '');
      if (type === 'relay_ready' || type === 'relay_keepalive_ack') return;
      if (type === 'relay_peer_joined') {
        const peer = this.registerPeer(cloudPeerId, 'global-relay', 'cloud', controlWs);
        peer.videoWs = videoWs;
        peer.audioWs = audioWs;
        return;
      }
      if (type === 'relay_peer_left') {
        this.unregisterPeer(cloudPeerId);
        return;
      }
      const peer = this.peers.get(cloudPeerId);
      if (peer) this.processIncomingPeerControl(peer, msg, controlWs);
    });

    videoWs.on('message', (data, isBinary) => {
      if (!isBinary) return;
      this.forwardPeerVideoToLocal(cloudPeerId, data);
    });

    audioWs.on('message', (data, isBinary) => {
      if (!isBinary) return;
      this.forwardPeerAudioToLocal(cloudPeerId, data);
    });
  }

  public detachRelayUplink(): void {
    this.relayControl = null;
    this.relayVideo = null;
    this.relayAudio = null;
    this.relayRoomKey = '';
    this.unregisterPeer('cloud-peer');
  }

  private resolvePeerKey(remoteIp: string, paramPeerId: string): string {
    if (paramPeerId) return paramPeerId;
    return `peer-${remoteIp.replace(/[^0-9a-zA-Z]/g, '_')}`;
  }

  private nextDisplaySlot(): number {
    const used = new Set(Array.from(this.peers.values()).map((p) => p.info.displaySlot));
    let slot = 2;
    while (used.has(slot)) slot++;
    return slot;
  }

  private registerPeer(
    peerId: string,
    remoteIp: string,
    transport: 'usb' | 'lan' | 'p2p' | 'cloud',
    controlWs: WebSocket,
    peerOs: 'android' | 'windows' = 'android'
  ): PeerConnection {
    const existing = this.peers.get(peerId);
    if (existing && existing.controlWs && existing.controlWs !== controlWs) {
      try { existing.controlWs.close(); } catch { /* ignore */ }
    }

    const slot = existing?.info.displaySlot || this.nextDisplaySlot();
    const resolvedOs: 'android' | 'windows' = existing?.info.os || peerOs;
    const defaultName =
      transport === 'cloud'
        ? 'Remote Device (Global)'
        : resolvedOs === 'windows'
          ? `Windows PC (${remoteIp})`
          : `Android (${remoteIp})`;
    const info: PeerInfo = {
      peerId,
      connected: true,
      deviceName: existing?.info.deviceName || defaultName,
      os: resolvedOs,
      screenWidth: existing?.info.screenWidth || (resolvedOs === 'windows' ? 1920 : 1080),
      screenHeight: existing?.info.screenHeight || (resolvedOs === 'windows' ? 1080 : 2400),
      rotation: existing?.info.rotation || 0,
      remoteIp,
      androidHttpPort: existing?.info.androidHttpPort || ANDROID_MEDIA_PORT,
      meshProxyPort: existing?.info.meshProxyPort || ANDROID_MESH_PROXY_PORT,
      transport,
      displaySlot: slot,
      displayMode: existing?.info.displayMode || (slot === 2 ? 'mirror' : 'extend'),
      projectMode: existing?.info.projectMode || 'source_only',
      audioSyncEnabled: true,
      cachedTracks: existing?.info.cachedTracks || {},
      clockOffsetMs: 0,
      rttMs: 0,
      netInterfaces: existing?.info.netInterfaces || [],
      estimatedMbps: existing?.info.estimatedMbps || 300,
      accessibilityEnabled: resolvedOs === 'windows' ? true : existing?.info.accessibilityEnabled || false,
      connectedAt: Date.now(),
    };

    const pendingVideo = this.pendingPeerVideoSockets.get(peerId);
    if (pendingVideo) this.pendingPeerVideoSockets.delete(peerId);
    const pendingAudio = this.pendingPeerAudioSockets.get(peerId);
    if (pendingAudio) this.pendingPeerAudioSockets.delete(peerId);

    const resolvedVideo =
      pendingVideo && pendingVideo.readyState === WebSocket.OPEN ? pendingVideo : existing?.videoWs || null;
    const resolvedAudio =
      pendingAudio && pendingAudio.readyState === WebSocket.OPEN ? pendingAudio : existing?.audioWs || null;

    const conn: PeerConnection = {
      info,
      controlWs,
      videoWs: resolvedVideo,
      audioWs: resolvedAudio,
    };
    this.peers.set(peerId, conn);
    if (resolvedVideo && resolvedVideo.readyState === WebSocket.OPEN) {
      this.sendToLocal({ type: 'peer_video_ready', peerId });
    }
    if (!this.activePeerId || !this.peers.has(this.activePeerId)) {
      this.activePeerId = peerId;
    }

    // Register into Network Bonding Mesh (auto-excluded if transport === 'cloud')
    this.netMesh.upsertPeerNode({
      peerId,
      name: info.deviceName,
      ip: remoteIp,
      transport,
      proxyPort: info.meshProxyPort,
      interfaces: info.netInterfaces,
      estimatedMbps: info.estimatedMbps,
    });

    const bounds = getScreenBounds();
    const hostLockedForPeer = this.usbSessionHostRole !== 'none' || this.peers.size > 1;
    if (this.peers.size > 1 && this.usbSessionHostRole === 'none') {
      this.usbSessionHostRole = 'self';
      this.usbSessionHostName = os.hostname();
    }
    this.sendToSpecificPeer(conn, {
      type: 'hello',
      deviceName: os.hostname(),
      deviceId: this.authStore?.getDeviceId() || '',
      os: 'windows',
      screenWidth: bounds.width,
      screenHeight: bounds.height,
      port: HUB_PORT,
      peerId,
      displaySlot: slot,
      meshProxyPort: 19845,
      serverNow: Date.now(),
      version: APP_VERSION,
      usbHostLocked: hostLockedForPeer,
      usbHostRole: this.usbSessionHostRole !== 'none' ? this.usbSessionHostRole : (hostLockedForPeer ? 'self' : 'none'),
      usbHostName: this.usbSessionHostName || os.hostname(),
      usbTransport: transport === 'usb',
    });
    if (hostLockedForPeer) {
      this.sendToSpecificPeer(conn, {
        type: 'usb_role_claimed',
        role: this.usbSessionHostRole === 'peer' ? 'host_by_peer' : 'host_by_windows',
        hostName: this.usbSessionHostName || os.hostname(),
      });
    }
    if (transport === 'usb') {
      this.emitNetworkConnectivitySnapshot(true);
    }
    duoLogger.info('network', `Peer connected: ${info.deviceName} (${info.os})`, {
      peerId,
      remoteIp,
      transport,
      slot,
    });
    void getWindowsMasterVolume().then((vol) => {
      if (vol.ok) {
        this.sendToSpecificPeer(conn, {
          type: 'source_volume_state',
          source: 'windows',
          level: vol.level,
          muted: vol.muted,
          deviceName: os.hostname(),
        });
      }
    });

    if (remoteIp !== '127.0.0.1' && remoteIp !== 'global-relay') {
      this.upsertDiscoveredDevice({
        id: peerId,
        name: info.deviceName,
        ip: remoteIp,
        os: info.os,
        port: HUB_PORT,
        screenWidth: info.screenWidth,
        screenHeight: info.screenHeight,
        screenOn: true,
      });
    }

    this.syncWindowsMusicToPeer(conn);
    this.reofferPausedTransfers(conn);
    this.emitPeersState();
    void this.broadcastDisplayLayout();
    this.onStateChanged?.();
    return conn;
  }

  private unregisterPeer(peerId: string): void {
    const existing = this.peers.get(peerId);
    if (!existing) return;
    duoLogger.info('network', `Peer disconnected: ${existing.info.deviceName}`, { peerId, ip: existing.info.remoteIp });
    this.peers.delete(peerId);
    const pendingV = this.pendingPeerVideoSockets.get(peerId);
    if (pendingV) {
      this.pendingPeerVideoSockets.delete(peerId);
      try { pendingV.close(); } catch { /* ignore */ }
    }
    const pendingA = this.pendingPeerAudioSockets.get(peerId);
    if (pendingA) {
      this.pendingPeerAudioSockets.delete(peerId);
      try { pendingA.close(); } catch { /* ignore */ }
    }
    this.androidTracks.delete(peerId);
    this.netMesh.removePeerNode(peerId);

    // Release ONLY this peer's dedicated video socket & display slot — NEVER touch other extended displays!
    const dedicatedLocalVideo = this.localVideoSockets.get(peerId);
    if (dedicatedLocalVideo) {
      this.localVideoSockets.delete(peerId);
      try {
        dedicatedLocalVideo.close();
      } catch {
        // ignore
      }
    }
    if (this.activeAudioSourcePeerId === peerId) {
      this.activeAudioSourcePeerId = null;
    }
    if (this.peers.size === 0 && getAllUsbPortMappings().length === 0) {
      this.usbSessionHostRole = 'none';
      this.usbSessionHostName = '';
    }
    this.onPeerDisconnectedCb?.(peerId);
    this.sendToLocal({ type: 'peer_stream_cleanup', peerId });
    this.emitNetworkConnectivitySnapshot(true);

    if (this.activePeerId === peerId) {
      this.activePeerId = this.getPeers()[0]?.peerId || null;
    }
    this.emitPeersState();
    void this.broadcastDisplayLayout();
    this.onStateChanged?.();
  }

  private emitPeersState(): void {
    this.sendToLocal({
      type: 'peers_state',
      peer: this.getActivePeer(),
      peers: this.getPeers(),
      discoveredDevices: this.getDiscoveredDevices(),
      activePeerId: this.activePeerId,
      mesh: this.netMesh.getSnapshot(),
    });
  }

  private sendToLocal(payload: unknown): void {
    const raw = JSON.stringify(payload);
    for (const ws of this.localControls) {
      if (ws.readyState === WebSocket.OPEN) {
        ws.send(raw);
      }
    }
  }

  private notifyLocal(payload: unknown): void {
    this.sendToLocal(payload);
  }

  private sendToSpecificPeer(peer: PeerConnection, payload: unknown): void {
    if (peer.controlWs && peer.controlWs.readyState === WebSocket.OPEN) {
      peer.controlWs.send(JSON.stringify(payload));
    }
  }

  private broadcastToPeers(payload: unknown, audioSyncOnly = false): void {
    const raw = JSON.stringify(payload);
    for (const peer of this.peers.values()) {
      if (audioSyncOnly && !peer.info.audioSyncEnabled) continue;
      if (peer.controlWs && peer.controlWs.readyState === WebSocket.OPEN) {
        peer.controlWs.send(raw);
      }
    }
  }

  private handleControlSocket(
    ws: WebSocket,
    role: 'local' | 'peer',
    remoteIp: string,
    paramPeerId: string,
    paramOs: 'android' | 'windows' = 'android',
    isInternetTunnel = false,
    connectMode: 'manual' | 'auto' | 'legacy' = 'legacy'
  ): void {
    if (role === 'local') {
      this.localControls.add(ws);

      if (ws.readyState === WebSocket.OPEN) {
        ws.send(
          JSON.stringify({
            type: 'hub_snapshot',
            host: this.getHostInfo(),
            peer: this.getActivePeer(),
            peers: this.getPeers(),
            discoveredDevices: this.getDiscoveredDevices(),
            activePeerId: this.activePeerId,
            mesh: this.netMesh.getSnapshot(),
            transfers: this.getTransfers(),
            androidTracks: this.getAndroidTracks(),
          })
        );
        void this.getDisplayLayoutNodes().then((nodes) => {
          if (ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'display_layout_state', nodes, displays: nodes }));
          }
        });
        if (this.webViewers.size > 0 && ws.readyState === WebSocket.OPEN) {
          ws.send(
            JSON.stringify({
              type: 'pwa_stream_state',
              active: true,
              viewerCount: this.webViewers.size,
              ...this.pwaStreamConfig,
            })
          );
        }
      }

      ws.on('message', (data) => {
        const text = data.toString();
        try {
          const msg = JSON.parse(text) as Record<string, unknown>;
          const type = String(msg.type || '');

          // Handle remote screen rotation (Windows -> Android via Control WS + ADB; Windows -> Windows via WS)
          if (type === 'rotate_screen') {
            const targetId = String(msg.targetPeerId || this.activePeerId || '');
            const peer = this.peers.get(targetId);
            if (peer) {
              this.sendToSpecificPeer(peer, msg);
              if (peer.info.os === 'android') {
                const rot = msg.rotation === 'next' ? 'next' : Number(msg.rotation ?? 'next');
                void rotateAndroidScreenViaAdb(peer.info.remoteIp, rot);
              }
            }
            return;
          }

          // 1-click enable Android remote touch control (ADB auto-enable + fallback to Settings page on Android)
          if (type === 'enable_accessibility') {
            const targetId = String(msg.targetPeerId || this.activePeerId || '');
            const peer = this.peers.get(targetId);
            if (peer) {
              void ensureAndroidAccessibilityViaAdb(peer.info.usbSerial || peer.info.remoteIp, true).then((res) => {
                if (res.ok && res.bound) {
                  peer.info.accessibilityEnabled = true;
                  this.emitPeersState();
                } else if (!res.ok && !peer.info.accessibilitySettingsEnabled) {
                  this.sendToSpecificPeer(peer, { type: 'open_accessibility_settings', force: true });
                }
              });
            }
            return;
          }

          // Fleet-wide live language sync (Windows -> all connected Android devices + other local windows)
          if (type === 'set_language') {
            const lang = String(msg.lang || 'auto');
            const broadcast = msg.broadcast !== false;
            if (broadcast) {
              this.broadcastToPeers({ type: 'set_language', lang, broadcast: true, source: 'windows' }, false);
            }
            for (const localWs of this.localControls) {
              if (localWs !== ws && localWs.readyState === WebSocket.OPEN) {
                localWs.send(JSON.stringify({ type: 'set_language', lang, broadcast, source: 'windows' }));
              }
            }
            return;
          }

          if (type === 'set_battery_overlay') {
            const enabled = msg.enabled !== false;
            this.broadcastToPeers({ type: 'set_battery_overlay', enabled, broadcast: true, source: 'windows' }, false);
            for (const localWs of this.localControls) {
              if (localWs !== ws && localWs.readyState === WebSocket.OPEN) {
                localWs.send(JSON.stringify({ type: 'set_battery_overlay', enabled, broadcast: true, source: 'windows' }));
              }
            }
            return;
          }

          // Versioned Spatial Audio parameters, PTP burst sync & Acoustic Ping-Pong / TDMA Ranging (Host <-> Client)
          if (
            type === 'spatial_audio_params' ||
            type === 'spatial_calibration_sweep' ||
            type === 'ptp_burst_sync' ||
            type === 'acoustic_ranging_pingpong_req' ||
            type === 'acoustic_ranging_ready' ||
            type === 'acoustic_ranging_pingpong_res' ||
            type === 'acoustic_ranging_tdma_req' ||
            type === 'acoustic_ranging_tdma_go' ||
            type === 'acoustic_ranging_tdma_ready' ||
            type === 'acoustic_ranging_tdma_res'
          ) {
            const targetId = msg.targetPeerId ? String(msg.targetPeerId) : '';
            if (type === 'spatial_audio_params') {
              duoLogger.info('audio', 'Spatial audio applied', {
                deviceId: String(msg.deviceId || targetId),
                distanceM: Number(msg.distanceM ?? 0),
                finalGainDb: Number(msg.finalGainDb ?? 0),
                totalDelayMs: Number(msg.totalDelayMs ?? 0),
                acousticDelayMs: Number(msg.acousticDelayMs ?? 0),
                micDelayOffsetMs: Number(msg.micDelayOffsetMs ?? 0),
                version: Number(msg.version ?? 1),
              });
            }
            if (targetId && this.peers.has(targetId)) {
              this.sendToSpecificPeer(this.peers.get(targetId)!, msg);
            } else if (!targetId) {
              this.broadcastToPeers(msg, false);
            }
            return;
          }

          // Sync Windows-style Project Mode state (PC/Android only, Duplicate, Extend, Second screen only)
          if (type === 'project_mode_state') {
            const targetId = msg.targetPeerId ? String(msg.targetPeerId) : this.activePeerId;
            const mode = String(msg.mode || 'source_only') as ProjectMode;
            if (targetId && this.peers.has(targetId)) {
              const p = this.peers.get(targetId)!;
              p.info.projectMode = mode;
              p.info.displayMode = mode === 'extend' ? 'extend' : 'mirror';
              this.sendToSpecificPeer(p, msg);
              this.emitPeersState();
              void this.broadcastDisplayLayout();
            } else {
              this.broadcastToPeers(msg, false);
            }
            return;
          }

          // Hardware Source Volume Control (Windows Master Volume OR Specific/All Remote Peers)
          if (type === 'source_volume') {
            const targetOs = String(msg.target || 'windows');
            const act = String(msg.action || 'set');
            if (targetOs === 'windows' || targetOs === 'all') {
              const mySeq = ++this.winVolumeSeq;
              const op =
                act === 'get'
                  ? getWindowsMasterVolume()
                  : act === 'mute'
                    ? setWindowsMasterMute(Boolean(msg.muted))
                    : act === 'up' || act === 'down'
                      ? stepWindowsMasterVolume(act)
                      : setWindowsMasterVolume(Number(msg.level ?? 80));
              void op.then((st) => {
                if (mySeq !== this.winVolumeSeq) return;
                const now = Date.now();
                if (act === 'mute' || now - this.lastVolumeLogMs > 500) {
                  this.lastVolumeLogMs = now;
                  duoLogger.info('audio', `Windows Master Volume -> ${st.level}%${st.muted ? ' (MUTED)' : ''}`, { ok: st.ok });
                }
                const payload = {
                  type: 'source_volume_state',
                  source: 'windows',
                  level: st.level,
                  muted: st.muted,
                  deviceName: os.hostname(),
                };
                this.sendToLocal(payload);
                this.broadcastToPeers(payload, false);
              });
            }
            if (targetOs === 'all') {
              for (const peer of this.peers.values()) {
                this.sendToSpecificPeer(peer, msg);
              }
            } else if (targetOs !== 'windows') {
              const targetId = String(msg.targetPeerId || this.activePeerId || '');
              const peer = this.peers.get(targetId);
              if (peer) this.sendToSpecificPeer(peer, msg);
            }
            return;
          }

          if (type === 'music_precache' && Array.isArray(msg.trackIds)) {
            this.broadcastMusicPrecache(msg.trackIds as string[]);
            return;
          }

          if (type === 'apply_remote_clipboard') {
            void this.applyRemoteClipboardPayload(msg, undefined);
            return;
          }

          if (type === 'music_sync_play') {
            if (Array.from(this.localControls).some((c) => c.readyState === WebSocket.OPEN)) {
              this.sendToLocal({
                type: 'remote_music_play',
                trackId: String(msg.trackId || ''),
                source: (msg.source as 'windows' | 'android') || 'windows',
                streamPath: msg.streamPath ? String(msg.streamPath) : undefined,
                positionMs: Number(msg.positionMs || 0),
                qualityMode: String(msg.qualityMode || 'bit_perfect'),
                volume: typeof msg.volume === 'number' ? msg.volume : 0.85,
              });
            } else {
              void this.broadcastMusicSyncPlay({
                trackId: String(msg.trackId || ''),
                source: (msg.source as 'windows' | 'android') || 'windows',
                streamPath: msg.streamPath ? String(msg.streamPath) : undefined,
                positionMs: Number(msg.positionMs || 0),
                qualityMode: String(msg.qualityMode || 'bit_perfect'),
                leadTimeMs: Number(msg.leadTimeMs || 700),
                volume: typeof msg.volume === 'number' ? msg.volume : 0.85,
              });
            }
            return;
          }

          if (type === 'music_sync_retry') {
            const targetId = msg.targetPeerId ? String(msg.targetPeerId) : '';
            const target = targetId ? this.peers.get(targetId) : undefined;
            if (target) {
              target.info.audioSyncLagSkipped = false;
              target.info.audioSyncLagReason = '';
              target.info.audioSyncDriftMs = 0;
              this.emitPeersState();
              this.sendToSpecificPeer(target, { type: 'music_sync_retry', trackId: msg.trackId || this.syncPrepareTrackId });
            }
            return;
          }

          if (type === 'music_sync_beacon') {
            const members = [...this.peers.values()]
              .filter((p) => p.info.audioSyncEnabled && p.info.transport !== 'cloud')
              .sort((a, b) => (a.info.displaySlot || 99) - (b.info.displaySlot || 99))
              .map((p) => ({
                peerId: p.info.peerId,
                ip: p.info.remoteIp,
                slot: p.info.displaySlot || 99,
              }));
            this.broadcastToPeers(
              {
                ...msg,
                syncHostPeerId: 'windows-host',
                originHostPeerId: 'windows-host',
                originHostIp: this.getHostInfo().primaryIp,
                originHostPort: HUB_PORT,
                members,
              },
              true
            );
            return;
          }

          if (
            type === 'stream_start' ||
            type === 'audio_bridge_start' ||
            type === 'music_sync_pcm_start' ||
            type === 'project_mode_state'
          ) {
            if (type !== 'project_mode_state' || String(msg.mode || 'source_only') !== 'source_only') {
              this.lockWindowsAsHost(`local_cmd:${type}`);
            }
          }

          if (type === 'usb_role_claimed') {
            const role = String(msg.role || 'host_by_windows');
            const targetSerial = typeof msg.serial === 'string' && msg.serial.trim() ? msg.serial.trim() : undefined;
            this.clearUserDisconnected(targetSerial ? [targetSerial] : undefined);
            this.usbSessionHostRole = 'self';
            this.usbSessionHostName = os.hostname();
            this.pendingUsbModeChooser = true;
            duoLogger.info('network', `USB/Type-C HOST locked to THIS Windows PC (${this.usbSessionHostName}) — auto-connecting attached USB devices`);
            this.broadcastToPeers({ ...msg, role, hostName: this.usbSessionHostName }, false);
            this.sendToLocal({ type: 'usb_role_claimed', role, hostName: this.usbSessionHostName });
            // Immediately nudge attached USB devices via ADB to auto-connect over 127.0.0.1:19840 (100% offline!)
            void this.usbMonitor.nudgeUsbAutoConnectAll(this.usbSessionHostName, targetSerial);
            const liveUsbPeer = Array.from(this.peers.values()).find((p) => p.info.transport === 'usb' && p.info.connected);
            if (liveUsbPeer) {
              this.pendingUsbModeChooser = false;
              this.sendToLocal({ type: 'usb_mode_chooser_prompt', peer: liveUsbPeer.info });
            }
            return;
          }

          if (msg.broadcast === true || type === 'music_sync_beacon' || type === 'audio_bridge_start' || type === 'audio_bridge_stop' || type === 'music_control') {
            this.broadcastToPeers(msg, type.startsWith('music_'));
            return;
          }

          const targetId = msg.targetPeerId ? String(msg.targetPeerId) : this.activePeerId;
          if (targetId && this.peers.has(targetId)) {
            const peer = this.peers.get(targetId)!;
            this.sendToSpecificPeer(peer, msg);
            // Seamless ADB fallback if Accessibility Service is not yet active on a local/USB Android peer
            if (
              peer.info.os === 'android' &&
              !peer.info.accessibilityEnabled &&
              peer.info.transport !== 'cloud' &&
              (type === 'touch' ||
                type === 'mouse_scroll' ||
                type === 'android_action' ||
                type === 'key' ||
                type === 'text')
            ) {
              this.dispatchAdbFallbackInput(peer, msg);
            }
          }
        } catch {
          // ignore
        }
      });

      ws.on('close', () => {
        this.localControls.delete(ws);
      });
      return;
    }

    // Peer (Android OR another Windows PC!) connected! Keep ALL simultaneous devices alive in `this.peers`!
    const peerId = this.resolvePeerKey(remoteIp, paramPeerId);
    const knownDisc = this.discoveredDevices.get(peerId);
    if (connectMode === 'manual') {
      this.clearUserDisconnected([peerId, knownDisc?.hardwareSerial]);
    } else {
      const disconnectedTs = this.getUserDisconnectedTimestamp(peerId, knownDisc?.hardwareSerial);
      const shouldRejectAuto =
        disconnectedTs > 0 &&
        (connectMode === 'auto' || Date.now() - disconnectedTs < DuoHubServer.USER_DISCONNECT_LEGACY_GRACE_MS);
      if (shouldRejectAuto) {
        duoLogger.info(
          'network',
          `Rejected automatic reconnect from user-disconnected peer ${knownDisc?.name || peerId} (mode=${connectMode})`
        );
        try {
          if (ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'host_disconnect', reason: 'user_disconnect', exitSecondaryApp: false }));
          }
          ws.close(4001, 'user_disconnect');
        } catch {
          // ignore
        }
        return;
      }
    }
    const isHotspotSubnet =
      remoteIp.startsWith('192.168.49.') ||
      remoteIp.startsWith('192.168.137.') ||
      remoteIp.startsWith('192.168.43.') ||
      (Boolean(this.softAp?.getSnapshot().active) && !this.getNetworkConnectivitySnapshot().hasExternalNetwork);
    const transport: 'usb' | 'lan' | 'p2p' | 'cloud' = isInternetTunnel
      ? 'cloud'
      : remoteIp === '127.0.0.1'
        ? 'usb'
        : isHotspotSubnet
          ? 'p2p'
          : 'lan';
    const peer = this.registerPeer(peerId, remoteIp, transport, ws, paramOs);

    ws.on('message', (data) => {
      const text = data.toString();
      let msg: Record<string, unknown>;
      try {
        msg = JSON.parse(text);
      } catch {
        return;
      }
      this.processIncomingPeerControl(peer, msg, ws);
    });

    ws.on('close', (code, reasonBuf) => {
      const closeReason = Buffer.isBuffer(reasonBuf) ? reasonBuf.toString('utf8') : String(reasonBuf || '');
      const current = this.peers.get(peerId);
      if (current && current.controlWs === ws) {
        if (code === 4001 || closeReason === 'user_disconnect') {
          this.markPeerUserDisconnected(current);
          duoLogger.info('network', `Peer ${current.info.deviceName} (${peerId}) disconnected by user -> auto-reconnect suppressed`);
        }
        this.unregisterPeer(peerId);
      }
    });
  }

  private processIncomingPeerControl(peer: PeerConnection, msg: Record<string, unknown>, replyWs: WebSocket): void {
    const type = String(msg.type || '');
    // When Windows is on the Lock / Login / UAC Secure Desktop (WinSta0\Winlogon), route remote
    // mouse/keyboard events to the SYSTEM Secure Desktop helper so Android can unlock Windows!
    // On normal Default desktop this returns false immediately and leaves standard LAN input untouched.
    if (
      this.secureDesktopInputInterceptor &&
      (type === 'mouse_move' ||
        type === 'mouse_button' ||
        type === 'mouse_scroll' ||
        type === 'touch' ||
        type === 'key' ||
        type === 'text' ||
        type === 'text_delta' ||
        type === 'win_shortcut') &&
      this.secureDesktopInputInterceptor(msg)
    ) {
      return;
    }
    switch (type) {
      // Precision NTP-style clock sync (<0.1ms jitter) for multi-room Hi-Res audio synchronization!
      case 'clock_sync_req':
        if (replyWs.readyState === WebSocket.OPEN) {
          const t2Us = getHostMonoUs();
          replyWs.send(
            JSON.stringify({
              type: 'clock_sync_res',
              t0: msg.t0,
              t1Us: msg.t1Us || 0,
              t2Us,
              t3Us: getHostMonoUs(),
              serverNow: Date.now(),
            })
          );
        }
        return;

      case 'ping':
        if (replyWs.readyState === WebSocket.OPEN) {
          replyWs.send(JSON.stringify({ type: 'pong', t: msg.t, serverNow: Date.now() }));
        }
        return;

      case 'pong': {
        const sent = Number(msg.t || 0);
        if (sent > 0) {
          peer.info.rttMs = Math.max(1, Math.round(Date.now() - sent));
          this.sendToLocal({ type: 'pong', t: sent, peerId: peer.info.peerId, rttMs: peer.info.rttMs });
        }
        return;
      }

      case 'music_all_sync_request':
        this.sendToLocal({
          type: 'music_all_sync_request',
          fromPeerId: peer.info.peerId,
          deviceName: peer.info.deviceName,
        });
        break;
      case 'acoustic_ranging_ready':
      case 'acoustic_ranging_pingpong_res':
      case 'acoustic_ranging_tdma_ready':
      case 'acoustic_ranging_tdma_res':
        this.sendToLocal({
          ...msg,
          type: msg.type,
          fromPeerId: peer.info.peerId,
          deviceId: String(msg.deviceId || peer.info.peerId),
        });
        break;
      case 'acoustic_ranging_pingpong_req':
      case 'acoustic_ranging_tdma_req':
      case 'acoustic_ranging_tdma_go':
      case 'spatial_calibration_sweep': {
        const targetId = msg.targetPeerId ? String(msg.targetPeerId) : '';
        if (targetId && targetId !== peer.info.peerId && this.peers.has(targetId)) {
          // Relay directly to another connected Android peer if explicitly addressed
          this.sendToSpecificPeer(this.peers.get(targetId)!, {
            ...msg,
            fromPeerId: peer.info.peerId,
          });
        } else {
          // Addressed to Windows Host -> forward to Electron renderer Responder!
          this.sendToLocal({
            ...msg,
            type: msg.type,
            fromPeerId: peer.info.peerId,
          });
        }
        break;
      }
      case 'hello':
        {
          const incomingName = String(msg.deviceName || '').trim();
          const chosenRaw =
            !this.isGenericDeviceName(incomingName, peer.info.remoteIp)
              ? incomingName
              : !this.isGenericDeviceName(peer.info.deviceName, peer.info.remoteIp)
                ? peer.info.deviceName
                : incomingName || peer.info.deviceName;
          peer.info.deviceName = this.displayManager?.getAlias(peer.info.peerId, chosenRaw) || chosenRaw;
        }
        if (typeof msg.version === 'string' && msg.version.trim()) {
          peer.info.version = msg.version.trim();
        }
        if (typeof msg.deviceModel === 'string' && msg.deviceModel.trim()) {
          peer.info.deviceModel = msg.deviceModel.trim();
        }
        if (msg.os === 'windows' || msg.os === 'android') {
          peer.info.os = msg.os;
        }
        peer.info.screenWidth = Number(msg.screenWidth || peer.info.screenWidth);
        peer.info.screenHeight = Number(msg.screenHeight || peer.info.screenHeight);
        if (typeof msg.refreshRate === 'number' && msg.refreshRate >= 30 && msg.refreshRate <= 240) {
          peer.info.refreshRate = Math.round(msg.refreshRate);
        }
        if (peer.info.transport === 'usb' && peer.info.os === 'android') {
          const incomingSerial = typeof msg.usbSerial === 'string' && msg.usbSerial.trim() ? msg.usbSerial.trim() : '';
          const mapped =
            (incomingSerial ? getUsbPortMapping(incomingSerial) : null) ||
            (peer.info.deviceModel ? getUsbPortMapping(peer.info.deviceModel) : null) ||
            getUsbPortMapping(peer.info.deviceName) ||
            getAllUsbPortMappings().find((m) =>
              !Array.from(this.peers.values()).some(
                (other) => other.info.peerId !== peer.info.peerId && other.info.meshProxyPort === m.localHubPort
              )
            ) ||
            getAllUsbPortMappings()[0];
          if (incomingSerial || mapped?.serial) {
            peer.info.usbSerial = incomingSerial || mapped?.serial;
          }
          peer.info.androidHttpPort = mapped?.localMediaPort || Number(msg.androidHttpPort || ANDROID_MEDIA_PORT);
          peer.info.meshProxyPort = mapped?.localHubPort || Number(msg.meshProxyPort || ANDROID_MESH_PROXY_PORT);
          if (this.pendingUsbModeChooser) {
            this.pendingUsbModeChooser = false;
            this.sendToLocal({ type: 'usb_mode_chooser_prompt', peer: peer.info });
          }
        } else {
          peer.info.androidHttpPort = Number(msg.androidHttpPort || ANDROID_MEDIA_PORT);
          peer.info.meshProxyPort = Number(msg.meshProxyPort || ANDROID_MESH_PROXY_PORT);
        }
        if (Array.isArray(msg.netInterfaces)) {
          peer.info.netInterfaces = msg.netInterfaces.map(String);
        }
        if (typeof msg.estimatedMbps === 'number' && msg.estimatedMbps > 0) {
          peer.info.estimatedMbps = Math.round(msg.estimatedMbps);
        }
        if (peer.info.os === 'windows') {
          peer.info.accessibilityEnabled = true;
          peer.info.accessibilitySettingsEnabled = true;
        } else {
          if (typeof msg.accessibilityEnabled === 'boolean') {
            peer.info.accessibilityEnabled = msg.accessibilityEnabled;
          }
          if (typeof msg.accessibilitySettingsEnabled === 'boolean') {
            peer.info.accessibilitySettingsEnabled = msg.accessibilitySettingsEnabled;
          }
        }
        const helloHwSerial =
          (typeof msg.hardwareSerial === 'string' && msg.hardwareSerial.trim()) ||
          (typeof msg.usbSerial === 'string' && msg.usbSerial.trim()) ||
          peer.info.usbSerial ||
          '';
        if (helloHwSerial && !/^\d{1,3}(?:\.\d{1,3}){3}:\d+$/.test(helloHwSerial)) {
          peer.info.hardwareSerial = helloHwSerial;
        }
        if (msg.userInitiated === true) {
          this.clearUserDisconnected([peer.info.peerId, peer.info.usbSerial, peer.info.hardwareSerial]);
        } else if (
          msg.autoReconnect === true &&
          this.getUserDisconnectedTimestamp(peer.info.peerId, peer.info.usbSerial, peer.info.hardwareSerial) > 0
        ) {
          duoLogger.info(
            'network',
            `Rejected autoReconnect hello from user-disconnected peer ${peer.info.deviceName} (${peer.info.peerId})`
          );
          this.sendToSpecificPeer(peer, {
            type: 'host_disconnect',
            reason: 'user_disconnect',
            exitSecondaryApp: false,
          });
          setTimeout(() => {
            try { replyWs.close(4001, 'user_disconnect'); } catch { /* ignore */ }
          }, 40);
          this.unregisterPeer(peer.info.peerId);
          return;
        } else {
          // Deliberate reconnect from an older client after the post-disconnect grace window
          this.clearUserDisconnected([peer.info.peerId, peer.info.usbSerial, peer.info.hardwareSerial]);
        }
        if (peer.info.remoteIp !== '127.0.0.1' || msg.localIp || peer.info.transport === 'usb') {
          this.upsertDiscoveredDevice({
            id: peer.info.peerId,
            name: peer.info.deviceName,
            ip: peer.info.remoteIp !== '127.0.0.1' ? peer.info.remoteIp : String(msg.localIp || peer.info.remoteIp || '127.0.0.1'),
            os: peer.info.os,
            port: Number(msg.port || HUB_PORT),
            mac: msg.mac ? String(msg.mac) : undefined,
            hardwareSerial: peer.info.hardwareSerial,
            deviceModel: peer.info.deviceModel,
            transport: peer.info.transport,
            screenWidth: peer.info.screenWidth,
            screenHeight: peer.info.screenHeight,
            screenOn: true,
            version: peer.info.version,
            duoInstalled: true,
          });
        }
        // Automatically enable/rebind DUO Accessibility Service via ADB if Android connected locally/USB and currently unbound!
        if (peer.info.os === 'android' && !peer.info.accessibilityEnabled && peer.info.transport !== 'cloud') {
          void ensureAndroidAccessibilityViaAdb(peer.info.usbSerial || peer.info.remoteIp, true).then((res) => {
            if (res.ok && !res.bound) {
              // ADB is online and ready to seamlessly carry KVM input even if OS holds CR FGSA DEAD
              peer.info.adbInputFallbackActive = true;
              this.sendToSpecificPeer(peer, { type: 'kvm_adb_fallback_active', active: true });
              this.emitPeersState();
            }
          });
        }
        this.netMesh.upsertPeerNode({
          peerId: peer.info.peerId,
          name: peer.info.deviceName,
          ip: peer.info.remoteIp,
          transport: peer.info.transport,
          proxyPort: peer.info.meshProxyPort,
          interfaces: peer.info.netInterfaces,
          estimatedMbps: peer.info.estimatedMbps,
          rttMs: peer.info.rttMs,
        });
        this.emitPeersState();
        void this.broadcastDisplayLayout();
        return;

      case 'net_telemetry':
        if (Array.isArray(msg.interfaces)) peer.info.netInterfaces = msg.interfaces.map(String);
        if (typeof msg.estimatedMbps === 'number') peer.info.estimatedMbps = Math.round(msg.estimatedMbps);
        if (typeof msg.proxyPort === 'number' && peer.info.transport !== 'usb') {
          peer.info.meshProxyPort = msg.proxyPort;
        }
        this.netMesh.upsertPeerNode({
          peerId: peer.info.peerId,
          name: peer.info.deviceName,
          ip: peer.info.remoteIp,
          transport: peer.info.transport,
          proxyPort: peer.info.meshProxyPort,
          interfaces: peer.info.netInterfaces,
          estimatedMbps: peer.info.estimatedMbps,
          rttMs: peer.info.rttMs,
          sharingEnabled: msg.sharingEnabled !== false,
        });
        this.emitPeersState();
        return;

      case 'music_sync_ready': {
        const trackId = String(msg.trackId || '');
        if (trackId && trackId === this.syncPrepareTrackId) {
          this.syncReadyPeers.add(peer.info.peerId);
          peer.info.audioSyncLagSkipped = false;
          peer.info.audioSyncLagReason = '';
          this.syncReadyResolve?.();
        }
        return;
      }

      case 'music_sync_lag_skip': {
        const driftMs = Math.round(Number(msg.driftMs || 0));
        const reason = String(msg.reason || (driftMs ? `drift_${driftMs}ms` : 'lag'));
        peer.info.audioSyncLagSkipped = true;
        peer.info.audioSyncLagReason = reason;
        peer.info.audioSyncDriftMs = driftMs;
        duoLogger.warn('audio', `${peer.info.deviceName} too laggy (${reason}) -> marked RED & temporarily skipped from sync`);
        this.emitPeersState();
        return;
      }

      case 'music_sync_retry': {
        peer.info.audioSyncLagSkipped = false;
        peer.info.audioSyncLagReason = '';
        peer.info.audioSyncDriftMs = 0;
        this.emitPeersState();
        return;
      }

      case 'music_sync_sample_stats': {
        const errUs = Math.round(Number(msg.phaseErrorUs || 0));
        const skew = Math.round(Number(msg.skewPpm || 0));
        const ptpRtt = Math.round(Number(msg.ptpRttUs || 0));
        peer.info.audioSyncErrorUs = errUs;
        peer.info.audioSyncSkewPpm = skew;
        peer.info.audioSyncPtpRttUs = ptpRtt;
        peer.info.audioSyncDriftMs = Math.round(errUs / 1000);
        this.emitPeersState();
        return;
      }

      case 'audio_sync_handoff': {
        duoLogger.info('audio', `Received Audio Sync Host handoff back from ${peer.info.deviceName}`, {
          trackId: msg.trackId,
          posMs: msg.positionMs,
          playing: msg.playing,
        });
        this.broadcastToPeers({ type: 'audio_sync_host_reclaim' }, false);
        this.sendToLocal({ ...msg, fromPeerId: peer.info.peerId, deviceName: peer.info.deviceName });
        return;
      }

      case 'music_cache_status': {
        const trackId = String(msg.trackId || '');
        const pct = Math.max(0, Math.min(100, Math.round(Number(msg.progress || 0))));
        if (trackId) {
          peer.info.cachedTracks = { ...peer.info.cachedTracks, [trackId]: pct };
          this.sendToLocal({
            type: 'music_cache_status',
            peerId: peer.info.peerId,
            deviceName: peer.info.deviceName,
            trackId,
            progress: pct,
            cached: pct >= 100,
          });
          this.emitPeersState();
        }
        return;
      }

      case 'accessibility_status':
        peer.info.accessibilityEnabled = Boolean(msg.enabled);
        if (typeof msg.settingsEnabled === 'boolean') {
          peer.info.accessibilitySettingsEnabled = msg.settingsEnabled;
        }
        if (peer.info.accessibilityEnabled) {
          peer.info.adbInputFallbackActive = false;
        } else if (peer.info.os === 'android' && peer.info.transport !== 'cloud') {
          void ensureAndroidAccessibilityViaAdb(peer.info.usbSerial || peer.info.remoteIp, false).then((res) => {
            if (res.ok && !res.bound) {
              peer.info.adbInputFallbackActive = true;
              this.sendToSpecificPeer(peer, { type: 'kvm_adb_fallback_active', active: true });
              this.emitPeersState();
            }
          });
        }
        this.emitPeersState();
        return;

      case 'device_orientation': {
        const prevW = Number(peer.info.screenWidth || 0);
        const prevH = Number(peer.info.screenHeight || 0);
        const newW = Number(msg.width || prevW);
        const newH = Number(msg.height || prevH);
        const wasPortrait = prevH > prevW && prevW > 0;
        const isPortrait = newH > newW && newW > 0;
        const flipped = prevW > 0 && prevH > 0 && wasPortrait !== isPortrait;

        peer.info.screenWidth = newW;
        peer.info.screenHeight = newH;
        if (typeof msg.rotation === 'number') peer.info.rotation = msg.rotation;
        this.emitPeersState();
        void this.broadcastDisplayLayout();

        // If this peer is actively in Extend mode and rotated portrait <-> landscape,
        // automatically rotate/resize its Windows virtual display to fill 100% fullscreen!
        if (flipped && this.displayManager && newW > 0 && newH > 0) {
          const slot = this.displayManager.getSlotForPeer?.(peer.info.peerId);
          if (slot && (slot.projectMode === 'extend' || slot.mode === 'extend')) {
            void this.displayManager
              .applyWindowsProject({
                mode: 'extend',
                peerId: peer.info.peerId,
                peerName: peer.info.deviceName,
                width: newW,
                height: newH,
                position: slot.position || 'right',
                onRestoreRequested: () => {},
              })
              .then((res) => {
                void this.broadcastDisplayLayout();
                this.sendToLocal({
                  type: 'peer_orientation_changed',
                  peerId: peer.info.peerId,
                  peerName: peer.info.deviceName,
                  width: newW,
                  height: newH,
                  rotation: msg.rotation,
                  slot: res.slot || null,
                });
              })
              .catch(() => {});
          }
        }
        return;
      }

      case 'source_volume': {
        const targetOs = String(msg.target || 'windows');
        const act = String(msg.action || 'set');
        const mySeq = ++this.winVolumeSeq;
        const op =
          act === 'get'
            ? getWindowsMasterVolume()
            : act === 'mute'
              ? setWindowsMasterMute(Boolean(msg.muted))
              : act === 'up' || act === 'down'
                ? stepWindowsMasterVolume(act)
                : setWindowsMasterVolume(Number(msg.level ?? 80));
        void op.then((st) => {
          if (mySeq !== this.winVolumeSeq) return;
          const now = Date.now();
          if (act === 'mute' || now - this.lastVolumeLogMs > 500) {
            this.lastVolumeLogMs = now;
            duoLogger.info('audio', `Remote peer set Windows Master Volume -> ${st.level}%${st.muted ? ' (MUTED)' : ''}`, {
              from: peer.info.deviceName,
              target: targetOs,
              ok: st.ok,
            });
          }
          const payload = {
            type: 'source_volume_state',
            source: 'windows',
            level: st.level,
            muted: st.muted,
            deviceName: os.hostname(),
          };
          this.sendToLocal(payload);
          this.broadcastToPeers(payload, false);
        });
        if (targetOs === 'all') {
          for (const other of this.peers.values()) {
            if (other.info.peerId !== peer.info.peerId) {
              this.sendToSpecificPeer(other, msg);
            }
          }
        }
        return;
      }

      case 'source_volume_state': {
        peer.info.volumeLevel = Number(msg.level ?? peer.info.volumeLevel ?? 80);
        peer.info.volumeMuted = Boolean(msg.muted);
        this.sendToLocal({
          ...msg,
          fromPeerId: peer.info.peerId,
          deviceName: peer.info.deviceName,
        });
        return;
      }

      case 'wake_host': {
        const ok = wakeWindowsDisplay();
        this.sendToSpecificPeer(peer, { type: 'host_awake', ok });
        return;
      }

      // Android requests changing Windows-style Project Mode (PC/Android only, Duplicate, Extend, KVM, Second screen only)
      case 'project_mode_request': {
        const mode = String(msg.mode || 'duplicate') as 'source_only' | 'duplicate' | 'extend' | 'second_only' | 'kvm';
        peer.info.projectMode = mode;
        peer.info.displayMode = mode === 'extend' ? 'extend' : 'mirror';
        this.emitPeersState();
        this.sendToLocal({
          type: 'project_mode_request',
          mode,
          direction: String(msg.direction || 'win_to_android'),
          position: String(msg.position || 'right'),
          fromPeerId: peer.info.peerId,
          fromDeviceName: peer.info.deviceName,
        });
        return;
      }

      case 'second_screen_frame_ready': {
        this.sendToLocal({
          type: 'second_screen_frame_ready',
          peerId: peer.info.peerId,
          deviceName: peer.info.deviceName,
          ready: Boolean(msg.ready ?? true),
          mode: String(msg.mode || 'second_only'),
        });
        return;
      }

      case 'video_stats': {
        const fps = Math.max(0, Math.round(Number(msg.fps || 0)));
        const width = Math.max(0, Math.round(Number(msg.width || 0)));
        const height = Math.max(0, Math.round(Number(msg.height || 0)));
        this.peerLiveStats.set(peer.info.peerId, {
          liveFps: fps,
          streamWidth: width,
          streamHeight: height,
          updatedAt: Date.now(),
        });
        this.sendToLocal({
          type: 'peer_video_stats',
          peerId: peer.info.peerId,
          fps,
          width,
          height,
          bitrateMbps: Number(msg.bitrateMbps || 0),
        });
        return;
      }

      // Cross-platform Display Arrangement & Custom Alias & Identify commands from remote peers!
      case 'get_display_layout': {
        void this.getDisplayLayoutNodes().then((nodes) => {
          this.sendToSpecificPeer(peer, { type: 'display_layout_state', nodes, displays: nodes });
        });
        return;
      }

      case 'apply_display_layout': {
        const rawNodes = Array.isArray(msg.nodes) ? msg.nodes : Array.isArray(msg.displays) ? msg.displays : [];
        if (this.displayManager && rawNodes.length > 0) {
          void this.displayManager
            .applyDisplayLayout(
              rawNodes.map((n: Record<string, unknown>) => ({
                deviceId: String(n.deviceId || ''),
                x: Number(n.x || 0),
                y: Number(n.y || 0),
                isPrimary: Boolean(n.isPrimary),
              }))
            )
            .then(() => this.broadcastDisplayLayout());
        }
        return;
      }

      case 'set_display_alias': {
        const devId = String(msg.deviceId || peer.info.peerId);
        const customName = String(msg.customName || '');
        if (this.displayManager && devId) {
          this.displayManager.setCustomAlias(devId, customName);
          void this.broadcastDisplayLayout();
        }
        return;
      }

      case 'identify_displays': {
        void this.identifyAllDisplays(Number(msg.durationMs || 3000));
        return;
      }

      // Fleet-wide live language sync (Android -> Windows PC + ALL other connected Android devices!)
      case 'set_language': {
        const lang = String(msg.lang || 'auto');
        const broadcast = msg.broadcast !== false;
        if (broadcast) {
          this.sendToLocal({
            type: 'set_language',
            lang,
            broadcast: true,
            fromPeerId: peer.info.peerId,
            fromDeviceName: peer.info.deviceName,
          });
          for (const other of this.peers.values()) {
            if (other.info.peerId === peer.info.peerId) continue;
            this.sendToSpecificPeer(other, {
              type: 'set_language',
              lang,
              broadcast: true,
              fromPeerId: peer.info.peerId,
              fromDeviceName: peer.info.deviceName,
            });
          }
        }
        return;
      }

      case 'set_battery_overlay': {
        const enabled = msg.enabled !== false;
        this.sendToLocal({
          type: 'set_battery_overlay',
          enabled,
          broadcast: true,
          fromPeerId: peer.info.peerId,
        });
        for (const other of this.peers.values()) {
          if (other.info.peerId === peer.info.peerId) continue;
          this.sendToSpecificPeer(other, {
            type: 'set_battery_overlay',
            enabled,
            broadcast: true,
            fromPeerId: peer.info.peerId,
          });
        }
        return;
      }

      case 'custom_keys_state': {
        this.sendToLocal({
          type: 'custom_keys_state',
          bindings: msg.bindings || {},
          learningSlot: String(msg.learningSlot || ''),
          fromPeerId: peer.info.peerId,
        });
        return;
      }

      // Android requests rotating Windows PC screen!
      case 'rotate_screen': {
        const rot = msg.rotation === 'next' ? 'next' : Number(msg.rotation ?? 'next');
        const res = rotatePrimaryDisplay(rot);
        this.sendToSpecificPeer(peer, {
          type: 'windows_rotated',
          ok: res.ok,
          orientation: res.orientation,
          width: res.width,
          height: res.height,
        });
        this.sendToLocal({ type: 'host_orientation_changed', ...res });
        return;
      }

      // Direct Win32 input injection (<0.1ms!) — maps Extended Monitor #2..#N touches directly to their monitor rect!
      case 'mouse_move': {
        const targetRect = this.extendedRectResolver?.(peer.info.peerId);
        if (msg.relative) moveMouseRelative(Number(msg.dx || 0), Number(msg.dy || 0));
        else moveMouseNormalized(Number(msg.x || 0), Number(msg.y || 0), targetRect);
        if (msg.probeCursor) {
          const pid = peer.info.peerId;
          const prevT = this.cursorProbeTimers.get(pid);
          if (prevT) clearTimeout(prevT);
          const t = setTimeout(() => {
            this.cursorProbeTimers.delete(pid);
            this.sendToSpecificPeer(peer, {
              type: 'cursor_state',
              isIBeam: isWin32CursorIBeam(),
            });
          }, 45);
          this.cursorProbeTimers.set(pid, t);
        }
        return;
      }

      case 'mouse_button': {
        const targetRect = this.extendedRectResolver?.(peer.info.peerId);
        const btn = (msg.button as 'left' | 'right' | 'middle') || 'left';
        const act = (msg.action as 'down' | 'up' | 'click' | 'dblclick' | 'word_select_down') || 'click';
        mouseButton(
          btn,
          act,
          typeof msg.x === 'number' ? msg.x : undefined,
          typeof msg.y === 'number' ? msg.y : undefined,
          targetRect
        );
        if (btn === 'left' && (act === 'click' || act === 'dblclick' || act === 'up')) {
          this.schedulePeerImeFocusCheck(peer, true, getWin32CursorPos());
        } else if (btn === 'right' && (act === 'click' || act === 'up')) {
          // Right-clicking opens context menu -> hide soft keyboard cleanly like Windows Tablet Mode
          const prev = this.imeCheckTimers.get(peer.info.peerId);
          if (prev) prev.forEach((t) => clearTimeout(t));
          this.imeSeq += 1;
          this.sendToSpecificPeer(peer, {
            type: 'remote_ime_state',
            active: false,
            retrigger: false,
            seq: this.imeSeq,
          });
        }
        return;
      }

      case 'mouse_scroll': {
        const targetRect = this.extendedRectResolver?.(peer.info.peerId);
        mouseScroll(
          Number(msg.dx || 0),
          Number(msg.dy || 0),
          typeof msg.x === 'number' ? msg.x : undefined,
          typeof msg.y === 'number' ? msg.y : undefined,
          targetRect
        );
        return;
      }

      case 'touch': {
        const targetRect = this.extendedRectResolver?.(peer.info.peerId);
        const act = String(msg.action || '');
        const tx = Number(msg.x || 0);
        const ty = Number(msg.y || 0);
        if (act === 'down') mouseButton('left', 'down', tx, ty, targetRect);
        else if (act === 'move') moveMouseNormalized(tx, ty, targetRect);
        else if (act === 'up' || act === 'cancel') {
          mouseButton('left', 'up', tx, ty, targetRect);
          if (act === 'up') this.schedulePeerImeFocusCheck(peer, true, getWin32CursorPos());
        }
        return;
      }

      case 'query_ime_state': {
        const textOnly = Boolean(msg.textOnly);
        this.schedulePeerImeFocusCheck(peer, !textOnly, textOnly ? null : undefined, textOnly);
        return;
      }

      case 'key': {
        const k = msg.key ? String(msg.key) : undefined;
        const c = msg.code ? String(msg.code) : undefined;
        const ctrl = Boolean(msg.ctrl);
        if (ctrl && !msg.alt && !msg.meta && (k?.toLowerCase() === 'v' || c === 'KeyV')) {
          if (typeof msg.text === 'string' && msg.text.length > 0) {
            this.applyRemoteClipboardText(msg.text, peer.info.peerId);
          }
        }
        keyEvent(
          (msg.action as 'down' | 'up' | 'press') || 'press',
          c,
          k,
          {
            ctrl,
            alt: Boolean(msg.alt),
            shift: Boolean(msg.shift),
            meta: Boolean(msg.meta),
          }
        );
        if (ctrl && !msg.alt && !msg.meta && (k?.toLowerCase() === 'c' || k?.toLowerCase() === 'x' || c === 'KeyC' || c === 'KeyX')) {
          this.scheduleClipboardPushAfterCopy(peer);
        }
        return;
      }

      case 'clipboard_sync': {
        void this.applyRemoteClipboardPayload(msg, peer);
        return;
      }

      case 'text':
        typeUnicodeText(String(msg.text || ''));
        return;

      case 'text_delta':
        applyTextDelta(Number(msg.deleteBefore || 0), String(msg.text || ''));
        return;

      case 'win_shortcut': {
        const sc = String(msg.shortcut || '');
        if (sc === 'paste' && typeof msg.text === 'string' && msg.text.length > 0) {
          this.applyRemoteClipboardText(msg.text, peer.info.peerId);
        }
        triggerWinShortcut(sc);
        if (sc === 'copy' || sc === 'cut') {
          this.scheduleClipboardPushAfterCopy(peer);
        }
        return;
      }

      case 'music_remote_control': {
        this.sendToLocal({
          type: 'remote_music_control',
          action: String(msg.action || 'toggle'),
          positionMs: typeof msg.positionMs === 'number' ? msg.positionMs : undefined,
        });
        return;
      }

      case 'music_library_sync':
        if (msg.source === 'android' && Array.isArray(msg.tracks)) {
          const list = (msg.tracks as MusicTrack[]).map((t) => ({
            ...t,
            source: 'android' as const,
            streamPath: `/api/android-music/stream/${encodeURIComponent(peer.info.peerId)}/${encodeURIComponent(t.id)}`,
          }));
          this.androidTracks.set(peer.info.peerId, list);
          this.sendToLocal({ type: 'music_library_sync', source: 'android', tracks: this.getAndroidTracks() });
        }
        return;

      case 'file_progress': {
        const id = String(msg.id || '');
        const existing = this.transfers.get(id);
        if (existing) {
          existing.transferred = Number(msg.transferred ?? existing.transferred);
          existing.status = (msg.status as FileTransferRecord['status']) || existing.status;
          if (msg.error) existing.error = String(msg.error);
          this.sendToLocal({ type: 'file_transfer_update', transfer: existing });
        }
        return;
      }

      case 'usb_connect_decision': {
        const accepted = Boolean(msg.accepted);
        const role = String(msg.role || 'client');
        const serial = String(msg.usbSerial || '');
        if (serial) this.usbMonitor.markHandled(serial);
        duoLogger.info('network', `USB/Type-C connect decision from ${peer.info.deviceName}: ${accepted ? `ACCEPTED (role=${role})` : 'DECLINED'}`);
        if (accepted && role === 'host') {
          this.usbSessionHostRole = 'peer';
          this.usbSessionHostName = peer.info.deviceName;
          // Auto-dismiss USB prompt on ALL devices immediately!
          this.broadcastToPeers({ type: 'usb_role_claimed', role: 'host_by_peer', hostName: peer.info.deviceName }, false);
          this.sendToLocal({ type: 'usb_role_claimed', role: 'host_by_peer', hostName: peer.info.deviceName });
        }
        this.sendToLocal({
          type: 'usb_connect_decision',
          accepted,
          role,
          peer: peer.info,
          usbSerial: serial,
        });
        if (accepted && role === 'host') {
          void this.triggerBecomeSecondaryForPeer(peer, {
            hostIp: typeof msg.hostIp === 'string' ? msg.hostIp : undefined,
            hostPort: typeof msg.hostPort === 'number' ? msg.hostPort : undefined,
            usbSerial: serial || peer.info.usbSerial || undefined,
          });
        } else if (accepted && this.usbSessionHostRole !== 'peer' && (this.usbSessionHostRole === 'none' || this.pendingUsbModeChooser)) {
          this.pendingUsbModeChooser = false;
          this.sendToLocal({ type: 'usb_mode_chooser_prompt', peer: peer.info });
        }
        return;
      }

      case 'audio_bridge_start': {
        if (String(msg.direction || '') === 'android_to_win') {
          this.activeAudioSourcePeerId = peer.info.peerId;
          duoLogger.info('audio', `Active incoming audio source locked to ${peer.info.deviceName} (${peer.info.peerId})`);
        }
        this.sendToLocal({ ...msg, fromPeerId: peer.info.peerId });
        return;
      }

      case 'audio_bridge_stop': {
        if (this.activeAudioSourcePeerId === peer.info.peerId) {
          this.activeAudioSourcePeerId = null;
        }
        this.sendToLocal({ ...msg, fromPeerId: peer.info.peerId });
        return;
      }

      case 'kvm_mouse_speed': {
        const sp = Number(msg.speed ?? 1.0);
        if (Number.isFinite(sp)) {
          this.kvm.setMouseSpeed(sp, peer.info.peerId);
        }
        return;
      }

      case 'kvm_mouse_settings': {
        const ps = Number(msg.pointerSpeed);
        if (Number.isFinite(ps)) {
          this.kvm.setMouseSpeed(ps, peer.info.peerId);
        }
        const ss = Number(msg.scrollSpeed);
        if (Number.isFinite(ss)) {
          this.kvm.setScrollSpeed(ss, peer.info.peerId);
        }
        if (Array.isArray(msg.bindings)) {
          this.kvm.setMouseSettings({ bindings: msg.bindings as KvmMouseSettings['bindings'] });
        }
        return;
      }

      case 'user_disconnect': {
        this.markPeerUserDisconnected(peer, [
          typeof msg.usbSerial === 'string' ? msg.usbSerial : undefined,
          typeof msg.hardwareSerial === 'string' ? msg.hardwareSerial : undefined,
        ]);
        duoLogger.info(
          'network',
          `Received explicit user_disconnect from ${peer.info.deviceName} (${peer.info.peerId}) -> suppressing USB/LAN auto-reconnect`
        );
        return;
      }

      case 'role_swap_to_client': {
        duoLogger.info('network', `Role swap requested by ${peer.info.deviceName} (${peer.info.os}) — becoming secondary client`);
        this.usbSessionHostRole = 'peer';
        this.usbSessionHostName = peer.info.deviceName;
        this.broadcastToPeers({ type: 'usb_role_claimed', role: 'host_by_peer', hostName: peer.info.deviceName }, false);
        this.sendToLocal({ type: 'usb_role_claimed', role: 'host_by_peer', hostName: peer.info.deviceName });
        void this.triggerBecomeSecondaryForPeer(peer, {
          hostIp: typeof msg.hostIp === 'string' ? msg.hostIp : undefined,
          hostPort: typeof msg.hostPort === 'number' ? msg.hostPort : undefined,
          usbSerial: typeof msg.usbSerial === 'string' ? msg.usbSerial : undefined,
          deviceModel: typeof msg.deviceModel === 'string' ? msg.deviceModel : undefined,
        });
        return;
      }

      default:
        this.sendToLocal({ ...msg, fromPeerId: peer.info.peerId });
        return;
    }
  }

  private peerVideoDropUntilKey = new Set<string>();
  private winVideoDropUntilKey = new WeakSet<WebSocket>();

  private forwardPeerVideoToLocal(peerId: string, data: unknown): void {
    const dedicated = this.localVideoSockets.get(peerId);
    const target = dedicated || this.localVideoSockets.get('default');
    if (!target || target.readyState !== WebSocket.OPEN) return;
    // Only route frames to the shared 'default' viewer if this peer IS the user-selected activePeerId
    // (NEVER overwrite activePeerId from background video packets — fixes 5-device selection jumping!).
    if (!dedicated && this.activePeerId && this.activePeerId !== peerId) {
      return;
    }
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
    const flags = buf.length > 5 ? buf[4] : 0;
    const isCritical = (flags & 0x03) !== 0;
    if (isCritical) {
      this.peerVideoDropUntilKey.delete(peerId);
    } else if (this.peerVideoDropUntilKey.has(peerId)) {
      return;
    }
    if (!isCritical && target.bufferedAmount > 262_144) {
      this.droppedVideoFrames++;
      this.peerVideoDropUntilKey.add(peerId);
      const p = this.peers.get(peerId);
      if (p) this.sendToSpecificPeer(p, { type: 'request_keyframe' });
      return;
    }
    target.send(buf, { binary: true, compress: false });
  }

  private forwardPeerAudioToLocal(peerId: string, data: unknown): void {
    const target = this.localAudio;
    if (!target || target.readyState !== WebSocket.OPEN) return;
    // Prevent 5× multi-peer audio collision into the single AudioWorklet ring buffer!
    const sourceFilter = this.activeAudioSourcePeerId || this.activePeerId;
    if (sourceFilter && peerId !== sourceFilter && peerId !== 'cloud-peer') {
      return;
    }
    // Prevent loopback feedback when Windows is actively broadcasting its own speaker audio!
    if (Date.now() - this.lastLocalAudioTxMs < 1500) {
      return;
    }
    if (target.bufferedAmount > 384_000) {
      const now = Date.now();
      if (now - this.lastAudioDropWarnTs > 10_000) {
        this.lastAudioDropWarnTs = now;
        duoLogger.warn('audio', 'Dropped incoming peer audio packet (localAudio queue > 384KB)', {
          buffered: target.bufferedAmount,
        });
      }
      return;
    }
    target.send(data as Buffer, { binary: true });
  }

  private handleVideoSocket(ws: WebSocket, role: 'local' | 'peer', remoteIp: string, paramPeerId: string): void {
    if (role === 'local') {
      const slotKey = paramPeerId || 'default';
      const old = this.localVideoSockets.get(slotKey);
      if (old && old !== ws) {
        try { old.close(); } catch { /* ignore */ }
      }
      this.localVideoSockets.set(slotKey, ws);

      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        const flags = buf.length > 5 ? buf[4] : 0;
        const isCritical = (flags & 0x03) !== 0;

        // Directed Extended Display stream for a specific peer OR broadcast mirror to all mirror peers!
        const targets: WebSocket[] = [];
        if (slotKey !== 'default') {
          const p = this.peers.get(slotKey);
          if (p?.videoWs && p.videoWs.readyState === WebSocket.OPEN) targets.push(p.videoWs);
        } else {
          for (const p of this.peers.values()) {
            if (
              p.videoWs &&
              p.videoWs.readyState === WebSocket.OPEN &&
              !this.localVideoSockets.has(p.info.peerId) &&
              p.info.projectMode !== 'extend'
            ) {
              targets.push(p.videoWs);
            }
          }
        }

        for (const target of targets) {
          if (isCritical) {
            this.winVideoDropUntilKey.delete(target);
          } else if (this.winVideoDropUntilKey.has(target)) {
            continue;
          }
          if (!isCritical && target.bufferedAmount > 262_144) {
            this.droppedVideoFrames++;
            this.winVideoDropUntilKey.add(target);
            this.sendToLocal({ type: 'request_keyframe' });
            continue;
          }
          target.send(buf, { binary: true, compress: false });
        }
      });

      ws.on('close', () => {
        if (this.localVideoSockets.get(slotKey) === ws) this.localVideoSockets.delete(slotKey);
      });
    } else {
      const peerId = this.resolvePeerKey(remoteIp, paramPeerId);
      const existing = this.peers.get(peerId);
      if (existing) {
        if (existing.videoWs && existing.videoWs !== ws) {
          try { existing.videoWs.close(); } catch { /* ignore */ }
        }
        existing.videoWs = ws;
        if (ws.readyState === WebSocket.OPEN) {
          this.sendToLocal({ type: 'peer_video_ready', peerId });
        }
      } else {
        const oldPending = this.pendingPeerVideoSockets.get(peerId);
        if (oldPending && oldPending !== ws) {
          try { oldPending.close(); } catch { /* ignore */ }
        }
        this.pendingPeerVideoSockets.set(peerId, ws);
      }

      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        this.forwardPeerVideoToLocal(peerId, data);
      });

      ws.on('close', () => {
        if (this.pendingPeerVideoSockets.get(peerId) === ws) {
          this.pendingPeerVideoSockets.delete(peerId);
        }
        const cur = this.peers.get(peerId);
        if (cur && cur.videoWs === ws) cur.videoWs = null;
      });
    }
  }

  private nativeLoopbackActive = false;
  private lastSyncPcmTxMs = 0;

  public setNativeLoopbackActive(active: boolean): void {
    this.nativeLoopbackActive = active;
  }

  public emitLocalAudioLevel(level: number): void {
    this.sendToLocal({ type: 'audio_level', level });
  }

  public broadcastAudioBinary(
    data: Buffer | ArrayBuffer | Uint8Array,
    source: 'native' | 'local_ws' = 'local_ws'
  ): void {
    const now = Date.now();
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
    const magic = buf.length >= 4 ? buf.readUInt32BE(0) : 0;
    const isSyncPcm = magic === 0x44554f53; // "DUOS" (Library sample-accurate stream)
    const isLivePcm = magic === 0x44554f41; // "DUOA" (Live loopback stream)

    // Strict Single-Source Audio Gate: eliminates 2x–4x interleaved packet floods & buffer overflow crackle!
    if (isSyncPcm) {
      this.lastSyncPcmTxMs = now;
    } else if (isLivePcm) {
      // Never leak live loopback packets on top of Library SampleSync music!
      if (now - this.lastSyncPcmTxMs < 1500) return;
      // Never allow renderer getDisplayMedia fallback to collide with active Native WASAPI Process Loopback!
      if (source === 'local_ws' && this.nativeLoopbackActive) return;
    }

    this.lastLocalAudioTxMs = now;
    const maxBacklog = isSyncPcm ? 960_000 : 384_000;
    for (const peer of this.peers.values()) {
      if (!peer.info.audioSyncEnabled) continue;
      const target = peer.audioWs;
      if (!target || target.readyState !== WebSocket.OPEN) continue;
      if (target.bufferedAmount > maxBacklog) {
        if (now - this.lastAudioDropWarnTs > 10_000) {
          this.lastAudioDropWarnTs = now;
          duoLogger.warn('audio', `Audio packet dropped for ${peer.info.deviceName} (WS backlog > ${Math.round(maxBacklog / 1024)}KB)`, {
            buffered: target.bufferedAmount,
          });
        }
        continue;
      }
      target.send(buf, { binary: true });
    }
  }

  private handleAudioSocket(ws: WebSocket, role: 'local' | 'peer', remoteIp: string, paramPeerId: string): void {
    if (role === 'local') {
      if (this.localAudio && this.localAudio !== ws) {
        try { this.localAudio.close(); } catch { /* ignore */ }
      }
      this.localAudio = ws;
      // Broadcast live 48kHz PCM audio to ALL audio-enabled peers simultaneously!
      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        this.broadcastAudioBinary(buf);
      });
      ws.on('close', () => {
        if (this.localAudio === ws) this.localAudio = null;
      });
    } else {
      const peerId = this.resolvePeerKey(remoteIp, paramPeerId);
      const existing = this.peers.get(peerId);
      if (existing) {
        if (existing.audioWs && existing.audioWs !== ws) {
          try { existing.audioWs.close(); } catch { /* ignore */ }
        }
        existing.audioWs = ws;
      } else {
        const oldPending = this.pendingPeerAudioSockets.get(peerId);
        if (oldPending && oldPending !== ws) {
          try { oldPending.close(); } catch { /* ignore */ }
        }
        this.pendingPeerAudioSockets.set(peerId, ws);
      }
      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        this.forwardPeerAudioToLocal(peerId, data);
      });
      ws.on('close', () => {
        if (this.pendingPeerAudioSockets.get(peerId) === ws) {
          this.pendingPeerAudioSockets.delete(peerId);
        }
        const cur = this.peers.get(peerId);
        if (cur && cur.audioWs === ws) cur.audioWs = null;
      });
    }
  }

  private isLoopbackHost(ip: string): boolean {
    const clean = (ip || '').replace(/^::ffff:/i, '').trim().toLowerCase();
    return !clean || clean === '127.0.0.1' || clean === 'localhost' || clean === '::1' || clean === '0.0.0.0';
  }

  private async triggerBecomeSecondaryForPeer(
    peer: PeerConnection,
    opts?: { hostIp?: string; hostPort?: number; usbSerial?: string; deviceModel?: string }
  ): Promise<{ ok: boolean; hostIp?: string; hostPort?: number; error?: string }> {
    const rawCandidateIp = (opts?.hostIp || '').replace(/^::ffff:/i, '').trim();
    const peerIp = (peer.info.remoteIp || '').replace(/^::ffff:/i, '').trim();
    const isUsbPeer = peer.info.transport === 'usb' || this.isLoopbackHost(peerIp);
    let hostIp = !isUsbPeer && !this.isLoopbackHost(rawCandidateIp)
      ? rawCandidateIp
      : !isUsbPeer && !this.isLoopbackHost(peerIp)
        ? peerIp
        : '';
    let hostPort = Number(opts?.hostPort || (peer.info.os === 'android' ? 19843 : 19840)) || (peer.info.os === 'android' ? 19843 : 19840);

    if ((!hostIp || isUsbPeer) && peer.info.os === 'android') {
      const mapped =
        (opts?.usbSerial ? getUsbPortMapping(opts.usbSerial) : null) ||
        (peer.info.usbSerial ? getUsbPortMapping(peer.info.usbSerial) : null) ||
        (opts?.deviceModel ? getUsbPortMapping(opts.deviceModel) : null) ||
        (peer.info.deviceModel ? getUsbPortMapping(peer.info.deviceModel) : null) ||
        getUsbPortMapping(peer.info.deviceName) ||
        getAllUsbPortMappings().find((m) => m.localHubPort === peer.info.meshProxyPort) ||
        getAllUsbPortMappings()[0] ||
        null;
      if (mapped && mapped.localHubPort > 0) {
        const fwd = await forwardPortToHost(mapped.serial, mapped.localHubPort, 19843);
        if (fwd.ok) {
          hostIp = '127.0.0.1';
          hostPort = fwd.localPort;
        }
      }
      if (!hostIp) {
        const fwd = await forwardPortToHost(opts?.usbSerial || peer.info.usbSerial, 19845, 19843);
        if (!fwd.ok) {
          const err = fwd.error || 'No reachable IP or USB forward for Android Host';
          duoLogger.warn('network', `Role swap failed for ${peer.info.deviceName}: ${err}`);
          return { ok: false, error: err };
        }
        hostIp = '127.0.0.1';
        hostPort = fwd.localPort;
      }
    }

    if (!hostIp) {
      return { ok: false, error: 'Host IP unavailable for role swap' };
    }

    const hostInfo = this.getHostInfo();
    this.usbSessionHostRole = 'peer';
    this.usbSessionHostName = peer.info.deviceName;
    const targetPeerId = peer.info.peerId;
    const targetPeerName = peer.info.deviceName;
    const targetPeerOs = peer.info.os;

    // Tell the peer to promote itself into HOST (starts AndroidPeerHubServer :19843 & detaches old client socket)
    this.sendToSpecificPeer(peer, {
      type: 'role_swap_ack',
      ok: true,
      promoteToHost: true,
      clientName: hostInfo.deviceName,
      clientOs: 'windows',
      clientIp: hostInfo.primaryIp,
      isUsb: isUsbPeer,
    });
    this.broadcastToPeers({ type: 'usb_role_claimed', role: 'host_by_peer', hostName: targetPeerName }, false);

    // Give the peer ~350ms to bind its Hub listener (:19843) & drop old client WS, then cleanly detach it here
    await new Promise((resolve) => setTimeout(resolve, 350));
    this.detachPeerForRoleSwap(targetPeerId);

    this.sendToLocal({
      type: 'become_secondary_for_host',
      hostIp,
      hostPort,
      hostName: targetPeerName,
      hostOs: targetPeerOs,
      peerId: targetPeerId,
      isUsb: isUsbPeer,
    });
    duoLogger.info(
      'network',
      `Role reversal active: ${targetPeerName} (${targetPeerOs}) is HOST -> this Windows PC (${hostInfo.deviceName}) connecting as Client to ${hostIp}:${hostPort}`
    );
    return { ok: true, hostIp, hostPort };
  }

  public detachPeerForRoleSwap(peerId: string): boolean {
    const peer = this.peers.get(peerId);
    if (!peer) return false;
    try {
      this.sendToSpecificPeer(peer, { type: 'kvm_cursor', visible: false });
    } catch {
      // ignore
    }
    const ctrlWs = peer.controlWs;
    const vidWs = peer.videoWs;
    const audWs = peer.audioWs;
    this.peers.delete(peerId);
    if (this.activePeerId === peerId) {
      const next = this.peers.keys().next();
      this.activePeerId = next.done ? null : next.value;
    }
    this.displayManager?.removePeer(peerId);
    this.onPeerDisconnectedCb?.(peerId);
    this.emitPeersState();
    void this.broadcastDisplayLayout();
    try { ctrlWs?.close(1000, 'role_swap'); } catch { /* ignore */ }
    try { vidWs?.close(1000, 'role_swap'); } catch { /* ignore */ }
    try { audWs?.close(1000, 'role_swap'); } catch { /* ignore */ }
    return true;
  }

  public reclaimHostRole(): { ok: boolean } {
    const info = this.getHostInfo();
    this.usbSessionHostRole = 'self';
    this.usbSessionHostName = info.deviceName;
    this.broadcastToPeers({ type: 'usb_role_claimed', role: 'host_by_windows', hostName: info.deviceName }, false);
    this.sendToLocal({ type: 'usb_role_claimed', role: 'host_by_windows', hostName: info.deviceName });
    this.emitPeersState();
    duoLogger.info('network', `Host role reclaimed by this Windows PC (${info.deviceName})`);
    return { ok: true };
  }

  public async requestRoleSwapToClient(
    peerId: string
  ): Promise<{ ok: boolean; hostIp?: string; hostPort?: number; error?: string }> {
    const peer = this.peers.get(peerId);
    if (!peer) {
      return { ok: false, error: 'Peer not connected' };
    }
    return this.triggerBecomeSecondaryForPeer(peer);
  }

  private collectPeerIdentityTokens(
    peer: PeerConnection,
    extraTokens: Array<string | undefined> = []
  ): { allTokens: string[]; usbSerials: string[] } {
    const all = new Set<string>();
    const usbSerials = new Set<string>();
    const addToken = (raw?: string, isUsbSerial = false) => {
      const clean = String(raw || '').trim();
      if (!clean) return;
      all.add(clean.toLowerCase());
      if (isUsbSerial && !/^\d{1,3}(?:\.\d{1,3}){3}:\d+$/.test(clean)) {
        usbSerials.add(clean);
      }
    };
    addToken(peer.info.peerId);
    addToken(peer.info.usbSerial, true);
    addToken(peer.info.hardwareSerial, true);
    const known = this.discoveredDevices.get(peer.info.peerId);
    if (known?.hardwareSerial) addToken(known.hardwareSerial, true);
    for (const extra of extraTokens) {
      addToken(extra, true);
    }
    if (peer.info.transport === 'usb') {
      const mappings = getAllUsbPortMappings();
      const matched = mappings.find(
        (m) =>
          (peer.info.usbSerial && m.serial === peer.info.usbSerial) ||
          (peer.info.meshProxyPort && m.localHubPort === peer.info.meshProxyPort) ||
          (peer.info.androidHttpPort && m.localMediaPort === peer.info.androidHttpPort)
      );
      if (matched?.serial) {
        addToken(matched.serial, true);
      } else if (usbSerials.size === 0 && mappings.length === 1) {
        addToken(mappings[0].serial, true);
      }
    }
    return { allTokens: Array.from(all), usbSerials: Array.from(usbSerials) };
  }

  private markPeerUserDisconnected(peer: PeerConnection, extraTokens: Array<string | undefined> = []): void {
    const now = Date.now();
    const { allTokens, usbSerials } = this.collectPeerIdentityTokens(peer, extraTokens);
    for (const tok of allTokens) {
      this.userDisconnectedAt.set(tok, now);
    }
    for (const serial of usbSerials) {
      this.usbMonitor.suppressAutoConnect(serial);
    }
  }

  public clearUserDisconnected(tokens?: Array<string | undefined>): void {
    if (!tokens || tokens.length === 0) {
      this.userDisconnectedAt.clear();
      this.usbMonitor.clearAutoConnectSuppression();
      return;
    }
    for (const raw of tokens) {
      const clean = String(raw || '').trim();
      if (!clean) continue;
      const lower = clean.toLowerCase();
      this.userDisconnectedAt.delete(lower);
      this.usbMonitor.clearAutoConnectSuppression(clean);
      // Also clear paired peerId <-> hardwareSerial aliases in discoveredDevices
      for (const dev of this.discoveredDevices.values()) {
        const idLow = dev.id.trim().toLowerCase();
        const hwLow = (dev.hardwareSerial || '').trim().toLowerCase();
        if (idLow === lower && hwLow) {
          this.userDisconnectedAt.delete(hwLow);
          this.usbMonitor.clearAutoConnectSuppression(dev.hardwareSerial);
        } else if (hwLow === lower && idLow) {
          this.userDisconnectedAt.delete(idLow);
        }
      }
    }
  }

  private getUserDisconnectedTimestamp(...tokens: Array<string | undefined>): number {
    let latest = 0;
    for (const raw of tokens) {
      const lower = String(raw || '').trim().toLowerCase();
      if (!lower) continue;
      const ts = this.userDisconnectedAt.get(lower) || 0;
      if (ts > latest) latest = ts;
    }
    return latest;
  }

  /**
   * Explicitly connects/reconnects an attached USB Android device from Windows UI (Super Device tap/drag,
   * Connect All, or USB Connect modal): clears manual-disconnect suppression, refreshes ADB tunnels,
   * and immediately nudges the device to connect over 127.0.0.1:19840.
   */
  public async connectUsbDevice(
    serial?: string
  ): Promise<{ ok: boolean; serial?: string; localMediaPort?: number; localHubPort?: number; error?: string }> {
    const cleanSerial = (serial || '').trim() || undefined;
    this.clearUserDisconnected(cleanSerial ? [cleanSerial] : undefined);
    if (this.usbSessionHostRole === 'none') {
      this.usbSessionHostRole = 'self';
      this.usbSessionHostName = os.hostname();
    }
    const res = await enableUsbBridge(cleanSerial, HUB_PORT, ANDROID_MEDIA_PORT);
    if (res.ok) {
      const targetSerial = res.serial || cleanSerial;
      if (targetSerial) this.clearUserDisconnected([targetSerial]);
      void this.usbMonitor.nudgeUsbAutoConnectAll(this.usbSessionHostName || os.hostname(), targetSerial);
    }
    return res;
  }

  public disconnectPeer(peerId: string): boolean {
    const peer = this.peers.get(peerId);
    if (!peer) return false;
    this.markPeerUserDisconnected(peer);
    try {
      this.sendToSpecificPeer(peer, { type: 'stream_stop', exitSecondaryApp: true, userDisconnected: true });
      this.sendToSpecificPeer(peer, { type: 'kvm_cursor', visible: false });
    } catch {
      // ignore
    }
    const ctrlWs = peer.controlWs;
    const vidWs = peer.videoWs;
    const audWs = peer.audioWs;
    // Allow 80ms for the exitSecondaryApp control frame to flush cleanly before closing sockets
    setTimeout(() => {
      try { ctrlWs?.close(4001, 'user_disconnect'); } catch { /* ignore */ }
      try { vidWs?.close(1000, 'user_disconnect'); } catch { /* ignore */ }
      try { audWs?.close(1000, 'user_disconnect'); } catch { /* ignore */ }
    }, 80);
    this.peers.delete(peerId);
    if (this.activePeerId === peerId) {
      this.activePeerId = this.peers.keys().next().value || null;
    }
    if (this.activeAudioSourcePeerId === peerId) {
      this.activeAudioSourcePeerId = null;
    }
    // When the user explicitly disconnects the last connected peer, release the USB host lock
    // even if a USB cable remains physically plugged in so `/api/info` won't trigger auto-reconnect!
    if (this.peers.size === 0) {
      this.usbSessionHostRole = 'none';
      this.usbSessionHostName = '';
    }
    this.onPeerDisconnectedCb?.(peerId);
    this.emitPeersState();
    this.emitNetworkConnectivitySnapshot(true);
    void this.broadcastDisplayLayout();
    duoLogger.info('network', `User disconnected peer ${peer.info.deviceName} (${peerId}) -> reverted to Connect Now (auto-reconnect suppressed)`);
    return true;
  }

  public setMeshMode(mode: MeshMode): MeshSnapshot {
    const snap = this.netMesh.setMode(mode);
    this.sendToLocal({ type: 'mesh_state', mesh: snap });
    this.broadcastToPeers({ type: 'mesh_mode_state', mode: snap.mode, enabled: snap.enabled }, false);
    duoLogger.info('network', `Network bonding mode changed -> ${mode}`);
    return snap;
  }

  private powerTimers = new Map<string, NodeJS.Timeout>();

  public async executePowerCommand(opts: {
    targetPeerId: string;
    action: 'shutdown' | 'restart' | 'cancel_timer';
    delaySec?: number;
  }): Promise<{ ok: boolean; message: string; scheduledFor?: number }> {
    const delaySec = Math.max(0, Math.round(Number(opts.delaySec || 0)));
    const prev = this.powerTimers.get(opts.targetPeerId);
    if (prev) {
      clearTimeout(prev);
      this.powerTimers.delete(opts.targetPeerId);
    }

    const peer = this.peers.get(opts.targetPeerId);
    if (!peer) {
      return { ok: false, message: 'Thiết bị chưa kết nối' };
    }

    // Notify target peer over WebSocket (handles Windows remote shutdown/restart/cancel & Android notification!)
    this.sendToSpecificPeer(peer, {
      type: 'power_command',
      action: opts.action,
      delaySec,
    });

    if (opts.action === 'cancel_timer') {
      duoLogger.info('system', `Cancelled scheduled power timer on ${peer.info.deviceName}`);
      return { ok: true, message: `Đã hủy hẹn giờ nguồn trên ${peer.info.deviceName}.` };
    }

    const actLabel = opts.action === 'restart' ? 'Khởi động lại' : 'Tắt máy';
    if (peer.info.os === 'android') {
      if (delaySec > 0) {
        const t = setTimeout(() => {
          this.powerTimers.delete(opts.targetPeerId);
          void executeAndroidPowerViaAdb(
            peer.info.transport === 'usb' ? '127.0.0.1' : peer.info.remoteIp,
            opts.action as 'shutdown' | 'restart'
          );
        }, delaySec * 1000);
        this.powerTimers.set(opts.targetPeerId, t);
        duoLogger.info('system', `Scheduled ${opts.action} on ${peer.info.deviceName} in ${delaySec}s`);
        return {
          ok: true,
          scheduledFor: Date.now() + delaySec * 1000,
          message: `Đã hẹn giờ ${actLabel} ${peer.info.deviceName} sau ${Math.round(delaySec / 60)} phút.`,
        };
      }
      const adbRes = await executeAndroidPowerViaAdb(
        peer.info.transport === 'usb' ? '127.0.0.1' : peer.info.remoteIp,
        opts.action
      );
      duoLogger.info('system', `Power command ${opts.action} -> ${peer.info.deviceName}`, { ok: adbRes.ok });
      return {
        ok: true,
        message: adbRes.ok
          ? `Đã gửi lệnh ${actLabel} tới ${peer.info.deviceName}.`
          : `Đã gửi lệnh ${actLabel} tới ${peer.info.deviceName} (Android có thể yêu cầu quyền ADB/Root để tắt cứng).`,
      };
    }

    if (peer.info.os === 'windows' && peer.info.remoteIp && !peer.info.remoteIp.startsWith('127.')) {
      try {
        await fetch(`http://${peer.info.remoteIp}:${HUB_PORT}/api/power`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ action: opts.action, delaySec }),
          signal: AbortSignal.timeout(4000),
        });
      } catch {
        // Fallback to WS command already sent above
      }
    }

    duoLogger.info('system', `Sent Windows power command ${opts.action} (${delaySec}s) -> ${peer.info.deviceName}`);
    return {
      ok: true,
      scheduledFor: delaySec > 0 ? Date.now() + delaySec * 1000 : undefined,
      message:
        delaySec > 0
          ? `Đã hẹn giờ ${actLabel} ${peer.info.deviceName} sau ${Math.round(delaySec / 60)} phút.`
          : `Đã gửi lệnh ${actLabel} tới ${peer.info.deviceName}.`,
    };
  }

  public getSoftApStatus(): WifiDirectApSnapshot {
    return this.softAp.getSnapshot();
  }

  public startSoftAp(): Promise<WifiDirectApSnapshot> {
    return this.softAp.start();
  }

  public stopSoftAp(): Promise<WifiDirectApSnapshot> {
    return this.softAp.stop();
  }

  public getMdnsHostnames(): string[] {
    return this.mdnsServer.getHostnames();
  }

  public getWebAliasPort(): number | null {
    return this.webAliasPort;
  }

  public triggerManualUsbScan(): Promise<UsbAttachEvent[]> {
    return this.usbMonitor.triggerManualUsbCheck();
  }

  public async installUsbApk(serial: string): Promise<{ ok: boolean; error?: string }> {
    const inst = resolveLocalInstaller('android');
    if (!inst?.filePath) return { ok: false, error: 'APK installer not found' };
    return installApkOverUsbAdb(serial, inst.filePath);
  }

  private resolvePwaIcon(): Buffer | null {
    if (this.pwaIconCache) return this.pwaIconCache;
    const candidates = [
      path.join(process.resourcesPath || '', 'icon.png'),
      path.resolve(__dirname, '..', 'build', 'icon.png'),
      'd:\\Remote Desktop - Android\\windows-app\\build\\icon.png',
    ];
    for (const p of candidates) {
      if (p && fs.existsSync(p)) {
        try {
          this.pwaIconCache = fs.readFileSync(p);
          return this.pwaIconCache;
        } catch {
          // ignore
        }
      }
    }
    return null;
  }

  private emitPwaStreamState(): void {
    this.sendToLocal({
      type: 'pwa_stream_state',
      active: this.webViewers.size > 0,
      viewerCount: this.webViewers.size,
      ...this.pwaStreamConfig,
    });
  }

  private handleWebSocket(ws: WebSocket, parsed: URL, remoteIp: string): void {
    const role = parsed.searchParams.get('role') || 'pwa';
    if (role === 'local_source') {
      if (this.localWebSource && this.localWebSource !== ws) {
        try {
          this.localWebSource.close();
        } catch {
          /* ignore */
        }
      }
      this.localWebSource = ws;
      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        for (const viewer of this.webViewers) {
          if (viewer.readyState !== WebSocket.OPEN) continue;
          if (viewer.bufferedAmount > 360_000) continue;
          viewer.send(data, { binary: true });
        }
      });
      ws.on('close', () => {
        if (this.localWebSource === ws) this.localWebSource = null;
      });
      return;
    }

    const clientName = parsed.searchParams.get('name') || `Web (${remoteIp})`;
    this.webViewers.add(ws);
    duoLogger.info('network', `PWA Web client connected: ${clientName} (${remoteIp})`, {
      viewers: this.webViewers.size,
    });
    if (ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'pwa_hello', host: this.getHostInfo(), viewers: this.webViewers.size }));
    }
    this.emitPwaStreamState();

    ws.on('message', (data, isBinary) => {
      if (isBinary) return;
      try {
        const msg = JSON.parse(data.toString('utf8')) as Record<string, unknown>;
        const type = String(msg.type || '');
        switch (type) {
          case 'ping':
            if (ws.readyState === WebSocket.OPEN) {
              ws.send(JSON.stringify({ type: 'pong', t: msg.t, serverNow: Date.now() }));
            }
            return;
          case 'pwa_config':
            this.pwaStreamConfig = {
              maxWidth: Math.max(640, Math.min(2560, Number(msg.maxWidth ?? this.pwaStreamConfig.maxWidth))),
              fps: Math.max(15, Math.min(60, Number(msg.fps ?? this.pwaStreamConfig.fps))),
              quality: Math.max(0.4, Math.min(0.92, Number(msg.quality ?? this.pwaStreamConfig.quality))),
            };
            this.emitPwaStreamState();
            return;
          case 'rotate_screen':
            rotatePrimaryDisplay(msg.rotation === 'next' ? 'next' : Number(msg.rotation ?? 'next'));
            return;
          case 'mouse_move':
            if (msg.relative) moveMouseRelative(Number(msg.dx || 0), Number(msg.dy || 0));
            else moveMouseNormalized(Number(msg.x || 0), Number(msg.y || 0));
            return;
          case 'mouse_button':
            mouseButton(
              (msg.button as 'left' | 'right' | 'middle') || 'left',
              (msg.action as 'down' | 'up' | 'click' | 'dblclick' | 'word_select_down') || 'click',
              typeof msg.x === 'number' ? msg.x : undefined,
              typeof msg.y === 'number' ? msg.y : undefined
            );
            return;
          case 'mouse_scroll':
            mouseScroll(
              Number(msg.dx || 0),
              Number(msg.dy || 0),
              typeof msg.x === 'number' ? msg.x : undefined,
              typeof msg.y === 'number' ? msg.y : undefined
            );
            return;
          case 'touch': {
            const act = String(msg.action || '');
            const tx = Number(msg.x || 0);
            const ty = Number(msg.y || 0);
            if (act === 'down') mouseButton('left', 'down', tx, ty);
            else if (act === 'move') moveMouseNormalized(tx, ty);
            else if (act === 'up' || act === 'cancel') mouseButton('left', 'up', tx, ty);
            return;
          }
          case 'key':
            keyEvent(
              (msg.action as 'down' | 'up' | 'press') || 'press',
              msg.code ? String(msg.code) : undefined,
              msg.key ? String(msg.key) : undefined,
              {
                ctrl: Boolean(msg.ctrl),
                alt: Boolean(msg.alt),
                shift: Boolean(msg.shift),
                meta: Boolean(msg.meta),
              }
            );
            return;
          case 'text':
            typeUnicodeText(String(msg.text || ''));
            return;
          case 'text_delta':
            applyTextDelta(Number(msg.deleteBefore || 0), String(msg.text || ''));
            return;
          case 'win_shortcut':
            triggerWinShortcut(String(msg.shortcut || ''));
            return;
          default:
            return;
        }
      } catch {
        // ignore invalid json
      }
    });

    ws.on('close', () => {
      this.webViewers.delete(ws);
      duoLogger.info('network', `PWA Web client disconnected: ${clientName} (${remoteIp})`, {
        viewers: this.webViewers.size,
      });
      this.emitPwaStreamState();
    });
  }

  private handleHttp(req: http.IncomingMessage, res: http.ServerResponse): void {
    res.setHeader('Access-Control-Allow-Origin', '*');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Range, X-File-Name, X-File-Size, X-Transfer-Id, X-Duo-Internet-Token');

    if (req.method === 'OPTIONS') {
      res.writeHead(204);
      res.end();
      return;
    }

    const parsed = new URL(req.url || '/', `http://localhost:${HUB_PORT}`);
    if (!this.isAuthorizedInternetRequest(req, parsed)) {
      res.writeHead(403, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: false, error: 'Internet remote access denied or invalid token' }));
      return;
    }
    const pathname = parsed.pathname;

    // ---- DUO Web App (PWA for iOS Safari / iPadOS / Linux / LAN Browsers) ----
    if (req.method === 'GET' && (pathname === '/' || pathname === '/app' || pathname === '/pwa')) {
      const info = this.getHostInfo();
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Cache-Control': 'no-cache',
      });
      res.end(
        getPwaHtml({
          deviceName: info.deviceName,
          primaryIp: info.primaryIp,
          port: HUB_PORT,
          screenWidth: info.screenWidth,
          screenHeight: info.screenHeight,
          version: APP_VERSION,
        })
      );
      return;
    }

    if (req.method === 'GET' && pathname === '/pwa/manifest.webmanifest') {
      res.writeHead(200, {
        'Content-Type': 'application/manifest+json; charset=utf-8',
        'Cache-Control': 'no-cache',
      });
      res.end(getPwaManifestJson());
      return;
    }

    if (req.method === 'GET' && pathname === '/pwa/sw.js') {
      res.writeHead(200, {
        'Content-Type': 'application/javascript; charset=utf-8',
        'Cache-Control': 'no-cache',
      });
      res.end(getPwaServiceWorkerJs());
      return;
    }

    if (
      req.method === 'GET' &&
      (pathname === '/pwa/icon-192.png' || pathname === '/pwa/icon-512.png' || pathname === '/apple-touch-icon.png')
    ) {
      const iconBuf = this.resolvePwaIcon();
      if (iconBuf) {
        res.writeHead(200, { 'Content-Type': 'image/png', 'Cache-Control': 'public, max-age=86400' });
        res.end(iconBuf);
      } else {
        res.writeHead(404);
        res.end('Icon not found');
      }
      return;
    }

    if (req.method === 'GET' && pathname === '/api/web/status') {
      const info = this.getHostInfo();
      const port = this.webAliasPort || HUB_PORT;
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          ok: true,
          viewers: this.webViewers.size,
          url: `http://${info.primaryIp}:${HUB_PORT}/app`,
          aliasUrl: `http://${info.primaryIp}:${port}/app`,
          mdnsUrl: `http://duo.local:${port}/app`,
          mdnsHostnames: this.mdnsServer.getHostnames(),
          webAliasPort: this.webAliasPort,
          softAp: this.softAp.getSnapshot(),
          hostName: info.deviceName,
          version: APP_VERSION,
        })
      );
      return;
    }

    if (req.method === 'GET' && pathname === '/api/softap/status') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: true, softAp: this.softAp.getSnapshot() }));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/softap/start') {
      void this.softAp.start().then((snap) => {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: snap.active, softAp: snap }));
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/softap/stop') {
      void this.softAp.stop().then((snap) => {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true, softAp: snap }));
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/info') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(this.getHostInfo()));
      return;
    }

    if (req.method === 'GET' && pathname === '/api/ime-focus') {
      warmUpWin32Helper();
      const nxRaw = parsed.searchParams.get('nx');
      const nyRaw = parsed.searchParams.get('ny');
      let qx: number | undefined;
      let qy: number | undefined;
      let isNorm = false;
      if (nxRaw !== null && nyRaw !== null) {
        const nx = Number(nxRaw);
        const ny = Number(nyRaw);
        if (Number.isFinite(nx) && Number.isFinite(ny) && nx >= 0 && nx <= 1 && ny >= 0 && ny <= 1) {
          qx = nx;
          qy = ny;
          isNorm = true;
        }
      }
      void getWindowsFocusedTextSnapshot(qx, qy, isNorm)
        .then((snap) => {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, ...snap, ts: Date.now() }));
        })
        .catch(() => {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ok: false,
              active: false,
              hasText: false,
              isPassword: false,
              explicitReadOnly: false,
              text: '',
              selStart: -1,
              selEnd: -1,
              rectLeft: -1,
              rectTop: -1,
              rectRight: -1,
              rectBottom: -1,
              ts: Date.now(),
            })
          );
        });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/wake') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const target = String(body.target || body.ip || body.peerId || '').trim();
          if (!target) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing target IP or peerId' }));
            return;
          }
          const result = await this.wakeDevice(target, {
            pushInstaller: Boolean(body.pushInstaller),
            targetOs: body.targetOs === 'windows' ? 'windows' : 'android',
          });
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(result));
        } catch (err) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
        }
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/logs') {
      const category = parsed.searchParams.get('category') || 'all';
      const level = parsed.searchParams.get('level') || 'all';
      const sinceId = Number(parsed.searchParams.get('sinceId') || 0);
      const limit = Number(parsed.searchParams.get('limit') || 300);
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(
        JSON.stringify({
          device: os.hostname(),
          os: 'windows',
          version: APP_VERSION,
          logFile: duoLogger.getLogFilePath(),
          logs: duoLogger.getLogs({ category, level, sinceId, limit }),
        })
      );
      return;
    }

    if (req.method === 'GET' && pathname === '/api/logs/integrations') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(this.logExporter?.getStatus() || { antigravity: { connected: false }, telegram: { loggedIn: false } }));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/logs/send-antigravity') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          if (!this.logExporter) {
            res.writeHead(503, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Log exporter unavailable' }));
            return;
          }
          const result = await this.logExporter.sendToAntigravity({
            customLogText: typeof body.logText === 'string' ? body.logText : undefined,
            deviceName: typeof body.deviceName === 'string' ? body.deviceName : undefined,
            os: typeof body.os === 'string' ? body.os : undefined,
            version: typeof body.version === 'string' ? body.version : undefined,
            errorCount: typeof body.errorCount === 'number' ? body.errorCount : undefined,
            warnCount: typeof body.warnCount === 'number' ? body.warnCount : undefined,
            includeConnectedPeers: Boolean(body.includeConnectedPeers),
            note: typeof body.note === 'string' ? body.note : undefined,
          });
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(result));
        } catch (err) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/logs/send-telegram') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          if (!this.logExporter) {
            res.writeHead(503, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Log exporter unavailable' }));
            return;
          }
          const result = await this.logExporter.sendLogsTxtToTelegram({
            customLogText: typeof body.logText === 'string' ? body.logText : undefined,
            deviceName: typeof body.deviceName === 'string' ? body.deviceName : undefined,
            os: typeof body.os === 'string' ? body.os : undefined,
            version: typeof body.version === 'string' ? body.version : undefined,
            errorCount: typeof body.errorCount === 'number' ? body.errorCount : undefined,
            warnCount: typeof body.warnCount === 'number' ? body.warnCount : undefined,
            includeConnectedPeers: Boolean(body.includeConnectedPeers),
            note: typeof body.note === 'string' ? body.note : undefined,
          });
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(result));
        } catch (err) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/logs/clear') {
      duoLogger.clear();
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: true }));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/logs') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const entry = duoLogger.log(
            (body.level as LogLevel) || 'info',
            (body.category as LogCategory) || 'system',
            String(body.message || ''),
            body.data as Record<string, unknown> | undefined,
            (body.source as 'main' | 'renderer' | 'peer') || 'renderer'
          );
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, entry }));
        } catch {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false }));
        }
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/mesh') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(this.netMesh.getSnapshot()));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/mesh/mode') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const allowed: MeshMode[] = ['bond_to_host', 'off', 'balanced', 'auto'];
          const mode = allowed.includes(body.mode) ? (body.mode as MeshMode) : 'bond_to_host';
          const snap = this.setMeshMode(mode);
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, mode: snap.mode, mesh: snap }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/bonding/pair/request') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const peerId = String(body.peerId || '').trim();
          const deviceName = String(body.deviceName || 'Remote Worker').trim();
          const osName: 'android' | 'windows' = body.os === 'windows' ? 'windows' : 'android';
          if (!peerId) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ approved: false, error: 'Missing peerId' }));
            return;
          }
          const remoteIp = normalizeRemoteIp(req.socket.remoteAddress);
          const decision = await this.bondingPairing.requestHostConsent({
            peerId,
            deviceName,
            os: osName,
            remoteIp,
          });
          res.writeHead(decision.approved ? 200 : 403, { 'Content-Type': 'application/json' });
          res.end(
            JSON.stringify({
              ...decision,
              hostId: this.authStore?.getDeviceId() || 'windows-host',
              hostName: os.hostname(),
            })
          );
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ approved: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/bonding/pair/redeem-qr') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const tokenId = String(body.tokenId || '').trim();
          const peerId = String(body.peerId || '').trim();
          const deviceName = String(body.deviceName || 'Remote Worker').trim();
          const osName: 'android' | 'windows' = body.os === 'windows' ? 'windows' : 'android';
          if (!tokenId || !peerId) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing tokenId or peerId' }));
            return;
          }
          const out = this.bondingPairing.redeemQr(tokenId, peerId, deviceName, osName);
          res.writeHead(out.ok ? 200 : 403, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(out));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/power') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const action = String(body.action || '');
          const delaySec = Math.max(0, Math.round(Number(body.delaySec || 0)));
          if (process.platform === 'win32' && (action === 'shutdown' || action === 'restart' || action === 'cancel_timer')) {
            const args =
              action === 'cancel_timer'
                ? ['/a']
                : action === 'restart'
                  ? ['/r', '/t', String(delaySec)]
                  : ['/s', '/t', String(delaySec)];
            execFile('shutdown.exe', args, { timeout: 5000 }, (err) => {
              res.writeHead(200, { 'Content-Type': 'application/json' });
              res.end(JSON.stringify({ ok: !err, action, delaySec, error: err?.message }));
            });
            duoLogger.info('system', `Executed local Windows power command: shutdown.exe ${args.join(' ')}`);
            return;
          }
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: 'Unsupported power action or platform' }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    // ---- Multi-Display Arrangement, Custom Alias & Identify HTTP API ----
    if (req.method === 'GET' && pathname === '/api/displays/layout') {
      void this.getDisplayLayoutNodes().then((nodes) => {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true, nodes, displays: nodes }));
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/displays/layout') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const rawNodes = Array.isArray(body.nodes) ? body.nodes : Array.isArray(body.displays) ? body.displays : [];
          const applyRes = this.displayManager
            ? await this.displayManager.applyDisplayLayout(rawNodes)
            : { ok: false, osAppliedCount: 0, error: 'Display manager unavailable' };
          const nodes = await this.broadcastDisplayLayout();
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ...applyRes, nodes, displays: nodes }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/displays/minfps') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const resData = await this.setDisplayMinFps(String(body.deviceId || ''), Number(body.minFps || 0));
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(resData));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/displays/alias') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const deviceId = String(body.deviceId || '').trim();
          const customName = String(body.customName || '');
          if (!deviceId || !this.displayManager) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing deviceId' }));
            return;
          }
          const aliasRes = this.displayManager.setCustomAlias(deviceId, customName);
          this.sendToLocal({ type: 'discovered_devices', devices: this.getDiscoveredDevices() });
          const nodes = await this.broadcastDisplayLayout();
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ...aliasRes, nodes, displays: nodes }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/role/swap') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}') as Record<string, unknown>;
          const reqIp = (req.socket.remoteAddress || '').replace(/^::ffff:/i, '').trim();
          const suppliedIp = typeof body.hostIp === 'string' ? body.hostIp.replace(/^::ffff:/i, '').trim() : '';
          const hostIp = !this.isLoopbackHost(suppliedIp) ? suppliedIp : (!this.isLoopbackHost(reqIp) ? reqIp : '');
          const hostOs = body.hostOs === 'windows' ? 'windows' : 'android';
          const defaultPort = hostOs === 'android' ? 19843 : 19840;
          const hostPort = Number(body.hostPort || defaultPort) || defaultPort;
          const hostName = String(body.hostName || body.deviceName || 'Remote Host');
          const peerId = String(body.peerId || '');
          const peer = peerId ? this.peers.get(peerId) : Array.from(this.peers.values()).find((p) => p.info.remoteIp === hostIp);
          if (peer) {
            void this.triggerBecomeSecondaryForPeer(peer, { hostIp: hostIp || undefined, hostPort }).then((r) => {
              res.writeHead(r.ok ? 200 : 400, { 'Content-Type': 'application/json' });
              res.end(JSON.stringify(r));
            });
            return;
          }
          if (!hostIp) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing hostIp' }));
            return;
          }
          const hostInfo = this.getHostInfo();
          this.sendToLocal({
            type: 'become_secondary_for_host',
            hostIp,
            hostPort,
            hostName,
            hostOs,
            peerId,
          });
          duoLogger.info('network', `HTTP role swap accepted: ${hostName} (${hostOs} @ ${hostIp}:${hostPort}) is HOST -> this PC becoming Client`);
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, hostIp, hostPort, clientName: hostInfo.deviceName, clientIp: hostInfo.primaryIp }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/displays/identify') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        let dur = 3000;
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          if (Number(body.durationMs) >= 1000) dur = Math.min(10000, Number(body.durationMs));
        } catch { /* default 3000 */ }
        void this.identifyAllDisplays(dur).then((nodes) => {
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, count: nodes.length, nodes, displays: nodes }));
        });
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/discovery/probe') {
      const target = parsed.searchParams.get('target') || '';
      const hintOs = parsed.searchParams.get('os') === 'windows' ? 'windows' : parsed.searchParams.get('os') === 'android' ? 'android' : undefined;
      void this.probeDeviceStatus(target, hintOs).then((probe) => {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true, ...probe }));
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/kvm/status') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: true, kvm: this.getKvmStatus() }));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/kvm/focus') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const targetId = body.peerId ? String(body.peerId) : null;
          const kvm = this.focusKvmPeer(targetId);
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, kvm }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    const streamInstallerWithProgress = (targetOs: 'android' | 'windows', fallbackPath?: string) => {
      const inst = resolveLocalInstaller(targetOs);
      if (!inst || !fs.existsSync(inst.filePath)) {
        res.writeHead(302, { Location: 'https://github.com/doanlongarx/duo-remote/releases/latest' });
        res.end();
        return;
      }
      const stat = fs.statSync(inst.filePath);
      const mime =
        targetOs === 'android'
          ? 'application/vnd.android.package-archive'
          : 'application/vnd.microsoft.portable-executable';
      const clientIp = normalizeRemoteIp(req.socket.remoteAddress);
      res.writeHead(200, {
        'Content-Type': mime,
        'Content-Length': stat.size,
        'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(inst.fileName)}`,
        'Access-Control-Allow-Origin': '*',
      });
      duoLogger.info(
        'files',
        `Serving installer ${inst.fileName} (${(stat.size / 1048576).toFixed(1)} MB) via ${fallbackPath || pathname} to ${clientIp}`
      );
      this.sendToLocal({
        type: 'installer_send_progress',
        active: true,
        percent: 1,
        fileName: inst.fileName,
        targetIp: clientIp,
        method: 'LAN HTTP',
        message: `Đang truyền ${inst.fileName} tới ${clientIp} qua LAN HTTP...`,
      });
      let sent = 0;
      let lastEmitTs = 0;
      const stream = fs.createReadStream(inst.filePath, { highWaterMark: 1024 * 1024 });
      stream.on('data', (chunk: Buffer | string) => {
        sent += Buffer.isBuffer(chunk) ? chunk.length : Buffer.byteLength(chunk);
        const now = Date.now();
        if (now - lastEmitTs >= 150) {
          lastEmitTs = now;
          const pct = Math.min(99, Math.round((sent / Math.max(1, stat.size)) * 100));
          this.sendToLocal({
            type: 'installer_send_progress',
            active: true,
            percent: pct,
            fileName: inst.fileName,
            targetIp: clientIp,
            method: 'LAN HTTP',
          });
        }
      });
      stream.on('end', () => {
        this.sendToLocal({
          type: 'installer_send_progress',
          active: false,
          completed: true,
          percent: 100,
          fileName: inst.fileName,
          targetIp: clientIp,
          method: 'LAN HTTP',
          message: `Đã gửi xong ${inst.fileName} (100%) tới ${clientIp}!`,
        });
      });
      stream.on('error', () => {
        this.sendToLocal({
          type: 'installer_send_progress',
          active: false,
          percent: 0,
          fileName: inst.fileName,
          targetIp: clientIp,
          method: 'LAN HTTP',
        });
      });
      stream.pipe(res);
    };

    if (req.method === 'GET' && (pathname === '/dl' || pathname === '/setup.apk' || pathname === '/setup.exe')) {
      const qOs = parsed.searchParams.get('os');
      const ua = String(req.headers['user-agent'] || '');
      if (pathname === '/dl' && qOs === 'pwa') {
        res.writeHead(302, { Location: '/app' });
        res.end();
        return;
      }
      if (pathname === '/dl' && !qOs && /(iphone|ipad|ipod)/i.test(ua)) {
        res.writeHead(302, { Location: '/app' });
        res.end();
        return;
      }
      const targetOs: 'android' | 'windows' | null =
        pathname === '/setup.apk'
          ? 'android'
          : pathname === '/setup.exe'
            ? 'windows'
            : qOs === 'android' || qOs === 'windows'
              ? qOs
              : /android|mobile/i.test(ua)
                ? 'android'
                : /windows nt/i.test(ua)
                  ? 'windows'
                  : null;
      if (targetOs) {
        streamInstallerWithProgress(targetOs, pathname);
        return;
      }
    }

    // ---- Consent-Based Installer Push & Landing Page (Windows .exe & Android .apk) ----
    if (req.method === 'GET' && (pathname === '/install' || pathname === '/dl')) {
      const from = parsed.searchParams.get('from') || os.hostname();
      const andInst = resolveLocalInstaller('android');
      const winInst = resolveLocalInstaller('windows');
      const andLabel = andInst ? `${andInst.fileName} (${(andInst.sizeBytes / 1048576).toFixed(1)} MB)` : 'DUO Android (.apk)';
      const winLabel = winInst ? `${winInst.fileName} (${(winInst.sizeBytes / 1048576).toFixed(1)} MB)` : 'DUO Windows (.exe)';
      const html = `<!doctype html><html lang="vi"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>DUO · Cài đặt thiết bị mới</title>
<style>body{margin:0;background:#F6F4F0;color:#0B0B0B;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:20px;box-sizing:border-box}
.card{max-width:460px;width:100%;background:#fff;border:1px solid #E2DDD5;border-radius:26px;padding:28px;box-shadow:0 20px 50px rgba(0,0,0,.08)}
.kicker{font-size:11px;letter-spacing:.12em;text-transform:uppercase;color:#D95D24;font-weight:700;margin-bottom:8px}
h1{margin:0 0 10px;font-size:24px;line-height:1.25}p{margin:0 0 20px;color:#4E4B46;font-size:14px;line-height:1.5}
.btn{display:block;width:100%;text-align:center;text-decoration:none;padding:14px 18px;border-radius:999px;font-weight:700;font-size:15px;margin-bottom:10px;box-sizing:border-box}
.btn-accent{background:#D95D24;color:#fff}.btn-dark{background:#0B0B0B;color:#fff}.btn-light{background:#F6F4F0;color:#0B0B0B;border:1px solid #E2DDD5}
.meta{font-size:12px;color:#7A766F;margin-top:12px;text-align:center}</style></head><body>
<div class="card"><div class="kicker">◀ DUO REMOTE · YÊU CẦU CÀI ĐẶT ▶</div>
<h1>${from.replace(/[<>&"]/g, '')} muốn gửi bộ cài đặt DUO</h1>
<p>Thiết bị của bạn vừa được chọn để nhận ứng dụng DUO. Hãy chọn đúng hệ điều hành bên dưới để tải file cài đặt trực tiếp qua mạng LAN tốc độ cao.</p>
<a class="btn btn-accent" href="/api/installer/download/android">✓ Đồng ý & Tải cho Android — ${andLabel}</a>
<a class="btn btn-dark" href="/api/installer/download/windows">✓ Đồng ý & Tải cho Windows — ${winLabel}</a>
<a class="btn btn-light" style="border-color:#D95D24;color:#D95D24" href="/app">🌐 Mở ngay DUO Web App (PWA cho iOS · iPad · Linux)</a>
<a class="btn btn-light" href="javascript:window.close()">Từ chối / Đóng</a>
<div class="meta">Chỉ tải xuống và cài đặt khi bạn chủ động bấm đồng ý.</div></div></body></html>`;
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
      res.end(html);
      return;
    }

    if (req.method === 'GET' && (pathname === '/api/installer/download/android' || pathname === '/api/installer/download/windows')) {
      const targetOs = pathname.endsWith('/android') ? 'android' : 'windows';
      streamInstallerWithProgress(targetOs, pathname);
      return;
    }

    if (req.method === 'POST' && pathname === '/api/installer/offer') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const offer = this.handleReceivedInstallerOffer(body, normalizeRemoteIp(req.socket.remoteAddress));
          if (!offer) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing offerId' }));
            return;
          }
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true, offerId: offer.offerId, status: 'prompting_user' }));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid JSON' }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/installer/decision') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const devName = String(body.deviceName || normalizeRemoteIp(req.socket.remoteAddress));
          const status = String(body.status || (body.accepted ? 'accepted' : 'declined'));
          const msg =
            status === 'declined'
              ? `${devName} đã từ chối nhận file cài đặt DUO.`
              : status === 'done'
                ? `${devName} đã tải xong bộ cài đặt và mở trình cài đặt!`
                : status === 'error'
                  ? `${devName} gặp lỗi tải bộ cài: ${String(body.error || '')}`
                  : `${devName} đã ĐỒNG Ý — đang nhận file cài đặt DUO...`;
          duoLogger.info('system', `Installer push decision from ${devName}: ${status}`, {
            offerId: body.offerId,
            accepted: Boolean(body.accepted),
          });
          const pct = Number(body.percent || 0);
          this.sendToLocal({
            type: 'installer_push_status',
            offerId: String(body.offerId || ''),
            deviceName: devName,
            status,
            accepted: Boolean(body.accepted),
            percent: pct,
            message: msg,
          });
          if (status === 'accepted' || status === 'downloading' || status === 'done' || status === 'declined' || status === 'error') {
            this.sendToLocal({
              type: 'installer_send_progress',
              active: status === 'accepted' || status === 'downloading',
              completed: status === 'done',
              percent: status === 'done' ? 100 : pct,
              targetName: devName,
              method: 'DUO LAN',
              message: msg,
            });
          }
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: true }));
        } catch {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false }));
        }
      });
      return;
    }

    if (req.method === 'POST' && pathname === '/api/installer/push') {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          const targetIp = String(body.targetIp || '').trim();
          const targetOs: 'android' | 'windows' = body.targetOs === 'windows' ? 'windows' : 'android';
          if (!targetIp) {
            res.writeHead(400, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Missing targetIp' }));
            return;
          }
          const result = await this.pushInstallerOfferToDevice({
            targetIp,
            targetOs,
            targetPort: body.targetPort ? Number(body.targetPort) : undefined,
            allowAdbBrowserFallback: body.allowAdbBrowserFallback !== false,
          });
          res.writeHead(200, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(result));
        } catch (err) {
          res.writeHead(500, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : String(err) }));
        }
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/auth/providers') {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: true, status: this.authStore?.getProviderStatus() || {} }));
      return;
    }

    if (req.method === 'POST' && (pathname === '/api/auth/request-otp' || pathname === '/api/auth/verify-otp')) {
      const chunks: Buffer[] = [];
      req.on('data', (c: Buffer) => chunks.push(c));
      req.on('end', async () => {
        try {
          const body = JSON.parse(Buffer.concat(chunks).toString('utf8') || '{}');
          if (!this.authStore) {
            res.writeHead(503, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, error: 'Auth store unavailable' }));
            return;
          }
          const result =
            pathname === '/api/auth/request-otp'
              ? await this.authStore.requestOtp(body.channel as AuthChannel, body.target, body.deviceName || 'Android')
              : await this.authStore.verifyOtp(body.challengeId, body.code, body.deviceName || 'Android', body.os || 'android');
          res.writeHead(result.ok ? 200 : 400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify(result));
        } catch (err) {
          res.writeHead(400, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: err instanceof Error ? err.message : 'Invalid request' }));
        }
      });
      return;
    }

    if (req.method === 'GET' && pathname === '/api/music/list') {
      const tracks = this.musicLibrary.getTracks().map(({ filePath: _fp, ...pub }) => pub);
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ tracks }));
      return;
    }

    if (req.method === 'GET' && pathname.startsWith('/api/music/stream/')) {
      const id = decodeURIComponent(pathname.slice('/api/music/stream/'.length));
      const track = this.musicLibrary.getTrackById(id);
      if (!track || !track.filePath || !fs.existsSync(track.filePath)) {
        res.writeHead(404);
        res.end('Track not found');
        return;
      }
      this.streamFileWithRange(req, res, track.filePath, track.mime);
      return;
    }

    // DSD (.dsf/.dff) -> Hi-Res 88.2kHz WAV PCM transcoded stream (async chunked & disk-cached!)
    if (req.method === 'GET' && pathname.startsWith('/api/music/pcm-stream/')) {
      const id = decodeURIComponent(pathname.slice('/api/music/pcm-stream/'.length));
      const track = this.musicLibrary.getTrackById(id);
      if (!track || !track.filePath || !fs.existsSync(track.filePath)) {
        res.writeHead(404);
        res.end('Track not found');
        return;
      }
      if (!track.isDsd) {
        this.streamFileWithRange(req, res, track.filePath, track.mime);
        return;
      }
      const cachedWav = path.join(this.dsdCacheDir, `${id}.wav`);
      void transcodeDsdToWavFileAsync(track.filePath, cachedWav, 88200).then((ok) => {
        if (!ok || !fs.existsSync(cachedWav)) {
          if (!res.headersSent) {
            res.writeHead(500);
            res.end('DSD decode failed');
          }
          return;
        }
        this.streamFileWithRange(req, res, cachedWav, 'audio/wav');
      });
      return;
    }

    if (req.method === 'GET' && pathname.startsWith('/api/android-music/stream/')) {
      const rest = pathname.slice('/api/android-music/stream/'.length);
      const parts = rest.split('/');
      let peer: PeerConnection | undefined;
      let trackId: string;
      if (parts.length >= 2) {
        peer = this.peers.get(decodeURIComponent(parts[0]));
        trackId = parts.slice(1).join('/');
      } else {
        const active = this.getActivePeer();
        peer = active ? this.peers.get(active.peerId) : undefined;
        trackId = parts[0];
      }
      if (!peer) {
        res.writeHead(503);
        res.end('Android peer not connected');
        return;
      }
      const targetHost = peer.info.transport === 'usb' ? '127.0.0.1' : peer.info.remoteIp;
      const targetPort = peer.info.androidHttpPort || ANDROID_MEDIA_PORT;
      const proxyReq = http.request(
        {
          hostname: targetHost,
          port: targetPort,
          path: `/stream/${trackId}`,
          method: 'GET',
          headers: req.headers.range ? { Range: req.headers.range } : {},
        },
        (proxyRes) => {
          res.writeHead(proxyRes.statusCode || 200, proxyRes.headers);
          proxyRes.pipe(res);
        }
      );
      proxyReq.on('error', () => {
        if (!res.headersSent) res.writeHead(502);
        res.end('Unable to stream from Android peer');
      });
      proxyReq.end();
      return;
    }

    if (req.method === 'GET' && pathname.startsWith('/api/clipboard/file/')) {
      const token = decodeURIComponent(pathname.slice('/api/clipboard/file/'.length));
      const item = this.clipboardHostedFiles.get(token);
      if (!item || !fs.existsSync(item.filePath)) {
        res.writeHead(404);
        res.end('Clipboard item not found');
        return;
      }
      const stat = fs.statSync(item.filePath);
      res.writeHead(200, {
        'Content-Type': item.mime || 'application/octet-stream',
        'Content-Length': stat.size,
        'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(item.name)}`,
        'Access-Control-Allow-Origin': '*',
      });
      fs.createReadStream(item.filePath).pipe(res);
      return;
    }

    if (req.method === 'GET' && pathname.startsWith('/api/files/download/')) {
      const id = decodeURIComponent(pathname.slice('/api/files/download/'.length));
      const record = this.transfers.get(id);
      if (!record || !fs.existsSync(record.localPath)) {
        res.writeHead(404);
        res.end('Transfer file not found');
        return;
      }
      const stat = fs.statSync(record.localPath);
      const total = stat.size;
      const rangeHeader = req.headers.range;
      let start = 0;
      let end = Math.max(0, total - 1);
      let isPartial = false;

      if (rangeHeader) {
        const m = /^bytes=(\d*)-(\d*)$/i.exec(String(rangeHeader).trim());
        if (m) {
          start = m[1] ? parseInt(m[1], 10) : 0;
          end = m[2] ? Math.min(parseInt(m[2], 10), total - 1) : Math.max(0, total - 1);
          if (total > 0 && (start >= total || start > end)) {
            res.writeHead(416, { 'Content-Range': `bytes */${total}` });
            res.end();
            return;
          }
          isPartial = true;
        }
      }

      const chunkSize = total > 0 ? end - start + 1 : 0;
      record.status = 'transferring';
      record.error = undefined;
      record.transferred = start;
      const startTs = Date.now();
      let streamedNow = 0;
      let lastNotify = 0;
      let finished = false;

      const respHeaders: Record<string, string | number> = {
        'Content-Type': 'application/octet-stream',
        'Accept-Ranges': 'bytes',
        'Content-Length': chunkSize,
        'Content-Disposition': `attachment; filename*=UTF-8''${encodeURIComponent(record.name)}`,
      };
      if (isPartial && total > 0) {
        respHeaders['Content-Range'] = `bytes ${start}-${end}/${total}`;
      }
      res.writeHead(isPartial ? 206 : 200, respHeaders);

      if (total === 0) {
        record.status = 'done';
        this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        res.end();
        return;
      }

      const stream = fs.createReadStream(record.localPath, { start, end, highWaterMark: 1024 * 1024 });
      stream.on('data', (chunk: string | Buffer) => {
        const len = Buffer.byteLength(chunk);
        streamedNow += len;
        record.transferred = start + streamedNow;
        const now = Date.now();
        if (now - lastNotify > 80) {
          lastNotify = now;
          const elapsed = Math.max(0.05, (now - startTs) / 1000);
          record.speedBps = Math.round(streamedNow / elapsed);
          this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        }
      });
      stream.on('end', () => {
        finished = true;
        record.transferred = start + streamedNow;
        if (record.transferred >= total) {
          record.transferred = total;
          record.status = 'done';
          record.error = undefined;
        }
        const elapsed = Math.max(0.05, (Date.now() - startTs) / 1000);
        record.speedBps = Math.round(Math.max(1, streamedNow) / elapsed);
        this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
      });
      res.on('close', () => {
        if (!finished && record.transferred < total) {
          stream.destroy();
          record.status = 'paused';
          record.speedBps = 0;
          record.error = 'Mất mạng — tự tiếp tục khi có mạng';
          this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        }
      });
      stream.on('error', (err) => {
        record.status = 'paused';
        record.speedBps = 0;
        record.error = err.message;
        this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        res.destroy();
      });
      stream.pipe(res);
      return;
    }

    if (req.method === 'GET' && pathname === '/api/files/upload/status') {
      const statusUrl = new URL(req.url || '/', 'http://127.0.0.1');
      const id = statusUrl.searchParams.get('id') || '';
      const reqSize = Number(statusUrl.searchParams.get('size') || 0);
      const reqFp = statusUrl.searchParams.get('fp') || '';
      const existingDone = this.transfers.get(id);
      if (existingDone && existingDone.status === 'done' && (reqSize <= 0 || existingDone.size === reqSize)) {
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true, id, offset: existingDone.size, complete: true }));
        return;
      }
      let offset = 0;
      if (id) {
        try {
          const { partPath, metaPath } = this.getUploadPartPaths(id);
          if (fs.existsSync(partPath) && fs.existsSync(metaPath)) {
            const meta = JSON.parse(fs.readFileSync(metaPath, 'utf-8')) as { size?: number; fp?: string };
            const sizeOk = reqSize <= 0 || !meta.size || meta.size === reqSize;
            const fpOk = !reqFp || !meta.fp || meta.fp === reqFp;
            const partSize = fs.statSync(partPath).size;
            if (sizeOk && fpOk && (reqSize <= 0 || partSize <= reqSize)) {
              offset = partSize;
            }
          }
        } catch {
          offset = 0;
        }
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify({ ok: true, id, offset, complete: false }));
      return;
    }

    if (req.method === 'POST' && pathname === '/api/files/upload') {
      const rawName = String(req.headers['x-file-name'] || `upload_${Date.now()}`);
      let decodedName = rawName;
      try { decodedName = decodeURIComponent(rawName); } catch { /* keep raw */ }
      const safeName = sanitizeFileName(decodedName);
      const chunkLen = Number(req.headers['content-length'] || 0);
      const totalSize = Number(req.headers['x-file-size'] || chunkLen || 0);
      const resumeOffset = Math.max(0, Number(req.headers['x-file-offset'] || 0));
      const fingerprint = String(req.headers['x-file-fingerprint'] || '');
      const id = String(req.headers['x-transfer-id'] || crypto.randomBytes(8).toString('hex'));

      const { partPath, metaPath } = this.getUploadPartPaths(id);
      if (resumeOffset > 0) {
        let validResume = false;
        try {
          if (fs.existsSync(partPath) && fs.existsSync(metaPath)) {
            const meta = JSON.parse(fs.readFileSync(metaPath, 'utf-8')) as { size?: number; fp?: string };
            const curPartSize = fs.statSync(partPath).size;
            validResume =
              curPartSize === resumeOffset &&
              (totalSize <= 0 || !meta.size || meta.size === totalSize) &&
              (!fingerprint || !meta.fp || meta.fp === fingerprint);
          }
        } catch {
          validResume = false;
        }
        if (!validResume) {
          res.writeHead(409, { 'Content-Type': 'application/json' });
          res.end(JSON.stringify({ ok: false, error: 'Resume offset mismatch', resumeOffset: 0 }));
          req.resume();
          return;
        }
      } else {
        try { if (fs.existsSync(partPath)) fs.unlinkSync(partPath); } catch { /* ignore */ }
      }

      try {
        fs.writeFileSync(
          metaPath,
          JSON.stringify({ id, name: safeName, size: totalSize, fp: fingerprint }),
          'utf-8'
        );
      } catch { /* ignore */ }

      const existingRec = this.transfers.get(id);
      const record: FileTransferRecord = existingRec
        ? {
            ...existingRec,
            name: safeName,
            size: Math.max(totalSize, resumeOffset),
            transferred: resumeOffset,
            status: 'transferring',
            speedBps: 0,
            error: undefined,
          }
        : {
            id,
            name: safeName,
            size: Math.max(totalSize, resumeOffset),
            transferred: resumeOffset,
            direction: 'incoming',
            status: 'transferring',
            localPath: '',
            speedBps: 0,
            createdAt: Date.now(),
          };
      this.transfers.set(id, record);
      this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });

      const out = fs.createWriteStream(partPath, {
        flags: resumeOffset > 0 ? 'a' : 'w',
        highWaterMark: 1024 * 1024,
      });
      const startTs = Date.now();
      let receivedNow = 0;
      let lastNotify = 0;
      let aborted = false;

      req.on('aborted', () => {
        aborted = true;
        out.end();
      });

      req.on('data', (chunk: Buffer) => {
        receivedNow += chunk.length;
        record.transferred = resumeOffset + receivedNow;
        const now = Date.now();
        if (now - lastNotify > 80) {
          lastNotify = now;
          const elapsed = Math.max(0.05, (now - startTs) / 1000);
          record.speedBps = Math.round(receivedNow / elapsed);
          this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        }
      });

      req.pipe(out);
      out.on('finish', () => {
        const finalBytes = fs.existsSync(partPath) ? fs.statSync(partPath).size : record.transferred;
        record.transferred = finalBytes;
        const complete = !aborted && (totalSize <= 0 || finalBytes >= totalSize);
        if (!complete) {
          // Keep .duo.part & .meta.json intact so sender resumes seamlessly from exact byte offset!
          record.status = 'paused';
          record.speedBps = 0;
          record.error = 'Mất mạng — chờ tiếp tục';
          this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
          if (!res.headersSent) {
            res.writeHead(499, { 'Content-Type': 'application/json' });
            res.end(JSON.stringify({ ok: false, paused: true, id, bytes: finalBytes }));
          }
          return;
        }

        const destPath = uniqueFilePath(this.downloadsDir, safeName);
        try {
          fs.renameSync(partPath, destPath);
        } catch {
          fs.copyFileSync(partPath, destPath);
          try { fs.unlinkSync(partPath); } catch { /* ignore */ }
        }
        try { if (fs.existsSync(metaPath)) fs.unlinkSync(metaPath); } catch { /* ignore */ }

        record.name = path.basename(destPath);
        record.localPath = destPath;
        record.size = totalSize || finalBytes;
        record.transferred = record.size;
        record.status = 'done';
        record.error = undefined;
        const elapsed = Math.max(0.05, (Date.now() - startTs) / 1000);
        record.speedBps = Math.round(Math.max(1, receivedNow) / elapsed);
        this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        res.writeHead(200, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: true, id, savedAs: record.name, bytes: record.transferred }));
      });
      out.on('error', (err) => {
        record.status = 'paused';
        record.speedBps = 0;
        record.error = err.message;
        this.notifyLocal({ type: 'file_transfer_update', transfer: { ...record } });
        if (!res.headersSent) res.writeHead(500);
        res.end(JSON.stringify({ ok: false, error: err.message }));
      });
      return;
    }

    res.writeHead(404);
    res.end('Not found');
  }

  private streamFileWithRange(
    req: http.IncomingMessage,
    res: http.ServerResponse,
    filePath: string,
    mime: string
  ): void {
    const stat = fs.statSync(filePath);
    const total = stat.size;
    const range = req.headers.range;

    if (range) {
      const match = range.match(/bytes=(\d*)-(\d*)/);
      if (!match) {
        res.writeHead(416, { 'Content-Range': `bytes */${total}` });
        res.end();
        return;
      }
      const start = match[1] ? parseInt(match[1], 10) : 0;
      const end = match[2] ? Math.min(parseInt(match[2], 10), total - 1) : total - 1;
      if (start > end || start >= total) {
        res.writeHead(416, { 'Content-Range': `bytes */${total}` });
        res.end();
        return;
      }
      res.writeHead(206, {
        'Content-Range': `bytes ${start}-${end}/${total}`,
        'Accept-Ranges': 'bytes',
        'Content-Length': end - start + 1,
        'Content-Type': mime,
      });
      fs.createReadStream(filePath, { start, end, highWaterMark: 512 * 1024 }).pipe(res);
    } else {
      res.writeHead(200, {
        'Accept-Ranges': 'bytes',
        'Content-Length': total,
        'Content-Type': mime,
      });
      fs.createReadStream(filePath, { highWaterMark: 512 * 1024 }).pipe(res);
    }
  }

  private startDiscoveryBeacon(): void {
    try {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      this.udpSocket = sock;
      sock.on('error', () => { /* ignore */ });
      sock.on('message', (msg, rinfo) => {
        try {
          const parsed = JSON.parse(msg.toString());
          if (parsed.magic === 'DUO_HELLO_V1' || parsed.magic === 'DUO_ANDROID_V1') {
            this.upsertDiscoveredDevice({
              id: String(parsed.peerId || `ip-${rinfo.address}`),
              name: String(parsed.name || `Android (${rinfo.address})`),
              ip: rinfo.address,
              os: 'android',
              port: Number(parsed.port || HUB_PORT),
              hardwareSerial: parsed.hardwareSerial ? String(parsed.hardwareSerial) : undefined,
              deviceModel: parsed.deviceModel ? String(parsed.deviceModel) : (parsed.name ? String(parsed.name) : undefined),
              screenWidth: Number(parsed.screenWidth || 1080),
              screenHeight: Number(parsed.screenHeight || 2400),
              screenOn: parsed.screenOn !== false,
              version: parsed.version ? String(parsed.version) : undefined,
              duoInstalled: true,
            });
            sock.send(this.buildBeaconPayload(), rinfo.port, rinfo.address);
          } else if (parsed.magic === 'DUO_DISCOVER_V1') {
            // PC-to-PC Auto-Discovery! Ignore self packets via own IPs & deviceId
            const selfIps = new Set(getLocalNetworkInterfaces().map((i) => i.ip));
            const selfId = this.authStore?.getDeviceId() || '';
            const remoteId = String(parsed.deviceId || '');
            const isSelf =
              rinfo.address === '127.0.0.1' ||
              selfIps.has(rinfo.address) ||
              (selfId && remoteId && selfId === remoteId);
            if (!isSelf) {
              this.upsertDiscoveredDevice({
                id: remoteId ? `win-${remoteId}` : `win-${rinfo.address}`,
                name: String(parsed.name || `Windows PC (${rinfo.address})`),
                ip: rinfo.address,
                os: 'windows',
                port: Number(parsed.port || HUB_PORT),
                mac: parsed.mac ? String(parsed.mac) : undefined,
                screenWidth: Number(parsed.screenWidth || 1920),
                screenHeight: Number(parsed.screenHeight || 1080),
                screenOn: true,
                version: parsed.version ? String(parsed.version) : undefined,
                duoInstalled: true,
              });
            }
          } else if (parsed.magic === 'DUO_WAKE_V1') {
            // Another PC or Android asked to wake this Windows display!
            wakeWindowsDisplay();
          } else if (parsed.magic === 'DUO_INSTALL_OFFER_V1' && parsed.offer) {
            wakeWindowsDisplay();
            this.handleReceivedInstallerOffer(parsed.offer, rinfo.address);
          }
        } catch { /* ignore */ }
      });
      sock.bind(DISCOVERY_PORT, () => {
        try { sock.setBroadcast(true); } catch { /* ignore */ }
        const broadcastOnce = () => {
          const payload = this.buildBeaconPayload();
          const ifaces = getLocalNetworkInterfaces();
          const targets = new Set<string>(['255.255.255.255', ...ifaces.map((i) => i.broadcast)]);
          for (const target of targets) {
            try { sock.send(payload, DISCOVERY_PORT, target); } catch { /* ignore */ }
          }
        };
        broadcastOnce();
        this.beaconTimer = setInterval(broadcastOnce, 1500);
      });
    } catch { /* ignore */ }
  }

  private buildBeaconPayload(): Buffer {
    const info = this.getHostInfo();
    return Buffer.from(
      JSON.stringify({
        magic: 'DUO_DISCOVER_V1',
        name: info.deviceName,
        deviceId: info.deviceId,
        os: 'windows',
        port: HUB_PORT,
        meshProxyPort: 19845,
        ips: info.ips,
        primaryIp: info.primaryIp,
        mac: info.mac,
        screenWidth: info.screenWidth,
        screenHeight: info.screenHeight,
        version: APP_VERSION,
      })
    );
  }
}
