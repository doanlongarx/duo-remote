import { execFile, spawn } from 'child_process';
import fs from 'fs';
import net from 'net';
import os from 'os';
import path from 'path';
import { WebSocket } from 'ws';
import { duoLogger } from './duoLogger';
import { InternetResolveResult, resolveInternetRemotePeer } from './internetRemote';

export interface DirectRdpCandidate {
  host: string;
  port: number;
  kind: 'vpn' | 'lan';
  iface?: string;
}

export interface WindowsRdpState {
  supported: boolean;
  edition: string;
  enabled: boolean;
  listening: boolean;
  port: number;
  nlaEnabled: boolean;
  optimized60fps: boolean;
  username: string;
  firewallTcpEnabled: boolean;
  firewallUdpEnabled: boolean;
  directCandidates: DirectRdpCandidate[];
  statusText: string;
}

export interface RdpLaunchResult {
  ok: boolean;
  mode?: 'direct_vpn' | 'direct_lan' | 'tunnel_tls';
  endpoint?: string;
  deviceName?: string;
  rdpUser?: string;
  errorCode?: string;
  error?: string;
}

const activeLocalBridges = new Set<net.Server>();

function runPowerShell(script: string, timeoutMs = 8000): Promise<{ ok: boolean; stdout: string; stderr: string }> {
  return new Promise((resolve) => {
    const encoded = Buffer.from(script, 'utf16le').toString('base64');
    execFile(
      'powershell.exe',
      ['-NoProfile', '-NonInteractive', '-EncodedCommand', encoded],
      { timeout: timeoutMs, windowsHide: true },
      (err, stdout, stderr) => {
        resolve({
          ok: !err,
          stdout: String(stdout || '').trim(),
          stderr: String(stderr || '').trim(),
        });
      }
    );
  });
}

export function probeTcpPort(host: string, port: number, timeoutMs = 650): Promise<boolean> {
  return new Promise((resolve) => {
    let settled = false;
    const sock = net.connect({ host, port });
    const done = (ok: boolean) => {
      if (settled) return;
      settled = true;
      try { sock.destroy(); } catch { /* ignore */ }
      resolve(ok);
    };
    sock.setTimeout(timeoutMs);
    sock.once('connect', () => done(true));
    sock.once('timeout', () => done(false));
    sock.once('error', () => done(false));
  });
}

/**
 * Collects direct IPv4 RDP candidates on this machine:
 * - VPN interfaces (Tailscale 100.64-127.x.x, WireGuard, ZeroTier, OpenVPN) come FIRST for direct P2P TCP+UDP!
 * - LAN interfaces (Wi-Fi / Ethernet) follow for same-network direct TCP+UDP.
 */
export function collectLocalDirectRdpCandidates(rdpPort = 3389): DirectRdpCandidate[] {
  const vpn: DirectRdpCandidate[] = [];
  const lan: DirectRdpCandidate[] = [];
  const nets = os.networkInterfaces();
  for (const [name, list] of Object.entries(nets)) {
    if (!list) continue;
    const lower = name.toLowerCase();
    if (lower.includes('loopback') || lower.includes('vethernet') || lower.includes('wsl') || lower.includes('docker')) {
      continue;
    }
    for (const addr of list) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      const ip = addr.address;
      if (ip.startsWith('169.254.') || ip.startsWith('127.')) continue;
      const parts = ip.split('.').map(Number);
      const isTailscaleCgnat = parts[0] === 100 && parts[1] >= 64 && parts[1] <= 127;
      const isVpnName =
        lower.includes('tailscale') ||
        lower.includes('wireguard') ||
        lower.includes('zerotier') ||
        lower.includes('wintun') ||
        lower.includes('openvpn') ||
        lower.includes('tap-windows') ||
        lower.includes('vpn');
      if (isTailscaleCgnat || isVpnName) {
        vpn.push({ host: ip, port: rdpPort, kind: 'vpn', iface: name });
      } else if (
        ip.startsWith('192.168.') ||
        ip.startsWith('10.') ||
        (parts[0] === 172 && parts[1] >= 16 && parts[1] <= 31)
      ) {
        if (!ip.startsWith('192.168.137.')) {
          lan.push({ host: ip, port: rdpPort, kind: 'lan', iface: name });
        }
      }
    }
  }
  return [...vpn, ...lan];
}

