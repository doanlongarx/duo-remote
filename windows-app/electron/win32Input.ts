import { ChildProcessWithoutNullStreams, execFile, spawn } from 'child_process';
import dgram from 'dgram';
import fs from 'fs';
import os from 'os';
import path from 'path';
import koffi from 'koffi';

// Win32 Constants
const INPUT_MOUSE = 0;
const INPUT_KEYBOARD = 1;

const MOUSEEVENTF_MOVE = 0x0001;
const MOUSEEVENTF_LEFTDOWN = 0x0002;
const MOUSEEVENTF_LEFTUP = 0x0004;
const MOUSEEVENTF_RIGHTDOWN = 0x0008;
const MOUSEEVENTF_RIGHTUP = 0x0010;
const MOUSEEVENTF_MIDDLEDOWN = 0x0020;
const MOUSEEVENTF_MIDDLEUP = 0x0040;
const MOUSEEVENTF_WHEEL = 0x0800;
const MOUSEEVENTF_HWHEEL = 0x1000;
const MOUSEEVENTF_ABSOLUTE = 0x8000;
const MOUSEEVENTF_VIRTUALDESK = 0x4000;

const KEYEVENTF_EXTENDEDKEY = 0x0001;
const KEYEVENTF_KEYUP = 0x0002;
const KEYEVENTF_UNICODE = 0x0004;

const SM_CXSCREEN = 0;
const SM_CYSCREEN = 1;
const SM_XVIRTUALSCREEN = 76;
const SM_YVIRTUALSCREEN = 77;
const SM_CXVIRTUALSCREEN = 78;
const SM_CYVIRTUALSCREEN = 79;

// Exact 40-byte x64 INPUT structs for SendInput
const MouseInputStruct = koffi.struct('DUO_MOUSE_INPUT', {
  type: 'uint32',
  _pad0: 'uint32',
  dx: 'int32',
  dy: 'int32',
  mouseData: 'uint32',
  dwFlags: 'uint32',
  time: 'uint32',
  _pad1: 'uint32',
  dwExtraInfo: 'uintptr',
});

const KeybdInputStruct = koffi.struct('DUO_KEYBD_INPUT', {
  type: 'uint32',
  _pad0: 'uint32',
  wVk: 'uint16',
  wScan: 'uint16',
  dwFlags: 'uint32',
  time: 'uint32',
  _pad1: 'uint32',
  dwExtraInfo: 'uintptr',
  _padEnd: 'uint64',
});

const INPUT_SIZE = koffi.sizeof(MouseInputStruct); // 40 on x64

let user32: ReturnType<typeof koffi.load> | null = null;
let kernel32: ReturnType<typeof koffi.load> | null = null;
let SetThreadExecutionStateFn: ((esFlags: number) => number) | null = null;
let SendInputMouse: ((cInputs: number, pInputs: unknown[], cbSize: number) => number) | null = null;
let SendInputKeybd: ((cInputs: number, pInputs: unknown[], cbSize: number) => number) | null = null;
let GetSystemMetricsFn: ((nIndex: number) => number) | null = null;
let SetCursorPosFn: ((x: number, y: number) => boolean) | null = null;
let GetCursorPosFn: ((pt: Uint8Array) => boolean) | null = null;
let GetCursorInfoFn: ((pci: Uint8Array) => boolean) | null = null;
let LoadCursorWFn: ((hInstance: number, lpCursorName: number) => number | bigint) | null = null;
let cachedIBeamCursorHandle: bigint | null = null;
let EnumDisplayDevicesWFn:
  | ((lpDevice: string | null, iDevNum: number, lpDisplayDevice: Uint8Array, dwFlags: number) => number)
  | null = null;
let EnumDisplaySettingsWFn: ((devName: string | null, modeNum: number, devMode: Uint8Array) => number) | null = null;
let ChangeDisplaySettingsWFn: ((devMode: Uint8Array, flags: number) => number) | null = null;
let ChangeDisplaySettingsExWFn:
  | ((devName: string | null, devMode: Uint8Array | null, hwnd: unknown, flags: number, lParam: unknown) => number)
  | null = null;
let SetWindowDisplayAffinityFn: ((hWnd: bigint, dwAffinity: number) => boolean) | null = null;
let SetDisplayConfigFn: ((numPaths: number, paths: unknown, numModes: number, modes: unknown, flags: number) => number) | null = null;

const WDA_NONE = 0x00000000;
const WDA_EXCLUDEFROMCAPTURE = 0x00000011;
const SDC_TOPOLOGY_INTERNAL = 0x00000001;
const SDC_TOPOLOGY_CLONE = 0x00000002;
const SDC_TOPOLOGY_EXTEND = 0x00000004;
const SDC_TOPOLOGY_EXTERNAL = 0x00000008;
const SDC_APPLY = 0x00000080;

function initWin32(): boolean {
  if (user32) return true;
  if (process.platform !== 'win32') return false;
  try {
    user32 = koffi.load('user32.dll');
    SendInputMouse = user32.func('uint32 __stdcall SendInput(uint32 cInputs, DUO_MOUSE_INPUT *pInputs, int cbSize)');
    SendInputKeybd = user32.func('uint32 __stdcall SendInput(uint32 cInputs, DUO_KEYBD_INPUT *pInputs, int cbSize)');
    GetSystemMetricsFn = user32.func('int __stdcall GetSystemMetrics(int nIndex)');
    SetCursorPosFn = user32.func('bool __stdcall SetCursorPos(int X, int Y)');
    try {
      GetCursorPosFn = user32.func('bool __stdcall GetCursorPos(uint8_t *lpPoint)');
    } catch {
      GetCursorPosFn = null;
    }
    try {
      GetCursorInfoFn = user32.func('bool __stdcall GetCursorInfo(uint8_t *pci)');
      LoadCursorWFn = user32.func('uintptr __stdcall LoadCursorW(uintptr hInstance, uintptr lpCursorName)');
    } catch {
      GetCursorInfoFn = null;
      LoadCursorWFn = null;
    }
    try {
      EnumDisplayDevicesWFn = user32.func(
        'int __stdcall EnumDisplayDevicesW(const str16 lpDevice, uint32 iDevNum, uint8_t *lpDisplayDevice, uint32 dwFlags)'
      );
    } catch {
      EnumDisplayDevicesWFn = null;
    }
    EnumDisplaySettingsWFn = user32.func('int __stdcall EnumDisplaySettingsW(const str16 lpszDeviceName, uint32 iModeNum, uint8_t *lpDevMode)');
    ChangeDisplaySettingsWFn = user32.func('int __stdcall ChangeDisplaySettingsW(uint8_t *lpDevMode, uint32 dwFlags)');
    try {
      ChangeDisplaySettingsExWFn = user32.func(
        'int __stdcall ChangeDisplaySettingsExW(const str16 lpszDeviceName, uint8_t *lpDevMode, void *hwnd, uint32 dwFlags, void *lParam)'
      );
    } catch {
      ChangeDisplaySettingsExWFn = null;
    }
    SetWindowDisplayAffinityFn = user32.func('bool __stdcall SetWindowDisplayAffinity(uintptr hWnd, uint32 dwAffinity)');
    try {
      SetDisplayConfigFn = user32.func('int __stdcall SetDisplayConfig(uint32 numPathArrayElements, void *pathArray, uint32 numModeInfoArrayElements, void *modeInfoArray, uint32 flags)');
    } catch {
      SetDisplayConfigFn = null;
    }
    try {
      kernel32 = koffi.load('kernel32.dll');
      SetThreadExecutionStateFn = kernel32.func('uint32 __stdcall SetThreadExecutionState(uint32 esFlags)');
    } catch {
      SetThreadExecutionStateFn = null;
    }
    return true;
  } catch (err) {
    console.error('[Win32Input] Failed to initialize user32.dll:', err);
    return false;
  }
}

/**
 * Excludes a BrowserWindow from Windows Desktop Duplication / WGC capture (WDA_EXCLUDEFROMCAPTURE = 0x11)
 * so our "Second screen only" pure-black privacy curtain blanks the physical Windows monitor
 * while the streamed desktop underneath stays 100% crisp and visible on the Android second screen!
 */
export function setWindowExcludeFromCapture(hwndBuf: Buffer, exclude: boolean): boolean {
  if (!initWin32() || !SetWindowDisplayAffinityFn || !hwndBuf || hwndBuf.length < 4) {
    return false;
  }
  try {
    const hwnd = hwndBuf.length >= 8 ? hwndBuf.readBigUInt64LE(0) : BigInt(hwndBuf.readUInt32LE(0));
    return Boolean(SetWindowDisplayAffinityFn(hwnd, exclude ? WDA_EXCLUDEFROMCAPTURE : WDA_NONE));
  } catch (err) {
    console.error('[Win32Input] SetWindowDisplayAffinity failed:', err);
    return false;
  }
}

/**
 * Wakes a sleeping / dimmed Windows display immediately using kernel32 SetThreadExecutionState
 * (ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED) plus a 1px zero-net cursor pulse.
 */
export function wakeWindowsDisplay(): boolean {
  if (!initWin32()) return false;
  try {
    // ES_SYSTEM_REQUIRED (0x1) | ES_DISPLAY_REQUIRED (0x2)
    SetThreadExecutionStateFn?.(0x00000003);
    moveMouseRelative(1, 0);
    moveMouseRelative(-1, 0);
    return true;
  } catch {
    return false;
  }
}

/**
 * Applies REAL Windows OS display projection topology — literally the exact Win32 API
 * used by Windows Win+P (SetDisplayConfig + DisplaySwitch.exe fallback):
 *  - 'internal' = PC screen only
 *  - 'clone'    = Duplicate
 *  - 'extend'   = Extend (Monitor #1 + #2 + #3 with native cursor edge gliding!)
 *  - 'external' = Second screen only (turns off primary laptop panel natively!)
 */
export async function applyWindowsDisplayTopology(
  topology: 'internal' | 'clone' | 'extend' | 'external'
): Promise<{ ok: boolean; method: string; code?: number }> {
  const flagMap: Record<typeof topology, number> = {
    internal: SDC_TOPOLOGY_INTERNAL,
    clone: SDC_TOPOLOGY_CLONE,
    extend: SDC_TOPOLOGY_EXTEND,
    external: SDC_TOPOLOGY_EXTERNAL,
  };
  const switchArgMap: Record<typeof topology, string> = {
    internal: '/internal',
    clone: '/clone',
    extend: '/extend',
    external: '/external',
  };

  if (initWin32() && SetDisplayConfigFn) {
    try {
      const rc = SetDisplayConfigFn(0, null, 0, null, flagMap[topology] | SDC_APPLY);
      if (rc === 0) {
        return { ok: true, method: 'SetDisplayConfig', code: 0 };
      }
    } catch {
      // fallback to DisplaySwitch.exe
    }
  }

  return new Promise((resolve) => {
    execFile('DisplaySwitch.exe', [switchArgMap[topology]], { timeout: 5000, windowsHide: true }, (err) => {
      resolve({ ok: !err, method: 'DisplaySwitch.exe' });
    });
  });
}

