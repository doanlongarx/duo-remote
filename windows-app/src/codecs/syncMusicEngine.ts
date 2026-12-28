import { packSyncAudioFrame } from './h264Utils';

export interface SyncMusicTelemetry {
  active: boolean;
  playing: boolean;
  trackGen: number;
  positionSec: number;
  durationSec: number;
  phaseErrorUs: number;
  skewPpm: number;
  dacLatencyMs: number;
  audioLevel?: number;
}

const SYNC_WORKLET_CODE = `
class DuoSyncMusicProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.sampleRate = 48000;
    this.active = false;
    this.playing = false;
    this.trackGen = 0;
    this.syncOriginHostUs = 0;
    this.startFrame = 0;
    this.totalFrames = 0;

    // PCM segments stored sequentially in a growing/chunked map (chunks of 48000 frames = 1s)
    this.chunksL = new Map();
    this.chunksR = new Map();
    this.chunkFrames = 48000;

    // Calibrated host-clock anchor pushed from main thread via AudioContext.getOutputTimestamp()
    this.hasClockAnchor = false;
    this.anchorContextTime = 0;
    this.anchorDacHostUs = 0; // Host microsecond when DAC plays audio from anchorContextTime
    this.pipelineLatencyUs = 25000;

    // Resampler & damped PI PLL state
    this.readCursor = 0;
    this.cursorInitialized = false;
    this.resampleRatio = 1.0;
    this.integralErr = 0.0;
    this.phaseErrorUs = 0;
    this.skewPpm = 0;
    this.tickCount = 0;

    this.targetGain = 0.85;
    this.curGain = 0.85;
    this.spatialGain = 1.0;
    this.curSpatialGain = 1.0;
    this.spatialRampCoef = 0.0006; // ~35ms @ 48kHz
    this.spatialDelayUs = 0;
    this.bypassLimiter = false;
    this.fadeSamples = 0;
    this.fadeTotal = 64;
    this.fadeOutActive = false;
    this.wasChunkMissing = false;
    this.peakLevel = 0;
    this.lastOutL = 0;
    this.lastOutR = 0;

    this.port.onmessage = (ev) => {
      const m = ev.data;
      if (!m || !m.type) return;
      if (m.type === 'gain') {
        this.targetGain = Math.max(0, Math.min(1, Number(m.gain) || 0));
        return;
      }
      if (m.type === 'spatial') {
        if (typeof m.linearGain === 'number' && Number.isFinite(m.linearGain)) {
          this.spatialGain = Math.max(0, Math.min(8, m.linearGain));
        }
        if (typeof m.gainRampMs === 'number' && Number.isFinite(m.gainRampMs)) {
          const rampMs = Math.max(20, Math.min(50, m.gainRampMs));
          const rampSamples = Math.max(1, (this.sampleRate * rampMs) / 1000);
          // 1 - exp(-4.6 / N) reaches ~99% within N samples
          this.spatialRampCoef = 1 - Math.exp(-4.6 / rampSamples);
        }
        if (typeof m.totalDelayMs === 'number' && Number.isFinite(m.totalDelayMs)) {
          this.spatialDelayUs = Math.round(Math.max(0, m.totalDelayMs) * 1000);
        }
        if (typeof m.bypassLimiter === 'boolean') {
          this.bypassLimiter = m.bypassLimiter;
        }
        return;
      }
      if (m.type === 'clock') {
        this.anchorContextTime = m.contextTime;
        this.anchorDacHostUs = m.dacHostUs;
        this.pipelineLatencyUs = m.pipelineLatencyUs;
        this.hasClockAnchor = true;
        return;
      }
      if (m.type === 'chunk') {
        if (m.trackGen !== this.trackGen) return;
        this.chunksL.set(m.chunkIdx, new Float32Array(m.l));
        this.chunksR.set(m.chunkIdx, new Float32Array(m.r));
        return;
      }
      if (m.type === 'start') {
        this.trackGen = m.trackGen;
        this.sampleRate = m.sampleRate || 48000;
        this.syncOriginHostUs = m.syncOriginHostUs;
        this.startFrame = m.startFrame || 0;
        this.totalFrames = m.totalFrames || 0;
        this.chunksL.clear();
        this.chunksR.clear();
        this.readCursor = this.startFrame;
        this.cursorInitialized = false;
        this.resampleRatio = 1.0;
        this.integralErr = 0.0;
        this.phaseErrorUs = 0;
        this.skewPpm = 0;
        this.fadeOutActive = false;
        this.fadeSamples = 96;
        this.fadeTotal = 96;
        this.wasChunkMissing = false;
        this.active = Boolean(m.playLocal);
        this.playing = Boolean(m.playLocal);
        return;
      }
      if (m.type === 'reschedule') {
        if (m.trackGen !== this.trackGen) return;
        this.syncOriginHostUs = m.syncOriginHostUs;
        this.startFrame = m.startFrame || 0;
        this.readCursor = this.startFrame;
        this.cursorInitialized = false;
        this.resampleRatio = 1.0;
        this.integralErr = 0.0;
        this.fadeOutActive = false;
        this.fadeSamples = 64;
        this.fadeTotal = 64;
        this.wasChunkMissing = false;
        this.active = Boolean(m.playLocal);
        this.playing = Boolean(m.playLocal);
        return;
      }
      if (m.type === 'play_local') {
        this.active = Boolean(m.playLocal);
        this.playing = Boolean(m.playLocal);
        if (!this.playing) this.fadeOutActive = true;
        else {
          this.cursorInitialized = false;
          this.fadeSamples = 64;
          this.fadeTotal = 64;
        }
        return;
      }
      if (m.type === 'stop') {
        this.playing = false;
        this.active = false;
        this.fadeOutActive = true;
        this.chunksL.clear();
        this.chunksR.clear();
      }
    };
  }

  hasSample(idx) {
    if (idx < 0 || idx >= this.totalFrames) return false;
    const cIdx = (idx / this.chunkFrames) | 0;
    return this.chunksL.has(cIdx);
  }

  sampleAt(isLeft, idx, fallbackVal = 0.0) {
    if (idx < 0 || idx >= this.totalFrames) return 0.0;
    const cIdx = (idx / this.chunkFrames) | 0;
    const map = isLeft ? this.chunksL : this.chunksR;
    const arr = map.get(cIdx);
    if (!arr) return fallbackVal;
    const off = idx - cIdx * this.chunkFrames;
    return off >= 0 && off < arr.length ? arr[off] : fallbackVal;
  }

  hermite(isLeft, pos) {
    const i1 = Math.floor(pos);
    const t = pos - i1;
    const y1 = this.sampleAt(isLeft, i1, 0.0);
    const y0 = this.sampleAt(isLeft, i1 - 1, y1);
    const y2 = this.sampleAt(isLeft, i1 + 1, y1);
    const y3 = this.sampleAt(isLeft, i1 + 2, y2);
    const c0 = y1;
    const c1 = 0.5 * (y2 - y0);
    const c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
    const c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
    return ((c3 * t + c2) * t + c1) * t + c0;
  }

  process(_inputs, outputs) {
    const out = outputs[0];
    if (!out || out.length === 0) return true;
    const outL = out[0];
    const outR = out.length > 1 ? out[1] : null;
    const n = outL.length; // 128 frames @ 48kHz (2.667ms)

    if (!this.active || !this.playing || !this.hasClockAnchor) {
      for (let i = 0; i < n; i++) {
        this.curGain += (this.targetGain - this.curGain) * 0.01;
        if (this.fadeOutActive && (Math.abs(this.lastOutL) > 1e-5 || Math.abs(this.lastOutR) > 1e-5)) {
          this.lastOutL *= 0.88;
          this.lastOutR *= 0.88;
          outL[i] = this.lastOutL * this.curGain;
          if (outR) outR[i] = this.lastOutR * this.curGain;
        } else {
          this.fadeOutActive = false;
          this.lastOutL = 0;
          this.lastOutR = 0;
          outL[i] = 0;
          if (outR) outR[i] = 0;
        }
      }
      return true;
    }

    // Exact physical speaker time for sample 0 of THIS render quantum:
    // AudioWorklet global currentTime is already in AudioContext seconds;
    // speakerOutHostUs = anchorDacHostUs + (currentTime + pipelineLatencySec - anchorContextTime) * 1e6
    const renderTimeOffsetUs = (currentTime - this.anchorContextTime) * 1000000.0;
    const speakerSample0HostUs = this.anchorDacHostUs + renderTimeOffsetUs + this.pipelineLatencyUs;
    const blockEndHostUs = speakerSample0HostUs + (n * 1000000.0) / this.sampleRate;

    const effectiveOriginHostUs = this.syncOriginHostUs + this.spatialDelayUs;

    if (blockEndHostUs <= effectiveOriginHostUs) {
      // Beat 1 hasn't arrived yet -> output digital silence
      outL.fill(0);
      if (outR) outR.fill(0);
      return true;
    }

    let startOutIdx = 0;
    if (speakerSample0HostUs < effectiveOriginHostUs) {
      // Beat 1 starts cleanly inside this 128-sample quantum -> sub-sample fractional alignment!
      const waitUs = effectiveOriginHostUs - speakerSample0HostUs;
      const waitFrames = (waitUs * this.sampleRate) / 1000000.0;
      const pad = Math.min(n, Math.floor(waitFrames));
      for (let i = 0; i < pad; i++) {
        outL[i] = 0;
        if (outR) outR[i] = 0;
      }
      const fracSkip = waitFrames - pad;
      this.readCursor = this.startFrame + (1.0 - fracSkip);
      this.cursorInitialized = true;
      this.integralErr = 0.0;
      this.resampleRatio = 1.0;
      startOutIdx = pad;
    } else {
      const desiredFrame =
        this.startFrame + ((speakerSample0HostUs - effectiveOriginHostUs) * this.sampleRate) / 1000000.0;
      if (!this.cursorInitialized) {
        this.readCursor = desiredFrame;
        this.cursorInitialized = true;
        this.integralErr = 0.0;
        this.resampleRatio = 1.0;
        this.fadeSamples = 64;
        this.fadeTotal = 64;
      } else {
        const errFrames = desiredFrame - this.readCursor;
        this.phaseErrorUs = Math.round((errFrames * 1000000.0) / this.sampleRate);
        if (Math.abs(errFrames) > 1680) {
          // > 35ms glitch -> crossfaded snap back to exact sample
          this.readCursor = desiredFrame;
          this.integralErr = 0.0;
          this.resampleRatio = 1.0;
          this.fadeSamples = 64;
          this.fadeTotal = 64;
        } else if (Math.abs(errFrames) <= 24) {
          // Smooth ±0.5ms deadband prevents WASAPI timestamp micro-jitter from causing audible pitch grain
          this.resampleRatio = this.resampleRatio * 0.92 + 1.0 * 0.08;
          this.skewPpm = Math.round((this.resampleRatio - 1.0) * 1000000.0);
        } else {
          const dtSec = n / this.sampleRate;
          this.integralErr = Math.max(-60, Math.min(60, this.integralErr + errFrames * dtSec));
          const adj = 0.00008 * errFrames + 0.000010 * this.integralErr;
          const targetRatio = Math.max(0.9985, Math.min(1.0015, 1.0 + adj));
          this.resampleRatio = this.resampleRatio * 0.90 + targetRatio * 0.10;
          this.skewPpm = Math.round((this.resampleRatio - 1.0) * 1000000.0);
        }
      }
    }

    let ended = false;
    for (let i = startOutIdx; i < n; i++) {
      this.curGain += (this.targetGain - this.curGain) * 0.01;
      this.curSpatialGain += (this.spatialGain - this.curSpatialGain) * this.spatialRampCoef;
      if (this.readCursor >= this.totalFrames) {
        outL[i] = 0;
        if (outR) outR[i] = 0;
        ended = true;
        continue;
      }
      const curIdx = Math.floor(this.readCursor);
      if (!this.hasSample(curIdx)) {
        this.wasChunkMissing = true;
        this.lastOutL *= 0.88;
        this.lastOutR *= 0.88;
        outL[i] = this.lastOutL * this.curGain * this.curSpatialGain;
        if (outR) outR[i] = this.lastOutR * this.curGain * this.curSpatialGain;
        this.readCursor += this.resampleRatio;
        continue;
      }
      if (this.wasChunkMissing) {
        this.wasChunkMissing = false;
        this.fadeSamples = 64;
        this.fadeTotal = 64;
      }
      let l = this.hermite(true, this.readCursor);
      let r = this.hermite(false, this.readCursor);
      if (this.fadeSamples > 0) {
        const a = Math.max(0, Math.min(1, 1.0 - this.fadeSamples / Math.max(1, this.fadeTotal)));
        l *= a;
        r *= a;
        this.fadeSamples--;
      }
      this.lastOutL = l;
      this.lastOutR = r;
      let oL = l * this.curGain * this.curSpatialGain;
      let oR = r * this.curGain * this.curSpatialGain;
      if (!this.bypassLimiter) {
        const th = 0.90;
        const ceil = 0.966;
        const room = ceil - th;
        const axL = Math.abs(oL);
        if (axL > th) oL = (oL < 0 ? -1 : 1) * (th + room * Math.tanh((axL - th) / room));
        const axR = Math.abs(oR);
        if (axR > th) oR = (oR < 0 ? -1 : 1) * (th + room * Math.tanh((axR - th) / room));
      }
      const amp = Math.max(Math.abs(oL), Math.abs(oR));
      if (amp > this.peakLevel) this.peakLevel = amp;
      outL[i] = oL;
      if (outR) outR[i] = oR;
      this.readCursor += this.resampleRatio;
    }

    this.tickCount++;
    if (this.tickCount % 16 === 0 || ended) {
      const lvl = Math.min(1, this.peakLevel);
      this.peakLevel *= 0.55;
      this.port.postMessage({
        type: 'stats',
        trackGen: this.trackGen,
        cursor: this.readCursor,
        phaseErrorUs: this.phaseErrorUs,
        skewPpm: this.skewPpm,
        audioLevel: lvl,
        ended,
      });
    }
    return true;
  }
}
registerProcessor('duo-sync-music', DuoSyncMusicProcessor);
`;

