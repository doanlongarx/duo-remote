import { describe, it } from 'node:test';
import assert from 'node:assert/strict';

import {
  clampDistanceMeters,
  computeCalibrationHardwareVolumePct,
  computeEnsembleGainAllocation,
  computeSpatialParams,
  computeVerifyFineTrim,
  distanceFromCoords,
  metersToPixels,
  pixelsToMeters,
  setSpeakerDistance,
  snapMeters,
} from '../src/audio/spatialAudioEngine.ts';
import {
  analyzeSpeakerRepeats,
  computeCalibrationOffsets,
  computeFilteredRmsDb,
  findFirstArrivalPeakSample,
  generateLogSineSweep,
} from '../src/audio/micCalibrationDsp.ts';

const approx = (actual: number, expected: number, tol = 0.05, msg?: string) => {
  assert.ok(Math.abs(actual - expected) <= tol, `${msg || ''} expected ${expected}, got ${actual} (tol ${tol})`);
};

describe('SpatialAudioEngine & MicCalibrationDsp (shared matrix)', () => {
  it('1. 0.1m distance -> gain_db / delay_ms boundaries, ceiling normalization & negative delay shift', () => {
    assert.equal(clampDistanceMeters(0.01), 0.1);
    assert.equal(clampDistanceMeters(25.0), 10.0);
    assert.equal(snapMeters(1.24), 1.2);
    assert.equal(snapMeters(1.26), 1.3);

    const p = setSpeakerDistance(0, 0, 2.5);
    assert.equal(distanceFromCoords(p.xMeters, p.yMeters), 2.5);

    // Distant multi-speaker setup + positive manualTrimDb triggers ceiling normalization
    const res = computeSpatialParams(
      [
        { deviceId: 'near', xMeters: 0, yMeters: 0.1, manualTrimDb: 4, micGainOffsetDb: 0, micDelayOffsetMs: 0, baseSyncDelayMs: 0 },
        { deviceId: 'far', xMeters: 0, yMeters: 10.0, manualTrimDb: 2, micGainOffsetDb: 0, micDelayOffsetMs: 0, baseSyncDelayMs: 0 },
      ],
      { mode: 'auto', attenuationK: 0.7, masterGainDb: 0 }
    );
    const near = res.find((r) => r.deviceId === 'near')!;
    const far = res.find((r) => r.deviceId === 'far')!;
    assert.equal(near.distanceM, 0.1);
    assert.equal(far.distanceM, 10.0);
    assert.equal(far.distanceGainDb, 12.0, 'clamped to +12 dB');
    assert.equal(far.rawGainDb, 14.0);
    assert.equal(far.ceilingShiftDb, 14.0);
    assert.equal(far.finalGainDb, 0.0, 'normalized down to 0 dB ceiling');
    assert.equal(far.acousticDelayMs, 0.0, 'farthest speaker has 0 ms acoustic delay');
    approx(near.acousticDelayMs, ((10.0 - 0.1) / 343.0) * 1000, 0.05, 'near acoustic delay');

    // Negative totalDelayMs shifts entire cluster up so min == 0
    const shifted = computeSpatialParams(
      [
        { deviceId: 'a', xMeters: 0, yMeters: 2.0, manualTrimDb: 0, micGainOffsetDb: 0, micDelayOffsetMs: -12, baseSyncDelayMs: 2 },
        { deviceId: 'b', xMeters: 0, yMeters: 2.0, manualTrimDb: 0, micGainOffsetDb: 0, micDelayOffsetMs: 3, baseSyncDelayMs: 2 },
      ],
      { mode: 'auto', attenuationK: 0.7, masterGainDb: 0 }
    );
    approx(shifted[0].totalDelayMs, 0.0, 0.01);
    approx(shifted[1].totalDelayMs, 15.0, 0.01);
    approx(shifted[0].clusterDelayShiftMs, 10.0, 0.01);
  });

  it('2. meters <-> pixels roundtrip across multiple zoom levels (0.5x, 1.0x, 1.5x, 2.0x)', () => {
    for (const zoom of [0.5, 1.0, 1.5, 2.0]) {
      const view = { widthPx: 800, heightPx: 600, gridCellMeters: 0.5, baseCellPx: 42, zoom };
      const px = metersToPixels(-1.5, 2.3, view);
      const back = pixelsToMeters(px.px, px.py, view, true);
      assert.equal(back.xMeters, -1.5, `zoom=${zoom} x`);
      assert.equal(back.yMeters, 2.3, `zoom=${zoom} y`);
    }
  });

  it('3. Filtered RMS (200 Hz - 4 kHz) passes 1 kHz and strongly attenuates 50 Hz & 12 kHz', () => {
    const sr = 48000;
    const makeTone = (freq: number, amp = 0.5) => {
      const arr = new Float32Array(sr / 2);
      for (let i = 0; i < arr.length; i++) arr[i] = amp * Math.sin((2 * Math.PI * freq * i) / sr);
      return arr;
    };
    const db50 = computeFilteredRmsDb(makeTone(50), sr);
    const db1k = computeFilteredRmsDb(makeTone(1000), sr);
    const db12k = computeFilteredRmsDb(makeTone(12000), sr);
    approx(db1k, -9.03, 0.5, '1 kHz tone RMS (~0.5 / sqrt(2) = -9.03 dBFS)');
    assert.ok(db50 < db1k - 20, `50 Hz should be attenuated >20 dB vs 1 kHz (got ${db50} vs ${db1k})`);
    assert.ok(db12k < db1k - 15, `12 kHz should be attenuated >15 dB vs 1 kHz (got ${db12k} vs ${db1k})`);
  });

  it('4. t_mic strictly excludes inter-repeat silence gap', () => {
    // Repeat 1 triggers at 1000ms, peak at 1025ms -> t_mic = 25ms
    // Repeat 2 triggers at 2600ms (after 400ms gap), peak at 2626ms -> t_mic = 26ms
    // Repeat 3 triggers at 4200ms, peak at 4225.5ms -> t_mic = 25.5ms
    const analysis = analyzeSpeakerRepeats(
      [
        { tTriggerMs: 1000, tPeakMs: 1025, measuredRmsDb: -25 },
        { tTriggerMs: 2600, tPeakMs: 2626, measuredRmsDb: -25.2 },
        { tTriggerMs: 4200, tPeakMs: 4225.5, measuredRmsDb: -24.8 },
      ],
      -55,
      5
    );
    assert.equal(analysis.stable, true);
    approx(analysis.medianTMicMs, 25.5, 0.01);
  });

  it('5. First-arrival peak detection chooses earlier direct path over stronger echo (1.5x)', () => {
    const sr = 48000;
    const ref = generateLogSineSweep(sr, 0.08, 200, 8000, -20, 0);
    const rec = new Float32Array(ref.length + 12000);
    const directIdx = 1200; // 25 ms
    const echoIdx = 4800; // 100 ms (1.5x louder!)
    for (let i = 0; i < ref.length; i++) {
      rec[directIdx + i] += ref[i] * 1.0;
      rec[echoIdx + i] += ref[i] * 1.5;
    }
    const peak = findFirstArrivalPeakSample(rec, ref, 0, 8000, 0.45);
    assert.ok(Math.abs(peak.peakSampleIdx - directIdx) <= 8, `expected direct ~${directIdx}, got ${peak.peakSampleIdx}`);
  });

  it('6. Median & outlier filter with STABILITY_SPREAD_THRESHOLD_MS = 5', () => {
    // [100, 101, 120] -> drops 120 outlier -> median(100, 101) = 100.5, stable!
    const a = analyzeSpeakerRepeats(
      [
        { tTriggerMs: 0, tPeakMs: 100, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 101, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 120, measuredRmsDb: -25 },
      ],
      -55,
      5
    );
    assert.equal(a.stable, true);
    approx(a.medianTMicMs, 100.5, 0.01);
    assert.equal(a.rejectedOutlierCount, 1);

    // [100, 108, 117] -> unstable!
    const b = analyzeSpeakerRepeats(
      [
        { tTriggerMs: 0, tPeakMs: 100, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 108, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 117, measuredRmsDb: -25 },
      ],
      -55,
      5
    );
    assert.equal(b.stable, false);

    // [100, 103.5, 107] -> spread 7 > 5 -> unstable!
    const c = analyzeSpeakerRepeats(
      [
        { tTriggerMs: 0, tPeakMs: 100, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 103.5, measuredRmsDb: -25 },
        { tTriggerMs: 0, tPeakMs: 107, measuredRmsDb: -25 },
      ],
      -55,
      5
    );
    assert.equal(c.stable, false);
  });

  it('7. Offset sign (-residualMs), SNR >= 10 dB gate, +-6 dB clamp & 250 ms pipeline cutoff', () => {
    // SNR gate: -48 dB vs -55 dB floor = 7 dB < 10 dB -> rejected!
    const lowSnr = analyzeSpeakerRepeats(
      [
        { tTriggerMs: 0, tPeakMs: 20, measuredRmsDb: -48 },
        { tTriggerMs: 0, tPeakMs: 20.5, measuredRmsDb: -48 },
        { tTriggerMs: 0, tPeakMs: 20.2, measuredRmsDb: -48 },
      ],
      -55,
      5
    );
    assert.equal(lowSnr.stable, false);

    const offsets = computeCalibrationOffsets(
      [
        {
          deviceId: 'ref',
          distanceM: 0.4,
          analysis: {
            stable: true, validCount: 3, rejectedSnrCount: 0, rejectedOutlierCount: 0,
            medianTMicMs: 106.13, medianRmsDb: -23.59, spreadMs: 0.25, rmsSpreadDb: 0.2, snrDb: 30,
          },
        },
        {
          deviceId: 'fastAndroid',
          distanceM: 1.8,
          analysis: {
            stable: true, validCount: 3, rejectedSnrCount: 0, rejectedOutlierCount: 0,
            medianTMicMs: 41.53, medianRmsDb: -35, spreadMs: 0.36, rmsSpreadDb: 0.2, snrDb: 28,
          },
        },
        {
          deviceId: 'slowHuawei',
          distanceM: 1.8,
          analysis: {
            stable: true, validCount: 2, rejectedSnrCount: 1, rejectedOutlierCount: 0,
            medianTMicMs: 153.54, medianRmsDb: -28.73, spreadMs: 0.01, rmsSpreadDb: 0.2, snrDb: 25,
          },
        },
        {
          deviceId: 'bogus300',
          distanceM: 2.0,
          analysis: {
            stable: true, validCount: 3, rejectedSnrCount: 0, rejectedOutlierCount: 0,
            medianTMicMs: 420, medianRmsDb: -15, spreadMs: 0.5, rmsSpreadDb: 0.2, snrDb: 40,
          },
        },
      ],
      'ref'
    );
    const fast = offsets.find((o) => o.deviceId === 'fastAndroid')!;
    const slow = offsets.find((o) => o.deviceId === 'slowHuawei')!;
    const bogus = offsets.find((o) => o.deviceId === 'bogus300')!;

    approx(fast.residualMs, -64.6, 0.02);
    approx(fast.appliedMicDelayOffsetMs, 64.6, 0.02, '64.6 ms cross-platform pipeline offset MUST be compensated');
    assert.equal(fast.delayWarning, false);
    assert.equal(fast.micGainOffsetDb, 6.0, 'clamped to +6 dB');

    approx(slow.residualMs, 47.41, 0.02);
    approx(slow.appliedMicDelayOffsetMs, -47.41, 0.02, '47.41 ms HarmonyOS offset MUST be compensated');
    assert.equal(slow.delayWarning, false);

    assert.equal(bogus.delayWarning, true);
    assert.equal(bogus.appliedMicDelayOffsetMs, 0.0, 'cutoff > 250 ms must not apply');
    assert.equal(bogus.micGainOffsetDb, -6.0, 'clamped to -6 dB');
  });

  it('8. Clean recalibration mode ignores trim/distance/offsets; isMicCalibrated avoids double gain & RTT spikes', () => {
    const clean = computeSpatialParams(
      [
        { deviceId: 's1', xMeters: 0, yMeters: 0.4, manualTrimDb: 5, micGainOffsetDb: -3, micDelayOffsetMs: 9, baseSyncDelayMs: 10 },
        { deviceId: 's2', xMeters: 0, yMeters: 2.1, manualTrimDb: -4, micGainOffsetDb: 4, micDelayOffsetMs: -8, baseSyncDelayMs: 444 },
      ],
      { mode: 'auto', attenuationK: 0.7, masterGainDb: 6, calibrationCleanMode: true, calibrationBaseLevelDb: -14 }
    );
    const s1 = clean.find((r) => r.deviceId === 's1')!;
    const s2 = clean.find((r) => r.deviceId === 's2')!;
    assert.equal(s1.bypassLimiter, true);
    assert.equal(s1.ceilingShiftDb, 0);
    approx(s1.finalGainDb, -14.0, 0.01);
    approx(s2.finalGainDb, -14.0, 0.01, 'clean sweep must be flat digital level across all distances');
    approx(s1.totalDelayMs, 0.0, 0.01);
    approx(s2.totalDelayMs, 0.0, 0.01);

    // After real mic calibration (matching 12:26:38 real log):
    const aligned = computeSpatialParams(
      [
        { deviceId: 'pc', xMeters: 0, yMeters: 0.4, manualTrimDb: 0, micGainOffsetDb: -0.12, micDelayOffsetMs: 0, baseSyncDelayMs: 0, isMicCalibrated: true },
        { deviceId: 'xiaomi', xMeters: -1.2, yMeters: -1.3, manualTrimDb: 0, micGainOffsetDb: -0.03, micDelayOffsetMs: 64.6, baseSyncDelayMs: 444, isMicCalibrated: true },
        { deviceId: 'huawei', xMeters: 1.2, yMeters: -1.3, manualTrimDb: 0, micGainOffsetDb: -0.13, micDelayOffsetMs: -47.41, baseSyncDelayMs: 18, isMicCalibrated: true },
      ],
      { mode: 'auto', attenuationK: 0.7, masterGainDb: 0 }
    );
    const pc = aligned.find((r) => r.deviceId === 'pc')!;
    const xiaomi = aligned.find((r) => r.deviceId === 'xiaomi')!;
    const huawei = aligned.find((r) => r.deviceId === 'huawei')!;
    approx(pc.finalGainDb, -0.12, 0.01, 'PC Host must NOT be double-attenuated by -10.2 dB');
    approx(huawei.totalDelayMs, 0.0, 0.01, 'slowest speaker becomes 0 ms anchor');
    approx(pc.totalDelayMs, 47.41, 0.01);
    approx(xiaomi.totalDelayMs, 112.01, 0.01, 'raw 444 ms RTT spike ignored after mic calibration');
  });

  it('9. Distance-based hardware calibration volume staging scales near->50% and far->up to 92%', () => {
    assert.equal(computeCalibrationHardwareVolumePct(0.2, 0.2), 50);
    assert.equal(computeCalibrationHardwareVolumePct(1.0, 0.2), 74);
    assert.equal(computeCalibrationHardwareVolumePct(1.1, 0.2), 76);
    assert.equal(computeCalibrationHardwareVolumePct(1.4, 0.2), 80);
    assert.equal(computeCalibrationHardwareVolumePct(10.0, 0.1), 92, 'clamped to 92%');
  });

  it('10. Ensemble gain allocation coordinates hardware volume + fine DSP micGainOffsetDb', () => {
    // Weak phone speaker needs +10 dB -> hardware rises from 50% to 85% (+35%), DSP ~0 dB
    const weak = computeEnsembleGainAllocation({ stagedVolumePct: 50, rawNeededDb: 10 });
    assert.equal(weak.targetHardwareVolumePct, 85);
    approx(weak.dspMicGainOffsetDb, 0, 0.05);

    // Loud laptop speaker needs -6 dB -> hardware drops from 50% to 29% (-21%), DSP ~0 dB
    const loud = computeEnsembleGainAllocation({ stagedVolumePct: 50, rawNeededDb: -6 });
    assert.equal(loud.targetHardwareVolumePct, 29);
    approx(loud.dspMicGainOffsetDb, 0, 0.05);

    // Very weak phone already near ceiling (86%) needing +8 dB -> hardware caps at 88% (avoids steep 90-100% Dolby curve), DSP takes remainder (clamped <= +6 dB)
    const nearCap = computeEnsembleGainAllocation({ stagedVolumePct: 86, rawNeededDb: 8 });
    assert.equal(nearCap.targetHardwareVolumePct, 88);
    assert.ok(nearCap.dspMicGainOffsetDb > 5 && nearCap.dspMicGainOffsetDb <= 6);
  });

  it('11. Verify closed-loop fine trim & early sidelobe rejection (firstPeakRatio=0.62)', () => {
    const trimmed = computeVerifyFineTrim({
      currentMicGainOffsetDb: 0.2,
      currentMicDelayOffsetMs: 40.0,
      rawDeltaDb: -1.0,
      residualMs: 1.5,
    });
    approx(trimmed.gainTrimDb, -0.7, 0.01);
    approx(trimmed.micGainOffsetDb, -0.5, 0.01);
    approx(trimmed.delayTrimMs, -1.05, 0.01);
    approx(trimmed.micDelayOffsetMs, 38.95, 0.01);

    // Ensure clamps prevent overshoot
    const clamped = computeVerifyFineTrim({
      currentMicGainOffsetDb: 5.5,
      currentMicDelayOffsetMs: 20.0,
      rawDeltaDb: 10.0,
      residualMs: -40.0,
    });
    approx(clamped.gainTrimDb, 2.0, 0.01);
    approx(clamped.micGainOffsetDb, 6.0, 0.01);
    approx(clamped.delayTrimMs, 15.0, 0.01);
    approx(clamped.micDelayOffsetMs, 35.0, 0.01);

    // Early correlation sidelobe (0.5x at 4ms) must be rejected by default firstPeakRatio=0.62 in favor of real 1.0x peak at 55ms
    const sr = 48000;
    const ref = generateLogSineSweep(sr, 0.08, 200, 8000, -20, 0);
    const rec = new Float32Array(ref.length + 12000);
    const sidelobeIdx = Math.round(sr * 0.004);
    const realIdx = Math.round(sr * 0.055);
    for (let i = 0; i < ref.length; i++) {
      rec[sidelobeIdx + i] += ref[i] * 0.5;
      rec[realIdx + i] += ref[i] * 1.0;
    }
    const peak = findFirstArrivalPeakSample(rec, ref, 0, 8000);
    assert.ok(Math.abs(peak.peakSampleIdx - realIdx) <= 8, `expected real peak ~${realIdx}, got ${peak.peakSampleIdx}`);
  });
});