/**
 * Sends a genuine 102-byte IEEE Wake-on-LAN Magic Packet (6x 0xFF + 16x MAC)
 * over UDP port 9 & 7 to wake another sleeping Windows PC on the LAN!
 */
export function sendWakeOnLanPacket(mac: string, targetIp?: string): boolean {
  const clean = (mac || '').replace(/[^0-9A-Fa-f]/g, '');
  if (clean.length !== 12) return false;
  try {
    const macBytes = Buffer.from(clean, 'hex');
    const magic = Buffer.alloc(6 + 16 * 6);
    magic.fill(0xff, 0, 6);
    for (let i = 0; i < 16; i++) {
      macBytes.copy(magic, 6 + i * 6);
    }
    const targets = new Set<string>(['255.255.255.255']);
    if (targetIp && targetIp.split('.').length === 4) {
      const p = targetIp.split('.');
      targets.add(`${p[0]}.${p[1]}.${p[2]}.255`);
      targets.add(targetIp);
    }
    const sock = dgram.createSocket('udp4');
    sock.bind(() => {
      try { sock.setBroadcast(true); } catch { /* ignore */ }
      for (const t of targets) {
        try {
          sock.send(magic, 9, t);
          sock.send(magic, 7, t);
        } catch { /* ignore */ }
      }
      setTimeout(() => { try { sock.close(); } catch { /* ignore */ } }, 250);
    });
    return true;
  } catch {
    return false;
  }
}

export function getDisplayOrientation(): { orientation: number; width: number; height: number } {
  if (!initWin32() || !EnumDisplaySettingsWFn) {
    const b = getScreenBounds();
    return { orientation: 0, width: b.width, height: b.height };
  }
  const buf = Buffer.alloc(220);
  buf.writeUInt16LE(220, 68); // dmSize
  const ok = EnumDisplaySettingsWFn(null, 0xffffffff, buf); // ENUM_CURRENT_SETTINGS
  if (!ok) {
    const b = getScreenBounds();
    return { orientation: 0, width: b.width, height: b.height };
  }
  return {
    orientation: buf.readUInt32LE(84),
    width: buf.readUInt32LE(172),
    height: buf.readUInt32LE(176),
  };
}

export function rotatePrimaryDisplay(target: number | 'next'): { ok: boolean; orientation: number; width: number; height: number } {
  if (!initWin32() || !EnumDisplaySettingsWFn || !ChangeDisplaySettingsWFn) {
    return { ok: false, orientation: 0, width: 1920, height: 1080 };
  }
  const buf = Buffer.alloc(220);
  buf.writeUInt16LE(220, 68);
  const ok = EnumDisplaySettingsWFn(null, 0xffffffff, buf);
  if (!ok) return { ok: false, orientation: 0, width: 1920, height: 1080 };

  const curOrient = buf.readUInt32LE(84) & 3;
  const nextOrient = target === 'next' ? (curOrient + 1) % 4 : ((Number(target) % 4) + 4) % 4;
  if (nextOrient === curOrient) {
    return { ok: true, orientation: curOrient, width: buf.readUInt32LE(172), height: buf.readUInt32LE(176) };
  }

  const curW = buf.readUInt32LE(172);
  const curH = buf.readUInt32LE(176);
  const needsSwap = (curOrient % 2) !== (nextOrient % 2);
  if (needsSwap) {
    buf.writeUInt32LE(curH, 172);
    buf.writeUInt32LE(curW, 176);
  }
  buf.writeUInt32LE(nextOrient, 84);
  const dmFields = buf.readUInt32LE(72) | 0x00000080 | 0x00080000 | 0x00100000;
  buf.writeUInt32LE(dmFields >>> 0, 72);

  const res = ChangeDisplaySettingsWFn(buf, 0); // DISP_CHANGE_SUCCESSFUL == 0
  return {
    ok: res === 0,
    orientation: res === 0 ? nextOrient : curOrient,
    width: res === 0 ? (needsSwap ? curH : curW) : curW,
    height: res === 0 ? (needsSwap ? curW : curH) : curH,
  };
}

/**
 * Repositions real Windows OS monitors (\\.\DISPLAY1, \\.\DISPLAY61, \\.\DISPLAY62, ...)
 * to match the user's Drag & Drop Display Arrangement layout using Win32 ChangeDisplaySettingsExW!
 * Primary monitor is anchored at (0, 0); secondary monitors move seamlessly to left/right/top/bottom/offset.
 */
export function applyWindowsOsDisplayPositions(
  positions: Array<{ deviceName: string; x: number; y: number; isPrimary?: boolean }>
): { ok: boolean; appliedCount: number; error?: string; activeDisplays?: Win32ActiveDisplay[] } {
  if (!initWin32() || !EnumDisplaySettingsWFn || !ChangeDisplaySettingsExWFn) {
    return { ok: false, appliedCount: 0, error: 'ChangeDisplaySettingsExW unavailable' };
  }
  const CDS_UPDATEREGISTRY = 0x00000001;
  const CDS_NORESET = 0x10000000;
  const CDS_SET_PRIMARY = 0x00000010;
  const DM_POSITION = 0x00000020;

  let appliedCount = 0;
  try {
    const currentDisplays = getWin32ActiveDisplays();
    const currentByName = new Map(currentDisplays.map((d) => [d.deviceName.toUpperCase(), d]));

    const deduped: Array<{ deviceName: string; x: number; y: number; isPrimary: boolean }> = [];
    const seen = new Set<string>();
    for (const pos of positions) {
      if (!pos.deviceName) continue;
      const key = pos.deviceName.toUpperCase();
      if (seen.has(key)) continue;
      if (currentByName.size > 0 && !currentByName.has(key)) continue;
      seen.add(key);
      const cur = currentByName.get(key);
      deduped.push({
        deviceName: cur ? cur.deviceName : pos.deviceName,
        x: Math.round(pos.x),
        y: Math.round(pos.y),
        isPrimary: Boolean(pos.isPrimary ?? cur?.isPrimary),
      });
    }

    // Re-anchor primary display strictly at (0, 0) in physical Win32 space
    const primaryEntry =
      deduped.find((d) => d.isPrimary) ||
      deduped.find((d) => currentByName.get(d.deviceName.toUpperCase())?.isPrimary);
    if (primaryEntry && (primaryEntry.x !== 0 || primaryEntry.y !== 0)) {
      const ox = primaryEntry.x;
      const oy = primaryEntry.y;
      for (const d of deduped) {
        d.x -= ox;
        d.y -= oy;
      }
    }

    // Include any attached OS monitors omitted by caller so no stale monitor overlaps newly placed ones
    if (currentDisplays.length > deduped.length) {
      let maxRight = deduped.reduce((acc, d) => {
        const w = currentByName.get(d.deviceName.toUpperCase())?.width || 1280;
        return Math.max(acc, d.x + w);
      }, 0);
      for (const cur of currentDisplays) {
        const key = cur.deviceName.toUpperCase();
        if (seen.has(key)) continue;
        seen.add(key);
        if (cur.isPrimary) {
          deduped.unshift({ deviceName: cur.deviceName, x: 0, y: 0, isPrimary: true });
        } else {
          deduped.push({ deviceName: cur.deviceName, x: maxRight, y: 0, isPrimary: false });
          maxRight += cur.width || 1280;
        }
      }
    }

    const stageErrors: string[] = [];
    for (const pos of deduped) {
      const devMode = Buffer.alloc(220);
      devMode.writeUInt16LE(220, 68); // dmSize
      const okEnum = EnumDisplaySettingsWFn(pos.deviceName, 0xffffffff, devMode);
      if (!okEnum) {
        stageErrors.push(`${pos.deviceName}:enum_failed`);
        continue;
      }

      // In DEVMODEW (x64): dmFields @ 72, dmPosition.x @ 76 (int32), dmPosition.y @ 80 (int32)
      const curFields = devMode.readUInt32LE(72);
      devMode.writeUInt32LE((curFields | DM_POSITION) >>> 0, 72);
      devMode.writeInt32LE(Math.round(pos.x), 76);
      devMode.writeInt32LE(Math.round(pos.y), 80);

      let flags = CDS_UPDATEREGISTRY | CDS_NORESET;
      if (pos.isPrimary || (pos.x === 0 && pos.y === 0)) flags |= CDS_SET_PRIMARY;
      const rc = ChangeDisplaySettingsExWFn(pos.deviceName, devMode, null, flags, null);
      if (rc === 0 || rc === 1) {
        appliedCount++;
      } else {
        stageErrors.push(`${pos.deviceName}:rc=${rc}`);
      }
    }
    if (appliedCount > 0) {
      const commitRc = ChangeDisplaySettingsExWFn(null, null, null, 0, null);
      const activeDisplays = getWin32ActiveDisplays();
      return {
        ok: commitRc === 0 || commitRc === 1,
        appliedCount,
        activeDisplays,
        error:
          commitRc === 0 || commitRc === 1
            ? undefined
            : `Commit rc=${commitRc}${stageErrors.length ? ' (' + stageErrors.join(',') + ')' : ''}`,
      };
    }
    return {
      ok: false,
      appliedCount: 0,
      activeDisplays: currentDisplays,
      error: stageErrors.join(', ') || 'No matching OS display devices found',
    };
  } catch (err) {
    return { ok: false, appliedCount, error: err instanceof Error ? err.message : String(err) };
  }
}

export interface Win32ActiveDisplay {
  deviceName: string;
  deviceString: string;
  monitorName: string;
  x: number;
  y: number;
  width: number;
  height: number;
  refreshRate: number;
  orientation: number;
  isPrimary: boolean;
  stateFlags: number;
}

function readUtf16Z(buf: Buffer, byteOffset: number, maxBytes: number): string {
  const slice = buf.subarray(byteOffset, byteOffset + maxBytes);
  const str = slice.toString('utf16le');
  const nul = str.indexOf('\0');
  return (nul >= 0 ? str.slice(0, nul) : str).trim();
}

/**
 * Queries real physical Win32 DEVMODEW bounds for every attached monitor
 * synchronously in <1ms (zero PowerShell spawn, zero DPI scaling distortion!).
 */
