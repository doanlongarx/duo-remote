import {
  alignEven,
  concatUint8,
  containsIdr,
  containsSpsOrPps,
  extractCodecFromSps,
  extractSpsPps,
  packVideoFrame,
  unpackVideoFrame,
  VIDEO_FLAG_CONFIG,
  VIDEO_FLAG_KEYFRAME,
  VIDEO_FLAG_WIN_TO_AND,
} from './h264Utils';

export interface SenderConfig {
  width: number;
  height: number;
  fps: number;
  bitrateMbps: number;
  includeAudio: boolean;
  /** Minimum FPS target for adaptive resolution scaling (0 = Auto >= 20 FPS). */
  minFps?: number;
}

export interface StreamStatsCallback {
  (stats: { width: number; height: number; fps: number; bitrateMbps: number; encoderLabel: string }): void;
}

export class WindowsScreenSender {
  private stream: MediaStream | null = null;
  private encoder: VideoEncoder | null = null;
  private running = false;
  private seq = 0;
  private forceNextKeyframe = true;
  private lastKeyframeTs = 0;
  private lastKeyframeReqTs = 0;
  private cachedSpsPps: Uint8Array | null = null;
  private frameCounter = 0;
  private byteCounter = 0;
  private statsTimer: number | null = null;
  private currentWidth = 1920;
  private currentHeight = 1080;
  private encoderLabel = 'HW H.264';
  private reader: ReadableStreamDefaultReader<VideoFrame> | null = null;
  private lastFrame: VideoFrame | null = null;
  private tailFlushTimer: number | null = null;
  private keepaliveTimer: number | null = null;
  private lastEncodeTs = 0;
  private nativeWidth = 1920;
  private nativeHeight = 1080;
  private targetFps = 60;
  private targetBitrate = 10_000_000;
  private minFps = 0; // 0 = Auto (target >= 20 FPS)
  private readonly scaleLadder = [1.0, 0.85, 0.72, 0.6, 0.5, 0.42];
  private scaleIdx = 0;
  private lowFpsStreak = 0;
  private highFpsStreak = 0;
  private lastAdaptTs = 0;
  private lastReceiverFps: number | null = null;
  private lastReceiverTs = 0;

  public setMinFps(minFps: number): void {
    this.minFps = minFps <= 0 ? 0 : Math.max(10, Math.min(120, Math.round(minFps)));
    this.lowFpsStreak = 0;
    this.highFpsStreak = 0;
  }

  public reportReceiverStats(liveFps: number): void {
    this.lastReceiverFps = Math.max(0, liveFps);
    this.lastReceiverTs = performance.now();
  }

  private async reconfigureScale(nextIdx: number): Promise<void> {
    if (!this.running || !this.encoder || this.encoder.state === 'closed') return;
    const clamped = Math.max(0, Math.min(this.scaleLadder.length - 1, nextIdx));
    if (clamped === this.scaleIdx) return;
    // CRITICAL: Preserve exact native aspect ratio across EVERY adaptive scale step.
    // Never clamp width/height independently (which distorted portrait 1080x1920 into 640x806!).
    const minScale = Math.max(640 / Math.max(1, this.nativeWidth), 360 / Math.max(1, this.nativeHeight));
    const scale = Math.min(1.0, Math.max(this.scaleLadder[clamped], minScale));
    const nextW = alignEven(Math.round(this.nativeWidth * scale), 320, 3840);
    const nextH = alignEven(Math.round(this.nativeHeight * scale), 240, 3840);
    try {
      const scaledBitrate = Math.max(1_500_000, Math.round(this.targetBitrate * scale * scale + 500_000));
      const cfg = await this.pickBestEncoderConfig(nextW, nextH, this.targetFps, scaledBitrate);
      if (!this.running || !this.encoder || this.encoder.state !== 'configured') return;
      this.encoder.configure(cfg);
      this.scaleIdx = clamped;
      this.currentWidth = nextW;
      this.currentHeight = nextH;
      this.forceNextKeyframe = true;
      this.lastAdaptTs = performance.now();
      void window.duo?.addLog?.(
        'info',
        'video',
        `Adaptive resolution -> ${nextW}x${nextH} (scale ${Math.round(scale * 100)}%, min ${this.minFps > 0 ? this.minFps : 20} FPS)`
      );
    } catch {
      // keep existing encoder config on transient failure
    }
  }

