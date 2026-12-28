import { execFile } from 'child_process';
import fs from 'fs';
import http from 'http';
import path from 'path';

export interface AdbDevice {
  serial: string;
  hardwareSerial?: string;
  isWifiAdb?: boolean;
  wifiIp?: string;
  duoPeerId?: string;
  state: string;
  model: string;
  usbBridged: boolean;
}

const DUO_ACCESSIBILITY_COMPONENT = 'com.duo.remote/com.duo.remote.control.DuoAccessibilityService';

const CANDIDATE_ADB_PATHS = [
  process.env.ANDROID_HOME ? path.join(process.env.ANDROID_HOME, 'platform-tools', 'adb.exe') : '',
  process.env.LOCALAPPDATA ? path.join(process.env.LOCALAPPDATA, 'Android', 'Sdk', 'platform-tools', 'adb.exe') : '',
  'C:\\adb\\adb.exe',
  'adb',
].filter(Boolean);

let resolvedAdbPath: string | null = null;
const bridgedSerials = new Set<string>();
const usbPortAllocations = new Map<string, { localMediaPort: number; localHubPort: number; model: string }>();
const serialCache = new Map<string, { serial: string; ts: number }>();
const wifiAdbConnectAttemptedAt = new Map<string, number>();

function isPrivateLanIpv4(host: string): boolean {
  if (!/^\d{1,3}(\.\d{1,3}){3}$/.test(host)) return false;
  if (host.startsWith('192.168.') || host.startsWith('10.')) return true;
  const parts = host.split('.').map(Number);
  return parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31;
}

export interface UsbPortMapping {
  serial: string;
  model: string;
  localMediaPort: number;
  localHubPort: number;
}

function allocateUsbPortsForSerial(serial: string, model: string): UsbPortMapping {
  const existing = usbPortAllocations.get(serial);
  if (existing) {
    if (model) existing.model = model;
    return { serial, ...existing };
  }
  const usedHub = new Set(Array.from(usbPortAllocations.values()).map((v) => v.localHubPort));
  const usedMedia = new Set(Array.from(usbPortAllocations.values()).map((v) => v.localMediaPort));
  let localMediaPort = 19841;
  let localHubPort = 19843;
  if (usedMedia.has(localMediaPort) || usedHub.has(localHubPort)) {
    let slot = 0;
    while (usedMedia.has(29841 + slot * 2) || usedHub.has(29842 + slot * 2)) {
      slot++;
    }
    localMediaPort = 29841 + slot * 2;
    localHubPort = 29842 + slot * 2;
  }
  const entry = { localMediaPort, localHubPort, model: model || serial };
  usbPortAllocations.set(serial, entry);
  return { serial, ...entry };
}

export function getAllUsbPortMappings(): UsbPortMapping[] {
  return Array.from(usbPortAllocations.entries()).map(([serial, v]) => ({ serial, ...v }));
}

export function getUsbPortMapping(serialOrModel?: string): UsbPortMapping | null {
  if (!serialOrModel) {
    const first = usbPortAllocations.entries().next();
    return first.done ? null : { serial: first.value[0], ...first.value[1] };
  }
  const exact = usbPortAllocations.get(serialOrModel);
  if (exact) return { serial: serialOrModel, ...exact };
  const norm = serialOrModel.toLowerCase().replace(/[^a-z0-9]/g, '');
  for (const [serial, v] of usbPortAllocations.entries()) {
    const mNorm = v.model.toLowerCase().replace(/[^a-z0-9]/g, '');
    if (mNorm && norm && (mNorm.includes(norm) || norm.includes(mNorm))) {
      return { serial, ...v };
    }
  }
  return null;
}

export function releaseUsbPortMapping(serial: string): void {
  usbPortAllocations.delete(serial);
  bridgedSerials.delete(serial);
}
const adbTouchState = new Map<string, { downX: number; downY: number; downTs: number }>();
const adbInputQueues = new Map<string, Promise<unknown>>();
const adbInputPendingCount = new Map<string, number>();

