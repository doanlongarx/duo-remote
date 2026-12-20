import http from 'http';
import net from 'net';
import os from 'os';

export const MESH_PROXY_PORT = 19845;
export const ANDROID_MESH_PROXY_PORT = 19843;

export interface MeshNodeInfo {
  nodeId: string;
  name: string;
  os: 'windows' | 'android';
  ip: string;
  proxyPort: number;
  transport: 'local' | 'lan' | 'usb' | 'p2p' | 'cloud';
  interfaces: string[];
  estimatedMbps: number;
  rttMs: number;
  role: 'primary' | 'helper';
  sharingEnabled: boolean;
  bytesAssisted: number;
  activeStreams: number;
}

export type MeshMode = 'bond_to_host' | 'off' | 'balanced' | 'auto';

export interface MeshSnapshot {
  enabled: boolean;
  mode: MeshMode;
  proxyHost: string;
  proxyPort: number;
  primaryNodeId: string;
  totalCombinedMbps: number;
  activeHelperCount: number;
  totalBytesRouted: number;
  bytesViaHelpers: number;
  nodes: MeshNodeInfo[];
}

function detectWindowsInterfaces(): { names: string[]; estimatedMbps: number } {
  const names: string[] = [];
  let estMbps = 0;
  const ifaces = os.networkInterfaces();
  for (const [name, entries] of Object.entries(ifaces)) {
    if (!entries) continue;
    const low = name.toLowerCase();
    if (low.includes('loopback') || low.includes('vethernet') || low.includes('wsl') || low.includes('virtual')) continue;
    const isUsbLink = low.includes('rndis') || low.includes('usb') || low.includes('p2p');
    const hasIpv4 = entries.some(
      (e) => e.family === 'IPv4' && !e.internal && (isUsbLink || !e.address.startsWith('169.254.'))
    );
    if (!hasIpv4) continue;
    names.push(name);
    if (low.includes('ethernet')) estMbps += 1000;
    else if (low.includes('wi-fi') || low.includes('wlan')) estMbps += 866;
    else if (low.includes('rndis') || low.includes('usb')) estMbps += 480;
    else estMbps += 300;
  }
  return { names: names.length ? names : ['Local NIC'], estimatedMbps: Math.max(100, estMbps) };
}

/**
 * Multi-Path Bonded Network Sharing & Hardware Aggregation Mesh.
 * - Aggregates all available hardware network links across connected local/USB/Wi-Fi-Direct devices
 *   (Monitor #2, #3, ..., #N) to accelerate and back up the Primary working device.
 * - Also allows weaker devices to borrow internet from stronger devices over the Mesh Proxy (:19845).
 * - Automatically excludes online Cloud-Relay peers (active only on direct/local connections).
 */
export class DuoNetMesh {
  private server: http.Server | null = null;
  private enabled = true;
  private mode: MeshMode = 'bond_to_host';
  private primaryNodeId = 'windows-host';
  private nodes = new Map<string, MeshNodeInfo>();
  private totalBytesRouted = 0;
  private bytesViaHelpers = 0;
  private rrWeightCursor = 0;
  private onChange?: (snap: MeshSnapshot) => void;
  private readonly listenPort: number;

  constructor(onChange?: (snap: MeshSnapshot) => void, listenPort = MESH_PROXY_PORT) {
    this.onChange = onChange;
    this.listenPort = listenPort;
    this.refreshWindowsNode();
  }

  public getProxyPort(): number {
    return this.listenPort;
  }

  public start(): Promise<void> {
    if (this.server) return Promise.resolve();
    return new Promise((resolve) => {
      const srv = http.createServer((req, res) => this.handleHttpForward(req, res));
      srv.on('connect', (req, clientSocket, head) => this.handleHttpsConnect(req, clientSocket as net.Socket, head));
      srv.on('error', () => {
        // non-fatal if port busy
        resolve();
      });
      srv.listen(this.listenPort, '0.0.0.0', () => {
        this.server = srv;
        resolve();
      });
    });
  }

  public stop(): void {
    try {
      this.server?.closeAllConnections?.();
      this.server?.close();
    } catch {
      // ignore
    }
    this.server = null;
  }

  /**
   * Gracefully stops the legacy :19845 mesh proxy and resolves ONLY after the OS
   * socket handle is fully closed and port :19845 is released.
   */
  public stopAsync(): Promise<void> {
    const srv = this.server;
    this.server = null;
    if (!srv) return Promise.resolve();
    return new Promise((resolve) => {
      try {
        srv.closeAllConnections?.();
        srv.close(() => resolve());
      } catch {
        resolve();
      }
    });
  }

