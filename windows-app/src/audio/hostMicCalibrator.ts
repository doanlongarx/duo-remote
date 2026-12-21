import {
  DEFAULT_INTER_SWEEP_GAP_MS,
  DEFAULT_NOISE_DURATION_SEC,
  DEFAULT_STABILITY_SPREAD_MS,
  DEFAULT_SWEEP_DURATION_SEC,
  DEFAULT_SWEEP_F_END_HZ,
  DEFAULT_SWEEP_F_START_HZ,
  DEFAULT_SWEEP_LEVEL_DBFS,
  SpeakerCalibrationInput,
  SpeakerCalibrationOutput,
  SweepRepeatMeasurement,
  analyzeSpeakerRepeats,
  computeCalibrationOffsets,
  computeFilteredRmsDb,
  findFirstArrivalPeakSample,
  generateLogSineSweep,
} from './micCalibrationDsp';
import { ComputedSpeakerParams } from './spatialAudioEngine';

export interface MicDeviceOption {
  deviceId: string;
  label: string;
}

export interface HostMicCalibrationCallbacks {
  hostNowUs: () => number;
  playHostSweep: (samples: Float32Array, sampleRate: number, scheduledStartHostUs: number) => Promise<void>;
  sendClientSweep: (payload: {
    type: 'spatial_calibration_sweep';
    version: 1;
    testId: string;
    targetPeerId: string;
    deviceId: string;
    scheduledStartHostUs: number;
    durationMs: number;
    fStartHz: number;
    fEndHz: number;
    levelDb: number;
    acousticDelayMs: number;
    bypassNormalization: boolean;
    bypassMasterGain: boolean;
    bypassLimiter: boolean;
  }) => void;
  onProgress: (text: string) => void;
  onLog?: (message: string, data?: Record<string, unknown>) => void;
  pausePlayback: () => void;
  restoreAfterCalibration: () => void;
}

export interface HostMicCalibrationRunResult {
  ok: boolean;
  error?: string;
  noiseFloorDb: number;
  results: SpeakerCalibrationOutput[];
}

const CAPTURE_WORKLET_CODE = `
class DuoMicCaptureProcessor extends AudioWorkletProcessor {
  constructor() {
    super();
    this.active = true;
    this.port.onmessage = (e) => {
      if (e.data && e.data.type === 'stop') this.active = false;
    };
  }
  process(inputs) {
    if (!this.active) return false;
    const input = inputs[0];
    if (input && input[0] && input[0].length > 0) {
      // Send a copy of raw mono PCM to main thread (never routed to destination!)
      this.port.postMessage(input[0].slice());
    }
    return true;
  }
}
registerProcessor('duo-mic-capture', DuoMicCaptureProcessor);
`;

const VIRTUAL_MIC_RE = /virtual|audiorelay|vb-audio|cable output|voicemeeter|stereo mix/i;

export function isVirtualMicLabel(label: string): boolean {
  return VIRTUAL_MIC_RE.test(label || '');
}

export async function listHostMicrophones(): Promise<MicDeviceOption[]> {
  if (!navigator.mediaDevices?.enumerateDevices) return [];
  try {
    const all = await navigator.mediaDevices.enumerateDevices();
    const mapped = all
      .filter((d) => d.kind === 'audioinput')
      .map((d, idx) => ({
        deviceId: d.deviceId || 'default',
        label: d.label || `Microphone ${idx + 1}`,
      }));
    // Sort real physical microphones ahead of virtual/loopback mics (e.g. Virtual Mic for AudioRelay)
    return mapped.sort((a, b) => {
      const av = isVirtualMicLabel(a.label) ? 1 : 0;
      const bv = isVirtualMicLabel(b.label) ? 1 : 0;
      if (av !== bv) return av - bv;
      return a.label.localeCompare(b.label);
    });
  } catch {
    return [];
  }
}

function sleep(ms: number): Promise<void> {
  return new Promise((res) => setTimeout(res, ms));
}

/**
 * Opens ONE continuous raw microphone session (AEC/NS/AGC disabled, zero monitoring/loopback)
 * with ONE monotonic host clock anchor, records 1.0s noise floor, schedules 3x (or 1x verify)
 * log sine sweeps per speaker through the real playback pipeline, and runs FFT first-arrival
 * cross-correlation + outlier/median stability filtering.
 */