export function getWin32ActiveDisplays(): Win32ActiveDisplay[] {
  if (!initWin32() || !EnumDisplayDevicesWFn || !EnumDisplaySettingsWFn) {
    return [];
  }
  const DISPLAY_DEVICE_ATTACHED_TO_DESKTOP = 0x00000001;
  const DISPLAY_DEVICE_PRIMARY_DEVICE = 0x00000004;
  const results: Win32ActiveDisplay[] = [];

  for (let i = 0; i < 64; i++) {
    const dd = Buffer.alloc(840);
    dd.writeUInt32LE(840, 0);
    if (!EnumDisplayDevicesWFn(null, i, dd, 0)) break;
    const stateFlags = dd.readUInt32LE(324);
    if ((stateFlags & DISPLAY_DEVICE_ATTACHED_TO_DESKTOP) === 0) continue;

    const deviceName = readUtf16Z(dd, 4, 64);
    const deviceString = readUtf16Z(dd, 68, 256);
    if (!deviceName) continue;

    const dm = Buffer.alloc(220);
    dm.writeUInt16LE(220, 68);
    if (!EnumDisplaySettingsWFn(deviceName, 0xffffffff, dm)) continue;

    const x = dm.readInt32LE(76);
    const y = dm.readInt32LE(80);
    const orientation = dm.readUInt32LE(84);
    const width = dm.readUInt32LE(172);
    const height = dm.readUInt32LE(176);
    const refreshRate = dm.readUInt32LE(184) || 60;
    const isPrimary = (stateFlags & DISPLAY_DEVICE_PRIMARY_DEVICE) !== 0 || (x === 0 && y === 0);

    let monitorName = '';
    const monDd = Buffer.alloc(840);
    monDd.writeUInt32LE(840, 0);
    if (EnumDisplayDevicesWFn(deviceName, 0, monDd, 0)) {
      monitorName = readUtf16Z(monDd, 68, 256);
    }

    results.push({
      deviceName,
      deviceString,
      monitorName,
      x,
      y,
      width,
      height,
      refreshRate,
      orientation,
      isPrimary,
      stateFlags,
    });
  }

  return results.sort((a, b) => {
    if (a.isPrimary !== b.isPrimary) return a.isPrimary ? -1 : 1;
    const na = parseInt(a.deviceName.replace(/\D+/g, ''), 10) || 0;
    const nb = parseInt(b.deviceName.replace(/\D+/g, ''), 10) || 0;
    return na - nb;
  });
}

export function getWin32CursorPos(): { x: number; y: number } | null {
  if (!initWin32() || !GetCursorPosFn) return null;
  const buf = Buffer.alloc(8);
  if (!GetCursorPosFn(buf)) return null;
  return { x: buf.readInt32LE(0), y: buf.readInt32LE(4) };
}

export function setWin32CursorPos(x: number, y: number): boolean {
  if (!initWin32() || !SetCursorPosFn) return false;
  return SetCursorPosFn(Math.round(x), Math.round(y));
}

/**
 * Sets a real Windows OS virtual monitor (e.g. \\.\DISPLAY65) to the closest supported
 * crisp resolution matching the connected device (e.g. 1920x1080, 2560x1440, 2560x1600, 1080x1920).
 */
export function setWindowsDisplayResolution(
  deviceName: string,
  desiredWidth: number,
  desiredHeight: number
): { ok: boolean; width: number; height: number; refreshRate: number } {
  if (!initWin32() || !EnumDisplaySettingsWFn || !ChangeDisplaySettingsExWFn || !deviceName) {
    return { ok: false, width: desiredWidth, height: desiredHeight, refreshRate: 60 };
  }
  try {
    const curMode = Buffer.alloc(220);
    curMode.writeUInt16LE(220, 68);
    if (!EnumDisplaySettingsWFn(deviceName, 0xffffffff, curMode)) {
      return { ok: false, width: desiredWidth, height: desiredHeight, refreshRate: 60 };
    }
    const curW = curMode.readUInt32LE(172);
    const curH = curMode.readUInt32LE(176);
    const curHz = curMode.readUInt32LE(184) || 60;

    // Cap target at 2560x1600 for crisp 60fps real-time H.264 streaming
    const wantPortrait = desiredHeight > desiredWidth;
    const targetW = wantPortrait ? Math.min(1600, Math.max(720, desiredWidth)) : Math.min(2560, Math.max(1280, desiredWidth));
    const targetH = wantPortrait ? Math.min(2560, Math.max(1280, desiredHeight)) : Math.min(1600, Math.max(720, desiredHeight));
    const targetAspect = targetW / Math.max(1, targetH);

    let bestBuf: Buffer | null = null;
    let bestScore = Number.POSITIVE_INFINITY;
    let bestW = curW;
    let bestH = curH;
    let bestHz = curHz;

    for (let i = 0; i < 400; i++) {
      const m = Buffer.alloc(220);
      m.writeUInt16LE(220, 68);
      if (!EnumDisplaySettingsWFn(deviceName, i, m)) break;
      const w = m.readUInt32LE(172);
      const h = m.readUInt32LE(176);
      const bpp = m.readUInt32LE(168);
      const hz = m.readUInt32LE(184) || 60;
      if (bpp < 32 || w < 720 || h < 720 || w > 2560 || h > 2560) continue;
      if ((h > w) !== wantPortrait) continue;
      const aspectDiff = Math.abs(w / Math.max(1, h) - targetAspect);
      const sizeDiff = (Math.abs(w - targetW) + Math.abs(h - targetH)) / 2000;
      const hzPenalty = hz === 60 ? 0 : Math.abs(hz - 60) * 0.01;
      const score = aspectDiff * 4 + sizeDiff + hzPenalty;
      if (score < bestScore) {
        bestScore = score;
        bestBuf = m;
        bestW = w;
        bestH = h;
        bestHz = hz;
      }
    }

    if (!bestBuf || (bestW === curW && bestH === curH)) {
      return { ok: true, width: curW, height: curH, refreshRate: curHz };
    }

    const curPosX = curMode.readInt32LE(76);
    const curPosY = curMode.readInt32LE(80);
    const DM_POSITION = 0x00000020;
    const DM_PELSWIDTH = 0x00080000;
    const DM_PELSHEIGHT = 0x00100000;
    const DM_DISPLAYFREQUENCY = 0x00400000;
    const curFields = bestBuf.readUInt32LE(72);
    bestBuf.writeUInt32LE((curFields | DM_POSITION | DM_PELSWIDTH | DM_PELSHEIGHT | DM_DISPLAYFREQUENCY) >>> 0, 72);
    bestBuf.writeInt32LE(curPosX, 76);
    bestBuf.writeInt32LE(curPosY, 80);
    const rc = ChangeDisplaySettingsExWFn(deviceName, bestBuf, null, 0x00000001, null); // CDS_UPDATEREGISTRY
    return {
      ok: rc === 0,
      width: rc === 0 ? bestW : curW,
      height: rc === 0 ? bestH : curH,
      refreshRate: rc === 0 ? bestHz : curHz,
    };
  } catch {
    return { ok: false, width: desiredWidth, height: desiredHeight, refreshRate: 60 };
  }
}

export interface ScreenBounds {
  width: number;
  height: number;
  virtualX: number;
  virtualY: number;
  virtualWidth: number;
  virtualHeight: number;
}

export function getScreenBounds(): ScreenBounds {
  if (!initWin32() || !GetSystemMetricsFn) {
    return { width: 1920, height: 1080, virtualX: 0, virtualY: 0, virtualWidth: 1920, virtualHeight: 1080 };
  }
  const width = GetSystemMetricsFn(SM_CXSCREEN) || 1920;
  const height = GetSystemMetricsFn(SM_CYSCREEN) || 1080;
  const virtualX = GetSystemMetricsFn(SM_XVIRTUALSCREEN) || 0;
  const virtualY = GetSystemMetricsFn(SM_YVIRTUALSCREEN) || 0;
  const virtualWidth = GetSystemMetricsFn(SM_CXVIRTUALSCREEN) || width;
  const virtualHeight = GetSystemMetricsFn(SM_CYVIRTUALSCREEN) || height;
  return { width, height, virtualX, virtualY, virtualWidth, virtualHeight };
}

export function getInputStructSize(): number {
  return INPUT_SIZE;
}

function sendMouse(dx: number, dy: number, mouseData: number, dwFlags: number): void {
  if (!initWin32() || !SendInputMouse) return;
  SendInputMouse(
    1,
    [
      {
        type: INPUT_MOUSE,
        _pad0: 0,
        dx: Math.round(dx),
        dy: Math.round(dy),
        mouseData: mouseData >>> 0,
        dwFlags: dwFlags >>> 0,
        time: 0,
        _pad1: 0,
        dwExtraInfo: 0,
      },
    ],
    INPUT_SIZE
  );
}

function sendKey(wVk: number, wScan: number, dwFlags: number): void {
  if (!initWin32() || !SendInputKeybd) return;
  SendInputKeybd(
    1,
    [
      {
        type: INPUT_KEYBOARD,
        _pad0: 0,
        wVk,
        wScan,
        dwFlags: dwFlags >>> 0,
        time: 0,
        _pad1: 0,
        dwExtraInfo: 0,
        _padEnd: 0,
      },
    ],
    INPUT_SIZE
  );
}

export interface InputTargetRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

export function moveMouseNormalized(nx: number, ny: number, targetRect?: InputTargetRect): void {
  if (!initWin32()) return;
  const clampedX = Math.max(0, Math.min(1, nx));
  const clampedY = Math.max(0, Math.min(1, ny));
  const bounds = getScreenBounds();
  const originX = targetRect ? targetRect.x : 0;
  const originY = targetRect ? targetRect.y : 0;
  const width = targetRect ? Math.max(1, targetRect.width) : bounds.width;
  const height = targetRect ? Math.max(1, targetRect.height) : bounds.height;
  const px = Math.round(originX + clampedX * (width - 1));
  const py = Math.round(originY + clampedY * (height - 1));
  if (SetCursorPosFn) {
    SetCursorPosFn(px, py);
  } else {
    const absX = Math.round((clampedX * 65535));
    const absY = Math.round((clampedY * 65535));
    sendMouse(absX, absY, 0, MOUSEEVENTF_MOVE | MOUSEEVENTF_ABSOLUTE);
  }
}

export function moveMouseRelative(dx: number, dy: number): void {
  if (!initWin32()) return;
  if (dx === 0 && dy === 0) return;
  sendMouse(Math.round(dx), Math.round(dy), 0, MOUSEEVENTF_MOVE);
}

/**
 * Ultra-fast (<0.02ms) Win32 cursor shape probe: returns true when the live Windows cursor under
 * the pointer is IDC_IBEAM (selectable text in Chrome, Antigravity, VS Code, Notepad, Word, PDF, etc.).
 */
export function isWin32CursorIBeam(): boolean {
  if (!initWin32() || !GetCursorInfoFn || !LoadCursorWFn) return false;
  try {
    if (cachedIBeamCursorHandle === null) {
      const h = LoadCursorWFn(0, 32513); // IDC_IBEAM
      cachedIBeamCursorHandle = typeof h === 'bigint' ? h : BigInt(h || 0);
    }
    if (!cachedIBeamCursorHandle || cachedIBeamCursorHandle === 0n) return false;
    // x64 CURSORINFO layout: cbSize(4) + flags(4) + hCursor(8) + ptScreenPos(8) = 24 bytes
    const buf = Buffer.alloc(24);
    buf.writeUInt32LE(24, 0);
    if (!GetCursorInfoFn(buf)) return false;
    const hCursor = buf.readBigUInt64LE(8);
    return hCursor !== 0n && hCursor === cachedIBeamCursorHandle;
  } catch {
    return false;
  }
}