export interface PlaySyncPcmOpts {
  url: string;
  trackId: string;
  title: string;
  artist: string;
  source: 'windows' | 'android';
  ext: string;
  formatBadge: string;
  startPositionMs: number;
  playLocal: boolean;
  broadcastRemote: boolean;
  volume: number;
  sendAudioBinary: (buf: ArrayBuffer) => void;
  sendControl: (payload: Record<string, unknown>) => void;
  onProgress: (telemetry: SyncMusicTelemetry) => void;
  onEnded: () => void;
}

export class SyncMusicEngine {
  private ctx: AudioContext | null = null;
  private workletNode: AudioWorkletNode | null = null;
  private workletLoaded = false;
  private perfToHostOffsetUs = 0;
  private calibrated = false;

  private trackGen = 0;
  private activeOpts: PlaySyncPcmOpts | null = null;
  private decodedL: Float32Array | null = null;
  private decodedR: Float32Array | null = null;
  private totalFrames = 0;
  private sampleRate = 48000;
  private syncOriginHostUs = 0;
  private startFrame = 0;
  private isPlaying = false;
  private currentCursorFrame = 0;
  private lastPhaseErrorUs = 0;
  private lastSkewPpm = 0;
  private lastDacLatencyMs = 0;
  private lastAudioLevel = 0;
  private smoothAnchorOffsetUs: number | null = null;

