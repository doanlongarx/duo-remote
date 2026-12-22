export const SPEED_OF_SOUND_M_S = 343.0;
export const MIN_DISTANCE_M = 0.1;
export const MAX_DISTANCE_M = 10.0;
export const DEFAULT_ATTENUATION_K = 0.7;
export const MIN_ATTENUATION_K = 0.5;
export const MAX_ATTENUATION_K = 1.0;
export const DEFAULT_GRID_CELL_M = 0.5;
export const DEFAULT_GAIN_RAMP_MS = 35;
export const DEFAULT_DELAY_DEBOUNCE_MS = 220;
export const DEFAULT_STABILITY_SPREAD_THRESHOLD_MS = 5;
export const DEFAULT_SPEAKER_CARD_TRANSPARENCY_PCT = 50;

export type SpeakerPositionRole =
  | 'Centre'
  | 'Front Left'
  | 'Front Right'
  | 'Surround Left'
  | 'Surround Right'
  | 'Rear Left'
  | 'Rear Right';

/**
 * Standard 7.0 surround speaker role classifier from 2D coordinates relative to listener at (0, 0).
 * Coordinate frame: +Y = straight ahead (front), -Y = behind (rear), -X = left, +X = right.
 */
export function classifySpeakerPositionRole(xMeters: number, yMeters: number): SpeakerPositionRole {
  const x = Number.isFinite(xMeters) ? xMeters : 0;
  const y = Number.isFinite(yMeters) ? yMeters : 1;
  // Azimuth in degrees: 0° = Front (+Y), -90° = Left (-X), +90° = Right (+X), ±180° = Rear (-Y)
  const angleDeg = (Math.atan2(x, y) * 180) / Math.PI;
  const absAngle = Math.abs(angleDeg);
  if (absAngle <= 18) return 'Centre';
  if (absAngle <= 65) return angleDeg < 0 ? 'Front Left' : 'Front Right';
  if (absAngle <= 120) return angleDeg < 0 ? 'Surround Left' : 'Surround Right';
  return angleDeg < 0 ? 'Rear Left' : 'Rear Right';
}

export interface PureSpatialCalibrationResult {
  measuredAtMs: number;
  stable: boolean;
  measuredRmsDb: number;
  snrDb: number;
  residualMs: number;
  spreadMs: number;
  reason?: string;
}

export interface PureSpatialSpeakerConfig {
  deviceId: string;
  xMeters: number;
  yMeters: number;
  manualTrimDb: number;
  micGainOffsetDb: number;
  micDelayOffsetMs: number;
  lastCalibration?: PureSpatialCalibrationResult;
}

export interface PureSpatialAudioConfig {
  schemaVersion: 1;
  mode: 'auto' | 'manual';
  attenuationK: number;
  masterGainDb: number;
  gridCellMeters: number;
  stabilitySpreadThresholdMs: number;
  selectedMicDeviceId: string;
  speakerCardTransparencyPct?: number;
  measureDistanceBySound?: boolean;
  speakers: Record<string, PureSpatialSpeakerConfig>;
}

export interface SpatialSpeakerInput {
  deviceId: string;
  xMeters: number;
  yMeters: number;
  manualTrimDb: number;
  micGainOffsetDb: number;
  micDelayOffsetMs: number;
  baseSyncDelayMs: number;
  /** True once Host Mic Calibration measured this speaker directly at (0,0); disables theoretical double gain/delay. */
  isMicCalibrated?: boolean;
}

export interface SpatialComputeOptions {
  mode: 'auto' | 'manual';
  attenuationK: number;
  masterGainDb: number;
  /** When true (clean calibration pass): ignores manualTrimDb, mic offsets, normalization, masterGainDb, limiter */
  calibrationCleanMode?: boolean;
  /** Base level in dBFS when computing clean calibration sweep gain (e.g. -20) */
  calibrationBaseLevelDb?: number;
}

export interface ComputedSpeakerParams {
  deviceId: string;
  distanceM: number;
  distanceGainDb: number;
  rawGainDb: number;
  ceilingShiftDb: number;
  finalGainDb: number;
  linearGain: number;
  gainPercent: number;
  acousticDelayMs: number;
  rawTotalDelayMs: number;
  clusterDelayShiftMs: number;
  totalDelayMs: number;
  bypassLimiter: boolean;
}

export interface SpatialViewport {
  widthPx: number;
  heightPx: number;
  gridCellMeters: number;
  baseCellPx: number;
  zoom: number;
}

export function clamp(val: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, val));
}

export function snapMeters(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return Math.round(value * 10) / 10;
}

export function clampDistanceMeters(d: number): number {
  if (!Number.isFinite(d)) return MIN_DISTANCE_M;
  return snapMeters(clamp(d, MIN_DISTANCE_M, MAX_DISTANCE_M));
}

