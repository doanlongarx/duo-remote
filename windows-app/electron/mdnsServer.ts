import dgram from 'dgram';
import os from 'os';
import { duoLogger } from './duoLogger';

const MDNS_ADDR = '224.0.0.251';
const MDNS_PORT = 5353;

function getIpv4Interfaces(): Array<{ name: string; ip: string; mask: string }> {
  const out: Array<{ name: string; ip: string; mask: string }> = [];
  const ifaces = os.networkInterfaces();
  for (const [name, entries] of Object.entries(ifaces)) {
    if (!entries) continue;
    const low = name.toLowerCase();
    if (low.includes('loopback') || low.includes('wsl')) continue;
    for (const e of entries) {
      if (e.family !== 'IPv4' || e.internal || e.address.startsWith('169.254.')) continue;
      out.push({ name, ip: e.address, mask: e.netmask || '255.255.255.0' });
    }
  }
  return out;
}

function sameSubnet(a: string, b: string): boolean {
  const pa = a.split('.');
  const pb = b.split('.');
  return pa.length === 4 && pb.length === 4 && pa[0] === pb[0] && pa[1] === pb[1] && pa[2] === pb[2];
}

function encodeDnsName(name: string): Buffer {
  const parts = name
    .replace(/\.+$/, '')
    .split('.')
    .filter(Boolean);
  const chunks: Buffer[] = [];
  for (const part of parts) {
    const b = Buffer.from(part.slice(0, 63), 'utf8');
    chunks.push(Buffer.from([b.length]), b);
  }
  chunks.push(Buffer.from([0]));
  return Buffer.concat(chunks);
}

function decodeDnsName(buf: Buffer, offset: number): { name: string; nextOffset: number } | null {
  const labels: string[] = [];
  let pos = offset;
  let jumped = false;
  let endOffset = offset;
  let guard = 0;

  while (pos < buf.length && guard++ < 64) {
    const len = buf[pos];
    if (len === 0) {
      if (!jumped) endOffset = pos + 1;
      return { name: labels.join('.').toLowerCase(), nextOffset: endOffset };
    }
    if ((len & 0xc0) === 0xc0) {
      if (pos + 1 >= buf.length) return null;
      const ptr = ((len & 0x3f) << 8) | buf[pos + 1];
      if (!jumped) endOffset = pos + 2;
      pos = ptr;
      jumped = true;
      continue;
    }
    if (pos + 1 + len > buf.length) return null;
    labels.push(buf.subarray(pos + 1, pos + 1 + len).toString('utf8'));
    pos += 1 + len;
    if (!jumped) endOffset = pos;
  }
  return null;
}

function ipToBuffer(ip: string): Buffer {
  const parts = ip.split('.').map((n) => Math.max(0, Math.min(255, Number(n) || 0)));
  if (parts.length !== 4) return Buffer.from([127, 0, 0, 1]);
  return Buffer.from(parts);
}