function enqueueAdbInput(serial: string, fn: () => Promise<boolean>): Promise<boolean> {
  const depth = adbInputPendingCount.get(serial) || 0;
  if (depth >= 2) return Promise.resolve(false); // drop stale overflow to prevent lag
  adbInputPendingCount.set(serial, depth + 1);
  const prev = adbInputQueues.get(serial) || Promise.resolve();
  const next = prev
    .catch(() => undefined)
    .then(fn)
    .finally(() => {
      const cur = (adbInputPendingCount.get(serial) || 1) - 1;
      if (cur <= 0) adbInputPendingCount.delete(serial);
      else adbInputPendingCount.set(serial, cur);
    });
  adbInputQueues.set(serial, next);
  return next;
}

function getAdbBinary(): string {
  if (resolvedAdbPath) return resolvedAdbPath;
  for (const candidate of CANDIDATE_ADB_PATHS) {
    if (candidate === 'adb' || fs.existsSync(candidate)) {
      resolvedAdbPath = candidate;
      return candidate;
    }
  }
  return 'adb';
}

function runAdb(args: string[], timeoutMs = 4000): Promise<string> {
  return new Promise((resolve, reject) => {
    execFile(getAdbBinary(), args, { timeout: timeoutMs, windowsHide: true }, (err, stdout, stderr) => {
      if (err) {
        reject(new Error(stderr?.trim() || err.message));
      } else {
        resolve(stdout);
      }
    });
  });
}

const adbIdentityCache = new Map<
  string,
  { hardwareSerial: string; wifiIp: string; duoPeerId: string; ts: number }
>();

function isWifiAdbTransport(serial: string): boolean {
  return /^\d{1,3}(?:\.\d{1,3}){3}:\d+$/.test(serial.trim());
}

function normalizeHwSerial(raw: string): string {
  const s = String(raw || '').trim();
  if (!s || /^unknown$/i.test(s) || /^none$/i.test(s) || isWifiAdbTransport(s)) return '';
  return s;
}

function probeAndroidDuoPeerId(host: string, port: number, timeoutMs = 450): Promise<string> {
  return new Promise((resolve) => {
    if (!host || !port) return resolve('');
    let done = false;
    const finish = (val: string) => {
      if (done) return;
      done = true;
      resolve(val);
    };
    try {
      const req = http.get({ host, port, path: '/api/info', timeout: timeoutMs }, (res) => {
        let body = '';
        res.on('data', (chunk) => {
          if (body.length < 4096) body += String(chunk);
        });
        res.on('end', () => {
          try {
            const parsed = JSON.parse(body);
            const pid = typeof parsed?.peerId === 'string' ? parsed.peerId.trim() : '';
            finish(pid);
          } catch {
            finish('');
          }
        });
      });
      req.on('timeout', () => {
        try { req.destroy(); } catch { /* ignore */ }
        finish('');
      });
      req.on('error', () => finish(''));
    } catch {
      finish('');
    }
  });
}