export function distanceFromCoords(xMeters: number, yMeters: number): number {
  const raw = Math.hypot(xMeters, yMeters);
  return clampDistanceMeters(raw);
}

export function setSpeakerDistance(
  xMeters: number,
  yMeters: number,
  newDistMeters: number
): { xMeters: number; yMeters: number } {
  const target = clampDistanceMeters(newDistMeters);
  const cur = Math.hypot(xMeters, yMeters);
  if (cur < 1e-6) {
    return { xMeters: 0, yMeters: snapMeters(target) };
  }
  const scale = target / cur;
  return {
    xMeters: snapMeters(xMeters * scale),
    yMeters: snapMeters(yMeters * scale),
  };
}

export function metersToPixels(
  xMeters: number,
  yMeters: number,
  view: SpatialViewport
): { px: number; py: number } {
  const pxPerMeter = (view.baseCellPx * view.zoom) / Math.max(0.1, view.gridCellMeters);
  const centerX = view.widthPx * 0.5;
  const centerY = view.heightPx * 0.5;
  return {
    px: centerX + xMeters * pxPerMeter,
    py: centerY - yMeters * pxPerMeter,
  };
}

export function pixelsToMeters(
  px: number,
  py: number,
  view: SpatialViewport,
  snap = true
): { xMeters: number; yMeters: number } {
  const pxPerMeter = (view.baseCellPx * view.zoom) / Math.max(0.1, view.gridCellMeters);
  const centerX = view.widthPx * 0.5;
  const centerY = view.heightPx * 0.5;
  let x = (px - centerX) / pxPerMeter;
  let y = (centerY - py) / pxPerMeter;
  if (snap) {
    x = snapMeters(x);
    y = snapMeters(y);
  }
  const d = Math.hypot(x, y);
  if (d > MAX_DISTANCE_M) {
    const s = MAX_DISTANCE_M / d;
    x = snap ? snapMeters(x * s) : x * s;
    y = snap ? snapMeters(y * s) : y * s;
  } else if (d < MIN_DISTANCE_M) {
    if (d < 1e-6) {
      x = 0;
      y = MIN_DISTANCE_M;
    } else {
      const s = MIN_DISTANCE_M / d;
      x = snap ? snapMeters(x * s) : x * s;
      y = snap ? snapMeters(y * s) : y * s;
    }
  }
  return { xMeters: x, yMeters: y };
}

export function dbToLinear(db: number): number {
  return Math.pow(10, db / 20);
}

/**
 * Computes optimal hardware volume percentage (45%-92%) for each speaker during
 * Host Mic Calibration based on its user-placed distance from the listener:
 * nearest speaker (d = dRef) -> 50% (clean headroom), farther speakers scale up smoothly
 * so distant phones/tablets reliably achieve SNR >= 15 dB.
 */
export function computeCalibrationHardwareVolumePct(distanceM: number, dRefM: number): number {
  const safeD = Math.max(MIN_DISTANCE_M, distanceM);
  const safeRef = Math.max(MIN_DISTANCE_M, dRefM);
  const pct = Math.round(50 + 35 * Math.log10(safeD / safeRef));
  return clamp(pct, 45, 92);
}

/**
 * Splits total measured acoustic gain correction (`rawNeededDb = targetRmsDb - measuredRmsDb`)
 * across BOTH hardware device volume (coarse, ~3.5%/dB within [25%, 88%]) and DSP micGainOffsetDb
 * (fine remainder clamped to [-6, +6] dB) so weak phone speakers and loud laptop speakers blend
 * into one balanced sound ensemble at the listener (0, 0).
 *
 * Capping hardware volume at 88% avoids the steep nonlinear Dolby/limiter boost region (90%-100%)
 * observed on tablets such as Xiaomi Mi Pad 5 Pro (M2105K81AC).
 */
export function computeEnsembleGainAllocation(opts: {
  stagedVolumePct: number;
  rawNeededDb: number;
}): { targetHardwareVolumePct: number; dspMicGainOffsetDb: number } {
  const baseVol = clamp(Math.round(opts.stagedVolumePct), 25, 88);
  const rawDb = Number.isFinite(opts.rawNeededDb) ? opts.rawNeededDb : 0;
  // Allocate coarse difference to hardware volume (~3.5% per dB)
  const desiredVolDeltaPct = Math.round(rawDb * 3.5);
  const targetHardwareVolumePct = clamp(baseVol + desiredVolDeltaPct, 25, 88);
  const appliedHwDb = (targetHardwareVolumePct - baseVol) / 3.5;
  const remainingDb = rawDb - appliedHwDb;
  const dspMicGainOffsetDb = Math.round(clamp(remainingDb, -6, 6) * 100) / 100;
  return { targetHardwareVolumePct, dspMicGainOffsetDb };
}

