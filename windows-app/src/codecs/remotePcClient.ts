import { MusicTrack, ProjectMode } from '../types';

export interface RemotePcSession {
  connected: boolean;
  connecting: boolean;
  hostIp: string;
  port: number;
  hostName: string;
  hostOs?: 'windows' | 'android';
  isUsb?: boolean;
  isInternet?: boolean;
  baseUrl?: string;
  internetToken?: string;
  screenWidth: number;
  screenHeight: number;
  displaySlot: number;
  projectMode: ProjectMode;
  rttMs: number;
  streamActive: boolean;
  remoteTracks: MusicTrack[];
  lastError?: string;
}

export interface RemoteHostClientCallbacks {
  onStateChange: (session: RemotePcSession | null) => void;
  onVideoBinary: (buf: ArrayBuffer) => void;
  onAudioBinary: (buf: ArrayBuffer) => void;
  onFileOffer: (offer: { id: string; name: string; size: number; downloadUrl: string }) => void;
  onLanguageSync: (lang: string) => void;
  onMusicSyncPlay?: (msg: Record<string, unknown>) => void;
  onMusicControl?: (msg: Record<string, unknown>) => void;
  onControlMessage?: (msg: Record<string, unknown>) => void;
}

/**
 * Ultra-low-latency PC-to-PC Client Engine:
 * Connects THIS Windows PC directly to another Windows PC running DUO Hub (:19840).
 * Supports full Remote Desktop control, Acting as Extended Monitor #2/#3 of the remote PC,
 * Project 4 Modes (PC screen only / Duplicate / Extend / Second screen only),
 * direct File Bridge, Hi-Res Music Sync, Wake-on-LAN, and Fleet Language Sync!
 */
export class RemoteHostClient {
  private controlWs: WebSocket | null = null;
  private videoWs: WebSocket | null = null;
  private audioWs: WebSocket | null = null;
  private pingTimer: number | null = null;
  private retryTimer: number | null = null;
  private session: RemotePcSession | null = null;
  private callbacks: RemoteHostClientCallbacks;

  constructor(callbacks: RemoteHostClientCallbacks) {
    this.callbacks = callbacks;
  }

  public getSession(): RemotePcSession | null {
    return this.session;
  }