async function resolveAdbHardwareIdentity(
  serial: string
): Promise<{ hardwareSerial: string; wifiIp: string; duoPeerId: string }> {
  const now = Date.now();
  const cached = adbIdentityCache.get(serial);
  if (cached && now - cached.ts < 60_000 && cached.hardwareSerial && (cached.duoPeerId || now - cached.ts < 12_000)) {
    return {
      hardwareSerial: cached.hardwareSerial,
      wifiIp: cached.wifiIp,
      duoPeerId: cached.duoPeerId,
    };
  }

  const wifiTransport = isWifiAdbTransport(serial);
  const ipFromTransport = wifiTransport ? serial.split(':')[0] : '';
  let hardwareSerial = wifiTransport ? '' : normalizeHwSerial(serial);
  let wifiIp = ipFromTransport;

  try {
    const out = await runAdb(
      ['-s', serial, 'shell', 'getprop ro.serialno; echo ---; ip -4 addr show wlan0 2>/dev/null || ip -4 addr show 2>/dev/null'],
      2200
    );
    const [snPart = '', ipPart = ''] = out.split('---');
    const propSerial = normalizeHwSerial(snPart.split(/\r?\n/)[0] || '');
    if (propSerial) hardwareSerial = propSerial;
    if (!wifiIp) {
      const ipMatch = ipPart.match(/\binet\s+(\d{1,3}(?:\.\d{1,3}){3})\//);
      if (ipMatch && ipMatch[1] !== '127.0.0.1') {
        wifiIp = ipMatch[1];
      }
    }
  } catch {
    // Keep transport-derived defaults on transient ADB shell errors
  }

  let duoPeerId = cached?.duoPeerId || '';
  if (!duoPeerId) {
    const mapped = usbPortAllocations.get(serial);
    if (mapped?.localHubPort) {
      duoPeerId = await probeAndroidDuoPeerId('127.0.0.1', mapped.localHubPort, 380);
    }
    if (!duoPeerId && wifiIp) {
      duoPeerId = await probeAndroidDuoPeerId(wifiIp, 19843, 380);
    }
  }

  const resolved = { hardwareSerial, wifiIp, duoPeerId };
  adbIdentityCache.set(serial, { ...resolved, ts: now });
  return resolved;
}

export async function listAdbDevices(): Promise<AdbDevice[]> {
  try {
    const out = await runAdb(['devices', '-l']);
    const lines = out.split(/\r?\n/).slice(1);
    const rawDevices: AdbDevice[] = [];
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) continue;
      const parts = line.split(/\s+/);
      if (parts.length < 2) continue;
      const serial = parts[0];
      const state = parts[1];
      const modelMatch = line.match(/model:([^\s]+)/);
      const model = modelMatch ? modelMatch[1].replace(/_/g, ' ') : serial;
      const wifiAdb = isWifiAdbTransport(serial);
      rawDevices.push({
        serial,
        hardwareSerial: wifiAdb ? undefined : normalizeHwSerial(serial) || undefined,
        isWifiAdb: wifiAdb,
        wifiIp: wifiAdb ? serial.split(':')[0] : undefined,
        state,
        model,
        usbBridged: bridgedSerials.has(serial),
      });
    }

    // Enrich online ADB entries with canonical hardware serial (ro.serialno), WLAN IP, and DUO peerId
    const enriched = await Promise.all(
      rawDevices.map(async (dev) => {
        if (dev.state !== 'device') return dev;
        const idInfo = await resolveAdbHardwareIdentity(dev.serial);
        return {
          ...dev,
          hardwareSerial: idInfo.hardwareSerial || dev.hardwareSerial,
          wifiIp: idInfo.wifiIp || dev.wifiIp,
          duoPeerId: idInfo.duoPeerId || dev.duoPeerId,
        };
      })
    );

    // Deduplicate when the EXACT SAME physical device is visible over BOTH USB cable & ADB Wi-Fi (same ro.serialno!)
    const deduped: AdbDevice[] = [];
    for (const dev of enriched) {
      const hwNorm = (dev.hardwareSerial || '').trim().toLowerCase();
      const dupIdx = hwNorm
        ? deduped.findIndex((d) => (d.hardwareSerial || '').trim().toLowerCase() === hwNorm)
        : -1;
      if (dupIdx >= 0) {
        const cur = deduped[dupIdx];
        // Prefer physical USB transport over Wi-Fi ADB while preserving Wi-Fi IP & DUO peerId
        const preferred = cur.isWifiAdb && !dev.isWifiAdb ? dev : cur;
        const secondary = preferred === dev ? cur : dev;
        deduped[dupIdx] = {
          ...preferred,
          wifiIp: preferred.wifiIp || secondary.wifiIp,
          duoPeerId: preferred.duoPeerId || secondary.duoPeerId,
          usbBridged: preferred.usbBridged || secondary.usbBridged,
        };
      } else {
        deduped.push(dev);
      }
    }
    return deduped;
  } catch {
    return [];
  }
}

async function resolveSerialForPeer(remoteIpOrSerial: string): Promise<string | null> {
  if (!remoteIpOrSerial || remoteIpOrSerial === 'global-relay') return null;
  const cached = serialCache.get(remoteIpOrSerial);
  if (cached && Date.now() - cached.ts < 20_000) return cached.serial;

  const devices = await listAdbDevices();
  const online = devices.filter((d) => d.state === 'device');
  let match = online.find(
    (d) => d.serial === remoteIpOrSerial || d.serial.startsWith(`${remoteIpOrSerial}:`)
  );
  if (!match && (remoteIpOrSerial === '127.0.0.1' || remoteIpOrSerial === 'localhost')) {
    match = online.find((d) => !d.serial.includes(':')) || online[0];
  }
  // If peer is on LAN and not yet attached in `adb devices`, attempt a fast rate-limited `adb connect <ip>:5555`
  // so Android devices with ADB Wi-Fi enabled work seamlessly after PC reboot without manual `adb connect`!
  if (!match && isPrivateLanIpv4(remoteIpOrSerial)) {
    const now = Date.now();
    const lastTry = wifiAdbConnectAttemptedAt.get(remoteIpOrSerial) || 0;
    if (now - lastTry > 90_000) {
      wifiAdbConnectAttemptedAt.set(remoteIpOrSerial, now);
      const target = `${remoteIpOrSerial}:5555`;
      const out = await runAdb(['connect', target], 1800).catch(() => '');
      if (out.includes('connected to') || out.includes('already connected')) {
        const refreshed = await listAdbDevices();
        match = refreshed.find((d) => d.state === 'device' && d.serial === target);
      }
    }
  }
  if (!match) return null;
  serialCache.set(remoteIpOrSerial, { serial: match.serial, ts: Date.now() });
  return match.serial;
}

