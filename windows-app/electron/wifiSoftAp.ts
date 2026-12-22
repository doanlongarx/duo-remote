import { spawn, ChildProcessWithoutNullStreams } from 'child_process';
import crypto from 'crypto';
import os from 'os';
import QRCode from 'qrcode';
import { duoLogger } from './duoLogger';

export interface WifiDirectApSnapshot {
  active: boolean;
  starting: boolean;
  ssid: string;
  password: string;
  hostIp: string;
  httpPort: number;
  webAliasPort: number | null;
  wifiQrPayload: string;
  wifiQrDataUrl: string;
  webUrl: string;
  webQrDataUrl: string;
  mdnsUrl: string;
  error?: string;
}

const SOFTAP_PS_SCRIPT = `
param([string]$Ssid, [string]$Pass)
$ErrorActionPreference = 'Stop'

Add-Type -AssemblyName System.Runtime.WindowsRuntime
$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation\`1'
})[0]
$asTaskAction = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncAction'
})[0]

function Await-WinRtOp($WinRtTask, $ResultType) {
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(-1) | Out-Null
    return $netTask.Result
}

function Await-WinRtAction($WinRtTask) {
    $netTask = $asTaskAction.Invoke($null, @($WinRtTask))
    $netTask.Wait(-1) | Out-Null
}

function Wait-SoftApIp([int]$MaxTries = 14) {
    for ($i = 0; $i -lt $MaxTries; $i++) {
        $ip = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -like '192.168.137.*' } | Select-Object -First 1 -ExpandProperty IPAddress)
        if ($ip) { return $ip }
        Start-Sleep -Milliseconds 250
    }
    return '192.168.137.1'
}

$mode = ''
$tm = $null
$origCfg = $null
$pub = $null
$listener = $null
$actualSsid = ''
$actualPass = ''
$tetherErr = ''

# --- TIER 1: Windows Mobile Hotspot (NetworkOperatorTetheringManager) ---
# Broadcasts exact custom SSID on universal 2.4 GHz band + full DHCP (works online AND offline via saved profiles!)
try {
    [Windows.Networking.Connectivity.NetworkInformation, Windows.Networking.Connectivity, ContentType = WindowsRuntime] | Out-Null
    [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager, Windows.Networking.NetworkOperators, ContentType = WindowsRuntime] | Out-Null
    [Windows.Networking.NetworkOperators.TetheringWiFiBand, Windows.Networking.NetworkOperators, ContentType = WindowsRuntime] | Out-Null

    $profiles = New-Object System.Collections.ArrayList
    $inet = [Windows.Networking.Connectivity.NetworkInformation]::GetInternetConnectionProfile()
    if ($inet) { [void]$profiles.Add($inet) }
    foreach ($p in ([Windows.Networking.Connectivity.NetworkInformation]::GetConnectionProfiles())) {
        if ($p -and (-not $inet -or $p.ProfileName -ne $inet.ProfileName)) {
            [void]$profiles.Add($p)
        }
    }

    foreach ($prof in $profiles) {
        try {
            $candTm = [Windows.Networking.NetworkOperators.NetworkOperatorTetheringManager]::CreateFromConnectionProfile($prof)
            if (-not $candTm) { continue }
            $savedOrig = $candTm.GetCurrentAccessPointConfiguration()
            $cfg = $candTm.GetCurrentAccessPointConfiguration()
            $cfg.Ssid = $Ssid
            $cfg.Passphrase = $Pass
            try {
                $cfg.Band = [Windows.Networking.NetworkOperators.TetheringWiFiBand]::TwoPointFourGigahertz
                Await-WinRtAction ($candTm.ConfigureAccessPointAsync($cfg))
            } catch {
                $cfg.Band = [Windows.Networking.NetworkOperators.TetheringWiFiBand]::Auto
                Await-WinRtAction ($candTm.ConfigureAccessPointAsync($cfg))
            }
            $res = Await-WinRtOp ($candTm.StartTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult])
            if ($res.Status.ToString() -eq 'Success' -or $candTm.TetheringOperationalState.ToString() -eq 'On') {
                $tm = $candTm
                $origCfg = $savedOrig
                $curCfg = $candTm.GetCurrentAccessPointConfiguration()
                $actualSsid = $curCfg.Ssid
                $actualPass = $curCfg.Passphrase
                $mode = 'mobile_hotspot'
                break
            } else {
                $tetherErr = "Tethering $($res.Status): $($res.AdditionalErrorMessage)"
                try { Await-WinRtAction ($candTm.ConfigureAccessPointAsync($savedOrig)) } catch {}
            }
        } catch {
            $tetherErr = $_.Exception.Message
        }
    }
} catch {
    $tetherErr = $_.Exception.Message
}

# --- TIER 2 FALLBACK: Wi-Fi Direct Legacy AP (with ConnectionListener + Intensive + REAL Windows-assigned SSID/Pass) ---
if (-not $mode) {
    [Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher, Windows.Devices.WiFiDirect, ContentType = WindowsRuntime] | Out-Null
    [Windows.Devices.WiFiDirect.WiFiDirectConnectionListener, Windows.Devices.WiFiDirect, ContentType = WindowsRuntime] | Out-Null
    [Windows.Devices.WiFiDirect.WiFiDirectAdvertisementListenStateDiscoverability, Windows.Devices.WiFiDirect, ContentType = WindowsRuntime] | Out-Null

    $pub = New-Object Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher
    $pub.Advertisement.IsAutonomousGroupOwnerEnabled = $true
    $pub.Advertisement.ListenStateDiscoverability = [Windows.Devices.WiFiDirect.WiFiDirectAdvertisementListenStateDiscoverability]::Intensive
    $pub.Advertisement.LegacySettings.IsEnabled = $true
    # IMPORTANT: Do NOT overwrite LegacySettings.Ssid with a non-P2P name because Windows ignores it on the radio
    # while returning the fake string in PowerShell. Reading Windows' native LegacySettings gives the EXACT broadcast SSID!
    $listener = New-Object Windows.Devices.WiFiDirect.WiFiDirectConnectionListener
    $pub.Start()

    for ($i = 0; $i -lt 24; $i++) {
        Start-Sleep -Milliseconds 250
        $st = $pub.Status.ToString()
        if ($st -eq 'Started' -or $st -eq 'Aborted') { break }
    }
    if ($pub.Status.ToString() -ne 'Started') {
        throw "HotspotSync failed (MobileHotspot: $tetherErr | WiFiDirect status: $($pub.Status))"
    }
    $actualSsid = $pub.Advertisement.LegacySettings.Ssid.Trim()
    $actualPass = $pub.Advertisement.LegacySettings.Passphrase.Password.Trim()
    $mode = 'wifidirect'
}

$ip = Wait-SoftApIp 14
[Console]::Out.WriteLine("READY|" + $mode + "|" + $actualSsid + "|" + $actualPass + "|" + $ip)
[Console]::Out.Flush()

$readTask = [Console]::In.ReadLineAsync()
while ($true) {
    if ($readTask.Wait(1500)) {
        $line = $readTask.Result
        if ($null -eq $line -or $line -eq 'STOP') { break }
        $readTask = [Console]::In.ReadLineAsync()
    }
    if ($mode -eq 'mobile_hotspot' -and $tm -and $tm.TetheringOperationalState.ToString() -eq 'Off') {
        break
    }
    if ($mode -eq 'wifidirect' -and $pub -and $pub.Status.ToString() -ne 'Started') {
        break
    }
}

if ($mode -eq 'mobile_hotspot' -and $tm) {
    try { Await-WinRtOp ($tm.StopTetheringAsync()) ([Windows.Networking.NetworkOperators.NetworkOperatorTetheringOperationResult]) | Out-Null } catch {}
    if ($origCfg) {
        try { Await-WinRtAction ($tm.ConfigureAccessPointAsync($origCfg)) } catch {}
    }
}
if ($pub) {
    try { $pub.Stop() } catch {}
}
`;

