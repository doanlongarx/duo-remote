export const DEFAULT_SWEEP_DURATION_SEC = 1.2;
export const DEFAULT_SWEEP_F_START_HZ = 200;
export const DEFAULT_SWEEP_F_END_HZ = 8000;
export const DEFAULT_SWEEP_LEVEL_DBFS = -20;
export const DEFAULT_NOISE_DURATION_SEC = 1.0;
export const DEFAULT_INTER_SWEEP_GAP_MS = 400;
export const DEFAULT_STABILITY_SPREAD_MS = 5;
export const MIN_SNR_DB = 10;
export const MAX_RMS_SPREAD_DB = 3;
export const MAX_GAIN_OFFSET_DB = 6;
export const MAX_SAFE_RESIDUAL_MS = 250;

export interface SweepRepeatMeasurement {
  tTriggerMs: number;
  tPeakMs: number;
  measuredRmsDb: number;
}

export interface RepeatAnalysisResult {
  stable: boolean;
  reason?: string;
  validCount: number;
  rejectedSnrCount: number;
  rejectedOutlierCount: number;
  medianTMicMs: number;
  medianRmsDb: number;
  spreadMs: number;
  rmsSpreadDb: number;
  snrDb: number;
}

export interface SpeakerCalibrationInput {
  deviceId: string;
  distanceM: number;
  analysis: RepeatAnalysisResult;
}

export interface SpeakerCalibrationOutput {
  deviceId: string;
  stable: boolean;
  measuredRmsDb: number;
  snrDb: number;
  spreadMs: number;
  residualMs: number;
  rawDeltaDb?: number;
  micGainOffsetDb: number;
  micDelayOffsetMs: number;
  appliedMicDelayOffsetMs: number;
  delayWarning: boolean;
  reason?: string;
}

function clamp(v: number, lo: number, hi: number): number {
  return Math.max(lo, Math.min(hi, v));
}

export function median(values: number[]): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = sorted.length >> 1;
  return sorted.length % 2 === 1 ? sorted[mid] : (sorted[mid - 1] + sorted[mid]) * 0.5;
}

/**
 * Generates a deterministic logarithmic sine sweep with 25ms raised-cosine fade-in/out
 * scaled exactly to (rmsDbfs + extraGainDb) RMS.
 */
export function generateLogSineSweep(
  sampleRate: number,
  durationSec = DEFAULT_SWEEP_DURATION_SEC,
  fStartHz = DEFAULT_SWEEP_F_START_HZ,
  fEndHz = DEFAULT_SWEEP_F_END_HZ,
  rmsDbfs = DEFAULT_SWEEP_LEVEL_DBFS,
  extraGainDb = 0
): Float32Array {
  const n = Math.max(1, Math.round(sampleRate * durationSec));
  const out = new Float32Array(n);
  const ratio = fEndHz / Math.max(1, fStartHz);
  const k = Math.log(ratio);
  const w1 = 2 * Math.PI * fStartHz * durationSec;
  const fadeSamples = Math.min(n >> 2, Math.max(1, Math.round(sampleRate * 0.025)));

  let sumSq = 0;
  for (let i = 0; i < n; i++) {
    const tNorm = i / Math.max(1, n - 1);
    const phase = (w1 / k) * (Math.exp(k * tNorm) - 1);
    let sample = Math.sin(phase);
    if (i < fadeSamples) {
      sample *= 0.5 * (1 - Math.cos((Math.PI * i) / fadeSamples));
    } else if (i >= n - fadeSamples) {
      const r = n - 1 - i;
      sample *= 0.5 * (1 - Math.cos((Math.PI * r) / fadeSamples));
    }
    out[i] = sample;
    sumSq += sample * sample;
  }

  const currentRms = Math.sqrt(sumSq / n);
  const targetRms = Math.pow(10, (rmsDbfs + extraGainDb) / 20);
  const scale = currentRms > 1e-12 ? targetRms / currentRms : 0;
  for (let i = 0; i < n; i++) {
    out[i] *= scale;
  }
  return out;
}