export async function enableUsbBridge(
  serial?: string,
  hubPort = 19840,
  androidMediaPort = 19841
): Promise<{ ok: boolean; serial?: string; localMediaPort?: number; localHubPort?: number; error?: string }> {
  try {
    const devices = await listAdbDevices();
    const online = devices.filter((d) => d.state === 'device');
    const target = serial ? online.find((d) => d.serial === serial) : online[0];
    if (!target) {
      return { ok: false, error: 'No authorized Android USB device detected. Enable USB Debugging on Android.' };
    }
    const alloc = allocateUsbPortsForSerial(target.serial, target.model);
    // Reverse PC Hub (:19840) + Web/PWA (:8080) so Android connects directly over USB/Type-C
    await runAdb(['-s', target.serial, 'reverse', `tcp:${hubPort}`, `tcp:${hubPort}`]);
    await runAdb(['-s', target.serial, 'reverse', 'tcp:8080', 'tcp:8080']).catch(() => undefined);
    // Forward dedicated unique localhost ports per USB device (supports MULTIPLE USB devices simultaneously!)
    await runAdb(['-s', target.serial, 'forward', `tcp:${alloc.localMediaPort}`, `tcp:${androidMediaPort}`]);
    await runAdb(['-s', target.serial, 'forward', `tcp:${alloc.localHubPort}`, 'tcp:19843']);
    bridgedSerials.add(target.serial);
    // Also auto-enable DUO Accessibility Service so remote touch/nav works immediately!
    void ensureAndroidAccessibilityViaAdb(target.serial);
    return {
      ok: true,
      serial: target.serial,
      localMediaPort: alloc.localMediaPort,
      localHubPort: alloc.localHubPort,
    };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}

export async function disableUsbBridge(serial?: string): Promise<void> {
  try {
    const args = serial ? ['-s', serial, 'reverse', '--remove-all'] : ['reverse', '--remove-all'];
    await runAdb(args);
    if (serial) {
      releaseUsbPortMapping(serial);
    } else {
      bridgedSerials.clear();
      usbPortAllocations.clear();
    }
  } catch {
    // ignore
  }
}

/**
 * For USB-only Android-Host -> Windows-Client role reversal:
 * forwards localPort (default 19841, avoiding conflict with Windows' own :19840 Hub)
 * to Android's embedded AndroidPeerHubServer (:19840) over USB/Type-C!
 */
export async function forwardPortToHost(
  serial?: string,
  localPort = 19844,
  remotePort = 19843
): Promise<{ ok: boolean; serial?: string; localPort: number; error?: string }> {
  try {
    const devices = await listAdbDevices();
    const online = devices.filter((d) => d.state === 'device');
    const target = serial ? online.find((d) => d.serial === serial) : online[0];
    if (!target) {
      return { ok: false, localPort, error: 'No authorized Android USB device detected' };
    }
    await runAdb(['-s', target.serial, 'forward', `tcp:${localPort}`, `tcp:${remotePort}`]);
    return { ok: true, serial: target.serial, localPort };
  } catch (err) {
    return { ok: false, localPort, error: err instanceof Error ? err.message : String(err) };
  }
}

/**
 * Safely enables DUO Accessibility Service on Android via ADB without removing
 * any existing accessibility services configured by the user.
 * If already enabled in Settings yet unbound by Android (e.g. Android 9 CR FGSA DEAD),
 * performs a clean re-toggle cycle while preserving all other enabled services.
 */
export async function ensureAndroidAccessibilityViaAdb(
  remoteIpOrSerial: string,
  forceRebind = false
): Promise<{ ok: boolean; serial?: string; bound?: boolean }> {
  try {
    const serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial) return { ok: false };
    // Best-effort grant WRITE_SECURE_SETTINGS so Android 9 devices can self-heal CR FGSA DEAD offline
    await runAdb(['-s', serial, 'shell', 'pm', 'grant', 'com.duo.remote', 'android.permission.WRITE_SECURE_SETTINGS'], 2500).catch(() => undefined);
    const isBoundNow = async (): Promise<boolean> => {
      const dump = await runAdb(['-s', serial, 'shell', 'dumpsys', 'accessibility'], 3000).catch(() => '');
      return (
        dump.includes('DUO Remote Touch Control') ||
        dump.includes('DuoAccessibilityService') ||
        dump.includes('DuoAccessibilityRecoveryService') ||
        dump.includes('DuoAccessibilityStandbyService')
      );
    };
    const cur = (
      await runAdb(['-s', serial, 'shell', 'settings', 'get', 'secure', 'enabled_accessibility_services'])
    ).trim();
    const cleaned = cur && cur !== 'null' ? cur : '';
    const parts = cleaned ? cleaned.split(':').filter(Boolean) : [];
    const withoutDuo = parts.filter(
      (p) =>
        p !== DUO_ACCESSIBILITY_COMPONENT &&
        p !== 'com.duo.remote/.control.DuoAccessibilityService' &&
        !p.startsWith('com.duo.remote/')
    );
    const alreadyEnabled = withoutDuo.length !== parts.length;
    if (alreadyEnabled && !forceRebind && (await isBoundNow())) {
      return { ok: true, serial, bound: true };
    }
    if (alreadyEnabled) {
      // Unbound while enabled in Settings: cleanly remove -> wait -> re-add without touching other services
      await runAdb([
        '-s',
        serial,
        'shell',
        'settings',
        'put',
        'secure',
        'enabled_accessibility_services',
        withoutDuo.join(':'),
      ]);
      await new Promise((r) => setTimeout(r, 350));
    }
    const next = [...withoutDuo, DUO_ACCESSIBILITY_COMPONENT].join(':');
    await runAdb(['-s', serial, 'shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', next]);
    await runAdb(['-s', serial, 'shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1']);
    await new Promise((r) => setTimeout(r, 450));
    let bound = await isBoundNow();
    if (!bound) {
      const sdkStr = (await runAdb(['-s', serial, 'shell', 'getprop', 'ro.build.version.sdk'], 2000).catch(() => '')).trim();
      const sdk = parseInt(sdkStr, 10);
      if (Number.isFinite(sdk) && sdk > 0 && sdk <= 28) {
        const recoveryCmp = 'com.duo.remote/com.duo.remote.control.DuoAccessibilityRecoveryService';
        const merged = [...withoutDuo, DUO_ACCESSIBILITY_COMPONENT, recoveryCmp].join(':');
        await runAdb(['-s', serial, 'shell', 'settings', 'put', 'secure', 'enabled_accessibility_services', merged]);
        await runAdb(['-s', serial, 'shell', 'settings', 'put', 'secure', 'accessibility_enabled', '1']);
        await new Promise((r) => setTimeout(r, 600));
        bound = await isBoundNow();
      }
    }
    return { ok: true, serial, bound };
  } catch {
    return { ok: false };
  }
}

