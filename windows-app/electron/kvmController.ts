import { ChildProcessWithoutNullStreams, spawn } from 'child_process';
import { EventEmitter } from 'events';
import fs from 'fs';
import os from 'os';
import path from 'path';
import { duoLogger } from './duoLogger';
import { DisplayNode } from './extendedDisplay';

export type KvmButtonAction =
  | 'default'
  | 'none'
  | 'back'
  | 'home'
  | 'recents'
  | 'return_host'
  | 'next_screen'
  | 'volume_up'
  | 'volume_down'
  | 'volume_mute'
  | 'media_play_pause'
  | 'media_next'
  | 'media_prev'
  | 'screenshot'
  | 'notifications'
  | 'quick_settings'
  | 'copy'
  | 'paste'
  | 'cut'
  | 'undo'
  | 'enter';

export interface KvmButtonBinding {
  buttonId: string;
  label: string;
  action: KvmButtonAction;
  builtin?: boolean;
}

export interface KvmMouseSettings {
  pointerSpeed: number;
  scrollSpeed: number;
  bindings: KvmButtonBinding[];
}

export const DEFAULT_KVM_BUTTON_BINDINGS: KvmButtonBinding[] = [
  { buttonId: 'mouse:middle', label: 'Nút giữa (Nhấn con lăn)', action: 'home', builtin: true },
  { buttonId: 'mouse:xbutton1', label: 'Nút phụ 1 (Back / Hông trái)', action: 'back', builtin: true },
  { buttonId: 'mouse:xbutton2', label: 'Nút phụ 2 (Forward / Hông phải)', action: 'recents', builtin: true },
  { buttonId: 'mouse:tilt_left', label: 'Gạt con lăn trái (Tilt Left)', action: 'default', builtin: true },
  { buttonId: 'mouse:tilt_right', label: 'Gạt con lăn phải (Tilt Right)', action: 'default', builtin: true },
];

export function describeKvmButtonId(buttonId: string): string {
  const id = String(buttonId || '').trim().toLowerCase();
  if (id === 'mouse:middle') return 'Nút giữa (Nhấn con lăn)';
  if (id === 'mouse:xbutton1') return 'Nút phụ 1 (Back / Hông trái)';
  if (id === 'mouse:xbutton2') return 'Nút phụ 2 (Forward / Hông phải)';
  if (id === 'mouse:tilt_left') return 'Gạt con lăn trái (Tilt Left)';
  if (id === 'mouse:tilt_right') return 'Gạt con lăn phải (Tilt Right)';
  if (id.startsWith('mouse:xbutton')) {
    const n = id.replace('mouse:xbutton', '');
    return `Nút chuột phụ #${n}`;
  }
  if (id.startsWith('key:')) {
    const vk = Number(id.slice(4));
    if (vk >= 0x70 && vk <= 0x87) return `Phím ngoại vi F${vk - 0x70 + 1}`;
    if (vk === 0xa6) return 'Phím ngoại vi Browser Back';
    if (vk === 0xa7) return 'Phím ngoại vi Browser Forward';
    if (vk === 0xaa) return 'Phím ngoại vi Search';
    if (vk === 0xac) return 'Phím ngoại vi Browser Home';
    if (vk === 0xb4) return 'Phím ngoại vi Mail';
    if (vk === 0xb5) return 'Phím ngoại vi Media Select';
    if (vk === 0xb6) return 'Phím ngoại vi App 1';
    if (vk === 0xb7) return 'Phím ngoại vi App 2';
    if (vk >= 0x41 && vk <= 0x5a) return `Phím ngoại vi ${String.fromCharCode(vk)}`;
    if (vk >= 0x30 && vk <= 0x39) return `Phím ngoại vi ${String.fromCharCode(vk)}`;
    if (vk >= 0x60 && vk <= 0x69) return `Numpad ${vk - 0x60}`;
    return `Phím ngoại vi (VK 0x${vk.toString(16).toUpperCase()})`;
  }
  return buttonId;
}

export interface KvmFocusState {
  enabled: boolean;
  focusedDeviceId: string;
  cursorX: number;
  cursorY: number;
  kvmPeerIds: string[];
}

export interface KvmForwardHandlers {
  sendToPeer: (peerId: string, msg: Record<string, unknown>) => void;
  getPeerOs: (peerId: string) => 'android' | 'windows' | undefined;
  onFocusChanged?: (state: KvmFocusState) => void;
}

interface KvmRect {
  deviceId: string;
  x: number;
  y: number;
  width: number;
  height: number;
  isHost: boolean;
}

