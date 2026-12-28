import {
  align16,
  alignEven,
  concatUint8,
  containsIdr,
  containsSpsOrPps,
  extractCodecFromSps,
  extractSpsPps,
  fitAspectAligned16,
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
  /** Cursor capture policy: 'never' for Extend (60Hz zero-lag overlay arrow) or 'always' for Mirror/Duplicate. */
  cursorMode?: 'always' | 'never';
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
  private forceSoftwareEncoder = false;
  private encoderRecovering = false;
  private activeSendBinary: ((buf: ArrayBuffer) => void) | null = null;
  private secureDesktopActive = false;
  private secureDesktopAgentReady = false;
  private secureDesktopLoopTimer: number | null = null;
  private secureDesktopUnsub: (() => void) | null = null;
  private secureCanvas: HTMLCanvasElement | null = null;
  private secureCtx: CanvasRenderingContext2D | null = null;
  private secureInFlight = false;
  private lastDisplayMediaFrameTs = 0;
  private lastStartConfig: SenderConfig | null = null;
  private lastOnStats: StreamStatsCallback | null = null;
  private lastOnAudioTrack: ((track: MediaStreamTrack | null) => void) | undefined = undefined;
  private trackRecoveryTimer: number | null = null;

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
    const minScale = Math.max(360 / Math.max(1, this.nativeWidth), 360 / Math.max(1, this.nativeHeight));
    const scale = Math.min(1.0, Math.max(this.scaleLadder[clamped], minScale));
    const targetLong = Math.round(Math.max(this.nativeWidth, this.nativeHeight) * scale);
    const { width: nextW, height: nextH } = fitAspectAligned16(this.nativeWidth, this.nativeHeight, targetLong, 240, 3840);
    try {
      const scaledBitrate = Math.max(1_500_000, Math.round(this.targetBitrate * scale * scale + 500_000));
      const cfg = await this.pickBestEncoderConfig(nextW, nextH, this.targetFps, scaledBitrate, this.forceSoftwareEncoder);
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
    this.forceSoftwareEncoder = false;
    this.encoderRecovering = false;
    this.activeSendBinary = sendBinary;
    this.lastStartConfig = config;
    this.lastOnStats = onStats;
    this.lastOnAudioTrack = onAudioTrack;
    this.lastDisplayMediaFrameTs = performance.now();

    const targetW = align16(config.width, 320, 3840);
    const targetH = align16(config.height, 240, 3840);
    const fps = Math.max(15, Math.min(120, Math.round(config.fps)));
    const bitrate = Math.max(1_000_000, Math.round(config.bitrateMbps * 1_000_000));

    this.currentWidth = targetW;
    this.currentHeight = targetH;

    const videoConstraints = {
      width: { ideal: targetW },
      height: { ideal: targetH },
      frameRate: { ideal: fps },
      cursor: config.cursorMode || 'always',
    } as MediaTrackConstraints;

    const initSecure = await window.duo?.getSecureDesktopState?.().catch(() => null);
    const startingOnLockedDesktop = Boolean(initSecure?.active);

    let media: MediaStream | null = null;
    try {
      media = await navigator.mediaDevices.getDisplayMedia({
        video: videoConstraints,
        audio: config.includeAudio,
      });
    } catch (audioErr) {
      if (config.includeAudio) {
        try {
          void window.duo?.addLog?.('warn', 'video', 'Loopback audio unavailable in getDisplayMedia; retrying video-only capture');
          media = await navigator.mediaDevices.getDisplayMedia({
            video: videoConstraints,
            audio: false,
          });
        } catch (videoErr) {
          if (!startingOnLockedDesktop) throw videoErr;
          void window.duo?.addLog?.('info', 'video', 'Windows is currently on Lock/Login Screen — starting directly in Secure Desktop capture mode');
          media = null;
        }
      } else {
        if (!startingOnLockedDesktop) throw audioErr;
        void window.duo?.addLog?.('info', 'video', 'Windows is currently on Lock/Login Screen — starting directly in Secure Desktop capture mode');
        media = null;
      }
    }
    this.stream = media;

    const audioTrack = media?.getAudioTracks()[0] || null;
    onAudioTrack?.(audioTrack);

    const videoTrack = media?.getVideoTracks()[0] || null;
    if (!videoTrack && !startingOnLockedDesktop) throw new Error('No video track captured');
    if (videoTrack) {
      try {
        videoTrack.contentHint = 'motion';
      } catch {
        // ignore unsupported contentHint
      }
    }

    const trackSettings = videoTrack ? videoTrack.getSettings() : {};
    const rawCapW = trackSettings.width || initSecure?.width || 0;
    const rawCapH = trackSettings.height || initSecure?.height || 0;
    let encW = align16(targetW || rawCapW || 1920, 320, 3840);
    let encH = align16(targetH || rawCapH || 1080, 240, 3840);
    // CRITICAL: Match VideoEncoder aspect ratio to the ACTUAL captured VideoTrack aspect ratio
    // so Chromium WebCodecs never stretches landscape <-> portrait frames (e.g. Extend on portrait tablets)!
    if (rawCapW > 0 && rawCapH > 0) {
      const capAspect = rawCapW / rawCapH;
      const encAspect = encW / encH;
      if (Math.abs(capAspect - encAspect) / capAspect > 0.03) {
        if (encW / capAspect <= encH) {
          encH = align16(Math.round(encW / capAspect), 240, 3840);
        } else {
          encW = align16(Math.round(encH * capAspect), 320, 3840);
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

    await this.createAndConfigureEncoder(encW, encH, fps, bitrate, false);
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

    if (!this.running || (!startingOnLockedDesktop && (!videoTrack || videoTrack.readyState === 'ended'))) {
      this.stop();
      return;
    }
    // Zero-copy MediaStreamTrackProcessor frame loop (optional when starting directly on Lock/Login Screen)
    const TrackProcessorCtor = (window as unknown as { MediaStreamTrackProcessor?: new (opts: { track: MediaStreamTrack }) => { readable: ReadableStream<VideoFrame> } }).MediaStreamTrackProcessor;
    if (TrackProcessorCtor || startingOnLockedDesktop) {
      const reader =
        videoTrack && videoTrack.readyState === 'live' && TrackProcessorCtor
          ? new TrackProcessorCtor({ track: videoTrack }).readable.getReader()
          : null;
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
        if (!this.running || this.secureDesktopActive || !this.lastFrame) return;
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

      // Watch Windows Lock / Login / UAC Secure Desktop transitions so Android sees the live Windows Login Screen
      // instead of a black getDisplayMedia frame, and seamlessly recovers 60fps desktop capture upon unlock!
      const encodeSecureCanvasFrame = (forceKey: boolean) => {
        if (!this.running || !this.secureCanvas || !this.encoder || this.encoder.state !== 'configured') return;
        const queueLimit = forceKey ? 3 : 2;
        if (this.encoder.encodeQueueSize > queueLimit) return;
        try {
          const vf = new VideoFrame(this.secureCanvas, { timestamp: Math.round(performance.now() * 1000) });
          encodeVideoFrame(vf, forceKey);
          vf.close();
        } catch {
          // ignore transient frame error
        }
      };

      const ensureSecureCanvas = (w: number, h: number): CanvasRenderingContext2D | null => {
        if (!this.secureCanvas) {
          this.secureCanvas = document.createElement('canvas');
          this.secureCtx = this.secureCanvas.getContext('2d', { alpha: false });
        }
        if (this.secureCanvas.width !== w || this.secureCanvas.height !== h) {
          this.secureCanvas.width = w;
          this.secureCanvas.height = h;
        }
        return this.secureCtx;
      };

      const drawLockScreenFallbackCard = (ctx: CanvasRenderingContext2D, w: number, h: number) => {
        const grad = ctx.createLinearGradient(0, 0, w, h);
        grad.addColorStop(0, '#101218');
        grad.addColorStop(1, '#1A1512');
        ctx.fillStyle = grad;
        ctx.fillRect(0, 0, w, h);

        const now = new Date();
        const hh = String(now.getHours()).padStart(2, '0');
        const mm = String(now.getMinutes()).padStart(2, '0');
        ctx.textAlign = 'center';
        ctx.fillStyle = '#FFFFFF';
        ctx.font = `700 ${Math.round(h * 0.14)}px "Segoe UI", system-ui, sans-serif`;
        ctx.fillText(`${hh}:${mm}`, w / 2, h * 0.42);

        ctx.fillStyle = '#EA6526';
        ctx.font = `600 ${Math.round(h * 0.036)}px "Segoe UI", system-ui, sans-serif`;
        ctx.fillText('Windows đang ở Màn hình khóa / Đăng nhập', w / 2, h * 0.55);

        ctx.fillStyle = '#B8B4AE';
        ctx.font = `400 ${Math.round(h * 0.025)}px "Segoe UI", system-ui, sans-serif`;
        ctx.fillText(
          'Mở Cài đặt DUO trên Windows → Quyền → Bật "Dịch vụ Màn hình đăng nhập Windows" để xem & gõ mật khẩu trực tiếp',
          w / 2,
          h * 0.63
        );
        ctx.fillText('Hoặc chạm thanh công cụ trên cùng để chuyển nhanh sang giao thức RDP', w / 2, h * 0.68);
      };

      const stopSecureLoop = () => {
        if (this.secureDesktopLoopTimer !== null) {
          clearInterval(this.secureDesktopLoopTimer);
          this.secureDesktopLoopTimer = null;
        }
        this.secureInFlight = false;
      };

      const startSecureLoop = () => {
        if (this.secureDesktopLoopTimer !== null) return;
        let firstSecureFrame = true;
        const tick = async () => {
          if (!this.running || !this.secureDesktopActive || this.secureInFlight) return;
          this.secureInFlight = true;
          try {
            const w = this.currentWidth || 1280;
            const h = this.currentHeight || 720;
            const ctx = ensureSecureCanvas(w, h);
            if (!ctx) return;

            const frameRes = await window.duo?.getSecureDesktopFrame?.(w, 72);
            if (!this.running || !this.secureDesktopActive) return;

            if (frameRes && frameRes.ok && frameRes.jpegBytes && frameRes.jpegBytes.byteLength > 64) {
              this.secureDesktopAgentReady = true;
              const blob = new Blob([new Uint8Array(frameRes.jpegBytes)], { type: 'image/jpeg' });
              const bmp = await createImageBitmap(blob);
              try {
                ctx.fillStyle = '#000000';
                ctx.fillRect(0, 0, w, h);
                const scale = Math.min(w / Math.max(1, bmp.width), h / Math.max(1, bmp.height));
                const dw = Math.round(bmp.width * scale);
                const dh = Math.round(bmp.height * scale);
                const dx = Math.floor((w - dw) / 2);
                const dy = Math.floor((h - dh) / 2);
                ctx.drawImage(bmp, dx, dy, dw, dh);
              } finally {
                bmp.close();
              }
              encodeSecureCanvasFrame(firstSecureFrame);
              firstSecureFrame = false;
            } else {
              // Service not yet installed: show crisp informative Lock-Screen status card instead of pitch-black!
              drawLockScreenFallbackCard(ctx, w, h);
              encodeSecureCanvasFrame(firstSecureFrame);
              firstSecureFrame = false;
            }
          } catch {
            // keep loop alive across transient lock/unlock switches
          } finally {
            this.secureInFlight = false;
          }
        };
        void tick();
        this.secureDesktopLoopTimer = window.setInterval(() => {
          void tick();
        }, 45);
      };

      const applySecureDesktopState = (st: { active?: boolean; agentReachable?: boolean } | null | undefined) => {
        if (!this.running || !st) return;
        const nextActive = Boolean(st.active);
        this.secureDesktopAgentReady = Boolean(st.agentReachable);
        if (nextActive === this.secureDesktopActive) return;
        this.secureDesktopActive = nextActive;
        this.forceNextKeyframe = true;
        if (nextActive) {
          void window.duo?.addLog?.('info', 'video', `Switched WindowsScreenSender -> Secure Desktop capture (agentReady=${this.secureDesktopAgentReady})`);
          startSecureLoop();
        } else {
          stopSecureLoop();
          void window.duo?.addLog?.('info', 'video', 'Windows unlocked -> resuming 60fps desktop capture');
          const unlockTs = performance.now();
          if (this.trackRecoveryTimer !== null) clearTimeout(this.trackRecoveryTimer);
          this.trackRecoveryTimer = window.setTimeout(() => {
            if (!this.running || this.secureDesktopActive) return;
            const curTrack = this.stream?.getVideoTracks()?.[0];
            const trackDead = !curTrack || curTrack.readyState !== 'live';
            const stalledAfterUnlock = this.lastDisplayMediaFrameTs < unlockTs;
            if ((trackDead || stalledAfterUnlock) && this.lastStartConfig && this.activeSendBinary && this.lastOnStats) {
              void window.duo?.addLog?.('info', 'video', 'Re-acquiring Windows desktop capture track after unlock...');
              void this.start(this.lastStartConfig, this.activeSendBinary, this.lastOnStats, this.lastOnAudioTrack);
            }
          }, 900);
        }
      };

      this.secureDesktopUnsub = window.duo?.onSecureDesktopState?.((st) => applySecureDesktopState(st)) || null;
      if (initSecure) {
        applySecureDesktopState(initSecure);
      } else {
        void window.duo?.getSecureDesktopState?.().then((st) => applySecureDesktopState(st));
      }

      let lastAspectReconfigTs = 0;
      let lastCloneTs = 0;
      const pump = async () => {
        if (!reader) return;
        while (this.running) {
          const { value: frame, done } = await reader.read();
          if (done || !frame) break;
          if (!this.running || !this.encoder || this.encoder.state !== 'configured') {
            frame.close();
            break;
          }
          // While Windows is on Lock / Login / UAC Secure Desktop, ignore black getDisplayMedia frames!
          if (this.secureDesktopActive) {
            frame.close();
            continue;
          }
          this.lastDisplayMediaFrameTs = performance.now();
          // Live aspect-ratio watchdog: if the Windows display rotates or changes aspect ratio mid-stream
          // (e.g. 16:9 <-> 9:16, 4:3, 21:9, 32:9), immediately reconfigure VideoEncoder so it NEVER stretches!
          const fw = frame.displayWidth || frame.codedWidth || 0;
          const fh = frame.displayHeight || frame.codedHeight || 0;
          const nowTs = performance.now();
          if (fw > 0 && fh > 0 && this.currentWidth > 0 && this.currentHeight > 0) {
            const frameAspect = fw / fh;
            const encAspect = this.currentWidth / this.currentHeight;
            const aspectDrift = Math.abs(frameAspect - encAspect) / Math.max(0.1, frameAspect);
            if (aspectDrift > 0.035 && nowTs - lastAspectReconfigTs > 450) {
              lastAspectReconfigTs = nowTs;
              const maxLong = Math.max(this.nativeWidth, this.nativeHeight, 1280);
              const fitted = fitAspectAligned16(fw, fh, maxLong, 240, 3840);
              try {
                const cfg = await this.pickBestEncoderConfig(
                  fitted.width,
                  fitted.height,
                  this.targetFps,
                  this.targetBitrate,
                  this.forceSoftwareEncoder
                );
                if (this.running && this.encoder && this.encoder.state === 'configured') {
                  this.encoder.configure(cfg);
                  this.nativeWidth = fitted.width;
                  this.nativeHeight = fitted.height;
                  this.currentWidth = fitted.width;
                  this.currentHeight = fitted.height;
                  this.scaleIdx = 0;
                  this.forceNextKeyframe = true;
                  void window.duo?.addLog?.(
                    'info',
                    'video',
                    `Live capture aspect changed (${fw}x${fh}) -> reconfigured encoder to ${fitted.width}x${fitted.height}`
                  );
                }
              } catch {
                // keep existing encoder config on transient reconfigure failure
              }
            }
          }
          // Clone keepalive frame at most 4x/sec instead of 60x/sec to eliminate per-frame GPU texture copy overhead
          if (!this.lastFrame || nowTs - lastCloneTs >= 250) {
            lastCloneTs = nowTs;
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
    this.secureDesktopActive = false;
    this.secureInFlight = false;
    if (this.secureDesktopLoopTimer !== null) {
      clearInterval(this.secureDesktopLoopTimer);
      this.secureDesktopLoopTimer = null;
    }
    if (this.trackRecoveryTimer !== null) {
      clearTimeout(this.trackRecoveryTimer);
      this.trackRecoveryTimer = null;
    }
    try {
      this.secureDesktopUnsub?.();
    } catch {
      // ignore
    }
    this.secureDesktopUnsub = null;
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

  private async createAndConfigureEncoder(
    width: number,
    height: number,
    fps: number,
    bitrate: number,
    preferSoftware: boolean
  ): Promise<void> {
    try {
      if (this.encoder && this.encoder.state !== 'closed') {
        this.encoder.close();
      }
    } catch {
      // ignore
    }
    const chosenConfig = await this.pickBestEncoderConfig(width, height, fps, bitrate, preferSoftware);
    this.encoderLabel = chosenConfig.hardwareAcceleration === 'prefer-hardware' ? 'HW H.264 (GPU)' : 'SW H.264';
    this.cachedSpsPps = null;
    this.forceNextKeyframe = true;

    const enc = new VideoEncoder({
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
        this.activeSendBinary?.(packet);
      },
      error: (err) => {
        console.error('[WindowsScreenSender] VideoEncoder error:', err);
        void window.duo?.addLog?.('warn', 'video', `WindowsScreenSender VideoEncoder error (${err.message}) — auto-recovering with SW H.264`);
        if (this.running && !this.encoderRecovering) {
          this.encoderRecovering = true;
          this.forceSoftwareEncoder = true;
          void this.createAndConfigureEncoder(
            this.currentWidth,
            this.currentHeight,
            Math.min(this.targetFps, 60),
            Math.min(this.targetBitrate, 10_000_000),
            true
          ).finally(() => {
            this.encoderRecovering = false;
            this.requestKeyframe();
          });
        }
      },
    });
    enc.configure(chosenConfig);
    this.encoder = enc;
  }

  private async pickBestEncoderConfig(
    width: number,
    height: number,
    framerate: number,
    bitrate: number,
    preferSoftware = false
  ): Promise<VideoEncoderConfig> {
    const highRes = Math.max(width, height) > 1920 || Math.min(width, height) > 1088;
    // Constrained Baseline FIRST across ALL resolutions (including 1440p/4K): 0 B-frames, 0 reorder delay,
    // 100% compatible with EVERY Android OEM decoder (Huawei Kirin, Xiaomi/MTK, Samsung Exynos, HTC, Amlogic)!
    const hwCandidates: VideoEncoderConfig[] = preferSoftware
      ? []
      : [
          ...(highRes
            ? [
                {
                  codec: 'avc1.42e033', // Constrained Baseline Level 5.1 FIRST!
                  width,
                  height,
                  bitrate,
                  framerate,
                  latencyMode: 'realtime' as const,
                  hardwareAcceleration: 'prefer-hardware' as const,
                  avc: { format: 'annexb' as const },
                },
                {
                  codec: 'avc1.4d0033', // Main Level 5.1 fallback
                  width,
                  height,
                  bitrate,
                  framerate,
                  latencyMode: 'realtime' as const,
                  hardwareAcceleration: 'prefer-hardware' as const,
                  avc: { format: 'annexb' as const },
                },
                {
                  codec: 'avc1.640033', // High Level 5.1 fallback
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
            codec: 'avc1.42e02a', // Constrained Baseline Level 4.2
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
            codec: 'avc1.4d002a',
            width,
            height,
            bitrate,
            framerate,
            latencyMode: 'realtime',
            hardwareAcceleration: 'prefer-hardware',
            avc: { format: 'annexb' },
          },
          {
            codec: 'avc1.64002a',
            width,
            height,
            bitrate,
            framerate,
            latencyMode: 'realtime',
            hardwareAcceleration: 'prefer-hardware',
            avc: { format: 'annexb' },
          },
        ];

    const swCandidates: VideoEncoderConfig[] = [
      {
        codec: highRes ? 'avc1.42e033' : 'avc1.42e02a',
        width,
        height,
        bitrate,
        framerate,
        latencyMode: 'realtime',
        hardwareAcceleration: 'prefer-software',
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

    const baseCandidates = [...hwCandidates, ...swCandidates];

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
  private configuredConfigBytes: Uint8Array | null = null;
  private cachedKeyPayload: Uint8Array | null = null;
  private cachedKeyWidth = 0;
  private cachedKeyHeight = 0;
  private cachedKeyTs = 0;
  private activeCodec: string | null = null;
  // Separate configured input dimensions (from packet header) from decoded display dimensions (from VideoFrame)
  // so hardware-cropped streams (e.g. Qualcomm/Kirin/Exynos 32px/64px stride padding) NEVER loop reconfiguring!
  private configuredWidth = 0;
  private configuredHeight = 0;
  private activeWidth = 0;
  private activeHeight = 0;
  private lastDecodedSeq: number | null = null;
  private waitingForKeyframe = true;
  private lastKeyframeReqTs = 0;

  private preferSoftware = false;
  private usingSoftware = false;
  private chunksFedSinceConfig = 0;
  private firstChunkTsSinceConfig = 0;
  private framesRenderedSinceConfig = 0;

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
          encoderLabel: this.usingSoftware ? 'SW H.264 Decode' : 'HW H.264 Decode',
        });
      }
      this.frameCount = 0;
      this.byteCount = 0;
    }, 1000);
  }

  private requestKeyframeThrottled(force = false): void {
    const now = performance.now();
    if (!force && now - this.lastKeyframeReqTs < 600) return;
    this.lastKeyframeReqTs = now;
    this.onRequestKeyframe?.();
  }

  private switchToSoftwareFallback(reason: string): void {
    if (this.usingSoftware && this.decoder?.state === 'configured') return;
    this.preferSoftware = true;
    const codec = this.activeCodec || 'avc1.42e02a';
    const w = this.configuredWidth || this.cachedKeyWidth || this.activeWidth || 1280;
    const h = this.configuredHeight || this.cachedKeyHeight || this.activeHeight || 720;
    void window.duo?.addLog?.('warn', 'video', `Windows VideoDecoder switching to SW fallback (${reason}) for ${codec} ${w}x${h}`);
    this.configureDecoder(codec, w, h, true, this.cachedConfig);
    if (this.cachedKeyPayload && this.decoder?.state === 'configured') {
      try {
        let keyData = this.cachedKeyPayload;
        if (!containsSpsOrPps(keyData) && this.cachedConfig) {
          keyData = concatUint8(this.cachedConfig, keyData);
        }
        this.waitingForKeyframe = false;
        this.decoder.decode(
          new EncodedVideoChunk({
            type: 'key',
            timestamp: this.cachedKeyTs || performance.now() * 1000,
            data: keyData,
          })
        );
        this.chunksFedSinceConfig = 1;
        this.firstChunkTsSinceConfig = performance.now();
      } catch {
        this.waitingForKeyframe = true;
      }
    }
    this.requestKeyframeThrottled(true);
  }

  private bytesEqual(a: Uint8Array | null, b: Uint8Array | null): boolean {
    if (a === b) return true;
    if (!a || !b || a.byteLength !== b.byteLength) return false;
    for (let i = 0; i < a.byteLength; i++) {
      if (a[i] !== b[i]) return false;
    }
    return true;
  }

  public handleBinaryMessage(buffer: ArrayBuffer, acceptHostFrames = false): void {
    const packet = unpackVideoFrame(buffer);
    if (!packet) return;
    // Ignore local Win -> Android loopback frames unless explicitly receiving from a Remote Windows PC Host
    if (!acceptHostFrames && (packet.flags & VIDEO_FLAG_WIN_TO_AND) !== 0) return;

    this.byteCount += packet.payload.byteLength;
    const hasBitStreamConfig = containsSpsOrPps(packet.payload);
    const isConfig = (packet.flags & VIDEO_FLAG_CONFIG) !== 0 || hasBitStreamConfig;
    const isKey = (packet.flags & VIDEO_FLAG_KEYFRAME) !== 0 || containsIdr(packet.payload);

    if (isConfig) {
      const spsPps = extractSpsPps(packet.payload);
      const nextCfg = spsPps ? new Uint8Array(spsPps) : (!isKey ? new Uint8Array(packet.payload) : null);
      if (nextCfg) {
        this.cachedConfig = nextCfg;
      }
      const detectedCodec = extractCodecFromSps(packet.payload);
      const configChanged = Boolean(nextCfg && !this.bytesEqual(nextCfg, this.configuredConfigBytes));
      const inputDimsChanged =
        (packet.width > 0 && packet.width !== this.configuredWidth) ||
        (packet.height > 0 && packet.height !== this.configuredHeight);
      const needsReconfig =
        detectedCodec &&
        (!this.decoder ||
          this.decoder.state !== 'configured' ||
          detectedCodec !== this.activeCodec ||
          inputDimsChanged ||
          configChanged);
      if (needsReconfig) {
        this.configureDecoder(detectedCodec, packet.width, packet.height, this.preferSoftware, this.cachedConfig);
      }
      if (!isKey) return;
    }

    if (isKey) {
      this.cachedKeyPayload = new Uint8Array(packet.payload);
      this.cachedKeyWidth = packet.width;
      this.cachedKeyHeight = packet.height;
      this.cachedKeyTs = packet.timestampUs;
    }

    // Silent-Stall Watchdog: if Windows GPU HW decoder accepted >= 5 chunks over 2.2s and emitted 0 frames,
    // automatically switch to Chromium Software H.264 decoder (fixes Intel/AMD/Optimus/VM/portrait black screens!)
    const now = performance.now();
    if (
      this.decoder &&
      this.decoder.state === 'configured' &&
      !this.usingSoftware &&
      this.framesRenderedSinceConfig === 0 &&
      this.chunksFedSinceConfig >= 5 &&
      this.firstChunkTsSinceConfig > 0 &&
      now - this.firstChunkTsSinceConfig >= 2200
    ) {
      this.switchToSoftwareFallback(`0 frames after ${this.chunksFedSinceConfig} chunks`);
    }

    if (!this.decoder || this.decoder.state !== 'configured') {
      if (!isKey) {
        this.requestKeyframeThrottled();
        return;
      }
      const fallbackCodec = extractCodecFromSps(packet.payload) || this.activeCodec || 'avc1.42e02a';
      this.configureDecoder(fallbackCodec, packet.width, packet.height, this.preferSoftware, this.cachedConfig);
    }

    if (this.waitingForKeyframe) {
      if (!isKey) {
        this.requestKeyframeThrottled();
        return;
      }
      this.waitingForKeyframe = false;
      this.lastDecodedSeq = null;
    } else if (!isKey && this.lastDecodedSeq !== null && packet.seq !== ((this.lastDecodedSeq + 1) & 0xFFFF)) {
      // Sequence gap detected (16-bit wraparound-safe)! NEVER feed an orphaned P-frame into VideoDecoder.
      this.waitingForKeyframe = true;
      this.requestKeyframeThrottled(true);
      return;
    }

    let dataToDecode = packet.payload;
    if (isKey && !hasBitStreamConfig && this.cachedConfig) {
      dataToDecode = concatUint8(this.cachedConfig, dataToDecode);
    }

    try {
      if (this.decoder && this.decoder.state === 'configured') {
        if (this.decoder.decodeQueueSize > 10 && !isKey) {
          // Only resync on real decoder saturation (>10 queued frames); normal Wi-Fi bursts drain cleanly in <20ms.
          this.waitingForKeyframe = true;
          this.requestKeyframeThrottled(true);
          return;
        }
        const chunk = new EncodedVideoChunk({
          type: isKey ? 'key' : 'delta',
          timestamp: packet.timestampUs,
          data: dataToDecode,
        });
        this.decoder.decode(chunk);
        this.lastDecodedSeq = packet.seq;
        if (this.firstChunkTsSinceConfig === 0) this.firstChunkTsSinceConfig = now;
        this.chunksFedSinceConfig++;
      }
    } catch (err) {
      console.warn('[AndroidVideoReceiver] Decode chunk failed, recovering:', err);
      const msg = err instanceof Error ? err.message : String(err);
      void window.duo?.addLog?.('warn', 'video', `Decode chunk failed: ${msg}`);
      if (!this.usingSoftware) {
        this.switchToSoftwareFallback(msg);
      } else {
        this.waitingForKeyframe = true;
        this.requestKeyframeThrottled(true);
      }
    }
  }

  private configureDecoder(
    codec: string,
    width: number,
    height: number,
    forceSoftware = false,
    configBytes?: Uint8Array | null
  ): void {
    try {
      if (this.decoder && this.decoder.state !== 'closed') {
        this.decoder.close();
      }
    } catch {
      // ignore
    }

    this.activeCodec = codec;
    this.configuredWidth = width;
    this.configuredHeight = height;
    this.configuredConfigBytes = configBytes ? new Uint8Array(configBytes) : null;
    if (this.activeWidth === 0) this.activeWidth = width;
    if (this.activeHeight === 0) this.activeHeight = height;
    this.usingSoftware = forceSoftware;
    this.chunksFedSinceConfig = 0;
    this.firstChunkTsSinceConfig = 0;
    this.framesRenderedSinceConfig = 0;
    this.lastDecodedSeq = null;
    this.waitingForKeyframe = true;

    const dec = new VideoDecoder({
      output: (frame) => {
        this.frameCount++;
        this.framesRenderedSinceConfig++;
        // Zero-VSync immediate scanout on desynchronized 2D canvas: eliminates 8-16.7ms rAF wait (crucial for USB 0ms!)
        if (this.canvas && this.ctx) {
          this.drawFrameImmediate(frame);
        } else {
          if (this.pendingFrame) this.pendingFrame.close();
          this.pendingFrame = frame;
          if (!this.rafScheduled) {
            this.rafScheduled = true;
            requestAnimationFrame(() => this.renderPending());
          }
        }
      },
      error: (err) => {
        console.error('[AndroidVideoReceiver] VideoDecoder error:', err);
        void window.duo?.addLog?.('error', 'video', `VideoDecoder error (${forceSoftware ? 'SW' : 'HW'}): ${err.message}`);
        if (!forceSoftware) {
          this.switchToSoftwareFallback(err.message || 'hw_error');
        } else {
          this.waitingForKeyframe = true;
          this.requestKeyframeThrottled(true);
        }
      },
    });

    try {
      // CRITICAL: Omit codedWidth/codedHeight so Chromium reads exact SPS coded dimensions & cropRect directly!
      // Passing packet header dimensions caused stride misalignment & noise on Qualcomm/Kirin/Exynos padded streams.
      dec.configure({
        codec,
        hardwareAcceleration: forceSoftware ? 'prefer-software' : 'prefer-hardware',
        optimizeForLatency: true,
      });
      this.decoder = dec;
      void window.duo?.addLog?.(
        'info',
        'video',
        `Windows VideoDecoder configured ${codec} (${width}x${height}, ${forceSoftware ? 'SW' : 'HW'})`
      );
    } catch (cfgErr) {
      try {
        dec.close();
      } catch {
        // ignore
      }
      if (!forceSoftware) {
        this.preferSoftware = true;
        this.configureDecoder('avc1.42e02a', width, height, true, configBytes);
      } else {
        void window.duo?.addLog?.(
          'error',
          'video',
          `Windows VideoDecoder SW configure failed: ${cfgErr instanceof Error ? cfgErr.message : String(cfgErr)}`
        );
      }
    }
  }

  private drawFrameImmediate(frame: VideoFrame): void {
    try {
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
            encoderLabel: this.usingSoftware ? 'SW H.264 Decode' : 'HW H.264 Decode',
          });
        }
        this.ctx.drawImage(frame, 0, 0, w, h);
      }
    } finally {
      frame.close();
    }
  }

  private renderPending(): void {
    this.rafScheduled = false;
    const frame = this.pendingFrame;
    this.pendingFrame = null;
    if (!frame) return;
    this.drawFrameImmediate(frame);
  }

  public reset(): void {
    this.waitingForKeyframe = true;
    this.cachedConfig = null;
    this.configuredConfigBytes = null;
    this.cachedKeyPayload = null;
    this.cachedKeyWidth = 0;
    this.cachedKeyHeight = 0;
    this.cachedKeyTs = 0;
    this.activeCodec = null;
    this.configuredWidth = 0;
    this.configuredHeight = 0;
    this.activeWidth = 0;
    this.activeHeight = 0;
    this.lastDecodedSeq = null;
    this.preferSoftware = false;
    this.usingSoftware = false;
    this.chunksFedSinceConfig = 0;
    this.firstChunkTsSinceConfig = 0;
    this.framesRenderedSinceConfig = 0;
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
