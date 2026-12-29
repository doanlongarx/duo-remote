export const VIDEO_MAGIC = 0x44554f56; // "DUOV"
export const AUDIO_MAGIC = 0x44554f41; // "DUOA"
export const SYNC_AUDIO_MAGIC = 0x44554f53; // "DUOS" (sample-accurate multi-room PCM)

export const VIDEO_FLAG_KEYFRAME = 0x01;
export const VIDEO_FLAG_CONFIG = 0x02;
export const VIDEO_FLAG_WIN_TO_AND = 0x04;

export interface DecodedVideoPacket {
  flags: number;
  codec: number;
  width: number;
  height: number;
  seq: number;
  timestampUs: number;
  payload: Uint8Array;
}

export interface DecodedAudioPacket {
  flags: number;
  channels: number;
  sampleRate: number;
  timestampUs: number;
  pcmBytes: Uint8Array;
}

export function packVideoFrame(
  payload: Uint8Array,
  width: number,
  height: number,
  seq: number,
  timestampUs: number,
  flags: number
): ArrayBuffer {
  const out = new ArrayBuffer(20 + payload.byteLength);
  const view = new DataView(out);
  view.setUint32(0, VIDEO_MAGIC, false);
  view.setUint8(4, flags);
  view.setUint8(5, 1); // H.264 Annex-B
  view.setUint16(6, width, false);
  view.setUint16(8, height, false);
  view.setUint16(10, seq & 0xffff, false);
  view.setBigInt64(12, BigInt(Math.max(0, Math.round(timestampUs))), false);
  new Uint8Array(out, 20).set(payload);
  return out;
}

export function unpackVideoFrame(buffer: ArrayBuffer): DecodedVideoPacket | null {
  if (buffer.byteLength <= 20) return null;
  const view = new DataView(buffer);
  if (view.getUint32(0, false) !== VIDEO_MAGIC) return null;
  return {
    flags: view.getUint8(4),
    codec: view.getUint8(5),
    width: view.getUint16(6, false),
    height: view.getUint16(8, false),
    seq: view.getUint16(10, false),
    timestampUs: Number(view.getBigInt64(12, false)),
    payload: new Uint8Array(buffer, 20),
  };
}

export function packAudioFrame(
  pcm16: Int16Array,
  sampleRate: number,
  channels: number,
  timestampUs: number,
  winToAnd: boolean
): ArrayBuffer {
  const byteLen = pcm16.byteLength;
  const out = new ArrayBuffer(16 + byteLen);
  const view = new DataView(out);
  view.setUint32(0, AUDIO_MAGIC, false);
  view.setUint8(4, winToAnd ? 1 : 0);
  view.setUint8(5, channels);
  view.setUint16(6, sampleRate, false);
  view.setBigInt64(8, BigInt(Math.max(0, Math.round(timestampUs))), false);
  new Uint8Array(out, 16).set(new Uint8Array(pcm16.buffer, pcm16.byteOffset, pcm16.byteLength));
  return out;
}

export function unpackAudioFrame(buffer: ArrayBuffer): DecodedAudioPacket | null {
  if (buffer.byteLength <= 16) return null;
  const view = new DataView(buffer);
  if (view.getUint32(0, false) !== AUDIO_MAGIC) return null;
  return {
    flags: view.getUint8(4),
    channels: view.getUint8(5),
    sampleRate: view.getUint16(6, false),
    timestampUs: Number(view.getBigInt64(8, false)),
    pcmBytes: new Uint8Array(buffer, 16),
  };
}

export function packSyncAudioFrame(
  trackGen: number,
  sampleRate: number,
  channels: number,
  frameIndex: number,
  targetHostUs: number,
  pcm16: Int16Array
): ArrayBuffer {
  const out = new ArrayBuffer(32 + pcm16.byteLength);
  const view = new DataView(out);
  view.setUint32(0, SYNC_AUDIO_MAGIC, false);
  view.setUint32(4, trackGen >>> 0, false);
  view.setUint32(8, sampleRate >>> 0, false);
  view.setUint32(12, channels >>> 0, false);
  view.setBigInt64(16, BigInt(Math.max(0, Math.round(frameIndex))), false);
  view.setBigInt64(24, BigInt(Math.max(0, Math.round(targetHostUs))), false);
  new Uint8Array(out, 32).set(new Uint8Array(pcm16.buffer, pcm16.byteOffset, pcm16.byteLength));
  return out;
}

