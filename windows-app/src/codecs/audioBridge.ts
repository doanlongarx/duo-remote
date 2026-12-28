import { packAudioFrame, unpackAudioFrame } from './h264Utils';

const CAPTURE_WORKLET_CODE = `
class DuoPcmCaptureProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    // 960 stereo frames = 20ms @ 48kHz (50 pkt/sec — optimal Wi-Fi cadence, zero micro-packet stalls!)
    this.bufSize = 960;
    this.left = new Float32Array(this.bufSize);
    this.right = new Float32Array(this.bufSize);
    this.pos = 0;
  }
  process(inputs) {
    const input = inputs[0];
    if (!input || input.length === 0) return true;
    const ch0 = input[0];
    const ch1 = input.length > 1 ? input[1] : input[0];
    if (!ch0) return true;
    for (let i = 0; i < ch0.length; i++) {
      this.left[this.pos] = ch0[i];
      this.right[this.pos] = ch1 ? ch1[i] : ch0[i];
      this.pos++;
      if (this.pos >= this.bufSize) {
        const pcm16 = new Int16Array(this.bufSize * 2);
        let peak = 0;
        for (let k = 0; k < this.bufSize; k++) {
          const l = Math.max(-1, Math.min(1, this.left[k]));
          const r = Math.max(-1, Math.min(1, this.right[k]));
          const abs = Math.max(Math.abs(l), Math.abs(r));
          if (abs > peak) peak = abs;
          pcm16[k * 2] = Math.round(l * 32767);
          pcm16[k * 2 + 1] = Math.round(r * 32767);
        }
        this.port.postMessage({ pcm: pcm16.buffer, peak }, [pcm16.buffer]);
        this.pos = 0;
      }
    }
    return true;
  }
}
registerProcessor('duo-pcm-capture', DuoPcmCaptureProcessor);
`;