export function mouseButton(
  button: 'left' | 'right' | 'middle',
  action: 'down' | 'up' | 'click' | 'dblclick' | 'word_select_down',
  nx?: number,
  ny?: number,
  targetRect?: InputTargetRect
): void {
  if (!initWin32()) return;
  if (typeof nx === 'number' && typeof ny === 'number' && nx >= 0 && ny >= 0) {
    moveMouseNormalized(nx, ny, targetRect);
  }
  const downFlag =
    button === 'right' ? MOUSEEVENTF_RIGHTDOWN : button === 'middle' ? MOUSEEVENTF_MIDDLEDOWN : MOUSEEVENTF_LEFTDOWN;
  const upFlag =
    button === 'right' ? MOUSEEVENTF_RIGHTUP : button === 'middle' ? MOUSEEVENTF_MIDDLEUP : MOUSEEVENTF_LEFTUP;

  if (action === 'down') {
    sendMouse(0, 0, 0, downFlag);
  } else if (action === 'up') {
    sendMouse(0, 0, 0, upFlag);
  } else if (action === 'click') {
    sendMouse(0, 0, 0, downFlag);
    sendMouse(0, 0, 0, upFlag);
  } else if (action === 'dblclick') {
    sendMouse(0, 0, 0, downFlag);
    sendMouse(0, 0, 0, upFlag);
    sendMouse(0, 0, 0, downFlag);
    sendMouse(0, 0, 0, upFlag);
  } else if (action === 'word_select_down') {
    // Authentic Android-style Long-Press Word Selection (Windows Double-Click-and-Hold):
    // Immediately highlights the word under the finger AND holds Left Mouse Button down so sliding expands selection!
    sendMouse(0, 0, 0, MOUSEEVENTF_LEFTDOWN);
    sendMouse(0, 0, 0, MOUSEEVENTF_LEFTUP);
    sendMouse(0, 0, 0, MOUSEEVENTF_LEFTDOWN);
  }
}

export function mouseScroll(
  dx: number,
  dy: number,
  nx?: number,
  ny?: number,
  targetRect?: InputTargetRect
): void {
  if (!initWin32()) return;
  if (typeof nx === 'number' && typeof ny === 'number' && nx >= 0 && ny >= 0) {
    moveMouseNormalized(nx, ny, targetRect);
  }
  if (dy !== 0) {
    const wheelDelta = Math.round(dy * 120);
    sendMouse(0, 0, wheelDelta, MOUSEEVENTF_WHEEL);
  }
  if (dx !== 0) {
    const hDelta = Math.round(dx * 120);
    sendMouse(0, 0, hDelta, MOUSEEVENTF_HWHEEL);
  }
}

const KEY_TO_VK: Record<string, { vk: number; ext?: boolean }> = {
  Backspace: { vk: 0x08 },
  Tab: { vk: 0x09 },
  Enter: { vk: 0x0d },
  Shift: { vk: 0x10 },
  ShiftLeft: { vk: 0xa0 },
  ShiftRight: { vk: 0xa1 },
  Control: { vk: 0x11 },
  ControlLeft: { vk: 0xa2 },
  ControlRight: { vk: 0xa3, ext: true },
  Alt: { vk: 0x12 },
  AltLeft: { vk: 0xa4 },
  AltRight: { vk: 0xa5, ext: true },
  Pause: { vk: 0x13 },
  CapsLock: { vk: 0x14 },
  Escape: { vk: 0x1b },
  Space: { vk: 0x20 },
  ' ': { vk: 0x20 },
  PageUp: { vk: 0x21, ext: true },
  PageDown: { vk: 0x22, ext: true },
  End: { vk: 0x23, ext: true },
  Home: { vk: 0x24, ext: true },
  ArrowLeft: { vk: 0x25, ext: true },
  ArrowUp: { vk: 0x26, ext: true },
  ArrowRight: { vk: 0x27, ext: true },
  ArrowDown: { vk: 0x28, ext: true },
  PrintScreen: { vk: 0x2c, ext: true },
  Insert: { vk: 0x2d, ext: true },
  Delete: { vk: 0x2e, ext: true },
  Meta: { vk: 0x5b, ext: true },
  MetaLeft: { vk: 0x5b, ext: true },
  MetaRight: { vk: 0x5c, ext: true },
  F1: { vk: 0x70 },
  F2: { vk: 0x71 },
  F3: { vk: 0x72 },
  F4: { vk: 0x73 },
  F5: { vk: 0x74 },
  F6: { vk: 0x75 },
  F7: { vk: 0x76 },
  F8: { vk: 0x77 },
  F9: { vk: 0x78 },
  F10: { vk: 0x79 },
  F11: { vk: 0x7a },
  F12: { vk: 0x7b },
  NumLock: { vk: 0x90, ext: true },
  ScrollLock: { vk: 0x91 },
  ContextMenu: { vk: 0x5d, ext: true },
  Semicolon: { vk: 0xba },
  Equal: { vk: 0xbb },
  Comma: { vk: 0xbc },
  Minus: { vk: 0xbd },
  Period: { vk: 0xbe },
  Slash: { vk: 0xbf },
  Backquote: { vk: 0xc0 },
  BracketLeft: { vk: 0xdb },
  Backslash: { vk: 0xdc },
  BracketRight: { vk: 0xdd },
  Quote: { vk: 0xde },
  Numpad0: { vk: 0x60 },
  Numpad1: { vk: 0x61 },
  Numpad2: { vk: 0x62 },
  Numpad3: { vk: 0x63 },
  Numpad4: { vk: 0x64 },
  Numpad5: { vk: 0x65 },
  Numpad6: { vk: 0x66 },
  Numpad7: { vk: 0x67 },
  Numpad8: { vk: 0x68 },
  Numpad9: { vk: 0x69 },
  NumpadMultiply: { vk: 0x6a },
  NumpadAdd: { vk: 0x6b },
  NumpadSubtract: { vk: 0x6d },
  NumpadDecimal: { vk: 0x6e },
  NumpadDivide: { vk: 0x6f, ext: true },
  NumpadEnter: { vk: 0x0d, ext: true },
  VolumeMute: { vk: 0xad },
  VolumeDown: { vk: 0xae },
  VolumeUp: { vk: 0xaf },
  MediaTrackNext: { vk: 0xb0 },
  MediaTrackPrevious: { vk: 0xb1 },
  MediaPlayPause: { vk: 0xb3 },
};

function resolveVk(code?: string, key?: string): { vk: number; ext?: boolean } | null {
  if (code && KEY_TO_VK[code]) return KEY_TO_VK[code];
  if (key && KEY_TO_VK[key]) return KEY_TO_VK[key];
  if (code && code.startsWith('Key') && code.length === 4) {
    return { vk: code.charCodeAt(3) }; // 'A'..'Z' == 0x41..0x5A
  }
  if (code && code.startsWith('Digit') && code.length === 6) {
    return { vk: code.charCodeAt(5) }; // '0'..'9' == 0x30..0x39
  }
  if (key && key.length === 1) {
    const ch = key.toUpperCase().charCodeAt(0);
    if ((ch >= 0x30 && ch <= 0x39) || (ch >= 0x41 && ch <= 0x5a)) {
      return { vk: ch };
    }
  }
  return null;
}

export function keyEvent(
  action: 'down' | 'up' | 'press',
  code?: string,
  key?: string,
  modifiers?: { ctrl?: boolean; alt?: boolean; shift?: boolean; meta?: boolean }
): void {
  if (!initWin32()) return;
  const resolved = resolveVk(code, key);
  if (!resolved) {
    if (action !== 'up' && key && key.length === 1) {
      typeUnicodeText(key);
    }
    return;
  }

  const extFlag = resolved.ext ? KEYEVENTF_EXTENDEDKEY : 0;
  const pressModifiers = () => {
    if (modifiers?.ctrl) sendKey(0x11, 0, 0);
    if (modifiers?.alt) sendKey(0x12, 0, 0);
    if (modifiers?.shift) sendKey(0x10, 0, 0);
    if (modifiers?.meta) sendKey(0x5b, 0, KEYEVENTF_EXTENDEDKEY);
  };
  const releaseModifiers = () => {
    if (modifiers?.meta) sendKey(0x5b, 0, KEYEVENTF_EXTENDEDKEY | KEYEVENTF_KEYUP);
    if (modifiers?.shift) sendKey(0x10, 0, KEYEVENTF_KEYUP);
    if (modifiers?.alt) sendKey(0x12, 0, KEYEVENTF_KEYUP);
    if (modifiers?.ctrl) sendKey(0x11, 0, KEYEVENTF_KEYUP);
  };

  if (action === 'down') {
    sendKey(resolved.vk, 0, extFlag);
  } else if (action === 'up') {
    sendKey(resolved.vk, 0, extFlag | KEYEVENTF_KEYUP);
  } else {
    pressModifiers();
    sendKey(resolved.vk, 0, extFlag);
    sendKey(resolved.vk, 0, extFlag | KEYEVENTF_KEYUP);
    releaseModifiers();
  }
}

export function typeUnicodeText(text: string): void {
  if (!initWin32() || !SendInputKeybd || !text) return;
  const inputs: unknown[] = [];
  for (let i = 0; i < text.length; i++) {
    const unit = text.charCodeAt(i);
    if (unit === 10) {
      inputs.push(
        { type: INPUT_KEYBOARD, _pad0: 0, wVk: 0x0d, wScan: 0, dwFlags: 0, time: 0, _pad1: 0, dwExtraInfo: 0, _padEnd: 0 },
        { type: INPUT_KEYBOARD, _pad0: 0, wVk: 0x0d, wScan: 0, dwFlags: KEYEVENTF_KEYUP, time: 0, _pad1: 0, dwExtraInfo: 0, _padEnd: 0 }
      );
    } else {
      inputs.push(
        { type: INPUT_KEYBOARD, _pad0: 0, wVk: 0, wScan: unit, dwFlags: KEYEVENTF_UNICODE, time: 0, _pad1: 0, dwExtraInfo: 0, _padEnd: 0 },
        { type: INPUT_KEYBOARD, _pad0: 0, wVk: 0, wScan: unit, dwFlags: KEYEVENTF_UNICODE | KEYEVENTF_KEYUP, time: 0, _pad1: 0, dwExtraInfo: 0, _padEnd: 0 }
      );
    }
  }
  if (inputs.length > 0) {
    SendInputKeybd(inputs.length, inputs, INPUT_SIZE);
  }
}

export function applyTextDelta(deleteBefore: number, text: string): void {
  const count = Math.max(0, Math.min(64, Math.floor(deleteBefore || 0)));
  for (let i = 0; i < count; i++) {
    keyEvent('press', 'Backspace', 'Backspace');
  }
  if (text) {
    typeUnicodeText(text);
  }
}