interface BiquadCoeffs {
  b0: number;
  b1: number;
  b2: number;
  a1: number;
  a2: number;
}

function makeHighPassBiquad(freqHz: number, sampleRate: number, q = Math.SQRT1_2): BiquadCoeffs {
  const w0 = (2 * Math.PI * freqHz) / sampleRate;
  const cosW0 = Math.cos(w0);
  const alpha = Math.sin(w0) / (2 * q);
  const a0 = 1 + alpha;
  return {
    b0: ((1 + cosW0) * 0.5) / a0,
    b1: (-(1 + cosW0)) / a0,
    b2: ((1 + cosW0) * 0.5) / a0,
    a1: (-2 * cosW0) / a0,
    a2: (1 - alpha) / a0,
  };
}

function makeLowPassBiquad(freqHz: number, sampleRate: number, q = Math.SQRT1_2): BiquadCoeffs {
  const w0 = (2 * Math.PI * freqHz) / sampleRate;
  const cosW0 = Math.cos(w0);
  const alpha = Math.sin(w0) / (2 * q);
  const a0 = 1 + alpha;
  return {
    b0: ((1 - cosW0) * 0.5) / a0,
    b1: (1 - cosW0) / a0,
    b2: ((1 - cosW0) * 0.5) / a0,
    a1: (-2 * cosW0) / a0,
    a2: (1 - alpha) / a0,
  };
}

function applyBiquad(input: Float32Array, c: BiquadCoeffs): Float32Array {
  const out = new Float32Array(input.length);
  let x1 = 0;
  let x2 = 0;
  let y1 = 0;
  let y2 = 0;
  for (let i = 0; i < input.length; i++) {
    const x0 = input[i];
    const y0 = c.b0 * x0 + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2;
    out[i] = y0;
    x2 = x1;
    x1 = x0;
    y2 = y1;
    y1 = y0;
  }
  return out;
}

/**
 * Cascaded 2nd-order Butterworth high-pass (200 Hz) + low-pass (4000 Hz) bandpass filter.
 */
export function bandpassFilter200To4000(samples: Float32Array, sampleRate: number): Float32Array {
  if (samples.length === 0) return new Float32Array(0);
  const nyq = sampleRate * 0.5;
  const hp = makeHighPassBiquad(Math.min(200, nyq * 0.8), sampleRate);
  const lp = makeLowPassBiquad(Math.min(4000, nyq * 0.9), sampleRate);
  const afterHp = applyBiquad(samples, hp);
  return applyBiquad(afterHp, lp);
}

/**
 * Computes RMS level (in dBFS) after 200 Hz - 4 kHz bandpass filtering.
 */
export function computeFilteredRmsDb(samples: Float32Array, sampleRate: number): number {
  if (samples.length === 0) return -120;
  const filtered = bandpassFilter200To4000(samples, sampleRate);
  let sumSq = 0;
  for (let i = 0; i < filtered.length; i++) {
    const v = filtered[i];
    sumSq += v * v;
  }
  const rms = Math.sqrt(sumSq / filtered.length);
  return 20 * Math.log10(Math.max(rms, 1e-12));
}

function nextPow2(n: number): number {
  let p = 1;
  while (p < n) p <<= 1;
  return p;
}

/**
 * In-place iterative Cooley-Tukey Radix-2 FFT.
 */
function fft(re: Float64Array, im: Float64Array, inverse: boolean): void {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      const tr = re[i];
      re[i] = re[j];
      re[j] = tr;
      const ti = im[i];
      im[i] = im[j];
      im[j] = ti;
    }
  }
  const sign = inverse ? 1 : -1;
  for (let len = 2; len <= n; len <<= 1) {
    const ang = (sign * 2 * Math.PI) / len;
    const wRe = Math.cos(ang);
    const wIm = Math.sin(ang);
    const half = len >> 1;
    for (let i = 0; i < n; i += len) {
      let uRe = 1;
      let uIm = 0;
      for (let j = 0; j < half; j++) {
        const a = i + j;
        const b = a + half;
        const tRe = re[b] * uRe - im[b] * uIm;
        const tIm = re[b] * uIm + im[b] * uRe;
        re[b] = re[a] - tRe;
        im[b] = im[a] - tIm;
        re[a] += tRe;
        im[a] += tIm;
        const nRe = uRe * wRe - uIm * wIm;
        uIm = uRe * wIm + uIm * wRe;
        uRe = nRe;
      }
    }
  }
  if (inverse) {
    for (let i = 0; i < n; i++) {
      re[i] /= n;
      im[i] /= n;
    }
  }
}

