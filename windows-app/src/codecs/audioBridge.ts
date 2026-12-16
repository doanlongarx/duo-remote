import { packAudioFrame, unpackAudioFrame } from './h264Utils';

const CAPTURE_WORKLET_CODE = `
class DuoPcmCaptureProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.bufSize = 480; // 10ms @ 48kHz
    this.left = new Float32Array(this.bufSize);
    this.right = new Float32Array(this.bufSize);
    this.pos = 0;
  }
  process(inputs) {
    const input = inputs[0];
    if (!input || input.length === 0) return true;
    const ch0 = input[0];
    const ch1 = input.length > 1 ? input[1] : input[0];
    for (let i = 0; i < ch0.length; i++) {
      this.left[this.pos] = ch0[i];
      this.right[this.pos] = ch1[i];
      this.pos++;
      if (this.pos >= this.bufSize) {
        const pcm16 = new Int16Array(this.bufSize * 2);
        let peak = 0;
        for (let k = 0; k < this.bufSize; k++) {
          const l = Math.max(-1, Math.min(1, this.left[k]));
          const r = Math.max(-1, Math.min(1, this.right[k]));
          const abs = Math.max(Math.abs(l), Math.abs(r));
          if (abs > peak) peak = abs;
          pcm16[k * 2] = l < 0 ? l * 0x8000 : l * 0x7fff;
          pcm16[k * 2 + 1] = r < 0 ? r * 0x8000 : r * 0x7fff;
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
    this.capacity = 48000; // 1s stereo ring
    this.ringL = new Float32Array(this.capacity);
    this.ringR = new Float32Array(this.capacity);
    this.readIdx = 0;
    this.writeIdx = 0;
    this.available = 0;
    this.maxLatencySamples = 2880; // 60ms hard cap for ultra-low latency
    this.gain = 1.0;

    this.port.onmessage = (ev) => {
      const msg = ev.data;
      if (typeof msg.gain === 'number') {
        this.gain = msg.gain;
        return;
      }
      if (msg.pcm) {
        const pcm16 = new Int16Array(msg.pcm);
        const frames = pcm16.length >> 1;
        if (this.available + frames > this.maxLatencySamples) {
          // Drop stale samples to keep latency minimal
          const skip = this.available + frames - 960;
          if (skip > 0 && skip <= this.available) {
            this.readIdx = (this.readIdx + skip) % this.capacity;
            this.available -= skip;
          }
        }
        for (let i = 0; i < frames; i++) {
          this.ringL[this.writeIdx] = pcm16[i * 2] / 32768;
          this.ringR[this.writeIdx] = pcm16[i * 2 + 1] / 32768;
          this.writeIdx = (this.writeIdx + 1) % this.capacity;
        }
        this.available = Math.min(this.capacity, this.available + frames);
      }
    };
  }
  process(_inputs, outputs) {
    const out = outputs[0];
    if (!out || out.length === 0) return true;
    const outL = out[0];
    const outR = out.length > 1 ? out[1] : null;
    for (let i = 0; i < outL.length; i++) {
      if (this.available > 0) {
        outL[i] = this.ringL[this.readIdx] * this.gain;
        if (outR) outR[i] = this.ringR[this.readIdx] * this.gain;
        this.readIdx = (this.readIdx + 1) % this.capacity;
        this.available--;
      } else {
        outL[i] = 0;
        if (outR) outR[i] = 0;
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

  private playbackCtx: AudioContext | null = null;
  private playbackNode: AudioWorkletNode | null = null;
  private playbackReady = false;
  private playbackVolume = 1.0;

  public async startCapture(
    sendBinary: (buf: ArrayBuffer) => void,
    onLevel?: (level: number) => void,
    existingAudioTrack?: MediaStreamTrack | null
  ): Promise<void> {
    this.stopCapture();

    let track = existingAudioTrack || null;
    if (!track) {
      const media = await navigator.mediaDevices.getDisplayMedia({
        video: { width: { ideal: 64 }, height: { ideal: 64 }, frameRate: { ideal: 1 } },
        audio: true,
      });
      // Immediately stop dummy video track; keep WASAPI loopback audio!
      for (const vt of media.getVideoTracks()) vt.stop();
      track = media.getAudioTracks()[0] || null;
      this.captureStream = media;
    }

    if (!track) {
      throw new Error('Windows loopback audio track not available');
    }

    const ctx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    this.captureCtx = ctx;
    const blobUrl = URL.createObjectURL(new Blob([CAPTURE_WORKLET_CODE], { type: 'application/javascript' }));
    try {
      await ctx.audioWorklet.addModule(blobUrl);
    } finally {
      URL.revokeObjectURL(blobUrl);
    }

    const source = ctx.createMediaStreamSource(new MediaStream([track]));
    const node = new AudioWorkletNode(ctx, 'duo-pcm-capture', { channelCount: 2 });
    this.captureNode = node;

    node.port.onmessage = (ev) => {
      const { pcm, peak } = ev.data as { pcm: ArrayBuffer; peak: number };
      onLevel?.(peak);
      const packet = packAudioFrame(new Int16Array(pcm), 48000, 2, performance.now() * 1000, true);
      sendBinary(packet);
    };

    source.connect(node);
    // Keep graph alive silently
    const silentGain = ctx.createGain();
    silentGain.gain.value = 0;
    node.connect(silentGain);
    silentGain.connect(ctx.destination);
    await ctx.resume();
  }

  public stopCapture(): void {
    try {
      this.captureNode?.disconnect();
    } catch {
      // ignore
    }
    this.captureNode = null;
    if (this.captureCtx) {
      void this.captureCtx.close();
      this.captureCtx = null;
    }
    if (this.captureStream) {
      for (const t of this.captureStream.getTracks()) t.stop();
      this.captureStream = null;
    }
  }

  public async ensurePlaybackReady(): Promise<void> {
    if (this.playbackReady && this.playbackCtx) {
      if (this.playbackCtx.state === 'suspended') await this.playbackCtx.resume();
      return;
    }
    const ctx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    this.playbackCtx = ctx;
    const blobUrl = URL.createObjectURL(new Blob([PLAYBACK_WORKLET_CODE], { type: 'application/javascript' }));
    try {
      await ctx.audioWorklet.addModule(blobUrl);
    } finally {
      URL.revokeObjectURL(blobUrl);
    }
    const node = new AudioWorkletNode(ctx, 'duo-pcm-playback', {
      outputChannelCount: [2],
    });
    node.connect(ctx.destination);
    node.port.postMessage({ gain: this.playbackVolume });
    this.playbackNode = node;
    this.playbackReady = true;
    await ctx.resume();
  }

  public setPlaybackVolume(volume: number): void {
    this.playbackVolume = Math.max(0, Math.min(1, volume));
    this.playbackNode?.port.postMessage({ gain: this.playbackVolume });
  }

  public async handleIncomingAudio(buffer: ArrayBuffer, onLevel?: (level: number) => void): Promise<void> {
    const packet = unpackAudioFrame(buffer);
    if (!packet) return;
    // Ignore frames going Win -> Android
    if (packet.flags === 1) return;

    if (!this.playbackReady) {
      await this.ensurePlaybackReady();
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

  public stopPlayback(): void {
    this.playbackReady = false;
    try {
      this.playbackNode?.disconnect();
    } catch {
      // ignore
    }
    this.playbackNode = null;
    if (this.playbackCtx) {
      void this.playbackCtx.close();
      this.playbackCtx = null;
    }
  }
}