export function triggerWinShortcut(shortcut: string): void {
  switch (shortcut) {
    case 'copy':
      keyEvent('press', 'KeyC', 'c', { ctrl: true });
      break;
    case 'paste':
      keyEvent('press', 'KeyV', 'v', { ctrl: true });
      break;
    case 'cut':
      keyEvent('press', 'KeyX', 'x', { ctrl: true });
      break;
    case 'undo':
      keyEvent('press', 'KeyZ', 'z', { ctrl: true });
      break;
    case 'redo':
      keyEvent('press', 'KeyY', 'y', { ctrl: true });
      break;
    case 'select_all':
      keyEvent('press', 'KeyA', 'a', { ctrl: true });
      break;
    case 'alt_tab':
      keyEvent('press', 'Tab', 'Tab', { alt: true });
      break;
    case 'win':
      keyEvent('press', 'MetaLeft', 'Meta');
      break;
    case 'desktop':
      keyEvent('press', 'KeyD', 'd', { meta: true });
      break;
    case 'task_manager':
      keyEvent('press', 'Escape', 'Escape', { ctrl: true, shift: true });
      break;
    case 'esc':
      keyEvent('press', 'Escape', 'Escape');
      break;
    case 'close':
      keyEvent('press', 'F4', 'F4', { alt: true });
      break;
    case 'explorer':
      keyEvent('press', 'KeyE', 'e', { meta: true });
      break;
    case 'settings':
      keyEvent('press', 'KeyI', 'i', { meta: true });
      break;
    case 'lock':
      keyEvent('press', 'KeyL', 'l', { meta: true });
      break;
    case 'screenshot':
      keyEvent('press', 'KeyS', 's', { meta: true, shift: true });
      break;
    default:
      break;
  }
}

// ===== REAL WINDOWS COREAUDIO MASTER SYSTEM VOLUME (IAudioEndpointVolume) =====
export interface SystemVolumeState {
  level: number; // 0..100
  muted: boolean;
  ok: boolean;
}

export interface WindowsFocusedTextSnapshot {
  active: boolean;
  hasText: boolean;
  isPassword: boolean;
  explicitReadOnly?: boolean;
  text: string;
  selStart: number;
  selEnd: number;
  rectLeft: number;
  rectTop: number;
  rectRight: number;
  rectBottom: number;
}