export interface AnnexBNal {
  type: number;
  start: number;
  end: number;
  nalStart: number;
  data: Uint8Array;
}

export function splitAnnexBNals(buf: Uint8Array): AnnexBNal[] {
  const nals: AnnexBNal[] = [];
  const len = buf.length;
  let i = 0;

  const findStartCode = (from: number): { pos: number; scLen: number } | null => {
    for (let j = from; j + 2 < len; j++) {
      if (buf[j] === 0 && buf[j + 1] === 0) {
        if (buf[j + 2] === 1) return { pos: j, scLen: 3 };
        if (j + 3 < len && buf[j + 2] === 0 && buf[j + 3] === 1) return { pos: j, scLen: 4 };
      }
    }
    return null;
  };

  let cur = findStartCode(0);
  while (cur) {
    const next = findStartCode(cur.pos + cur.scLen);
    const end = next ? next.pos : len;
    const nalStart = cur.pos + cur.scLen;
    if (nalStart < end) {
      const type = buf[nalStart] & 0x1f;
      nals.push({
        type,
        start: cur.pos,
        end,
        nalStart,
        data: buf.subarray(cur.pos, end),
      });
    }
    cur = next;
    i++;
    if (i > 64) break;
  }
  return nals;
}

export function extractCodecFromSps(buf: Uint8Array): string | null {
  const nals = splitAnnexBNals(buf);
  for (const nal of nals) {
    if (nal.type === 7 && nal.nalStart + 3 < nal.end) {
      const profile = buf[nal.nalStart + 1];
      const compat = buf[nal.nalStart + 2];
      const level = buf[nal.nalStart + 3];
      const hex = (n: number) => n.toString(16).padStart(2, '0');
      return `avc1.${hex(profile)}${hex(compat)}${hex(level)}`;
    }
  }
  return null;
}

export function containsSpsOrPps(buf: Uint8Array): boolean {
  const nals = splitAnnexBNals(buf);
  return nals.some((n) => n.type === 7 || n.type === 8);
}

export function extractSpsPps(buf: Uint8Array): Uint8Array | null {
  const nals = splitAnnexBNals(buf).filter((n) => n.type === 7 || n.type === 8);
  if (nals.length === 0) return null;
  let total = 0;
  for (const n of nals) total += n.data.byteLength;
  const out = new Uint8Array(total);
  let off = 0;
  for (const n of nals) {
    out.set(n.data, off);
    off += n.data.byteLength;
  }
  return out;
}

export function containsIdr(buf: Uint8Array): boolean {
  const nals = splitAnnexBNals(buf);
  return nals.some((n) => n.type === 5);
}

export function concatUint8(a: Uint8Array, b: Uint8Array): Uint8Array {
  const out = new Uint8Array(a.byteLength + b.byteLength);
  out.set(a, 0);
  out.set(b, a.byteLength);
  return out;
}

export function alignEven(n: number, min = 320, max = 3840): number {
  const clamped = Math.max(min, Math.min(max, Math.round(n)));
  return clamped - (clamped % 2);
}

/**
 * Aligns a dimension to a 16-pixel H.264 macroblock boundary (floor) so every hardware encoder
 * (NVIDIA NVENC / Intel QuickSync / MediaFoundation) and Android OEM decoder (Huawei Kirin,
 * Samsung Exynos, Xiaomi/MediaTek, Amlogic, Qualcomm) stays within standard H.264 level limits
 * (e.g. 1920x1080 -> 1920x1072 instead of spilling over 1080p to 1920x1088 and forcing SW H.264!).
 */
export function align16(n: number, min = 240, max = 3840): number {
  const clamped = Math.max(min, Math.min(max, Math.round(n)));
  const aligned = Math.floor(clamped / 16) * 16;
  return aligned >= min ? aligned : Math.ceil(min / 16) * 16;
}