export function sanitizeMdnsLabel(raw: string): string {
  const clean = raw
    .toLowerCase()
    .replace(/[^a-z0-9-]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return clean || 'duo-pc';
}

/**
 * Built-in Zero-Config RFC 6762 mDNS (Bonjour) Responder for iOS Safari / macOS / Linux.
 * Resolves `duo.local` and `<hostname>.local` automatically without remembering LAN IPs.
 */
export class DuoMdnsServer {
  private socket: dgram.Socket | null = null;
  private announceTimer: NodeJS.Timeout | null = null;
  private hostAlias: string;
  private httpPort: number;

  constructor(httpPort = 19840) {
    this.httpPort = httpPort;
    this.hostAlias = `${sanitizeMdnsLabel(os.hostname())}.local`;
  }

  public getHostnames(): string[] {
    const names = ['duo.local'];
    if (this.hostAlias !== 'duo.local') names.push(this.hostAlias);
    return names;
  }

  public start(): void {
    if (this.socket) return;
    try {
      const sock = dgram.createSocket({ type: 'udp4', reuseAddr: true });
      this.socket = sock;
      sock.on('error', (err) => {
        duoLogger.warn('network', `mDNS responder notice: ${err.message}`);
      });
      sock.on('message', (msg, rinfo) => {
        this.handlePacket(msg, rinfo.address, rinfo.port);
      });
      sock.bind(MDNS_PORT, '0.0.0.0', () => {
        try {
          sock.setMulticastTTL(255);
          sock.setMulticastLoopback(true);
        } catch {
          // ignore
        }
        const ifaces = getIpv4Interfaces();
        for (const iface of ifaces) {
          try {
            sock.addMembership(MDNS_ADDR, iface.ip);
          } catch {
            // ignore duplicate/virtual interface membership errors
          }
        }
        this.announceAll();
        this.announceTimer = setInterval(() => this.announceAll(), 45000);
        duoLogger.info('network', `mDNS Bonjour active: ${this.getHostnames().join(', ')}`, {
          port: this.httpPort,
        });
      });
    } catch (err) {
      duoLogger.warn('network', `Unable to start mDNS responder: ${err instanceof Error ? err.message : String(err)}`);
    }
  }

  public stop(): void {
    if (this.announceTimer) {
      clearInterval(this.announceTimer);
      this.announceTimer = null;
    }
    try {
      this.socket?.close();
    } catch {
      // ignore
    }
    this.socket = null;
  }

  public announceAll(): void {
    const ifaces = getIpv4Interfaces();
    if (!this.socket || ifaces.length === 0) return;
    for (const hostName of this.getHostnames()) {
      const primary = ifaces.find((i) => i.ip.startsWith('192.168.137.')) || ifaces[0];
      if (!primary) continue;
      const pkt = this.buildARecordPacket(hostName, primary.ip);
      try {
        this.socket.send(pkt, MDNS_PORT, MDNS_ADDR);
      } catch {
        // ignore
      }
    }
  }

  private pickIpForPeer(peerIp: string): string {
    const ifaces = getIpv4Interfaces();
    const matched = ifaces.find((i) => sameSubnet(i.ip, peerIp));
    if (matched) return matched.ip;
    const wifi = ifaces.find((i) => !i.ip.startsWith('192.168.137.')) || ifaces[0];
    return wifi?.ip || '127.0.0.1';
  }

  private handlePacket(buf: Buffer, senderIp: string, senderPort: number): void {
    if (buf.length < 12) return;
    const txId = buf.readUInt16BE(0);
    const flags = buf.readUInt16BE(2);
    const isQuery = (flags & 0x8000) === 0;
    if (!isQuery) return;
    const qdCount = buf.readUInt16BE(4);
    let offset = 12;

    const validTargets = new Set(this.getHostnames());
    for (let i = 0; i < qdCount && offset < buf.length; i++) {
      const parsed = decodeDnsName(buf, offset);
      if (!parsed || parsed.nextOffset + 4 > buf.length) return;
      const qtype = buf.readUInt16BE(parsed.nextOffset);
      const qclass = buf.readUInt16BE(parsed.nextOffset + 2);
      const unicastPreferred = (qclass & 0x8000) !== 0 || senderPort !== MDNS_PORT;
      offset = parsed.nextOffset + 4;

      if (validTargets.has(parsed.name) && (qtype === 1 || qtype === 255)) {
        const ip = this.pickIpForPeer(senderIp);
        const reply = this.buildARecordPacket(parsed.name, ip, senderPort !== MDNS_PORT ? txId : 0);
        if (this.socket) {
          try {
            if (unicastPreferred && senderIp) {
              this.socket.send(reply, senderPort, senderIp);
            }
            this.socket.send(this.buildARecordPacket(parsed.name, ip, 0), MDNS_PORT, MDNS_ADDR);
          } catch {
            // ignore
          }
        }
      } else if (parsed.name === '_http._tcp.local' && (qtype === 12 || qtype === 255)) {
        const ip = this.pickIpForPeer(senderIp);
        const pkt = this.buildServicePtrPacket(ip);
        if (this.socket) {
          try {
            if (senderPort !== MDNS_PORT && senderIp) {
              this.socket.send(pkt, senderPort, senderIp);
            }
            this.socket.send(pkt, MDNS_PORT, MDNS_ADDR);
          } catch {
            // ignore
          }
        }
      }
    }
  }

  private buildARecordPacket(fqdn: string, ip: string, txId = 0): Buffer {
    const header = Buffer.alloc(12);
    header.writeUInt16BE(txId, 0);
    header.writeUInt16BE(0x8400, 2); // Standard Response, Authoritative
    header.writeUInt16BE(1, 6); // ANCOUNT = 1

    const nameBuf = encodeDnsName(fqdn);
    const meta = Buffer.alloc(10);
    meta.writeUInt16BE(1, 0); // TYPE A
    meta.writeUInt16BE(0x8001, 2); // CLASS IN + Cache-Flush
    meta.writeUInt32BE(120, 4); // TTL 120s
    meta.writeUInt16BE(4, 8); // RDLENGTH = 4
    const rdata = ipToBuffer(ip);
    return Buffer.concat([header, nameBuf, meta, rdata]);
  }

  private buildServicePtrPacket(ip: string): Buffer {
    const instanceName = `DUO Remote Web._http._tcp.local`;
    const serviceName = `_http._tcp.local`;
    const targetName = 'duo.local';

    const header = Buffer.alloc(12);
    header.writeUInt16BE(0x8400, 2);
    header.writeUInt16BE(3, 6); // PTR + SRV + A

    const instEnc = encodeDnsName(instanceName);
    const srvNameEnc = encodeDnsName(serviceName);
    const targetEnc = encodeDnsName(targetName);

    // 1. PTR record
    const ptrMeta = Buffer.alloc(10);
    ptrMeta.writeUInt16BE(12, 0); // PTR
    ptrMeta.writeUInt16BE(1, 2);
    ptrMeta.writeUInt32BE(120, 4);
    ptrMeta.writeUInt16BE(instEnc.length, 8);

    // 2. SRV record
    const srvBody = Buffer.alloc(6 + targetEnc.length);
    srvBody.writeUInt16BE(0, 0);
    srvBody.writeUInt16BE(0, 2);
    srvBody.writeUInt16BE(this.httpPort, 4);
    targetEnc.copy(srvBody, 6);
    const srvMeta = Buffer.alloc(10);
    srvMeta.writeUInt16BE(33, 0); // SRV
    srvMeta.writeUInt16BE(0x8001, 2);
    srvMeta.writeUInt32BE(120, 4);
    srvMeta.writeUInt16BE(srvBody.length, 8);

    // 3. A record
    const aMeta = Buffer.alloc(10);
    aMeta.writeUInt16BE(1, 0);
    aMeta.writeUInt16BE(0x8001, 2);
    aMeta.writeUInt32BE(120, 4);
    aMeta.writeUInt16BE(4, 8);

    return Buffer.concat([
      header,
      srvNameEnc,
      ptrMeta,
      instEnc,
      instEnc,
      srvMeta,
      srvBody,
      targetEnc,
      aMeta,
      ipToBuffer(ip),
    ]);
  }
}