  public async start(
    config: SenderConfig,
    sendBinary: (buf: ArrayBuffer) => void,
    onStats: StreamStatsCallback,
    onAudioTrack?: (track: MediaStreamTrack | null) => void
  ): Promise<void> {
    this.stop();
    this.running = true;
    this.seq = 0;
    this.forceNextKeyframe = true;
    this.cachedSpsPps = null;

    const targetW = alignEven(config.width, 320, 3840);
    const targetH = alignEven(config.height, 240, 3840);
    const fps = Math.max(15, Math.min(120, Math.round(config.fps)));
    const bitrate = Math.max(1_000_000, Math.round(config.bitrateMbps * 1_000_000));

    this.currentWidth = targetW;
    this.currentHeight = targetH;

    let media: MediaStream;
    try {
      media = await navigator.mediaDevices.getDisplayMedia({
        video: {
          width: { ideal: targetW },
          height: { ideal: targetH },
          frameRate: { ideal: fps },
        },
        audio: config.includeAudio,
      });
    } catch (audioErr) {
      if (!config.includeAudio) throw audioErr;
      void window.duo?.addLog?.('warn', 'video', 'Loopback audio unavailable in getDisplayMedia; retrying video-only capture');
      media = await navigator.mediaDevices.getDisplayMedia({
        video: {
          width: { ideal: targetW },
          height: { ideal: targetH },
          frameRate: { ideal: fps },
        },
        audio: false,
      });
    }
    this.stream = media;

    const audioTrack = media.getAudioTracks()[0] || null;
    onAudioTrack?.(audioTrack);

    const videoTrack = media.getVideoTracks()[0];
    if (!videoTrack) throw new Error('No video track captured');
    try {
      videoTrack.contentHint = 'motion';
    } catch {
      // ignore unsupported contentHint
    }

    const trackSettings = videoTrack.getSettings();
    const rawCapW = trackSettings.width || 0;
    const rawCapH = trackSettings.height || 0;
    let encW = alignEven(targetW || rawCapW || 1920, 320, 3840);
    let encH = alignEven(targetH || rawCapH || 1080, 240, 3840);
    // CRITICAL: Match VideoEncoder aspect ratio to the ACTUAL captured VideoTrack aspect ratio
    // so Chromium WebCodecs never stretches landscape <-> portrait frames (e.g. Extend on portrait tablets)!
    if (rawCapW > 0 && rawCapH > 0) {
      const capAspect = rawCapW / rawCapH;
      const encAspect = encW / encH;
      if (Math.abs(capAspect - encAspect) / capAspect > 0.03) {
        if (encW / capAspect <= encH) {
          encH = alignEven(Math.round(encW / capAspect), 240, 3840);
        } else {
          encW = alignEven(Math.round(encH * capAspect), 320, 3840);
        }
        void window.duo?.addLog?.(
          'info',
          'video',
          `Aspect-fit encoder ${targetW}x${targetH} -> ${encW}x${encH} (captured ${rawCapW}x${rawCapH})`
        );
      }
    }
    this.currentWidth = encW;
    this.currentHeight = encH;
    this.nativeWidth = encW;
    this.nativeHeight = encH;
    this.targetFps = fps;
    this.targetBitrate = bitrate;
    this.minFps = config.minFps && config.minFps > 0 ? Math.round(config.minFps) : 0;
    this.scaleIdx = 0;
    this.lowFpsStreak = 0;
    this.highFpsStreak = 0;
    this.lastAdaptTs = performance.now();
    this.lastReceiverFps = null;

    const chosenConfig = await this.pickBestEncoderConfig(encW, encH, fps, bitrate);
    this.encoderLabel = chosenConfig.hardwareAcceleration === 'prefer-hardware' ? 'HW H.264 (GPU)' : 'SW H.264';

    this.encoder = new VideoEncoder({
      output: (chunk) => {
        if (!this.running) return;
        const raw = new Uint8Array(chunk.byteLength);
        chunk.copyTo(raw);
        let data: Uint8Array = raw;
        const hasConfig = containsSpsOrPps(data);
        const isKey = chunk.type === 'key' || containsIdr(data);
        if (hasConfig) {
          const spsPps = extractSpsPps(data);
          if (spsPps) this.cachedSpsPps = spsPps;
        } else if (isKey && this.cachedSpsPps) {
          // Always guarantee clean SPS+PPS NAL units precede every IDR so receiver decodes frame #1 cleanly without black flash!
          data = concatUint8(this.cachedSpsPps, data);
        }
        let flags = VIDEO_FLAG_WIN_TO_AND;
        if (isKey) flags |= VIDEO_FLAG_KEYFRAME;
        if (hasConfig || containsSpsOrPps(data)) flags |= VIDEO_FLAG_CONFIG;

        const packet = packVideoFrame(
          data,
          this.currentWidth,
          this.currentHeight,
          this.seq++,
          performance.now() * 1000,
          flags
        );
        this.frameCounter++;
        this.byteCounter += data.byteLength;
        sendBinary(packet);
      },
      error: (err) => {
        console.error('[WindowsScreenSender] VideoEncoder error:', err);
        void window.duo?.addLog?.('error', 'video', `WindowsScreenSender VideoEncoder error: ${err.message}`);
      },
    });

    this.encoder.configure(chosenConfig);
    void window.duo?.addLog?.('info', 'video', `WindowsScreenSender started ${encW}x${encH}@${fps}fps (${this.encoderLabel})`);

    this.statsTimer = window.setInterval(() => {
      const mbps = Number(((this.byteCounter * 8) / 1_000_000).toFixed(1));
      const sentFps = this.frameCounter;
      const now = performance.now();
      const useRx = this.lastReceiverFps !== null && now - this.lastReceiverTs < 3500;
      const effectiveFps = useRx ? (this.lastReceiverFps as number) : sentFps;
      onStats({
        width: this.currentWidth,
        height: this.currentHeight,
        fps: effectiveFps,
        bitrateMbps: mbps,
        encoderLabel: this.encoderLabel,
      });
      this.frameCounter = 0;
      this.byteCounter = 0;

      // Adaptive resolution controller: keep highest resolution sustaining >= minFps (default Auto = 20 FPS)
      const targetMin = this.minFps > 0 ? this.minFps : 20;
      const cooldownOk = now - this.lastAdaptTs > 2200;
      if (cooldownOk && (sentFps > 0 || (useRx && effectiveFps > 0))) {
        if (effectiveFps < targetMin) {
          this.lowFpsStreak++;
          this.highFpsStreak = 0;
          if (this.lowFpsStreak >= 2 && this.scaleIdx < this.scaleLadder.length - 1) {
            this.lowFpsStreak = 0;
            void this.reconfigureScale(this.scaleIdx + 1);
          }
        } else if (effectiveFps >= Math.max(targetMin + 8, Math.round(targetMin * 1.35))) {
          this.highFpsStreak++;
          this.lowFpsStreak = 0;
          if (this.highFpsStreak >= 5 && this.scaleIdx > 0) {
            this.highFpsStreak = 0;
            void this.reconfigureScale(this.scaleIdx - 1);
          }
        } else {
          this.lowFpsStreak = 0;
          this.highFpsStreak = 0;
        }
      }
    }, 1000);

    if (!this.running || videoTrack.readyState === 'ended') {
      this.stop();
      return;
    }
    // Zero-copy MediaStreamTrackProcessor frame loop
    const TrackProcessorCtor = (window as unknown as { MediaStreamTrackProcessor?: new (opts: { track: MediaStreamTrack }) => { readable: ReadableStream<VideoFrame> } }).MediaStreamTrackProcessor;
    if (TrackProcessorCtor) {
      const processor = new TrackProcessorCtor({ track: videoTrack });
      const reader = processor.readable.getReader();
      this.reader = reader;

      const encodeVideoFrame = (vf: VideoFrame, forceKey: boolean) => {
        if (!this.running || !this.encoder || this.encoder.state !== 'configured') return;
        const queueLimit = forceKey ? 3 : 2;
        if (this.encoder.encodeQueueSize > queueLimit) return;
        const now = performance.now();
        const keyFrame = forceKey || this.forceNextKeyframe || now - this.lastKeyframeTs > 5000;
        if (keyFrame) {
          this.forceNextKeyframe = false;
          this.lastKeyframeTs = now;
        }
        try {
          this.encoder.encode(vf, { keyFrame });
          this.lastEncodeTs = now;
        } catch {
          // drop transient frame
        }
      };

      const scheduleTailFlush = () => {
        // No redundant static re-encoding: keeps Wi-Fi bandwidth & decoder queue ultra-clean for 0-lag motion
      };

      this.keepaliveTimer = window.setInterval(() => {
        if (!this.running || !this.lastFrame) return;
        const now = performance.now();
        if (this.forceNextKeyframe || now - this.lastEncodeTs > 4500) {
          try {
            const dup = this.lastFrame.clone();
            encodeVideoFrame(dup, true);
            dup.close();
          } catch {
            // ignore
          }
        }
      }, 1000);

      const pump = async () => {
        while (this.running) {
          const { value: frame, done } = await reader.read();
          if (done || !frame) break;
          if (!this.running || !this.encoder || this.encoder.state !== 'configured') {
            frame.close();
            break;
          }
          try {
            this.lastFrame?.close();
          } catch {
            // ignore
          }
          try {
            this.lastFrame = frame.clone();
          } catch {
            this.lastFrame = null;
          }
          encodeVideoFrame(frame, false);
          frame.close();
          scheduleTailFlush();
        }
      };
      void pump();
    } else {
      throw new Error('MediaStreamTrackProcessor unavailable in this runtime');
    }
  }

