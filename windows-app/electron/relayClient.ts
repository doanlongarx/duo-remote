import http from 'http';
import os from 'os';
import { WebSocket } from 'ws';
import { DuoHubServer, HUB_PORT } from './hubServer';
import { getScreenBounds } from './win32Input';

export interface RelayStatus {
  configuredUrl: string;
  connected: boolean;
  deviceId: string;
  peerOnlineViaRelay: boolean;
  lastError?: string;
}

/**
 * Maintains outbound WSS connections from Windows DUO to a Global DUO Cloud Relay
 * so Android devices anywhere in the world can remote control, transfer files,
 * and stream music through NAT/firewalls using the 9-digit Global Device ID.
 */
export class DuoRelayClient {
  private hub: DuoHubServer;
  private relayUrl = '';
  private deviceId = '';
  private token = '';
  private running = false;

  private wsControl: WebSocket | null = null;
  private wsVideo: WebSocket | null = null;
  private wsAudio: WebSocket | null = null;
  private wsHttp: WebSocket | null = null;

  private reconnectTimer: NodeJS.Timeout | null = null;
  private keepaliveTimer: NodeJS.Timeout | null = null;
  private connected = false;
  private peerOnline = false;
  private lastError: string | undefined;
  private onStatusChange?: (status: RelayStatus) => void;

  private activeProxyReqs = new Map<string, http.ClientRequest>();

  constructor(hub: DuoHubServer, onStatusChange?: (status: RelayStatus) => void) {
    this.hub = hub;
    this.onStatusChange = onStatusChange;
  }

  public getStatus(): RelayStatus {
    return {
      configuredUrl: this.relayUrl,
      connected: this.connected,
      deviceId: this.deviceId,
      peerOnlineViaRelay: this.peerOnline,
      lastError: this.lastError,
    };
  }

  public start(relayUrl: string, deviceId: string, token = ''): void {
    this.stop();
    const trimmed = relayUrl.trim().replace(/\/+$/, '');
    this.relayUrl = trimmed;
    this.deviceId = deviceId;
    this.token = token;
    this.lastError = undefined;
    if (!trimmed) {
      this.emitStatus();
      return;
    }
    this.running = true;
    this.connectNow();
  }

  public stop(): void {
    this.running = false;
    this.connected = false;
    this.peerOnline = false;
    if (this.reconnectTimer) {
      clearTimeout(this.reconnectTimer);
      this.reconnectTimer = null;
    }
    if (this.keepaliveTimer) {
      clearInterval(this.keepaliveTimer);
      this.keepaliveTimer = null;
    }
    for (const req of this.activeProxyReqs.values()) {
      try { req.destroy(); } catch { /* ignore */ }
    }
    this.activeProxyReqs.clear();
    [this.wsControl, this.wsVideo, this.wsAudio, this.wsHttp].forEach((ws) => {
      try { ws?.close(); } catch { /* ignore */ }
    });
    this.wsControl = null;
    this.wsVideo = null;
    this.wsAudio = null;
    this.wsHttp = null;
    this.hub.detachRelayUplink();
    this.emitStatus();
  }

  private toWsBase(httpUrl: string): string {
    if (httpUrl.startsWith('https://')) return 'wss://' + httpUrl.slice('https://'.length);
    if (httpUrl.startsWith('http://')) return 'ws://' + httpUrl.slice('http://'.length);
    if (httpUrl.startsWith('wss://') || httpUrl.startsWith('ws://')) return httpUrl;
    return `wss://${httpUrl}`;
  }