  private fetchAbort: AbortController | null = null;
  private streamTimer: number | null = null;
  private clockTimer: number | null = null;
  private nextTxFrame = 0;

  private calibratePerfClock(): void {
    const getHostMonoUs = window.duo?.getHostMonoUs;
    if (!getHostMonoUs) return;
    let bestSpanUs = Infinity;
    let bestOffset = 0;
    for (let i = 0; i < 8; i++) {
      const p0 = performance.now() * 1000;
      const h = getHostMonoUs();
      const p1 = performance.now() * 1000;
      const span = p1 - p0;
      if (span < bestSpanUs) {
        bestSpanUs = span;
        bestOffset = h - (p0 + p1) * 0.5;
      }
    }
    this.perfToHostOffsetUs = bestOffset;
    this.calibrated = true;
  }

  public hostNowUs(): number {
    if (!this.calibrated) this.calibratePerfClock();
    return performance.now() * 1000 + this.perfToHostOffsetUs;
  }

  private perfMsToHostUs(perfMs: number): number {
    if (!this.calibrated) this.calibratePerfClock();
    return perfMs * 1000 + this.perfToHostOffsetUs;
  }

  private async ensureContext(): Promise<void> {
    if (!this.ctx) {
      this.ctx = new AudioContext({ sampleRate: 48000, latencyHint: 'playback' });
    }
    if (this.ctx.state === 'suspended') {
      await this.ctx.resume();
    }
    if (!this.workletLoaded) {
      const blob = new Blob([SYNC_WORKLET_CODE], { type: 'application/javascript' });
      const url = URL.createObjectURL(blob);
      try {
        await this.ctx.audioWorklet.addModule(url);
      } finally {
        URL.revokeObjectURL(url);
      }
      this.workletLoaded = true;
    }
    if (!this.workletNode) {
      this.workletNode = new AudioWorkletNode(this.ctx, 'duo-sync-music', {
        numberOfInputs: 0,
        numberOfOutputs: 1,
        outputChannelCount: [2],
      });
      this.workletNode.connect(this.ctx.destination);
      this.workletNode.port.postMessage({
        type: 'spatial',
        ...this.lastSpatialParams,
      });
      this.workletNode.port.onmessage = (ev) => {
        const d = ev.data;
        if (!d || d.type !== 'stats' || d.trackGen !== this.trackGen) return;
        this.currentCursorFrame = d.cursor || 0;
        this.lastPhaseErrorUs = d.phaseErrorUs || 0;
        this.lastSkewPpm = d.skewPpm || 0;
        if (typeof d.audioLevel === 'number') this.lastAudioLevel = d.audioLevel;
        this.emitTelemetry();
        if (d.ended && this.isPlaying) {
          this.isPlaying = false;
          this.lastAudioLevel = 0;
          this.clearTimers();
          this.activeOpts?.onEnded();
        }
      };
    }
    this.startClockLoop();
  }

