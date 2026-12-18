import { spawn, execFile } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';

export interface BluetoothTarget {
  id: string;
  name: string;
  address: string;
  deviceType: 'windows' | 'android' | 'other';
  connected: boolean;
  remembered: boolean;
  ready: boolean;
  classOfDevice: number;
}

const BT_PS_HELPER = `
Add-Type -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading.Tasks;

public class DuoBtScanner {
    [StructLayout(LayoutKind.Sequential)]
    public struct SYSTEMTIME {
        public ushort wYear, wMonth, wDayOfWeek, wDay, wHour, wMinute, wSecond, wMilliseconds;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    public struct BLUETOOTH_DEVICE_INFO {
        public int dwSize;
        public ulong Address;
        public uint ulClassofDevice;
        [MarshalAs(UnmanagedType.Bool)] public bool fConnected;
        [MarshalAs(UnmanagedType.Bool)] public bool fRemembered;
        [MarshalAs(UnmanagedType.Bool)] public bool fAuthenticated;
        public SYSTEMTIME stLastSeen;
        public SYSTEMTIME stLastUsed;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 248)]
        public string szName;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct BLUETOOTH_DEVICE_SEARCH_PARAMS {
        public int dwSize;
        [MarshalAs(UnmanagedType.Bool)] public bool fReturnAuthenticated;
        [MarshalAs(UnmanagedType.Bool)] public bool fReturnRemembered;
        [MarshalAs(UnmanagedType.Bool)] public bool fReturnUnknown;
        [MarshalAs(UnmanagedType.Bool)] public bool fReturnConnected;
        [MarshalAs(UnmanagedType.Bool)] public bool fIssueInquiry;
        public byte cTimeoutMultiplier;
        public IntPtr hRadio;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct WSADATA {
        public ushort wVersion, wHighVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 257)] public string szDescription;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 129)] public string szSystemStatus;
        public ushort iMaxSockets, iMaxUdpDg;
        public IntPtr lpVendorInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    public struct WSAQUERYSET {
        public int dwSize;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszServiceInstanceName;
        public IntPtr lpServiceClassId;
        public IntPtr lpVersion;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszComment;
        public uint dwNameSpace;
        public IntPtr lpNSProviderId;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszContext;
        public uint dwNumberOfProtocols;
        public IntPtr lpafpProtocols;
        [MarshalAs(UnmanagedType.LPWStr)] public string lpszQueryString;
        public uint dwNumberOfCsAddrs;
        public IntPtr lpcsaBuffer;
        public uint dwOutputFlags;
        public IntPtr lpBlob;
    }

    [DllImport("bthprops.cpl", SetLastError = true)]
    public static extern IntPtr BluetoothFindFirstDevice(ref BLUETOOTH_DEVICE_SEARCH_PARAMS pbtsp, ref BLUETOOTH_DEVICE_INFO pbtdi);

    [DllImport("bthprops.cpl", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool BluetoothFindNextDevice(IntPtr hFind, ref BLUETOOTH_DEVICE_INFO pbtdi);

    [DllImport("bthprops.cpl", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool BluetoothFindDeviceClose(IntPtr hFind);

    [DllImport("ws2_32.dll")]
    public static extern int WSAStartup(ushort ver, out WSADATA d);

    [DllImport("ws2_32.dll", CharSet = CharSet.Unicode)]
    public static extern int WSALookupServiceBegin(ref WSAQUERYSET qs, uint flags, out IntPtr hLookup);

    [DllImport("ws2_32.dll")]
    public static extern int WSALookupServiceEnd(IntPtr hLookup);

    public static List<BLUETOOTH_DEVICE_INFO> EnumDevices(bool remembered, bool unknown, bool connected, bool inquiry, byte timeoutMult) {
        var list = new List<BLUETOOTH_DEVICE_INFO>();
        var sp = new BLUETOOTH_DEVICE_SEARCH_PARAMS {
            dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_SEARCH_PARAMS)),
            fReturnAuthenticated = remembered,
            fReturnRemembered = remembered,
            fReturnUnknown = unknown,
            fReturnConnected = connected,
            fIssueInquiry = inquiry,
            cTimeoutMultiplier = timeoutMult,
            hRadio = IntPtr.Zero
        };
        var di = new BLUETOOTH_DEVICE_INFO {
            dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO))
        };
        IntPtr h = BluetoothFindFirstDevice(ref sp, ref di);
        if (h != IntPtr.Zero) {
            do {
                list.Add(di);
                di = new BLUETOOTH_DEVICE_INFO { dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_INFO)) };
            } while (BluetoothFindNextDevice(h, ref di));
            BluetoothFindDeviceClose(h);
        }
        return list;
    }

    public static bool ProbeSdpLive(string macWithParens) {
        try {
            WSADATA wsa;
            WSAStartup(0x0202, out wsa);
            // Probe L2CAP (0x0100) with LUP_FLUSHCACHE (0x1000) to confirm Bluetooth radio is ON and reachable now
            Guid g = new Guid(0x00000100u, 0x0000, 0x1000, 0x80, 0x00, 0x00, 0x80, 0x5F, 0x9B, 0x34, 0xFB);
            IntPtr pGuid = Marshal.AllocHGlobal(16);
            try {
                Marshal.Copy(g.ToByteArray(), 0, pGuid, 16);
                var qs = new WSAQUERYSET {
                    dwSize = Marshal.SizeOf(typeof(WSAQUERYSET)),
                    lpServiceClassId = pGuid,
                    dwNameSpace = 16, // NS_BTH
                    lpszContext = macWithParens
                };
                IntPtr h;
                int rc = WSALookupServiceBegin(ref qs, 0x1110, out h);
                if (rc == 0) {
                    WSALookupServiceEnd(h);
                    return true;
                }
                return false;
            } finally {
                Marshal.FreeHGlobal(pGuid);
            }
        } catch {
            return false;
        }
    }

    public static Dictionary<string, bool> ProbeBatch(string[] priorityMacs, string[] otherMacs, int maxWaitMs) {
        var res = new Dictionary<string, bool>();
        var sw = System.Diagnostics.Stopwatch.StartNew();
        if (priorityMacs != null && priorityMacs.Length > 0) {
            var pTasks = new Task<bool>[priorityMacs.Length];
            for (int i = 0; i < priorityMacs.Length; i++) {
                string m = priorityMacs[i];
                pTasks[i] = Task.Run(() => ProbeSdpLive("(" + m + ")"));
            }
            try { Task.WaitAll(pTasks, Math.Min(7500, maxWaitMs)); } catch { }
            for (int i = 0; i < priorityMacs.Length; i++) {
                res[priorityMacs[i]] = pTasks[i].IsCompleted && !pTasks[i].IsFaulted && pTasks[i].Result;
            }
        }
        int rem = maxWaitMs - (int)sw.ElapsedMilliseconds;
        if (otherMacs != null && otherMacs.Length > 0 && rem > 1200) {
            var oTasks = new Task<bool>[otherMacs.Length];
            for (int i = 0; i < otherMacs.Length; i++) {
                string m = otherMacs[i];
                oTasks[i] = Task.Run(() => ProbeSdpLive("(" + m + ")"));
            }
            try { Task.WaitAll(oTasks, rem); } catch { }
            for (int i = 0; i < otherMacs.Length; i++) {
                res[otherMacs[i]] = oTasks[i].IsCompleted && !oTasks[i].IsFaulted && oTasks[i].Result;
            }
        }
        return res;
    }
}
"@
$liveSet = New-Object 'System.Collections.Generic.HashSet[string]'
$liveDevs = [DuoBtScanner]::EnumDevices($false, $true, $true, $true, 1)
foreach ($d in $liveDevs) {
    $bytes = [BitConverter]::GetBytes($d.Address)
    $mac = ("{0:X2}:{1:X2}:{2:X2}:{3:X2}:{4:X2}:{5:X2}" -f $bytes[5],$bytes[4],$bytes[3],$bytes[2],$bytes[1],$bytes[0])
    [void]$liveSet.Add($mac)
}
$allDevs = [DuoBtScanner]::EnumDevices($true, $true, $true, $false, 0)
$byMac = @{}
foreach ($d in $liveDevs + $allDevs) {
    $bytes = [BitConverter]::GetBytes($d.Address)
    $mac = ("{0:X2}:{1:X2}:{2:X2}:{3:X2}:{4:X2}:{5:X2}" -f $bytes[5],$bytes[4],$bytes[3],$bytes[2],$bytes[1],$bytes[0])
    if (-not $byMac.ContainsKey($mac)) {
        $byMac[$mac] = $d
    }
}
$priorityMacs = New-Object 'System.Collections.Generic.List[string]'
$otherMacs = New-Object 'System.Collections.Generic.List[string]'
foreach ($k in $byMac.Keys) {
    $d = $byMac[$k]
    if (-not $d.fConnected -and -not $liveSet.Contains($k)) {
        $major = ([uint32]$d.ulClassofDevice -shr 8) -band 0x1F
        $nm = ($d.szName + "").ToLower()
        if ($major -eq 1 -or $major -eq 2 -or $nm -match "(xiaomi|pad|phone|galaxy|redmi|pixel|oppo|vivo|htc|pc|desktop|laptop|thinkpad|surface|iphone|ipad)") {
            $priorityMacs.Add($k)
        } else {
            $otherMacs.Add($k)
        }
    }
}
$pArr = @($priorityMacs.ToArray())
$oArr = @($otherMacs | Select-Object -First 8)
$probeRes = [DuoBtScanner]::ProbeBatch([string[]]$pArr, [string[]]$oArr, 9500)
$out = foreach ($kv in $byMac.GetEnumerator()) {
    $mac = $kv.Key
    $d = $kv.Value
    $sdpReady = $false
    if ($probeRes.ContainsKey($mac)) { $sdpReady = [bool]$probeRes[$mac] }
    $isReady = [bool]$d.fConnected -or $liveSet.Contains($mac) -or $sdpReady
    [PSCustomObject]@{
        name = $d.szName
        address = $mac
        cod = [uint32]$d.ulClassofDevice
        connected = [bool]$d.fConnected
        remembered = [bool]$d.fRemembered
        ready = $isReady
    }
}
$out | ConvertTo-Json -Compress
`;