  public requestKeyframe(): void {
    const now = performance.now();
    // Throttle keyframe requests (min 750ms spacing) to prevent keyframe bitrate storms & flashing!
    if (now - this.lastKeyframeReqTs < 750) return;
    this.lastKeyframeReqTs = now;
    this.forceNextKeyframe = true;
    // Immediately re-encode cached frame even when desktop is 100% static so decoders never stall waiting for IDR!
    if (this.running && this.lastFrame && this.encoder && this.encoder.state === 'configured') {
      try {
        const dup = this.lastFrame.clone();
        this.forceNextKeyframe = false;
        this.lastKeyframeTs = now;
        this.lastEncodeTs = now;
        this.encoder.encode(dup, { keyFrame: true });
        dup.close();
      } catch {
        // will be picked up by pump/keepalive
      }
    }
  }

  public stop(): void {
    this.running = false;
    if (this.statsTimer !== null) {
      clearInterval(this.statsTimer);
      this.statsTimer = null;
    }
    if (this.tailFlushTimer !== null) {
      clearTimeout(this.tailFlushTimer);
      this.tailFlushTimer = null;
    }
    if (this.keepaliveTimer !== null) {
      clearInterval(this.keepaliveTimer);
      this.keepaliveTimer = null;
    }
    try {
      this.lastFrame?.close();
    } catch {
      // ignore
    }
    this.lastFrame = null;
    try {
      void this.reader?.cancel();
    } catch {
      // ignore
    }
    this.reader = null;
    try {
      if (this.encoder && this.encoder.state !== 'closed') {
        this.encoder.close();
      }
    } catch {
      // ignore
    }
    this.encoder = null;
    if (this.stream) {
      for (const t of this.stream.getTracks()) t.stop();
      this.stream = null;
    }
  }