  private startClockLoop(): void {
    if (this.clockTimer !== null) return;
    this.pushClockSample();
    this.clockTimer = window.setInterval(() => {
      this.pushClockSample();
      if (this.isPlaying && !this.activeOpts?.playLocal && this.totalFrames > 0) {
        const elapsedUs = Math.max(0, this.hostNowUs() - this.syncOriginHostUs);
        this.currentCursorFrame = Math.min(this.totalFrames, this.startFrame + (elapsedUs * this.sampleRate) / 1000000);
        this.emitTelemetry();
        if (this.currentCursorFrame >= this.totalFrames) {
          this.isPlaying = false;
          this.clearTimers();
          this.activeOpts?.onEnded();
        }
      }
    }, 90);
  }

  private pushClockSample(): void {
    if (!this.ctx || !this.workletNode) return;
    const ts = typeof this.ctx.getOutputTimestamp === 'function' ? this.ctx.getOutputTimestamp() : null;
    const outputLatencySec = (this.ctx as unknown as { outputLatency?: number }).outputLatency || 0;
    const baseLatencySec = this.ctx.baseLatency || 0;
    if (
      ts &&
      typeof ts.contextTime === 'number' &&
      typeof ts.performanceTime === 'number' &&
      ts.contextTime > 0 &&
      ts.performanceTime > 0
    ) {
      // Anchor exact physical DAC time using matched (ts.contextTime, ts.performanceTime) pair + EMA smoothing
      // to eliminate 10ms WASAPI buffer step sawtooth!
      const rawAnchorOffsetUs = this.perfMsToHostUs(ts.performanceTime) - ts.contextTime * 1_000_000;
      if (this.smoothAnchorOffsetUs === null || Math.abs(rawAnchorOffsetUs - this.smoothAnchorOffsetUs) > 45_000) {
        this.smoothAnchorOffsetUs = rawAnchorOffsetUs;
      } else {
        this.smoothAnchorOffsetUs = this.smoothAnchorOffsetUs * 0.92 + rawAnchorOffsetUs * 0.08;
      }
      const pipeSec = Math.max(0, this.ctx.currentTime - ts.contextTime);
      this.lastDacLatencyMs = Math.round(pipeSec * 1000 * 10) / 10;
      const smoothDacHostUsAtContext0 = this.smoothAnchorOffsetUs;
      this.workletNode.port.postMessage({
        type: 'clock',
        contextTime: 0,
        dacHostUs: smoothDacHostUsAtContext0,
        pipelineLatencyUs: 0,
      });
    } else {
      const estSec = Math.max(0.015, outputLatencySec + baseLatencySec);
      this.lastDacLatencyMs = Math.round(estSec * 1000 * 10) / 10;
      this.workletNode.port.postMessage({
        type: 'clock',
        contextTime: this.ctx.currentTime,
        dacHostUs: this.hostNowUs(),
        pipelineLatencyUs: Math.round(estSec * 1_000_000),
      });
    }
  }