function classifyBtDevice(name: string, cod: number): 'windows' | 'android' | 'other' {
  const major = (cod >> 8) & 0x1f;
  if (major === 0x01) return 'windows'; // Computer (Laptop / Desktop)
  if (major === 0x02) return 'android'; // Phone (Smartphone)
  const lower = (name || '').toLowerCase();
  if (/(microphone|headset|earbud|freebuds|haylou|speaker|hifi|soundbar|airpods|fosi|bravia|xmfhz)/.test(lower)) {
    return 'other';
  }
  if (/(desktop|laptop|pc|win|book|thinkpad|surface|asus|dell|hp|lenovo|msi|acer)/.test(lower)) {
    return 'windows';
  }
  if (/(phone|galaxy|redmi|xiaomi|poco|htc|pixel|oppo|vivo|realme|oneplus|pad|android)/.test(lower)) {
    return 'android';
  }
  return 'other';
}

let cachedBtDevices: BluetoothTarget[] = [];

export function getCachedBluetoothDevices(): BluetoothTarget[] {
  return cachedBtDevices;
}

export function scanBluetoothDevices(): Promise<BluetoothTarget[]> {
  return new Promise((resolve) => {
    const encoded = Buffer.from(BT_PS_HELPER, 'utf16le').toString('base64');
    execFile(
      'powershell.exe',
      ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', encoded],
      { timeout: 28000, windowsHide: true },
      (err, stdout) => {
        if (err || !stdout || !stdout.trim()) {
          resolve(cachedBtDevices);
          return;
        }
        try {
          const parsed = JSON.parse(stdout.trim());
          const arr = Array.isArray(parsed) ? parsed : [parsed];
          const seen = new Set<string>();
          const result: BluetoothTarget[] = [];
          for (const raw of arr) {
            const addr = String(raw?.address || '').trim();
            const name = String(raw?.name || addr || 'Bluetooth Device').trim();
            if (!addr || seen.has(addr)) continue;
            seen.add(addr);
            const cod = Number(raw?.cod || 0);
            result.push({
              id: `bt-${addr.replace(/:/g, '').toLowerCase()}`,
              name,
              address: addr,
              deviceType: classifyBtDevice(name, cod),
              connected: Boolean(raw?.connected),
              remembered: Boolean(raw?.remembered),
              ready: Boolean(raw?.ready ?? raw?.connected),
              classOfDevice: cod,
            });
          }
          cachedBtDevices = result.sort((a, b) => {
            const rank = (t: BluetoothTarget['deviceType']) => (t === 'android' ? 0 : t === 'windows' ? 1 : 2);
            return (
              (a.ready === b.ready ? 0 : a.ready ? -1 : 1) ||
              rank(a.deviceType) - rank(b.deviceType) ||
              (a.connected === b.connected ? 0 : a.connected ? -1 : 1) ||
              (a.remembered === b.remembered ? 0 : a.remembered ? -1 : 1) ||
              a.name.localeCompare(b.name)
            );
          });
          resolve(cachedBtDevices);
        } catch {
          resolve(cachedBtDevices);
        }
      }
    );
  });
}