  private async pickBestEncoderConfig(
    width: number,
    height: number,
    framerate: number,
    bitrate: number
  ): Promise<VideoEncoderConfig> {
    const highRes = Math.max(width, height) > 1920 || Math.min(width, height) > 1088;
    const baseCandidates: VideoEncoderConfig[] = [
      ...(highRes
        ? [
            {
              codec: 'avc1.4d0033', // Main Level 5.1 (1440p / 4K60 HW GPU)
              width,
              height,
              bitrate,
              framerate,
              latencyMode: 'realtime' as const,
              hardwareAcceleration: 'prefer-hardware' as const,
              avc: { format: 'annexb' as const },
            },
            {
              codec: 'avc1.640033', // High Level 5.1
              width,
              height,
              bitrate,
              framerate,
              latencyMode: 'realtime' as const,
              hardwareAcceleration: 'prefer-hardware' as const,
              avc: { format: 'annexb' as const },
            },
            {
              codec: 'avc1.42e033', // Constrained Baseline Level 5.1
              width,
              height,
              bitrate,
              framerate,
              latencyMode: 'realtime' as const,
              hardwareAcceleration: 'prefer-hardware' as const,
              avc: { format: 'annexb' as const },
            },
          ]
        : []),
      {
        codec: 'avc1.42e02a', // Constrained Baseline FIRST: 0 B-frames / 0 reorder delay on MediaTek TV decoders!
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'prefer-hardware',
        avc: { format: 'annexb' },
      },
      {
        codec: 'avc1.420028',
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'prefer-hardware',
        avc: { format: 'annexb' },
      },
      {
        codec: 'avc1.4d002a', // Main Profile fallback
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'prefer-hardware',
        avc: { format: 'annexb' },
      },
      {
        codec: 'avc1.64002a', // High Profile fallback
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'prefer-hardware',
        avc: { format: 'annexb' },
      },
      {
        codec: highRes ? 'avc1.4d0033' : 'avc1.42001f',
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'no-preference',
        avc: { format: 'annexb' },
      },
    ];

    for (const cfg of baseCandidates) {
      try {
        const support = await VideoEncoder.isConfigSupported(cfg);
        if (support.supported) return cfg;
      } catch {
        // try next
      }
    }
    return baseCandidates[baseCandidates.length - 1];
  }
}