function detectCurrentSoftApIp(): string {
  const ifaces = os.networkInterfaces();
  for (const entries of Object.values(ifaces)) {
    if (!entries) continue;
    for (const e of entries) {
      if (e.family === 'IPv4' && !e.internal && e.address.startsWith('192.168.137.')) {
        return e.address;
      }
    }
  }
  return '192.168.137.1';
}

function escapeWifiQr(s: string): string {
  return s.replace(/([\\;,:""])/g, '\\$1');
}

/**
 * Router-Free & Internet-Free Direct Wi-Fi SoftAP Controller (`WiFiDirectAdvertisementPublisher` Legacy AP)
 * Generates instant WPA2 Wi-Fi credentials + 2-Step QR (Step 1: Join Wi-Fi, Step 2: Open Web App / Safari PWA).
 */
export class WindowsWifiSoftAp {
  private proc: ChildProcessWithoutNullStreams | null = null;
  private httpPort: number;
  private webAliasPort: number | null = null;
  private state: WifiDirectApSnapshot = {
    active: false,
    starting: false,
    ssid: '',
    password: '',
    hostIp: '192.168.137.1',
    httpPort: 19840,
    webAliasPort: null,
    wifiQrPayload: '',
    wifiQrDataUrl: '',
    webUrl: '',
    webQrDataUrl: '',
    mdnsUrl: 'http://duo.local:19840/app',
  };
  private onChange?: (snap: WifiDirectApSnapshot) => void;

  constructor(httpPort = 19840, onChange?: (snap: WifiDirectApSnapshot) => void) {
    this.httpPort = httpPort;
    this.onChange = onChange;
    this.state.httpPort = httpPort;
  }

  public setWebAliasPort(port: number | null): void {
    this.webAliasPort = port;
    this.state.webAliasPort = port;
    if (this.state.active) {
      void this.refreshQrs();
    }
  }

  public getSnapshot(): WifiDirectApSnapshot {
    return this.state;
  }

