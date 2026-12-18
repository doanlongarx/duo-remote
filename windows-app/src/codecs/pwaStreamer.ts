export interface PwaStreamConfig {
  maxWidth: number;
  fps: number;
  quality: number;
}

/**
 * Ultra-low-latency 60Hz screen streamer for browser PWA clients (iOS Safari, Linux, macOS)
 * over plain LAN WebSocket (`ws://127.0.0.1:19840/ws/web?role=local_source`).
 * Only captures & encodes while >= 1 browser PWA viewer is connected.
 */
export class PwaScreenStreamer {
  private stream: MediaStream | null = null;
  private ws: WebSocket | null = null;
  private running = false;
  private encoding = false;
  private lastSentTs = 0;
  private reader: ReadableStreamDefaultReader<VideoFrame> | null = null;
  private fallbackTimer: number | null = null;
  private fallbackVideo: HTMLVideoElement | null = null;
  private canvas: OffscreenCanvas | null = null;
  private ctx: OffscreenCanvasRenderingContext2D | null = null;
  private config: PwaStreamConfig = { maxWidth: 1440, fps: 60, quality: 0.76 };

  public isRunning(): boolean {
    return this.running;
  }

  public updateConfig(next: Partial<PwaStreamConfig>): void {
    this.config = {
      maxWidth: Math.max(640, Math.min(2560, Number(next.maxWidth ?? this.config.maxWidth))),
      fps: Math.max(15, Math.min(60, Number(next.fps ?? this.config.fps))),
      quality: Math.max(0.4, Math.min(0.92, Number(next.quality ?? this.config.quality))),
    };
  }

  public async start(wsUrl: string, initialConfig?: Partial<PwaStreamConfig>): Promise<void> {
    if (initialConfig) this.updateConfig(initialConfig);
    if (this.running) return;
    this.running = true;
    this.encoding = false;
    this.lastSentTs = 0;

    try {
      const media = await navigator.mediaDevices.getDisplayMedia({
        video: {
          width: { ideal: this.config.maxWidth },
          height: { ideal: Math.round((this.config.maxWidth * 9) / 16) },
          frameRate: { ideal: this.config.fps },
        },
        audio: false,
      });
      if (!this.running) {
        for (const t of media.getTracks()) t.stop();
        return;
      }
      this.stream = media;

      const ws = new WebSocket(wsUrl);
      ws.binaryType = 'arraybuffer';
      this.ws = ws;
      await new Promise<void>((resolve, reject) => {
        const timer = window.setTimeout(() => reject(new Error('PWA source WS timeout')), 4000);
        ws.onopen = () => {
          window.clearTimeout(timer);
          resolve();
        };
        ws.onerror = () => {
          window.clearTimeout(timer);
          reject(new Error('PWA source WS error'));
        };
      });
      if (!this.running) return;

      const videoTrack = media.getVideoTracks()[0];
      if (!videoTrack) throw new Error('No desktop video track for PWA');

      const encodeFromSource = async (
        src: VideoFrame | HTMLVideoElement,
        srcW: number,
        srcH: number
      ) => {
        if (!this.running || !this.ws || this.ws.readyState !== WebSocket.OPEN) return;
        const now = performance.now();
        const minInterval = 1000 / this.config.fps;
        if (this.encoding || now - this.lastSentTs < minInterval * 0.85) return;
        if (this.ws.bufferedAmount > 420_000) return;

        this.encoding = true;
        this.lastSentTs = now;
        try {
          const scale = srcW > this.config.maxWidth ? this.config.maxWidth / srcW : 1;
          const outW = Math.max(320, Math.round(srcW * scale) & ~1);
          const outH = Math.max(240, Math.round(srcH * scale) & ~1);
          if (!this.canvas || this.canvas.width !== outW || this.canvas.height !== outH) {
            this.canvas = new OffscreenCanvas(outW, outH);
            this.ctx = this.canvas.getContext('2d', { alpha: false });
          }
          if (!this.ctx || !this.canvas) return;
          this.ctx.drawImage(src, 0, 0, outW, outH);
          const blob = await this.canvas.convertToBlob({
            type: 'image/jpeg',
            quality: this.config.quality,
          });
          if (!this.running || !this.ws || this.ws.readyState !== WebSocket.OPEN) return;
          const buf = await blob.arrayBuffer();
          this.ws.send(buf);
        } catch {
          // ignore transient frame encode errors
        } finally {
          this.encoding = false;
        }
      };

      const TrackProcessorCtor = (
        window as unknown as {
          MediaStreamTrackProcessor?: new (opts: { track: MediaStreamTrack }) => {
            readable: ReadableStream<VideoFrame>;
          };
        }
      ).MediaStreamTrackProcessor;

      if (TrackProcessorCtor) {
        const processor = new TrackProcessorCtor({ track: videoTrack });
        const reader = processor.readable.getReader();
        this.reader = reader;
        void (async () => {
          try {
            while (this.running) {
              const { value, done } = await reader.read();
              if (done || !value) break;
              try {
                await encodeFromSource(
                  value,
                  value.displayWidth || value.codedWidth || 1920,
                  value.displayHeight || value.codedHeight || 1080
                );
              } finally {
                value.close();
              }
            }
          } catch {
            // stream closed
          }
        })();
      } else {
        const vid = document.createElement('video');
        vid.muted = true;
        vid.playsInline = true;
        vid.srcObject = media;
        await vid.play().catch(() => undefined);
        this.fallbackVideo = vid;
        this.fallbackTimer = window.setInterval(() => {
          if (vid.videoWidth > 0 && vid.videoHeight > 0) {
            void encodeFromSource(vid, vid.videoWidth, vid.videoHeight);
          }
        }, Math.max(16, Math.round(1000 / this.config.fps)));
      }

      void window.duo?.addLog?.(
        'info',
        'video',
        `PWA 60Hz Streamer active (maxWidth=${this.config.maxWidth}, fps=${this.config.fps})`
      );
    } catch (err) {
      void window.duo?.addLog?.(
        'error',
        'video',
        `PWA Streamer start failed: ${err instanceof Error ? err.message : String(err)}`
      );
      this.stop();
    }
  }

  public stop(): void {
    this.running = false;
    this.encoding = false;
    if (this.fallbackTimer !== null) {
      clearInterval(this.fallbackTimer);
      this.fallbackTimer = null;
    }
    if (this.reader) {
      try {
        void this.reader.cancel();
      } catch {
        // ignore
      }
      this.reader = null;
    }
    if (this.fallbackVideo) {
      try {
        this.fallbackVideo.pause();
        this.fallbackVideo.srcObject = null;
      } catch {
        // ignore
      }
      this.fallbackVideo = null;
    }
    if (this.stream) {
      for (const t of this.stream.getTracks()) {
        try {
          t.stop();
        } catch {
          // ignore
        }
      }
      this.stream = null;
    }
    if (this.ws) {
      try {
        this.ws.close();
      } catch {
        // ignore
      }
      this.ws = null;
    }
  }
}