  private emitTelemetry(): void {
    if (!this.activeOpts) return;
    this.activeOpts.onProgress({
      active: true,
      playing: this.isPlaying,
      trackGen: this.trackGen,
      positionSec: this.currentCursorFrame / this.sampleRate,
      durationSec: this.totalFrames / this.sampleRate,
      phaseErrorUs: this.lastPhaseErrorUs,
      skewPpm: this.lastSkewPpm,
      dacLatencyMs: this.lastDacLatencyMs,
      audioLevel: this.isPlaying ? this.lastAudioLevel : 0,
    });
  }

  /**
   * Decodes ANY audio stream to canonical 48kHz stereo PCM and orchestrates sample-accurate
   * simultaneous beat-1 presentation across Windows (AudioWorklet) & all Androids (AudioTrack+AudioTimestamp).
   * Returns false if Chromium decodeAudioData cannot decode the codec (caller gracefully falls back).
   */
  public async playTrack(opts: PlaySyncPcmOpts): Promise<boolean> {
    this.stopInternal(false);
    this.activeOpts = opts;
    this.calibratePerfClock();
    await this.ensureContext();

    const myGen = ++this.trackGen;
    const ac = new AbortController();
    this.fetchAbort = ac;

    try {
      const resp = await fetch(opts.url, { signal: ac.signal });
      if (!resp.ok) return false;
      const arrBuf = await resp.arrayBuffer();
      if (myGen !== this.trackGen || ac.signal.aborted) return true;

      const audioBuf = await this.ctx!.decodeAudioData(arrBuf);
      if (myGen !== this.trackGen || ac.signal.aborted) return true;

      this.sampleRate = audioBuf.sampleRate || 48000;
      this.totalFrames = audioBuf.length;
      this.decodedL = audioBuf.getChannelData(0);
      this.decodedR = audioBuf.numberOfChannels > 1 ? audioBuf.getChannelData(1) : this.decodedL;

      const startFrame = Math.min(this.totalFrames, Math.max(0, Math.round((opts.startPositionMs / 1000) * this.sampleRate)));
      const leadUs = opts.broadcastRemote ? 550_000 : 120_000;
      const syncOriginHostUs = Math.round(this.hostNowUs() + leadUs);

      this.startFrame = startFrame;
      this.syncOriginHostUs = syncOriginHostUs;
      this.currentCursorFrame = startFrame;
      this.nextTxFrame = startFrame;
      this.isPlaying = true;

      // Push initial start message & PCM chunks to Windows Worklet (always restore latest spatial params!)
      this.workletNode?.port.postMessage({ type: 'gain', gain: opts.volume });
      this.workletNode?.port.postMessage({
        type: 'spatial',
        ...this.lastSpatialParams,
      });
      this.workletNode?.port.postMessage({
        type: 'start',
        trackGen: myGen,
        sampleRate: this.sampleRate,
        syncOriginHostUs,
        startFrame,
        totalFrames: this.totalFrames,
        playLocal: opts.playLocal,
      });
      this.uploadChunksToWorklet(myGen);
      this.pushClockSample();

      // Announce sample-accurate session to Android peers BEFORE bursting DUOS PCM packets
      if (opts.broadcastRemote) {
        opts.sendControl({
          type: 'music_sync_pcm_start',
          trackGen: myGen,
          trackId: opts.trackId,
          title: opts.title,
          artist: opts.artist,
          source: opts.source,
          ext: opts.ext,
          formatBadge: opts.formatBadge,
          sampleRate: this.sampleRate,
          channels: 2,
          startFrame,
          totalFrames: this.totalFrames,
          durationMs: Math.round((this.totalFrames * 1000) / this.sampleRate),
          syncOriginHostUs,
          volume: opts.volume,
          broadcast: true,
        });
        this.startPcmStreamer(myGen);
      }

      this.emitTelemetry();
      return true;
    } catch {
      return false;
    }
  }