  public connect(opts: {
    hostIp: string;
    port?: number;
    baseUrl?: string;
    internetToken?: string;
    hostName?: string;
    hostOs?: 'windows' | 'android';
    selfDeviceId: string;
    selfDeviceName: string;
    selfIp: string;
    autoStartStream?: boolean;
    initialProjectMode?: ProjectMode;
    maxRetries?: number;
  }, attempt = 0): void {
    this.disconnect();
    const rawBaseUrl = (opts.baseUrl || '').trim().replace(/\/+$/, '');
    const isInternet = rawBaseUrl.startsWith('https://') || rawBaseUrl.startsWith('wss://');
    const port = isInternet ? 443 : (opts.port || 19840);
    const isUsb = !isInternet && (opts.hostIp === '127.0.0.1' || opts.hostIp === 'localhost');
    const maxRetries = Math.max(0, Math.min(5, opts.maxRetries ?? 0));
    const peerId = `win-${(opts.selfDeviceId || 'pc').replace(/[^a-zA-Z0-9_-]/g, '')}`;
    const baseWs = rawBaseUrl
      ? rawBaseUrl.replace(/^https:\/\//i, 'wss://').replace(/^http:\/\//i, 'ws://')
      : `ws://${opts.hostIp}:${port}`;
    const tokenQs = opts.internetToken ? `&itoken=${encodeURIComponent(opts.internetToken)}` : '';
    const query = `role=peer&peerId=${encodeURIComponent(peerId)}&os=windows${tokenQs}`;

    this.session = {
      connected: false,
      connecting: true,
      hostIp: isInternet ? rawBaseUrl : opts.hostIp,
      port,
      hostName: opts.hostName || (isInternet ? 'Internet PC' : `Host (${opts.hostIp})`),
      hostOs: opts.hostOs || 'windows',
      isUsb,
      isInternet,
      baseUrl: rawBaseUrl || undefined,
      internetToken: opts.internetToken,
      screenWidth: 1920,
      screenHeight: 1080,
      displaySlot: 2,
      projectMode: opts.initialProjectMode || 'source_only',
      rttMs: 0,
      streamActive: false,
      remoteTracks: [],
    };
    this.emit();

    let opened = false;
    const cws = new WebSocket(`${baseWs}/ws/control?${query}`);
    const vws = new WebSocket(`${baseWs}/ws/video?${query}`);
    const aws = new WebSocket(`${baseWs}/ws/audio?${query}`);
    vws.binaryType = 'arraybuffer';
    aws.binaryType = 'arraybuffer';

    this.controlWs = cws;
    this.videoWs = vws;
    this.audioWs = aws;

    cws.onopen = () => {
      if (!this.session || this.controlWs !== cws) return;
      opened = true;
      this.session = { ...this.session, connected: true, connecting: false, lastError: undefined };
      const sw = Math.round((window.screen.width || 1920) * (window.devicePixelRatio || 1));
      const sh = Math.round((window.screen.height || 1080) * (window.devicePixelRatio || 1));
      this.send({
        type: 'hello',
        peerId,
        deviceName: opts.selfDeviceName || 'Windows PC',
        os: 'windows',
        screenWidth: sw,
        screenHeight: sh,
        port: 19840,
        localIp: opts.selfIp,
        accessibilityEnabled: true,
        version: '6.11.38',
      });

      if (opts.initialProjectMode && opts.initialProjectMode !== 'source_only') {
        setTimeout(() => {
          this.requestProjectMode(opts.initialProjectMode!, 'right');
        }, 180);
      } else if (opts.autoStartStream === true) {
        setTimeout(() => {
          // Over Internet/4G use smooth adaptive 5 Mbps; over LAN/USB use 14 Mbps
          this.requestStreamStart('auto', sw, sh, isInternet ? 45 : 60, isInternet ? 5 : 14);
        }, 180);
      }

      if (this.pingTimer !== null) clearInterval(this.pingTimer);
      this.pingTimer = window.setInterval(() => {
        if (this.controlWs?.readyState === WebSocket.OPEN) {
          this.send({ type: 'ping', t: Date.now() });
        }
      }, 2000);
      this.emit();
    };

    cws.onmessage = (ev) => {
      try {
        const msg = JSON.parse(String(ev.data)) as Record<string, unknown>;
        this.handleControlMessage(msg);
      } catch {
        // ignore
      }
    };

    cws.onerror = () => {
      if (this.session && this.controlWs === cws && (!opened && attempt >= maxRetries)) {
        this.session = { ...this.session, connecting: false, lastError: `Cannot reach ${opts.hostIp}:${port}` };
        this.emit();
      }
    };

    cws.onclose = () => {
      if (this.controlWs === cws) {
        this.cleanupSockets();
        if (!opened && attempt < maxRetries) {
          this.retryTimer = window.setTimeout(() => {
            this.retryTimer = null;
            this.connect(opts, attempt + 1);
          }, 500);
          return;
        }
        this.session = null;
        this.emit();
      }
    };

    vws.onmessage = (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        this.callbacks.onVideoBinary(ev.data);
      }
    };

    aws.onmessage = (ev) => {
      if (ev.data instanceof ArrayBuffer) {
        this.callbacks.onAudioBinary(ev.data);
      }
    };
  }

