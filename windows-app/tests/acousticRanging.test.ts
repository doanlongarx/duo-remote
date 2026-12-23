import test from 'node:test';
import assert from 'node:assert/strict';
import {
  AUDIBLE_FALLBACK_F_HIGH_HZ,
  AUDIBLE_FALLBACK_F_LOW_HZ,
  ULTRASONIC_F_HIGH_HZ,
  ULTRASONIC_F_LOW_HZ,
  aggregateRangingRounds,
  combineStereoChannelRangingResults,
  computePingPongDistanceMeters,
  findChirpArrivalSample,
  generateLinearChirp,
} from '../src/audio/acousticRangingDsp.ts';
import { SPEED_OF_SOUND_M_S } from '../src/audio/spatialAudioEngine.ts';
import { solveSpatialLayout2D } from '../src/audio/acousticTrilateration.ts';

function addDelayedSignal(
  dst: Float32Array,
  src: Float32Array,
  delaySamples: number,
  gain: number
): void {
  // Fractional linear interpolation so sub-sample true delays are preserved
  const base = Math.floor(delaySamples);
  const frac = delaySamples - base;
  for (let i = 0; i < src.length; i++) {
    const idx0 = base + i;
    const idx1 = idx0 + 1;
    const v = src[i] * gain;
    if (idx0 >= 0 && idx0 < dst.length) dst[idx0] += v * (1 - frac);
    if (idx1 >= 0 && idx1 < dst.length) dst[idx1] += v * frac;
  }
}

function addDeterministicNoise(buf: Float32Array, amplitude: number, seedStart = 1337): void {
  let s = seedStart >>> 0;
  for (let i = 0; i < buf.length; i++) {
    s = (Math.imul(1664525, s) + 1013904223) >>> 0;
    const u = (s / 0xffffffff) * 2 - 1;
    buf[i] += u * amplitude;
  }
}

/**
 * Full physical acoustic ping-pong simulator with realistic asymmetric Android & Windows
 * playback/capture latencies, independent device clock offsets, room wall echo, and noise.
 */