  private uploadChunksToWorklet(gen: number): void {
    if (!this.workletNode || !this.decodedL || !this.decodedR) return;
    const chunkSize = 48000;
    const total = this.totalFrames;
    const chL = this.decodedL;
    const chR = this.decodedR;
    // Transfer copies in 1s blocks so Worklet never drops playback during decode GC
    let cIdx = Math.floor(this.startFrame / chunkSize);
    const maxChunks = Math.ceil(total / chunkSize);

    const pushBatch = (fromIdx: number, count: number) => {
      if (gen !== this.trackGen || !this.workletNode) return;
      const end = Math.min(maxChunks, fromIdx + count);
      for (let idx = fromIdx; idx < end; idx++) {
        const s = idx * chunkSize;
        const e = Math.min(total, s + chunkSize);
        const sliceL = chL.slice(s, e);
        const sliceR = chR.slice(s, e);
        this.workletNode.port.postMessage(
          { type: 'chunk', trackGen: gen, chunkIdx: idx, l: sliceL.buffer, r: sliceR.buffer },
          [sliceL.buffer, sliceR.buffer]
        );
      }
    };

    // Push first 12 seconds immediately, remaining chunks progressively in background
    pushBatch(cIdx, 12);
    cIdx += 12;
    const stepBg = () => {
      if (gen !== this.trackGen || cIdx >= maxChunks) return;
      pushBatch(cIdx, 16);
      cIdx += 16;
      if (cIdx < maxChunks) window.setTimeout(stepBg, 60);
    };
    if (cIdx < maxChunks) window.setTimeout(stepBg, 30);
  }

  private startPcmStreamer(gen: number): void {
    if (this.streamTimer !== null) {
      window.clearInterval(this.streamTimer);
      this.streamTimer = null;
    }
    const packetFrames = 960; // 20ms @ 48kHz stereo Int16 (3840 bytes)
    const pump = () => {
      if (gen !== this.trackGen || !this.isPlaying || !this.activeOpts?.broadcastRemote) return;
      if (!this.decodedL || !this.decodedR) return;
      // Keep up to +1.8s ahead buffered on Android receivers (absorbs Wi-Fi spikes cleanly)
      const elapsedSec = Math.max(0, (this.hostNowUs() - this.syncOriginHostUs) / 1_000_000);
      const targetSendAheadFrame = Math.min(
        this.totalFrames,
        Math.round(this.startFrame + (elapsedSec + 1.8) * this.sampleRate)
      );
      let sent = 0;
      while (this.nextTxFrame < targetSendAheadFrame && sent < 18) {
        const end = Math.min(this.totalFrames, this.nextTxFrame + packetFrames);
        const count = end - this.nextTxFrame;
        if (count <= 0) break;
        const pcm16 = new Int16Array(count * 2);
        const L = this.decodedL;
        const R = this.decodedR;
        const base = this.nextTxFrame;
        for (let i = 0; i < count; i++) {
          const sl = Math.max(-1, Math.min(1, L[base + i]));
          const sr = Math.max(-1, Math.min(1, R[base + i]));
          pcm16[i * 2] = (sl * 32767) | 0;
          pcm16[i * 2 + 1] = (sr * 32767) | 0;
        }
        const targetHostUs = Math.round(
          this.syncOriginHostUs + ((this.nextTxFrame - this.startFrame) * 1_000_000) / this.sampleRate
        );
        const pkt = packSyncAudioFrame(gen, this.sampleRate, 2, this.nextTxFrame, targetHostUs, pcm16);
        this.activeOpts.sendAudioBinary(pkt);
        this.nextTxFrame = end;
        sent++;
      }
    };

    pump();
    this.streamTimer = window.setInterval(pump, 40);
  }

  public seekTo(sec: number): void {
    if (!this.activeOpts || !this.decodedL) return;
    const frame = Math.min(this.totalFrames, Math.max(0, Math.round(sec * this.sampleRate)));
    this.rescheduleFromFrame(frame, this.isPlaying);
  }