export interface AdaptiveScaleInput {
  scaleIdx: number;
  maxScaleIdx: number;
  capturedFps: number;
  effectiveFps: number;
  droppedCaptureFrames: number;
  backpressureDrops: number;
  targetMinFps: number;
  lowFpsStreak: number;
  highFpsStreak: number;
  cooldownOk: boolean;
}

export interface AdaptiveScaleDecision {
  nextScaleIdx: number;
  lowFpsStreak: number;
  highFpsStreak: number;
}

/**
 * Congestion-aware adaptive resolution controller:
 * - NEVER downscales merely because the Windows desktop is static/idle (low capture FPS).
 * - Steps down ONLY when capture is actively delivering >= targetMinFps and output FPS lags,
 *   OR when the encoder/WebSocket queue actually drops frames due to CPU/network congestion.
 * - Recovers cleanly back toward native 100% resolution once congestion clears.
 */
export function decideAdaptiveScaleStep(input: AdaptiveScaleInput): AdaptiveScaleDecision {
  if (!input.cooldownOk) {
    return {
      nextScaleIdx: input.scaleIdx,
      lowFpsStreak: input.lowFpsStreak,
      highFpsStreak: input.highFpsStreak,
    };
  }
  const minTarget = input.targetMinFps > 0 ? input.targetMinFps : 20;
  const desktopMoving = input.capturedFps >= minTarget;
  const queueCongested = input.droppedCaptureFrames >= 4 || input.backpressureDrops >= 2;
  const fpsLagging = desktopMoving && input.effectiveFps > 0 && input.effectiveFps < minTarget;

  if (queueCongested || fpsLagging) {
    const nextLow = input.lowFpsStreak + 1;
    if (nextLow >= 3 && input.scaleIdx < input.maxScaleIdx) {
      return {
        nextScaleIdx: input.scaleIdx + 1,
        lowFpsStreak: 0,
        highFpsStreak: 0,
      };
    }
    return {
      nextScaleIdx: input.scaleIdx,
      lowFpsStreak: nextLow,
      highFpsStreak: 0,
    };
  }

  const recoverThreshold = Math.max(minTarget + 8, Math.round(minTarget * 1.35));
  const cleanHeadroom =
    !queueCongested &&
    ((desktopMoving && input.effectiveFps >= recoverThreshold) || (!desktopMoving && input.scaleIdx > 0));
  if (cleanHeadroom && input.scaleIdx > 0) {
    const nextHigh = input.highFpsStreak + 1;
    if (nextHigh >= 6) {
      return {
        nextScaleIdx: input.scaleIdx - 1,
        lowFpsStreak: 0,
        highFpsStreak: 0,
      };
    }
    return {
      nextScaleIdx: input.scaleIdx,
      lowFpsStreak: 0,
      highFpsStreak: nextHigh,
    };
  }

  return {
    nextScaleIdx: input.scaleIdx,
    lowFpsStreak: 0,
    highFpsStreak: 0,
  };
}

/**
 * Scales (srcW x srcH) so the longest edge is <= maxLong, strictly preserving exact aspect ratio
 * across ALL orientations & screen shapes (16:9, 16:10, 10:16, 4:3, 1:1, 19.5:9, 20:9, 21:9, 32:9)
 * and aligning both edges to 16-pixel H.264 macroblock boundaries.
 */
export function fitAspectAligned16(
  srcW: number,
  srcH: number,
  maxLong: number,
  minEdge = 240,
  maxEdge = 3840
): { width: number; height: number } {
  const safeW = Math.max(minEdge, Math.round(srcW || 1920));
  const safeH = Math.max(minEdge, Math.round(srcH || 1080));
  const cap = Math.max(minEdge, Math.min(maxEdge, Math.round(maxLong)));
  const aspect = safeW / safeH;
  if (safeW >= safeH) {
    const width = align16(Math.min(safeW, cap), minEdge, maxEdge);
    const height = align16(Math.round(width / aspect), minEdge, maxEdge);
    return { width, height };
  } else {
    const height = align16(Math.min(safeH, cap), minEdge, maxEdge);
    const width = align16(Math.round(height * aspect), minEdge, maxEdge);
    return { width, height };
  }
}
