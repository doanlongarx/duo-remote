import { exec } from 'child_process';
import http from 'http';
import https from 'https';
import { promisify } from 'util';

const execAsync = promisify(exec);

export interface NetworkSpeedSnapshot {
  downloadMbps: number;
  uploadMbps: number;
  pingMs: number;
  jitterMs: number;
  packetLossPct: number;
  rssiDbm: number | null;
  snrDb: number | null;
  linkType: string;
  score: number; // 0..1 (0 = Rất kém/Xám -> 1 = Rất tốt/Cam)
  ratingTier: number; // 0..4
  ratingLabel: string;
  testing: boolean;
  testedAtMs: number;
}

export interface WindowsBatterySnapshot {
  percent: number;
  charging: boolean;
  hasBattery: boolean;
}

const RATING_LABELS = ['Rất kém', 'Kém', 'Trung bình', 'Tốt', 'Rất tốt'];

async function inspectWindowsRfLink(): Promise<{ linkType: string; rssiDbm: number | null; snrDb: number | null }> {
  try {
    const { stdout } = await execAsync('netsh wlan show interfaces', { timeout: 2500 });
    const sigMatch = stdout.match(/Signal\s*:\s*(\d+)\s*%/i);
    const stateConnected = /State\s*:\s*connected/i.test(stdout);
    if (sigMatch && stateConnected) {
      const pct = Math.max(0, Math.min(100, Number(sigMatch[1])));
      const rssi = Math.round(pct / 2 - 100);
      const snr = Math.max(0, Math.min(60, rssi - -95));
      return { linkType: `Wi-Fi (${pct}%)`, rssiDbm: rssi, snrDb: snr };
    }
  } catch {
    // ignore wlan query failure on wired PCs
  }
  try {
    const { stdout } = await execAsync(
      'powershell -NoProfile -NonInteractive -Command "(Get-NetAdapter | Where-Object {$_.Status -eq \'Up\' -and $_.Virtual -eq $false} | Select-Object -First 1 -ExpandProperty Name)"',
      { timeout: 2500 }
    );
    const iface = stdout.trim();
    if (iface) {
      return { linkType: iface.includes('Wi-Fi') ? 'Wi-Fi' : 'Ethernet / LAN', rssiDbm: -45, snrDb: 50 };
    }
  } catch {
    // ignore
  }
  return { linkType: 'Mạng cục bộ / Internet', rssiDbm: null, snrDb: null };
}

function timedHttpProbe(urlStr: string, method: 'HEAD' | 'GET' | 'POST', body?: Buffer, timeoutMs = 4500): Promise<{ ok: boolean; bytes: number; ms: number }> {
  return new Promise((resolve) => {
    const u = new URL(urlStr);
    const client = u.protocol === 'https:' ? https : http;
    const t0 = process.hrtime.bigint();
    const req = client.request(
      {
        hostname: u.hostname,
        port: u.port || (u.protocol === 'https:' ? 443 : 80),
        path: `${u.pathname}${u.search}`,
        method,
        timeout: timeoutMs,
        headers: body
          ? {
              'Content-Type': 'application/octet-stream',
              'Content-Length': body.length,
            }
          : undefined,
      },
      (res) => {
        let total = 0;
        res.on('data', (chunk: Buffer) => {
          total += chunk.length;
        });
        res.on('end', () => {
          const dtMs = Number(process.hrtime.bigint() - t0) / 1_000_000;
          const ok = Boolean(res.statusCode && res.statusCode >= 200 && res.statusCode < 400);
          resolve({ ok, bytes: total, ms: dtMs });
        });
      }
    );
    req.on('timeout', () => {
      req.destroy();
      resolve({ ok: false, bytes: 0, ms: timeoutMs });
    });
    req.on('error', () => {
      resolve({ ok: false, bytes: 0, ms: timeoutMs });
    });
    if (body) req.write(body);
    req.end();
  });
}