function simulatePingPong(opts: {
  trueDistanceM: number;
  hostSr?: number;
  peerSr?: number;
  fLowHz?: number;
  fHighHz?: number;
  hostPlayLatencyMs?: number;
  hostMicLatencyMs?: number;
  peerPlayLatencyMs?: number;
  peerMicLatencyMs?: number;
  dSelfHostM?: number;
  dSelfPeerM?: number;
  noiseAmp?: number;
  addWallEcho?: boolean;
}) {
  const hostSr = opts.hostSr ?? 48000;
  const peerSr = opts.peerSr ?? 48000;
  const fLowHz = opts.fLowHz ?? ULTRASONIC_F_LOW_HZ;
  const fHighHz = opts.fHighHz ?? ULTRASONIC_F_HIGH_HZ;
  const chirpSec = 0.065;
  const dSelfHostM = opts.dSelfHostM ?? 0.08;
  const dSelfPeerM = opts.dSelfPeerM ?? 0.08;

  // True physical time axis (seconds, common world clock)
  // Host mic starts at t = 0.000 s (with hostMicLatencyMs internal capture delay)
  // Peer mic starts at t = 0.130 s (unsynchronized clock + peerMicLatencyMs capture delay)
  const hostMicStartWorldSec = 0.0 + (opts.hostMicLatencyMs ?? 22) / 1000;
  const peerMicStartWorldSec = 0.13 + (opts.peerMicLatencyMs ?? 39) / 1000;

  // Host triggers Ping at world t = 0.200 s; speaker emits after Windows playback latency (+55 ms)
  const pingEmitWorldSec = 0.2 + (opts.hostPlayLatencyMs ?? 55) / 1000;
  // Peer triggers Pong at world t = 0.680 s; speaker emits after Android playback latency (+115 ms)
  const pongEmitWorldSec = 0.68 + (opts.peerPlayLatencyMs ?? 115) / 1000;

  // Acoustic arrival times at Host Mic and Peer Mic
  const tPingAtHostMic = pingEmitWorldSec + dSelfHostM / SPEED_OF_SOUND_M_S;
  const tPingAtPeerMic = pingEmitWorldSec + opts.trueDistanceM / SPEED_OF_SOUND_M_S;
  const tPongAtPeerMic = pongEmitWorldSec + dSelfPeerM / SPEED_OF_SOUND_M_S;
  const tPongAtHostMic = pongEmitWorldSec + opts.trueDistanceM / SPEED_OF_SOUND_M_S;

  const hostRec = new Float32Array(Math.round(hostSr * 1.4));
  const peerRec = new Float32Array(Math.round(peerSr * 1.4));

  const pingHostWave = generateLinearChirp(hostSr, chirpSec, fLowHz, fHighHz, 0.85);
  const pongHostWave = generateLinearChirp(hostSr, chirpSec, fHighHz, fLowHz, 0.85);
  const pingPeerWave = generateLinearChirp(peerSr, chirpSec, fLowHz, fHighHz, 0.85);
  const pongPeerWave = generateLinearChirp(peerSr, chirpSec, fHighHz, fLowHz, 0.85);

  // Place direct arrivals
  addDelayedSignal(hostRec, pingHostWave, (tPingAtHostMic - hostMicStartWorldSec) * hostSr, 0.9);
  addDelayedSignal(hostRec, pongHostWave, (tPongAtHostMic - hostMicStartWorldSec) * hostSr, 0.25);
  addDelayedSignal(peerRec, pingPeerWave, (tPingAtPeerMic - peerMicStartWorldSec) * peerSr, 0.25);
  addDelayedSignal(peerRec, pongPeerWave, (tPongAtPeerMic - peerMicStartWorldSec) * peerSr, 0.9);

  // Optional room wall echo (+8 ms later, 45% of direct path)
  if (opts.addWallEcho) {
    addDelayedSignal(hostRec, pongHostWave, (tPongAtHostMic + 0.008 - hostMicStartWorldSec) * hostSr, 0.11);
    addDelayedSignal(peerRec, pingPeerWave, (tPingAtPeerMic + 0.008 - peerMicStartWorldSec) * peerSr, 0.11);
  }

  addDeterministicNoise(hostRec, opts.noiseAmp ?? 0.012, 101);
  addDeterministicNoise(peerRec, opts.noiseAmp ?? 0.012, 202);

  // Run exact production detectors on both ends
  const hostPing = findChirpArrivalSample(hostRec, pingHostWave, hostSr, fLowHz, fHighHz);
  const hostPong = findChirpArrivalSample(
    hostRec,
    pongHostWave,
    hostSr,
    fLowHz,
    fHighHz,
    Math.round(hostPing.sampleIdx + hostSr * 0.12),
    hostRec.length
  );
  const peerPong = findChirpArrivalSample(peerRec, pongPeerWave, peerSr, fLowHz, fHighHz, Math.round(peerSr * 0.4), peerRec.length);
  const peerPing = findChirpArrivalSample(peerRec, pingPeerWave, peerSr, fLowHz, fHighHz, 0, Math.round(peerPong.sampleIdx - peerSr * 0.04));

  const deltaASamples = hostPong.sampleIdx - hostPing.sampleIdx;
  const deltaBSamples = peerPong.sampleIdx - peerPing.sampleIdx;

  return computePingPongDistanceMeters({
    deltaASamples,
    deltaBSamples,
    sampleRate: hostSr,
    peerSampleRate: peerSr,
    dSelfHostM,
    dSelfPeerM,
    snrHostPingDb: hostPing.snrDb,
    snrHostPongDb: hostPong.snrDb,
    snrPeerPingDb: peerPing.snrDb,
    snrPeerPongDb: peerPong.snrDb,
    band: fLowHz >= 15000 ? 'ultrasonic' : 'audible',
  });
}

