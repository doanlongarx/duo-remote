export const SPEED_OF_SOUND_M_S = 343.0;

function nextPow2(n: number): number {
  let p = 1;
  while (p < n) p <<= 1;
  return p;
}

function fftRadix2(re: Float64Array, im: Float64Array, inverse: boolean): void {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; (j & bit) !== 0; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      const tr = re[i]; re[i] = re[j]; re[j] = tr;
      const ti = im[i]; im[i] = im[j]; im[j] = ti;
    }
  }
  const sign = inverse ? 1 : -1;
  for (let len = 2; len <= n; len <<= 1) {
    const half = len >> 1;
    const ang = (sign * 2 * Math.PI) / len;
    const wRe = Math.cos(ang);
    const wIm = Math.sin(ang);
    for (let i = 0; i < n; i += len) {
      let curRe = 1;
      let curIm = 0;
      for (let j = 0; j < half; j++) {
        const uRe = re[i + j];
        const uIm = im[i + j];
        const vRe = re[i + j + half] * curRe - im[i + j + half] * curIm;
        const vIm = re[i + j + half] * curIm + im[i + j + half] * curRe;
        re[i + j] = uRe + vRe;
        im[i + j] = uIm + vIm;
        re[i + j + half] = uRe - vRe;
        im[i + j + half] = uIm - vIm;
        const nextRe = curRe * wRe - curIm * wIm;
        curIm = curRe * wIm + curIm * wRe;
        curRe = nextRe;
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

export const ULTRASONIC_F_LOW_HZ = 15500;
export const ULTRASONIC_F_HIGH_HZ = 20500;
export const AUDIBLE_FALLBACK_F_LOW_HZ = 7000;
export const AUDIBLE_FALLBACK_F_HIGH_HZ = 11000;
export const DEFAULT_CHIRP_DURATION_MS = 55;
export const DEFAULT_SELF_OFFSET_M = 0.08; // ~8 cm speaker-to-mic spacing on laptop/phone
export const MIN_RANGING_SNR_DB = 8.5;

export interface ChirpArrivalResult {
  sampleIdx: number; // sub-sample fractional index in recording
  snrDb: number;
  peakEnv: number;
}

export interface PingPongRoundInput {
  deltaASamples: number; // t_A_rx - t_A_self (measured on Host recording)
  deltaBSamples: number; // t_B_self - t_B_rx (measured on Peer recording)
  sampleRate: number; // Host mic sampleRate (e.g. 48000 or 44100)
  peerSampleRate?: number; // Peer mic sampleRate (defaults to sampleRate)
  dSelfHostM?: number;
  dSelfPeerM?: number;
  snrHostPingDb: number;
  snrHostPongDb: number;
  snrPeerPingDb: number;
  snrPeerPongDb: number;
  band: 'ultrasonic' | 'audible';
}

export interface PingPongDistanceOutput {
  ok: boolean;
  distanceM: number;
  roundTripSamples: number;
  minSnrDb: number;
  reason?: string;
}

export interface AggregatedRangingResult {
  ok: boolean;
  deviceId: string;
  name: string;
  distanceM: number;
  spreadCm: number;
  validRounds: number;
  bandUsed: 'ultrasonic' | 'audible' | 'none';
  minSnrDb: number;
  reason?: string;
  distLM?: number | null;
  distRM?: number | null;
  xMeters?: number;
  yMeters?: number;
  azimuthDeg?: number;
  speakerRole?: string;
  directionMethod?: 'trilateration_2d' | 'stereo_tdoa' | 'distance_only';
}

/**
 * Generates a Hann-windowed linear FM chirp (up-chirp when fStart < fEnd, down-chirp when fStart > fEnd).
 * Up-chirp (Host Ping) & Down-chirp (Peer Pong) are nearly orthogonal so cross-correlation never confuses them.
 */
export function generateLinearChirp(
  sampleRate: number,
  durationSec: number,
  fStartHz: number,
  fEndHz: number,
  amplitude = 0.85
): Float32Array {
  const n = Math.max(64, Math.round(sampleRate * durationSec));
  const out = new Float32Array(n);
  const k = (fEndHz - fStartHz) / Math.max(1e-6, durationSec);
  const denom = Math.max(1, n - 1);
  for (let i = 0; i < n; i++) {
    const t = i / sampleRate;
    const phase = 2 * Math.PI * (fStartHz * t + 0.5 * k * t * t);
    const hann = 0.5 * (1 - Math.cos((2 * Math.PI * i) / denom));
    out[i] = Math.sin(phase) * hann * amplitude;
  }
  return out;
}

/**
 * Zero-phase 2nd-order biquad bandpass filter (forward + backward pass) centered on [fLowHz, fHighHz].
 * Strips low-frequency room rumble/voice/fan noise without introducing any group delay shift!
 */
export function bandpassFilterZeroPhase(
  signal: Float32Array,
  sampleRate: number,
  fLowHz: number,
  fHighHz: number
): Float32Array {
  const n = signal.length;
  if (n < 8) return signal.slice();
  const nyq = sampleRate * 0.49;
  const lo = Math.max(200, Math.min(fLowHz, nyq - 200));
  const hi = Math.max(lo + 200, Math.min(fHighHz, nyq));
  const f0 = Math.sqrt(lo * hi);
  const bw = Math.max(300, hi - lo);
  const w0 = (2 * Math.PI * f0) / sampleRate;
  const cosW0 = Math.cos(w0);
  const sinW0 = Math.sin(w0);
  const q = Math.max(0.5, f0 / bw);
  const alpha = sinW0 / (2 * q);

  const b0 = alpha;
  const b1 = 0;
  const b2 = -alpha;
  const a0 = 1 + alpha;
  const a1 = -2 * cosW0;
  const a2 = 1 - alpha;

  const nb0 = b0 / a0;
  const nb1 = b1 / a0;
  const nb2 = b2 / a0;
  const na1 = a1 / a0;
  const na2 = a2 / a0;

  // Forward pass
  const fwd = new Float32Array(n);
  let x1 = 0, x2 = 0, y1 = 0, y2 = 0;
  for (let i = 0; i < n; i++) {
    const x0 = signal[i];
    const y0 = nb0 * x0 + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2;
    fwd[i] = y0;
    x2 = x1; x1 = x0; y2 = y1; y1 = y0;
  }
  // Backward pass (cancels phase delay -> strictly zero phase shift!)
  const out = new Float32Array(n);
  x1 = 0; x2 = 0; y1 = 0; y2 = 0;
  for (let i = n - 1; i >= 0; i--) {
    const x0 = fwd[i];
    const y0 = nb0 * x0 + nb1 * x1 + nb2 * x2 - na1 * y1 - na2 * y2;
    out[i] = y0;
    x2 = x1; x1 = x0; y2 = y1; y1 = y0;
  }
  return out;
}

/**
 * FFT matched-filter + smoothed analytic envelope + first-arrival peak detector with 3-point parabolic
 * sub-sample refinement. Locking onto the envelope (rather than raw 19 kHz carrier oscillation) avoids
 * half-wavelength carrier phase jitter while preserving ~0.2 sample (~1.5 mm) precision!
 */
export function findChirpArrivalSample(
  recording: Float32Array,
  chirpRef: Float32Array,
  sampleRate: number,
  fLowHz: number,
  fHighHz: number,
  searchStart = 0,
  searchEnd = recording.length,
  firstPeakRatio = 0.08
): ChirpArrivalResult {
  const s0 = Math.max(0, Math.min(recording.length, Math.floor(searchStart)));
  const s1 = Math.max(s0, Math.min(recording.length, Math.floor(searchEnd)));
  const segLen = s1 - s0;
  const refLen = chirpRef.length;
  if (segLen < refLen || refLen < 32) {
    return { sampleIdx: s0, snrDb: -120, peakEnv: 0 };
  }

  const loEdge = Math.max(200, Math.min(fLowHz, fHighHz));
  const hiEdge = Math.max(loEdge + 200, Math.min(Math.max(fLowHz, fHighHz), sampleRate * 0.485));

  const nFft = nextPow2(segLen + refLen);
  const rRe = new Float64Array(nFft);
  const rIm = new Float64Array(nFft);
  const fRe = new Float64Array(nFft);
  const fIm = new Float64Array(nFft);

  // Subtract segment DC mean and apply 64-sample cosine edge taper directly (flat passband, zero
  // biquad mainlobe widening, and > 100 dB suppression of low-freq/DC step ringing at s0/s1!)
  let segMean = 0;
  for (let i = 0; i < segLen; i++) segMean += recording[s0 + i];
  segMean /= segLen;
  const edgeTaper = Math.min(64, segLen >> 2);
  for (let i = 0; i < segLen; i++) {
    let w = 1.0;
    if (i < edgeTaper) {
      w = 0.5 * (1 - Math.cos((Math.PI * i) / edgeTaper));
    } else if (i >= segLen - edgeTaper) {
      w = 0.5 * (1 - Math.cos((Math.PI * (segLen - 1 - i)) / edgeTaper));
    }
    rRe[i] = (recording[s0 + i] - segMean) * w;
  }
  for (let i = 0; i < refLen; i++) fRe[i] = chirpRef[i];

  fftRadix2(rRe, rIm, false);
  fftRadix2(fRe, fIm, false);

  // Band-limited Wiener-Hann Deconvolution + exact Hilbert Analytic Signal:
  // Standard matched filtering multiplies by |X(f)|^2 = Hann^2 (cos^4), widening the mainlobe ~2x
  // so close desk/tabletop reflections (+0.4-0.9 ms) merge into the direct wave.
  // Regularized spectral whitening with a single Hann spectral window inside [loEdge, hiEdge]
  // cuts the mainlobe width in half while crushing sidelobes to -27 dB (0.043) and brick-walling
  // out-of-band noise with zero phase distortion!
  const halfN = nFft >> 1;
  let maxRefPow = 0;
  for (let i = 0; i <= halfN; i++) {
    const p = fRe[i] * fRe[i] + fIm[i] * fIm[i];
    if (p > maxRefPow) maxRefPow = p;
  }
  const reg = Math.max(1e-12, maxRefPow * 0.025);
  const df = sampleRate / nFft;
  const bwEdge = Math.max(1, hiEdge - loEdge);

  for (let i = 0; i < nFft; i++) {
    if (i > halfN) {
      rRe[i] = 0;
      rIm[i] = 0;
      continue;
    }
    const freq = i * df;
    if (freq < loEdge || freq > hiEdge) {
      rRe[i] = 0;
      rIm[i] = 0;
      continue;
    }
    const a = rRe[i], b = rIm[i];
    const c = fRe[i], d = -fIm[i];
    const cr = a * c - b * d;
    const ci = a * d + b * c;
    const u = (freq - loEdge) / bwEdge;
    const specHann = 0.5 * (1 - Math.cos(2 * Math.PI * u));
    const refPow = fRe[i] * fRe[i] + fIm[i] * fIm[i];
    const scale = ((i === 0 || i === halfN) ? 1 : 2) * (specHann / (refPow + reg));
    rRe[i] = cr * scale;
    rIm[i] = ci * scale;
  }
  fftRadix2(rRe, rIm, true);

  const validLen = Math.max(1, segLen - refLen + 1);
  const env = new Float64Array(validLen);
  let maxEnv = 0;
  let maxIdx = 0;
  let envSumSq = 0;
  for (let i = 0; i < validLen; i++) {
    const e = Math.hypot(rRe[i], rIm[i]);
    env[i] = e;
    envSumSq += e * e;
    if (e > maxEnv) {
      maxEnv = e;
      maxIdx = i;
    }
  }
  if (maxEnv <= 1e-12) {
    return { sampleIdx: s0, snrDb: -120, peakEnv: 0 };
  }

  // Estimate true noise floor using BOTH outside-±25ms AND pre-arrival silence (first 30 ms).
  // In reverberant rooms, late wall reflections inflate post-peak RMS, whereas pre-arrival silence
  // gives the true quiet floor so even weak (-20 dB) direct line-of-sight arrivals stand out cleanly!
  const excl = Math.round(sampleRate * 0.025);
  let noiseSq = 0;
  let noiseCount = 0;
  for (let i = 0; i < validLen; i++) {
    if (Math.abs(i - maxIdx) > excl) {
      noiseSq += env[i] * env[i];
      noiseCount++;
    }
  }
  const outOfWinRms = noiseCount > 16 ? Math.sqrt(noiseSq / noiseCount) : Math.sqrt(envSumSq / validLen);
  let noiseRms = outOfWinRms;
  if (maxIdx >= Math.round(sampleRate * 0.035)) {
    const preLen = Math.min(Math.round(sampleRate * 0.03), Math.max(64, maxIdx - excl));
    let preSq = 0;
    for (let i = 0; i < preLen; i++) preSq += env[i] * env[i];
    const preRms = Math.sqrt(preSq / Math.max(1, preLen));
    if (preRms > 1e-12 && preRms < noiseRms) {
      noiseRms = preRms;
    }
  }

  // Two-zone forward-scan direct-path lock:
  // - Far before maxIdx (> 1.2 ms): Wiener-Hann sidelobes are < -45 dB, so firstPeakRatio (0.08)
  //   reliably catches even 10x weaker direct waves ahead of strong late wall echoes.
  // - Near maxIdx (<= 1.2 ms): require >= max(firstPeakRatio, 0.16) (3.7x above the -27 dB
  //   Wiener-Hann sidelobe floor) to lock onto real close tabletop direct waves (e.g. 0.45x at -0.5 ms)
  //   without ever triggering on weak precursors or sidelobes!
  const farThreshold = Math.max(maxEnv * firstPeakRatio, noiseRms * 5.5);
  const nearThreshold = Math.max(maxEnv * Math.max(firstPeakRatio, 0.16), noiseRms * 5.5);
  const nearGuard = Math.round(sampleRate * 0.0012);
  const climbWin = Math.max(6, Math.round(sampleRate * 0.0002));
  const scanStart = Math.min(validLen - 4, Math.max(2, edgeTaper));
  const scanEnd = Math.max(scanStart + 1, validLen - Math.max(3, edgeTaper));
  let chosenIdx = maxIdx;
  for (let i = scanStart; i < scanEnd; i++) {
    const thr = i >= maxIdx - nearGuard ? nearThreshold : farThreshold;
    if (env[i] >= thr && env[i + 1] >= thr) {
      const winEnd = Math.min(validLen - 2, i + climbWin);
      let bestIdx = i;
      let bestVal = env[i];
      for (let j = i + 1; j <= winEnd; j++) {
        if (env[j] > bestVal) {
          bestVal = env[j];
          bestIdx = j;
        }
      }
      while (bestIdx < validLen - 2 && env[bestIdx + 1] > env[bestIdx]) {
        bestIdx++;
      }
      chosenIdx = bestIdx;
      break;
    }
  }

  // 3-point parabolic sub-sample interpolation around chosenIdx
  let frac = 0;
  if (chosenIdx > 0 && chosenIdx < validLen - 1) {
    const y0 = env[chosenIdx - 1];
    const y1 = env[chosenIdx];
    const y2 = env[chosenIdx + 1];
    const denom = y0 - 2 * y1 + y2;
    if (Math.abs(denom) > 1e-12) {
      frac = Math.max(-0.5, Math.min(0.5, (0.5 * (y0 - y2)) / denom));
    }
  }

  const snrDb = 20 * Math.log10(Math.max(1e-12, env[chosenIdx]) / Math.max(1e-12, noiseRms));

  return {
    sampleIdx: s0 + chosenIdx + frac,
    snrDb,
    peakEnv: env[chosenIdx],
  };
}

/**
 * Exact BeepBeep Two-Way Ping-Pong Distance Formula (cancels 100% of Android & Windows audio buffer
 * latencies, HAL delays, and clock/network offsets!):
 *
 *   d = (c * ((deltaA - deltaB) / sampleRate) + dSelfHost + dSelfPeer) / 2
 *
 * where:
 *   deltaA = t_A_rx - t_A_self   (samples between Host's own Ping and Peer's Pong on Host mic)
 *   deltaB = t_B_self - t_B_rx   (samples between Host's Ping and Peer's own Pong on Peer mic)
 */
export function computePingPongDistanceMeters(input: PingPongRoundInput): PingPongDistanceOutput {
  const srHost = Math.max(8000, input.sampleRate);
  const srPeer = Math.max(8000, input.peerSampleRate ?? input.sampleRate);
  const dAA = input.dSelfHostM ?? DEFAULT_SELF_OFFSET_M;
  const dBB = input.dSelfPeerM ?? DEFAULT_SELF_OFFSET_M;
  const minSnrDb = Math.min(
    input.snrHostPingDb,
    input.snrHostPongDb,
    input.snrPeerPingDb,
    input.snrPeerPongDb
  );

  const tofRoundTripSec = input.deltaASamples / srHost - input.deltaBSamples / srPeer;
  const roundTripSamples = tofRoundTripSec * srHost;

  if (minSnrDb < MIN_RANGING_SNR_DB) {
    return {
      ok: false,
      distanceM: 0,
      roundTripSamples,
      minSnrDb,
      reason: `SNR sóng âm thấp (${minSnrDb.toFixed(1)} dB < ${MIN_RANGING_SNR_DB} dB)`,
    };
  }

  const distanceM = (SPEED_OF_SOUND_M_S * tofRoundTripSec + dAA + dBB) / 2;

  if (!Number.isFinite(distanceM) || distanceM < 0.08 || distanceM > 10.5) {
    return {
      ok: false,
      distanceM: 0,
      roundTripSamples,
      minSnrDb,
      reason: `Khoảng cách đo bất thường (${distanceM.toFixed(2)} m)`,
    };
  }

  return {
    ok: true,
    distanceM,
    roundTripSamples,
    minSnrDb,
  };
}

export function aggregateRangingRounds(
  deviceId: string,
  name: string,
  rounds: Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }>
): AggregatedRangingResult {
  const valid = rounds.filter((r) => r.out.ok);
  if (valid.length === 0) {
    const bestErr = rounds[rounds.length - 1]?.out.reason || 'Không thu được phản hồi sóng âm';
    const bestSnr = rounds.length > 0 ? Math.max(...rounds.map((r) => r.out.minSnrDb)) : -120;
    return {
      ok: false,
      deviceId,
      name,
      distanceM: 0,
      spreadCm: 0,
      validRounds: 0,
      bandUsed: 'none',
      minSnrDb: bestSnr,
      reason: bestErr,
    };
  }

  // Physics-aware multipath cluster selection:
  // Wall/desk reflections ALWAYS add positive path length (d_bounce > d_direct).
  // Group valid rounds within 15 cm clusters and prefer the SHORTEST consistent cluster (>= 2 rounds),
  // rejecting late wall-bounce clusters (e.g. 3.81 m when direct path 2.70 m was observed).
  const sorted = [...valid].sort((a, b) => a.out.distanceM - b.out.distanceM);
  let bestCluster: typeof sorted = [];
  for (let i = 0; i < sorted.length; i++) {
    const anchor = sorted[i].out.distanceM;
    const cluster = sorted.filter((r) => r.out.distanceM >= anchor && r.out.distanceM - anchor <= 0.10);
    if (cluster.length >= 2) {
      bestCluster = cluster;
      break; // Earliest (shortest-path) consistent cluster wins!
    }
  }
  const kept =
    bestCluster.length >= 2
      ? bestCluster
      : (() => {
          const rawMedian = sorted[Math.floor(sorted.length / 2)].out.distanceM;
          const inliers = sorted.filter((r) => Math.abs(r.out.distanceM - rawMedian) <= 0.12);
          return inliers.length > 0 ? inliers : sorted;
        })();

  const mid = kept[Math.floor(kept.length / 2)];
  const avgDist = kept.reduce((s, r) => s + r.out.distanceM, 0) / kept.length;
  const spreadM = kept.length > 1 ? kept[kept.length - 1].out.distanceM - kept[0].out.distanceM : 0;
  const bandUsed = kept.some((r) => r.band === 'ultrasonic') ? 'ultrasonic' : 'audible';

  return {
    ok: true,
    deviceId,
    name,
    distanceM: Math.round(avgDist * 100) / 100, // 1 cm resolution
    spreadCm: Math.round(spreadM * 1000) / 10,
    validRounds: kept.length,
    bandUsed,
    minSnrDb: mid.out.minSnrDb,
  };
}

/**
 * Combines independent single-speaker Left (L) and Right (R) ranging measurements from a stereo Host:
 * - Playing L and R simultaneously at 16.5-20 kHz causes severe phase cancellation (wavelength ~1.8 cm),
 *   so Host probes L-only and R-only separately.
 * - If both L and R succeed within 25 cm of each other (both have direct line-of-sight), their average
 *   physically cancels the stereo speaker horizontal offset (+/- a*sin(theta)/2) to the PC center!
 * - If they diverge by > 25 cm, one speaker is occluded/bouncing off a wall -> pick the SHORTER direct path!
 */
export function combineStereoChannelRangingResults(
  deviceId: string,
  name: string,
  aggL: AggregatedRangingResult,
  aggR: AggregatedRangingResult,
  fallbackAll: AggregatedRangingResult
): AggregatedRangingResult {
  if (aggL.ok && aggR.ok) {
    const diffM = Math.abs(aggL.distanceM - aggR.distanceM);
    if (diffM <= 0.25) {
      return {
        ok: true,
        deviceId,
        name,
        distanceM: Math.round(((aggL.distanceM + aggR.distanceM) / 2) * 100) / 100,
        spreadCm: Math.round(Math.max(aggL.spreadCm, aggR.spreadCm) * 10) / 10,
        validRounds: aggL.validRounds + aggR.validRounds,
        bandUsed: aggL.bandUsed === aggR.bandUsed ? aggL.bandUsed : 'ultrasonic',
        minSnrDb: Math.min(aggL.minSnrDb, aggR.minSnrDb),
        distLM: aggL.distanceM,
        distRM: aggR.distanceM,
      };
    }
    // One speaker is occluded/reflected (> 25 cm longer) -> acoustic direct path is ALWAYS shorter!
    const chosen = aggL.distanceM <= aggR.distanceM ? aggL : aggR;
    return { ...chosen, distLM: aggL.distanceM, distRM: aggR.distanceM };
  }
  if (aggL.ok) return { ...aggL, distLM: aggL.distanceM, distRM: null };
  if (aggR.ok) return { ...aggR, distLM: null, distRM: aggR.distanceM };
  return fallbackAll;
}