const PLAYBACK_WORKLET_CODE = `
class DuoPcmPlaybackProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.capacity = 96000; // 2s stereo ring @ 48kHz
    this.ringL = new Float32Array(this.capacity);
    this.ringR = new Float32Array(this.capacity);
    this.readIdx = 0;
    this.writeIdx = 0;
    this.available = 0;

    // Smooth Studio Jitter Buffer:
    // - Prime 80ms (3840 frames) before audio starts -> absorbs Wi-Fi bursts with ZERO crackle!
    // - Cap at 400ms (19200 frames), smoothly crossfade down to 140ms (6720 frames) -> ZERO click/overflow storm!
    this.primeThreshold = 3840;
    this.maxLatencySamples = 19200;
    this.targetAfterTrim = 6720;
    this.priming = true;
    this.fadeInRemaining = 0;
    this.fadeOutRemaining = 0;
    this.lastL = 0;
    this.lastR = 0;

    this.targetGain = 1.0;
    this.curGain = 1.0;
    this.underruns = 0;
    this.overflows = 0;
    this.lastPacketTime = -1;
    this.processTicks = 0;

    this.port.onmessage = (ev) => {
      const msg = ev.data;
      if (typeof msg.gain === 'number') {
        this.targetGain = Math.max(0, Math.min(1, msg.gain));
        return;
      }
      if (msg.pcm) {
        this.lastPacketTime = currentTime;
        const pcm16 = new Int16Array(msg.pcm);
        const frames = pcm16.length >> 1;
        if (this.available + frames > this.maxLatencySamples) {
          const skip = this.available + frames - this.targetAfterTrim;
          if (skip > 0 && skip <= this.available) {
            // Smooth 64-sample crossfade at splice boundary to prevent audible pop
            const cf = Math.min(64, this.available - skip);
            const oldIdx = this.readIdx;
            const newIdx = (this.readIdx + skip) % this.capacity;
            for (let k = 0; k < cf; k++) {
              const alpha = k / cf;
              const o = (oldIdx + k) % this.capacity;
              const n = (newIdx + k) % this.capacity;
              this.ringL[n] = this.ringL[o] * (1 - alpha) + this.ringL[n] * alpha;
              this.ringR[n] = this.ringR[o] * (1 - alpha) + this.ringR[n] * alpha;
            }
            this.readIdx = newIdx;
            this.available -= skip;
            this.overflows++;
          }
        }
        for (let i = 0; i < frames; i++) {
          this.ringL[this.writeIdx] = pcm16[i * 2] / 32768;
          this.ringR[this.writeIdx] = pcm16[i * 2 + 1] / 32768;
          this.writeIdx = (this.writeIdx + 1) % this.capacity;
        }
        this.available = Math.min(this.capacity, this.available + frames);
        if (this.priming && this.available >= this.primeThreshold) {
          this.priming = false;
          this.fadeInRemaining = 64;
        }
      }
    };
  }
  process(_inputs, outputs) {
    const out = outputs[0];
    if (!out || out.length === 0) return true;
    const outL = out[0];
    const outR = out.length > 1 ? out[1] : null;

    for (let i = 0; i < outL.length; i++) {
      this.curGain += (this.targetGain - this.curGain) * 0.008;

      if (this.priming) {
        if (this.fadeOutRemaining > 0) {
          const k = this.fadeOutRemaining / 64;
          outL[i] = this.lastL * k * this.curGain;
          if (outR) outR[i] = this.lastR * k * this.curGain;
          this.fadeOutRemaining--;
        } else {
          outL[i] = 0;
          if (outR) outR[i] = 0;
        }
        continue;
      }

      if (this.available > 0) {
        let sL = this.ringL[this.readIdx];
        let sR = this.ringR[this.readIdx];
        this.readIdx = (this.readIdx + 1) % this.capacity;
        this.available--;
        if (this.fadeInRemaining > 0) {
          const alpha = 1 - this.fadeInRemaining / 64;
          sL *= alpha;
          sR *= alpha;
          this.fadeInRemaining--;
        }
        this.lastL = sL;
        this.lastR = sR;
        outL[i] = sL * this.curGain;
        if (outR) outR[i] = sR * this.curGain;
      } else {
        // Smooth underrun fade-out -> re-prime 70ms cleanly (zero hiss / pop!)
        // Only count as an underrun when packets were actively arriving (<150ms ago), not on normal stream stop.
        this.priming = true;
        this.fadeOutRemaining = 64;
        if (this.lastPacketTime >= 0 && (currentTime - this.lastPacketTime) < 0.15) {
          this.underruns++;
        }
        outL[i] = this.lastL * this.curGain;
        if (outR) outR[i] = this.lastR * this.curGain;
      }
    }

    this.processTicks++;
    if (this.processTicks >= 1125) { // ~3s @ 48kHz / 128-frame quantum
      this.processTicks = 0;
      const underruns = this.underruns;
      const overflows = this.overflows;
      this.underruns = 0;
      this.overflows = 0;
      if (underruns > 0 || overflows > 0) {
        this.port.postMessage({
          stats: {
            bufferMs: Math.round((this.available / sampleRate) * 1000),
            underruns,
            overflows,
            priming: this.priming,
          },
        });
      }
    }
    return true;
  }
}
registerProcessor('duo-pcm-playback', DuoPcmPlaybackProcessor);
`;

export class WindowsAudioBridge {
  private captureCtx: AudioContext | null = null;
  private captureStream: MediaStream | null = null;
  private captureNode: AudioWorkletNode | null = null;
  private captureGeneration = 0;

  private playbackCtx: AudioContext | null = null;
  private playbackNode: AudioWorkletNode | null = null;
  private playbackSampleRate = 48000;
  private playbackReady = false;
  private playbackVolume = 1.0;
  private playbackInitPromise: Promise<void> | null = null;
  private playbackInitRate = 0;
  private playbackGeneration = 0;