  public isListening(): boolean {
    return Boolean(this.server && this.server.listening);
  }

  public setEnabled(enabled: boolean): MeshSnapshot {
    this.enabled = enabled;
    this.mode = enabled ? (this.mode === 'off' ? 'bond_to_host' : this.mode) : 'off';
    const snap = this.getSnapshot();
    this.onChange?.(snap);
    return snap;
  }

  public setMode(mode: MeshMode): MeshSnapshot {
    this.mode = mode;
    this.enabled = mode !== 'off';
    const snap = this.getSnapshot();
    this.onChange?.(snap);
    return snap;
  }

  public setPrimaryNode(nodeId: string): MeshSnapshot {
    if (this.nodes.has(nodeId)) {
      this.primaryNodeId = nodeId;
      for (const [id, node] of this.nodes.entries()) {
        node.role = id === nodeId ? 'primary' : 'helper';
      }
      this.onChange?.(this.getSnapshot());
    }
    return this.getSnapshot();
  }

  public refreshWindowsNode(primaryIp = '127.0.0.1'): void {
    const det = detectWindowsInterfaces();
    const existing = this.nodes.get('windows-host');
    this.nodes.set('windows-host', {
      nodeId: 'windows-host',
      name: os.hostname(),
      os: 'windows',
      ip: primaryIp,
      proxyPort: MESH_PROXY_PORT,
      transport: 'local',
      interfaces: det.names,
      estimatedMbps: det.estimatedMbps,
      rttMs: 1,
      role: this.primaryNodeId === 'windows-host' ? 'primary' : 'helper',
      sharingEnabled: true,
      bytesAssisted: existing?.bytesAssisted || 0,
      activeStreams: existing?.activeStreams || 0,
    });
  }

  public upsertPeerNode(info: {
    peerId: string;
    name: string;
    ip: string;
    transport: 'usb' | 'lan' | 'p2p' | 'cloud';
    proxyPort?: number;
    interfaces?: string[];
    estimatedMbps?: number;
    rttMs?: number;
    sharingEnabled?: boolean;
  }): void {
    // Strictly disable network sharing on online Cloud-Auth WAN connections per spec!
    const eligible = info.transport !== 'cloud';
    const existing = this.nodes.get(info.peerId);
    this.nodes.set(info.peerId, {
      nodeId: info.peerId,
      name: info.name,
      os: 'android',
      ip: info.transport === 'usb' ? '127.0.0.1' : info.ip,
      proxyPort: info.proxyPort || ANDROID_MESH_PROXY_PORT,
      transport: info.transport,
      interfaces: info.interfaces?.length ? info.interfaces : ['Wi-Fi / 5G'],
      estimatedMbps: Math.max(10, Math.round(info.estimatedMbps || 300)),
      rttMs: info.rttMs ?? existing?.rttMs ?? 5,
      role: this.primaryNodeId === info.peerId ? 'primary' : 'helper',
      sharingEnabled: eligible && (info.sharingEnabled ?? true),
      bytesAssisted: existing?.bytesAssisted || 0,
      activeStreams: existing?.activeStreams || 0,
    });
    this.onChange?.(this.getSnapshot());
  }

  public removePeerNode(peerId: string): void {
    this.nodes.delete(peerId);
    if (this.primaryNodeId === peerId) {
      this.primaryNodeId = 'windows-host';
      const win = this.nodes.get('windows-host');
      if (win) win.role = 'primary';
    }
    this.onChange?.(this.getSnapshot());
  }

  public getSnapshot(): MeshSnapshot {
    const all = Array.from(this.nodes.values());
    const eligible = all.filter((n) => n.sharingEnabled && n.transport !== 'cloud');
    const helpers = eligible.filter((n) => n.nodeId !== this.primaryNodeId);
    const totalCombinedMbps = eligible.reduce((sum, n) => sum + n.estimatedMbps, 0);
    return {
      enabled: this.enabled,
      mode: this.mode,
      proxyHost: this.nodes.get('windows-host')?.ip || '127.0.0.1',
      proxyPort: MESH_PROXY_PORT,
      primaryNodeId: this.primaryNodeId,
      totalCombinedMbps,
      activeHelperCount: helpers.length,
      totalBytesRouted: this.totalBytesRouted,
      bytesViaHelpers: this.bytesViaHelpers,
      nodes: all,
    };
  }