const KVM_HOOK_PS_SCRIPT = `
Add-Type -ReferencedAssemblies System.Windows.Forms,System.Drawing -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

public static class DuoKvmHook {
  private const int WH_KEYBOARD_LL = 13;
  private const int WH_MOUSE_LL = 14;
  private const int WM_MOUSEMOVE = 0x0200;
  private const int WM_LBUTTONDOWN = 0x0201;
  private const int WM_LBUTTONUP = 0x0202;
  private const int WM_RBUTTONDOWN = 0x0204;
  private const int WM_RBUTTONUP = 0x0205;
  private const int WM_MBUTTONDOWN = 0x0207;
  private const int WM_MBUTTONUP = 0x0208;
  private const int WM_MOUSEWHEEL = 0x020A;
  private const int WM_XBUTTONDOWN = 0x020B;
  private const int WM_XBUTTONUP = 0x020C;
  private const int WM_MOUSEHWHEEL = 0x020E;
  private const int WM_KEYDOWN = 0x0100;
  private const int WM_KEYUP = 0x0101;
  private const int WM_SYSKEYDOWN = 0x0104;
  private const int WM_SYSKEYUP = 0x0105;

  [StructLayout(LayoutKind.Sequential)]
  private struct POINT { public int x; public int y; }

  [StructLayout(LayoutKind.Sequential)]
  private struct MSLLHOOKSTRUCT {
    public POINT pt;
    public uint mouseData;
    public uint flags;
    public uint time;
    public IntPtr dwExtraInfo;
  }

  [StructLayout(LayoutKind.Sequential)]
  private struct KBDLLHOOKSTRUCT {
    public uint vkCode;
    public uint scanCode;
    public uint flags;
    public uint time;
    public IntPtr dwExtraInfo;
  }

  private struct RectNode {
    public string Id;
    public int X, Y, W, H;
    public bool Contains(int px, int py) {
      return px >= X && px < X + W && py >= Y && py < Y + H;
    }
  }

  private delegate IntPtr HookProc(int nCode, IntPtr wParam, IntPtr lParam);

  [DllImport("user32.dll", SetLastError = true)]
  private static extern IntPtr SetWindowsHookExW(int idHook, HookProc lpfn, IntPtr hMod, uint dwThreadId);
  [DllImport("user32.dll", SetLastError = true)]
  private static extern bool UnhookWindowsHookEx(IntPtr hhk);
  [DllImport("user32.dll")]
  private static extern IntPtr CallNextHookEx(IntPtr hhk, int nCode, IntPtr wParam, IntPtr lParam);
  [DllImport("user32.dll")]
  private static extern bool SetCursorPos(int X, int Y);
  [DllImport("user32.dll")]
  private static extern short GetAsyncKeyState(int vKey);
  [DllImport("user32.dll")]
  private static extern short GetKeyState(int nVirtKey);
  [DllImport("user32.dll")]
  private static extern int ToUnicodeEx(uint wVirtKey, uint wScanCode, byte[] lpKeyState, [Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder pwszBuff, int cchBuff, uint wFlags, IntPtr dwhkl);
  [DllImport("user32.dll")]
  private static extern IntPtr GetKeyboardLayout(uint idThread);
  [DllImport("user32.dll")]
  private static extern bool SetProcessDpiAwarenessContext(IntPtr value);
  [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
  private static extern IntPtr GetModuleHandleW(string lpModuleName);

  private static IntPtr mouseHook = IntPtr.Zero;
  private static IntPtr keyHook = IntPtr.Zero;
  private static HookProc mouseProc;
  private static HookProc keyProc;
  private static ApplicationContext appCtx;

  private static readonly object stateLock = new object();
  private static volatile bool remoteMode = false;
  private static volatile bool learnMode = false;
  private static int parkX = 640;
  private static int parkY = 360;
  private static int lastHostX = -999999;
  private static int lastHostY = -999999;
  private static long lastEdgeTickMs = 0;
  private static int edgeBumpCount = 0;
  private static string lastEdgeTargetId = null;
  private static List<RectNode> hostRects = new List<RectNode>();
  private static List<RectNode> kvmRects = new List<RectNode>();

  private static void Emit(string line) {
    try { Console.Out.WriteLine(line); Console.Out.Flush(); } catch {}
  }

  private static IntPtr MouseCallback(int nCode, IntPtr wParam, IntPtr lParam) {
    if (nCode >= 0) {
      var info = Marshal.PtrToStructure<MSLLHOOKSTRUCT>(lParam);
      if ((info.flags & 0x01) != 0) {
        return CallNextHookEx(mouseHook, nCode, wParam, lParam);
      }
      int msg = wParam.ToInt32();

      if (learnMode) {
        if (msg == WM_MBUTTONDOWN) { Emit("LEARN mouse:middle"); return (IntPtr)1; }
        if (msg == WM_MBUTTONUP)   { return (IntPtr)1; }
        if (msg == WM_XBUTTONDOWN) {
          int xb = (int)((info.mouseData >> 16) & 0xFFFF);
          Emit("LEARN mouse:xbutton" + xb);
          return (IntPtr)1;
        }
        if (msg == WM_XBUTTONUP)   { return (IntPtr)1; }
        if (msg == WM_MOUSEHWHEEL) {
          int delta = (short)((info.mouseData >> 16) & 0xFFFF);
          Emit("LEARN " + (delta < 0 ? "mouse:tilt_left" : "mouse:tilt_right"));
          return (IntPtr)1;
        }
        return CallNextHookEx(mouseHook, nCode, wParam, lParam);
      }

      if (!remoteMode) {
        if (msg == WM_MOUSEMOVE) {
          string enterId = null;
          int px = info.pt.x;
          int py = info.pt.y;
          int enterX = px;
          int enterY = py;
          lock (stateLock) {
            if (kvmRects.Count > 0) {
              RectNode? curHost = null;
              for (int i = 0; i < hostRects.Count; i++) {
                if (hostRects[i].Contains(px, py)) { curHost = hostRects[i]; break; }
              }
              if (!curHost.HasValue) {
                for (int i = 0; i < kvmRects.Count; i++) {
                  if (kvmRects[i].Contains(px, py)) {
                    enterId = kvmRects[i].Id;
                    break;
                  }
                }
                edgeBumpCount = 0;
                lastEdgeTargetId = null;
              } else {
                // Physical mouse edge-push detection when Windows OS clamps cursor at monitor border
                var h = curHost.Value;
                string edgeCandId = null;
                int candX = px;
                int candY = py;
                for (int i = 0; i < kvmRects.Count; i++) {
                  var k = kvmRects[i];
                  if (px >= h.X + h.W - 2 && Math.Abs(k.X - (h.X + h.W)) <= 24 && py >= k.Y - 16 && py < k.Y + k.H + 16 && px >= lastHostX) {
                    edgeCandId = k.Id; candX = k.X + 36; candY = Math.Max(k.Y, Math.Min(k.Y + k.H - 1, py)); break;
                  }
                  if (px <= h.X + 1 && Math.Abs((k.X + k.W) - h.X) <= 24 && py >= k.Y - 16 && py < k.Y + k.H + 16 && px <= lastHostX) {
                    edgeCandId = k.Id; candX = k.X + k.W - 36; candY = Math.Max(k.Y, Math.Min(k.Y + k.H - 1, py)); break;
                  }
                  if (py <= h.Y + 1 && Math.Abs((k.Y + k.H) - h.Y) <= 24 && px >= k.X - 16 && px < k.X + k.W + 16 && py <= lastHostY) {
                    edgeCandId = k.Id; candX = Math.Max(k.X, Math.Min(k.X + k.W - 1, px)); candY = k.Y + k.H - 36; break;
                  }
                  if (py >= h.Y + h.H - 2 && Math.Abs(k.Y - (h.Y + h.H)) <= 24 && px >= k.X - 16 && px < k.X + k.W + 16 && py >= lastHostY) {
                    edgeCandId = k.Id; candX = Math.Max(k.X, Math.Min(k.X + k.W - 1, px)); candY = k.Y + 36; break;
                  }
                }
                long nowMs = Environment.TickCount & 0x7FFFFFFF;
                if (edgeCandId != null && edgeCandId == lastEdgeTargetId && (nowMs - lastEdgeTickMs) < 420) {
                  edgeBumpCount++;
                  lastEdgeTickMs = nowMs;
                  if (edgeBumpCount >= 2) {
                    enterId = edgeCandId;
                    enterX = candX;
                    enterY = candY;
                    edgeBumpCount = 0;
                    lastEdgeTargetId = null;
                  }
                } else if (edgeCandId != null) {
                  lastEdgeTargetId = edgeCandId;
                  lastEdgeTickMs = nowMs;
                  edgeBumpCount = 1;
                } else {
                  edgeBumpCount = 0;
                  lastEdgeTargetId = null;
                }
              }
              lastHostX = px;
              lastHostY = py;
            }
          }
          if (enterId != null) {
            remoteMode = true;
            SetCursorPos(parkX, parkY);
            Emit("ENTER " + enterId + " " + enterX + " " + enterY);
            return (IntPtr)1;
          }
        }
        return CallNextHookEx(mouseHook, nCode, wParam, lParam);
      }

      // Remote KVM Mode: swallow local mouse events and stream deltas/buttons/wheel
      if (msg == WM_MOUSEMOVE) {
        int dx = info.pt.x - parkX;
        int dy = info.pt.y - parkY;
        if (dx != 0 || dy != 0) {
          SetCursorPos(parkX, parkY);
          Emit("M " + dx + " " + dy);
        }
        return (IntPtr)1;
      }
      if (msg == WM_LBUTTONDOWN) { Emit("B left down"); return (IntPtr)1; }
      if (msg == WM_LBUTTONUP)   { Emit("B left up");   return (IntPtr)1; }
      if (msg == WM_RBUTTONDOWN) { Emit("B right down"); return (IntPtr)1; }
      if (msg == WM_RBUTTONUP)   { Emit("B right up");   return (IntPtr)1; }
      if (msg == WM_MBUTTONDOWN) { Emit("B middle down"); return (IntPtr)1; }
      if (msg == WM_MBUTTONUP)   { Emit("B middle up");   return (IntPtr)1; }
      if (msg == WM_XBUTTONDOWN) {
        int xb = (int)((info.mouseData >> 16) & 0xFFFF);
        Emit("B xbutton" + xb + " down");
        return (IntPtr)1;
      }
      if (msg == WM_XBUTTONUP) {
        int xb = (int)((info.mouseData >> 16) & 0xFFFF);
        Emit("B xbutton" + xb + " up");
        return (IntPtr)1;
      }
      if (msg == WM_MOUSEWHEEL) {
        int delta = (short)((info.mouseData >> 16) & 0xFFFF);
        Emit("W 0 " + (delta / 120.0).ToString("F2", System.Globalization.CultureInfo.InvariantCulture));
        return (IntPtr)1;
      }
      if (msg == WM_MOUSEHWHEEL) {
        int delta = (short)((info.mouseData >> 16) & 0xFFFF);
        Emit("W " + (delta / 120.0).ToString("F2", System.Globalization.CultureInfo.InvariantCulture) + " 0");
        return (IntPtr)1;
      }
      return (IntPtr)1;
    }
    return CallNextHookEx(mouseHook, nCode, wParam, lParam);
  }

  private static IntPtr KeyCallback(int nCode, IntPtr wParam, IntPtr lParam) {
    if (nCode >= 0 && (remoteMode || learnMode)) {
      var info = Marshal.PtrToStructure<KBDLLHOOKSTRUCT>(lParam);
      if ((info.flags & 0x10) != 0) {
        return CallNextHookEx(keyHook, nCode, wParam, lParam);
      }
      int msg = wParam.ToInt32();
      bool isDown = (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN);
      bool isUp = (msg == WM_KEYUP || msg == WM_SYSKEYUP);
      uint vk = info.vkCode;

      if (learnMode) {
        bool isPureMod = vk == 0x10 || vk == 0x11 || vk == 0x12 || (vk >= 0xA0 && vk <= 0xA5) || vk == 0x5B || vk == 0x5C;
        if (isPureMod) return CallNextHookEx(keyHook, nCode, wParam, lParam);
        if (isDown) {
          if (vk == 0x1B) {
            learnMode = false;
            Emit("LEARN_CANCEL");
          } else {
            learnMode = false;
            Emit("LEARN key:" + vk);
          }
        }
        return (IntPtr)1;
      }

      bool ctrl = (GetAsyncKeyState(0x11) & 0x8000) != 0;
      bool alt = (GetAsyncKeyState(0x12) & 0x8000) != 0;
      bool shift = (GetAsyncKeyState(0x10) & 0x8000) != 0;
      bool meta = (GetAsyncKeyState(0x5B) & 0x8000) != 0 || (GetAsyncKeyState(0x5C) & 0x8000) != 0;

      // Failsafe: Ctrl + Alt + Home or Ctrl + Alt + Esc immediately unlocks back to Host!
      if (isDown && ctrl && alt && (vk == 0x24 || vk == 0x1B)) {
        remoteMode = false;
        Emit("ESCAPE");
        return CallNextHookEx(keyHook, nCode, wParam, lParam);
      }

      string b64 = "";
      if (isDown && !ctrl && !alt && !meta) {
        byte[] ks = new byte[256];
        if (shift) ks[0x10] = 0x80;
        if ((GetKeyState(0x14) & 0x0001) != 0) ks[0x14] = 0x01; // CapsLock
        var sb = new StringBuilder(8);
        int rc = ToUnicodeEx(vk, info.scanCode, ks, sb, sb.Capacity, 0, GetKeyboardLayout(0));
        if (rc > 0) {
          string ch = sb.ToString(0, rc);
          if (ch.Length > 0 && ch[0] >= 32) {
            b64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(ch));
          }
        }
      }
      int mods = (ctrl ? 1 : 0) | (alt ? 2 : 0) | (shift ? 4 : 0) | (meta ? 8 : 0);
      if (isDown || isUp) {
        Emit("K " + (isDown ? "down" : "up") + " " + vk + " " + mods + " " + b64);
      }
      return (IntPtr)1;
    }
    return CallNextHookEx(keyHook, nCode, wParam, lParam);
  }

  private static List<RectNode> ParseRects(string spec) {
    var list = new List<RectNode>();
    if (string.IsNullOrEmpty(spec)) return list;
    foreach (var part in spec.Split(';')) {
      if (string.IsNullOrEmpty(part)) continue;
      int colon = part.LastIndexOf(':');
      if (colon <= 0) continue;
      string id = part.Substring(0, colon);
      string[] nums = part.Substring(colon + 1).Split(',');
      if (nums.Length != 4) continue;
      int x, y, w, h;
      if (int.TryParse(nums[0], out x) && int.TryParse(nums[1], out y) && int.TryParse(nums[2], out w) && int.TryParse(nums[3], out h)) {
        list.Add(new RectNode { Id = id, X = x, Y = y, W = w, H = h });
      }
    }
    return list;
  }

  public static void Run() {
    try { SetProcessDpiAwarenessContext((IntPtr)(-4)); } catch {}
    appCtx = new ApplicationContext();
    mouseProc = MouseCallback;
    keyProc = KeyCallback;
    using (var proc = Process.GetCurrentProcess())
    using (var mod = proc.MainModule) {
      IntPtr hMod = GetModuleHandleW(mod.ModuleName);
      mouseHook = SetWindowsHookExW(WH_MOUSE_LL, mouseProc, hMod, 0);
      keyHook = SetWindowsHookExW(WH_KEYBOARD_LL, keyProc, hMod, 0);
    }

    var cmdThread = new Thread(() => {
      try {
        while (true) {
          string line = Console.In.ReadLine();
          if (line == null) break;
          string trimmed = line.Trim();
          if (trimmed == "EXIT") break;
          if (trimmed.StartsWith("LAYOUT ")) {
            string body = trimmed.Substring(7);
            int bar = body.IndexOf('|');
            string hPart = bar >= 0 ? body.Substring(0, bar) : body;
            string kPart = bar >= 0 ? body.Substring(bar + 1) : "";
            var hList = ParseRects(hPart);
            var kList = ParseRects(kPart);
            lock (stateLock) {
              hostRects = hList;
              kvmRects = kList;
              edgeBumpCount = 0;
              lastEdgeTargetId = null;
            }
          } else if (trimmed.StartsWith("PARK ")) {
            var p = trimmed.Substring(5).Split(' ');
            int px, py;
            if (p.Length >= 2 && int.TryParse(p[0], out px) && int.TryParse(p[1], out py)) {
              parkX = px;
              parkY = py;
            }
          } else if (trimmed.StartsWith("HOST ")) {
            var p = trimmed.Substring(5).Split(' ');
            int hx, hy;
            remoteMode = false;
            if (p.Length >= 2 && int.TryParse(p[0], out hx) && int.TryParse(p[1], out hy)) {
              SetCursorPos(hx, hy);
            }
          } else if (trimmed == "REMOTE") {
            remoteMode = true;
            SetCursorPos(parkX, parkY);
          } else if (trimmed == "LEARN_ON") {
            learnMode = true;
          } else if (trimmed == "LEARN_OFF") {
            learnMode = false;
          }
        }
      } catch {}
      try { appCtx.ExitThread(); } catch {}
    });
    cmdThread.IsBackground = true;
    cmdThread.Start();

    Emit("READY");
    Application.Run(appCtx);
    if (mouseHook != IntPtr.Zero) UnhookWindowsHookEx(mouseHook);
    if (keyHook != IntPtr.Zero) UnhookWindowsHookEx(keyHook);
  }
}
"@
[DuoKvmHook]::Run()
`;