test('Near-ultrasonic 18-20 kHz two-way ping-pong cancels asymmetric Windows/Android buffer delays within 2 cm', () => {
  for (const trueDist of [0.5, 1.45, 3.2]) {
    const out = simulatePingPong({
      trueDistanceM: trueDist,
      hostPlayLatencyMs: 63,
      hostMicLatencyMs: 24,
      peerPlayLatencyMs: 128,
      peerMicLatencyMs: 41,
      addWallEcho: true,
      noiseAmp: 0.015,
    });
    assert.equal(out.ok, true, `Expected ok for ${trueDist} m, got ${out.reason}`);
    const errCm = Math.abs(out.distanceM - trueDist) * 100;
    assert.ok(errCm < 2.0, `Expected < 2.0 cm error for ${trueDist} m, got ${errCm.toFixed(2)} cm (est=${out.distanceM.toFixed(4)} m)`);
  }
});

test('Audible 7-11 kHz fallback and mismatched 44.1 kHz Host / 48 kHz Peer sample rates stay within 2 cm', () => {
  const out = simulatePingPong({
    trueDistanceM: 2.15,
    hostSr: 44100,
    peerSr: 48000,
    fLowHz: AUDIBLE_FALLBACK_F_LOW_HZ,
    fHighHz: AUDIBLE_FALLBACK_F_HIGH_HZ,
    hostPlayLatencyMs: 48,
    peerPlayLatencyMs: 95,
    addWallEcho: true,
  });
  assert.equal(out.ok, true, `Expected ok for mismatched SR, got ${out.reason}`);
  const errCm = Math.abs(out.distanceM - 2.15) * 100;
  assert.ok(errCm < 2.0, `Expected < 2.0 cm error for 44.1k/48k, got ${errCm.toFixed(2)} cm (est=${out.distanceM.toFixed(4)} m)`);
});

test('Low SNR ultrasonic signal fails cleanly so Host triggers automatic 7-11 kHz fallback', () => {
  const out = computePingPongDistanceMeters({
    deltaASamples: 24000,
    deltaBSamples: 23500,
    sampleRate: 48000,
    snrHostPingDb: 28,
    snrHostPongDb: 5.2,
    snrPeerPingDb: 18,
    snrPeerPongDb: 30,
    band: 'ultrasonic',
  });
  assert.equal(out.ok, false);
  assert.ok(out.minSnrDb < 8.5);
});

test('aggregateRangingRounds rejects single-round multipath outlier and prefers shortest consistent cluster', () => {
  const agg = aggregateRangingRounds('and-1', 'MNA-AL00', [
    { out: { ok: true, distanceM: 2.68, roundTripSamples: 726, minSnrDb: 21 }, band: 'ultrasonic' },
    { out: { ok: true, distanceM: 3.81, roundTripSamples: 1042, minSnrDb: 18 }, band: 'ultrasonic' }, // wall bounce
    { out: { ok: true, distanceM: 3.82, roundTripSamples: 1045, minSnrDb: 19 }, band: 'ultrasonic' }, // wall bounce
    { out: { ok: true, distanceM: 2.71, roundTripSamples: 734, minSnrDb: 22 }, band: 'ultrasonic' },
  ]);
  assert.equal(agg.ok, true);
  assert.equal(agg.validRounds, 2);
  assert.equal(agg.bandUsed, 'ultrasonic');
  assert.ok(Math.abs(agg.distanceM - 2.695) <= 0.02, `Expected ~2.695 m, got ${agg.distanceM}`);
  assert.ok(agg.spreadCm <= 3.5);
});

test('Direct-path lock recovers 2.69 m within 2 cm even when wall reflection (+6.5 ms) is 2.2x stronger', () => {
  const sr = 48000;
  const fLow = ULTRASONIC_F_LOW_HZ;
  const fHigh = ULTRASONIC_F_HIGH_HZ;
  const chirp = generateLinearChirp(sr, 0.065, fLow, fHigh, 0.85);
  const rec = new Float32Array(sr);
  const trueSample = 9600; // 200 ms
  // Weak direct arrival (0.20) + 2.2x stronger wall reflection (0.44) arriving +6.5 ms later
  addDelayedSignal(rec, chirp, trueSample, 0.20);
  addDelayedSignal(rec, chirp, trueSample + Math.round(sr * 0.0065), 0.44);
  addDeterministicNoise(rec, 0.008, 777);

  const arrival = findChirpArrivalSample(rec, chirp, sr, fLow, fHigh);
  const sampleErr = Math.abs(arrival.sampleIdx - trueSample);
  assert.ok(sampleErr < 3.0, `Expected direct-path lock within 3 samples (~2 cm), got ${sampleErr.toFixed(2)} samples`);
});

