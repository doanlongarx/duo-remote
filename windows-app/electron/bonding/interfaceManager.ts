import os from 'os';

export type HostTransportKind = 'wifi' | 'ethernet' | 'usb_tethering' | 'cellular' | 'other';

export interface HostLocalInterface {
  pathId: string;
  name: string;
  ipv4: string;
  cidr: string;
  mac: string;
  transport: HostTransportKind;
  isUp: boolean;
}

export interface HostInterfaceDiff {
  added: HostLocalInterface[];
  removed: HostLocalInterface[];
  current: HostLocalInterface[];
}

function classifyInterfaceName(name: string): { transport: HostTransportKind; isVirtual: boolean } {
  const lower = name.toLowerCase();
  const virtualTokens = [
    'wintun', 'tun', 'tap', 'wg', 'wireguard', 'tailscale', 'zerotier',
    'vethernet', 'hyper-v', 'wsl', 'docker', 'vmware', 'vmnet', 'virtualbox',
    'vbox', 'teredo', 'isatap', 'vpn', 'loopback',
  ];
  if (virtualTokens.some((tok) => lower.includes(tok))) {
    return { transport: 'other', isVirtual: true };
  }
  if (['rndis', 'usb', 'ncm', 'tether', 'apple mobile', 'remote ndis'].some((t) => lower.includes(t))) {
    return { transport: 'usb_tethering', isVirtual: false };
  }
  if (['cellular', 'wwan', 'lte', '5g', 'mobile broadband'].some((t) => lower.includes(t))) {
    return { transport: 'cellular', isVirtual: false };
  }
  if (['wi-fi', 'wifi', 'wlan', 'wireless'].some((t) => lower.includes(t))) {
    return { transport: 'wifi', isVirtual: false };
  }
  if (['ethernet', 'eth', 'lan', 'local area'].some((t) => lower.includes(t))) {
    return { transport: 'ethernet', isVirtual: false };
  }
  return { transport: 'other', isVirtual: false };
}

function transportRank(t: HostTransportKind): number {
  switch (t) {
    case 'wifi': return 1;
    case 'ethernet': return 2;
    case 'usb_tethering': return 3;
    case 'cellular': return 4;
    default: return 5;
  }
}

/**
 * Dynamically discovers physical Windows Host Local Paths (Wi-Fi, LAN, USB Tethering)
 * when plugged/unplugged WITHOUT disrupting any active connection or modifying OS routing.
 */
export class HostInterfaceManager {
  private current = new Map<string, HostLocalInterface>();
  private timer: NodeJS.Timeout | null = null;
  private onChanged?: (diff: HostInterfaceDiff) => void;

  public discoverPhysicalInterfaces(): HostLocalInterface[] {
    const raw = os.networkInterfaces();
    const out: HostLocalInterface[] = [];
    for (const [name, addrs] of Object.entries(raw)) {
      if (!addrs) continue;
      const { transport, isVirtual } = classifyInterfaceName(name);
      if (isVirtual) continue;
      const v4 = addrs.find(
        (a) =>
          (a.family === 'IPv4' || (a.family as unknown as number) === 4) &&
          !a.internal &&
          !a.address.startsWith('169.254.')
      );
      if (!v4) continue;
      out.push({
        pathId: `local:${transport}:${name}`,
        name,
        ipv4: v4.address,
        cidr: v4.cidr || `${v4.address}/24`,
        mac: v4.mac || '',
        transport,
        isUp: true,
      });
    }
    out.sort((a, b) => {
      const r = transportRank(a.transport) - transportRank(b.transport);
      return r !== 0 ? r : a.name.localeCompare(b.name);
    });
    return out;
  }

  public refresh(): HostInterfaceDiff {
    const discovered = this.discoverPhysicalInterfaces();
    const nextMap = new Map<string, HostLocalInterface>();
    for (const item of discovered) nextMap.set(item.pathId, item);

    const added: HostLocalInterface[] = [];
    const removed: HostLocalInterface[] = [];

    for (const [id, item] of nextMap.entries()) {
      const prev = this.current.get(id);
      if (!prev || prev.ipv4 !== item.ipv4) added.push(item);
    }
    for (const [id, prev] of this.current.entries()) {
      if (!nextMap.has(id)) removed.push(prev);
    }
    this.current = nextMap;

    const diff: HostInterfaceDiff = { added, removed, current: discovered };
    if ((added.length > 0 || removed.length > 0) && this.onChanged) {
      this.onChanged(diff);
    }
    return diff;
  }

  public start(intervalMs = 2000, onChanged?: (diff: HostInterfaceDiff) => void): void {
    this.stop();
    this.onChanged = onChanged;
    this.refresh();
    this.timer = setInterval(() => {
      try {
        this.refresh();
      } catch {
        // non-fatal poll failure
      }
    }, Math.max(1000, intervalMs));
  }

  public stop(): void {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  public getSnapshot(): HostLocalInterface[] {
    if (this.current.size === 0) {
      return this.refresh().current;
    }
    return Array.from(this.current.values());
  }
}
