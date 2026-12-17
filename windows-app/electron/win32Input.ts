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
let EnumDisplaySettingsWFn: ((devName: string | null, modeNum: number, devMode: Uint8Array) => number) | null = null;
let ChangeDisplaySettingsWFn: ((devMode: Uint8Array, flags: number) => number) | null = null;
let SetWindowDisplayAffinityFn: ((hWnd: bigint, dwAffinity: number) => boolean) | null = null;

const WDA_NONE = 0x00000000;
const WDA_EXCLUDEFROMCAPTURE = 0x00000011;

function initWin32(): boolean {
  if (user32) return true;
  if (process.platform !== 'win32') return false;
  try {
    user32 = koffi.load('user32.dll');
    SendInputMouse = user32.func('uint32 __stdcall SendInput(uint32 cInputs, DUO_MOUSE_INPUT *pInputs, int cbSize)');
    SendInputKeybd = user32.func('uint32 __stdcall SendInput(uint32 cInputs, DUO_KEYBD_INPUT *pInputs, int cbSize)');
    GetSystemMetricsFn = user32.func('int __stdcall GetSystemMetrics(int nIndex)');
    SetCursorPosFn = user32.func('bool __stdcall SetCursorPos(int X, int Y)');
    EnumDisplaySettingsWFn = user32.func('int __stdcall EnumDisplaySettingsW(const str16 lpszDeviceName, uint32 iModeNum, uint8_t *lpDevMode)');
    ChangeDisplaySettingsWFn = user32.func('int __stdcall ChangeDisplaySettingsW(uint8_t *lpDevMode, uint32 dwFlags)');
    SetWindowDisplayAffinityFn = user32.func('bool __stdcall SetWindowDisplayAffinity(uintptr hWnd, uint32 dwAffinity)');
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

export function mouseButton(
  button: 'left' | 'right' | 'middle',
  action: 'down' | 'up' | 'click' | 'dblclick',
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