test('Forward-scan direct-path lock recovers true arrival even when late wall reflection (+26.4 ms) is 7x stronger', () => {
  const sr = 48000;
  const fLow = ULTRASONIC_F_LOW_HZ;
  const fHigh = ULTRASONIC_F_HIGH_HZ;
  const chirp = generateLinearChirp(sr, 0.065, fLow, fHigh, 0.85);
  const rec = new Float32Array(sr);
  const trueSample = 7200; // 150 ms
  // Real-room HTC 5G Hub 1 case: 7x stronger wall bounce arriving +26.4 ms after weak direct wave
  addDelayedSignal(rec, chirp, trueSample, 0.14);
  addDelayedSignal(rec, chirp, trueSample + Math.round(sr * 0.0264), 0.98);
  addDeterministicNoise(rec, 0.004, 909);

  const arrival = findChirpArrivalSample(rec, chirp, sr, fLow, fHigh, 0, rec.length, 0.08);
  const sampleErr = Math.abs(arrival.sampleIdx - trueSample);
  assert.ok(sampleErr < 3.0, `Expected direct-path lock within 3 samples (~2 cm), got ${sampleErr.toFixed(2)} samples`);
});

test('Wiener-Hann 15.5-20.5 kHz resolves close tabletop reflection (+23 samples / +0.48 ms) within 1.5 cm (HTC 5G Hub 2 case)', () => {
  const sr = 48000;
  const fLow = ULTRASONIC_F_LOW_HZ;
  const fHigh = ULTRASONIC_F_HIGH_HZ;
  const chirp = generateLinearChirp(sr, 0.055, fLow, fHigh, 0.85);
  const rec = new Float32Array(sr);
  const trueSample = 8000;
  // Real HTC 5G Hub 2 tabletop reflection: direct wave (0.45) + stronger desk bounce (1.00) only +23 samples (+0.48 ms) later
  addDelayedSignal(rec, chirp, trueSample, 0.45);
  addDelayedSignal(rec, chirp, trueSample + 23, 1.0);
  addDeterministicNoise(rec, 0.004, 2026);

  const arrival = findChirpArrivalSample(rec, chirp, sr, fLow, fHigh, 0, rec.length, 0.08);
  const sampleErr = Math.abs(arrival.sampleIdx - trueSample);
  assert.ok(sampleErr < 2.0, `Expected Wiener-Hann direct-path lock within 2 samples (< 1.5 cm), got ${sampleErr.toFixed(2)} samples`);
});

test('Wiener-Hann 15.5-20.5 kHz ignores strong DC/low-freq step discontinuity at window edge s0', () => {
  const sr = 48000;
  const fLow = ULTRASONIC_F_LOW_HZ;
  const fHigh = ULTRASONIC_F_HIGH_HZ;
  const chirp = generateLinearChirp(sr, 0.055, fLow, fHigh, 0.85);
  const rec = new Float32Array(sr);
  // Strong 60 Hz hum + DC offset across entire recording so cutting at s0 creates a huge step
  for (let i = 0; i < rec.length; i++) rec[i] = 0.45 + 0.35 * Math.cos((2 * Math.PI * 60 * i) / sr);
  const trueSample = 14000;
  addDelayedSignal(rec, chirp, trueSample, 0.18);
  addDeterministicNoise(rec, 0.002, 4242);

  const arrival = findChirpArrivalSample(rec, chirp, sr, fLow, fHigh, 4000, 28000, 0.08);
  const sampleErr = Math.abs(arrival.sampleIdx - trueSample);
  assert.ok(sampleErr < 2.0, `Expected edge-artifact immunity within 2 samples, got ${sampleErr.toFixed(2)} samples (snr=${arrival.snrDb.toFixed(1)} dB)`);
});

