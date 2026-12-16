import { execFile } from 'child_process';
import fs from 'fs';
import path from 'path';

export interface AdbDevice {
  serial: string;
  state: string;
  model: string;
  usbBridged: boolean;
}

const CANDIDATE_ADB_PATHS = [
  process.env.ANDROID_HOME ? path.join(process.env.ANDROID_HOME, 'platform-tools', 'adb.exe') : '',
  process.env.LOCALAPPDATA ? path.join(process.env.LOCALAPPDATA, 'Android', 'Sdk', 'platform-tools', 'adb.exe') : '',
  'C:\\adb\\adb.exe',
  'adb',
].filter(Boolean);

let resolvedAdbPath: string | null = null;
const bridgedSerials = new Set<string>();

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

export async function listAdbDevices(): Promise<AdbDevice[]> {
  try {
    const out = await runAdb(['devices', '-l']);
    const lines = out.split(/\r?\n/).slice(1);
    const devices: AdbDevice[] = [];
    for (const raw of lines) {
      const line = raw.trim();
      if (!line) continue;
      const parts = line.split(/\s+/);
      if (parts.length < 2) continue;
      const serial = parts[0];
      const state = parts[1];
      const modelMatch = line.match(/model:([^\s]+)/);
      const model = modelMatch ? modelMatch[1].replace(/_/g, ' ') : serial;
      devices.push({
        serial,
        state,
        model,
        usbBridged: bridgedSerials.has(serial),
      });
    }
    return devices;
  } catch {
    return [];
  }
}

export async function enableUsbBridge(
  serial?: string,
  hubPort = 19840,
  androidMediaPort = 19841
): Promise<{ ok: boolean; serial?: string; error?: string }> {
  try {
    const devices = await listAdbDevices();
    const online = devices.filter((d) => d.state === 'device');
    const target = serial ? online.find((d) => d.serial === serial) : online[0];
    if (!target) {
      return { ok: false, error: 'No authorized Android USB device detected. Enable USB Debugging on Android.' };
    }
    await runAdb(['-s', target.serial, 'reverse', `tcp:${hubPort}`, `tcp:${hubPort}`]);
    await runAdb(['-s', target.serial, 'forward', `tcp:${androidMediaPort}`, `tcp:${androidMediaPort}`]);
    bridgedSerials.add(target.serial);
    return { ok: true, serial: target.serial };
  } catch (err) {
    return { ok: false, error: err instanceof Error ? err.message : String(err) };
  }
}

export async function disableUsbBridge(serial?: string): Promise<void> {
  try {
    const args = serial ? ['-s', serial, 'reverse', '--remove-all'] : ['reverse', '--remove-all'];
    await runAdb(args);
    if (serial) bridgedSerials.delete(serial);
    else bridgedSerials.clear();
  } catch {
    // ignore
  }
}

export async function rotateAndroidScreenViaAdb(
  remoteIpOrSerial: string,
  rotation: number | 'next'
): Promise<{ ok: boolean; rotation?: number }> {
  try {
    const devices = await listAdbDevices();
    const match = devices.find(
      (d) =>
        d.state === 'device' &&
        (d.serial === remoteIpOrSerial || d.serial.startsWith(`${remoteIpOrSerial}:`))
    );
    if (!match) return { ok: false };
    let nextRot = 0;
    if (rotation === 'next') {
      const curStr = (await runAdb(['-s', match.serial, 'shell', 'settings', 'get', 'system', 'user_rotation'])).trim();
      const cur = parseInt(curStr, 10);
      nextRot = Number.isFinite(cur) ? (cur + 1) % 4 : 1;
    } else {
      nextRot = ((Number(rotation) % 4) + 4) % 4;
    }
    await runAdb(['-s', match.serial, 'shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0']);
    await runAdb(['-s', match.serial, 'shell', 'settings', 'put', 'system', 'user_rotation', String(nextRot)]);
    return { ok: true, rotation: nextRot };
  } catch {
    return { ok: false };
  }
}