  private handleControlMessage(msg: Record<string, unknown>): void {
    if (!this.session) return;
    const type = String(msg.type || '');
    switch (type) {
      case 'hello':
        this.session = {
          ...this.session,
          hostName: String(msg.deviceName || this.session.hostName),
          hostOs: msg.os === 'android' ? 'android' : msg.os === 'windows' ? 'windows' : this.session.hostOs,
          screenWidth: Number(msg.screenWidth || this.session.screenWidth),
          screenHeight: Number(msg.screenHeight || this.session.screenHeight),
          displaySlot: Number(msg.displaySlot || this.session.displaySlot),
        };
        this.emit();
        return;

      case 'pong': {
        const sent = Number(msg.t || 0);
        if (sent > 0) {
          this.session = { ...this.session, rttMs: Math.max(1, Math.round(Date.now() - sent)) };
          this.emit();
        }
        return;
      }

      case 'ping':
        this.send({ type: 'pong', t: msg.t });
        return;

      case 'stream_status':
        this.session = {
          ...this.session,
          streamActive: Boolean(msg.active),
          screenWidth: Number(msg.width || this.session.screenWidth),
          screenHeight: Number(msg.height || this.session.screenHeight),
          displaySlot: Number(msg.displaySlot || this.session.displaySlot),
        };
        this.emit();
        return;

      case 'stream_stop':
        this.session = { ...this.session, streamActive: false };
        this.callbacks.onControlMessage?.(msg);
        this.emit();
        return;

      case 'project_mode_state': {
        const mode = String(msg.mode || 'duplicate') as ProjectMode;
        const slot = Number(msg.displaySlot || this.session.displaySlot);
        this.session = { ...this.session, projectMode: mode, displaySlot: slot };
        this.emit();
        return;
      }

      case 'identify_display': {
        const idx = Number(msg.displayIndex || this.session.displaySlot || 2);
        const label = String(msg.customName || msg.deviceName || 'Windows Client');
        const dur = Math.min(10000, Math.max(1000, Number(msg.durationMs || 3000)));
        const existing = document.getElementById('duo-client-identify-overlay');
        if (existing) existing.remove();
        const el = document.createElement('div');
        el.id = 'duo-client-identify-overlay';
        el.style.cssText =
          'position:fixed;inset:0;z-index:999999;display:flex;align-items:center;justify-content:center;background:rgba(11,11,11,0.72);pointer-events:none;';
        el.innerHTML = `<div style="background:#0B0B0B;border:2px solid #D95D24;border-radius:28px;padding:32px 60px;text-align:center;color:#fff;font-family:system-ui,sans-serif;box-shadow:0 24px 64px rgba(0,0,0,0.45)"><div style="font-size:104px;font-weight:900;line-height:1;color:#D95D24">${idx}</div><div style="font-size:24px;font-weight:700;margin-top:8px">${label.replace(/[<>&]/g, '')}</div><div style="font-size:13px;color:#CBC6BE;margin-top:4px">${Number(msg.width || 1920)} × ${Number(msg.height || 1080)} · ${Number(msg.refreshRate || 60)} Hz</div></div>`;
        document.body.appendChild(el);
        window.setTimeout(() => el.remove(), dur);
        return;
      }

      case 'file_offer': {
        const downloadPath = String(msg.downloadPath || '');
        if (downloadPath) {
          const baseHttp = `http://${this.session.hostIp}:${this.session.port}`;
          this.callbacks.onFileOffer({
            id: String(msg.id || ''),
            name: String(msg.name || 'file'),
            size: Number(msg.size || 0),
            downloadUrl: `${baseHttp}${downloadPath}`,
          });
        }
        return;
      }

      case 'music_library_sync': {
        if (Array.isArray(msg.tracks)) {
          const baseHttp = `http://${this.session.hostIp}:${this.session.port}`;
          const tracks = (msg.tracks as MusicTrack[]).map((tr) => ({
            ...tr,
            streamPath: tr.streamPath.startsWith('http') ? tr.streamPath : `${baseHttp}${tr.streamPath}`,
            pcmStreamPath: tr.pcmStreamPath
              ? tr.pcmStreamPath.startsWith('http')
                ? tr.pcmStreamPath
                : `${baseHttp}${tr.pcmStreamPath}`
              : undefined,
          }));
          this.session = { ...this.session, remoteTracks: tracks };
          this.emit();
        }
        return;
      }

      case 'music_sync_play':
        this.callbacks.onMusicSyncPlay?.(msg);
        return;

      case 'music_control':
        this.callbacks.onMusicControl?.(msg);
        return;

      case 'clipboard_sync': {
        const text = typeof msg.text === 'string' ? msg.text : '';
        if (text) {
          void window.duo?.writeClipboardText?.(text);
        }
        return;
      }

      case 'set_language':
        if (msg.lang) this.callbacks.onLanguageSync(String(msg.lang));
        return;

      case 'wake_host':
      case 'wake_device':
        void window.duo?.wakeHostDisplay?.();
        return;

      case 'kvm_input':
        void window.duo?.injectLocalInput?.(msg);
        return;

      case 'touch':
      case 'mouse_move':
      case 'mouse_button':
      case 'mouse_scroll':
      case 'key':
      case 'text':
      case 'win_shortcut':
      case 'android_action':
      case 'rotate_screen':
      case 'stream_start':
      case 'request_keyframe':
      case 'kvm_cursor':
      case 'mode_loading':
      case 'usb_role_claimed':
      case 'promote_to_host':
      case 'role_swap_ack':
      case 'role_swap_to_client':
        this.callbacks.onControlMessage?.(msg);
        return;

      default:
        return;
    }
  }