test('combineStereoChannelRangingResults averages L/R when close and rejects occluded speaker when >25 cm apart', () => {
  const mk = (d: number) => ({
    ok: true,
    deviceId: 'and-1',
    name: 'Test',
    distanceM: d,
    spreadCm: 0.8,
    validRounds: 3,
    bandUsed: 'ultrasonic' as const,
    minSnrDb: 28,
  });
  // Both speakers line-of-sight (within 25 cm): average cancels horizontal L/R speaker offset
  const avg = combineStereoChannelRangingResults('and-1', 'Hub2', mk(1.61), mk(1.65), mk(1.63));
  assert.equal(avg.ok, true);
  assert.equal(avg.distanceM, 1.63);
  assert.equal(avg.validRounds, 6);

  // Right speaker occluded/reflected (+43 cm longer): pick shorter unblocked Left speaker
  const occ = combineStereoChannelRangingResults('and-2', 'Pad', mk(1.78), mk(2.21), mk(1.99));
  assert.equal(occ.ok, true);
  assert.equal(occ.distanceM, 1.78);
});

test('Fast 50 ms chirp with 280 ms pong delay & 800 ms window preserves sub-2cm accuracy at 1.49 m and 5.02 m', () => {
  for (const trueDistM of [1.49, 1.80, 5.02]) {
    const sr = 48000;
    const fLow = ULTRASONIC_F_LOW_HZ;
    const fHigh = ULTRASONIC_F_HIGH_HZ;
    const chirp = generateLinearChirp(sr, 0.050, fLow, fHigh, 0.85);
    const pong = generateLinearChirp(sr, 0.050, fHigh, fLow, 0.85);
    const hostRec = new Float32Array(Math.round(sr * 0.90));
    const peerRec = new Float32Array(Math.round(sr * 0.80));
    const dSelfHostM = 0.16;
    const dSelfPeerM = 0.08;
    const pingEmit = 0.14;
    const pongEmit = 0.48; // 280 ms delay + 200 ms Android AudioTrack latency
    addDelayedSignal(hostRec, chirp, (pingEmit + dSelfHostM / SPEED_OF_SOUND_M_S) * sr, 0.9);
    addDelayedSignal(hostRec, pong, (pongEmit + trueDistM / SPEED_OF_SOUND_M_S) * sr, 0.25);
    addDelayedSignal(peerRec, chirp, (pingEmit + trueDistM / SPEED_OF_SOUND_M_S - 0.04) * sr, 0.25);
    addDelayedSignal(peerRec, pong, (pongEmit + dSelfPeerM / SPEED_OF_SOUND_M_S - 0.04) * sr, 0.9);
    addDeterministicNoise(hostRec, 0.008, 303);
    addDeterministicNoise(peerRec, 0.008, 404);

    const hPing = findChirpArrivalSample(hostRec, chirp, sr, fLow, fHigh, 0, Math.round(sr * 0.34), 0.30);
    const pPong = findChirpArrivalSample(peerRec, pong, sr, fLow, fHigh, Math.round(sr * 0.305), peerRec.length, 0.30);
    const pPing = findChirpArrivalSample(peerRec, chirp, sr, fLow, fHigh, 0, Math.round(pPong.sampleIdx - sr * 0.04), 0.08);
    const deltaB = pPong.sampleIdx - pPing.sampleIdx;
    const expPong = hPing.sampleIdx + deltaB;
    const hPong = findChirpArrivalSample(hostRec, pong, sr, fLow, fHigh, Math.max(Math.round(hPing.sampleIdx + sr * 0.14), Math.round(expPong - sr * 0.045)), Math.min(hostRec.length, Math.round(expPong + sr * 0.145)), 0.08);
    const out = computePingPongDistanceMeters({
      deltaASamples: hPong.sampleIdx - hPing.sampleIdx,
      deltaBSamples: deltaB,
      sampleRate: sr,
      snrHostPingDb: hPing.snrDb,
      snrHostPongDb: hPong.snrDb,
      snrPeerPingDb: pPing.snrDb,
      snrPeerPongDb: pPong.snrDb,
      dSelfHostM,
      dSelfPeerM,
      band: 'ultrasonic',
    });
    assert.equal(out.ok, true);
    const errCm = Math.abs(out.distanceM - trueDistM) * 100;
    assert.ok(errCm < 2.0, `Expected < 2.0 cm error for ${trueDistM} m, got ${errCm.toFixed(2)} cm`);
  }
});