/**
 * Closed-loop damped micro-trim computed from a clean `verify` measurement:
 * applies 70% of the residual error (clamped to +-2.0 dB gain / +-15.0 ms delay)
 * so repeated verification converges cleanly without overshoot.
 */
export function computeVerifyFineTrim(opts: {
  currentMicGainOffsetDb: number;
  currentMicDelayOffsetMs: number;
  rawDeltaDb: number;
  residualMs: number;
  damping?: number;
}): { micGainOffsetDb: number; micDelayOffsetMs: number; gainTrimDb: number; delayTrimMs: number } {
  const damp = clamp(opts.damping ?? 0.7, 0.2, 1.0);
  const gainTrimDb = Math.round(clamp(damp * opts.rawDeltaDb, -2.0, 2.0) * 100) / 100;
  const delayTrimMs = Math.round(clamp(damp * -opts.residualMs, -15.0, 15.0) * 100) / 100;
  return {
    micGainOffsetDb: Math.round(clamp(opts.currentMicGainOffsetDb + gainTrimDb, -6.0, 6.0) * 100) / 100,
    micDelayOffsetMs: Math.round((opts.currentMicDelayOffsetMs + delayTrimMs) * 100) / 100,
    gainTrimDb,
    delayTrimMs,
  };
}

/**
 * Smooth soft-clip limiter preventing clipping above -0.3 dBFS (~0.966).
 */
export function softLimitSample(x: number): number {
  const threshold = 0.90;
  const ceiling = 0.966; // -0.3 dBFS
  const ax = Math.abs(x);
  if (ax <= threshold) return x;
  const excess = ax - threshold;
  const room = ceiling - threshold;
  const limited = threshold + room * Math.tanh(excess / room);
  return x < 0 ? -limited : limited;
}

export function defaultSpatialAudioConfig(): PureSpatialAudioConfig {
  return {
    schemaVersion: 1,
    mode: 'auto',
    attenuationK: DEFAULT_ATTENUATION_K,
    masterGainDb: 0,
    gridCellMeters: DEFAULT_GRID_CELL_M,
    stabilitySpreadThresholdMs: DEFAULT_STABILITY_SPREAD_THRESHOLD_MS,
    selectedMicDeviceId: 'default',
    speakerCardTransparencyPct: DEFAULT_SPEAKER_CARD_TRANSPARENCY_PCT,
    measureDistanceBySound: false,
    speakers: {},
  };
}

export function defaultSpeakerPosition(isHost: boolean, clientIndex: number): { xMeters: number; yMeters: number } {
  if (isHost) {
    return { xMeters: 0.0, yMeters: 1.0 };
  }
  const ring: Array<{ xMeters: number; yMeters: number }> = [
    { xMeters: -1.2, yMeters: 1.2 },
    { xMeters: 1.2, yMeters: 1.2 },
    { xMeters: -1.2, yMeters: -1.2 },
    { xMeters: 1.2, yMeters: -1.2 },
    { xMeters: -2.0, yMeters: 0.0 },
    { xMeters: 2.0, yMeters: 0.0 },
  ];
  if (clientIndex >= 0 && clientIndex < ring.length) {
    return ring[clientIndex];
  }
  const angle = (clientIndex * Math.PI * 2) / 6;
  return {
    xMeters: snapMeters(Math.cos(angle) * 2.0),
    yMeters: snapMeters(Math.sin(angle) * 2.0),
  };
}

export function ensureSpeakerConfig(
  cfg: PureSpatialAudioConfig,
  deviceId: string,
  isHost: boolean,
  clientIndex: number
): PureSpatialSpeakerConfig {
  const existing = cfg.speakers[deviceId];
  if (existing && Number.isFinite(existing.xMeters) && Number.isFinite(existing.yMeters)) {
    return existing;
  }
  const pos = defaultSpeakerPosition(isHost, clientIndex);
  return {
    deviceId,
    xMeters: pos.xMeters,
    yMeters: pos.yMeters,
    manualTrimDb: 0,
    micGainOffsetDb: 0,
    micDelayOffsetMs: 0,
  };
}

/**
 * Pure multi-speaker spatial audio calculation:
 * - distanceGainDb_i = mode === 'auto' ? clamp(k * 20 * log10(d_i / d_ref), -12, +12) : 0
 * - rawGainDb_i = distanceGainDb_i + manualTrimDb_i + micGainOffsetDb_i
 * - Ceiling normalization: finalGainDb_i = rawGainDb_i - max(0, max(rawGainDb)) + masterGainDb
 * - acousticDelayMs_i = (d_max - d_i) / 343 * 1000
 * - totalDelayMs_i = baseSyncDelayMs_i + acousticDelayMs_i + micDelayOffsetMs_i
 *   (if any speaker < 0 ms, shift the entire cluster up so min(totalDelayMs) == 0)
 */