export async function runWindowsNetworkSpeedTest(): Promise<NetworkSpeedSnapshot> {
  const rf = await inspectWindowsRfLink();

  // 1. Ping + Jitter + Packet Loss (6 probes)
  const probeUrls = [
    'https://speed.cloudflare.com/__down?bytes=0',
    'https://www.google.com/generate_204',
  ];
  const rtts: number[] = [];
  let fails = 0;
  for (let i = 0; i < 6; i++) {
    const res = await timedHttpProbe(probeUrls[i % probeUrls.length], 'HEAD', undefined, 2500);
    if (res.ok && res.ms < 3500) rtts.push(res.ms);
    else fails++;
  }
  const lossPct = (fails * 100) / 6;
  const sortedRtts = [...rtts].sort((a, b) => a - b);
  const pingMs = sortedRtts.length > 0 ? Math.round(sortedRtts[Math.floor(sortedRtts.length / 2)]) : 0;
  let jitterMs = 0;
  if (rtts.length >= 2) {
    let sum = 0;
    for (let i = 1; i < rtts.length; i++) sum += Math.abs(rtts[i] - rtts[i - 1]);
    jitterMs = sum / (rtts.length - 1);
  }

  // 2. Download (~2 MB)
  let dlMbps = 0;
  const dlRes = await timedHttpProbe('https://speed.cloudflare.com/__down?bytes=2000000', 'GET', undefined, 7000);
  if (dlRes.ok && dlRes.bytes > 1024) {
    dlMbps = (dlRes.bytes * 8) / (Math.max(20, dlRes.ms) * 1000);
  }

  // 3. Upload (~512 KB)
  let ulMbps = 0;
  const upBuf = Buffer.alloc(512 * 1024, 0x41);
  const ulRes = await timedHttpProbe('https://speed.cloudflare.com/__up', 'POST', upBuf, 7000);
  if (ulRes.ok) {
    ulMbps = (upBuf.length * 8) / (Math.max(20, ulRes.ms) * 1000);
  }

  let score = 0;
  if (rtts.length > 0 || dlMbps > 0.01) {
    const dlScore = Math.max(0, Math.min(1, dlMbps / 80));
    const ulScore = ulMbps > 0 ? Math.max(0, Math.min(1, ulMbps / 40)) : dlScore * 0.5;
    const pingScore = Math.max(0, Math.min(1, 1 - (pingMs - 15) / 150));
    const stabScore = Math.max(0, Math.min(1, 1 - jitterMs / 45)) * Math.max(0, Math.min(1, 1 - lossPct / 15));
    const rfScore = rf.rssiDbm !== null ? Math.max(0, Math.min(1, (rf.rssiDbm + 90) / 40)) : 0.85;
    score = Math.max(
      0,
      Math.min(1, dlScore * 0.35 + ulScore * 0.2 + pingScore * 0.2 + stabScore * 0.15 + rfScore * 0.1)
    );
  }

  const tier =
    score < 0.2 ? 0 : score < 0.4 ? 1 : score < 0.6 ? 2 : score < 0.8 ? 3 : 4;

  return {
    downloadMbps: Number(dlMbps.toFixed(1)),
    uploadMbps: Number(ulMbps.toFixed(1)),
    pingMs,
    jitterMs: Number(jitterMs.toFixed(1)),
    packetLossPct: Number(lossPct.toFixed(1)),
    rssiDbm: rf.rssiDbm,
    snrDb: rf.snrDb,
    linkType: rtts.length === 0 && dlMbps <= 0.01 ? 'Offline' : rf.linkType,
    score,
    ratingTier: tier,
    ratingLabel: RATING_LABELS[tier],
    testing: false,
    testedAtMs: Date.now(),
  };
}

export async function getWindowsBatteryStatus(): Promise<WindowsBatterySnapshot> {
  try {
    const { stdout } = await execAsync(
      'powershell -NoProfile -NonInteractive -Command "$b = Get-CimInstance Win32_Battery -ErrorAction SilentlyContinue | Select-Object -First 1; if ($b) { Write-Output ($b.EstimatedChargeRemaining.ToString() + \':\' + $b.BatteryStatus.ToString()) } else { Write-Output \'NONE\' }"',
      { timeout: 2500 }
    );
    const trimmed = stdout.trim();
    if (trimmed && trimmed !== 'NONE' && trimmed.includes(':')) {
      const [pctStr, statusStr] = trimmed.split(':');
      const pct = Math.max(0, Math.min(100, Number(pctStr) || 100));
      const status = Number(statusStr) || 0;
      return { percent: pct, charging: status === 2 || status === 6 || status === 7 || status === 8, hasBattery: true };
    }
  } catch {
    // ignore WMI error
  }
  return { percent: 100, charging: true, hasBattery: false };
}