const CORE_AUDIO_PS_SCRIPT = `
Add-Type -TypeDefinition @"
using System;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.RegularExpressions;
[StructLayout(LayoutKind.Sequential)]
public struct DUO_POINT { public int X, Y; }
[StructLayout(LayoutKind.Sequential)]
public struct DUO_RECT { public int Left, Top, Right, Bottom; }
[StructLayout(LayoutKind.Sequential)]
public struct DUO_CURSORINFO {
  public int cbSize;
  public int flags;
  public IntPtr hCursor;
  public DUO_POINT ptScreenPos;
}
[StructLayout(LayoutKind.Sequential)]
public struct DUO_GUITHREADINFO {
  public int cbSize;
  public int flags;
  public IntPtr hwndActive;
  public IntPtr hwndFocus;
  public IntPtr hwndCapture;
  public IntPtr hwndMenuOwner;
  public IntPtr hwndMoveSize;
  public IntPtr hwndCaret;
  public DUO_RECT rcCaret;
}
public static class DuoGuiCaret {
  [DllImport("user32.dll")]
  private static extern bool GetGUIThreadInfo(uint idThread, ref DUO_GUITHREADINFO lpgui);
  [DllImport("user32.dll")]
  private static extern bool GetCursorPos(out DUO_POINT pt);
  [DllImport("user32.dll")]
  private static extern bool GetCursorInfo(ref DUO_CURSORINFO pci);
  [DllImport("user32.dll")]
  private static extern IntPtr LoadCursor(IntPtr hInstance, int lpCursorName);
  [DllImport("user32.dll")]
  private static extern bool ClientToScreen(IntPtr hWnd, ref DUO_POINT pt);
  [DllImport("user32.dll")]
  private static extern int GetSystemMetrics(int nIndex);
  [DllImport("user32.dll")]
  private static extern bool SetProcessDpiAwarenessContext(IntPtr value);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)]
  private static extern IntPtr SendMessageW(IntPtr hWnd, uint Msg, ref int wParam, ref int lParam);
  private static IntPtr _ibeamCursor = IntPtr.Zero;
  public static void EnablePerMonitorDpi() {
    try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch {}
  }
  public static bool IsIBeamCursor() {
    try {
      if (_ibeamCursor == IntPtr.Zero) _ibeamCursor = LoadCursor(IntPtr.Zero, 32513); // IDC_IBEAM
      var ci = new DUO_CURSORINFO();
      ci.cbSize = Marshal.SizeOf(typeof(DUO_CURSORINFO));
      if (!GetCursorInfo(ref ci)) return false;
      return ci.hCursor != IntPtr.Zero && _ibeamCursor != IntPtr.Zero && ci.hCursor == _ibeamCursor;
    } catch {}
    return false;
  }
  public static int[] GetScreenMetrics() {
    int w = GetSystemMetrics(0);
    int h = GetSystemMetrics(1);
    return new int[] { 0, 0, w > 0 ? w : 1920, h > 0 ? h : 1080 };
  }
  public static int[] GetCaretScreenRect() {
    try {
      var info = new DUO_GUITHREADINFO();
      info.cbSize = Marshal.SizeOf(typeof(DUO_GUITHREADINFO));
      if (!GetGUIThreadInfo(0, ref info) || info.hwndCaret == IntPtr.Zero) return null;
      if (info.rcCaret.Bottom <= info.rcCaret.Top) return null;
      var tl = new DUO_POINT { X = info.rcCaret.Left, Y = info.rcCaret.Top };
      var br = new DUO_POINT { X = Math.Max(info.rcCaret.Right, info.rcCaret.Left + 2), Y = info.rcCaret.Bottom };
      if (!ClientToScreen(info.hwndCaret, ref tl) || !ClientToScreen(info.hwndCaret, ref br)) return null;
      return new int[] { tl.X, tl.Y, br.X, br.Y };
    } catch {}
    return null;
  }
  public static int[] GetWin32EditSelection() {
    try {
      var info = new DUO_GUITHREADINFO();
      info.cbSize = Marshal.SizeOf(typeof(DUO_GUITHREADINFO));
      if (!GetGUIThreadInfo(0, ref info) || info.hwndFocus == IntPtr.Zero) return null;
      int s = 0, e = 0;
      SendMessageW(info.hwndFocus, 0x00B0, ref s, ref e); // EM_GETSEL
      if (s >= 0 && e >= s && e <= 65535) return new int[] { s, e };
    } catch {}
    return null;
  }
  public static DUO_POINT CursorPos() {
    DUO_POINT pt;
    GetCursorPos(out pt);
    return pt;
  }
  public static bool HasActiveCaret() {
    var info = new DUO_GUITHREADINFO();
    info.cbSize = Marshal.SizeOf(typeof(DUO_GUITHREADINFO));
    if (!GetGUIThreadInfo(0, ref info)) return false;
    return info.hwndCaret != IntPtr.Zero && (info.rcCaret.Bottom > info.rcCaret.Top);
  }
  public static bool HasCaretNear(int px, int py, int maxDist) {
    var info = new DUO_GUITHREADINFO();
    info.cbSize = Marshal.SizeOf(typeof(DUO_GUITHREADINFO));
    if (!GetGUIThreadInfo(0, ref info)) return false;
    if (info.hwndCaret == IntPtr.Zero || info.rcCaret.Bottom <= info.rcCaret.Top) return false;
    DUO_POINT c = new DUO_POINT { X = info.rcCaret.Left, Y = (info.rcCaret.Top + info.rcCaret.Bottom) / 2 };
    if (!ClientToScreen(info.hwndCaret, ref c)) return false;
    return Math.Abs(c.X - px) <= maxDist && Math.Abs(c.Y - py) <= maxDist;
  }
}

// Native Windows COM IUIAutomation (UIAutomationCore.dll) — sees full Chromium, Electron,
// Antigravity IDE, VS Code, Chrome, Edge, WinUI 3, UWP, WPF & Win32 DOM/accessibility trees!
[ComImport, Guid("ff48dba4-60ef-4201-aa87-54103eef594e")]
public class DuoCUIAutomation {}

[ComImport, Guid("352ffba8-0973-437c-a61f-f64cafd81df9"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IDuoUiaCondition {}

[ComImport, Guid("14314595-b4bc-4055-95f2-58f2e42c9855"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IDuoUiaElementArray {
  int get_Length();
  IDuoUiaElement GetElement(int index);
}

[ComImport, Guid("4042c624-389c-4afc-a630-9df854a541fc"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IDuoUiaTreeWalker {
  IDuoUiaElement GetParentElement(IDuoUiaElement element);
  IDuoUiaElement GetFirstChildElement(IDuoUiaElement element);
  IDuoUiaElement GetLastChildElement(IDuoUiaElement element);
  IDuoUiaElement GetNextSiblingElement(IDuoUiaElement element);
  IDuoUiaElement GetPreviousSiblingElement(IDuoUiaElement element);
}

[ComImport, Guid("d22108aa-8ac5-49a5-837b-37bbb3d7591e"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IDuoUiaElement {
  void SetFocus();
  IntPtr GetRuntimeId();
  IDuoUiaElement FindFirst(int scope, IDuoUiaCondition condition);
  IDuoUiaElementArray FindAll(int scope, IDuoUiaCondition condition);
  IDuoUiaElement FindFirstBuildCache(int scope, IDuoUiaCondition condition, IntPtr cacheRequest);
  IDuoUiaElementArray FindAllBuildCache(int scope, IDuoUiaCondition condition, IntPtr cacheRequest);
  IDuoUiaElement BuildUpdatedCache(IntPtr cacheRequest);
  object GetCurrentPropertyValue(int propertyId);
  object GetCurrentPropertyValueEx(int propertyId, int ignoreDefaultValue);
  object GetCachedPropertyValue(int propertyId);
  object GetCachedPropertyValueEx(int propertyId, int ignoreDefaultValue);
  IntPtr GetCurrentPatternAs(int patternId, ref Guid riid);
  IntPtr GetCachedPatternAs(int patternId, ref Guid riid);
  [return: MarshalAs(UnmanagedType.IUnknown)] object GetCurrentPattern(int patternId);
  [return: MarshalAs(UnmanagedType.IUnknown)] object GetCachedPattern(int patternId);
  IDuoUiaElement GetCachedParent();
  IDuoUiaElementArray GetCachedChildren();
  int get_CurrentProcessId();
  int get_CurrentControlType();
  string get_CurrentLocalizedControlType();
  string get_CurrentName();
}

[ComImport, Guid("30cbe57d-d9d0-452a-ab13-7ac5ac4825ee"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
public interface IDuoUiaAutomation {
  int CompareElements(IntPtr el1, IntPtr el2);
  int CompareRuntimeIds(IntPtr r1, IntPtr r2);
  IDuoUiaElement GetRootElement();
  IDuoUiaElement ElementFromHandle(IntPtr hwnd);
  IDuoUiaElement ElementFromPoint(DUO_POINT pt);
  IDuoUiaElement GetFocusedElement();
  IDuoUiaElement GetRootElementBuildCache(IntPtr cacheRequest);
  IDuoUiaElement ElementFromHandleBuildCache(IntPtr hwnd, IntPtr cacheRequest);
  IDuoUiaElement ElementFromPointBuildCache(DUO_POINT pt, IntPtr cacheRequest);
  IDuoUiaElement GetFocusedElementBuildCache(IntPtr cacheRequest);
  IntPtr CreateTreeWalker(IDuoUiaCondition pCondition);
  IDuoUiaTreeWalker get_ControlViewWalker();
  IDuoUiaTreeWalker get_ContentViewWalker();
  IDuoUiaTreeWalker get_RawViewWalker();
  IDuoUiaCondition get_RawViewCondition();
  IDuoUiaCondition get_ControlViewCondition();
  IDuoUiaCondition get_ContentViewCondition();
  IntPtr CreateCacheRequest();
  IDuoUiaCondition CreateTrueCondition();
}

public static class DuoComUia {
  private static IDuoUiaAutomation _uia;
  private static IDuoUiaTreeWalker _walker;
  private static readonly Regex ShellClassRx = new Regex(
    "^(Shell_TrayWnd|Progman|WorkerW|MSTaskListWClass|TrayNotifyWnd|TaskListThumbnailWnd|ReBarWindow32|Start|SysListView32)$",
    RegexOptions.Compiled | RegexOptions.IgnoreCase);
  private static readonly Regex RichEditClassRx = new Regex(
    "^(RichEdit|RichEdit20|RICHEDIT50|RichEditD2DPT|_WwG|Scintilla|Edit|ConsoleWindowClass|CASCADIA_HOSTING_WINDOW_CLASS)",
    RegexOptions.Compiled | RegexOptions.IgnoreCase);

  private static bool EnsureUia() {
    if (_uia != null && _walker != null) return true;
    try {
      _uia = (IDuoUiaAutomation)(new DuoCUIAutomation());
      _walker = _uia.get_ControlViewWalker();
      return _uia != null && _walker != null;
    } catch {
      _uia = null;
      _walker = null;
      return false;
    }
  }

  private static int PropInt(IDuoUiaElement el, int id, int defVal) {
    try {
      object v = el.GetCurrentPropertyValue(id);
      if (v is int) return (int)v;
    } catch {}
    return defVal;
  }

  private static bool PropBool(IDuoUiaElement el, int id, bool defVal) {
    try {
      object v = el.GetCurrentPropertyValue(id);
      if (v is bool) return (bool)v;
    } catch {}
    return defVal;
  }

  private static string PropStr(IDuoUiaElement el, int id) {
    try {
      object v = el.GetCurrentPropertyValue(id);
      if (v is string) return (string)v;
    } catch {}
    return "";
  }

  private static double[] PropRect(IDuoUiaElement el) {
    try {
      double[] r = el.GetCurrentPropertyValue(30001) as double[];
      if (r != null && r.Length >= 4 && r[2] > 0 && r[3] > 0) return r;
    } catch {}
    return null;
  }

  private static bool PointInRect(double[] r, int px, int py, double pad) {
    if (r == null || r.Length < 4 || r[2] <= 0 || r[3] <= 0) return false;
    return px >= (r[0] - pad) && px <= (r[0] + r[2] + pad) && py >= (r[1] - pad) && py <= (r[1] + r[3] + pad);
  }

  private static bool IsShellClass(IDuoUiaElement el) {
    if (el == null) return false;
    string cls = PropStr(el, 30012);
    return cls.Length > 0 && ShellClassRx.IsMatch(cls);
  }

  private static bool IsHardNonInput(IDuoUiaElement el) {
    if (el == null) return true;
    int ct = PropInt(el, 30003, 0);
    switch (ct) {
      case 50000: // Button
      case 50002: // CheckBox
      case 50005: // Hyperlink
      case 50006: // Image
      case 50007: // ListItem
      case 50009: // Menu
      case 50010: // MenuBar
      case 50011: // MenuItem
      case 50012: // ProgressBar
      case 50013: // RadioButton
      case 50014: // ScrollBar
      case 50015: // Slider
      case 50016: // Spinner
      case 50017: // StatusBar
      case 50018: // Tab
      case 50019: // TabItem
      case 50021: // ToolBar
      case 50022: // ToolTip
      case 50024: // TreeItem
      case 50027: // Thumb
      case 50029: // DataItem
      case 50031: // SplitButton
      case 50034: // Header
      case 50035: // HeaderItem
      case 50037: // TitleBar
      case 50038: // Separator
        return true;
    }
    if (IsShellClass(el)) return true;
    return false;
  }

  private static bool IsExplicitReadOnly(IDuoUiaElement el) {
    if (el == null) return false;
    bool valAvail = PropBool(el, 30043, false);
    bool valRo = PropBool(el, 30046, false);
    if (valAvail && valRo) return true;
    string ap = PropStr(el, 30102).ToLowerInvariant();
    if (ap.IndexOf("readonly=true", StringComparison.Ordinal) >= 0) return true;
    return false;
  }

  private static bool IsElementDirectlyEditable(IDuoUiaElement el, bool isFocused) {
    if (el == null) return false;
    if (!PropBool(el, 30010, true)) return false; // IsEnabled
    int ct = PropInt(el, 30003, 0);
    bool isOff = PropBool(el, 30022, false);
    if (isOff && !(isFocused && ct == 50004)) return false;
    if (IsHardNonInput(el)) return false;

    bool valAvail = PropBool(el, 30043, false);
    bool valRo = PropBool(el, 30046, false);
    string ar = PropStr(el, 30101).ToLowerInvariant();
    string ap = PropStr(el, 30102).ToLowerInvariant();
    bool ariaRo = ap.IndexOf("readonly=true", StringComparison.Ordinal) >= 0;
    string cls = PropStr(el, 30012);

    // 1. Standard Edit / Search / Password / Input / Textarea / Monaco native-edit-context
    if (ct == 50004) {
      if (valAvail && valRo) return false;
      if (ariaRo && !valAvail) return false;
      return true;
    }

    // 2. Editable ComboBox (Antigravity "Message input" CT=50003 Val=True ro=False, Explorer/Chrome URL bar, etc.)
    if (ct == 50003) {
      if (valAvail && !valRo) return true;
      if (ap.IndexOf("multiline=true", StringComparison.Ordinal) >= 0 && !ariaRo) return true;
      return false;
    }

    // 3. Explicit ARIA editable role (textbox / searchbox / spinbutton on custom contenteditable divs)
    if (ar == "textbox" || ar == "searchbox" || ar == "spinbutton") {
      if (valAvail && valRo) return false;
      if (ariaRo) return false;
      return true;
    }

    // 4. Native RichEdit / Word / Scintilla / Windows Terminal / CMD
    if (cls.Length > 0 && RichEditClassRx.IsMatch(cls)) {
      if (valAvail && valRo) return false;
      return true;
    }

    // 5. Generic contenteditable Group/Custom/Document exposing editable ValuePattern (not read-only)
    if ((ct == 50025 || ct == 50026 || ct == 50030) && valAvail && !valRo && !ariaRo) {
      return true;
    }

    return false;
  }

  private static IDuoUiaElement FindEditableSiblingContaining(IDuoUiaElement ptEl, int px, int py) {
    if (ptEl == null || _walker == null) return null;
    try {
      IDuoUiaElement parent = _walker.GetParentElement(ptEl);
      if (parent == null) return null;
      IDuoUiaElement child = _walker.GetFirstChildElement(parent);
      int guard = 0;
      while (child != null && guard < 16) {
        guard++;
        try {
          if (IsElementDirectlyEditable(child, false)) {
            double[] r = PropRect(child);
            if (PointInRect(r, px, py, 8.0)) return child;
          }
        } catch {}
        try { child = _walker.GetNextSiblingElement(child); } catch { break; }
      }
    } catch {}
    return null;
  }

  private static string JsonEscape(string s) {
    if (string.IsNullOrEmpty(s)) return "";
    var sb = new StringBuilder(s.Length + 8);
    for (int i = 0; i < s.Length; i++) {
      char c = s[i];
      if (c == '\\\\') sb.Append("\\\\\\\\");
      else if (c == '"') sb.Append("\\\\\\"");
      else if (c == '\\n') sb.Append("\\\\n");
      else if (c == '\\r') sb.Append("\\\\r");
      else if (c == '\\t') sb.Append("\\\\t");
      else if (c < 0x20) sb.AppendFormat("\\\\u{0:x4}", (int)c);
      else sb.Append(c);
    }
    return sb.ToString();
  }

  public static string InspectJson(int px, int py, bool hasPoint, bool useCursorPoint) {
    bool active = false;
    bool hasText = false;
    bool isPassword = false;
    bool explicitReadOnly = false;
    string text = "";
    int selStart = -1;
    int selEnd = -1;
    double rL = -1.0, rT = -1.0, rR = -1.0, rB = -1.0;

    try {
      if (useCursorPoint) {
        DUO_POINT cp = DuoGuiCaret.CursorPos();
        px = cp.X;
        py = cp.Y;
        hasPoint = true;
      }

      IDuoUiaElement ptEl = null;
      IDuoUiaElement focEl = null;
      IDuoUiaElement matchedEl = null;

      if (EnsureUia()) {
        try { focEl = _uia.GetFocusedElement(); } catch {}
        if (hasPoint) {
          try { ptEl = _uia.ElementFromPoint(new DUO_POINT { X = px, Y = py }); } catch {}
        }
      }

      if (hasPoint) {
        bool hardNonInput = (ptEl != null && IsHardNonInput(ptEl));
        if (hardNonInput) {
          int ptCt = PropInt(ptEl, 30003, 0);
          // Only exception: icon/image overlay inside an active editable input box
          if (ptCt == 50006) {
            if (focEl != null && IsElementDirectlyEditable(focEl, true) && PointInRect(PropRect(focEl), px, py, 16.0)) {
              active = true;
              matchedEl = focEl;
            } else {
              IDuoUiaElement sib = FindEditableSiblingContaining(ptEl, px, py);
              if (sib != null) {
                active = true;
                matchedEl = sib;
              }
            }
          }
          if (!active) explicitReadOnly = true;
        } else {
          // 1. Check tapped element and up to 3 ancestors (inner Text/Group inside contenteditable/Edit)
          IDuoUiaElement cur = ptEl;
          for (int depth = 0; depth < 4 && cur != null && !active; depth++) {
            if (depth > 0 && IsHardNonInput(cur)) break;
            if (IsElementDirectlyEditable(cur, false)) {
              active = true;
              matchedEl = cur;
              break;
            }
            int curCt = PropInt(cur, 30003, 0);
            if (curCt == 50032) break; // Stop at Window boundary
            try { cur = _walker != null ? _walker.GetParentElement(cur) : null; } catch { break; }
          }

          // 2. Check sibling overlay (e.g. Antigravity "Ask anything, @ to mention, / for actions" placeholder Text
          //    floating directly over sibling "Message input" ComboBox!)
          if (!active && ptEl != null) {
            IDuoUiaElement sib = FindEditableSiblingContaining(ptEl, px, py);
            if (sib != null) {
              active = true;
              matchedEl = sib;
            }
          }

          // 3. Check FocusedElement (covers both normal Edit/ComboBox containing tap AND Monaco hidden textarea!)
          if (!active && focEl != null && IsElementDirectlyEditable(focEl, true)) {
            double[] fRect = PropRect(focEl);
            if (PointInRect(fRect, px, py, 18.0)) {
              active = true;
              matchedEl = focEl;
            } else {
              int fCt = PropInt(focEl, 30003, 0);
              bool tinyOrOff = (fCt == 50004) && (PropBool(focEl, 30022, false) || fRect == null || fRect[2] <= 6 || fRect[3] <= 6);
              if (tinyOrOff) {
                int fPid = PropInt(focEl, 30002, -1);
                int pPid = ptEl != null ? PropInt(ptEl, 30002, -2) : fPid;
                if (fPid > 0 && fPid == pPid) {
                  string ptCls = ptEl != null ? PropStr(ptEl, 30012).ToLowerInvariant() : "";
                  if (ptCls.IndexOf("monaco", StringComparison.Ordinal) >= 0 ||
                      ptCls.IndexOf("view-line", StringComparison.Ordinal) >= 0 ||
                      ptCls.IndexOf("editor", StringComparison.Ordinal) >= 0 ||
                      DuoGuiCaret.IsIBeamCursor()) {
                    active = true;
                    matchedEl = focEl;
                  }
                }
              }
            }
          }

          // 4. Legacy Win32 / custom-drawn blinking caret near tap point
          if (!active && DuoGuiCaret.HasCaretNear(px, py, 110) && !IsShellClass(ptEl)) {
            active = true;
          }

          // 5. Fallback IDC_IBEAM cursor ONLY when tapped element is NOT explicitly read-only
          if (!active) {
            bool ptRo = IsExplicitReadOnly(ptEl);
            if (DuoGuiCaret.IsIBeamCursor() && !ptRo) {
              active = true;
            } else if (ptRo || ptEl != null) {
              explicitReadOnly = true;
            }
          }
        }
      } else {
        // Focus-only query (no click point)
        if (focEl != null && IsElementDirectlyEditable(focEl, true)) {
          active = true;
          matchedEl = focEl;
        } else if (DuoGuiCaret.HasActiveCaret()) {
          active = true;
        } else if (DuoGuiCaret.IsIBeamCursor() && !IsExplicitReadOnly(focEl)) {
          active = true;
        } else if (IsExplicitReadOnly(focEl)) {
          explicitReadOnly = true;
        }
      }

      if (active) {
        IDuoUiaElement targetEl = matchedEl != null ? matchedEl : focEl;
        int[] scr = DuoGuiCaret.GetScreenMetrics();
        double sw = (double)scr[2];
        double sh = (double)scr[3];
        double bL = -1, bT = -1, bR = -1, bB = -1;

        int[] cRect = DuoGuiCaret.GetCaretScreenRect();
        if (cRect != null && cRect.Length == 4) {
          bL = cRect[0]; bT = cRect[1]; bR = cRect[2]; bB = cRect[3];
        }
        if (bT < 0 && targetEl != null) {
          double[] tr = PropRect(targetEl);
          if (tr != null) {
            bL = tr[0]; bT = tr[1]; bR = tr[0] + tr[2]; bB = tr[1] + tr[3];
          }
        }
        if (hasPoint && sh > 1 && (bT < 0 || ((bB - bT) > sh * 0.28))) {
          bL = Math.Max(0.0, px - 40.0);
          bR = Math.Min(sw, px + 40.0);
          bT = Math.Max(0.0, py - 18.0);
          bB = Math.Min(sh, py + 24.0);
        }
        if (bT >= 0 && sw > 1 && sh > 1) {
          rL = Math.Round(Math.Max(0.0, Math.Min(1.0, bL / sw)), 4);
          rT = Math.Round(Math.Max(0.0, Math.Min(1.0, bT / sh)), 4);
          rR = Math.Round(Math.Max(0.0, Math.Min(1.0, bR / sw)), 4);
          rB = Math.Round(Math.Max(0.0, Math.Min(1.0, bB / sh)), 4);
        }

        if (targetEl != null) {
          isPassword = PropBool(targetEl, 30019, false);
          if (!isPassword && PropBool(targetEl, 30043, false)) {
            string val = PropStr(targetEl, 30045);
            if (val != null && val.Length <= 512) {
              hasText = true;
              text = val;
              int[] ws = DuoGuiCaret.GetWin32EditSelection();
              if (ws != null && ws.Length == 2) {
                selStart = Math.Min(text.Length, Math.Max(0, ws[0]));
                selEnd = Math.Min(text.Length, Math.Max(selStart, ws[1]));
              } else {
                selStart = text.Length;
                selEnd = text.Length;
              }
            }
          }
        }
      }
    } catch {}

    return string.Format(
      System.Globalization.CultureInfo.InvariantCulture,
      "{{\\"active\\":{0},\\"hasText\\":{1},\\"isPassword\\":{2},\\"explicitReadOnly\\":{3},\\"text\\":\\"{4}\\",\\"selStart\\":{5},\\"selEnd\\":{6},\\"rectLeft\\":{7},\\"rectTop\\":{8},\\"rectRight\\":{9},\\"rectBottom\\":{10}}}",
      active ? "true" : "false",
      hasText ? "true" : "false",
      isPassword ? "true" : "false",
      explicitReadOnly ? "true" : "false",
      JsonEscape(text),
      selStart,
      selEnd,
      rL, rT, rR, rB
    );
  }
}
[Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IAudioEndpointVolume {
  int RegisterControlChangeNotify(IntPtr pNotify);
  int UnregisterControlChangeNotify(IntPtr pNotify);
  int GetChannelCount(out uint pnChannelCount);
  int SetMasterVolumeLevel(float fLevelDB, ref Guid pguidEventContext);
  int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
  int GetMasterVolumeLevel(out float pfLevelDB);
  int GetMasterVolumeLevelScalar(out float pfLevel);
  int SetChannelVolumeLevel(uint nChannel, float fLevelDB, ref Guid pguidEventContext);
  int SetChannelVolumeLevelScalar(uint nChannel, float fLevel, ref Guid pguidEventContext);
  int GetChannelVolumeLevel(uint nChannel, out float pfLevelDB);
  int GetChannelVolumeLevelScalar(uint nChannel, out float pfLevel);
  int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
  int GetMute(out bool pbMute);
}
[Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDevice {
  int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
}
[Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
interface IMMDeviceEnumerator {
  int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);
  int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppEndpoint);
}
[ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
class MMDeviceEnumeratorComObject {}
public static class DuoCoreAudio {
  private static IAudioEndpointVolume GetVol() {
    var enumerator = (IMMDeviceEnumerator)(new MMDeviceEnumeratorComObject());
    IMMDevice dev;
    Marshal.ThrowExceptionForHR(enumerator.GetDefaultAudioEndpoint(0, 1, out dev));
    var iid = typeof(IAudioEndpointVolume).GUID;
    object obj;
    Marshal.ThrowExceptionForHR(dev.Activate(ref iid, 23, IntPtr.Zero, out obj));
    return (IAudioEndpointVolume)obj;
  }
  public static string Get() {
    var v = GetVol();
    float lvl; bool muted;
    v.GetMasterVolumeLevelScalar(out lvl);
    v.GetMute(out muted);
    return ((int)Math.Round(lvl * 100.0f)) + ":" + (muted ? "1" : "0");
  }
  public static string Set(int pct) {
    var v = GetVol();
    float f = Math.Max(0f, Math.Min(1f, pct / 100.0f));
    var g = Guid.Empty;
    v.SetMasterVolumeLevelScalar(f, ref g);
    if (pct > 0) v.SetMute(false, ref g);
    return Get();
  }
  public static string SetMute(bool m) {
    var v = GetVol();
    var g = Guid.Empty;
    v.SetMute(m, ref g);
    return Get();
  }
}
"@
[DuoGuiCaret]::EnablePerMonitorDpi()

[Console]::Out.WriteLine("READY")
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  $cmd = $line.Trim()
  if ($cmd -eq "EXIT") { break }
  try {
    if ($cmd -eq "GET") {
      [Console]::Out.WriteLine("VOL:" + [DuoCoreAudio]::Get())
    } elseif ($cmd.StartsWith("SET ")) {
      $n = [int]$cmd.Substring(4)
      [Console]::Out.WriteLine("VOL:" + [DuoCoreAudio]::Set($n))
    } elseif ($cmd.StartsWith("MUTE ")) {
      $m = ($cmd.Substring(5) -eq "1")
      [Console]::Out.WriteLine("VOL:" + [DuoCoreAudio]::SetMute($m))
    } elseif ($cmd.StartsWith("CHECK_IME")) {
      $parts = $cmd.Split(' ')
      $qx = -99999; $qy = -99999; $hp = $false
      if ($parts.Length -ge 3) {
        if ([int]::TryParse($parts[1], [ref]$qx) -and [int]::TryParse($parts[2], [ref]$qy)) { $hp = $true }
      }
      $j = [DuoComUia]::InspectJson($qx, $qy, $hp, (-not $hp))
      $isAct = $j.Contains('"active":true')
      [Console]::Out.WriteLine("IME:" + $(if ($isAct) { "1" } else { "0" }))
    } elseif ($cmd -eq "GET_IME_TEXT_CURSOR") {
      $j = [DuoComUia]::InspectJson(0, 0, $false, $true)
      $b64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($j))
      [Console]::Out.WriteLine("IMETEXT:" + $b64)
    } elseif ($cmd.StartsWith("GET_IME_TEXT_NORM")) {
      $parts = $cmd.Split(' ')
      $qx = 0; $qy = 0; $hp = $false
      if ($parts.Length -ge 3) {
        $nx = 0.0; $ny = 0.0
        $okX = [double]::TryParse($parts[1], [System.Globalization.NumberStyles]::Float, [System.Globalization.CultureInfo]::InvariantCulture, [ref]$nx)
        $okY = [double]::TryParse($parts[2], [System.Globalization.NumberStyles]::Float, [System.Globalization.CultureInfo]::InvariantCulture, [ref]$ny)
        if ($okX -and $okY -and $nx -ge 0.0 -and $nx -le 1.0 -and $ny -ge 0.0 -and $ny -le 1.0) {
          $scrN = [DuoGuiCaret]::GetScreenMetrics()
          $qx = [int][Math]::Round($nx * [Math]::Max(1, $scrN[2]))
          $qy = [int][Math]::Round($ny * [Math]::Max(1, $scrN[3]))
          $hp = $true
        }
      }
      $j = [DuoComUia]::InspectJson($qx, $qy, $hp, (-not $hp))
      $b64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($j))
      [Console]::Out.WriteLine("IMETEXT:" + $b64)
    } elseif ($cmd.StartsWith("GET_IME_TEXT")) {
      $parts = $cmd.Split(' ')
      $qx = 0; $qy = 0; $hp = $false
      if ($parts.Length -ge 3) {
        if ([int]::TryParse($parts[1], [ref]$qx) -and [int]::TryParse($parts[2], [ref]$qy)) { $hp = $true }
      }
      $j = [DuoComUia]::InspectJson($qx, $qy, $hp, $false)
      $b64 = [Convert]::ToBase64String([System.Text.Encoding]::UTF8.GetBytes($j))
      [Console]::Out.WriteLine("IMETEXT:" + $b64)
    }
  } catch {
    [Console]::Out.WriteLine("ERR:" + $_.Exception.Message)
  }
}
`;

