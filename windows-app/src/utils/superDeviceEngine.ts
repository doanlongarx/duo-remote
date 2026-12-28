import {
  AdbDevice,
  DiscoveredAndroidDevice,
  PeerInfo,
  SyncedAccountDevice,
} from '../types';

export type SuperDeviceFormFactor = 'laptop' | 'phone' | 'tablet' | 'tv' | 'speaker';

/**
 * Optimal transport route automatically chosen by DUO (strict speed & smoothness priority):
 * 1. usb           — Direct wired USB / Type-C (0ms latency)
 * 2. lan           — Local Wi-Fi / Ethernet / Hotspot direct LAN (<5ms)
 * 3. direct_vpn    — Direct Tailscale / WireGuard / ZeroTier TCP+UDP
 * 4. internet_rdp  — Native Windows Remote Desktop (GDI/DirectX/H.264) over Iroh P2P QUIC
 * 5. internet_duo  — DUO H.264 stream over Iroh P2P QUIC / Encrypted Tunnel
 * 6. offline       — Known device currently asleep / unreachable (1-tap Wake)
 */
export type SmartRouteKind =
  | 'usb'
  | 'lan'
  | 'direct_vpn'
  | 'internet_rdp'
  | 'internet_duo'
  | 'offline';

export interface SuperDeviceNode {
  key: string;
  name: string;
  os: 'windows' | 'android';
  formFactor: SuperDeviceFormFactor;
  connected: boolean;
  online: boolean;
  route: SmartRouteKind;
  routeBadge: string;
  rttMs: number;
  // Underlying handles for zero-question execution
  peer?: PeerInfo;
  adbSerial?: string;
  discovered?: DiscoveredAndroidDevice;
  accountDevice?: SyncedAccountDevice;
  lanIp?: string;
  lanPort?: number;
}

export function classifyDeviceFormFactor(
  name: string,
  os: 'windows' | 'android',
  screenWidth = 0,
  screenHeight = 0
): SuperDeviceFormFactor {
  if (os === 'windows') return 'laptop';
  const n = (name || '').toLowerCase();
  if (
    n.includes('tv') ||
    n.includes('mitv') ||
    n.includes('vision') ||
    n.includes('mibox') ||
    n.includes('shield') ||
    n.includes('bravia') ||
    n.includes('chromecast') ||
    n.includes('firetv')
  ) {
    return 'tv';
  }
  if (
    n.includes('pad') ||
    n.includes('tab') ||
    n.includes('m2105k81') ||
    n.includes('matepad') ||
    n.includes('ipad') ||
    n.includes('surface')
  ) {
    return 'tablet';
  }
  if (n.includes('speaker') || n.includes('audio') || n.includes('buds') || n.includes('pods')) {
    return 'speaker';
  }
  if (screenWidth > 0 && screenHeight > 0) {
    const longSide = Math.max(screenWidth, screenHeight);
    const shortSide = Math.min(screenWidth, screenHeight);
    const ratio = longSide / Math.max(1, shortSide);
    if (shortSide >= 1200 && ratio <= 1.68) return 'tablet';
  }
  return 'phone';
}

export function normalizeDeviceMatchKey(raw?: string): string {
  return String(raw || '')
    .trim()
    .toLowerCase()
    .replace(/[^a-z0-9]/g, '');
}

export function formatRouteBadge(route: SmartRouteKind, connected: boolean): string {
  switch (route) {
    case 'usb':
      return 'USB';
    case 'lan':
      return connected ? 'Wi-Fi' : 'LAN';
    case 'direct_vpn':
      return 'VPN';
    case 'internet_rdp':
      return 'RDP';
    case 'internet_duo':
      return '4G';
    case 'offline':
      return 'Ngủ';
  }
}

export function pickBestWindowsTargetRoute(opts: {
  hasUsb: boolean;
  hasLan: boolean;
  hasDirectVpn: boolean;
  os: 'windows' | 'android';
  rdpEnabled: boolean;
  hasInternetChannel: boolean;
  online: boolean;
}): SmartRouteKind {
  if (opts.hasUsb) return 'usb';
  if (opts.hasLan) return 'lan';
  if (opts.hasDirectVpn) return 'direct_vpn';
  if (opts.online && opts.hasInternetChannel) {
    if (opts.os === 'windows' && opts.rdpEnabled) return 'internet_rdp';
    return 'internet_duo';
  }
  return 'offline';
}

export interface BuildWindowsSuperDevicesInput {
  peers: PeerInfo[];
  adbDevices: AdbDevice[];
  discoveredDevices: DiscoveredAndroidDevice[];
  accountDevices: SyncedAccountDevice[];
  remotePcHostIp?: string;
  remotePcHostName?: string;
  remotePcConnected?: boolean;
  remotePcRttMs?: number;
  selfDeviceId?: string;
  selfDeviceName?: string;
  selfIps?: string[];
}