  public sendVideoBinary(buf: ArrayBuffer): void {
    if (this.videoWs && this.videoWs.readyState === WebSocket.OPEN) {
      this.videoWs.send(buf);
    }
  }

  public sendAudioBinary(buf: ArrayBuffer): void {
    if (this.audioWs && this.audioWs.readyState === WebSocket.OPEN) {
      this.audioWs.send(buf);
    }
  }

  public send(payload: Record<string, unknown>): void {
    if (this.controlWs && this.controlWs.readyState === WebSocket.OPEN) {
      this.controlWs.send(JSON.stringify(payload));
    }
  }

  public requestStreamStart(mode = 'auto', width = 1920, height = 1080, fps = 60, bitrateMbps = 14): void {
    this.send({
      type: 'stream_start',
      direction: 'win_to_android',
      mode,
      width,
      height,
      fps,
      bitrateMbps,
      includeAudio: true,
    });
  }

  public requestStreamStop(): void {
    this.send({ type: 'stream_stop' });
  }

  public requestKeyframe(): void {
    this.send({ type: 'request_keyframe' });
  }

  public requestProjectMode(mode: ProjectMode, position: 'right' | 'left' | 'top' | 'bottom' = 'right'): void {
    if (this.session) {
      this.session = { ...this.session, projectMode: mode };
      this.emit();
    }
    this.send({
      type: 'project_mode_request',
      mode,
      direction: 'win_to_android',
      position,
    });
  }

  public rotateRemotePc(): void {
    this.send({ type: 'rotate_screen', rotation: 'next' });
  }

  public wakeRemotePc(): void {
    this.send({ type: 'wake_host' });
  }

  public syncLanguage(lang: string): void {
    this.send({ type: 'set_language', lang, broadcast: true });
  }

  public disconnect(): void {
    this.cleanupSockets();
    this.session = null;
    this.emit();
  }

  private cleanupSockets(): void {
    if (this.retryTimer !== null) {
      clearTimeout(this.retryTimer);
      this.retryTimer = null;
    }
    if (this.pingTimer !== null) {
      clearInterval(this.pingTimer);
      this.pingTimer = null;
    }
    try { this.controlWs?.close(); } catch { /* ignore */ }
    try { this.videoWs?.close(); } catch { /* ignore */ }
    try { this.audioWs?.close(); } catch { /* ignore */ }
    this.controlWs = null;
    this.videoWs = null;
    this.audioWs = null;
  }

  private emit(): void {
    this.callbacks.onStateChange(this.session ? { ...this.session } : null);
  }
}