let volProc: ChildProcessWithoutNullStreams | null = null;
let volReady = false;
let volQueue: Array<{
  cmd: string;
  resolve: (st: SystemVolumeState) => void;
  resolveIme?: (active: boolean) => void;
  resolveImeSnap?: (snap: WindowsFocusedTextSnapshot) => void;
}> = [];
let volPending: {
  resolve: (st: SystemVolumeState) => void;
  resolveIme?: (active: boolean) => void;
  resolveImeSnap?: (snap: WindowsFocusedTextSnapshot) => void;
  timer: NodeJS.Timeout;
} | null = null;
let volLastState: SystemVolumeState = { level: 80, muted: false, ok: false };
let volStdoutBuf = '';

const EMPTY_IME_SNAPSHOT: WindowsFocusedTextSnapshot = {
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
};

function flushVolQueue(): void {
  if (!volReady || !volProc || volPending || volQueue.length === 0) return;
  const next = volQueue.shift()!;
  const timer = setTimeout(() => {
    if (volPending && volPending.resolve === next.resolve) {
      volPending = null;
      if (next.resolveImeSnap) next.resolveImeSnap({ ...EMPTY_IME_SNAPSHOT });
      else if (next.resolveIme) next.resolveIme(false);
      else next.resolve({ ...volLastState, ok: false });
      flushVolQueue();
    }
  }, 1500);
  volPending = {
    resolve: next.resolve,
    resolveIme: next.resolveIme,
    resolveImeSnap: next.resolveImeSnap,
    timer,
  };
  try {
    volProc.stdin.write(next.cmd + '\n');
  } catch {
    clearTimeout(timer);
    volPending = null;
    if (next.resolveImeSnap) next.resolveImeSnap({ ...EMPTY_IME_SNAPSHOT });
    else if (next.resolveIme) next.resolveIme(false);
    else next.resolve({ ...volLastState, ok: false });
  }
}

