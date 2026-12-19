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
[Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher, Windows.Devices.WiFiDirect, ContentType = WindowsRuntime] | Out-Null
[Windows.Security.Credentials.PasswordCredential, Windows.Security.Credentials, ContentType = WindowsRuntime] | Out-Null

$pub = New-Object Windows.Devices.WiFiDirect.WiFiDirectAdvertisementPublisher
$pub.Advertisement.IsAutonomousGroupOwnerEnabled = $true
$pub.Advertisement.LegacySettings.IsEnabled = $true
$pub.Advertisement.LegacySettings.Ssid = $Ssid
$cred = New-Object Windows.Security.Credentials.PasswordCredential
$cred.Password = $Pass
$pub.Advertisement.LegacySettings.Passphrase = $cred

$pub.Start()
Start-Sleep -Milliseconds 1100
$ip = (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue | Where-Object { $_.IPAddress -like '192.168.137.*' } | Select-Object -First 1 -ExpandProperty IPAddress)
if (-not $ip) { $ip = '192.168.137.1' }
[Console]::Out.WriteLine("READY|" + $pub.Status + "|" + $pub.Advertisement.LegacySettings.Ssid + "|" + $ip)
[Console]::Out.Flush()

while ($true) {
    $line = [Console]::In.ReadLine()
    if ($null -eq $line -or $line -eq 'STOP') { break }
}
try { $pub.Stop() } catch {}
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
            error: errBuf.trim() || 'Timeout starting Wi-Fi Direct Legacy AP',
          };
          this.onChange?.(this.state);
          await this.stop();
          finish(this.state);
        }
      }, 9000);

      child.stdout.on('data', async (chunk: Buffer) => {
        outBuf += chunk.toString('utf8');
        const lines = outBuf.split(/\r?\n/);
        outBuf = lines.pop() || '';
        for (const line of lines) {
          if (line.startsWith('READY|')) {
            clearTimeout(timeout);
            const parts = line.split('|');
            const actualSsid = parts[2] || ssid;
            const ip = parts[3] || detectCurrentSoftApIp();
            this.state = {
              ...this.state,
              active: true,
              starting: false,
              ssid: actualSsid,
              password,
              hostIp: ip,
              error: undefined,
            };
            await this.refreshQrs();
            duoLogger.info('network', `Direct Wi-Fi SoftAP started: ${actualSsid} (${ip})`, {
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
      }, 600);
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