  private connectNow(): void {
    if (!this.running || !this.relayUrl) return;

    const wsBase = this.toWsBase(this.relayUrl);
    const room = this.deviceId.replace(/[^0-9A-Za-z]/g, '');
    const qs = `room=${encodeURIComponent(room)}&role=host&token=${encodeURIComponent(this.token)}`;

    try {
      const cws = new WebSocket(`${wsBase}/relay/control?${qs}`, { perMessageDeflate: false });
      const vws = new WebSocket(`${wsBase}/relay/video?${qs}`, { perMessageDeflate: false });
      const aws = new WebSocket(`${wsBase}/relay/audio?${qs}`, { perMessageDeflate: false });
      const hws = new WebSocket(`${wsBase}/relay/http?${qs}`, { perMessageDeflate: false });

      this.wsControl = cws;
      this.wsVideo = vws;
      this.wsAudio = aws;
      this.wsHttp = hws;

      cws.on('open', () => {
        this.connected = true;
        this.lastError = undefined;
        const bounds = getScreenBounds();
        cws.send(
          JSON.stringify({
            type: 'relay_host_meta',
            deviceName: os.hostname(),
            screenWidth: bounds.width,
            screenHeight: bounds.height,
          })
        );
        this.hub.attachRelayUplink(cws, vws, aws, this.relayUrl, room);
        this.emitStatus();

        if (this.keepaliveTimer) clearInterval(this.keepaliveTimer);
        this.keepaliveTimer = setInterval(() => {
          if (cws.readyState === WebSocket.OPEN) {
            cws.send(JSON.stringify({ type: 'relay_keepalive', t: Date.now() }));
          }
        }, 20000);
      });

      cws.on('message', (data) => {
        try {
          const msg = JSON.parse(data.toString());
          if (msg.type === 'relay_peer_joined') {
            this.peerOnline = true;
            this.emitStatus();
          } else if (msg.type === 'relay_peer_left') {
            this.peerOnline = false;
            this.emitStatus();
          }
        } catch {
          // handled by hubServer relay bridge
        }
      });

      cws.on('error', (err) => {
        this.lastError = err.message;
        this.emitStatus();
      });

      cws.on('close', () => {
        this.connected = false;
        this.peerOnline = false;
        this.hub.detachRelayUplink();
        this.emitStatus();
        if (this.running) {
          this.reconnectTimer = setTimeout(() => this.connectNow(), 4000);
        }
      });

      // Handle global HTTP proxy requests (File Transfer & Music Streaming anywhere in the world!)
      hws.on('message', (data, isBinary) => {
        if (isBinary) {
          const buf = Buffer.isBuffer(data) ? data : Buffer.from(data as ArrayBuffer);
          if (buf.length < 17) return;
          const reqId = buf.subarray(1, 17).toString('ascii');
          const localReq = this.activeProxyReqs.get(reqId);
          localReq?.write(buf.subarray(17));
          return;
        }
        try {
          const msg = JSON.parse(data.toString());
          if (msg.type === 'http_req_start') {
            const reqId = String(msg.reqId);
            const localReq = http.request(
              {
                hostname: '127.0.0.1',
                port: HUB_PORT,
                path: String(msg.path || '/'),
                method: String(msg.method || 'GET'),
                headers: (msg.headers as Record<string, string>) || {},
              },
              (localRes) => {
                if (hws.readyState === WebSocket.OPEN) {
                  hws.send(
                    JSON.stringify({
                      type: 'http_res_head',
                      reqId,
                      statusCode: localRes.statusCode || 200,
                      headers: localRes.headers,
                    })
                  );
                }
                localRes.on('data', (chunk: Buffer) => {
                  if (hws.readyState === WebSocket.OPEN) {
                    const frame = Buffer.concat([Buffer.from([0x02]), Buffer.from(reqId, 'ascii'), chunk]);
                    hws.send(frame, { binary: true });
                  }
                });
                localRes.on('end', () => {
                  this.activeProxyReqs.delete(reqId);
                  if (hws.readyState === WebSocket.OPEN) {
                    hws.send(JSON.stringify({ type: 'http_res_end', reqId }));
                  }
                });
              }
            );
            localReq.on('error', (err) => {
              this.activeProxyReqs.delete(reqId);
              if (hws.readyState === WebSocket.OPEN) {
                hws.send(JSON.stringify({ type: 'http_res_error', reqId, error: err.message }));
              }
            });
            this.activeProxyReqs.set(reqId, localReq);
          } else if (msg.type === 'http_req_end') {
            this.activeProxyReqs.get(String(msg.reqId))?.end();
          } else if (msg.type === 'http_req_abort') {
            const r = this.activeProxyReqs.get(String(msg.reqId));
            this.activeProxyReqs.delete(String(msg.reqId));
            r?.destroy();
          }
        } catch {
          // ignore
        }
      });
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : String(err);
      this.emitStatus();
      if (this.running) {
        this.reconnectTimer = setTimeout(() => this.connectNow(), 5000);
      }
    }
  }

  private emitStatus(): void {
    this.onStatusChange?.(this.getStatus());
  }
}