/**
 * Unifies and deduplicates ALL devices visible to Windows DUO (USB ADB, active Peers,
 * LAN discovery, remote PC session, and Gmail/Phone Account Sync) into one clean,
 * zero-duplicate Super Device list ordered: Connected -> USB -> LAN -> Remote Online -> Standby.
 */
export function buildWindowsSuperDevices(input: BuildWindowsSuperDevicesInput): SuperDeviceNode[] {
  const selfIdNorm = normalizeDeviceMatchKey(input.selfDeviceId);
  const selfNameNorm = normalizeDeviceMatchKey(input.selfDeviceName);
  const selfIpSet = new Set((input.selfIps || []).map((ip) => ip.trim()).filter(Boolean));

  const nodes: SuperDeviceNode[] = [];

  const findExisting = (candidate: {
    peerId?: string;
    deviceId?: string;
    ip?: string;
    name?: string;
    os?: 'windows' | 'android';
  }): SuperDeviceNode | undefined => {
    const pid = normalizeDeviceMatchKey(candidate.peerId);
    const did = normalizeDeviceMatchKey(candidate.deviceId);
    const ip = (candidate.ip || '').trim();
    const nameNorm = normalizeDeviceMatchKey(candidate.name);

    return nodes.find((n) => {
      if (pid && (normalizeDeviceMatchKey(n.peer?.peerId) === pid || normalizeDeviceMatchKey(n.discovered?.peerId) === pid || normalizeDeviceMatchKey(n.accountDevice?.deviceKey) === pid)) {
        return true;
      }
      if (did && (normalizeDeviceMatchKey(n.accountDevice?.deviceId) === did || normalizeDeviceMatchKey(n.accountDevice?.deviceKey) === did)) {
        return true;
      }
      if (ip && ip !== '127.0.0.1' && ip !== 'localhost' && (n.lanIp === ip || n.peer?.remoteIp === ip || n.discovered?.ip === ip || n.accountDevice?.lanIp === ip)) {
        return true;
      }
      if (nameNorm && nameNorm.length >= 3 && normalizeDeviceMatchKey(n.name) === nameNorm && (!candidate.os || n.os === candidate.os)) {
        return true;
      }
      return false;
    });
  };

  // 1. Connected active peers (highest priority — already live!)
  for (const p of input.peers) {
    const isUsb = p.transport === 'usb' || p.remoteIp === '127.0.0.1' || p.remoteIp === 'localhost';
    const route: SmartRouteKind = isUsb
      ? 'usb'
      : p.transport === 'cloud'
        ? 'internet_duo'
        : 'lan';
    nodes.push({
      key: `peer:${p.peerId}`,
      name: p.deviceName || 'Device',
      os: p.os,
      formFactor: classifyDeviceFormFactor(p.deviceName, p.os, p.screenWidth, p.screenHeight),
      connected: true,
      online: true,
      route,
      routeBadge: formatRouteBadge(route, true),
      rttMs: p.rttMs || 0,
      peer: p,
      lanIp: p.remoteIp && p.remoteIp !== '127.0.0.1' ? p.remoteIp : undefined,
      lanPort: p.os === 'android' ? p.androidHttpPort || 19841 : 19840,
    });
  }

  // 1b. Active remote PC session (when Windows is controlling another Windows PC)
  if (input.remotePcConnected && input.remotePcHostName) {
    const existing = findExisting({ ip: input.remotePcHostIp, name: input.remotePcHostName, os: 'windows' });
    if (existing) {
      existing.connected = true;
      existing.online = true;
    } else {
      const isRemoteUrl = Boolean(input.remotePcHostIp && input.remotePcHostIp.startsWith('http'));
      const route: SmartRouteKind = isRemoteUrl ? 'internet_duo' : 'lan';
      nodes.push({
        key: `rpc:${input.remotePcHostIp || input.remotePcHostName}`,
        name: input.remotePcHostName,
        os: 'windows',
        formFactor: 'laptop',
        connected: true,
        online: true,
        route,
        routeBadge: formatRouteBadge(route, true),
        rttMs: input.remotePcRttMs || 0,
        lanIp: isRemoteUrl ? undefined : input.remotePcHostIp,
        lanPort: 19840,
      });
    }
  }

  // 2. Attached USB ADB Android devices (always upgrades matching peer/node to USB 0ms!)
  for (const adb of input.adbDevices) {
    if (adb.state !== 'device') continue;
    const label = adb.model || adb.serial;
    const existing = findExisting({ name: label, os: 'android' }) ||
      nodes.find((n) => n.os === 'android' && n.peer?.transport === 'usb' && !n.adbSerial);
    if (existing) {
      existing.adbSerial = adb.serial;
      existing.route = 'usb';
      existing.routeBadge = formatRouteBadge('usb', existing.connected);
      existing.online = true;
    } else {
      nodes.push({
        key: `usb:${adb.serial}`,
        name: label,
        os: 'android',
        formFactor: classifyDeviceFormFactor(label, 'android'),
        connected: false,
        online: true,
        route: 'usb',
        routeBadge: 'USB',
        rttMs: 0,
        adbSerial: adb.serial,
      });
    }
  }

  // 3. LAN / Hotspot discovered devices
  for (const d of input.discoveredDevices) {
    if (d.ip && selfIpSet.has(d.ip.trim())) continue;
    const osKind: 'windows' | 'android' = d.os === 'windows' ? 'windows' : 'android';
    const existing = findExisting({ peerId: d.peerId, ip: d.ip, name: d.name, os: osKind });
    if (existing) {
      existing.discovered = d;
      if (!existing.lanIp && d.ip) existing.lanIp = d.ip;
      if (!existing.lanPort && d.port) existing.lanPort = d.port;
      if (d.online) existing.online = true;
      if (existing.route !== 'usb' && d.online) {
        existing.route = 'lan';
        existing.routeBadge = formatRouteBadge('lan', existing.connected);
      }
    } else {
      const route: SmartRouteKind = d.online ? 'lan' : 'offline';
      nodes.push({
        key: `lan:${d.peerId || d.ip || d.name}`,
        name: d.name || d.ip,
        os: osKind,
        formFactor: classifyDeviceFormFactor(d.name, osKind, d.screenWidth, d.screenHeight),
        connected: false,
        online: d.online,
        route,
        routeBadge: formatRouteBadge(route, false),
        rttMs: 0,
        discovered: d,
        lanIp: d.ip,
        lanPort: d.port || (osKind === 'windows' ? 19840 : 19841),
      });
    }
  }

  // 4. Account-Synced devices (Gmail / Phone — enables seamless 4G/Internet & cross-network discovery!)
  for (const dev of input.accountDevices) {
    if (dev.isSelf) continue;
    if (selfIdNorm && normalizeDeviceMatchKey(dev.deviceId) === selfIdNorm) continue;
    if (dev.lanIp && selfIpSet.has(dev.lanIp.trim()) && normalizeDeviceMatchKey(dev.deviceName) === selfNameNorm) {
      continue;
    }
    const existing = findExisting({
      peerId: dev.deviceKey,
      deviceId: dev.deviceId,
      ip: dev.lanIp,
      name: dev.deviceName,
      os: dev.os,
    });
    const hasDirectVpn = Boolean((dev.directHosts || []).some((h) => h.kind === 'vpn'));
    const hasInternetChannel = Boolean(dev.irohAddr || dev.tunnelUrl || (dev.deviceId && dev.internetPassword));

    if (existing) {
      existing.accountDevice = dev;
      if (dev.online) existing.online = true;
      if (!existing.lanIp && dev.lanIp) existing.lanIp = dev.lanIp;
      if (existing.route === 'offline' && dev.online) {
        existing.route = pickBestWindowsTargetRoute({
          hasUsb: Boolean(existing.adbSerial || existing.peer?.transport === 'usb'),
          hasLan: Boolean(existing.discovered?.online),
          hasDirectVpn,
          os: dev.os,
          rdpEnabled: Boolean(dev.rdpEnabled),
          hasInternetChannel,
          online: dev.online,
        });
        existing.routeBadge = formatRouteBadge(existing.route, existing.connected);
      }
    } else {
      const route = pickBestWindowsTargetRoute({
        hasUsb: false,
        hasLan: false,
        hasDirectVpn,
        os: dev.os,
        rdpEnabled: Boolean(dev.rdpEnabled),
        hasInternetChannel,
        online: dev.online,
      });
      nodes.push({
        key: `acct:${dev.deviceKey || dev.deviceId || dev.deviceName}`,
        name: dev.deviceName || dev.deviceId,
        os: dev.os,
        formFactor: classifyDeviceFormFactor(dev.deviceName, dev.os, dev.screenWidth, dev.screenHeight),
        connected: false,
        online: dev.online,
        route,
        routeBadge: formatRouteBadge(route, false),
        rttMs: 0,
        accountDevice: dev,
        lanIp: dev.lanIp || undefined,
        lanPort: dev.port || (dev.os === 'windows' ? 19840 : 19841),
      });
    }
  }

  const routeRank: Record<SmartRouteKind, number> = {
    usb: 0,
    lan: 1,
    direct_vpn: 2,
    internet_rdp: 3,
    internet_duo: 4,
    offline: 5,
  };

  return nodes.sort((a, b) => {
    if (a.connected !== b.connected) return a.connected ? -1 : 1;
    if (a.online !== b.online) return a.online ? -1 : 1;
    if (routeRank[a.route] !== routeRank[b.route]) return routeRank[a.route] - routeRank[b.route];
    return a.name.localeCompare(b.name);
  });
}
