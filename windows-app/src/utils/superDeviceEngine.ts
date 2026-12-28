import {
  AdbDevice,
  DiscoveredAndroidDevice,
  DisplayNode,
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
  displayIndex: number; // #2, #3, ... (Host is #1)
  // Canonical hardware identity fields (prevents duplicates AND protects twin same-model units!)
  canonicalPeerId?: string;
  hardwareSerial?: string;
  deviceModel?: string;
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

export function isWifiAdbSerial(raw?: string): boolean {
  return /^\d{1,3}(?:\.\d{1,3}){3}:\d+$/.test(String(raw || '').trim());
}

export function normalizeHardwareSerial(raw?: string): string {
  const s = String(raw || '').trim();
  if (!s || /^unknown$/i.test(s) || /^none$/i.test(s) || isWifiAdbSerial(s)) return '';
  return s.toLowerCase().replace(/[^a-z0-9]/g, '');
}

function extractRealCanonicalId(raw?: string): string {
  const s = String(raw || '').trim();
  if (!s) return '';
  if (/^(ip-|usb:|lan:|acct:|peer:|rpc:)/i.test(s)) return '';
  if (/^\d{1,3}(?:\.\d{1,3}){3}(?::\d+)?$/.test(s)) return '';
  return normalizeDeviceMatchKey(s);
}

function isLikelyRawModelCode(name: string, model?: string): boolean {
  const clean = name.trim();
  if (!clean) return true;
  if (model && normalizeDeviceMatchKey(clean) === normalizeDeviceMatchKey(model)) return true;
  // Raw OEM board/model codes such as M2105K81AC, MNA-AL00, MAG-AN00, SM-S918B
  return /^[A-Z]{2,5}[-_]?[A-Z0-9]{4,}$/.test(clean) && !clean.includes(' ');
}

function choosePreferredDisplayName(
  currentName: string,
  incomingName: string,
  deviceModel?: string
): string {
  const cur = (currentName || '').trim();
  const inc = (incomingName || '').trim();
  if (!cur) return inc || 'Device';
  if (!inc) return cur;
  const curRaw = isLikelyRawModelCode(cur, deviceModel);
  const incRaw = isLikelyRawModelCode(inc, deviceModel);
  // Always keep a user-defined friendly alias (e.g. "Mipad 5", "Huawei P60 pro") over raw model code ("M2105K81AC", "MNA-AL00")
  if (curRaw && !incRaw) return inc;
  if (!curRaw && incRaw) return cur;
  return cur;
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
  displayNodes?: DisplayNode[];
  remotePcHostIp?: string;
  remotePcHostName?: string;
  remotePcConnected?: boolean;
  remotePcRttMs?: number;
  selfDeviceId?: string;
  selfDeviceName?: string;
  selfIps?: string[];
}

/**
 * Unifies and deduplicates ALL devices visible to Windows DUO (active Peers, LAN discovery,
 * USB/Wi-Fi ADB, remote PC session, and Gmail/Phone Account Sync) into one clean,
 * zero-duplicate Super Device list using strict Hardware Serial & Canonical Peer ID matching:
 *   - Same hardwareSerial OR same canonical peerId -> ALWAYS 1 physical device (merges aliases & models).
 *   - Different hardwareSerial OR different canonical peerId -> ALWAYS 2 distinct devices (protects twin models like 2x HTC 5G Hub!).
 */
export function buildWindowsSuperDevices(input: BuildWindowsSuperDevicesInput): SuperDeviceNode[] {
  const selfIdNorm = extractRealCanonicalId(input.selfDeviceId);
  const selfNameNorm = normalizeDeviceMatchKey(input.selfDeviceName);
  const selfIpSet = new Set((input.selfIps || []).map((ip) => ip.trim()).filter(Boolean));

  const nodes: SuperDeviceNode[] = [];

  const getNodeCanonicalIds = (n: SuperDeviceNode): string[] => {
    const ids = new Set<string>();
    for (const raw of [
      n.canonicalPeerId,
      n.peer?.peerId,
      n.discovered?.id,
      n.discovered?.peerId,
      n.accountDevice?.deviceKey,
      n.accountDevice?.deviceId,
    ]) {
      const id = extractRealCanonicalId(raw);
      if (id) ids.add(id);
    }
    return Array.from(ids);
  };

  const getNodeSerial = (n: SuperDeviceNode): string =>
    normalizeHardwareSerial(
      n.hardwareSerial ||
        n.peer?.hardwareSerial ||
        n.peer?.usbSerial ||
        n.discovered?.hardwareSerial ||
        n.accountDevice?.hardwareSerial ||
        n.adbSerial
    );

  const findExisting = (candidate: {
    peerId?: string;
    deviceId?: string;
    hardwareSerial?: string;
    ip?: string;
    name?: string;
    model?: string;
    os?: 'windows' | 'android';
  }): SuperDeviceNode | undefined => {
    const candSerial = normalizeHardwareSerial(candidate.hardwareSerial);
    const candIds = new Set<string>();
    for (const raw of [candidate.peerId, candidate.deviceId]) {
      const id = extractRealCanonicalId(raw);
      if (id) candIds.add(id);
    }
    const candIp = (candidate.ip || '').trim();
    const candNonLoopIp = candIp && candIp !== '127.0.0.1' && candIp !== 'localhost' ? candIp : '';
    const candNameNorm = normalizeDeviceMatchKey(candidate.name);
    const candModelNorm = normalizeDeviceMatchKey(candidate.model);

    const hasConflict = (n: SuperDeviceNode): boolean => {
      if (candidate.os && n.os !== candidate.os) return true;
      // HARD VETO #1: Different real hardware serials => GUARANTEED 2 different physical units!
      const exSerial = getNodeSerial(n);
      if (candSerial && exSerial && candSerial !== exSerial) return true;
      // HARD VETO #2: Different real persistent peerIds (e.g. and-a19e93c3 vs and-6398a93f) => GUARANTEED 2 different units!
      const exIds = getNodeCanonicalIds(n);
      if (candIds.size > 0 && exIds.length > 0) {
        const anyOverlap = exIds.some((id) => candIds.has(id));
        if (!anyOverlap) return true;
      }
      return false;
    };

    // Pass 1 (100% Certain): Exact Hardware Serial match
    if (candSerial) {
      const bySerial = nodes.find((n) => !hasConflict(n) && getNodeSerial(n) === candSerial);
      if (bySerial) return bySerial;
    }

    // Pass 2 (100% Certain): Exact Canonical Peer ID / Device Key / Device ID match
    if (candIds.size > 0) {
      const byId = nodes.find((n) => !hasConflict(n) && getNodeCanonicalIds(n).some((id) => candIds.has(id)));
      if (byId) return byId;
    }

    // Pass 3 (High Confidence): Same non-loopback LAN IP (only if neither serial nor peerId conflicts!)
    if (candNonLoopIp) {
      const byIp = nodes.find(
        (n) =>
          !hasConflict(n) &&
          (n.lanIp === candNonLoopIp ||
            n.peer?.remoteIp === candNonLoopIp ||
            n.discovered?.ip === candNonLoopIp ||
            n.accountDevice?.lanIp === candNonLoopIp)
      );
      if (byIp) return byIp;
    }

    // Pass 4 (Fallback ONLY when one side lacks a canonical peerId — e.g. raw USB ADB before handshake):
    // Match by name or hardware model ONLY when unambiguous (exactly 1 compatible candidate exists!)
    const modelOrNameMatches = nodes.filter((n) => {
      if (hasConflict(n)) return false;
      const exIds = getNodeCanonicalIds(n);
      // If both sides already have real canonical IDs, Pass 2 would have matched if they were the same unit
      if (candIds.size > 0 && exIds.length > 0) return false;
      const exNameNorm = normalizeDeviceMatchKey(n.name);
      const exModelNorm = normalizeDeviceMatchKey(n.deviceModel || n.discovered?.deviceModel || n.peer?.deviceModel);
      return Boolean(
        (candNameNorm.length >= 3 && (exNameNorm === candNameNorm || exModelNorm === candNameNorm)) ||
          (candModelNorm.length >= 3 && (exModelNorm === candModelNorm || exNameNorm === candModelNorm))
      );
    });
    if (modelOrNameMatches.length === 1) {
      return modelOrNameMatches[0];
    }
    return undefined;
  };

  const displayNodeById = new Map<string, DisplayNode>();
  for (const dn of input.displayNodes || []) {
    if (dn.isHost) continue;
    const norm = extractRealCanonicalId(dn.deviceId);
    if (norm) displayNodeById.set(norm, dn);
  }

  const resolveKnownDisplayIndex = (
    peerSlot?: number,
    ...candidateIds: Array<string | undefined>
  ): number => {
    if (peerSlot && peerSlot >= 2) return peerSlot;
    for (const raw of candidateIds) {
      const norm = extractRealCanonicalId(raw);
      const found = norm ? displayNodeById.get(norm) : undefined;
      if (found && found.displayIndex >= 2) return found.displayIndex;
    }
    return 0;
  };

  // 1. Connected active peers (highest priority — already live!)
  for (const p of input.peers) {
    const isUsb = p.transport === 'usb' || p.remoteIp === '127.0.0.1' || p.remoteIp === 'localhost';
    const route: SmartRouteKind = isUsb
      ? 'usb'
      : p.transport === 'cloud'
        ? 'internet_duo'
        : 'lan';
    const hwSerial = normalizeHardwareSerial(p.hardwareSerial || p.usbSerial) || undefined;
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
      displayIndex: resolveKnownDisplayIndex(p.displaySlot, p.peerId),
      canonicalPeerId: p.peerId,
      hardwareSerial: hwSerial,
      deviceModel: p.deviceModel,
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
        displayIndex: 2,
        lanIp: isRemoteUrl ? undefined : input.remotePcHostIp,
        lanPort: 19840,
      });
    }
  }

  // 2. LAN / Hotspot discovered & known devices (carry canonical d.id + custom display alias + deviceModel!)
  for (const d of input.discoveredDevices) {
    if (d.ip && selfIpSet.has(d.ip.trim())) continue;
    const osKind: 'windows' | 'android' = d.os === 'windows' ? 'windows' : 'android';
    const discoveredId = d.id || d.peerId || '';
    const existing = findExisting({
      peerId: discoveredId,
      hardwareSerial: d.hardwareSerial,
      ip: d.ip,
      name: d.name,
      model: d.deviceModel,
      os: osKind,
    });
    if (existing) {
      existing.discovered = d;
      if (!existing.displayIndex) existing.displayIndex = resolveKnownDisplayIndex(undefined, discoveredId);
      if (!existing.canonicalPeerId && extractRealCanonicalId(discoveredId)) existing.canonicalPeerId = discoveredId;
      if (!existing.hardwareSerial && d.hardwareSerial) existing.hardwareSerial = d.hardwareSerial;
      if (!existing.deviceModel && d.deviceModel) existing.deviceModel = d.deviceModel;
      existing.name = choosePreferredDisplayName(existing.name, d.name, existing.deviceModel || d.deviceModel);
      if (!existing.lanIp && d.ip && d.ip !== '127.0.0.1') existing.lanIp = d.ip;
      if (!existing.lanPort && d.port) existing.lanPort = d.port;
      if (d.online) existing.online = true;
      if (existing.route !== 'usb' && d.online) {
        existing.route = 'lan';
        existing.routeBadge = formatRouteBadge('lan', existing.connected);
      }
    } else {
      const route: SmartRouteKind = d.online ? 'lan' : 'offline';
      nodes.push({
        key: `lan:${discoveredId || d.ip || d.name}`,
        name: d.name || d.ip,
        os: osKind,
        formFactor: classifyDeviceFormFactor(d.deviceModel || d.name, osKind, d.screenWidth, d.screenHeight),
        connected: false,
        online: d.online,
        route,
        routeBadge: formatRouteBadge(route, false),
        rttMs: 0,
        displayIndex: resolveKnownDisplayIndex(undefined, discoveredId),
        canonicalPeerId: extractRealCanonicalId(discoveredId) ? discoveredId : undefined,
        hardwareSerial: d.hardwareSerial,
        deviceModel: d.deviceModel,
        discovered: d,
        lanIp: d.ip && d.ip !== '127.0.0.1' ? d.ip : undefined,
        lanPort: d.port || (osKind === 'windows' ? 19840 : 19841),
      });
    }
  }

  // 3. Attached ADB Android devices (distinguishes physical USB cable vs Wi-Fi ADB ip:5555!)
  for (const adb of input.adbDevices) {
    if (adb.state !== 'device') continue;
    const wifiAdb = Boolean(adb.isWifiAdb || isWifiAdbSerial(adb.serial));
    const hwSerial = normalizeHardwareSerial(adb.hardwareSerial || (wifiAdb ? '' : adb.serial));
    const adbIp = (adb.wifiIp || (wifiAdb ? adb.serial.split(':')[0] : '')).trim();
    const label = adb.model || adb.serial;

    const existing =
      findExisting({
        peerId: adb.duoPeerId,
        hardwareSerial: hwSerial,
        ip: adbIp,
        name: label,
        model: adb.model,
        os: 'android',
      }) ||
      (!wifiAdb
        ? nodes.find(
            (n) =>
              n.os === 'android' &&
              n.peer?.transport === 'usb' &&
              !n.adbSerial &&
              (!hwSerial || !getNodeSerial(n) || getNodeSerial(n) === hwSerial)
          )
        : undefined);

    if (existing) {
      if (hwSerial && !existing.hardwareSerial) existing.hardwareSerial = hwSerial;
      if (adb.duoPeerId && !existing.canonicalPeerId) existing.canonicalPeerId = adb.duoPeerId;
      if (adb.model && !existing.deviceModel) existing.deviceModel = adb.model;
      if (adbIp && !existing.lanIp) existing.lanIp = adbIp;
      existing.online = true;
      // Only a true physical USB cable upgrades route to USB 0ms; ADB over Wi-Fi (ip:5555) stays LAN!
      if (!wifiAdb) {
        existing.adbSerial = adb.serial;
        existing.route = 'usb';
        existing.routeBadge = formatRouteBadge('usb', existing.connected);
      } else if (existing.route === 'offline') {
        existing.route = 'lan';
        existing.routeBadge = formatRouteBadge('lan', existing.connected);
      }
    } else {
      const route: SmartRouteKind = wifiAdb ? 'lan' : 'usb';
      nodes.push({
        key: wifiAdb ? `adb-wifi:${hwSerial || adb.serial}` : `usb:${hwSerial || adb.serial}`,
        name: label,
        os: 'android',
        formFactor: classifyDeviceFormFactor(label, 'android'),
        connected: false,
        online: true,
        route,
        routeBadge: formatRouteBadge(route, false),
        rttMs: 0,
        displayIndex: resolveKnownDisplayIndex(undefined, adb.duoPeerId),
        canonicalPeerId: adb.duoPeerId || undefined,
        hardwareSerial: hwSerial || undefined,
        deviceModel: adb.model || undefined,
        adbSerial: wifiAdb ? undefined : adb.serial,
        lanIp: adbIp || undefined,
        lanPort: wifiAdb ? 19843 : undefined,
      });
    }
  }

  // 4. Account-Synced devices (Gmail / Phone — enables seamless 4G/Internet & cross-network discovery!)
  for (const dev of input.accountDevices) {
    if (dev.isSelf) continue;
    if (selfIdNorm && extractRealCanonicalId(dev.deviceId) === selfIdNorm) continue;
    if (dev.lanIp && selfIpSet.has(dev.lanIp.trim()) && normalizeDeviceMatchKey(dev.deviceName) === selfNameNorm) {
      continue;
    }
    const existing = findExisting({
      peerId: dev.deviceKey,
      deviceId: dev.deviceId,
      hardwareSerial: dev.hardwareSerial,
      ip: dev.lanIp,
      name: dev.deviceName,
      model: dev.deviceModel || dev.deviceName,
      os: dev.os,
    });
    const hasDirectVpn = Boolean((dev.directHosts || []).some((h) => h.kind === 'vpn'));
    const hasInternetChannel = Boolean(dev.irohAddr || dev.tunnelUrl || (dev.deviceId && dev.internetPassword));

    if (existing) {
      existing.accountDevice = dev;
      if (!existing.displayIndex) existing.displayIndex = resolveKnownDisplayIndex(undefined, dev.deviceKey, dev.deviceId);
      if (!existing.canonicalPeerId && extractRealCanonicalId(dev.deviceKey)) existing.canonicalPeerId = dev.deviceKey;
      if (!existing.hardwareSerial && dev.hardwareSerial) existing.hardwareSerial = dev.hardwareSerial;
      if (!existing.deviceModel && dev.deviceModel) existing.deviceModel = dev.deviceModel;
      existing.name = choosePreferredDisplayName(
        existing.name,
        dev.deviceName,
        existing.deviceModel || dev.deviceModel
      );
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
        formFactor: classifyDeviceFormFactor(dev.deviceModel || dev.deviceName, dev.os, dev.screenWidth, dev.screenHeight),
        connected: false,
        online: dev.online,
        route,
        routeBadge: formatRouteBadge(route, false),
        rttMs: 0,
        displayIndex: resolveKnownDisplayIndex(undefined, dev.deviceKey, dev.deviceId),
        canonicalPeerId: extractRealCanonicalId(dev.deviceKey) ? dev.deviceKey : undefined,
        hardwareSerial: dev.hardwareSerial,
        deviceModel: dev.deviceModel,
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

  const sorted = nodes.sort((a, b) => {
    if (a.connected !== b.connected) return a.connected ? -1 : 1;
    if (a.online !== b.online) return a.online ? -1 : 1;
    if (routeRank[a.route] !== routeRank[b.route]) return routeRank[a.route] - routeRank[b.route];
    return a.name.localeCompare(b.name);
  });

  // Assign deterministic non-colliding display slot numbers (#2, #3, ...) for any unassigned devices
  const usedSlots = new Set<number>([1]);
  for (const n of sorted) {
    if (n.displayIndex >= 2 && !usedSlots.has(n.displayIndex)) {
      usedSlots.add(n.displayIndex);
    } else if (n.displayIndex >= 2) {
      n.displayIndex = 0;
    }
  }
  let nextSlot = 2;
  for (const n of sorted) {
    if (n.displayIndex < 2) {
      while (usedSlots.has(nextSlot)) nextSlot++;
      n.displayIndex = nextSlot;
      usedSlots.add(nextSlot);
    }
  }

  return sorted;
}