  /**
   * Weighted Multi-Path uplink selector:
   * - Pools Windows direct NIC + all connected Helper Android devices (Monitor #2, #3, ..., #N)
   *   proportionally to their measured hardware link bandwidth.
   * - Never loops a request back to the originating `clientIp` (so a weaker Android device
   *   pointing to Windows :19845 gets accelerated by Windows + ALL OTHER devices!).
   */
  private pickUplink(clientIp?: string): { kind: 'direct' } | { kind: 'helper'; node: MeshNodeInfo } {
    if (!this.enabled || this.mode === 'off') return { kind: 'direct' };
    const cleanClientIp = clientIp?.startsWith('::ffff:') ? clientIp.slice(7) : clientIp;
    const winNode = this.nodes.get('windows-host');
    // ALL transports including USB & Type-C (`transport === 'usb'`), LAN, and P2P participate in bonding!
    const helpers = Array.from(this.nodes.values()).filter(
      (n) =>
        n.nodeId !== 'windows-host' &&
        n.sharingEnabled &&
        n.transport !== 'cloud' &&
        n.ip &&
        n.ip !== 'global-relay' &&
        (n.transport === 'usb' || n.ip !== cleanClientIp) &&
        n.proxyPort > 0
    );
    if (helpers.length === 0) return { kind: 'direct' };

    if (this.mode === 'balanced') {
      // Equal load-balancing across ALL connected devices (1 slot each!)
      const equalPool: Array<{ kind: 'direct' } | { kind: 'helper'; node: MeshNodeInfo }> = [
        { kind: 'direct' },
        ...helpers.map((node) => ({ kind: 'helper' as const, node })),
      ];
      const picked = equalPool[this.rrWeightCursor % equalPool.length];
      this.rrWeightCursor = (this.rrWeightCursor + 1) % 100000;
      return picked;
    }

    if (this.mode === 'auto') {
      // Demand-aware optimization: score each node by available bandwidth / (1 + activeStreams * 0.6)
      let bestScore = (winNode?.estimatedMbps || 500) / (1 + (winNode?.activeStreams || 0) * 0.6);
      let bestPick: { kind: 'direct' } | { kind: 'helper'; node: MeshNodeInfo } = { kind: 'direct' };
      for (const h of helpers) {
        const s = h.estimatedMbps / (1 + h.activeStreams * 0.6);
        if (s > bestScore) {
          bestScore = s;
          bestPick = { kind: 'helper', node: h };
        }
      }
      return bestPick;
    }

    // Default `bond_to_host`: Weighted pool combining Windows + all USB/Type-C/LAN/P2P helpers toward Host
    const pool: Array<{ kind: 'direct' } | { kind: 'helper'; node: MeshNodeInfo }> = [];
    const winWeight = Math.max(1, Math.min(4, Math.round((winNode?.estimatedMbps || 500) / 250)));
    for (let i = 0; i < winWeight; i++) pool.push({ kind: 'direct' });
    for (const h of helpers) {
      const w = Math.max(1, Math.min(4, Math.round(h.estimatedMbps / 200)));
      for (let i = 0; i < w; i++) pool.push({ kind: 'helper', node: h });
    }

    const picked = pool[this.rrWeightCursor % pool.length];
    this.rrWeightCursor = (this.rrWeightCursor + 1) % 100000;
    return picked;
  }