export function generateInstallBaitHtml(opts: {
  hostIp: string;
  port: number;
  hostName: string;
  targetOsHint?: 'android' | 'windows' | 'auto';
}): { filePath: string; targetUrl: string } {
  const dir = path.join(os.tmpdir(), 'DUO_Share');
  fs.mkdirSync(dir, { recursive: true });
  const filePath = path.join(dir, 'install.html');
  const query =
    opts.targetOsHint && opts.targetOsHint !== 'auto' ? `?os=${opts.targetOsHint}` : '';
  const targetUrl = `http://${opts.hostIp}:${opts.port}/dl${query}`;
  const safeHost = opts.hostName.replace(/[<>&"]/g, '');
  const html = `<!doctype html><html lang="vi"><head><meta charset="utf-8"><meta http-equiv="refresh" content="0; url=${targetUrl}"><title>DUO Setup</title></head><body style="font-family:sans-serif;padding:24px;background:#F6F4F0;color:#0B0B0B"><h3>Đang chuyển hướng tải DUO từ ${safeHost}...</h3><p><a href="${targetUrl}" style="display:inline-block;padding:12px 20px;border-radius:99px;background:#D95D24;color:#fff;text-decoration:none;font-weight:700">Tải bộ cài DUO ngay</a></p></body></html>`;
  fs.writeFileSync(filePath, html, 'utf8');
  return { filePath, targetUrl };
}

export interface ObexProgressEvent {
  type: 'progress' | 'done';
  percent: number;
  state?: string;
  ok?: boolean;
  declined?: boolean;
  error?: string;
}

function resolveObexHelperPath(): string {
  const candidates = [
    path.join(process.resourcesPath || '', 'obex', 'duo-obex-push.exe'),
    path.resolve(__dirname, '..', 'build', 'obex', 'duo-obex-push.exe'),
    'd:\\Remote Desktop - Android\\windows-app\\build\\obex\\duo-obex-push.exe',
  ];
  return candidates.find((p) => p && fs.existsSync(p)) || '';
}

/**
 * Silent direct RFCOMM OBEX Object Push (UUID 00001105-0000-1000-8000-00805F9B34FB)
 * using our bundled native Winsock AF_BTH helper `duo-obex-push.exe` — ZERO Windows UI dialogs!
 */
export function pushFileDirectBtObex(
  btAddress: string,
  filePath: string,
  onProgress?: (ev: ObexProgressEvent) => void
): Promise<{ ok: boolean; channel: string; error?: string }> {
  return new Promise((resolve) => {
    const exe = resolveObexHelperPath();
    if (!exe || !btAddress || !fs.existsSync(filePath)) {
      resolve({ ok: false, channel: 'bt_obex_direct', error: !exe ? 'Helper missing' : 'Invalid args' });
      return;
    }

    let settled = false;
    const finish = (res: { ok: boolean; channel: string; error?: string }) => {
      if (!settled) {
        settled = true;
        resolve(res);
      }
    };

    const child = spawn(exe, [btAddress, filePath], {
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });

    let stdoutBuf = '';
    child.stdout.on('data', (chunk: Buffer) => {
      stdoutBuf += chunk.toString('utf8');
      const lines = stdoutBuf.split(/\r?\n/);
      stdoutBuf = lines.pop() || '';
      for (const line of lines) {
        const trimmed = line.trim();
        if (!trimmed.startsWith('{')) continue;
        try {
          const ev = JSON.parse(trimmed) as ObexProgressEvent;
          onProgress?.(ev);
          // Once OBEX PUT bytes are flushed and the target device is showing the Accept prompt,
          // resolve immediately as delivered while child waits cleanly for final 0xA0 / 0xC3.
          if (ev.type === 'progress' && ev.state === 'awaiting_accept') {
            finish({ ok: true, channel: 'bt_obex_direct' });
          } else if (ev.type === 'done') {
            finish({ ok: Boolean(ev.ok), channel: 'bt_obex_direct', error: ev.error });
          }
        } catch {
          // ignore malformed log lines
        }
      }
    });

    child.on('error', (err) => {
      finish({ ok: false, channel: 'bt_obex_direct', error: err.message });
    });

    child.on('close', (code) => {
      finish({
        ok: code === 0,
        channel: 'bt_obex_direct',
        error: code === 0 ? undefined : `OBEX helper exited with code ${code}`,
      });
    });
  });
}

/**
 * Sends a file over Windows Bluetooth OBEX:
 * - When `targetAddress` is given, pushes silently via direct Winsock AF_BTH OBEX OPP (`duo-obex-push.exe`) with NO Windows wizard popup!
 * - Only falls back to `fsquirt.exe -send` if direct RFCOMM cannot reach the device or no MAC is specified.
 */
export async function launchWindowsBluetoothSend(
  filePath: string,
  targetAddress?: string,
  onProgress?: (ev: ObexProgressEvent) => void
): Promise<{ ok: boolean; channel: string; error?: string }> {
  if (!fs.existsSync(filePath)) {
    return { ok: false, channel: 'bluetooth', error: 'File not found' };
  }

  if (targetAddress) {
    const direct = await pushFileDirectBtObex(targetAddress, filePath, onProgress);
    if (direct.ok) {
      return direct;
    }
    return direct; // Report clean OBEX error (don't ambush user with fsquirt wizard when targeted directly unless needed)
  }

  return new Promise((resolve) => {
    try {
      const child = spawn('fsquirt.exe', ['-send', filePath], {
        detached: true,
        stdio: 'ignore',
        windowsHide: false,
      });
      child.on('error', (err) => {
        resolve({ ok: false, channel: 'bluetooth', error: err.message });
      });
      child.unref();
      resolve({ ok: true, channel: 'bt_obex_fsquirt' });
    } catch (err) {
      resolve({ ok: false, channel: 'bluetooth', error: err instanceof Error ? err.message : String(err) });
    }
  });
}

/**
 * Copies or Cuts local files onto the native Windows Shell FileDropList Clipboard (CF_HDROP + Preferred DropEffect)
 * so the user can Ctrl+V paste directly into Windows Explorer, Desktop, Zalo, Telegram, etc.
 */
export function copyFilesToWindowsClipboard(
  filePaths: string[],
  mode: 'copy' | 'cut'
): Promise<{ ok: boolean; count: number; error?: string }> {
  return new Promise((resolve) => {
    const valid = filePaths.filter((p) => p && fs.existsSync(p));
    if (valid.length === 0) {
      resolve({ ok: false, count: 0, error: 'Tệp không tồn tại trên ổ đĩa' });
      return;
    }
    const effectVal = mode === 'cut' ? 2 : 5;
    const escapedPaths = valid.map((p) => `'${p.replace(/'/g, "''")}'`).join(',');
    const ps = `
Add-Type -AssemblyName System.Windows.Forms
$col = New-Object System.Collections.Specialized.StringCollection
foreach ($p in @(${escapedPaths})) { [void]$col.Add($p) }
$data = New-Object System.Windows.Forms.DataObject
$data.SetFileDropList($col)
$ms = New-Object System.IO.MemoryStream
$bytes = [byte[]](${effectVal}, 0, 0, 0)
$ms.Write($bytes, 0, 4)
$ms.Position = 0
$data.SetData('Preferred DropEffect', $ms)
[System.Windows.Forms.Clipboard]::SetDataObject($data, $true)
`;
    const encoded = Buffer.from(ps, 'utf16le').toString('base64');
    execFile(
      'powershell.exe',
      ['-STA', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', encoded],
      { timeout: 6000, windowsHide: true },
      (err) => {
        if (err) {
          resolve({ ok: false, count: 0, error: err.message });
        } else {
          resolve({ ok: true, count: valid.length });
        }
      }
    );
  });
}

/**
 * Triggers Windows Nearby Sharing / Share UI for a file (via WinRT DataTransferManager or Share Settings).
 */
export function openWindowsNearbyShare(filePath?: string): Promise<{ ok: boolean; method: string; error?: string }> {
  return new Promise((resolve) => {
    if (filePath && fs.existsSync(filePath)) {
      // Open Windows Nearby Sharing settings + select file in Explorer so user can hit Share -> Nearby Sharing cleanly
      const cmd = `explorer.exe /select,"${filePath}"`;
      execFile('cmd.exe', ['/c', cmd], { windowsHide: true }, () => {
        execFile('cmd.exe', ['/c', 'start', 'ms-settings:crossdevice'], { windowsHide: true }, () => {
          resolve({ ok: true, method: 'windows_nearby_share' });
        });
      });
      return;
    }
    execFile('cmd.exe', ['/c', 'start', 'ms-settings:crossdevice'], { windowsHide: true }, (err) => {
      resolve({ ok: !err, method: 'windows_nearby_share', error: err?.message });
    });
  });
}