  private async refreshQrs(): Promise<void> {
    const port = this.webAliasPort || this.httpPort;
    const wifiQrPayload = `WIFI:T:WPA;S:${escapeWifiQr(this.state.ssid)};P:${escapeWifiQr(this.state.password)};;`;
    const webUrl = `http://${this.state.hostIp}:${port}/app`;
    const mdnsUrl = `http://duo.local:${port}/app`;
    const [wifiQrDataUrl, webQrDataUrl] = await Promise.all([
      QRCode.toDataURL(wifiQrPayload, { width: 220, margin: 1 }).catch(() => ''),
      QRCode.toDataURL(webUrl, { width: 220, margin: 1 }).catch(() => ''),
    ]);
    this.state = {
      ...this.state,
      wifiQrPayload,
      wifiQrDataUrl,
      webUrl,
      webQrDataUrl,
      mdnsUrl,
      webAliasPort: this.webAliasPort,
    };
    this.onChange?.(this.state);
  }

  public async start(): Promise<WifiDirectApSnapshot> {
    if (this.proc && this.state.active) return this.state;
    await this.stop();

    const cleanHost = os.hostname().replace(/[^a-zA-Z0-9]/g, '').slice(0, 10) || 'PC';
    const ssid = `DUO-${cleanHost}`;
    const password = crypto.randomInt(10000000, 99999999).toString();

    this.state = {
      ...this.state,
      active: false,
      starting: true,
      ssid,
      password,
      hostIp: '192.168.137.1',
      error: undefined,
    };
    this.onChange?.(this.state);

    const encoded = Buffer.from(SOFTAP_PS_SCRIPT, 'utf16le').toString('base64');
    return new Promise((resolve) => {
      let settled = false;
      const finish = (snap: WifiDirectApSnapshot) => {
        if (!settled) {
          settled = true;
          resolve(snap);
        }
      };

      const child = spawn(
        'powershell.exe',
        ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', `& { $b=[Convert]::FromBase64String('${encoded}'); $s=[Text.Encoding]::Unicode.GetString($b); & ([ScriptBlock]::Create($s)) -Ssid '${ssid}' -Pass '${password}' }`],
        { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] }
      );
      this.proc = child;

      let outBuf = '';
      let errBuf = '';
      const timeout = setTimeout(async () => {
        if (!settled && this.proc === child) {
          this.state = {
            ...this.state,
            active: false,
            starting: false,
            error: errBuf.trim() || 'Timeout starting HotspotSync (Mobile Hotspot / Wi-Fi Direct AP)',
          };
          this.onChange?.(this.state);
          await this.stop();
          finish(this.state);
        }
      }, 16000);

      child.stdout.on('data', async (chunk: Buffer) => {
        outBuf += chunk.toString('utf8');
        const lines = outBuf.split(/\r?\n/);
        outBuf = lines.pop() || '';
        for (const line of lines) {
          if (line.startsWith('READY|')) {
            clearTimeout(timeout);
            const parts = line.split('|');
            const mode = parts[1] || 'mobile_hotspot';
            const actualSsid = (parts[2] || ssid).trim();
            const actualPass = (parts[3] || password).trim();
            const ip = (parts[4] || detectCurrentSoftApIp()).trim();
            this.state = {
              ...this.state,
              active: true,
              starting: false,
              ssid: actualSsid,
              password: actualPass,
              hostIp: ip,
              error: undefined,
            };
            await this.refreshQrs();
            duoLogger.info('network', `HotspotSync (${mode}) started: ${actualSsid} (${ip})`, {
              mode,
              webUrl: this.state.webUrl,
            });
            finish(this.state);
          }
        }
      });

      child.stderr.on('data', (d: Buffer) => {
        errBuf += d.toString('utf8');
      });

      child.on('exit', () => {
        clearTimeout(timeout);
        if (this.proc === child) {
          this.proc = null;
          const hadErr = !settled && errBuf.trim();
          this.state = {
            ...this.state,
            active: false,
            starting: false,
            error: hadErr ? errBuf.trim() : this.state.error,
          };
          this.onChange?.(this.state);
          finish(this.state);
        }
      });
    });
  }

  public async stop(): Promise<WifiDirectApSnapshot> {
    const child = this.proc;
    this.proc = null;
    if (child) {
      await new Promise<void>((resolve) => {
        let done = false;
        const finishStop = () => {
          if (!done) {
            done = true;
            resolve();
          }
        };
        child.once('exit', finishStop);
        try {
          child.stdin.write('STOP\n');
          child.stdin.end();
        } catch {
          // ignore
        }
        setTimeout(() => {
          try {
            if (!child.killed) child.kill();
          } catch {
            // ignore
          }
          finishStop();
        }, 2500);
      });
    }
    this.state = {
      ...this.state,
      active: false,
      starting: false,
      wifiQrPayload: '',
      wifiQrDataUrl: '',
      webUrl: '',
      webQrDataUrl: '',
    };
    this.onChange?.(this.state);
    return this.state;
  }
}