  private handleHttpsConnect(req: http.IncomingMessage, clientSocket: net.Socket, head: Buffer): void {
    const target = req.url || '';
    const [host, portStr] = target.split(':');
    const port = Number(portStr || 443);
    if (!host || !port) {
      clientSocket.destroy();
      return;
    }

    const connectDirect = () => {
      const upstream = net.connect(port, host, () => {
        upstream.setNoDelay(true);
        upstream.setTimeout(60_000);
        clientSocket.setNoDelay(true);
        clientSocket.setTimeout(60_000);
        clientSocket.write('HTTP/1.1 200 Connection Established\r\nProxy-Agent: DUO-Mesh\r\n\r\n');
        if (head.length > 0) upstream.write(head);
        upstream.on('data', (c) => {
          this.totalBytesRouted += c.length;
        });
        clientSocket.on('data', (c) => {
          this.totalBytesRouted += c.length;
        });
        upstream.pipe(clientSocket);
        clientSocket.pipe(upstream);
      });
      upstream.on('timeout', () => upstream.destroy());
      upstream.on('error', () => clientSocket.destroy());
      clientSocket.on('error', () => upstream.destroy());
      clientSocket.on('timeout', () => {
        clientSocket.destroy();
        upstream.destroy();
      });
    };

    const uplink = this.pickUplink(req.socket.remoteAddress);
    if (uplink.kind === 'direct') {
      connectDirect();
      return;
    }

    // Route through Helper Device's high-speed 5G / Wi-Fi Mesh Proxy (:19843) with automatic failover to Direct!
    const helper = uplink.node;
    const proxySock = net.connect({ host: helper.ip, port: helper.proxyPort, timeout: 2500 }, () => {
      proxySock.setNoDelay(true);
      helper.activeStreams++;
      proxySock.write(`CONNECT ${host}:${port} HTTP/1.1\r\nHost: ${host}:${port}\r\n\r\n`);
    });

    let established = false;
    let headerBuf = Buffer.alloc(0);

    proxySock.on('data', (chunk: Buffer) => {
      if (!established) {
        headerBuf = Buffer.concat([headerBuf, chunk]);
        const sep = headerBuf.indexOf('\r\n\r\n');
        if (sep >= 0) {
          const headLine = headerBuf.subarray(0, sep).toString('ascii');
          if (headLine.includes('200')) {
            established = true;
            clientSocket.write('HTTP/1.1 200 Connection Established\r\nProxy-Agent: DUO-Mesh-Bonded\r\n\r\n');
            const rest = headerBuf.subarray(sep + 4);
            if (rest.length > 0) clientSocket.write(rest);
            if (head.length > 0) proxySock.write(head);
            clientSocket.pipe(proxySock);
          } else {
            proxySock.destroy();
            connectDirect();
          }
        }
        return;
      }
      this.totalBytesRouted += chunk.length;
      this.bytesViaHelpers += chunk.length;
      helper.bytesAssisted += chunk.length;
      clientSocket.write(chunk);
    });

    proxySock.on('error', () => {
      if (!established) connectDirect();
      else clientSocket.destroy();
    });
    proxySock.on('timeout', () => {
      if (!established) {
        proxySock.destroy();
        connectDirect();
      }
    });
    proxySock.on('end', () => {
      if (established) clientSocket.end();
    });
    proxySock.on('close', () => {
      helper.activeStreams = Math.max(0, helper.activeStreams - 1);
      if (established) clientSocket.destroy();
    });
    clientSocket.on('end', () => proxySock.end());
    clientSocket.on('error', () => proxySock.destroy());
  }

  private handleHttpForward(req: http.IncomingMessage, res: http.ServerResponse): void {
    const urlStr = req.url || '';
    if (!urlStr.startsWith('http://')) {
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(this.getSnapshot()));
      return;
    }
    const targetUrl = new URL(urlStr);
    const uplink = this.pickUplink(req.socket.remoteAddress);

    const forwardDirect = () => {
      const pReq = http.request(
        {
          hostname: targetUrl.hostname,
          port: targetUrl.port || 80,
          path: targetUrl.pathname + targetUrl.search,
          method: req.method,
          headers: req.headers,
        },
        (pRes) => {
          res.writeHead(pRes.statusCode || 200, pRes.headers);
          pRes.on('data', (c: Buffer) => {
            this.totalBytesRouted += c.length;
          });
          pRes.pipe(res);
        }
      );
      pReq.on('error', () => {
        if (!res.headersSent) res.writeHead(502);
        res.end('Mesh upstream error');
      });
      req.pipe(pReq);
    };

    if (uplink.kind === 'direct') {
      forwardDirect();
      return;
    }

    const helper = uplink.node;
    const pReq = http.request(
      {
        hostname: helper.ip,
        port: helper.proxyPort,
        path: urlStr,
        method: req.method,
        headers: req.headers,
        timeout: 3000,
      },
      (pRes) => {
        res.writeHead(pRes.statusCode || 200, pRes.headers);
        pRes.on('data', (c: Buffer) => {
          this.totalBytesRouted += c.length;
          this.bytesViaHelpers += c.length;
          helper.bytesAssisted += c.length;
        });
        pRes.pipe(res);
      }
    );
    pReq.on('error', () => forwardDirect());
    pReq.on('timeout', () => {
      pReq.destroy();
      forwardDirect();
    });
    req.pipe(pReq);
  }
}