const VK_TO_KEY: Record<number, { code: string; key: string; androidKey?: string }> = {
  0x08: { code: 'Backspace', key: 'Backspace', androidKey: 'Backspace' },
  0x09: { code: 'Tab', key: 'Tab', androidKey: 'RecentsOpen' },
  0x0d: { code: 'Enter', key: 'Enter', androidKey: 'DPadCenter' },
  0x1b: { code: 'Escape', key: 'Escape', androidKey: 'EscapeHomeOrRecentsClose' },
  0x20: { code: 'Space', key: ' ', androidKey: 'Space' },
  0x21: { code: 'PageUp', key: 'PageUp', androidKey: 'PgUp' },
  0x22: { code: 'PageDown', key: 'PageDown', androidKey: 'PgDn' },
  0x23: { code: 'End', key: 'End', androidKey: 'MediaStop' },
  0x24: { code: 'Home', key: 'Home', androidKey: 'MediaPlayPause' },
  0x25: { code: 'ArrowLeft', key: 'ArrowLeft', androidKey: 'DPadLeft' },
  0x26: { code: 'ArrowUp', key: 'ArrowUp', androidKey: 'DPadUp' },
  0x27: { code: 'ArrowRight', key: 'ArrowRight', androidKey: 'DPadRight' },
  0x28: { code: 'ArrowDown', key: 'ArrowDown', androidKey: 'DPadDown' },
  0x2c: { code: 'PrintScreen', key: 'PrintScreen', androidKey: 'TakeScreenshot' },
  0x2d: { code: 'Insert', key: 'Insert', androidKey: 'Back' },
  0x2e: { code: 'Delete', key: 'Delete', androidKey: 'Delete' },
  0x10: { code: 'ShiftLeft', key: 'Shift' },
  0xa0: { code: 'ShiftLeft', key: 'Shift' },
  0xa1: { code: 'ShiftRight', key: 'Shift' },
  0x11: { code: 'ControlLeft', key: 'Control' },
  0xa2: { code: 'ControlLeft', key: 'Control' },
  0xa3: { code: 'ControlRight', key: 'Control' },
  0x12: { code: 'AltLeft', key: 'Alt' },
  0xa4: { code: 'AltLeft', key: 'Alt' },
  0xa5: { code: 'AltRight', key: 'Alt' },
  0x5b: { code: 'MetaLeft', key: 'Meta', androidKey: 'VoiceAssist' },
  0x5c: { code: 'MetaRight', key: 'Meta', androidKey: 'VoiceAssist' },
  0xad: { code: 'VolumeMute', key: 'AudioVolumeMute', androidKey: 'VolumeMute' },
  0xae: { code: 'VolumeDown', key: 'AudioVolumeDown', androidKey: 'VolumeDown' },
  0xaf: { code: 'VolumeUp', key: 'AudioVolumeUp', androidKey: 'VolumeUp' },
  0xb0: { code: 'MediaTrackNext', key: 'MediaTrackNext', androidKey: 'MediaNext' },
  0xb1: { code: 'MediaTrackPrevious', key: 'MediaTrackPrevious', androidKey: 'MediaPrevious' },
  0xb3: { code: 'MediaPlayPause', key: 'MediaPlayPause', androidKey: 'MediaPlayPause' },
  0x70: { code: 'F1', key: 'F1', androidKey: 'VolumeMute' },
  0x71: { code: 'F2', key: 'F2', androidKey: 'VolumeDown' },
  0x72: { code: 'F3', key: 'F3', androidKey: 'VolumeUp' },
  0x73: { code: 'F4', key: 'F4', androidKey: 'MicMuteToggle' },
  0x74: { code: 'F5', key: 'F5', androidKey: 'BrightnessDown' },
  0x75: { code: 'F6', key: 'F6', androidKey: 'BrightnessUp' },
  0x76: { code: 'F7', key: 'F7', androidKey: 'ToggleAutoRotate' },
  0x77: { code: 'F8', key: 'F8', androidKey: 'F8' },
  0x78: { code: 'F9', key: 'F9', androidKey: 'F9' },
  0x79: { code: 'F10', key: 'F10', androidKey: 'F10' },
  0x7a: { code: 'F11', key: 'F11', androidKey: 'F11' },
  0x7b: { code: 'F12', key: 'F12', androidKey: 'F12' },
};