export class AndroidVideoReceiver {
  private decoder: VideoDecoder | null = null;
  private canvas: HTMLCanvasElement | null = null;
  private ctx: CanvasRenderingContext2D | null = null;
  private pendingFrame: VideoFrame | null = null;
  private rafScheduled = false;

  private cachedConfig: Uint8Array | null = null;
  private activeCodec: string | null = null;
  private activeWidth = 0;
  private activeHeight = 0;
  private waitingForKeyframe = true;
  private lastKeyframeReqTs = 0;

  private frameCount = 0;
  private byteCount = 0;
  private statsTimer: number | null = null;
  private onStats: StreamStatsCallback | null = null;
  private onRequestKeyframe: (() => void) | null = null;

  public attach(
    canvas: HTMLCanvasElement,
    onStats: StreamStatsCallback,
    onRequestKeyframe: () => void
  ): void {
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d', { alpha: false, desynchronized: true });
    this.onStats = onStats;
    this.onRequestKeyframe = onRequestKeyframe;

    if (this.statsTimer !== null) clearInterval(this.statsTimer);
    this.statsTimer = window.setInterval(() => {
      const activeDecode =
        this.activeWidth > 0 &&
        this.decoder &&
        this.decoder.state === 'configured' &&
        (this.frameCount > 0 || !this.waitingForKeyframe);
      if (activeDecode && this.onStats) {
        this.onStats({
          width: this.activeWidth,
          height: this.activeHeight,
          fps: this.frameCount,
          bitrateMbps: Number(((this.byteCount * 8) / 1_000_000).toFixed(1)),
          encoderLabel: 'HW H.264 Decode',
        });
      }
      this.frameCount = 0;
      this.byteCount = 0;
    }, 1000);
  }

  private requestKeyframeThrottled(): void {
    const now = performance.now();
    if (now - this.lastKeyframeReqTs < 1500) return;
    this.lastKeyframeReqTs = now;
    this.onRequestKeyframe?.();
  }

  public handleBinaryMessage(buffer: ArrayBuffer, acceptHostFrames = false): void {
    const packet = unpackVideoFrame(buffer);
    if (!packet) return;
    // Ignore local Win -> Android loopback frames unless explicitly receiving from a Remote Windows PC Host
    if (!acceptHostFrames && (packet.flags & VIDEO_FLAG_WIN_TO_AND) !== 0) return;

    this.byteCount += packet.payload.byteLength;
    const isConfig = (packet.flags & VIDEO_FLAG_CONFIG) !== 0 || containsSpsOrPps(packet.payload);
    const isKey = (packet.flags & VIDEO_FLAG_KEYFRAME) !== 0 || containsIdr(packet.payload);

    if (isConfig) {
      const detectedCodec = extractCodecFromSps(packet.payload);
      if (!isKey) {
        this.cachedConfig = new Uint8Array(packet.payload);
        if (
          detectedCodec &&
          (!this.decoder ||
            this.decoder.state !== 'configured' ||
            detectedCodec !== this.activeCodec ||
            (packet.width > 0 && packet.width !== this.activeWidth) ||
            (packet.height > 0 && packet.height !== this.activeHeight))
        ) {
          this.configureDecoder(detectedCodec, packet.width, packet.height);
        }
        return;
      } else {
        if (
          detectedCodec &&
          (!this.decoder ||
            this.decoder.state !== 'configured' ||
            detectedCodec !== this.activeCodec ||
            (packet.width > 0 && packet.width !== this.activeWidth) ||
            (packet.height > 0 && packet.height !== this.activeHeight))
        ) {
          this.configureDecoder(detectedCodec, packet.width, packet.height);
        }
      }
    }

    if (!this.decoder || this.decoder.state !== 'configured') {
      if (!isKey) {
        this.requestKeyframeThrottled();
        return;
      }
      const fallbackCodec = extractCodecFromSps(packet.payload) || 'avc1.42e02a';
      this.configureDecoder(fallbackCodec, packet.width, packet.height);
    }

    if (this.waitingForKeyframe) {
      if (!isKey) {
        this.requestKeyframeThrottled();
        return;
      }
      this.waitingForKeyframe = false;
    }

    let dataToDecode = packet.payload;
    if (isKey && !containsSpsOrPps(dataToDecode) && this.cachedConfig) {
      dataToDecode = concatUint8(this.cachedConfig, dataToDecode);
    }

    try {
      if (this.decoder && this.decoder.state === 'configured') {
        if (this.decoder.decodeQueueSize > 3 && !isKey) {
          return; // drop stale delta frame if decoder backed up
        }
        const chunk = new EncodedVideoChunk({
          type: isKey ? 'key' : 'delta',
          timestamp: packet.timestampUs,
          data: dataToDecode,
        });
        this.decoder.decode(chunk);
      }
    } catch (err) {
      console.warn('[AndroidVideoReceiver] Decode chunk failed, requesting keyframe:', err);
      void window.duo?.addLog?.('warn', 'video', `Decode chunk failed: ${err instanceof Error ? err.message : String(err)}`);
      this.waitingForKeyframe = true;
      this.requestKeyframeThrottled();
    }
  }