export async function inspectWindowsRdpState(): Promise<WindowsRdpState> {
  const username = (() => {
    try { return os.userInfo().username || 'Administrator'; } catch { return 'Administrator'; }
  })();
  if (process.platform !== 'win32') {
    return {
      supported: false,
      edition: process.platform,
      enabled: false,
      listening: false,
      port: 3389,
      nlaEnabled: false,
      optimized60fps: false,
      username,
      firewallTcpEnabled: false,
      firewallUdpEnabled: false,
      directCandidates: [],
      statusText: 'Chỉ hỗ trợ trên Windows',
    };
  }

  const ps = `
$os = Get-CimInstance Win32_OperatingSystem -ErrorAction SilentlyContinue
$ts = Get-ItemProperty "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server" -ErrorAction SilentlyContinue
$ws = Get-ItemProperty "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server\\WinStations" -ErrorAction SilentlyContinue
$rdp = Get-ItemProperty "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server\\WinStations\\RDP-Tcp" -ErrorAction SilentlyContinue
$pol = Get-ItemProperty "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -ErrorAction SilentlyContinue
$svc = Get-Service TermService -ErrorAction SilentlyContinue
$fwTcp = (Get-NetFirewallRule -Name "RemoteDesktop-UserMode-In-TCP" -ErrorAction SilentlyContinue).Enabled
$fwUdp = (Get-NetFirewallRule -Name "RemoteDesktop-UserMode-In-UDP" -ErrorAction SilentlyContinue).Enabled
$fwIroh = (Get-NetFirewallRule -DisplayName "DUO Iroh P2P QUIC (UDP 19849)" -ErrorAction SilentlyContinue | Select-Object -First 1).Enabled
[PSCustomObject]@{
  caption = [string]$os.Caption
  sku = [int]$os.OperatingSystemSKU
  deny = if ($null -ne $ts) { [int]$ts.fDenyTSConnections } else { 1 }
  port = if ($null -ne $rdp -and $rdp.PortNumber) { [int]$rdp.PortNumber } else { 3389 }
  nla = if ($null -ne $rdp) { [int]$rdp.UserAuthentication } else { 1 }
  dwmInterval = if ($null -ne $ws -and $null -ne $ws.DWMFRAMEINTERVAL) { [int]$ws.DWMFRAMEINTERVAL } else { 33 }
  avcHw = if ($null -ne $pol -and $null -ne $pol.AVCHardwareEncodePreferred) { [int]$pol.AVCHardwareEncodePreferred } else { 0 }
  svcRunning = ($null -ne $svc -and $svc.Status -eq 'Running')
  fwTcp = ([string]$fwTcp -eq 'True')
  fwUdp = ([string]$fwUdp -eq 'True')
  fwIroh = ([string]$fwIroh -eq 'True')
} | ConvertTo-Json -Compress
`;
  const res = await runPowerShell(ps, 6000);
  let caption = 'Windows';
  let sku = 48;
  let deny = 1;
  let port = 3389;
  let nla = 1;
  let dwmInterval = 33;
  let avcHw = 0;
  let svcRunning = false;
  let fwTcp = false;
  let fwUdp = false;
  let fwIroh = false;

  if (res.ok && res.stdout) {
    try {
      const parsed = JSON.parse(res.stdout) as {
        caption?: string;
        sku?: number;
        deny?: number;
        port?: number;
        nla?: number;
        dwmInterval?: number;
        avcHw?: number;
        svcRunning?: boolean;
        fwTcp?: boolean;
        fwUdp?: boolean;
        fwIroh?: boolean;
      };
      caption = parsed.caption || caption;
      sku = typeof parsed.sku === 'number' ? parsed.sku : sku;
      deny = typeof parsed.deny === 'number' ? parsed.deny : deny;
      port = typeof parsed.port === 'number' && parsed.port > 0 ? parsed.port : 3389;
      nla = typeof parsed.nla === 'number' ? parsed.nla : 1;
      dwmInterval = typeof parsed.dwmInterval === 'number' ? parsed.dwmInterval : 33;
      avcHw = typeof parsed.avcHw === 'number' ? parsed.avcHw : 0;
      svcRunning = Boolean(parsed.svcRunning);
      fwTcp = Boolean(parsed.fwTcp);
      fwUdp = Boolean(parsed.fwUdp);
      fwIroh = Boolean(parsed.fwIroh);
    } catch {
      // ignore parse fallback
    }
  }

  // SKU 101/100/98/99 = Windows Home editions (no built-in Microsoft RDP Server)
  const isHome = /home/i.test(caption) || sku === 101 || sku === 100 || sku === 98 || sku === 99;
  const listening = await probeTcpPort('127.0.0.1', port, 400);
  const enabled = !isHome && deny === 0 && (svcRunning || listening);
  const optimized60fps = dwmInterval > 0 && dwmInterval <= 16 && avcHw === 1 && fwIroh;
  const directCandidates = collectLocalDirectRdpCandidates(port);

  const statusText = isHome
    ? 'Windows Home chưa có RDP Server gốc (vẫn điều khiển qua DUO H.264)'
    : enabled && listening
      ? `Windows RDP sẵn sàng${optimized60fps ? ' (60fps GPU + P2P UDP)' : ''} · User: ${username}`
      : 'Windows Remote Desktop đang tắt — bấm Tự động bật RDP';

  return {
    supported: !isHome,
    edition: caption,
    enabled,
    listening,
    port,
    nlaEnabled: nla === 1,
    optimized60fps,
    username,
    firewallTcpEnabled: fwTcp,
    firewallUdpEnabled: fwUdp,
    directCandidates,
    statusText,
  };
}