export class KvmController extends EventEmitter {
  private proc: ChildProcessWithoutNullStreams | null = null;
  private ready = false;
  private stdoutBuf = '';
  private rects: KvmRect[] = [];
  private handlers: KvmForwardHandlers;
  private globalMouseSpeed = 1.0;
  private peerMouseSpeeds = new Map<string, number>();
  private globalScrollSpeed = 1.0;
  private peerScrollSpeeds = new Map<string, number>();
  private buttonBindings: KvmButtonBinding[] = DEFAULT_KVM_BUTTON_BINDINGS.map((b) => ({ ...b }));
  private learnCallback: ((res: { buttonId: string; label: string } | null) => void) | null = null;
  private lastTiltActionMs = 0;

  public setMouseSpeed(speed: number, peerId?: string): number {
    const clean = Math.max(0.3, Math.min(3.0, Math.round(Number(speed || 1) * 10) / 10));
    if (peerId && peerId.trim()) {
      this.peerMouseSpeeds.set(peerId.trim(), clean);
    } else {
      this.globalMouseSpeed = clean;
    }
    duoLogger.info('control', `KVM mouse speed set -> ${clean.toFixed(1)}x${peerId ? ` (${peerId})` : ' (global)'}`);
    return clean;
  }

  public getMouseSpeed(peerId?: string): number {
    if (peerId && this.peerMouseSpeeds.has(peerId)) {
      return this.peerMouseSpeeds.get(peerId)!;
    }
    return this.globalMouseSpeed;
  }

  public setScrollSpeed(speed: number, peerId?: string): number {
    const clean = Math.max(0.3, Math.min(3.0, Math.round(Number(speed || 1) * 10) / 10));
    if (peerId && peerId.trim()) {
      this.peerScrollSpeeds.set(peerId.trim(), clean);
    } else {
      this.globalScrollSpeed = clean;
    }
    duoLogger.info('control', `KVM scroll speed set -> ${clean.toFixed(1)}x${peerId ? ` (${peerId})` : ' (global)'}`);
    return clean;
  }

  public getScrollSpeed(peerId?: string): number {
    if (peerId && this.peerScrollSpeeds.has(peerId)) {
      return this.peerScrollSpeeds.get(peerId)!;
    }
    return this.globalScrollSpeed;
  }

  public getMouseSettings(): KvmMouseSettings {
    return {
      pointerSpeed: this.globalMouseSpeed,
      scrollSpeed: this.globalScrollSpeed,
      bindings: this.buttonBindings.map((b) => ({ ...b })),
    };
  }

  public setMouseSettings(next: Partial<KvmMouseSettings>): KvmMouseSettings {
    if (typeof next.pointerSpeed === 'number' && Number.isFinite(next.pointerSpeed)) {
      this.globalMouseSpeed = Math.max(0.3, Math.min(3.0, Math.round(next.pointerSpeed * 10) / 10));
    }
    if (typeof next.scrollSpeed === 'number' && Number.isFinite(next.scrollSpeed)) {
      this.globalScrollSpeed = Math.max(0.3, Math.min(3.0, Math.round(next.scrollSpeed * 10) / 10));
    }
    if (Array.isArray(next.bindings)) {
      const merged = new Map<string, KvmButtonBinding>();
      for (const def of DEFAULT_KVM_BUTTON_BINDINGS) {
        merged.set(def.buttonId, { ...def });
      }
      for (const raw of next.bindings) {
        if (!raw || typeof raw.buttonId !== 'string' || !raw.buttonId.trim()) continue;
        const bid = raw.buttonId.trim().toLowerCase();
        const existing = merged.get(bid);
        merged.set(bid, {
          buttonId: bid,
          label: (typeof raw.label === 'string' && raw.label.trim()) ? raw.label.trim() : (existing?.label || describeKvmButtonId(bid)),
          action: (raw.action || 'default') as KvmButtonAction,
          builtin: existing?.builtin || Boolean(raw.builtin),
        });
      }
      this.buttonBindings = Array.from(merged.values());
    }
    duoLogger.info(
      'control',
      `KVM mouse settings updated: pointer=${this.globalMouseSpeed.toFixed(1)}x scroll=${this.globalScrollSpeed.toFixed(1)}x bindings=${this.buttonBindings.length}`
    );
    return this.getMouseSettings();
  }

  public startLearnButton(cb: (res: { buttonId: string; label: string } | null) => void): void {
    this.learnCallback = cb;
    this.ensureHook();
    if (this.ready) {
      this.writeHook('LEARN_ON');
    }
  }

  public stopLearnButton(): void {
    this.learnCallback = null;
    if (this.ready) {
      this.writeHook('LEARN_OFF');
    }
    if (this.kvmRects().length === 0) {
      this.stopHook();
    }
  }

  private focusedDeviceId = 'windows-host';
  private cursorX = 0;
  private cursorY = 0;
  private leftButtonDown = false;
  private lastCursorPushMs = 0;
  private pendingCursorFlush: NodeJS.Timeout | null = null;
  private keepaliveTimer: NodeJS.Timeout | null = null;
  private lastWheelMs = 0;
  private winSoloPending = false;
  private prtscFiredOnDown = false;
  private holdKeyState = new Map<number, { timer: NodeJS.Timeout; repeater?: NodeJS.Timeout; held: boolean; peerId: string }>();
  private pressedOnceVks = new Set<number>();

  constructor(handlers: KvmForwardHandlers) {
    super();
    this.handlers = handlers;
  }

  public getStatus(): KvmFocusState {
    return {
      enabled: this.kvmRects().length > 0,
      focusedDeviceId: this.focusedDeviceId,
      cursorX: Math.round(this.cursorX),
      cursorY: Math.round(this.cursorY),
      kvmPeerIds: this.kvmRects().map((r) => r.deviceId),
    };
  }

  private kvmRects(): KvmRect[] {
    return this.rects.filter((r) => !r.isHost);
  }

  private hostRects(): KvmRect[] {
    return this.rects.filter((r) => r.isHost);
  }

  public updateLayout(nodes: DisplayNode[]): void {
    const prevKvmIds = new Set(this.kvmRects().map((r) => r.deviceId));
    const nextRects: KvmRect[] = [];
    for (const n of nodes) {
      if (n.isPrimary || (n.mode === 'extend' && n.backingType === 'os_monitor')) {
        nextRects.push({
          deviceId: n.deviceId,
          x: Math.round(n.x),
          y: Math.round(n.y),
          width: Math.max(320, Math.round(n.width)),
          height: Math.max(240, Math.round(n.height)),
          isHost: true,
        });
      } else if (n.connected && n.mode === 'kvm') {
        nextRects.push({
          deviceId: n.deviceId,
          x: Math.round(n.x),
          y: Math.round(n.y),
          width: Math.max(320, Math.round(n.width)),
          height: Math.max(240, Math.round(n.height)),
          isHost: false,
        });
      }
    }
    this.rects = nextRects;

    const kvmList = this.kvmRects();
    for (const oldId of prevKvmIds) {
      if (!kvmList.some((k) => k.deviceId === oldId)) {
        this.hideRemoteCursor(oldId);
      }
    }

    if (kvmList.length === 0) {
      if (this.focusedDeviceId !== 'windows-host') {
        this.returnToHostCenter();
      }
      if (!this.learnCallback) {
        this.stopHook();
      }
      this.emitStatus();
      return;
    }

    // If currently focused peer disappeared or exited KVM mode, return focus cleanly to Host
    const activeTarget = kvmList.find((k) => k.deviceId === this.focusedDeviceId);
    if (this.focusedDeviceId !== 'windows-host' && !activeTarget) {
      this.returnToHostCenter();
    } else if (activeTarget) {
      // Keep cursor safely inside updated bounds if neighbor collapse shifted coordinates
      this.cursorX = Math.max(activeTarget.x, Math.min(activeTarget.x + activeTarget.width - 1, this.cursorX));
      this.cursorY = Math.max(activeTarget.y, Math.min(activeTarget.y + activeTarget.height - 1, this.cursorY));
    }

    this.ensureHook();
    this.syncHookLayout();
    if (this.focusedDeviceId !== 'windows-host' && activeTarget) {
      this.writeHook('REMOTE');
      this.pushCursorToFocused(true);
    }
    this.emitStatus();
  }