  public pause(): void {
    if (!this.activeOpts || !this.isPlaying) return;
    this.isPlaying = false;
    if (this.streamTimer !== null) {
      window.clearInterval(this.streamTimer);
      this.streamTimer = null;
    }
    this.workletNode?.port.postMessage({ type: 'play_local', playLocal: false });
    if (this.activeOpts.broadcastRemote) {
      this.activeOpts.sendControl({
        type: 'music_sync_pcm_pause',
        trackGen: this.trackGen,
        positionMs: Math.round((this.currentCursorFrame * 1000) / this.sampleRate),
        broadcast: true,
      });
    }
    this.emitTelemetry();
  }

  public resume(): void {
    if (!this.activeOpts || !this.decodedL) return;
    const resumeFrame = Math.min(this.totalFrames, Math.max(0, Math.round(this.currentCursorFrame)));
    this.rescheduleFromFrame(resumeFrame, true);
  }

  private rescheduleFromFrame(frame: number, shouldPlay: boolean, forceHardLock = false): void {
    if (!this.activeOpts || !this.decodedL) return;
    const myGen = ++this.trackGen;
    const leadUs = this.activeOpts.broadcastRemote ? (forceHardLock ? 380_000 : 320_000) : 80_000;
    const syncOriginHostUs = Math.round(this.hostNowUs() + leadUs);
    this.startFrame = frame;
    this.currentCursorFrame = frame;
    this.nextTxFrame = frame;
    this.syncOriginHostUs = syncOriginHostUs;
    this.isPlaying = shouldPlay;

    if (!shouldPlay) {
      this.workletNode?.port.postMessage({ type: 'play_local', playLocal: false });
      this.emitTelemetry();
      return;
    }

    this.workletNode?.port.postMessage({
      type: 'spatial',
      ...this.lastSpatialParams,
    });
    this.workletNode?.port.postMessage({
      type: 'start',
      trackGen: myGen,
      sampleRate: this.sampleRate,
      syncOriginHostUs,
      startFrame: frame,
      totalFrames: this.totalFrames,
      playLocal: this.activeOpts.playLocal,
    });
    this.uploadChunksToWorklet(myGen);
    this.pushClockSample();

    if (this.activeOpts.broadcastRemote) {
      this.activeOpts.sendControl({
        type: 'music_sync_pcm_start',
        trackGen: myGen,
        trackId: this.activeOpts.trackId,
        title: this.activeOpts.title,
        artist: this.activeOpts.artist,
        source: this.activeOpts.source,
        ext: this.activeOpts.ext,
        formatBadge: this.activeOpts.formatBadge,
        sampleRate: this.sampleRate,
        channels: 2,
        startFrame: frame,
        totalFrames: this.totalFrames,
        durationMs: Math.round((this.totalFrames * 1000) / this.sampleRate),
        syncOriginHostUs,
        volume: this.activeOpts.volume,
        forceHardLock,
        broadcast: true,
      });
      this.startPcmStreamer(myGen);
    }
    this.emitTelemetry();
  }

  /**
   * "All Sync": refreshes host/peer microsecond PTP clocks, re-applies spatial delays,
   * and atomically re-locks EVERY speaker (Windows + all Androids) onto one shared future sample timestamp,
   * eliminating drift and echo without restarting the track.
   */
  public async allSyncResync(opts: {
    onBurstPtp: () => void;
    onPushSpatial: () => void;
  }): Promise<{ ok: boolean; resyncedAtSec: number }> {
    this.calibratePerfClock();
    opts.onBurstPtp();
    this.pushClockSample();
    opts.onPushSpatial();
    await new Promise((r) => setTimeout(r, 240));
    this.calibratePerfClock();
    this.pushClockSample();
    if (!this.activeOpts || !this.decodedL) return { ok: false, resyncedAtSec: 0 };
    const targetFrame = Math.min(this.totalFrames, Math.max(0, Math.round(this.currentCursorFrame)));
    if (this.isPlaying) {
      this.rescheduleFromFrame(targetFrame, true, true);
    }
    return { ok: true, resyncedAtSec: targetFrame / Math.max(1, this.sampleRate) };
  }

  public setVolume(v: number): void {
    const clamped = Math.max(0, Math.min(1, v));
    if (this.activeOpts) this.activeOpts.volume = clamped;
    this.workletNode?.port.postMessage({ type: 'gain', gain: clamped });
  }

  private lastSpatialParams: { linearGain: number; totalDelayMs: number; gainRampMs: number; bypassLimiter: boolean } = {
    linearGain: 1.0,
    totalDelayMs: 0,
    gainRampMs: 35,
    bypassLimiter: false,
  };