/**
 * FFT cross-correlation returning correlation magnitude for lags >= 0,
 * then selects the FIRST strong local peak (>= firstPeakRatio * globalMax)
 * so the direct arrival path wins over a louder later room reflection/echo.
 */
export function findFirstArrivalPeakSample(
  recordedSegment: Float32Array,
  referenceSweep: Float32Array,
  searchStartIdx = 0,
  searchEndIdx?: number,
  firstPeakRatio = 0.45
): { peakSampleIdx: number; peakCorr: number; globalMaxCorr: number } {
  const nRec = recordedSegment.length;
  const nRef = referenceSweep.length;
  if (nRec === 0 || nRef === 0) {
    return { peakSampleIdx: 0, peakCorr: 0, globalMaxCorr: 0 };
  }
  const size = nextPow2(nRec + nRef - 1);
  const reA = new Float64Array(size);
  const imA = new Float64Array(size);
  const reB = new Float64Array(size);
  const imB = new Float64Array(size);

  for (let i = 0; i < nRec; i++) reA[i] = recordedSegment[i];
  for (let i = 0; i < nRef; i++) reB[i] = referenceSweep[i];

  fft(reA, imA, false);
  fft(reB, imB, false);

  // Multiply A * conj(B)
  for (let i = 0; i < size; i++) {
    const aR = reA[i];
    const aI = imA[i];
    const bR = reB[i];
    const bI = -imB[i];
    reA[i] = aR * bR - aI * bI;
    imA[i] = aR * bI + aI * bR;
  }

  fft(reA, imA, true);

  const start = clamp(Math.floor(searchStartIdx), 0, nRec - 1);
  const end = clamp(searchEndIdx !== undefined ? Math.floor(searchEndIdx) : nRec - 1, start, nRec - 1);

  let globalMax = 0;
  let globalIdx = start;
  for (let i = start; i <= end; i++) {
    const mag = Math.abs(reA[i]);
    if (mag > globalMax) {
      globalMax = mag;
      globalIdx = i;
    }
  }

  if (globalMax <= 1e-12) {
    return { peakSampleIdx: start, peakCorr: 0, globalMaxCorr: 0 };
  }

  const threshold = globalMax * clamp(firstPeakRatio, 0.2, 0.95);
  // Scan left-to-right for the first cluster crossing threshold, then refine to its local max
  for (let i = start; i <= end; i++) {
    const mag = Math.abs(reA[i]);
    if (mag >= threshold) {
      // Refine within a short window (~1.5 ms or 64 samples) to capture exact crest of direct arrival
      const refineEnd = Math.min(end, i + 64);
      let localBestIdx = i;
      let localBestMag = mag;
      for (let j = i + 1; j <= refineEnd; j++) {
        const mj = Math.abs(reA[j]);
        if (mj > localBestMag) {
          localBestMag = mj;
          localBestIdx = j;
        }
      }
      return {
        peakSampleIdx: localBestIdx,
        peakCorr: localBestMag,
        globalMaxCorr: globalMax,
      };
    }
  }

  return { peakSampleIdx: globalIdx, peakCorr: globalMax, globalMaxCorr: globalMax };
}

/**
 * Analyzes 3 repeated measurements for a single speaker:
 * 1. t_mic = t_peak - t_trigger (strictly isolated to each sweep trigger, never includes inter-repeat gap)
 * 2. Rejects any repeat with SNR < 10 dB
 * 3. Drops outliers deviating > stabilitySpreadThresholdMs from preliminary median
 * 4. Marks unstable if < 2 remain, or (max - min) > stabilitySpreadThresholdMs, or RMS spread > 3 dB
 */