  public async startCapture(
    sendBinary: (buf: ArrayBuffer) => void,
    onLevel?: (level: number) => void,
    existingAudioTrack?: MediaStreamTrack | null
  ): Promise<void> {
    this.stopCapture();
    const gen = ++this.captureGeneration;

    let track = existingAudioTrack || null;
    let ownedStream: MediaStream | null = null;
    if (!track) {
      const media = await navigator.mediaDevices.getDisplayMedia({
        video: { width: { ideal: 64 }, height: { ideal: 64 }, frameRate: { ideal: 1 } },
        audio: true,
      });
      for (const vt of media.getVideoTracks()) vt.stop();
      if (gen !== this.captureGeneration) {
        for (const t of media.getTracks()) t.stop();
        return;
      }
      track = media.getAudioTracks()[0] || null;
      ownedStream = media;
    }

    if (!track) {
      if (ownedStream) for (const t of ownedStream.getTracks()) t.stop();
      void window.duo?.addLog?.('error', 'audio', 'Windows loopback audio track unavailable');
      throw new Error('Windows loopback audio track not available');
    }

    const ctx = new AudioContext({ sampleRate: 48000, latencyHint: 'playback' });
    const actualRate = Math.round(ctx.sampleRate || 48000);

    const blobUrl = URL.createObjectURL(new Blob([CAPTURE_WORKLET_CODE], { type: 'application/javascript' }));
    try {
      await ctx.audioWorklet.addModule(blobUrl);
    } catch (err) {
      void ctx.close().catch(() => undefined);
      if (ownedStream) for (const t of ownedStream.getTracks()) t.stop();
      throw err;
    } finally {
      URL.revokeObjectURL(blobUrl);
    }

    // CRITICAL: If another startCapture() or stopCapture() occurred during async awaits, tear down immediately
    // so we NEVER leak concurrent duplicate AudioWorklet captures (which caused 3x–4x packet floods & crackling)!
    if (gen !== this.captureGeneration) {
      void ctx.close().catch(() => undefined);
      if (ownedStream) for (const t of ownedStream.getTracks()) t.stop();
      return;
    }

    this.captureCtx = ctx;
    this.captureStream = ownedStream;
    void window.duo?.addLog?.('info', 'audio', `Started Windows live audio capture @ ${actualRate}Hz (20ms frames)`);

    const source = ctx.createMediaStreamSource(new MediaStream([track]));
    const node = new AudioWorkletNode(ctx, 'duo-pcm-capture', { channelCount: 2 });
    this.captureNode = node;

    let lastSoundMs = performance.now();
    node.port.onmessage = (ev) => {
      if (gen !== this.captureGeneration || this.captureNode !== node) return;
      const { pcm, peak } = ev.data as { pcm: ArrayBuffer; peak: number };
      onLevel?.(peak);
      const now = performance.now();
      if (peak > 0.00012) {
        lastSoundMs = now;
      } else if (now - lastSoundMs > 8000) {
        // Generous 8s hang-time prevents quiet passages from starving Android AudioFlinger into UNDERRUN pops!
        return;
      }
      const packet = packAudioFrame(new Int16Array(pcm), actualRate, 2, now * 1000, true);
      sendBinary(packet);
    };

    source.connect(node);
    const silentGain = ctx.createGain();
    silentGain.gain.value = 0;
    node.connect(silentGain);
    silentGain.connect(ctx.destination);
    await ctx.resume();
    if (gen !== this.captureGeneration) {
      this.stopCapture();
    }
  }

  public stopCapture(): void {
    this.captureGeneration++;
    const node = this.captureNode;
    this.captureNode = null;
    if (node) {
      try {
        node.port.onmessage = null;
        node.disconnect();
      } catch {
        // ignore
      }
    }
    const ctx = this.captureCtx;
    this.captureCtx = null;
    if (ctx) {
      void ctx.close().catch(() => undefined);
    }
    const stream = this.captureStream;
    this.captureStream = null;
    if (stream) {
      for (const t of stream.getTracks()) t.stop();
    }
  }