export function computeSpatialParams(
  speakers: SpatialSpeakerInput[],
  options: SpatialComputeOptions
): ComputedSpeakerParams[] {
  if (speakers.length === 0) return [];
  const k = clamp(options.attenuationK, MIN_ATTENUATION_K, MAX_ATTENUATION_K);
  const cleanMode = Boolean(options.calibrationCleanMode);
  const baseCalDb = options.calibrationBaseLevelDb ?? 0;

  const distances = speakers.map((s) => distanceFromCoords(s.xMeters, s.yMeters));
  const dRef = Math.min(...distances);
  const dMax = Math.max(...distances);

  const anyMicCal = speakers.some((s) => Boolean(s.isMicCalibrated));
  const rawRows = speakers.map((s, idx) => {
    const d = distances[idx];
    const micCal = Boolean(s.isMicCalibrated);
    // When running clean calibration sweep OR once speaker has been physically calibrated by mic:
    // keep theoretical distanceGainDb = 0 and acousticDelayMs = 0 so gain/delay are never double-applied!
    // Also prevent uncalibrated/failed peers from triggering a -12 dB ceiling drop on calibrated speakers.
    const distanceGainDb =
      options.mode === 'auto' && !cleanMode && !micCal && !anyMicCal
        ? clamp(k * 20 * Math.log10(d / Math.max(MIN_DISTANCE_M, dRef)), -12, 12)
        : 0;
    const manualTrim = cleanMode ? 0 : s.manualTrimDb;
    const micGain = cleanMode ? 0 : s.micGainOffsetDb;
    const rawGainDb = distanceGainDb + manualTrim + micGain;
    const acousticDelayMs = cleanMode || micCal ? 0 : ((dMax - d) / SPEED_OF_SOUND_M_S) * 1000;
    const micDelay = cleanMode ? 0 : s.micDelayOffsetMs;
    const baseDelay = cleanMode || micCal ? 0 : clamp(s.baseSyncDelayMs, 0, 25);
    const rawTotalDelayMs = baseDelay + acousticDelayMs + micDelay;
    return {
      s,
      d,
      distanceGainDb,
      rawGainDb,
      acousticDelayMs,
      rawTotalDelayMs,
    };
  });

  const maxRawGain = Math.max(...rawRows.map((r) => r.rawGainDb));
  const ceilingShiftDb = cleanMode ? 0 : Math.max(0, maxRawGain);

  const minRawDelay = Math.min(...rawRows.map((r) => r.rawTotalDelayMs));
  const clusterDelayShiftMs = minRawDelay < 0 ? -minRawDelay : 0;

  return rawRows.map((r) => {
    const finalGainDb = cleanMode
      ? baseCalDb + r.distanceGainDb
      : r.rawGainDb - ceilingShiftDb + options.masterGainDb;
    const linearGain = dbToLinear(finalGainDb);
    const totalDelayMs = r.rawTotalDelayMs + clusterDelayShiftMs;
    const round2 = (v: number) => Math.round(v * 100) / 100;
    return {
      deviceId: r.s.deviceId,
      distanceM: r.d,
      distanceGainDb: round2(r.distanceGainDb),
      rawGainDb: round2(r.rawGainDb),
      ceilingShiftDb: round2(ceilingShiftDb),
      finalGainDb: round2(finalGainDb),
      linearGain: Math.round(linearGain * 10000) / 10000,
      gainPercent: Math.round(linearGain * 100),
      acousticDelayMs: round2(r.acousticDelayMs),
      rawTotalDelayMs: round2(r.rawTotalDelayMs),
      clusterDelayShiftMs: round2(clusterDelayShiftMs),
      totalDelayMs: round2(totalDelayMs),
      bypassLimiter: cleanMode,
    };
  });
}

/**
 * Debounce helper for delay updates (150-300 ms) so speaker dragging never clicks or churns resync.
 */
export class SpatialDelayDebouncer {
  private timer: ReturnType<typeof setTimeout> | null = null;
  private readonly delayMs: number;

  constructor(delayMs = DEFAULT_DELAY_DEBOUNCE_MS) {
    this.delayMs = clamp(delayMs, 150, 300);
  }

  public schedule(fn: () => void): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
    }
    this.timer = setTimeout(() => {
      this.timer = null;
      fn();
    }, this.delayMs);
  }

  public flush(fn: () => void): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
    fn();
  }

  public cancel(): void {
    if (this.timer !== null) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }
}