/**
 * Seamless ADB Input fallback if DuoAccessibilityService is temporarily off or OS-unbound
 * on a LAN/USB-connected Android device (supports both Control Window & KVM Mouse/Keyboard!).
 */
export async function injectAndroidInputViaAdb(
  remoteIpOrSerial: string,
  msg: Record<string, unknown>,
  screenWidth: number,
  screenHeight: number
): Promise<boolean> {
  try {
    const serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial) return false;

    const w = Math.max(320, screenWidth || 1280);
    const h = Math.max(320, screenHeight || 720);
    const rawType = String(msg.type || '');

    // Translate KVM packets (`type: 'kvm_input'`) into unified touch/scroll/key/text/action handling
    let type = rawType;
    let payload: Record<string, unknown> = msg;
    if (rawType === 'kvm_input') {
      const kind = String(msg.kind || '');
      if (kind === 'mouse_move') {
        if (!msg.dragging) return true; // Hover cursor is already drawn smoothly by DuoBackgroundService overlay
        const px = Math.round(Math.max(0, Math.min(1, Number(msg.x ?? 0.5))) * (w - 1));
        const py = Math.round(Math.max(0, Math.min(1, Number(msg.y ?? 0.5))) * (h - 1));
        const st = adbTouchState.get(serial);
        if (st) {
          adbTouchState.set(serial, { ...st, downX: st.downX, downY: st.downY });
        } else {
          adbTouchState.set(serial, { downX: px, downY: py, downTs: Date.now() });
        }
        return true;
      }
      if (kind === 'mouse_button') {
        const btn = String(msg.button || 'left');
        const act = String(msg.action || 'click');
        if (btn === 'right') {
          if (act !== 'click' && act !== 'up') return true;
          type = 'android_action';
          payload = { action: 'back' };
        } else if (btn === 'middle') {
          if (act !== 'click' && act !== 'up') return true;
          type = 'android_action';
          payload = { action: 'home' };
        } else if (act === 'click') {
          const px = Math.round(Math.max(0, Math.min(1, Number(msg.x ?? 0.5))) * (w - 1));
          const py = Math.round(Math.max(0, Math.min(1, Number(msg.y ?? 0.5))) * (h - 1));
          return enqueueAdbInput(serial, async () => {
            await runAdb(['-s', serial, 'shell', 'input', 'tap', String(px), String(py)], 3000);
            return true;
          });
        } else {
          type = 'touch';
          payload = { action: act, x: msg.x, y: msg.y };
        }
      } else if (kind === 'mouse_scroll' || kind === 'key' || kind === 'text' || kind === 'android_action') {
        type = kind;
        payload = msg;
      } else {
        return false;
      }
    }

    if (type === 'touch') {
      const action = String(payload.action || '');
      const px = Math.round(Math.max(0, Math.min(1, Number(payload.x ?? 0.5))) * (w - 1));
      const py = Math.round(Math.max(0, Math.min(1, Number(payload.y ?? 0.5))) * (h - 1));
      if (action === 'down') {
        adbTouchState.set(serial, { downX: px, downY: py, downTs: Date.now() });
        return true;
      }
      if (action === 'up' || action === 'cancel') {
        const st = adbTouchState.get(serial) || { downX: px, downY: py, downTs: Date.now() - 40 };
        adbTouchState.delete(serial);
        const dist = Math.hypot(px - st.downX, py - st.downY);
        const dur = Math.max(60, Math.min(700, Date.now() - st.downTs));
        return enqueueAdbInput(serial, async () => {
          if (dist < 14 && dur < 380) {
            await runAdb(['-s', serial, 'shell', 'input', 'tap', String(px), String(py)], 3000);
          } else {
            await runAdb(
              ['-s', serial, 'shell', 'input', 'swipe', String(st.downX), String(st.downY), String(px), String(py), String(dur)],
              3000
            );
          }
          return true;
        });
      }
      return true;
    }

    if (type === 'mouse_scroll') {
      const cx = Math.round(Math.max(0.12, Math.min(0.88, Number(payload.x ?? 0.5))) * w);
      const cy = Math.round(Math.max(0.15, Math.min(0.85, Number(payload.y ?? 0.5))) * h);
      const dx = Number(payload.dx || 0);
      const dy = Number(payload.dy || 0);
      const ex = Math.max(20, Math.min(w - 20, Math.round(cx + (dx ? (dx > 0 ? 1 : -1) * w * 0.2 : 0))));
      const ey = Math.max(20, Math.min(h - 20, Math.round(cy + (dy ? (dy > 0 ? 1 : -1) * h * 0.22 : 0))));
      return enqueueAdbInput(serial, async () => {
        await runAdb(['-s', serial, 'shell', 'input', 'swipe', String(cx), String(cy), String(ex), String(ey), '140'], 3000);
        return true;
      });
    }

    if (type === 'android_action') {
      const act = String(payload.action || '');
      const keyMap: Record<string, string> = {
        back: '4',
        home: '3',
        recents: '187',
        volume_up: '24',
        volume_down: '25',
        volume_mute: '164',
        media_play_pause: '85',
        media_next: '87',
        media_prev: '88',
        power: '26',
      };
      if (act === 'notifications') {
        return enqueueAdbInput(serial, async () => {
          await runAdb(['-s', serial, 'shell', 'cmd', 'statusbar', 'expand-notifications'], 3000);
          return true;
        });
      }
      if (act === 'quick_settings') {
        return enqueueAdbInput(serial, async () => {
          await runAdb(['-s', serial, 'shell', 'cmd', 'statusbar', 'expand-settings'], 3000);
          return true;
        });
      }
      if (keyMap[act]) {
        return enqueueAdbInput(serial, async () => {
          await runAdb(['-s', serial, 'shell', 'input', 'keyevent', keyMap[act]], 3000);
          return true;
        });
      }
      return false;
    }

    if (type === 'key') {
      const k = String(payload.key || '');
      const map: Record<string, string> = {
        Backspace: '67',
        Enter: '66',
        Escape: '4',
        Tab: '61',
        Delete: '112',
        ArrowUp: '19',
        ArrowDown: '20',
        ArrowLeft: '21',
        ArrowRight: '22',
        Home: '122',
        End: '123',
        PageUp: '92',
        PageDown: '93',
        Space: '62',
        ' ': '62',
        VolumeUp: '24',
        VolumeDown: '25',
        VolumeMute: '164',
        MediaPlayPause: '85',
        MediaTrackNext: '87',
        MediaTrackPrevious: '88',
      };
      if (map[k]) {
        return enqueueAdbInput(serial, async () => {
          await runAdb(['-s', serial, 'shell', 'input', 'keyevent', map[k]], 3000);
          return true;
        });
      }
      const keyText = String(payload.text || (k.length === 1 ? k : ''));
      if (keyText && /^[\x20-\x7E]+$/.test(keyText)) {
        const escaped = keyText.replace(/\s/g, '%s').replace(/([\\'"`$&|;<>()*?[\]#~])/g, '\\$1');
        return enqueueAdbInput(serial, async () => {
          await runAdb(['-s', serial, 'shell', 'input', 'text', escaped], 3000);
          return true;
        });
      }
      return false;
    }

    if (type === 'text') {
      const raw = String(payload.text || '');
      if (!raw) return false;
      const escaped = raw.replace(/\s/g, '%s').replace(/([\\'"`$&|;<>()*?[\]#~])/g, '\\$1');
      return enqueueAdbInput(serial, async () => {
        await runAdb(['-s', serial, 'shell', 'input', 'text', escaped], 3000);
        return true;
      });
    }

    return false;
  } catch {
    return false;
  }
}

export async function rotateAndroidScreenViaAdb(
  remoteIpOrSerial: string,
  rotation: number | 'next'
): Promise<{ ok: boolean; rotation?: number }> {
  try {
    const serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial) return { ok: false };
    let nextRot = 0;
    if (rotation === 'next') {
      const curStr = (await runAdb(['-s', serial, 'shell', 'settings', 'get', 'system', 'user_rotation'])).trim();
      const cur = parseInt(curStr, 10);
      nextRot = Number.isFinite(cur) ? (cur + 1) % 4 : 1;
    } else {
      nextRot = ((Number(rotation) % 4) + 4) % 4;
    }
    await runAdb(['-s', serial, 'shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0']);
    await runAdb(['-s', serial, 'shell', 'settings', 'put', 'system', 'user_rotation', String(nextRot)]);
    return { ok: true, rotation: nextRot };
  } catch {
    return { ok: false };
  }
}

/**
 * Wakes a sleeping / screen-off Android device over LAN/USB ADB and brings DUO to the foreground
 * auto-connecting back to the Windows Hub!
 */
/**
 * Checks if DUO is already installed on an ADB-reachable Android device and, if NOT,
 * launches its browser to the friendly consent-based installer landing page (/install)
 * so the user explicitly taps "Đồng ý & Tải bộ cài" on that device! (Never installs silently.)
 */
export async function checkAndPromptInstallViaAdb(
  remoteIpOrSerial: string,
  installPageUrl: string
): Promise<{ adbConnected: boolean; installed: boolean; prompted: boolean }> {
  try {
    let serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial && remoteIpOrSerial && /^\d+\.\d+\.\d+\.\d+$/.test(remoteIpOrSerial)) {
      try {
        await runAdb(['connect', `${remoteIpOrSerial}:5555`], 3000);
        serial = await resolveSerialForPeer(remoteIpOrSerial);
      } catch {
        // ignore
      }
    }
    if (!serial) return { adbConnected: false, installed: false, prompted: false };

    const pkgOut = (await runAdb(['-s', serial, 'shell', 'pm', 'path', 'com.duo.remote'], 3000)).trim();
    if (pkgOut.startsWith('package:')) {
      return { adbConnected: true, installed: true, prompted: false };
    }

    await runAdb(['-s', serial, 'shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'], 3000);
    await runAdb(['-s', serial, 'shell', 'wm', 'dismiss-keyguard'], 3000);
    await runAdb(
      ['-s', serial, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', installPageUrl],
      4000
    );
    return { adbConnected: true, installed: false, prompted: true };
  } catch {
    return { adbConnected: false, installed: false, prompted: false };
  }
}

export async function wakeAndroidViaAdb(
  remoteIpOrSerial: string,
  hostIp?: string,
  extraStrings?: Record<string, string>
): Promise<{ ok: boolean; serial?: string }> {
  try {
    let serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial && remoteIpOrSerial && /^\d+\.\d+\.\d+\.\d+$/.test(remoteIpOrSerial)) {
      try {
        await runAdb(['connect', `${remoteIpOrSerial}:5555`], 3000);
        serial = await resolveSerialForPeer(remoteIpOrSerial);
      } catch {
        // ignore
      }
    }
    if (!serial) return { ok: false };
    await runAdb(['-s', serial, 'shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'], 3000);
    await runAdb(['-s', serial, 'shell', 'wm', 'dismiss-keyguard'], 3000);
    const args = ['-s', serial, 'shell', 'am', 'start', '-n', 'com.duo.remote/.MainActivity'];
    if (hostIp) {
      args.push('--es', 'host', hostIp);
    }
    if (extraStrings) {
      for (const [k, v] of Object.entries(extraStrings)) {
        args.push('--es', k, v);
      }
    }
    await runAdb(args, 3500);
    return { ok: true, serial };
  } catch {
    return { ok: false };
  }
}

export async function isDuoInstalledViaAdb(serial: string): Promise<boolean> {
  try {
    const out = (await runAdb(['-s', serial, 'shell', 'pm', 'path', 'com.duo.remote'], 3000)).trim();
    return out.startsWith('package:');
  } catch {
    return false;
  }
}

export async function pushFileAndPromptInstallViaUsbAdb(
  serial: string,
  localApkPath: string,
  apkFileName: string,
  installPageUrl: string
): Promise<{ ok: boolean; remotePath: string; error?: string }> {
  const remotePath = `/sdcard/Download/${apkFileName}`;
  try {
    if (fs.existsSync(localApkPath)) {
      await runAdb(['-s', serial, 'push', localApkPath, remotePath], 35000);
    }
    await runAdb(['-s', serial, 'shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'], 3000);
    await runAdb(['-s', serial, 'shell', 'wm', 'dismiss-keyguard'], 3000);
    await runAdb(['-s', serial, 'shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', installPageUrl], 4000);
    return { ok: true, remotePath };
  } catch (err) {
    return { ok: false, remotePath, error: err instanceof Error ? err.message : String(err) };
  }
}

export async function installApkOverUsbAdb(
  serial: string,
  localApkPath: string
): Promise<{ ok: boolean; error?: string }> {
  try {
    if (!fs.existsSync(localApkPath)) return { ok: false, error: 'APK file missing' };
    await runAdb(['-s', serial, 'install', '-r', localApkPath], 60000);
    await runAdb(['-s', serial, 'shell', 'am', 'start', '-n', 'com.duo.remote/.MainActivity'], 3500);
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}

export async function executeAndroidPowerViaAdb(
  remoteIpOrSerial: string,
  action: 'shutdown' | 'restart'
): Promise<{ ok: boolean; error?: string }> {
  try {
    const serial = await resolveSerialForPeer(remoteIpOrSerial);
    if (!serial) return { ok: false, error: 'ADB unavailable on device' };
    const args =
      action === 'restart'
        ? ['-s', serial, 'reboot']
        : ['-s', serial, 'shell', 'svc', 'power', 'shutdown'];
    await runAdb(args, 6000);
    return { ok: true };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}