  private configureDecoder(codec: string, width: number, height: number): void {
    try {
      if (this.decoder && this.decoder.state !== 'closed') {
        this.decoder.close();
      }
    } catch {
      // ignore
    }

    this.activeCodec = codec;
    this.activeWidth = width;
    this.activeHeight = height;
    this.waitingForKeyframe = true;

    this.decoder = new VideoDecoder({
      output: (frame) => {
        this.frameCount++;
        if (this.pendingFrame) {
          this.pendingFrame.close();
        }
        this.pendingFrame = frame;
        if (!this.rafScheduled) {
          this.rafScheduled = true;
          requestAnimationFrame(() => this.renderPending());
        }
      },
      error: (err) => {
        console.error('[AndroidVideoReceiver] VideoDecoder error:', err);
        void window.duo?.addLog?.('error', 'video', `VideoDecoder error: ${err.message}`);
        this.waitingForKeyframe = true;
        this.requestKeyframeThrottled();
      },
    });

    this.decoder.configure({
      codec,
      codedWidth: width || undefined,
      codedHeight: height || undefined,
      hardwareAcceleration: 'prefer-hardware',
      optimizeForLatency: true,
    });
    void window.duo?.addLog?.('info', 'video', `Windows VideoDecoder configured ${codec} (${width}x${height})`);
  }

  private renderPending(): void {
    this.rafScheduled = false;
    const frame = this.pendingFrame;
    this.pendingFrame = null;
    if (!frame) return;

    if (this.canvas && this.ctx) {
      const w = frame.displayWidth || frame.codedWidth;
      const h = frame.displayHeight || frame.codedHeight;
      if (this.canvas.width !== w || this.canvas.height !== h) {
        this.canvas.width = w;
        this.canvas.height = h;
        this.activeWidth = w;
        this.activeHeight = h;
        // Snap canvas aspect ratio immediately on frame 1 (especially after remote rotation!)
        this.onStats?.({
          width: w,
          height: h,
          fps: Math.max(1, this.frameCount),
          bitrateMbps: Number(((this.byteCount * 8) / 1_000_000).toFixed(1)),
          encoderLabel: 'HW H.264 Decode',
        });
      }
      this.ctx.drawImage(frame, 0, 0, w, h);
    }
    frame.close();
  }

  public reset(): void {
    this.waitingForKeyframe = true;
    this.cachedConfig = null;
    this.activeCodec = null;
    this.activeWidth = 0;
    this.activeHeight = 0;
    this.frameCount = 0;
    this.byteCount = 0;
    this.rafScheduled = false;
    if (this.pendingFrame) {
      this.pendingFrame.close();
      this.pendingFrame = null;
    }
    try {
      if (this.decoder && this.decoder.state !== 'closed') {
        this.decoder.close();
      }
    } catch {
      // ignore
    }
    this.decoder = null;
  }

  public destroy(): void {
    this.reset();
    if (this.statsTimer !== null) {
      clearInterval(this.statsTimer);
      this.statsTimer = null;
    }
    this.canvas = null;
    this.ctx = null;
  }
}