/**
 * 1-click Auto-Setup for Windows Remote Desktop (RDP):
 * - Enables fDenyTSConnections = 0 + NLA security (UserAuthentication = 1)
 * - Enables both TCP & UDP Remote Desktop firewall rules
 * - Sets TermService to Automatic and starts it
 */
export async function autoSetupWindowsRdp(): Promise<{ ok: boolean; state: WindowsRdpState; error?: string }> {
  const before = await inspectWindowsRdpState();
  if (!before.supported) {
    return {
      ok: false,
      state: before,
      error: 'Phiên bản Windows Home không tích hợp sẵn RDP Server của Microsoft. Bạn vẫn có thể dùng chế độ DUO H.264.',
    };
  }
  if (before.enabled && before.listening && before.firewallTcpEnabled && before.firewallUdpEnabled && before.optimized60fps) {
    return { ok: true, state: before };
  }

  const setupCmd = [
    'Set-ItemProperty -Path "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server" -Name "fDenyTSConnections" -Value 0 -Force',
    'Set-ItemProperty -Path "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server\\WinStations\\RDP-Tcp" -Name "UserAuthentication" -Value 1 -Force',
    // Unlock 60 FPS DWM over RDP (default Windows cap is 30 FPS / 33ms)
    'Set-ItemProperty -Path "HKLM:\\SYSTEM\\CurrentControlSet\\Control\\Terminal Server\\WinStations" -Name "DWMFRAMEINTERVAL" -Value 15 -Type DWord -Force',
    // Enable GPU Hardware H.264 (NVENC/QSV/VCE) AVC420 low-latency encoding for smooth 4G/LAN RDP
    'New-Item -Path "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -Force | Out-Null',
    'Set-ItemProperty -Path "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -Name "AVCHardwareEncodePreferred" -Value 1 -Type DWord -Force',
    'Set-ItemProperty -Path "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -Name "bEnumerateHWBeforeSW" -Value 1 -Type DWord -Force',
    'Set-ItemProperty -Path "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -Name "fEnableVirtualizedGraphics" -Value 1 -Type DWord -Force',
    'Set-ItemProperty -Path "HKLM:\\SOFTWARE\\Policies\\Microsoft\\Windows NT\\Terminal Services" -Name "AVC444ModePreferred" -Value 0 -Type DWord -Force',
    // Permanent Windows Firewall rule for DUO Iroh P2P QUIC UDP hole-punching (works across ALL DUO versions!)
    'Remove-NetFirewallRule -DisplayName "DUO Iroh P2P QUIC (UDP 19849)" -ErrorAction SilentlyContinue',
    'New-NetFirewallRule -DisplayName "DUO Iroh P2P QUIC (UDP 19849)" -Direction Inbound -Protocol UDP -LocalPort 19849 -Action Allow -Profile Any -ErrorAction SilentlyContinue | Out-Null',
    'Enable-NetFirewallRule -DisplayGroup "Remote Desktop" -ErrorAction SilentlyContinue',
    'Set-Service -Name TermService -StartupType Automatic -ErrorAction SilentlyContinue',
    'Start-Service -Name TermService -ErrorAction SilentlyContinue',
  ].join('; ');

  const encodedInner = Buffer.from(setupCmd, 'utf16le').toString('base64');
  // If DUO already runs elevated (Admin), apply silently with ZERO UAC popup; otherwise request standard UAC once.
  const runOrElevatePs = `
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if ($isAdmin) {
  & powershell.exe -NoProfile -NonInteractive -EncodedCommand ${encodedInner}
} else {
  Start-Process -FilePath "powershell.exe" -ArgumentList "-NoProfile -NonInteractive -EncodedCommand ${encodedInner}" -Verb RunAs -Wait
}
`;
  const run = await runPowerShell(runOrElevatePs, 35_000);
  await new Promise((r) => setTimeout(r, 900));
  const after = await inspectWindowsRdpState();
  if (after.enabled && after.listening && after.optimized60fps) {
    duoLogger.info('network', `Windows RDP auto-optimized (60fps GPU H.264 + P2P UDP 19849, :${after.port}, user=${after.username})`);
    return { ok: true, state: after };
  }
  if (after.enabled && after.listening) {
    duoLogger.info('network', `Windows RDP ready (:${after.port}, user=${after.username}, optimized60fps=${after.optimized60fps})`);
    return { ok: true, state: after };
  }
  return {
    ok: false,
    state: after,
    error: run.ok ? 'Chưa bật được dịch vụ TermService. Kiểm tra quyền Administrator.' : 'Bạn đã hủy hộp thoại xác nhận quyền Admin (UAC).',
  };
}