test('2D Trilateration + Stereo L/R axis alignment recovers exact (x, y) & roles for 5-device room', () => {
  // Ground-truth room relative to Host at (0, 0) facing +Y (Centre):
  // Host L speaker at (-0.15, 0), R speaker at (+0.15, 0) -> baseline b = 0.30 m
  const b = 0.30;
  const truth = [
    { id: 'hub1', name: 'HTC 5G Hub 1', x: 0.0, y: 1.5, role: 'Centre' },
    { id: 'hub2', name: 'HTC 5G Hub 2', x: -1.2, y: 1.1, role: 'Front Left' },
    { id: 'pad', name: 'M2105K81AC', x: 1.4, y: 1.1, role: 'Front Right' },
    { id: 'mna', name: 'MNA-AL00', x: 2.2, y: -4.5, role: 'Rear Right' },
  ];
  const peers = truth.map((t) => ({
    deviceId: t.id,
    name: t.name,
    distanceM: Math.hypot(t.x, t.y),
    distLM: Math.hypot(t.x + b / 2, t.y),
    distRM: Math.hypot(t.x - b / 2, t.y),
  }));
  const pairwise: Array<{ idA: string; idB: string; distanceM: number }> = [];
  for (let i = 0; i < truth.length; i++) {
    for (let j = i + 1; j < truth.length; j++) {
      pairwise.push({
        idA: truth[i].id,
        idB: truth[j].id,
        distanceM: Math.hypot(truth[i].x - truth[j].x, truth[i].y - truth[j].y),
      });
    }
  }

  const solved = solveSpatialLayout2D({
    hostId: 'windows-host',
    hostOrientation: 'landscape',
    peers,
    pairwiseDistances: pairwise,
  });

  assert.equal(solved.solvedByTrilateration, true);
  assert.equal(solved.anchorCount, 5);
  assert.equal(solved.pairwiseCount, 6);
  assert.ok(solved.rmsErrorCm < 2.0, `Expected < 2 cm RMS error, got ${solved.rmsErrorCm} cm`);
  assert.ok(Math.abs(solved.estimatedBaselineM - b) < 0.02, `Expected baseline ~0.30 m, got ${solved.estimatedBaselineM}`);

  for (const t of truth) {
    const pos = solved.positions.find((p) => p.deviceId === t.id);
    assert.ok(pos, `Missing position for ${t.id}`);
    assert.equal(pos.method, 'trilateration_2d');
    const errM = Math.hypot(pos.xMeters - t.x, pos.yMeters - t.y);
    assert.ok(errM <= 0.15, `Expected ${t.id} within 15 cm of (${t.x}, ${t.y}), got (${pos.xMeters}, ${pos.yMeters}) err=${errM.toFixed(3)}m`);
    assert.equal(pos.role, t.role, `Expected ${t.id} role ${t.role}, got ${pos.role}`);
  }
});

test('Stereo TDOA single-peer direction distinguishes Left, Centre, and Right from Host screen frame', () => {
  const b = 0.28;
  const cases = [
    { id: 'left', x: -1.1, y: 1.5, expectedRole: 'Front Left' },
    { id: 'center', x: 0.0, y: 1.8, expectedRole: 'Centre' },
    { id: 'right', x: 1.2, y: 1.4, expectedRole: 'Front Right' },
  ];
  for (const c of cases) {
    const solved = solveSpatialLayout2D({
      hostId: 'windows-host',
      hostOrientation: 'landscape',
      defaultStereoBaselineM: b,
      peers: [
        {
          deviceId: c.id,
          name: c.id,
          distanceM: Math.hypot(c.x, c.y),
          distLM: Math.hypot(c.x + b / 2, c.y),
          distRM: Math.hypot(c.x - b / 2, c.y),
        },
      ],
      pairwiseDistances: [],
    });
    assert.equal(solved.solvedByTrilateration, false);
    const p = solved.positions[0];
    assert.equal(p.method, 'stereo_tdoa');
    assert.equal(p.role, c.expectedRole, `Expected ${c.expectedRole}, got ${p.role} at (${p.xMeters}, ${p.yMeters})`);
  }
});