export function analyzeSpeakerRepeats(
  repeats: SweepRepeatMeasurement[],
  noiseFloorDb: number,
  stabilitySpreadThresholdMs = DEFAULT_STABILITY_SPREAD_MS
): RepeatAnalysisResult {
  const snrValid: Array<{ tMicMs: number; rmsDb: number; snrDb: number }> = [];
  let rejectedSnrCount = 0;

  for (const r of repeats) {
    const snrDb = r.measuredRmsDb - noiseFloorDb;
    if (!Number.isFinite(snrDb) || snrDb < MIN_SNR_DB) {
      rejectedSnrCount++;
      continue;
    }
    snrValid.push({
      tMicMs: r.tPeakMs - r.tTriggerMs,
      rmsDb: r.measuredRmsDb,
      snrDb,
    });
  }

  if (snrValid.length < 2) {
    return {
      stable: false,
      reason: 'SNR < 10 dB hoặc không đủ mẫu hợp lệ',
      validCount: snrValid.length,
      rejectedSnrCount,
      rejectedOutlierCount: 0,
      medianTMicMs: snrValid.length === 1 ? snrValid[0].tMicMs : 0,
      medianRmsDb: snrValid.length === 1 ? snrValid[0].rmsDb : -120,
      spreadMs: 0,
      rmsSpreadDb: 0,
      snrDb: snrValid.length === 1 ? snrValid[0].snrDb : 0,
    };
  }

  const prelimMedian = median(snrValid.map((v) => v.tMicMs));
  const inliers = snrValid.filter((v) => Math.abs(v.tMicMs - prelimMedian) <= stabilitySpreadThresholdMs);
  const rejectedOutlierCount = snrValid.length - inliers.length;

  if (inliers.length < 2) {
    return {
      stable: false,
      reason: 'Đo không ổn định (còn < 2 mẫu sau lọc outlier)',
      validCount: inliers.length,
      rejectedSnrCount,
      rejectedOutlierCount,
      medianTMicMs: prelimMedian,
      medianRmsDb: median(snrValid.map((v) => v.rmsDb)),
      spreadMs: Math.max(...snrValid.map((v) => v.tMicMs)) - Math.min(...snrValid.map((v) => v.tMicMs)),
      rmsSpreadDb: Math.max(...snrValid.map((v) => v.rmsDb)) - Math.min(...snrValid.map((v) => v.rmsDb)),
      snrDb: median(snrValid.map((v) => v.snrDb)),
    };
  }

  const times = inliers.map((v) => v.tMicMs);
  const rmsVals = inliers.map((v) => v.rmsDb);
  const spreadMs = Math.max(...times) - Math.min(...times);
  const rmsSpreadDb = Math.max(...rmsVals) - Math.min(...rmsVals);
  const medTime = median(times);
  const medRms = median(rmsVals);
  const medSnr = median(inliers.map((v) => v.snrDb));

  if (spreadMs > stabilitySpreadThresholdMs) {
    return {
      stable: false,
      reason: `Đo không ổn định (độ lệch trễ ${spreadMs.toFixed(2)} ms > ${stabilitySpreadThresholdMs} ms)`,
      validCount: inliers.length,
      rejectedSnrCount,
      rejectedOutlierCount,
      medianTMicMs: medTime,
      medianRmsDb: medRms,
      spreadMs,
      rmsSpreadDb,
      snrDb: medSnr,
    };
  }

  if (rmsSpreadDb > MAX_RMS_SPREAD_DB) {
    return {
      stable: false,
      reason: `Đo không ổn định (độ lệch RMS ${rmsSpreadDb.toFixed(2)} dB > ${MAX_RMS_SPREAD_DB} dB)`,
      validCount: inliers.length,
      rejectedSnrCount,
      rejectedOutlierCount,
      medianTMicMs: medTime,
      medianRmsDb: medRms,
      spreadMs,
      rmsSpreadDb,
      snrDb: medSnr,
    };
  }

  return {
    stable: true,
    validCount: inliers.length,
    rejectedSnrCount,
    rejectedOutlierCount,
    medianTMicMs: Math.round(medTime * 1000) / 1000,
    medianRmsDb: Math.round(medRms * 100) / 100,
    spreadMs: Math.round(spreadMs * 1000) / 1000,
    rmsSpreadDb: Math.round(rmsSpreadDb * 100) / 100,
    snrDb: Math.round(medSnr * 100) / 100,
  };
}