  public focusPeer(peerId: string | null): boolean {
    if (!peerId || peerId === 'windows-host') {
      this.returnToHostCenter();
      return true;
    }
    const target = this.kvmRects().find((r) => r.deviceId === peerId);
    if (!target) return false;
    this.ensureHook();
    this.syncHookLayout();
    this.clearAllRemoteCursorsExcept(peerId);
    this.focusedDeviceId = peerId;
    this.cursorX = target.x + target.width / 2;
    this.cursorY = target.y + target.height / 2;
    this.writeHook('REMOTE');
    this.pushCursorToFocused(true);
    this.emitStatus();
    return true;
  }

  public dispose(): void {
    if (this.focusedDeviceId !== 'windows-host') {
      this.hideRemoteCursor(this.focusedDeviceId);
    }
    this.stopHook();
  }

  private ensureHook(): void {
    if (process.platform !== 'win32') return;
    if (!this.keepaliveTimer) {
      this.keepaliveTimer = setInterval(() => {
        if (this.focusedDeviceId !== 'windows-host') {
          this.pushCursorToFocused(true);
        }
      }, 3000);
    }
    if (this.proc && !this.proc.killed) return;
    try {
      this.ready = false;
      this.stdoutBuf = '';
      const scriptPath = path.join(os.tmpdir(), 'duo-kvm-hook.ps1');
      fs.writeFileSync(scriptPath, "$ProgressPreference = 'SilentlyContinue'\r\n" + KVM_HOOK_PS_SCRIPT, 'utf8');
      const proc = spawn(
        'powershell.exe',
        ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-WindowStyle', 'Hidden', '-File', scriptPath],
        {
          windowsHide: true,
          stdio: ['pipe', 'pipe', 'pipe'],
        }
      );
      this.proc = proc;

      proc.stdout.on('data', (chunk: Buffer) => {
        this.stdoutBuf += chunk.toString('utf8');
        let nl = this.stdoutBuf.indexOf('\n');
        while (nl >= 0) {
          const line = this.stdoutBuf.slice(0, nl).trim();
          this.stdoutBuf = this.stdoutBuf.slice(nl + 1);
          if (line) this.handleHookLine(line);
          nl = this.stdoutBuf.indexOf('\n');
        }
      });

      proc.stderr.on('data', (chunk: Buffer) => {
        const msg = chunk.toString('utf8').trim();
        if (!msg || msg.startsWith('#< CLIXML') || msg.includes('<Obj S="progress"') || msg.includes('Preparing modules for first use')) {
          return;
        }
        duoLogger.warn('control', `KVM hook stderr: ${msg}`);
      });

      proc.on('exit', () => {
        if (this.proc === proc) {
          this.proc = null;
          this.ready = false;
          if (this.focusedDeviceId !== 'windows-host') {
            this.hideRemoteCursor(this.focusedDeviceId);
            this.focusedDeviceId = 'windows-host';
            this.emitStatus();
          }
        }
      });
    } catch (err) {
      duoLogger.error('control', 'Failed to start KVM hook', { error: String(err) });
    }
  }

  private stopHook(): void {
    this.clearAndroidKeyTrackers();
    if (this.pendingCursorFlush) {
      clearTimeout(this.pendingCursorFlush);
      this.pendingCursorFlush = null;
    }
    if (this.keepaliveTimer) {
      clearInterval(this.keepaliveTimer);
      this.keepaliveTimer = null;
    }
    if (this.proc) {
      try {
        this.proc.stdin.write('EXIT\n');
      } catch {
        // ignore
      }
      const p = this.proc;
      setTimeout(() => {
        try {
          if (!p.killed) p.kill();
        } catch {
          // ignore
        }
      }, 250);
      this.proc = null;
      this.ready = false;
    }
  }

  private writeHook(line: string): void {
    if (!this.proc || this.proc.killed || !this.ready) return;
    try {
      this.proc.stdin.write(line + '\n');
    } catch {
      // ignore
    }
  }

  private syncHookLayout(): void {
    if (!this.ready) return;
    const primary = this.hostRects()[0];
    if (primary) {
      const px = Math.round(primary.x + primary.width / 2);
      const py = Math.round(primary.y + primary.height / 2);
      this.writeHook(`PARK ${px} ${py}`);
    }
    const hSpec = this.hostRects()
      .map((r) => `${r.deviceId}:${r.x},${r.y},${r.width},${r.height}`)
      .join(';');
    const kSpec = this.kvmRects()
      .map((r) => `${r.deviceId}:${r.x},${r.y},${r.width},${r.height}`)
      .join(';');
    this.writeHook(`LAYOUT ${hSpec}|${kSpec}`);
  }

  private handleHookLine(line: string): void {
    if (line === 'READY') {
      this.ready = true;
      this.syncHookLayout();
      if (this.focusedDeviceId !== 'windows-host') {
        this.writeHook('REMOTE');
      }
      if (this.learnCallback) {
        this.writeHook('LEARN_ON');
      }
      duoLogger.info('control', `KVM universal mouse/keyboard hook ready (${this.kvmRects().length} remote screens)`);
      return;
    }

    if (line === 'LEARN_CANCEL') {
      const cb = this.learnCallback;
      this.learnCallback = null;
      if (this.kvmRects().length === 0) this.stopHook();
      cb?.(null);
      return;
    }

    if (line.startsWith('LEARN ')) {
      const buttonId = line.slice(6).trim().toLowerCase();
      const cb = this.learnCallback;
      this.learnCallback = null;
      this.writeHook('LEARN_OFF');
      if (this.kvmRects().length === 0) this.stopHook();
      if (buttonId) {
        cb?.({ buttonId, label: describeKvmButtonId(buttonId) });
      }
      return;
    }

    if (line === 'ESCAPE') {
      this.returnToHostCenter();
      return;
    }

    if (line.startsWith('ENTER ')) {
      const parts = line.split(' ');
      const targetId = parts[1];
      const rx = Number(parts[2] || 0);
      const ry = Number(parts[3] || 0);
      const target = this.kvmRects().find((r) => r.deviceId === targetId);
      if (!target) {
        this.returnToHostCenter();
        return;
      }
      this.clearAllRemoteCursorsExcept(targetId);
      this.focusedDeviceId = targetId;
      const nudged = this.nudgeEntryInside(target, rx, ry);
      this.cursorX = nudged.x;
      this.cursorY = nudged.y;
      this.leftButtonDown = false;
      this.pushCursorToFocused(true);
      this.emitStatus();
      duoLogger.info('control', `KVM focus -> ${targetId} at (${Math.round(this.cursorX)}, ${Math.round(this.cursorY)})`);
      return;
    }

    if (line.startsWith('M ')) {
      const parts = line.split(' ');
      const dx = Number(parts[1] || 0);
      const dy = Number(parts[2] || 0);
      this.handleRemoteMoveDelta(dx, dy);
      return;
    }

    if (line.startsWith('B ')) {
      const parts = line.split(' ');
      const btn = parts[1];
      const action = parts[2] as 'down' | 'up';
      this.handleRemoteButton(btn, action);
      return;
    }

    if (line.startsWith('W ')) {
      const parts = line.split(' ');
      const dx = Number(parts[1] || 0);
      const dy = Number(parts[2] || 0);
      this.handleRemoteWheel(dx, dy);
      return;
    }

    if (line.startsWith('K ')) {
      const parts = line.split(' ');
      const action = parts[1] as 'down' | 'up';
      const vk = Number(parts[2] || 0);
      const mods = Number(parts[3] || 0);
      const b64 = parts[4] || '';
      const text = b64 ? Buffer.from(b64, 'base64').toString('utf8') : '';
      this.handleRemoteKey(action, vk, mods, text);
    }
  }

