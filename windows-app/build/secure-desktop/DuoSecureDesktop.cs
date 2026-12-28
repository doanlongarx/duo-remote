// DUO Secure Desktop Service & Active-Session Capture/Input Agent
// Captures and controls Windows Lock Screen / Login Screen (WinSta0\Winlogon) and UAC Secure Desktop
// using standard documented Windows Service (Session 0 -> WTSGetActiveConsoleSessionId -> CreateProcessAsUser)
// and OpenInputDesktop / SetThreadDesktop / BitBlt / SendInput APIs.
//
// Build (zero external dependencies — uses built-in .NET Framework 4.x on every Windows 10/11):
//   C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe /nologo /optimize+ /platform:x64
//     /r:System.ServiceProcess.dll /r:System.Drawing.dll /r:System.Web.Extensions.dll
//     /out:duo-secure-desktop.exe DuoSecureDesktop.cs

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.ServiceProcess;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace DuoSecureDesktop
{
    internal static class Native
    {
        public const int SM_CXSCREEN = 0;
        public const int SM_CYSCREEN = 1;
        public const int UOI_NAME = 2;
        public const uint SRCCOPY = 0x00CC0020;
        public const uint CAPTUREBLT = 0x40000000;
        public const uint DESKTOP_READOBJECTS = 0x0001;
        public const uint DESKTOP_CREATEWINDOW = 0x0002;
        public const uint DESKTOP_WRITEOBJECTS = 0x0080;
        public const uint DESKTOP_SWITCHDESKTOP = 0x0100;
        public const uint DESKTOP_ALL = 0x000F01FF;
        public const uint CURSOR_SHOWING = 0x00000001;
        public const uint DI_NORMAL = 0x0003;

        public const uint TOKEN_ALL_ACCESS = 0x000F01FF;
        public const int SecurityIdentification = 1;
        public const int TokenPrimary = 1;
        public const int TokenSessionId = 12;
        public const uint CREATE_NO_WINDOW = 0x08000000;
        public const uint NORMAL_PRIORITY_CLASS = 0x00000020;
        public const uint CREATE_UNICODE_ENVIRONMENT = 0x00000400;

        public const uint INPUT_MOUSE = 0;
        public const uint INPUT_KEYBOARD = 1;
        public const uint MOUSEEVENTF_MOVE = 0x0001;
        public const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
        public const uint MOUSEEVENTF_LEFTUP = 0x0004;
        public const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
        public const uint MOUSEEVENTF_RIGHTUP = 0x0010;
        public const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
        public const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
        public const uint MOUSEEVENTF_WHEEL = 0x0800;
        public const uint MOUSEEVENTF_ABSOLUTE = 0x8000;

        public const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
        public const uint KEYEVENTF_KEYUP = 0x0002;
        public const uint KEYEVENTF_UNICODE = 0x0004;

        [DllImport("user32.dll")]
        public static extern bool SetProcessDPIAware();

        [DllImport("user32.dll")]
        public static extern bool SetProcessDpiAwarenessContext(IntPtr value);

        [DllImport("user32.dll")]
        public static extern int GetSystemMetrics(int nIndex);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool SetThreadDesktop(IntPtr hDesktop);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern bool CloseDesktop(IntPtr hDesktop);

        [DllImport("user32.dll", SetLastError = true)]
        public static extern IntPtr GetThreadDesktop(uint dwThreadId);

        [DllImport("kernel32.dll")]
        public static extern uint GetCurrentThreadId();

        [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        public static extern bool GetUserObjectInformationW(
            IntPtr hObj,
            int nIndex,
            [Out] byte[] pvInfo,
            uint nLength,
            out uint lpnLengthNeeded
        );

        [DllImport("user32.dll")]
        public static extern IntPtr GetDC(IntPtr hWnd);

        [DllImport("user32.dll")]
        public static extern int ReleaseDC(IntPtr hWnd, IntPtr hDC);

        [DllImport("gdi32.dll")]
        public static extern IntPtr CreateCompatibleDC(IntPtr hdc);

        [DllImport("gdi32.dll")]
        public static extern IntPtr CreateCompatibleBitmap(IntPtr hdc, int nWidth, int nHeight);

        [DllImport("gdi32.dll")]
        public static extern IntPtr SelectObject(IntPtr hdc, IntPtr hgdiobj);

        [DllImport("gdi32.dll")]
        public static extern bool BitBlt(
            IntPtr hdcDest, int nXDest, int nYDest, int nWidth, int nHeight,
            IntPtr hdcSrc, int nXSrc, int nYSrc, uint dwRop
        );

        [DllImport("gdi32.dll")]
        public static extern bool DeleteObject(IntPtr hObject);

        [DllImport("gdi32.dll")]
        public static extern bool DeleteDC(IntPtr hdc);

        [StructLayout(LayoutKind.Sequential)]
        public struct POINT { public int x; public int y; }

        [StructLayout(LayoutKind.Sequential)]
        public struct CURSORINFO
        {
            public int cbSize;
            public uint flags;
            public IntPtr hCursor;
            public POINT ptScreenPos;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct ICONINFO
        {
            public bool fIcon;
            public int xHotspot;
            public int yHotspot;
            public IntPtr hbmMask;
            public IntPtr hbmColor;
        }

        [DllImport("user32.dll")]
        public static extern bool GetCursorInfo(ref CURSORINFO pci);

        [DllImport("user32.dll")]
        public static extern bool GetIconInfo(IntPtr hIcon, out ICONINFO piconinfo);

        [DllImport("user32.dll")]
        public static extern IntPtr CopyIcon(IntPtr hIcon);

        [DllImport("user32.dll")]
        public static extern bool DestroyIcon(IntPtr hIcon);

        [DllImport("user32.dll")]
        public static extern bool DrawIconEx(
            IntPtr hdc, int xLeft, int yTop, IntPtr hIcon,
            int cxWidth, int cyHeight, uint istepIfAniCur,
            IntPtr hbrFlickerFreeDraw, uint diFlags
        );

        [DllImport("kernel32.dll")]
        public static extern uint WTSGetActiveConsoleSessionId();

        [DllImport("kernel32.dll")]
        public static extern IntPtr GetCurrentProcess();

        [DllImport("kernel32.dll", SetLastError = true)]
        public static extern bool CloseHandle(IntPtr hObject);

        [DllImport("advapi32.dll", SetLastError = true)]
        public static extern bool OpenProcessToken(IntPtr ProcessHandle, uint DesiredAccess, out IntPtr TokenHandle);

        [DllImport("advapi32.dll", SetLastError = true)]
        public static extern bool DuplicateTokenEx(
            IntPtr hExistingToken,
            uint dwDesiredAccess,
            IntPtr lpTokenAttributes,
            int ImpersonationLevel,
            int TokenType,
            out IntPtr phNewToken
        );

        [DllImport("advapi32.dll", SetLastError = true)]
        public static extern bool SetTokenInformation(
            IntPtr TokenHandle,
            int TokenInformationClass,
            ref uint TokenInformation,
            uint TokenInformationLength
        );

        [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
        public struct STARTUPINFO
        {
            public int cb;
            public string lpReserved;
            public string lpDesktop;
            public string lpTitle;
            public uint dwX;
            public uint dwY;
            public uint dwXSize;
            public uint dwYSize;
            public uint dwXCountChars;
            public uint dwYCountChars;
            public uint dwFillAttribute;
            public uint dwFlags;
            public short wShowWindow;
            public short cbReserved2;
            public IntPtr lpReserved2;
            public IntPtr hStdInput;
            public IntPtr hStdOutput;
            public IntPtr hStdError;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct PROCESS_INFORMATION
        {
            public IntPtr hProcess;
            public IntPtr hThread;
            public uint dwProcessId;
            public uint dwThreadId;
        }

        [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        public static extern bool CreateProcessAsUserW(
            IntPtr hToken,
            string lpApplicationName,
            string lpCommandLine,
            IntPtr lpProcessAttributes,
            IntPtr lpThreadAttributes,
            bool bInheritHandles,
            uint dwCreationFlags,
            IntPtr lpEnvironment,
            string lpCurrentDirectory,
            ref STARTUPINFO lpStartupInfo,
            out PROCESS_INFORMATION lpProcessInformation
        );

        [StructLayout(LayoutKind.Sequential)]
        public struct MOUSEINPUT
        {
            public int dx;
            public int dy;
            public uint mouseData;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct KEYBDINPUT
        {
            public ushort wVk;
            public ushort wScan;
            public uint dwFlags;
            public uint time;
            public IntPtr dwExtraInfo;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct HARDWAREINPUT
        {
            public uint uMsg;
            public ushort wParamL;
            public ushort wParamH;
        }

        [StructLayout(LayoutKind.Explicit)]
        public struct InputUnion
        {
            [FieldOffset(0)] public MOUSEINPUT mi;
            [FieldOffset(0)] public KEYBDINPUT ki;
            [FieldOffset(0)] public HARDWAREINPUT hi;
        }

        [StructLayout(LayoutKind.Sequential)]
        public struct INPUT
        {
            public uint type;
            public InputUnion U;
        }

        [DllImport("user32.dll", SetLastError = true)]
        public static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);

        [DllImport("sas.dll", SetLastError = true)]
        public static extern void SendSAS(bool asUser);

        public static string GetDesktopName(IntPtr hDesk)
        {
            if (hDesk == IntPtr.Zero) return "Unknown";
            uint needed;
            byte[] buf = new byte[256];
            if (GetUserObjectInformationW(hDesk, UOI_NAME, buf, (uint)buf.Length, out needed) && needed >= 2)
            {
                int len = (int)Math.Min(needed, (uint)buf.Length);
                return Encoding.Unicode.GetString(buf, 0, len).TrimEnd('\0');
            }
            return "Unknown";
        }
    }

    internal static class DesktopOps
    {
        private static readonly ImageCodecInfo JpegCodec = FindJpegCodec();

        private static ImageCodecInfo FindJpegCodec()
        {
            foreach (var c in ImageCodecInfo.GetImageEncoders())
            {
                if (c.MimeType == "image/jpeg") return c;
            }
            return null;
        }

        public static bool RunOnInputDesktop(Action<string> action, out string desktopName)
        {
            string resolvedName = "Unknown";
            bool ok = false;
            Exception err = null;

            // Execute on a fresh windowless worker thread so SetThreadDesktop() ALWAYS succeeds
            // even across rapid Default <-> Winlogon transitions (avoids Win32 ERROR_BUSY 170).
            var done = new ManualResetEventSlim(false);
            var th = new Thread(() =>
            {
                IntPtr hDesk = IntPtr.Zero;
                try
                {
                    hDesk = Native.OpenInputDesktop(0, false, Native.DESKTOP_ALL);
                    if (hDesk == IntPtr.Zero)
                    {
                        hDesk = Native.OpenInputDesktop(
                            0,
                            false,
                            Native.DESKTOP_READOBJECTS | Native.DESKTOP_WRITEOBJECTS | Native.DESKTOP_SWITCHDESKTOP
                        );
                    }
                    if (hDesk == IntPtr.Zero)
                    {
                        hDesk = Native.OpenInputDesktop(0, false, Native.DESKTOP_READOBJECTS);
                    }
                    if (hDesk != IntPtr.Zero)
                    {
                        resolvedName = Native.GetDesktopName(hDesk);
                        Native.SetThreadDesktop(hDesk);
                    }
                    else
                    {
                        IntPtr curDesk = Native.GetThreadDesktop(Native.GetCurrentThreadId());
                        if (curDesk != IntPtr.Zero) resolvedName = Native.GetDesktopName(curDesk);
                    }
                    action(resolvedName);
                    ok = true;
                }
                catch (Exception ex)
                {
                    err = ex;
                }
                finally
                {
                    if (hDesk != IntPtr.Zero) Native.CloseDesktop(hDesk);
                    done.Set();
                }
            });
            th.IsBackground = true;
            th.Start();
            done.Wait(3000);
            desktopName = resolvedName;
            if (err != null) return false;
            return ok;
        }

        public static void ProbeDesktop(out string desktopName, out int width, out int height)
        {
            int w = 1920, h = 1080;
            RunOnInputDesktop((_) =>
            {
                int cx = Native.GetSystemMetrics(Native.SM_CXSCREEN);
                int cy = Native.GetSystemMetrics(Native.SM_CYSCREEN);
                if (cx > 0 && cy > 0) { w = cx; h = cy; }
            }, out desktopName);
            width = w;
            height = h;
        }

        public static byte[] CaptureFrameJpeg(int maxWidth, int quality, out string desktopName, out int outW, out int outH)
        {
            byte[] jpegBytes = null;
            int capW = 0, capH = 0;

            RunOnInputDesktop((_) =>
            {
                int srcW = Native.GetSystemMetrics(Native.SM_CXSCREEN);
                int srcH = Native.GetSystemMetrics(Native.SM_CYSCREEN);
                if (srcW <= 0 || srcH <= 0) { srcW = 1920; srcH = 1080; }

                IntPtr hScreenDC = Native.GetDC(IntPtr.Zero);
                if (hScreenDC == IntPtr.Zero) return;
                IntPtr hMemDC = IntPtr.Zero;
                IntPtr hBmp = IntPtr.Zero;
                IntPtr hOld = IntPtr.Zero;
                try
                {
                    hMemDC = Native.CreateCompatibleDC(hScreenDC);
                    hBmp = Native.CreateCompatibleBitmap(hScreenDC, srcW, srcH);
                    hOld = Native.SelectObject(hMemDC, hBmp);
                    Native.BitBlt(hMemDC, 0, 0, srcW, srcH, hScreenDC, 0, 0, Native.SRCCOPY | Native.CAPTUREBLT);

                    // Draw live Windows cursor onto the Lock/Login Screen capture
                    try
                    {
                        var ci = new Native.CURSORINFO { cbSize = Marshal.SizeOf(typeof(Native.CURSORINFO)) };
                        if (Native.GetCursorInfo(ref ci) && (ci.flags & Native.CURSOR_SHOWING) != 0 && ci.hCursor != IntPtr.Zero)
                        {
                            IntPtr hIcon = Native.CopyIcon(ci.hCursor);
                            if (hIcon != IntPtr.Zero)
                            {
                                try
                                {
                                    Native.ICONINFO ii;
                                    int drawX = ci.ptScreenPos.x;
                                    int drawY = ci.ptScreenPos.y;
                                    if (Native.GetIconInfo(hIcon, out ii))
                                    {
                                        drawX -= ii.xHotspot;
                                        drawY -= ii.yHotspot;
                                        if (ii.hbmMask != IntPtr.Zero) Native.DeleteObject(ii.hbmMask);
                                        if (ii.hbmColor != IntPtr.Zero) Native.DeleteObject(ii.hbmColor);
                                    }
                                    Native.DrawIconEx(hMemDC, drawX, drawY, hIcon, 0, 0, 0, IntPtr.Zero, Native.DI_NORMAL);
                                }
                                finally
                                {
                                    Native.DestroyIcon(hIcon);
                                }
                            }
                        }
                    }
                    catch { /* non-fatal cursor overlay */ }

                    Native.SelectObject(hMemDC, hOld);
                    hOld = IntPtr.Zero;

                    using (Bitmap rawBmp = Image.FromHbitmap(hBmp))
                    {
                        int dstW = srcW;
                        int dstH = srcH;
                        if (maxWidth > 0 && srcW > maxWidth)
                        {
                            double scale = (double)maxWidth / (double)srcW;
                            dstW = Math.Max(320, (int)Math.Round(srcW * scale) & ~1);
                            dstH = Math.Max(240, (int)Math.Round(srcH * scale) & ~1);
                        }
                        capW = dstW;
                        capH = dstH;

                        using (var ms = new MemoryStream(128 * 1024))
                        {
                            var encParams = new EncoderParameters(1);
                            encParams.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, Math.Max(35L, Math.Min(92L, (long)quality)));
                            if (dstW != srcW || dstH != srcH)
                            {
                                using (var resized = new Bitmap(dstW, dstH, PixelFormat.Format24bppRgb))
                                {
                                    using (var g = Graphics.FromImage(resized))
                                    {
                                        g.InterpolationMode = InterpolationMode.Bilinear;
                                        g.CompositingQuality = CompositingQuality.HighSpeed;
                                        g.SmoothingMode = SmoothingMode.None;
                                        g.DrawImage(rawBmp, 0, 0, dstW, dstH);
                                    }
                                    if (JpegCodec != null) resized.Save(ms, JpegCodec, encParams);
                                    else resized.Save(ms, ImageFormat.Jpeg);
                                }
                            }
                            else
                            {
                                if (JpegCodec != null) rawBmp.Save(ms, JpegCodec, encParams);
                                else rawBmp.Save(ms, ImageFormat.Jpeg);
                            }
                            jpegBytes = ms.ToArray();
                        }
                    }
                }
                finally
                {
                    if (hOld != IntPtr.Zero && hMemDC != IntPtr.Zero) Native.SelectObject(hMemDC, hOld);
                    if (hBmp != IntPtr.Zero) Native.DeleteObject(hBmp);
                    if (hMemDC != IntPtr.Zero) Native.DeleteDC(hMemDC);
                    Native.ReleaseDC(IntPtr.Zero, hScreenDC);
                }
            }, out desktopName);

            outW = capW;
            outH = capH;
            return jpegBytes;
        }

        private static int ClampAbs(double norm)
        {
            double c = Math.Max(0.0, Math.Min(1.0, norm));
            return (int)Math.Round(c * 65535.0);
        }

        private static void SendSingleMouse(uint flags, int dx, int dy, uint mouseData)
        {
            var arr = new Native.INPUT[1];
            arr[0].type = Native.INPUT_MOUSE;
            arr[0].U.mi.dx = dx;
            arr[0].U.mi.dy = dy;
            arr[0].U.mi.mouseData = mouseData;
            arr[0].U.mi.dwFlags = flags;
            Native.SendInput(1, arr, Marshal.SizeOf(typeof(Native.INPUT)));
        }

        private static void SendSingleVk(ushort vk, bool keyUp, bool extended)
        {
            var arr = new Native.INPUT[1];
            arr[0].type = Native.INPUT_KEYBOARD;
            arr[0].U.ki.wVk = vk;
            arr[0].U.ki.wScan = 0;
            arr[0].U.ki.dwFlags = (keyUp ? Native.KEYEVENTF_KEYUP : 0u) | (extended ? Native.KEYEVENTF_EXTENDEDKEY : 0u);
            Native.SendInput(1, arr, Marshal.SizeOf(typeof(Native.INPUT)));
        }

        private static void SendUnicodeString(string text)
        {
            if (string.IsNullOrEmpty(text)) return;
            var list = new List<Native.INPUT>(text.Length * 2);
            foreach (char ch in text)
            {
                if (ch == '\r') continue;
                if (ch == '\n')
                {
                    SendSingleVk(0x0D, false, false);
                    SendSingleVk(0x0D, true, false);
                    continue;
                }
                var down = new Native.INPUT { type = Native.INPUT_KEYBOARD };
                down.U.ki.wVk = 0;
                down.U.ki.wScan = ch;
                down.U.ki.dwFlags = Native.KEYEVENTF_UNICODE;
                var up = new Native.INPUT { type = Native.INPUT_KEYBOARD };
                up.U.ki.wVk = 0;
                up.U.ki.wScan = ch;
                up.U.ki.dwFlags = Native.KEYEVENTF_UNICODE | Native.KEYEVENTF_KEYUP;
                list.Add(down);
                list.Add(up);
            }
            if (list.Count > 0)
            {
                Native.SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(Native.INPUT)));
            }
        }

        private static ushort MapKeyToVk(string key, string code, out bool extended)
        {
            extended = false;
            string k = (key ?? "").Trim();
            string c = (code ?? "").Trim();
            switch (k)
            {
                case "Enter": return 0x0D;
                case "Backspace": return 0x08;
                case "Tab": return 0x09;
                case "Escape": return 0x1B;
                case "Space": case " ": return 0x20;
                case "Delete": extended = true; return 0x2E;
                case "Insert": extended = true; return 0x2D;
                case "Home": extended = true; return 0x24;
                case "End": extended = true; return 0x23;
                case "PageUp": extended = true; return 0x21;
                case "PageDown": extended = true; return 0x22;
                case "ArrowLeft": extended = true; return 0x25;
                case "ArrowUp": extended = true; return 0x26;
                case "ArrowRight": extended = true; return 0x27;
                case "ArrowDown": extended = true; return 0x28;
                case "Meta": case "Win": case "OS": extended = true; return 0x5B;
                case "Control": return 0x11;
                case "Shift": return 0x10;
                case "Alt": return 0x12;
                case "CapsLock": return 0x14;
            }
            if (k.Length == 1)
            {
                char ch = char.ToUpperInvariant(k[0]);
                if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')) return ch;
            }
            if (c.StartsWith("Key") && c.Length == 4) return char.ToUpperInvariant(c[3]);
            if (c.StartsWith("Digit") && c.Length == 6) return c[5];
            return 0;
        }

        public static bool InjectInputJson(Dictionary<string, object> msg)
        {
            if (msg == null || !msg.ContainsKey("type")) return false;
            string type = Convert.ToString(msg["type"] ?? "");
            string desk;
            return RunOnInputDesktop((_) =>
            {
                Func<string, double, double> getDouble = (k, def) =>
                {
                    if (!msg.ContainsKey(k) || msg[k] == null) return def;
                    try { return Convert.ToDouble(msg[k]); } catch { return def; }
                };
                Func<string, string, string> getStr = (k, def) =>
                {
                    if (!msg.ContainsKey(k) || msg[k] == null) return def;
                    return Convert.ToString(msg[k]) ?? def;
                };
                Func<string, bool> getBool = (k) =>
                {
                    if (!msg.ContainsKey(k) || msg[k] == null) return false;
                    try { return Convert.ToBoolean(msg[k]); } catch { return false; }
                };

                switch (type)
                {
                    case "mouse_move":
                    {
                        if (getBool("relative"))
                        {
                            SendSingleMouse(Native.MOUSEEVENTF_MOVE, (int)Math.Round(getDouble("dx", 0)), (int)Math.Round(getDouble("dy", 0)), 0);
                        }
                        else
                        {
                            int ax = ClampAbs(getDouble("x", getDouble("nx", 0.5)));
                            int ay = ClampAbs(getDouble("y", getDouble("ny", 0.5)));
                            SendSingleMouse(Native.MOUSEEVENTF_MOVE | Native.MOUSEEVENTF_ABSOLUTE, ax, ay, 0);
                        }
                        break;
                    }
                    case "mouse_button":
                    {
                        if (msg.ContainsKey("x") && msg.ContainsKey("y"))
                        {
                            SendSingleMouse(Native.MOUSEEVENTF_MOVE | Native.MOUSEEVENTF_ABSOLUTE, ClampAbs(getDouble("x", 0.5)), ClampAbs(getDouble("y", 0.5)), 0);
                        }
                        string btn = getStr("button", "left");
                        string act = getStr("action", "click");
                        uint downFlag = btn == "right" ? Native.MOUSEEVENTF_RIGHTDOWN : (btn == "middle" ? Native.MOUSEEVENTF_MIDDLEDOWN : Native.MOUSEEVENTF_LEFTDOWN);
                        uint upFlag = btn == "right" ? Native.MOUSEEVENTF_RIGHTUP : (btn == "middle" ? Native.MOUSEEVENTF_MIDDLEUP : Native.MOUSEEVENTF_LEFTUP);
                        if (act == "down") SendSingleMouse(downFlag, 0, 0, 0);
                        else if (act == "up") SendSingleMouse(upFlag, 0, 0, 0);
                        else if (act == "dblclick")
                        {
                            SendSingleMouse(downFlag, 0, 0, 0); SendSingleMouse(upFlag, 0, 0, 0);
                            Thread.Sleep(25);
                            SendSingleMouse(downFlag, 0, 0, 0); SendSingleMouse(upFlag, 0, 0, 0);
                        }
                        else
                        {
                            SendSingleMouse(downFlag, 0, 0, 0); SendSingleMouse(upFlag, 0, 0, 0);
                        }
                        break;
                    }
                    case "mouse_scroll":
                    {
                        int dy = (int)Math.Round(getDouble("dy", 0));
                        if (dy != 0)
                        {
                            int wheelDelta = Math.Max(-480, Math.Min(480, -dy * 120));
                            SendSingleMouse(Native.MOUSEEVENTF_WHEEL, 0, 0, unchecked((uint)wheelDelta));
                        }
                        break;
                    }
                    case "text":
                    {
                        SendUnicodeString(getStr("text", ""));
                        break;
                    }
                    case "text_delta":
                    {
                        int del = Math.Max(0, Math.Min(64, (int)getDouble("deleteBefore", 0)));
                        for (int i = 0; i < del; i++)
                        {
                            SendSingleVk(0x08, false, false);
                            SendSingleVk(0x08, true, false);
                        }
                        SendUnicodeString(getStr("text", ""));
                        break;
                    }
                    case "key":
                    {
                        string k = getStr("key", "");
                        string c = getStr("code", "");
                        string act = getStr("action", "press");
                        bool ctrl = getBool("ctrl");
                        bool alt = getBool("alt");
                        bool shift = getBool("shift");
                        bool meta = getBool("meta");
                        if (ctrl && alt && (k == "Delete" || c == "Delete"))
                        {
                            try { Native.SendSAS(false); } catch { /* ignore */ }
                            break;
                        }
                        bool ext;
                        ushort vk = MapKeyToVk(k, c, out ext);
                        if (vk == 0 && k.Length == 1 && !ctrl && !alt && !meta)
                        {
                            if (act != "up") SendUnicodeString(k);
                            break;
                        }
                        if (vk == 0) break;
                        if (act == "down") SendSingleVk(vk, false, ext);
                        else if (act == "up") SendSingleVk(vk, true, ext);
                        else
                        {
                            if (ctrl) SendSingleVk(0x11, false, false);
                            if (alt) SendSingleVk(0x12, false, false);
                            if (shift) SendSingleVk(0x10, false, false);
                            if (meta) SendSingleVk(0x5B, false, true);
                            SendSingleVk(vk, false, ext);
                            SendSingleVk(vk, true, ext);
                            if (meta) SendSingleVk(0x5B, true, true);
                            if (shift) SendSingleVk(0x10, true, false);
                            if (alt) SendSingleVk(0x12, true, false);
                            if (ctrl) SendSingleVk(0x11, true, false);
                        }
                        break;
                    }
                    case "win_shortcut":
                    {
                        string sc = getStr("shortcut", "");
                        if (sc == "ctrl_alt_del")
                        {
                            try { Native.SendSAS(false); } catch { /* ignore */ }
                        }
                        else if (sc == "enter")
                        {
                            SendSingleVk(0x0D, false, false);
                            SendSingleVk(0x0D, true, false);
                        }
                        else if (sc == "escape")
                        {
                            SendSingleVk(0x1B, false, false);
                            SendSingleVk(0x1B, true, false);
                        }
                        break;
                    }
                }
            }, out desk);
        }
    }

    internal sealed class LoopbackAgentServer
    {
        public const int Port = 19847;
        private readonly JavaScriptSerializer _json = new JavaScriptSerializer();
        private volatile bool _running;
        private TcpListener _listener;

        public void RunBlocking()
        {
            try { Native.SetProcessDpiAwarenessContext(new IntPtr(-4)); }
            catch { try { Native.SetProcessDPIAware(); } catch { } }

            _running = true;
            _listener = new TcpListener(IPAddress.Loopback, Port);
            _listener.Server.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            _listener.Start(16);

            while (_running)
            {
                try
                {
                    TcpClient client = _listener.AcceptTcpClient();
                    client.NoDelay = true;
                    client.ReceiveTimeout = 4000;
                    client.SendTimeout = 4000;
                    ThreadPool.QueueUserWorkItem(_ => HandleClient(client));
                }
                catch
                {
                    if (!_running) break;
                    Thread.Sleep(50);
                }
            }
        }

        public void Stop()
        {
            _running = false;
            try { if (_listener != null) _listener.Stop(); } catch { }
        }

        private void HandleClient(TcpClient client)
        {
            using (client)
            using (NetworkStream ns = client.GetStream())
            {
                try
                {
                    string reqLine;
                    int contentLength;
                    if (!ReadHttpRequestHeaders(ns, out reqLine, out contentLength)) return;
                    string[] parts = reqLine.Split(' ');
                    if (parts.Length < 2) return;
                    string method = parts[0].ToUpperInvariant();
                    string rawPath = parts[1];
                    string pathOnly = rawPath;
                    var query = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
                    int qIdx = rawPath.IndexOf('?');
                    if (qIdx >= 0)
                    {
                        pathOnly = rawPath.Substring(0, qIdx);
                        foreach (string kv in rawPath.Substring(qIdx + 1).Split('&'))
                        {
                            int eq = kv.IndexOf('=');
                            if (eq > 0) query[kv.Substring(0, eq)] = Uri.UnescapeDataString(kv.Substring(eq + 1));
                        }
                    }

                    byte[] body = null;
                    if (contentLength > 0 && contentLength <= 256 * 1024)
                    {
                        body = ReadExact(ns, contentLength);
                    }

                    if (method == "GET" && pathOnly == "/status")
                    {
                        string desk;
                        int w, h;
                        DesktopOps.ProbeDesktop(out desk, out w, out h);
                        bool isSecure = !string.Equals(desk, "Default", StringComparison.OrdinalIgnoreCase)
                            && !string.Equals(desk, "Unknown", StringComparison.OrdinalIgnoreCase);
                        bool isSystem = false;
                        try { isSystem = WindowsIdentity.GetCurrent().IsSystem; } catch { }
                        string payload = _json.Serialize(new Dictionary<string, object>
                        {
                            { "ok", true },
                            { "desktop", desk },
                            { "secureDesktop", isSecure },
                            { "width", w },
                            { "height", h },
                            { "sessionId", Process.GetCurrentProcess().SessionId },
                            { "isSystem", isSystem }
                        });
                        WriteResponse(ns, 200, "application/json", Encoding.UTF8.GetBytes(payload), null);
                        return;
                    }

                    if (method == "GET" && pathOnly == "/frame.jpg")
                    {
                        int maxW = 1280;
                        int qual = 72;
                        if (query.ContainsKey("w")) int.TryParse(query["w"], out maxW);
                        if (query.ContainsKey("q")) int.TryParse(query["q"], out qual);
                        string desk;
                        int outW, outH;
                        byte[] jpg = DesktopOps.CaptureFrameJpeg(maxW, qual, out desk, out outW, out outH);
                        if (jpg == null || jpg.Length == 0)
                        {
                            WriteResponse(ns, 503, "application/json", Encoding.UTF8.GetBytes("{\"ok\":false,\"error\":\"capture_failed\"}"), null);
                            return;
                        }
                        bool isSecure = !string.Equals(desk, "Default", StringComparison.OrdinalIgnoreCase)
                            && !string.Equals(desk, "Unknown", StringComparison.OrdinalIgnoreCase);
                        var headers = new Dictionary<string, string>
                        {
                            { "X-Duo-Desktop", desk },
                            { "X-Duo-Secure", isSecure ? "1" : "0" },
                            { "X-Duo-Width", outW.ToString() },
                            { "X-Duo-Height", outH.ToString() }
                        };
                        WriteResponse(ns, 200, "image/jpeg", jpg, headers);
                        return;
                    }

                    if (method == "POST" && pathOnly == "/input")
                    {
                        bool ok = false;
                        if (body != null && body.Length > 0)
                        {
                            string txt = Encoding.UTF8.GetString(body);
                            var parsed = _json.Deserialize<Dictionary<string, object>>(txt);
                            ok = DesktopOps.InjectInputJson(parsed);
                        }
                        WriteResponse(ns, 200, "application/json", Encoding.UTF8.GetBytes(ok ? "{\"ok\":true}" : "{\"ok\":false}"), null);
                        return;
                    }

                    WriteResponse(ns, 404, "application/json", Encoding.UTF8.GetBytes("{\"ok\":false}"), null);
                }
                catch
                {
                    // ignore per-client errors
                }
            }
        }

        private static bool ReadHttpRequestHeaders(NetworkStream ns, out string requestLine, out int contentLength)
        {
            requestLine = null;
            contentLength = 0;
            var ms = new MemoryStream(1024);
            int prev3 = 0, prev2 = 0, prev1 = 0;
            while (ms.Length < 16384)
            {
                int b = ns.ReadByte();
                if (b < 0) return false;
                ms.WriteByte((byte)b);
                if (prev3 == '\r' && prev2 == '\n' && prev1 == '\r' && b == '\n') break;
                prev3 = prev2; prev2 = prev1; prev1 = b;
            }
            string headerText = Encoding.ASCII.GetString(ms.ToArray());
            string[] lines = headerText.Split(new[] { "\r\n" }, StringSplitOptions.RemoveEmptyEntries);
            if (lines.Length == 0) return false;
            requestLine = lines[0];
            for (int i = 1; i < lines.Length; i++)
            {
                if (lines[i].StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase))
                {
                    int.TryParse(lines[i].Substring(15).Trim(), out contentLength);
                }
            }
            return true;
        }

        private static byte[] ReadExact(NetworkStream ns, int len)
        {
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len)
            {
                int n = ns.Read(buf, off, len - off);
                if (n <= 0) break;
                off += n;
            }
            return buf;
        }

        private static void WriteResponse(NetworkStream ns, int code, string contentType, byte[] body, Dictionary<string, string> extraHeaders)
        {
            string statusText = code == 200 ? "OK" : (code == 404 ? "Not Found" : "Service Unavailable");
            var sb = new StringBuilder();
            sb.AppendFormat("HTTP/1.1 {0} {1}\r\n", code, statusText);
            sb.AppendFormat("Content-Type: {0}\r\n", contentType);
            sb.AppendFormat("Content-Length: {0}\r\n", body.Length);
            sb.Append("Cache-Control: no-store\r\n");
            sb.Append("Connection: close\r\n");
            if (extraHeaders != null)
            {
                foreach (var kv in extraHeaders)
                {
                    sb.AppendFormat("{0}: {1}\r\n", kv.Key, kv.Value);
                }
            }
            sb.Append("\r\n");
            byte[] hdr = Encoding.ASCII.GetBytes(sb.ToString());
            ns.Write(hdr, 0, hdr.Length);
            if (body.Length > 0) ns.Write(body, 0, body.Length);
            ns.Flush();
        }
    }

    internal sealed class DuoSecureService : ServiceBase
    {
        public const string ServiceNameConst = "DUOSecureDesktopSvc";
        private volatile bool _stopping;
        private Thread _watchThread;
        private readonly object _procLock = new object();
        private Process _agentProc;
        private uint _agentSessionId = 0xFFFFFFFF;

        public DuoSecureService()
        {
            ServiceName = ServiceNameConst;
            CanHandleSessionChangeEvent = true;
            CanStop = true;
            CanShutdown = true;
        }

        protected override void OnStart(string[] args)
        {
            _stopping = false;
            _watchThread = new Thread(WatchLoop) { IsBackground = true };
            _watchThread.Start();
        }

        protected override void OnSessionChange(SessionChangeDescription changeDescription)
        {
            base.OnSessionChange(changeDescription);
            ThreadPool.QueueUserWorkItem(_ => EnsureAgentInActiveSession());
        }

        protected override void OnStop()
        {
            _stopping = true;
            StopAgent();
        }

        protected override void OnShutdown()
        {
            _stopping = true;
            StopAgent();
            base.OnShutdown();
        }

        private void WatchLoop()
        {
            while (!_stopping)
            {
                try { EnsureAgentInActiveSession(); } catch { }
                for (int i = 0; i < 12 && !_stopping; i++) Thread.Sleep(100);
            }
        }

        private void StopAgent()
        {
            lock (_procLock)
            {
                try
                {
                    if (_agentProc != null && !_agentProc.HasExited) _agentProc.Kill();
                }
                catch { }
                _agentProc = null;
                _agentSessionId = 0xFFFFFFFF;
            }
        }

        private void EnsureAgentInActiveSession()
        {
            if (_stopping) return;
            uint activeSess = Native.WTSGetActiveConsoleSessionId();
            if (activeSess == 0xFFFFFFFF) return;

            lock (_procLock)
            {
                if (_agentProc != null && !_agentProc.HasExited && _agentSessionId == activeSess)
                {
                    return;
                }
                try
                {
                    if (_agentProc != null && !_agentProc.HasExited) _agentProc.Kill();
                }
                catch { }
                _agentProc = null;

                IntPtr hSelfToken = IntPtr.Zero;
                IntPtr hDupToken = IntPtr.Zero;
                try
                {
                    if (!Native.OpenProcessToken(Native.GetCurrentProcess(), Native.TOKEN_ALL_ACCESS, out hSelfToken)) return;
                    if (!Native.DuplicateTokenEx(hSelfToken, Native.TOKEN_ALL_ACCESS, IntPtr.Zero, Native.SecurityIdentification, Native.TokenPrimary, out hDupToken)) return;
                    uint sessCopy = activeSess;
                    if (!Native.SetTokenInformation(hDupToken, Native.TokenSessionId, ref sessCopy, 4u)) return;

                    string exePath = Process.GetCurrentProcess().MainModule.FileName;
                    string cmdLine = "\"" + exePath + "\" --agent";
                    var si = new Native.STARTUPINFO();
                    si.cb = Marshal.SizeOf(typeof(Native.STARTUPINFO));
                    si.lpDesktop = "WinSta0\\Default";
                    Native.PROCESS_INFORMATION pi;
                    uint flags = Native.NORMAL_PRIORITY_CLASS | Native.CREATE_NO_WINDOW | Native.CREATE_UNICODE_ENVIRONMENT;
                    if (Native.CreateProcessAsUserW(hDupToken, exePath, cmdLine, IntPtr.Zero, IntPtr.Zero, false, flags, IntPtr.Zero, Path.GetDirectoryName(exePath), ref si, out pi))
                    {
                        Native.CloseHandle(pi.hThread);
                        Native.CloseHandle(pi.hProcess);
                        try { _agentProc = Process.GetProcessById((int)pi.dwProcessId); } catch { }
                        _agentSessionId = activeSess;
                    }
                }
                finally
                {
                    if (hDupToken != IntPtr.Zero) Native.CloseHandle(hDupToken);
                    if (hSelfToken != IntPtr.Zero) Native.CloseHandle(hSelfToken);
                }
            }
        }
    }

    internal static class Program
    {
        public static int Main(string[] args)
        {
            string mode = args != null && args.Length > 0 ? (args[0] ?? "").Trim().ToLowerInvariant() : "--agent";
            if (mode == "--service")
            {
                ServiceBase.Run(new DuoSecureService());
                return 0;
            }
            if (mode == "--probe")
            {
                try { Native.SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch { }
                string desk; int w, h;
                DesktopOps.ProbeDesktop(out desk, out w, out h);
                Console.WriteLine("desktop=" + desk + " size=" + w + "x" + h);
                return 0;
            }
            var server = new LoopbackAgentServer();
            server.RunBlocking();
            return 0;
        }
    }
}