  public setSpatialParams(opts: {
    linearGain?: number;
    totalDelayMs?: number;
    gainRampMs?: number;
    bypassLimiter?: boolean;
  }): void {
    if (typeof opts.linearGain === 'number' && Number.isFinite(opts.linearGain)) {
      this.lastSpatialParams.linearGain = Math.max(0, Math.min(8, opts.linearGain));
    }
    if (typeof opts.totalDelayMs === 'number' && Number.isFinite(opts.totalDelayMs)) {
      this.lastSpatialParams.totalDelayMs = Math.max(0, opts.totalDelayMs);
    }
    if (typeof opts.gainRampMs === 'number' && Number.isFinite(opts.gainRampMs)) {
      this.lastSpatialParams.gainRampMs = Math.max(20, Math.min(50, opts.gainRampMs));
    }
    if (typeof opts.bypassLimiter === 'boolean') {
      this.lastSpatialParams.bypassLimiter = opts.bypassLimiter;
    }
    this.workletNode?.port.postMessage({
      type: 'spatial',
      ...this.lastSpatialParams,
    });
  }

  public getAudioContext(): AudioContext | null {
    return this.ctx;
  }

  /**
   * Schedules a calibration sine sweep through the EXACT SAME DuoSyncMusicProcessor AudioWorklet
   * used by real music playback so getOutputTimestamp() WASAPI latency compensation matches
   * Android's SampleAccurateAudioEngine timeline (eliminating the ~136 ms raw BufferSource offset).
   */
  public async playScheduledSweep(opts: {
    samples: Float32Array;
    sampleRate: number;
    scheduledStartHostUs: number;
    bypassLimiter?: boolean;
  }): Promise<void> {
    this.calibratePerfClock();
    await this.ensureContext();
    if (!this.ctx || !this.workletNode) return;
    if (this.smoothAnchorOffsetUs === null) {
      this.pushClockSample();
      await new Promise((r) => setTimeout(r, 120));
    }
    this.pushClockSample();

    const sweepGen = ++this.trackGen;
    const totalFrames = opts.samples.length;
    const chunkFrames = 48000;

    this.workletNode.port.postMessage({ type: 'gain', gain: 1.0 });
    this.workletNode.port.postMessage({
      type: 'spatial',
      linearGain: 1.0,
      totalDelayMs: 0,
      gainRampMs: 20,
      bypassLimiter: Boolean(opts.bypassLimiter),
    });
    this.workletNode.port.postMessage({
      type: 'start',
      trackGen: sweepGen,
      sampleRate: opts.sampleRate || 48000,
      syncOriginHostUs: opts.scheduledStartHostUs,
      startFrame: 0,
      totalFrames,
      playLocal: true,
    });

    for (let offset = 0, cIdx = 0; offset < totalFrames; offset += chunkFrames, cIdx++) {
      const end = Math.min(totalFrames, offset + chunkFrames);
      const sliceL = opts.samples.slice(offset, end);
      const sliceR = opts.samples.slice(offset, end);
      this.workletNode.port.postMessage(
        { type: 'chunk', trackGen: sweepGen, chunkIdx: cIdx, l: sliceL.buffer, r: sliceR.buffer },
        [sliceL.buffer, sliceR.buffer]
      );
    }
  }

  public setOutputRouting(playLocal: boolean, broadcastRemote: boolean): void {
    if (!this.activeOpts) return;
    const prevRemote = this.activeOpts.broadcastRemote;
    this.activeOpts.playLocal = playLocal;
    this.activeOpts.broadcastRemote = broadcastRemote;
    if (this.isPlaying) {
      this.workletNode?.port.postMessage({ type: 'play_local', playLocal });
      if (broadcastRemote && !prevRemote) {
        this.rescheduleFromFrame(Math.round(this.currentCursorFrame), true);
      } else if (!broadcastRemote && prevRemote) {
        if (this.streamTimer !== null) {
          window.clearInterval(this.streamTimer);
          this.streamTimer = null;
        }
        this.activeOpts.sendControl({ type: 'music_sync_pcm_pause', trackGen: this.trackGen, broadcast: true });
      }
    }
  }

  public hasLoadedTrack(trackId?: string): boolean {
    return Boolean(this.decodedL && (!trackId || this.activeOpts?.trackId === trackId));
  }

  public stop(): void {
    this.stopInternal(true);
  }

  private clearTimers(): void {
    if (this.streamTimer !== null) {
      window.clearInterval(this.streamTimer);
      this.streamTimer = null;
    }
  }

  private stopInternal(notifyPeers: boolean): void {
    this.trackGen++;
    this.fetchAbort?.abort();
    this.fetchAbort = null;
    this.clearTimers();
    this.isPlaying = false;
    this.decodedL = null;
    this.decodedR = null;
    this.workletNode?.port.postMessage({ type: 'stop' });
    if (notifyPeers && this.activeOpts?.broadcastRemote) {
      this.activeOpts.sendControl({ type: 'music_sync_pcm_pause', trackGen: this.trackGen, broadcast: true });
    }
  }

  public dispose(): void {
    this.stopInternal(false);
    if (this.clockTimer !== null) {
      window.clearInterval(this.clockTimer);
      this.clockTimer = null;
    }
    try { this.workletNode?.disconnect(); } catch { /* ignore */ }
    try { void this.ctx?.close(); } catch { /* ignore */ }
    this.workletNode = null;
    this.ctx = null;
  }
}