  private returnToHostCenter(targetX?: number, targetY?: number): void {
    this.clearAndroidKeyTrackers();
    this.clearAllRemoteCursorsExcept('windows-host');
    this.focusedDeviceId = 'windows-host';
    this.leftButtonDown = false;
    const primary = this.hostRects()[0] || { x: 0, y: 0, width: 1920, height: 1080 };
    const hx = targetX !== undefined ? Math.round(targetX) : Math.round(primary.x + primary.width / 2);
    const hy = targetY !== undefined ? Math.round(targetY) : Math.round(primary.y + primary.height / 2);
    this.cursorX = hx;
    this.cursorY = hy;
    this.writeHook(`HOST ${hx} ${hy}`);
    this.emitStatus();
  }

  private clearAllRemoteCursorsExcept(activePeerId: string): void {
    for (const r of this.kvmRects()) {
      if (r.deviceId !== activePeerId) {
        this.hideRemoteCursor(r.deviceId);
      }
    }
  }

  private nudgeEntryInside(target: KvmRect, rx: number, ry: number): { x: number; y: number } {
    const padX = Math.min(36, Math.floor(target.width / 8));
    const padY = Math.min(36, Math.floor(target.height / 8));
    let cx = Math.max(target.x, Math.min(target.x + target.width - 1, rx));
    let cy = Math.max(target.y, Math.min(target.y + target.height - 1, ry));
    if (cx - target.x < padX && target.x + target.width - 1 - cx > padX) cx = target.x + padX;
    else if (target.x + target.width - 1 - cx < padX && cx - target.x > padX) cx = target.x + target.width - 1 - padX;
    if (cy - target.y < padY && target.y + target.height - 1 - cy > padY) cy = target.y + padY;
    else if (target.y + target.height - 1 - cy < padY && cy - target.y > padY) cy = target.y + target.height - 1 - padY;
    return { x: cx, y: cy };
  }

  private hideRemoteCursor(peerId: string): void {
    this.clearAndroidKeyTrackers();
    if (this.leftButtonDown) {
      this.leftButtonDown = false;
      const os = this.handlers.getPeerOs(peerId);
      if (os === 'android') {
        this.handlers.sendToPeer(peerId, { type: 'touch', action: 'up', pointerId: 0, x: 0.5, y: 0.5 });
      } else if (os === 'windows') {
        this.handlers.sendToPeer(peerId, { type: 'kvm_input', kind: 'mouse_button', button: 'left', action: 'up' });
      }
    }
    this.handlers.sendToPeer(peerId, { type: 'kvm_cursor', visible: false });
  }

  private normalizedFor(node: KvmRect): { nx: number; ny: number } {
    return {
      nx: Math.max(0, Math.min(1, (this.cursorX - node.x) / Math.max(1, node.width - 1))),
      ny: Math.max(0, Math.min(1, (this.cursorY - node.y) / Math.max(1, node.height - 1))),
    };
  }