  public async ensurePlaybackReady(desiredSampleRate = 48000): Promise<void> {
    const rate = desiredSampleRate >= 8000 && desiredSampleRate <= 192000 ? desiredSampleRate : 48000;
    if (this.playbackReady && this.playbackCtx && this.playbackSampleRate === rate) {
      if (this.playbackCtx.state === 'suspended') await this.playbackCtx.resume();
      return;
    }

    // Coalesce concurrent calls (e.g. burst of incoming audio packets while addModule() is loading)
    // so we never tear down & recreate dozens of AudioContexts in a row.
    if (this.playbackInitPromise) {
      if (this.playbackInitRate === rate) {
        return this.playbackInitPromise;
      }
      await this.playbackInitPromise.catch(() => undefined);
      if (this.playbackReady && this.playbackCtx && this.playbackSampleRate === rate) {
        if (this.playbackCtx.state === 'suspended') await this.playbackCtx.resume();
        return;
      }
    }

    const gen = ++this.playbackGeneration;
    this.playbackInitRate = rate;
    const initPromise = (async () => {
      this.closePlaybackResources();
      const ctx = new AudioContext({ sampleRate: rate, latencyHint: 'playback' });
      this.playbackCtx = ctx;
      this.playbackSampleRate = Math.round(ctx.sampleRate || rate);

      const blobUrl = URL.createObjectURL(new Blob([PLAYBACK_WORKLET_CODE], { type: 'application/javascript' }));
      try {
        await ctx.audioWorklet.addModule(blobUrl);
      } finally {
        URL.revokeObjectURL(blobUrl);
      }

      if (this.playbackGeneration !== gen || this.playbackCtx !== ctx) {
        void ctx.close().catch(() => undefined);
        return;
      }

      const node = new AudioWorkletNode(ctx, 'duo-pcm-playback', {
        outputChannelCount: [2],
      });
      node.port.onmessage = (ev) => {
        const st = ev.data?.stats as { bufferMs: number; underruns: number; overflows: number; priming: boolean } | undefined;
        if (st && (st.underruns >= 2 || st.overflows >= 2)) {
          void window.duo?.addLog?.('warn', 'audio', `Windows playback jitter stats`, st);
        }
      };
      node.connect(ctx.destination);
      node.port.postMessage({ gain: this.playbackVolume });
      this.playbackNode = node;
      this.playbackReady = true;
      await ctx.resume();

      if (this.playbackGeneration === gen && this.playbackCtx === ctx) {
        void window.duo?.addLog?.('info', 'audio', `Windows jitter-buffered audio playback ready @ ${this.playbackSampleRate}Hz`);
      }
    })().finally(() => {
      if (this.playbackInitPromise === initPromise) {
        this.playbackInitPromise = null;
        this.playbackInitRate = 0;
      }
    });

    this.playbackInitPromise = initPromise;
    return initPromise;
  }

  public setPlaybackVolume(volume: number): void {
    this.playbackVolume = Math.max(0, Math.min(1, volume));
    this.playbackNode?.port.postMessage({ gain: this.playbackVolume });
  }

  public async handleIncomingAudio(
    buffer: ArrayBuffer,
    onLevel?: (level: number) => void,
    acceptHostFrames = false
  ): Promise<void> {
    const packet = unpackAudioFrame(buffer);
    if (!packet) return;
    if (!acceptHostFrames && packet.flags === 1) return;
    // Never play incoming peer audio back into Windows speakers while Windows is capturing loopback audio!
    if (!acceptHostFrames && this.captureNode !== null) return;

    if (!this.playbackReady || (packet.sampleRate > 0 && packet.sampleRate !== this.playbackSampleRate)) {
      await this.ensurePlaybackReady(packet.sampleRate || 48000);
    }

    const pcmCopy = packet.pcmBytes.slice().buffer;
    if (onLevel) {
      const samples = new Int16Array(pcmCopy);
      let peak = 0;
      for (let i = 0; i < samples.length; i += 8) {
        const v = Math.abs(samples[i]) / 32768;
        if (v > peak) peak = v;
      }
      onLevel(peak);
    }
    this.playbackNode?.port.postMessage({ pcm: pcmCopy }, [pcmCopy]);
  }

  private closePlaybackResources(): void {
    this.playbackReady = false;
    try {
      this.playbackNode?.disconnect();
    } catch {
      // ignore
    }
    this.playbackNode = null;
    if (this.playbackCtx) {
      void this.playbackCtx.close().catch(() => undefined);
      this.playbackCtx = null;
    }
  }

  public stopPlayback(): void {
    this.playbackGeneration++;
    this.playbackInitPromise = null;
    this.playbackInitRate = 0;
    this.closePlaybackResources();
  }
}
