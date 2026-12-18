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
  classOfDevice: number;
}

const BT_PS_HELPER = `
Add-Type -TypeDefinition @"
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;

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

    [DllImport("bthprops.cpl", SetLastError = true)]
    public static extern IntPtr BluetoothFindFirstDevice(ref BLUETOOTH_DEVICE_SEARCH_PARAMS pbtsp, ref BLUETOOTH_DEVICE_INFO pbtdi);

    [DllImport("bthprops.cpl", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool BluetoothFindNextDevice(IntPtr hFind, ref BLUETOOTH_DEVICE_INFO pbtdi);

    [DllImport("bthprops.cpl", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    public static extern bool BluetoothFindDeviceClose(IntPtr hFind);

    public static List<BLUETOOTH_DEVICE_INFO> EnumDevices(bool inquiry, byte timeoutMult) {
        var list = new List<BLUETOOTH_DEVICE_INFO>();
        var sp = new BLUETOOTH_DEVICE_SEARCH_PARAMS {
            dwSize = Marshal.SizeOf(typeof(BLUETOOTH_DEVICE_SEARCH_PARAMS)),
            fReturnAuthenticated = true,
            fReturnRemembered = true,
            fReturnUnknown = true,
            fReturnConnected = true,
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
}
"@
$devs = [DuoBtScanner]::EnumDevices($true, 2)
$out = foreach ($d in $devs) {
    $bytes = [BitConverter]::GetBytes($d.Address)
    $mac = ("{0:X2}:{1:X2}:{2:X2}:{3:X2}:{4:X2}:{5:X2}" -f $bytes[5],$bytes[4],$bytes[3],$bytes[2],$bytes[1],$bytes[0])
    [PSCustomObject]@{
        name = $d.szName
        address = $mac
        cod = [uint32]$d.ulClassofDevice
        connected = [bool]$d.fConnected
        remembered = [bool]$d.fRemembered
    }
}
$out | ConvertTo-Json -Compress
`;

function classifyBtDevice(name: string, cod: number): 'windows' | 'android' | 'other' {
  const major = (cod >> 8) & 0x1f;
  if (major === 0x01) return 'windows'; // Computer (Laptop / Desktop)
  if (major === 0x02) return 'android'; // Phone (Smartphone)
  const lower = (name || '').toLowerCase();
  if (/(desktop|laptop|pc|win|book|thinkpad|surface|asus|dell|hp|lenovo|msi|acer)/.test(lower)) {
    return 'windows';
  }
  if (/(phone|galaxy|redmi|xiaomi|poco|htc|pixel|oppo|vivo|realme|oneplus|pad|android|mi )/.test(lower)) {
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
      { timeout: 12000, windowsHide: true },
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
              classOfDevice: cod,
            });
          }
          cachedBtDevices = result;
          resolve(result);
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

/**
 * Sends a file over Windows Bluetooth OBEX:
 * Launches Windows built-in OBEX push (`fsquirt.exe -send "<filePath>"`) reliably
 * so the OS handles RFCOMM pairing/OBEX Object Push to any selected or nearby Windows/Android target.
 */
export function launchWindowsBluetoothSend(filePath: string): Promise<{ ok: boolean; channel: string; error?: string }> {
  return new Promise((resolve) => {
    if (!fs.existsSync(filePath)) {
      resolve({ ok: false, channel: 'bluetooth', error: 'File not found' });
      return;
    }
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