/**
 * Starts a local loopback TCP server (127.0.0.1:<ephemeral>) that bridges raw RDP TCP packets
 * over DUO's token-authenticated WSS `/ws/rdp` tunnel to the remote PC's native TermService (:3389).
 */
export function startLocalRdpWsBridge(opts: {
  tunnelUrl: string;
  token: string;
  idleCloseMs?: number;
}): Promise<{ port: number; close: () => void }> {
  return new Promise((resolve, reject) => {
    const wsBase = opts.tunnelUrl
      .trim()
      .replace(/\/+$/, '')
      .replace(/^https:\/\//i, 'wss://')
      .replace(/^http:\/\//i, 'ws://');
    const targetWsUrl = `${wsBase}/ws/rdp?itoken=${encodeURIComponent(opts.token)}`;

    let openConnections = 0;
    let hadConnection = false;
    let idleTimer: NodeJS.Timeout | null = null;
    const sockets = new Set<net.Socket>();
    const wsClients = new Set<WebSocket>();

    const server = net.createServer((clientSock) => {
      clientSock.setNoDelay(true);
      clientSock.setKeepAlive(true, 10_000);
      openConnections++;
      hadConnection = true;
      if (idleTimer) {
        clearTimeout(idleTimer);
        idleTimer = null;
      }
      sockets.add(clientSock);

      const ws = new WebSocket(targetWsUrl, {
        perMessageDeflate: false,
        handshakeTimeout: 10_000,
        headers: { 'X-Duo-Internet-Token': opts.token },
      });
      wsClients.add(ws);

      const pendingChunks: Buffer[] = [];
      let wsReady = false;

      const teardown = () => {
        if (sockets.delete(clientSock)) {
          openConnections = Math.max(0, openConnections - 1);
        }
        wsClients.delete(ws);
        try { clientSock.destroy(); } catch { /* ignore */ }
        try {
          if (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING) ws.close();
        } catch { /* ignore */ }
        if (hadConnection && openConnections === 0 && !idleTimer) {
          idleTimer = setTimeout(() => closeBridge(), opts.idleCloseMs ?? 20_000);
        }
      };

      ws.on('open', () => {
        wsReady = true;
        for (const chunk of pendingChunks) {
          if (ws.readyState === WebSocket.OPEN) ws.send(chunk, { binary: true, compress: false });
        }
        pendingChunks.length = 0;
      });

      ws.on('message', (data, isBinary) => {
        if (!isBinary) return;
        const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
        if (!clientSock.destroyed) {
          const ok = clientSock.write(buf);
          if (!ok) {
            clientSock.once('drain', () => { /* backpressure cleared */ });
          }
        }
      });

      clientSock.on('data', (chunk: Buffer) => {
        if (!wsReady) {
          pendingChunks.push(Buffer.from(chunk));
          return;
        }
        if (ws.readyState === WebSocket.OPEN) {
          ws.send(chunk, { binary: true, compress: false });
        }
      });

      ws.on('close', teardown);
      ws.on('error', teardown);
      clientSock.on('close', teardown);
      clientSock.on('error', teardown);
    });

    const closeBridge = () => {
      if (idleTimer) {
        clearTimeout(idleTimer);
        idleTimer = null;
      }
      activeLocalBridges.delete(server);
      for (const s of sockets) {
        try { s.destroy(); } catch { /* ignore */ }
      }
      for (const w of wsClients) {
        try { w.close(); } catch { /* ignore */ }
      }
      sockets.clear();
      wsClients.clear();
      try { server.close(); } catch { /* ignore */ }
    };

    server.on('error', (err) => {
      closeBridge();
      reject(err);
    });

    server.listen(0, '127.0.0.1', () => {
      const addr = server.address();
      if (!addr || typeof addr === 'string') {
        closeBridge();
        reject(new Error('Failed to bind local RDP loopback port'));
        return;
      }
      activeLocalBridges.add(server);
      // Safety idle timeout if mstsc never connects (2 minutes)
      idleTimer = setTimeout(() => {
        if (!hadConnection) closeBridge();
      }, 120_000);
      resolve({ port: addr.port, close: closeBridge });
    });
  });
}

export function stopAllLocalRdpBridges(): void {
  for (const srv of Array.from(activeLocalBridges)) {
    try { srv.close(); } catch { /* ignore */ }
  }
  activeLocalBridges.clear();
}

export function buildRdpProfileContent(opts: {
  address: string;
  username?: string;
  useDirectUdp: boolean;
}): string {
  const lines = [
    `full address:s:${opts.address}`,
    'prompt for credentials:i:1',
    'enablecredsspsupport:i:1',
    'authentication level:i:2',
    'negotiate security layer:i:1',
    'screen mode id:i:2',
    'use multimon:i:0',
    'smart sizing:i:1',
    'dynamic resolution:i:1',
    'session bpp:i:32',
    'compression:i:1',
    'audiomode:i:0',
    'audiocapturemode:i:0',
    'redirectclipboard:i:1',
    'redirectprinters:i:0',
    'redirectcomports:i:0',
    'redirectsmartcards:i:0',
    'autoreconnection enabled:i:1',
    'networkautodetect:i:1',
    'bandwidthautodetect:i:1',
    'connection type:i:7',
    'disable wallpaper:i:0',
    'allow font smoothing:i:1',
    'allow desktop composition:i:1',
    'disable full window drag:i:0',
    'disable menu anims:i:0',
    'disable themes:i:0',
    // When using local TCP loopback bridge over 4G, disable UDP transport probing so mstsc connects in <0.5s;
    // when Direct LAN/VPN, keep native TCP + UDP enabled for lowest latency!
    `use udp:i:${opts.useDirectUdp ? 1 : 0}`,
  ];
  if (opts.username && opts.username.trim()) {
    lines.push(`username:s:${opts.username.trim()}`);
  }
  return lines.join('\r\n') + '\r\n';
}

async function pickReachableDirectRdp(
  candidates: DirectRdpCandidate[]
): Promise<DirectRdpCandidate | null> {
  if (!candidates || candidates.length === 0) return null;
  const selfIps = new Set(collectLocalDirectRdpCandidates(3389).map((c) => c.host));
  const filtered = candidates.filter((c) => c.host && c.port > 0 && !selfIps.has(c.host));
  if (filtered.length === 0) return null;

  // Prefer VPN direct (Tailscale/WireGuard/ZeroTier) over LAN if both respond, else fastest reachable!
  const checks = await Promise.all(
    filtered.map(async (c) => ({ c, ok: await probeTcpPort(c.host, c.port, 650) }))
  );
  const vpnHit = checks.find((x) => x.ok && x.c.kind === 'vpn');
  if (vpnHit) return vpnHit.c;
  const lanHit = checks.find((x) => x.ok);
  return lanHit ? lanHit.c : null;
}

/**
 * Zero-Config 1-Click Windows Remote Desktop (RDP) Connection using ONLY 9-digit Code + Password:
 * 1. Resolves Host via AES-256-GCM encrypted MQTT rendezvous.
 * 2. Races Direct VPN (Tailscale/WireGuard/ZeroTier) & LAN TCP+UDP first (ZERO middleman!).
 * 3. Falls back seamlessly to local loopback TCP <-> WSS `/ws/rdp` encrypted tunnel over 4G/Internet.
 * 4. Launches native Windows `mstsc.exe` (full GDI/DirectX/AVC444 hardware rendering + Lock Screen + UAC!).
 */
export async function connectWindowsRdpByCode(
  deviceId: string,
  password: string,
  preResolved?: InternetResolveResult
): Promise<RdpLaunchResult> {
  const res = preResolved || (await resolveInternetRemotePeer(deviceId, password));
  if (!res.ok || !res.url || !res.token) {
    return {
      ok: false,
      errorCode: res.errorCode || 'offline',
      error: res.error || 'Không tìm thấy máy đích.',
    };
  }
  if (res.rdpEnabled === false) {
    return {
      ok: false,
      errorCode: 'rdp_disabled',
      error: 'Máy đích chưa bật Windows Remote Desktop (hoặc đang dùng Windows Home). Hãy bật RDP trên máy đích hoặc dùng nút "DUO H.264".',
    };
  }

  let address = '';
  let mode: RdpLaunchResult['mode'] = 'tunnel_tls';
  let useDirectUdp = false;
  let bridgeCleanup: (() => void) | null = null;

  const directHit = await pickReachableDirectRdp(res.directHosts || []);
  if (directHit) {
    address = `${directHit.host}:${directHit.port}`;
    mode = directHit.kind === 'vpn' ? 'direct_vpn' : 'direct_lan';
    useDirectUdp = true;
    duoLogger.info('network', `RDP Direct (${mode}) reachable at ${address} — launching native TCP+UDP mstsc.exe`);
  } else {
    const bridge = await startLocalRdpWsBridge({
      tunnelUrl: res.url,
      token: res.token,
    });
    address = `127.0.0.1:${bridge.port}`;
    mode = 'tunnel_tls';
    useDirectUdp = false;
    bridgeCleanup = bridge.close;
    duoLogger.info('network', `RDP TLS Bridge active on ${address} -> ${res.url}/ws/rdp`);
  }

  const rdpDir = path.join(os.tmpdir(), 'duo-rdp');
  fs.mkdirSync(rdpDir, { recursive: true });
  const rdpFile = path.join(rdpDir, `duo-${Date.now()}.rdp`);
  const content = buildRdpProfileContent({
    address,
    username: res.rdpUser,
    useDirectUdp,
  });
  fs.writeFileSync(rdpFile, content, 'utf8');

  try {
    const child = spawn('mstsc.exe', [rdpFile], {
      detached: true,
      stdio: 'ignore',
      windowsHide: false,
    });
    child.on('exit', () => {
      try { fs.unlinkSync(rdpFile); } catch { /* ignore */ }
      if (bridgeCleanup) {
        setTimeout(() => bridgeCleanup?.(), 1500);
      }
    });
    child.unref();
  } catch (err) {
    bridgeCleanup?.();
    return {
      ok: false,
      errorCode: 'mstsc_error',
      error: `Không thể mở Windows Remote Desktop (mstsc.exe): ${err instanceof Error ? err.message : String(err)}`,
    };
  }

  return {
    ok: true,
    mode,
    endpoint: address,
    deviceName: res.deviceName || deviceId,
    rdpUser: res.rdpUser || '',
  };
}