export async function runHostMicCalibration(opts: {
  speakers: Array<{ deviceId: string; name: string; isHost: boolean; distanceM: number; computed: ComputedSpeakerParams }>;
  selectedMicDeviceId: string;
  mode: 'calibrate' | 'verify';
  stabilitySpreadThresholdMs?: number;
  refDeviceId?: string;
  callbacks: HostMicCalibrationCallbacks;
}): Promise<HostMicCalibrationRunResult> {
  const { speakers, selectedMicDeviceId, mode, callbacks } = opts;
  const spreadThresholdMs = opts.stabilitySpreadThresholdMs ?? DEFAULT_STABILITY_SPREAD_MS;
  const repeatsPerSpeaker = mode === 'verify' ? 1 : 3;
  // Use -14 dBFS base RMS (+6 dB headroom boost vs -20 dBFS) for reliable SNR on distant mobile speakers
  const sweepBaseDbfs = -14;

  if (!navigator.mediaDevices?.getUserMedia) {
    return { ok: false, error: 'Trình duyệt/Electron không hỗ trợ Micro (getUserMedia).', noiseFloorDb: -120, results: [] };
  }

  let stream: MediaStream | null = null;
  let micCtx: AudioContext | null = null;
  let workletNode: AudioWorkletNode | null = null;
  let workletUrl = '';

  const chunks: Float32Array[] = [];
  let totalSamples = 0;
  let anchorHostUs = 0;
  let sampleRate = 48000;

  try {
    // Resolve preferred real physical mic if user left selection at 'default'
    let effectiveDeviceId = selectedMicDeviceId && selectedMicDeviceId !== 'default' ? selectedMicDeviceId : undefined;
    if (!effectiveDeviceId) {
      const mics = await listHostMicrophones();
      const firstReal = mics.find((m) => m.deviceId !== 'default' && m.deviceId !== 'communications' && !isVirtualMicLabel(m.label));
      if (firstReal) {
        effectiveDeviceId = firstReal.deviceId;
      }
    }

    // 1. Open single raw mic stream with ALL OS processing disabled
    stream = await navigator.mediaDevices.getUserMedia({
      audio: {
        deviceId: effectiveDeviceId ? { exact: effectiveDeviceId } : undefined,
        echoCancellation: false,
        noiseSuppression: false,
        autoGainControl: false,
        channelCount: 1,
        sampleRate: 48000,
      },
      video: false,
    });
  } catch (err) {
    return {
      ok: false,
      error: `Không thể truy cập Micro (vui lòng cấp quyền Microphone): ${err instanceof Error ? err.message : String(err)}`,
      noiseFloorDb: -120,
      results: [],
    };
  }

  try {
    callbacks.pausePlayback();

    micCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    sampleRate = micCtx.sampleRate || 48000;
    if (micCtx.state === 'suspended') await micCtx.resume();

    const blob = new Blob([CAPTURE_WORKLET_CODE], { type: 'application/javascript' });
    workletUrl = URL.createObjectURL(blob);
    await micCtx.audioWorklet.addModule(workletUrl);

    const source = micCtx.createMediaStreamSource(stream);
    workletNode = new AudioWorkletNode(micCtx, 'duo-mic-capture', {
      numberOfInputs: 1,
      numberOfOutputs: 0, // Zero monitoring/feedback!
    });

    workletNode.port.onmessage = (ev) => {
      const data = ev.data as Float32Array;
      if (!data || data.length === 0) return;
      if (totalSamples === 0) {
        // Single monotonic anchor captured at the exact first sample of this session
        anchorHostUs = callbacks.hostNowUs();
      }
      chunks.push(data);
      totalSamples += data.length;
    };

    source.connect(workletNode);

    // Wait for first audio block anchor
    const waitStart = Date.now();
    while (totalSamples === 0 && Date.now() - waitStart < 1500) {
      await sleep(25);
    }
    if (totalSamples === 0) {
      return { ok: false, error: 'Micro không trả về dữ liệu âm thanh.', noiseFloorDb: -120, results: [] };
    }

    // 2. Measure 1.0 s ambient noise floor
    callbacks.onProgress('Đang đo ồn nền (1.0 s)... Giữ yên lặng!');
    await sleep(DEFAULT_NOISE_DURATION_SEC * 1000);

    const noiseSamples = Math.min(totalSamples, Math.round(sampleRate * DEFAULT_NOISE_DURATION_SEC));
    const mergedNoise = sliceSessionBuffer(chunks, 0, noiseSamples);
    const noiseFloorDb = computeFilteredRmsDb(mergedNoise, sampleRate);
    const micLabel = stream.getAudioTracks()[0]?.label || selectedMicDeviceId || 'default';
    callbacks.onLog?.('Mic calibration started', {
      mode,
      micLabel,
      sampleRate,
      noiseFloorDb: Math.round(noiseFloorDb * 100) / 100,
      speakerCount: speakers.length,
    });

    if (noiseFloorDb <= -115) {
      return {
        ok: false,
        error: `Micro "${micLabel}" đang im lặng hoàn toàn (${noiseFloorDb.toFixed(1)} dBFS). Vui lòng chọn đúng micro thật (ví dụ: Microphone Realtek) và kiểm tra không bị mute.`,
        noiseFloorDb,
        results: [],
      };
    }

    if (noiseFloorDb > -38) {
      return {
        ok: false,
        error: `Phòng quá ồn (${noiseFloorDb.toFixed(1)} dBFS > -38 dBFS). Vui lòng tạm tắt nhạc/giữ yên lặng rồi đo lại (giữ nguyên thông số đo cũ).`,
        noiseFloorDb,
        results: [],
      };
    }

    // 3. Schedule sweeps sequentially per speaker while ONE mic session keeps recording continuously
    const testId = `cal-${Date.now()}`;
    const referenceSweep = generateLogSineSweep(
      sampleRate,
      DEFAULT_SWEEP_DURATION_SEC,
      DEFAULT_SWEEP_F_START_HZ,
      DEFAULT_SWEEP_F_END_HZ,
      sweepBaseDbfs,
      0
    );

    const scheduledEvents: Array<{
      deviceId: string;
      tTriggerHostUs: number;
      sweepDelayMs: number;
    }> = [];

    for (let si = 0; si < speakers.length; si++) {
      const sp = speakers[si];
      for (let k = 0; k < repeatsPerSpeaker; k++) {
        callbacks.onProgress(
          `${mode === 'verify' ? 'Đo xác nhận' : 'Đo loa'} ${sp.name} (lần ${k + 1}/${repeatsPerSpeaker})...`
        );
        const leadUs = sp.isHost ? 200_000 : k === 0 ? 600_000 : 400_000;
        const tTriggerHostUs = Math.round(callbacks.hostNowUs() + leadUs);
        const appliedDelayMs = mode === 'verify' ? sp.computed.totalDelayMs : sp.computed.acousticDelayMs;
        const extraDb = mode === 'verify' ? sp.computed.finalGainDb : sp.computed.distanceGainDb;
        const sweepBuf = generateLogSineSweep(
          sampleRate,
          DEFAULT_SWEEP_DURATION_SEC,
          DEFAULT_SWEEP_F_START_HZ,
          DEFAULT_SWEEP_F_END_HZ,
          sweepBaseDbfs,
          extraDb
        );

        scheduledEvents.push({
          deviceId: sp.deviceId,
          tTriggerHostUs,
          sweepDelayMs: appliedDelayMs,
        });

        if (sp.isHost) {
          await callbacks.playHostSweep(
            sweepBuf,
            sampleRate,
            tTriggerHostUs + Math.round(appliedDelayMs * 1000)
          );
        } else {
          callbacks.sendClientSweep({
            type: 'spatial_calibration_sweep',
            version: 1,
            testId,
            targetPeerId: sp.deviceId,
            deviceId: sp.deviceId,
            scheduledStartHostUs: tTriggerHostUs + Math.round(appliedDelayMs * 1000),
            durationMs: Math.round(DEFAULT_SWEEP_DURATION_SEC * 1000),
            fStartHz: DEFAULT_SWEEP_F_START_HZ,
            fEndHz: DEFAULT_SWEEP_F_END_HZ,
            levelDb: sweepBaseDbfs + extraDb,
            acousticDelayMs: appliedDelayMs,
            bypassNormalization: mode === 'calibrate',
            bypassMasterGain: mode === 'calibrate',
            bypassLimiter: mode === 'calibrate',
          });
        }

        const waitMs =
          Math.ceil(leadUs / 1000) +
          Math.ceil(appliedDelayMs) +
          Math.ceil(DEFAULT_SWEEP_DURATION_SEC * 1000) +
          DEFAULT_INTER_SWEEP_GAP_MS;
        await sleep(waitMs);
      }
    }

    // Close capture cleanly before DSP slicing
    workletNode.port.postMessage({ type: 'stop' });
    const fullBuffer = flattenChunks(chunks, totalSamples);

    // 4. Slice each repeat window using the single monotonic anchorHostUs
    const speakerInputs: SpeakerCalibrationInput[] = speakers.map((sp) => {
      const evs = scheduledEvents.filter((e) => e.deviceId === sp.deviceId);
      const repeats: SweepRepeatMeasurement[] = [];

      for (const ev of evs) {
        const triggerOffsetSec = (ev.tTriggerHostUs - anchorHostUs) / 1_000_000;
        const winStartSample = Math.max(0, Math.floor(triggerOffsetSec * sampleRate));
        const winLenSamples = Math.round(sampleRate * (DEFAULT_SWEEP_DURATION_SEC + 0.35));
        const winEndSample = Math.min(fullBuffer.length, winStartSample + winLenSamples);
        if (winEndSample <= winStartSample + 256) continue;

        const seg = fullBuffer.subarray(winStartSample, winEndSample);
        // Skip impossible 0-12 ms acoustic+DAC+ADC floor so early correlation sidelobes never trigger false peaks
        const searchStart = Math.min(seg.length - 1, Math.round(sampleRate * 0.012));
        const searchEnd = Math.min(seg.length - 1, Math.round(sampleRate * 0.35));
        const peak = findFirstArrivalPeakSample(seg, referenceSweep, searchStart, searchEnd);
        const tPeakMs = ((winStartSample + peak.peakSampleIdx) / sampleRate) * 1000 + anchorHostUs / 1000;
        const tTriggerMs = ev.tTriggerHostUs / 1000;

        // Filtered RMS strictly over the active sweep energy window (200 Hz - 4 kHz)
        const rmsStart = Math.max(0, peak.peakSampleIdx);
        const rmsEnd = Math.min(seg.length, rmsStart + referenceSweep.length);
        const measuredRmsDb = computeFilteredRmsDb(seg.subarray(rmsStart, rmsEnd), sampleRate);

        repeats.push({ tTriggerMs, tPeakMs, measuredRmsDb });
      }

      const analysis =
        mode === 'verify' && repeats.length === 1
          ? {
              stable: repeats[0].measuredRmsDb - noiseFloorDb >= 10,
              reason: repeats[0].measuredRmsDb - noiseFloorDb >= 10 ? undefined : 'SNR < 10 dB',
              validCount: 1,
              rejectedSnrCount: 0,
              rejectedOutlierCount: 0,
              medianTMicMs: repeats[0].tPeakMs - repeats[0].tTriggerMs,
              medianRmsDb: repeats[0].measuredRmsDb,
              spreadMs: 0,
              rmsSpreadDb: 0,
              snrDb: repeats[0].measuredRmsDb - noiseFloorDb,
            }
          : analyzeSpeakerRepeats(repeats, noiseFloorDb, spreadThresholdMs);

      return { deviceId: sp.deviceId, distanceM: sp.distanceM, analysis };
    });

    const results = computeCalibrationOffsets(speakerInputs, opts.refDeviceId);
    for (let i = 0; i < results.length; i++) {
      const r = results[i];
      const inp = speakerInputs[i];
      callbacks.onLog?.('Mic calibration speaker result', {
        mode,
        deviceId: r.deviceId,
        validRepeats: inp.analysis.validCount,
        totalBufferSamples: fullBuffer.length,
        noiseFloorDb: Math.round(noiseFloorDb * 100) / 100,
        measuredRmsDb: r.measuredRmsDb,
        snrDb: r.snrDb,
        medianTMicMs: inp.analysis.medianTMicMs,
        spreadMs: r.spreadMs,
        residualMs: r.residualMs,
        micGainOffsetDb: r.micGainOffsetDb,
        appliedMicDelayOffsetMs: r.appliedMicDelayOffsetMs,
        stable: r.stable,
        reason: r.reason || '',
      });
    }
    return { ok: true, noiseFloorDb: Math.round(noiseFloorDb * 100) / 100, results };
  } catch (err) {
    return {
      ok: false,
      error: `Lỗi đo micro: ${err instanceof Error ? err.message : String(err)}`,
      noiseFloorDb: -120,
      results: [],
    };
  } finally {
    try { workletNode?.port.postMessage({ type: 'stop' }); } catch { /* ignore */ }
    try { workletNode?.disconnect(); } catch { /* ignore */ }
    try { stream?.getTracks().forEach((tr) => tr.stop()); } catch { /* ignore */ }
    try { void micCtx?.close(); } catch { /* ignore */ }
    if (workletUrl) {
      try { URL.revokeObjectURL(workletUrl); } catch { /* ignore */ }
    }
    callbacks.restoreAfterCalibration();
  }
}

function flattenChunks(chunks: Float32Array[], total: number): Float32Array {
  const out = new Float32Array(total);
  let off = 0;
  for (const c of chunks) {
    out.set(c, off);
    off += c.length;
  }
  return out;
}

function sliceSessionBuffer(chunks: Float32Array[], start: number, end: number): Float32Array {
  const len = Math.max(0, end - start);
  const out = new Float32Array(len);
  let written = 0;
  let cursor = 0;
  for (const c of chunks) {
    const cEnd = cursor + c.length;
    if (cEnd > start && cursor < end) {
      const s = Math.max(0, start - cursor);
      const e = Math.min(c.length, end - cursor);
      out.set(c.subarray(s, e), written);
      written += e - s;
    }
    cursor = cEnd;
    if (written >= len) break;
  }
  return out;
}