  private pushCursorToFocused(force = false): void {
    if (this.focusedDeviceId === 'windows-host') return;
    const node = this.kvmRects().find((r) => r.deviceId === this.focusedDeviceId);
    if (!node) return;
    const now = Date.now();
    const sendNow = () => {
      this.lastCursorPushMs = Date.now();
      const { nx, ny } = this.normalizedFor(node);
      const os = this.handlers.getPeerOs(node.deviceId);
      const cursorShape = os === 'windows' ? 'arrow' : 'crosshair';
      const primary = this.hostRects()[0];
      const hostW = primary?.width || 1920;
      const hostH = primary?.height || 1080;
      const scale = Number(
        Math.max(0.55, Math.min(1.85, Math.min(node.width, node.height) / Math.max(1, Math.min(hostW, hostH)))).toFixed(3)
      );
      this.handlers.sendToPeer(node.deviceId, {
        type: 'kvm_cursor',
        visible: true,
        nx,
        ny,
        scale,
        shape: cursorShape,
        pressed: this.leftButtonDown,
        targetWidth: node.width,
        targetHeight: node.height,
        hostWidth: hostW,
        hostHeight: hostH,
      });
      if (this.leftButtonDown) {
        if (os === 'android') {
          this.handlers.sendToPeer(node.deviceId, { type: 'touch', action: 'move', pointerId: 0, x: nx, y: ny });
        } else if (os === 'windows') {
          this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'mouse_move', x: nx, y: ny });
        }
      } else if (os === 'windows') {
        this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'mouse_move', x: nx, y: ny });
      }
    };

    if (force || now - this.lastCursorPushMs >= 8) {
      if (this.pendingCursorFlush) {
        clearTimeout(this.pendingCursorFlush);
        this.pendingCursorFlush = null;
      }
      sendNow();
    } else if (!this.pendingCursorFlush) {
      this.pendingCursorFlush = setTimeout(() => {
        this.pendingCursorFlush = null;
        if (this.focusedDeviceId === node.deviceId) sendNow();
      }, 8);
    }
  }

  private handleRemoteMoveDelta(dx: number, dy: number): void {
    if (this.focusedDeviceId === 'windows-host') return;
    const curNode = this.kvmRects().find((r) => r.deviceId === this.focusedDeviceId);
    if (!curNode) {
      this.returnToHostCenter();
      return;
    }

    const peerMult = this.peerMouseSpeeds.get(curNode.deviceId) ?? 1.0;
    const effectiveSpeed = Math.max(0.25, Math.min(4.0, this.globalMouseSpeed * peerMult));
    const nextX = this.cursorX + dx * effectiveSpeed;
    const nextY = this.cursorY + dy * effectiveSpeed;

    if (
      nextX >= curNode.x &&
      nextX < curNode.x + curNode.width &&
      nextY >= curNode.y &&
      nextY < curNode.y + curNode.height
    ) {
      this.cursorX = nextX;
      this.cursorY = nextY;
      this.pushCursorToFocused(false);
      return;
    }

    // Cursor exited curNode — find exact or near-touching neighboring Host/Extend or KVM node
    let neighbor = this.rects.find(
      (r) =>
        r.deviceId !== curNode.deviceId &&
        nextX >= r.x &&
        nextX < r.x + r.width &&
        nextY >= r.y &&
        nextY < r.y + r.height
    );
    if (!neighbor) {
      // Allow up to 24px seam / vertical overhang tolerance when moving across offset screens (e.g. 2560x1600 <-> 2560x1440)
      neighbor = this.rects.find((r) => {
        if (r.deviceId === curNode.deviceId) return false;
        const crossedHoriz =
          (nextX >= curNode.x + curNode.width && Math.abs(r.x - (curNode.x + curNode.width)) <= 24) ||
          (nextX < curNode.x && Math.abs(r.x + r.width - curNode.x) <= 24);
        const nearY = nextY >= r.y - 24 && nextY < r.y + r.height + 24;
        const crossedVert =
          (nextY >= curNode.y + curNode.height && Math.abs(r.y - (curNode.y + curNode.height)) <= 24) ||
          (nextY < curNode.y && Math.abs(r.y + r.height - curNode.y) <= 24);
        const nearX = nextX >= r.x - 24 && nextX < r.x + r.width + 24;
        return (crossedHoriz && nearY) || (crossedVert && nearX);
      });
    }

    if (neighbor) {
      const clampedEntryX = Math.max(neighbor.x, Math.min(neighbor.x + neighbor.width - 1, nextX));
      const clampedEntryY = Math.max(neighbor.y, Math.min(neighbor.y + neighbor.height - 1, nextY));
      if (neighbor.isHost) {
        this.returnToHostCenter(clampedEntryX, clampedEntryY);
        duoLogger.info('control', `KVM focus returned -> Host (${Math.round(clampedEntryX)}, ${Math.round(clampedEntryY)})`);
        return;
      }

      this.clearAllRemoteCursorsExcept(neighbor.deviceId);
      this.focusedDeviceId = neighbor.deviceId;
      const nudged = this.nudgeEntryInside(neighbor, clampedEntryX, clampedEntryY);
      this.cursorX = nudged.x;
      this.cursorY = nudged.y;
      this.pushCursorToFocused(true);
      this.emitStatus();
      duoLogger.info('control', `KVM focus hopped -> ${neighbor.deviceId}`);
      return;
    }

    // Dead outer border with no adjacent screen -> clamp inside curNode cleanly
    this.cursorX = Math.max(curNode.x, Math.min(curNode.x + curNode.width - 1, nextX));
    this.cursorY = Math.max(curNode.y, Math.min(curNode.y + curNode.height - 1, nextY));
    this.pushCursorToFocused(false);
  }

  private findBindingAction(buttonId: string): KvmButtonAction | null {
    const clean = buttonId.trim().toLowerCase();
    const hit = this.buttonBindings.find((b) => b.buttonId.toLowerCase() === clean);
    return hit ? hit.action : null;
  }

  private focusNextKvmScreen(): void {
    const kvmList = this.kvmRects();
    if (kvmList.length === 0) return;
    const idx = kvmList.findIndex((k) => k.deviceId === this.focusedDeviceId);
    if (idx < 0 || idx >= kvmList.length - 1) {
      this.returnToHostCenter();
    } else {
      this.focusPeer(kvmList[idx + 1].deviceId);
    }
  }

  private executeKvmButtonAction(node: KvmRect, action: KvmButtonAction): boolean {
    if (action === 'none') return true;
    if (action === 'default') return false;
    if (action === 'return_host') {
      this.returnToHostCenter();
      return true;
    }
    if (action === 'next_screen') {
      this.focusNextKvmScreen();
      return true;
    }
    const os = this.handlers.getPeerOs(node.deviceId);
    if (os === 'android') {
      switch (action) {
        case 'back': this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'back' }); return true;
        case 'home': this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'home' }); return true;
        case 'recents': this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'recents' }); return true;
        case 'notifications': this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'notifications' }); return true;
        case 'quick_settings': this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'quick_settings' }); return true;
        case 'screenshot': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'PrintScreen', key: 'TakeScreenshot' }); return true;
        case 'volume_up': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'VolumeUp', key: 'VolumeUp' }); return true;
        case 'volume_down': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'VolumeDown', key: 'VolumeDown' }); return true;
        case 'volume_mute': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'VolumeMute', key: 'VolumeMute' }); return true;
        case 'media_play_pause': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'MediaPlayPause', key: 'MediaPlayPause' }); return true;
        case 'media_next': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'MediaTrackNext', key: 'MediaNext' }); return true;
        case 'media_prev': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'MediaTrackPrevious', key: 'MediaPrevious' }); return true;
        case 'copy': this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Copy' }); return true;
        case 'paste': this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Paste' }); return true;
        case 'cut': this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Cut' }); return true;
        case 'undo': this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Undo' }); return true;
        case 'enter': this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'Enter', key: 'DPadCenter' }); return true;
      }
    } else if (os === 'windows') {
      const sendWinKey = (code: string, key: string, mods?: { ctrl?: boolean; alt?: boolean; shift?: boolean; meta?: boolean }) => {
        this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'key', action: 'press', code, key, ...mods });
      };
      switch (action) {
        case 'back': sendWinKey('ArrowLeft', 'ArrowLeft', { alt: true }); return true;
        case 'home': sendWinKey('KeyD', 'd', { meta: true }); return true;
        case 'recents': sendWinKey('Tab', 'Tab', { alt: true }); return true;
        case 'notifications': sendWinKey('KeyN', 'n', { meta: true }); return true;
        case 'quick_settings': sendWinKey('KeyA', 'a', { meta: true }); return true;
        case 'screenshot': sendWinKey('PrintScreen', 'PrintScreen'); return true;
        case 'volume_up': sendWinKey('VolumeUp', 'AudioVolumeUp'); return true;
        case 'volume_down': sendWinKey('VolumeDown', 'AudioVolumeDown'); return true;
        case 'volume_mute': sendWinKey('VolumeMute', 'AudioVolumeMute'); return true;
        case 'media_play_pause': sendWinKey('MediaPlayPause', 'MediaPlayPause'); return true;
        case 'media_next': sendWinKey('MediaTrackNext', 'MediaTrackNext'); return true;
        case 'media_prev': sendWinKey('MediaTrackPrevious', 'MediaTrackPrevious'); return true;
        case 'copy': sendWinKey('KeyC', 'c', { ctrl: true }); return true;
        case 'paste': sendWinKey('KeyV', 'v', { ctrl: true }); return true;
        case 'cut': sendWinKey('KeyX', 'x', { ctrl: true }); return true;
        case 'undo': sendWinKey('KeyZ', 'z', { ctrl: true }); return true;
        case 'enter': sendWinKey('Enter', 'Enter'); return true;
      }
    }
    return false;
  }

  private handleRemoteButton(btn: string, action: 'down' | 'up'): void {
    if (this.focusedDeviceId === 'windows-host') return;
    const node = this.kvmRects().find((r) => r.deviceId === this.focusedDeviceId);
    if (!node) return;
    const { nx, ny } = this.normalizedFor(node);
    const os = this.handlers.getPeerOs(node.deviceId);

    // Extra / configurable buttons (middle, xbutton1, xbutton2, xbutton3...)
    if (btn !== 'left' && btn !== 'right') {
      const bound = this.findBindingAction(`mouse:${btn}`);
      if (bound && bound !== 'default') {
        if (action === 'down') {
          this.executeKvmButtonAction(node, bound);
        }
        return;
      }
      if (os === 'windows' && btn === 'middle') {
        this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'mouse_button', button: 'middle', action, x: nx, y: ny });
        return;
      }
      if (action === 'down') {
        if (btn === 'middle') this.executeKvmButtonAction(node, 'home');
        else if (btn === 'xbutton1') this.executeKvmButtonAction(node, 'back');
        else if (btn === 'xbutton2') this.executeKvmButtonAction(node, 'recents');
      }
      return;
    }

    if (os === 'windows') {
      if (btn === 'left') this.leftButtonDown = action === 'down';
      this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'mouse_button', button: btn, action, x: nx, y: ny });
      return;
    }

    if (os === 'android') {
      if (btn === 'left') {
        this.leftButtonDown = action === 'down';
        this.handlers.sendToPeer(node.deviceId, { type: 'touch', action, pointerId: 0, x: nx, y: ny });
        this.handlers.sendToPeer(node.deviceId, {
          type: 'kvm_cursor',
          visible: true,
          nx,
          ny,
          shape: 'crosshair',
          pressed: this.leftButtonDown,
          clickPulse: action,
        });
      } else if (btn === 'right' && action === 'down') {
        this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'back' });
        this.handlers.sendToPeer(node.deviceId, {
          type: 'kvm_cursor',
          visible: true,
          nx,
          ny,
          shape: 'crosshair',
          pressed: false,
          clickPulse: 'right',
        });
      }
    }
  }

  private handleRemoteWheel(dx: number, dy: number): void {
    if (this.focusedDeviceId === 'windows-host') return;
    const node = this.kvmRects().find((r) => r.deviceId === this.focusedDeviceId);
    if (!node) return;
    const { nx, ny } = this.normalizedFor(node);
    const os = this.handlers.getPeerOs(node.deviceId);

    // Check custom Tilt Left / Tilt Right horizontal wheel bindings first
    if (Math.abs(dx) > 0.01 && Math.abs(dy) < 0.01) {
      const tiltId = dx < 0 ? 'mouse:tilt_left' : 'mouse:tilt_right';
      const bound = this.findBindingAction(tiltId);
      if (bound && bound !== 'default') {
        const nowTilt = Date.now();
        if (nowTilt - this.lastTiltActionMs >= 200) {
          this.lastTiltActionMs = nowTilt;
          this.executeKvmButtonAction(node, bound);
        }
        return;
      }
    }

    const peerScrollMult = this.peerScrollSpeeds.get(node.deviceId) ?? 1.0;
    const effectiveScroll = Math.max(0.25, Math.min(4.0, this.globalScrollSpeed * peerScrollMult));
    const scaledDx = Number((dx * effectiveScroll).toFixed(3));
    const scaledDy = Number((dy * effectiveScroll).toFixed(3));

    if (os === 'windows') {
      this.handlers.sendToPeer(node.deviceId, {
        type: 'kvm_input',
        kind: 'mouse_scroll',
        dx: scaledDx,
        dy: scaledDy,
        x: nx,
        y: ny,
      });
      return;
    }
    if (os === 'android') {
      const now = Date.now();
      if (now - this.lastWheelMs < 48) return;
      this.lastWheelMs = now;
      this.handlers.sendToPeer(node.deviceId, {
        type: 'mouse_scroll',
        dx: scaledDx,
        dy: scaledDy,
        scrollSpeed: effectiveScroll,
        x: nx,
        y: ny,
      });
    }
  }

  private clearAndroidKeyTrackers(): void {
    this.winSoloPending = false;
    this.prtscFiredOnDown = false;
    this.pressedOnceVks.clear();
    for (const entry of this.holdKeyState.values()) {
      clearTimeout(entry.timer);
      if (entry.repeater) clearInterval(entry.repeater);
    }
    this.holdKeyState.clear();
  }

  private handleRemoteKey(action: 'down' | 'up', vk: number, mods: number, unicodeText: string): void {
    if (this.focusedDeviceId === 'windows-host') return;
    const node = this.kvmRects().find((r) => r.deviceId === this.focusedDeviceId);
    if (!node) return;
    const os = this.handlers.getPeerOs(node.deviceId);
    const ctrl = (mods & 1) !== 0;
    const alt = (mods & 2) !== 0;
    const shift = (mods & 4) !== 0;
    const meta = (mods & 8) !== 0;

    // Check custom peripheral / macro key bindings first!
    if (!ctrl && !alt && !meta) {
      const customKeyAction = this.findBindingAction(`key:${vk}`);
      if (customKeyAction && customKeyAction !== 'default') {
        if (action === 'down') {
          if (!this.pressedOnceVks.has(vk)) {
            this.pressedOnceVks.add(vk);
            this.executeKvmButtonAction(node, customKeyAction);
          }
        } else {
          this.pressedOnceVks.delete(vk);
        }
        return;
      }
    }

    if (os === 'windows') {
      const mapped = VK_TO_KEY[vk];
      const code = mapped?.code || (vk >= 0x41 && vk <= 0x5a ? `Key${String.fromCharCode(vk)}` : vk >= 0x30 && vk <= 0x39 ? `Digit${String.fromCharCode(vk)}` : undefined);
      const key = mapped?.key || (vk >= 0x41 && vk <= 0x5a ? String.fromCharCode(vk).toLowerCase() : vk >= 0x30 && vk <= 0x39 ? String.fromCharCode(vk) : undefined);
      if (action === 'down' && unicodeText && !ctrl && !alt && !meta && unicodeText.length === 1 && unicodeText.charCodeAt(0) >= 32 && !mapped) {
        this.handlers.sendToPeer(node.deviceId, { type: 'kvm_input', kind: 'text', text: unicodeText });
      } else {
        this.handlers.sendToPeer(node.deviceId, {
          type: 'kvm_input',
          kind: 'key',
          action,
          code,
          key,
          ctrl,
          alt,
          shift,
          meta,
        });
      }
      return;
    }

    if (os === 'android') {
      const isWinKey = vk === 0x5b || vk === 0x5c;
      if (isWinKey) {
        if (action === 'down') {
          if (!this.pressedOnceVks.has(vk)) {
            this.pressedOnceVks.add(vk);
            this.winSoloPending = true;
          }
        } else {
          this.pressedOnceVks.delete(vk);
          if (this.winSoloPending) {
            this.winSoloPending = false;
            this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'MetaLeft', key: 'VoiceAssist' });
          }
        }
        return;
      }

      if (action === 'down' && this.winSoloPending) {
        this.winSoloPending = false;
      }

      // Hold vs Tap for PgUp (Prev / Rewind) and PgDn (Next / Fast Forward)
      if (vk === 0x21 || vk === 0x22) {
        const isPgUp = vk === 0x21;
        if (action === 'down') {
          if (this.holdKeyState.has(vk)) return; // ignore OS key-repeat flood
          const peerId = node.deviceId;
          const entry: { timer: NodeJS.Timeout; repeater?: NodeJS.Timeout; held: boolean; peerId: string } = {
            held: false,
            peerId,
            timer: setTimeout(() => {
              entry.held = true;
              const seekKey = isPgUp ? 'MediaRewind' : 'MediaFastForward';
              this.handlers.sendToPeer(peerId, { type: 'key', action: 'repeat', code: isPgUp ? 'PageUp' : 'PageDown', key: seekKey });
              entry.repeater = setInterval(() => {
                if (this.focusedDeviceId !== peerId) return;
                this.handlers.sendToPeer(peerId, { type: 'key', action: 'repeat', code: isPgUp ? 'PageUp' : 'PageDown', key: seekKey });
              }, 220);
            }, 300),
          };
          this.holdKeyState.set(vk, entry);
        } else {
          const entry = this.holdKeyState.get(vk);
          if (entry) {
            clearTimeout(entry.timer);
            if (entry.repeater) clearInterval(entry.repeater);
            this.holdKeyState.delete(vk);
            if (!entry.held) {
              this.handlers.sendToPeer(entry.peerId, {
                type: 'key',
                action: 'press',
                code: isPgUp ? 'PageUp' : 'PageDown',
                key: isPgUp ? 'MediaPrevious' : 'MediaNext',
              });
            }
          }
        }
        return;
      }

      // PrintScreen (VK_SNAPSHOT 0x2C) -> Take Android Screenshot (handles drivers that only emit WM_KEYUP or both)
      if (vk === 0x2c) {
        if (action === 'down') {
          if (!this.prtscFiredOnDown) {
            this.prtscFiredOnDown = true;
            this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'PrintScreen', key: 'TakeScreenshot' });
          }
        } else {
          if (!this.prtscFiredOnDown) {
            this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: 'PrintScreen', key: 'TakeScreenshot' });
          }
          this.prtscFiredOnDown = false;
        }
        return;
      }

      // Custom / D-Pad Learnable F8..F12: Tap executes/opens learn if unassigned; Hold >= 900ms starts D-Pad learn!
      if (vk >= 0x77 && vk <= 0x7b) {
        const slot = `F${vk - 0x77 + 8}`;
        if (action === 'down') {
          if (this.holdKeyState.has(vk)) return;
          const peerId = node.deviceId;
          const entry: { timer: NodeJS.Timeout; repeater?: NodeJS.Timeout; held: boolean; peerId: string } = {
            held: false,
            peerId,
            timer: setTimeout(() => {
              entry.held = true;
              this.handlers.sendToPeer(peerId, { type: 'start_learn_dpad_key', slot });
            }, 900),
          };
          this.holdKeyState.set(vk, entry);
        } else {
          const entry = this.holdKeyState.get(vk);
          if (entry) {
            clearTimeout(entry.timer);
            this.holdKeyState.delete(vk);
            if (!entry.held) {
              this.handlers.sendToPeer(entry.peerId, { type: 'key', action: 'press', code: slot, key: slot });
            }
          }
        }
        return;
      }

      if (action === 'up') {
        this.pressedOnceVks.delete(vk);
        return;
      }

      // Windows-style Ctrl combos on Android
      if (ctrl && !alt && !meta) {
        if (vk === 0x43) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Copy' }); return; }
        if (vk === 0x56) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Paste' }); return; }
        if (vk === 0x58) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Cut' }); return; }
        if (vk === 0x41) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'SelectAll' }); return; }
        if (vk === 0x5a) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Undo' }); return; }
        if (vk === 0x53) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Save' }); return; }
        if (vk === 0x4e) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'New' }); return; }
        if (vk === 0x4f) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'OpenFile' }); return; }
        if (vk === 0x50) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'Print' }); return; }
      }

      // Windows + key combos (Win+E Files, Win+I Settings, Win+Tab Recents)
      if (meta && !ctrl && !alt) {
        if (vk === 0x45) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'OpenFilesManager' }); return; }
        if (vk === 0x49) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'OpenSettings' }); return; }
        if (vk === 0x09) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'RecentsOpen' }); return; }
      }

      // Alt + Tab (Recents) & Alt + F4 (Close current app)
      if (alt && !ctrl && !meta) {
        if (vk === 0x09) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'RecentsOpen' }); return; }
        if (vk === 0x73) { this.handlers.sendToPeer(node.deviceId, { type: 'key', key: 'CloseCurrentApp' }); return; }
      }

      const mapped = VK_TO_KEY[vk];
      if (mapped?.androidKey) {
        if (mapped.androidKey === 'Back') {
          this.handlers.sendToPeer(node.deviceId, { type: 'android_action', action: 'back' });
        } else if (mapped.androidKey === 'Space' && unicodeText === ' ') {
          this.handlers.sendToPeer(node.deviceId, { type: 'text', text: ' ' });
        } else {
          // Ignore key auto-repeat floods on F1-F7 & RecentsOpen/Escape one-shot system keys
          if ((vk >= 0x70 && vk <= 0x76) || vk === 0x09 || vk === 0x1b) {
            if (this.pressedOnceVks.has(vk)) return;
            this.pressedOnceVks.add(vk);
          }
          this.handlers.sendToPeer(node.deviceId, { type: 'key', action: 'press', code: mapped.code, key: mapped.androidKey });
        }
        return;
      }

      if (unicodeText && !ctrl && !alt && !meta) {
        this.handlers.sendToPeer(node.deviceId, { type: 'text', text: unicodeText });
      }
    }
  }

  private emitStatus(): void {
    this.handlers.onFocusChanged?.(this.getStatus());
  }
}