let volScriptPath: string | null = null;

function ensureVolHelper(): boolean {
  if (process.platform !== 'win32') return false;
  if (volProc && !volProc.killed) return true;
  try {
    volReady = false;
    volStdoutBuf = '';
    // Write to a temp .ps1 file instead of -EncodedCommand so Windows' 32KB CreateProcess limit
    // is NEVER hit regardless of COM/UIA helper size!
    const scriptFile = path.join(os.tmpdir(), `duo-win32-helper-${process.pid}.ps1`);
    fs.writeFileSync(scriptFile, '\uFEFF' + CORE_AUDIO_PS_SCRIPT, 'utf8');
    volScriptPath = scriptFile;
    const proc = spawn(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', scriptFile],
      {
        windowsHide: true,
        stdio: ['pipe', 'pipe', 'pipe'],
      }
    );
    volProc = proc;
    proc.stderr.on('data', (chunk: Buffer) => {
      const msg = chunk.toString('utf8').trim();
      if (msg) console.warn('[Win32Helper stderr]', msg.slice(0, 400));
    });
    proc.stdout.on('data', (chunk: Buffer) => {
      volStdoutBuf += chunk.toString('utf8');
      let nl = volStdoutBuf.indexOf('\n');
      while (nl >= 0) {
        const line = volStdoutBuf.slice(0, nl).trim();
        volStdoutBuf = volStdoutBuf.slice(nl + 1);
        if (line === 'READY') {
          volReady = true;
          flushVolQueue();
        } else if (line.startsWith('IMETEXT:') && volPending) {
          let snap: WindowsFocusedTextSnapshot = { ...EMPTY_IME_SNAPSHOT };
          try {
            const rawJson = Buffer.from(line.slice(8).trim(), 'base64').toString('utf8');
            const parsed = JSON.parse(rawJson) as Partial<WindowsFocusedTextSnapshot>;
            snap = {
              active: Boolean(parsed.active),
              hasText: Boolean(parsed.hasText),
              isPassword: Boolean(parsed.isPassword),
              explicitReadOnly: Boolean(parsed.explicitReadOnly),
              text: typeof parsed.text === 'string' ? parsed.text : '',
              selStart: typeof parsed.selStart === 'number' ? parsed.selStart : -1,
              selEnd: typeof parsed.selEnd === 'number' ? parsed.selEnd : -1,
              rectLeft: typeof parsed.rectLeft === 'number' ? parsed.rectLeft : -1,
              rectTop: typeof parsed.rectTop === 'number' ? parsed.rectTop : -1,
              rectRight: typeof parsed.rectRight === 'number' ? parsed.rectRight : -1,
              rectBottom: typeof parsed.rectBottom === 'number' ? parsed.rectBottom : -1,
            };
          } catch {
            // keep empty snapshot
          }
          const cur = volPending;
          clearTimeout(cur.timer);
          volPending = null;
          if (cur.resolveImeSnap) cur.resolveImeSnap(snap);
          else if (cur.resolveIme) cur.resolveIme(snap.active);
          else cur.resolve(volLastState);
          flushVolQueue();
        } else if (line.startsWith('IME:') && volPending) {
          const active = line.slice(4).trim() === '1';
          const cur = volPending;
          clearTimeout(cur.timer);
          volPending = null;
          if (cur.resolveImeSnap) cur.resolveImeSnap({ ...EMPTY_IME_SNAPSHOT, active });
          else if (cur.resolveIme) cur.resolveIme(active);
          else cur.resolve(volLastState);
          flushVolQueue();
        } else if (line.startsWith('VOL:') && volPending) {
          const parts = line.slice(4).split(':');
          const level = Math.max(0, Math.min(100, parseInt(parts[0] || '80', 10) || 0));
          const muted = parts[1] === '1';
          volLastState = { level, muted, ok: true };
          const cur = volPending;
          clearTimeout(cur.timer);
          volPending = null;
          if (cur.resolveImeSnap) cur.resolveImeSnap({ ...EMPTY_IME_SNAPSHOT });
          else if (cur.resolveIme) cur.resolveIme(false);
          else cur.resolve(volLastState);
          flushVolQueue();
        } else if (line.startsWith('ERR:') && volPending) {
          const cur = volPending;
          clearTimeout(cur.timer);
          volPending = null;
          if (cur.resolveImeSnap) cur.resolveImeSnap({ ...EMPTY_IME_SNAPSHOT });
          else if (cur.resolveIme) cur.resolveIme(false);
          else cur.resolve({ ...volLastState, ok: false });
          flushVolQueue();
        }
        nl = volStdoutBuf.indexOf('\n');
      }
    });
    proc.on('exit', () => {
      if (volProc === proc) {
        volProc = null;
        volReady = false;
      }
    });
    return true;
  } catch {
    return false;
  }
}

export function warmUpWin32Helper(): void {
  ensureVolHelper();
}

export function getWindowsTextInputFocused(screenX?: number, screenY?: number): Promise<boolean> {
  if (!ensureVolHelper()) return Promise.resolve(false);
  const cmd =
    typeof screenX === 'number' && typeof screenY === 'number' && Number.isFinite(screenX) && Number.isFinite(screenY)
      ? `CHECK_IME ${Math.round(screenX)} ${Math.round(screenY)}`
      : 'CHECK_IME';
  return new Promise((resolve) => {
    // Coalesce pending CHECK_IME queries so rapid clicks never queue up
    volQueue = volQueue.filter((q) => !q.cmd.startsWith('CHECK_IME'));
    volQueue.push({
      cmd,
      resolve: () => resolve(false),
      resolveIme: resolve,
    });
    flushVolQueue();
  });
}

export function getWindowsFocusedTextSnapshot(
  screenX?: number,
  screenY?: number,
  normalized = false,
  useCursorPos = false
): Promise<WindowsFocusedTextSnapshot> {
  if (!ensureVolHelper()) return Promise.resolve({ ...EMPTY_IME_SNAPSHOT });
  const hasCoords =
    typeof screenX === 'number' && typeof screenY === 'number' && Number.isFinite(screenX) && Number.isFinite(screenY);
  const cmd = useCursorPos
    ? 'GET_IME_TEXT_CURSOR'
    : hasCoords
      ? normalized
        ? `GET_IME_TEXT_NORM ${screenX.toFixed(4)} ${screenY.toFixed(4)}`
        : `GET_IME_TEXT ${Math.round(screenX)} ${Math.round(screenY)}`
      : 'GET_IME_TEXT';
  return new Promise((resolve) => {
    volQueue = volQueue.filter((q) => !q.cmd.startsWith('GET_IME_TEXT'));
    volQueue.push({
      cmd,
      resolve: () => resolve({ ...EMPTY_IME_SNAPSHOT }),
      resolveImeSnap: resolve,
    });
    flushVolQueue();
  });
}

function runVolCommand(cmd: string): Promise<SystemVolumeState> {
  if (!ensureVolHelper()) return Promise.resolve({ ...volLastState, ok: false });
  return new Promise((resolve) => {
    // Coalesce queued SET commands so rapid slider drags stay instant & smooth!
    if (cmd.startsWith('SET ')) {
      volQueue = volQueue.filter((q) => !q.cmd.startsWith('SET '));
    }
    volQueue.push({ cmd, resolve });
    flushVolQueue();
  });
}

export function getWindowsMasterVolume(): Promise<SystemVolumeState> {
  return runVolCommand('GET');
}

export function setWindowsMasterVolume(level: number): Promise<SystemVolumeState> {
  const clamped = Math.max(0, Math.min(100, Math.round(level)));
  return runVolCommand(`SET ${clamped}`);
}

export function setWindowsMasterMute(muted: boolean): Promise<SystemVolumeState> {
  return runVolCommand(`MUTE ${muted ? 1 : 0}`);
}

export async function stepWindowsMasterVolume(action: 'up' | 'down' | 'mute'): Promise<SystemVolumeState> {
  const cur = await getWindowsMasterVolume();
  if (action === 'mute') {
    return setWindowsMasterMute(!cur.muted);
  }
  const delta = action === 'up' ? 5 : -5;
  return setWindowsMasterVolume(cur.level + delta);
}

export function stopWindowsVolumeHelper(): void {
  try {
    volProc?.stdin.write('EXIT\n');
    volProc?.kill();
  } catch {
    // ignore
  }
  volProc = null;
  volReady = false;
  if (volScriptPath) {
    try { fs.unlinkSync(volScriptPath); } catch { /* ignore */ }
    volScriptPath = null;
  }
}