/**
 * Computes gain & delay offsets WITHOUT re-subtracting baseSyncDelay_i:
 * - targetRmsDb = median(measuredRmsDb of stable speakers)
 * - micGainOffsetDb_i = clamp(targetRmsDb - measuredRmsDb_i, -6, +6)
 * - residualMs_i = t_mic_i - t_mic_ref
 * - micDelayOffsetMs_i = -residualMs_i (warns & sets appliedMicDelayOffsetMs = 0 if |residualMs_i| > 250 ms)
 */
export function computeCalibrationOffsets(
  speakers: SpeakerCalibrationInput[],
  refDeviceId?: string
): SpeakerCalibrationOutput[] {
  const stableList = speakers.filter((s) => s.analysis.stable);
  if (stableList.length === 0) {
    return speakers.map((s) => ({
      deviceId: s.deviceId,
      stable: false,
      measuredRmsDb: s.analysis.medianRmsDb,
      snrDb: s.analysis.snrDb,
      spreadMs: s.analysis.spreadMs,
      residualMs: 0,
      micGainOffsetDb: 0,
      micDelayOffsetMs: 0,
      appliedMicDelayOffsetMs: 0,
      delayWarning: false,
      reason: s.analysis.reason || 'Đo không ổn định',
    }));
  }

  const targetRmsDb = median(stableList.map((s) => s.analysis.medianRmsDb));
  const chosenRef =
    (refDeviceId && stableList.find((s) => s.deviceId === refDeviceId)) ||
    [...stableList].sort((a, b) => a.distanceM - b.distanceM)[0];
  const refTMicMs = chosenRef.analysis.medianTMicMs;

  return speakers.map((s) => {
    if (!s.analysis.stable) {
      return {
        deviceId: s.deviceId,
        stable: false,
        measuredRmsDb: s.analysis.medianRmsDb,
        snrDb: s.analysis.snrDb,
        spreadMs: s.analysis.spreadMs,
        residualMs: 0,
        micGainOffsetDb: 0,
        micDelayOffsetMs: 0,
        appliedMicDelayOffsetMs: 0,
        delayWarning: false,
        reason: s.analysis.reason || 'Đo không ổn định',
      };
    }

    const rawDeltaDb = targetRmsDb - s.analysis.medianRmsDb;
    const gainOffset = clamp(rawDeltaDb, -MAX_GAIN_OFFSET_DB, MAX_GAIN_OFFSET_DB);
    const residualMs = s.analysis.medianTMicMs - refTMicMs;
    const rawDelayOffsetMs = -residualMs;
    const delayWarning = Math.abs(residualMs) > MAX_SAFE_RESIDUAL_MS;
    const appliedDelayOffsetMs = delayWarning ? 0 : rawDelayOffsetMs;

    const round2 = (v: number) => Math.round(v * 100) / 100;
    return {
      deviceId: s.deviceId,
      stable: true,
      measuredRmsDb: round2(s.analysis.medianRmsDb),
      snrDb: round2(s.analysis.snrDb),
      spreadMs: round2(s.analysis.spreadMs),
      residualMs: round2(residualMs),
      rawDeltaDb: round2(rawDeltaDb),
      micGainOffsetDb: round2(gainOffset),
      micDelayOffsetMs: round2(rawDelayOffsetMs),
      appliedMicDelayOffsetMs: round2(appliedDelayOffsetMs),
      delayWarning,
      reason: delayWarning
        ? `|residualMs| = ${Math.abs(residualMs).toFixed(2)} ms > ${MAX_SAFE_RESIDUAL_MS} ms (không áp dụng delay)`
        : undefined,
    };
  });
}
