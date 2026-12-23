import {
  AUDIBLE_FALLBACK_F_HIGH_HZ,
  AUDIBLE_FALLBACK_F_LOW_HZ,
  AggregatedRangingResult,
  DEFAULT_CHIRP_DURATION_MS,
  MIN_RANGING_SNR_DB,
  PingPongDistanceOutput,
  ULTRASONIC_F_HIGH_HZ,
  ULTRASONIC_F_LOW_HZ,
  aggregateRangingRounds,
  combineStereoChannelRangingResults,
  computePingPongDistanceMeters,
  findChirpArrivalSample,
  generateLinearChirp,
} from './acousticRangingDsp';
import { isVirtualMicLabel, listHostMicrophones } from './hostMicCalibrator';

export interface AcousticRangingReadyMsg {
  type: 'acoustic_ranging_ready';
  sessionId: string;
  deviceId: string;
  ok: boolean;
  sampleRate?: number;
  reason?: string;
}

export interface AcousticRangingResponseMsg {
  type: 'acoustic_ranging_pingpong_res';
  sessionId: string;
  deviceId: string;
  ok: boolean;
  sampleRate?: number;
  tBRxSamples?: number;
  tBSelfSamples?: number;
  deltaBSamples?: number;
  snrPingDb?: number;
  snrPongDb?: number;
  reason?: string;
}

export interface HostRangingRequestPayload {
  type: 'acoustic_ranging_pingpong_req';
  version: 1;
  sessionId: string;
  targetPeerId: string;
  deviceId: string;
  fLowHz: number;
  fHighHz: number;
  chirpDurationMs: number;
  pongDelayMs: number;
  recordDurationMs: number;
}

export interface HostAcousticRangingCallbacks {
  sendRangingRequest: (payload: HostRangingRequestPayload) => void;
  waitForReady: (sessionId: string, timeoutMs: number) => Promise<AcousticRangingReadyMsg | null>;
  waitForResponse: (sessionId: string, timeoutMs: number) => Promise<AcousticRangingResponseMsg | null>;
  onProgress: (text: string) => void;
  onLog?: (message: string, data?: Record<string, unknown>) => void;
}

export interface HostAcousticRangingRunResult {
  ok: boolean;
  error?: string;
  results: AggregatedRangingResult[];
}

const RANGING_CAPTURE_WORKLET_CODE = `
class DuoRangingMicProcessor extends AudioWorkletProcessor {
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
      this.port.postMessage(input[0].slice());
    }
    return true;
  }
}
registerProcessor('duo-ranging-mic', DuoRangingMicProcessor);
`;

function sleep(ms: number): Promise<void> {
  return new Promise((res) => setTimeout(res, ms));
}

function sliceChunks(chunks: Float32Array[], startSample: number, endSample: number): Float32Array {
  const s0 = Math.max(0, Math.floor(startSample));
  const s1 = Math.max(s0, Math.floor(endSample));
  const out = new Float32Array(s1 - s0);
  let cursor = 0;
  let written = 0;
  for (const c of chunks) {
    const cEnd = cursor + c.length;
    if (cEnd > s0 && cursor < s1) {
      const from = Math.max(0, s0 - cursor);
      const to = Math.min(c.length, s1 - cursor);
      out.set(c.subarray(from, to), written);
      written += to - from;
    }
    cursor = cEnd;
    if (cursor >= s1) break;
  }
  return out;
}

/**
 * Two-Way Ping-Pong Acoustic / Near-Ultrasonic (18-20 kHz, auto-fallback 7-11 kHz) Distance Ranger
 * running on Windows Host.
 *
 * Cancels 100% of Android + Windows playback/capture buffer latencies and clock/network offsets
 * by measuring (deltaA - deltaB) inside continuous 48 kHz recordings on both sides!
 */
export async function runHostPingPongRanging(opts: {
  peers: Array<{ deviceId: string; name: string }>;
  selectedMicDeviceId: string;
  roundsPerPeer?: number;
  callbacks: HostAcousticRangingCallbacks;
}): Promise<HostAcousticRangingRunResult> {
  const { peers, selectedMicDeviceId, callbacks } = opts;
  const targetRounds = Math.max(1, Math.min(7, opts.roundsPerPeer ?? 5));

  if (peers.length === 0) {
    return { ok: true, results: [] };
  }

  if (!navigator.mediaDevices?.getUserMedia) {
    return {
      ok: false,
      error: 'Trình duyệt/Electron không hỗ trợ Micro để đo khoảng cách sóng âm.',
      results: [],
    };
  }

  let stream: MediaStream | null = null;
  let micCtx: AudioContext | null = null;
  let playCtx: AudioContext | null = null;
  let workletNode: AudioWorkletNode | null = null;
  let workletUrl = '';

  const chunks: Float32Array[] = [];
  let totalSamples = 0;
  let sampleRate = 48000;

  try {
    let effectiveDeviceId = selectedMicDeviceId && selectedMicDeviceId !== 'default' ? selectedMicDeviceId : undefined;
    if (!effectiveDeviceId) {
      const mics = await listHostMicrophones();
      const firstReal = mics.find(
        (m) => m.deviceId !== 'default' && m.deviceId !== 'communications' && !isVirtualMicLabel(m.label)
      );
      if (firstReal) effectiveDeviceId = firstReal.deviceId;
    }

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
      error: `Không thể mở Micro Host để đo khoảng cách sóng âm: ${err instanceof Error ? err.message : String(err)}`,
      results: [],
    };
  }

  const results: AggregatedRangingResult[] = [];

  try {
    micCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    sampleRate = micCtx.sampleRate || 48000;
    if (micCtx.state === 'suspended') await micCtx.resume();

    playCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    if (playCtx.state === 'suspended') await playCtx.resume();

    const blob = new Blob([RANGING_CAPTURE_WORKLET_CODE], { type: 'application/javascript' });
    workletUrl = URL.createObjectURL(blob);
    await micCtx.audioWorklet.addModule(workletUrl);

    const source = micCtx.createMediaStreamSource(stream);
    workletNode = new AudioWorkletNode(micCtx, 'duo-ranging-mic', {
      numberOfInputs: 1,
      numberOfOutputs: 0,
    });

    workletNode.port.onmessage = (ev) => {
      const data = ev.data as Float32Array;
      if (!data || data.length === 0) return;
      chunks.push(data);
      totalSamples += data.length;
    };
    source.connect(workletNode);

    const waitStart = Date.now();
    while (totalSamples === 0 && Date.now() - waitStart < 1500) {
      await sleep(20);
    }
    if (totalSamples === 0) {
      return { ok: false, error: 'Micro Host không trả về tín hiệu khi đo khoảng cách sóng âm.', results: [] };
    }

    const playHostChirp = async (
      samples: Float32Array,
      sr: number,
      channel: 'L' | 'R' = 'L'
    ): Promise<void> => {
      if (!playCtx) return;
      if (playCtx.state === 'suspended') await playCtx.resume();
      // Always output on ONE stereo speaker channel at a time (L-only or R-only) to prevent
      // 16.5-20 kHz stereo comb-filtering / phase cancellation between Left and Right PC speakers!
      const chCount = playCtx.destination.maxChannelCount >= 2 ? 2 : 1;
      const buf = playCtx.createBuffer(chCount, samples.length, sr);
      if (chCount >= 2) {
        buf.copyToChannel(samples, channel === 'R' ? 1 : 0);
      } else {
        buf.copyToChannel(samples, 0);
      }
      const node = playCtx.createBufferSource();
      node.buffer = buf;
      node.connect(playCtx.destination);
      node.start();
    };

    // Wake up Windows speaker amplifier / audio endpoint before Round 1 so DAC fade-in never clips chirp 1
    await playHostChirp(new Float32Array(960), playCtx.sampleRate || 48000, 'L');
    await sleep(120);

    const pongDelayMs = 280;
    const recordDurationMs = 800;
    const chirpMs = 50;
    const chirpSec = chirpMs / 1000;

    // Note: if Host mic sample rate < 42 kHz (rare), skip ultrasonic directly to audible 7-11 kHz
    const hostSupportsUltrasonic = sampleRate >= 44000;

    const runOneRound = async (
      peer: { deviceId: string; name: string },
      band: 'ultrasonic' | 'audible',
      roundNum: number,
      channel: 'L' | 'R' = 'L'
    ): Promise<{
      skippedDevice?: boolean;
      skipReason?: string;
      out: PingPongDistanceOutput;
      band: 'ultrasonic' | 'audible';
    }> => {
      const fLowHz = band === 'ultrasonic' ? ULTRASONIC_F_LOW_HZ : AUDIBLE_FALLBACK_F_LOW_HZ;
      const fHighHz = band === 'ultrasonic' ? ULTRASONIC_F_HIGH_HZ : AUDIBLE_FALLBACK_F_HIGH_HZ;
      const sessionId = `rng-${Date.now()}-${Math.random().toString(36).slice(2, 6)}-r${roundNum}`;

      // Register both waiters BEFORE emitting request to eliminate race conditions
      const readyPromise = callbacks.waitForReady(sessionId, 2400);
      const resPromise = callbacks.waitForResponse(sessionId, 3800);

      callbacks.sendRangingRequest({
        type: 'acoustic_ranging_pingpong_req',
        version: 1,
        sessionId,
        targetPeerId: peer.deviceId,
        deviceId: peer.deviceId,
        fLowHz,
        fHighHz,
        chirpDurationMs: chirpMs,
        pongDelayMs,
        recordDurationMs,
      });

      const readyMsg = await readyPromise;
      if (!readyMsg) {
        return {
          skippedDevice: true,
          skipReason: 'Thiết bị chưa hỗ trợ đo sóng âm (hãy cập nhật DUO hoặc kiểm tra kết nối)',
          out: { ok: false, distanceM: 0, roundTripSamples: 0, minSnrDb: -120, reason: 'Timeout ready' },
          band,
        };
      }
      if (!readyMsg.ok) {
        return {
          skippedDevice: true,
          skipReason: readyMsg.reason || 'Thiết bị không có micro hoặc chưa cấp quyền Micro',
          out: {
            ok: false,
            distanceM: 0,
            roundTripSamples: 0,
            minSnrDb: -120,
            reason: readyMsg.reason || 'Mic unavailable',
          },
          band,
        };
      }

      // Brief pre-roll so Peer's AudioRecord is capturing clean silence before Ping hits
      await sleep(20);
      const pingSentSample = totalSamples;
      const playSr = playCtx?.sampleRate || 48000;
      const pingPlaySamples = generateLinearChirp(playSr, chirpSec, fLowHz, fHighHz, 0.9);
      await playHostChirp(pingPlaySamples, playSr, channel);

      // Wait for Peer response (Peer records for 800 ms, emits Pong at ~280 ms, then runs FFT)
      const resMsg = await resPromise;
      // Ensure Host has also recorded at least 0.78 s after pingSentSample so Pong is fully in buffer
      const neededEndSample = pingSentSample + Math.round(sampleRate * 0.78);
      const waitEndDeadline = Date.now() + 1250;
      while (totalSamples < neededEndSample && Date.now() < waitEndDeadline) {
        await sleep(15);
      }

      if (!resMsg || !resMsg.ok || typeof resMsg.deltaBSamples !== 'number') {
        return {
          out: {
            ok: false,
            distanceM: 0,
            roundTripSamples: 0,
            minSnrDb: -120,
            reason: resMsg?.reason || 'Không nhận được kết quả phản hồi từ thiết bị',
          },
          band,
        };
      }

      const sliceStart = Math.max(0, pingSentSample - Math.round(sampleRate * 0.04));
      const sliceEnd = Math.min(totalSamples, pingSentSample + Math.round(sampleRate * 0.90));
      const hostSlice = sliceChunks(chunks, sliceStart, sliceEnd);

      const pingRef = generateLinearChirp(sampleRate, chirpSec, fLowHz, fHighHz, 0.85);
      const pongRef = generateLinearChirp(sampleRate, chirpSec, fHighHz, fLowHz, 0.85);

      // Host hears its own Ping within the first 340 ms of hostSlice
      const selfSearchEnd = Math.min(hostSlice.length, Math.round(sampleRate * 0.34));
      const hostSelfPing = findChirpArrivalSample(
        hostSlice,
        pingRef,
        sampleRate,
        fLowHz,
        fHighHz,
        0,
        selfSearchEnd,
        0.30
      );

      // Exact physical search window for Peer's Pong using Peer's reported deltaBSamples:
      // Eliminates 100% of false locks onto Host's Ping echo tail (-88 m) or late room noise (+22 m)!
      const peerSr = resMsg.sampleRate && resMsg.sampleRate >= 8000 ? resMsg.sampleRate : 48000;
      const deltaBInHost = resMsg.deltaBSamples * (sampleRate / peerSr);
      const minPhysStart = Math.max(0, Math.round(hostSelfPing.sampleIdx + sampleRate * 0.14));
      const expectedPong = hostSelfPing.sampleIdx + deltaBInHost;
      const pongSearchStart = Math.min(
        hostSlice.length,
        Math.max(minPhysStart, Math.round(expectedPong - sampleRate * 0.045))
      );
      const pongSearchEnd = Math.min(
        hostSlice.length,
        Math.max(pongSearchStart + pongRef.length + 64, Math.round(expectedPong + sampleRate * 0.145))
      );
      const hostRxPong = findChirpArrivalSample(
        hostSlice,
        pongRef,
        sampleRate,
        fLowHz,
        fHighHz,
        pongSearchStart,
        pongSearchEnd,
        0.08
      );

      const deltaASamples = hostRxPong.sampleIdx - hostSelfPing.sampleIdx;
      const out = computePingPongDistanceMeters({
        deltaASamples,
        deltaBSamples: resMsg.deltaBSamples,
        sampleRate,
        peerSampleRate: peerSr,
        snrHostPingDb: hostSelfPing.snrDb,
        snrHostPongDb: hostRxPong.snrDb,
        snrPeerPingDb: Number(resMsg.snrPingDb ?? -120),
        snrPeerPongDb: Number(resMsg.snrPongDb ?? -120),
        // Typical PC/laptop speaker-to-mic spacing is ~16 cm (vs ~8 cm on a phone)
        dSelfHostM: 0.16,
        dSelfPeerM: 0.08,
        band,
      });
      if (!out.ok && hostSelfPing.snrDb < MIN_RANGING_SNR_DB && hostRxPong.snrDb >= MIN_RANGING_SNR_DB) {
        out.reason = 'Loa máy Host đang tắt tiếng hoặc âm lượng quá nhỏ — hãy mở loa PC rồi đo lại';
      }

      callbacks.onLog?.('Acoustic ranging round', {
        deviceId: peer.deviceId,
        name: peer.name,
        band,
        channel,
        round: roundNum,
        hostSr: sampleRate,
        peerSr,
        deltaASamples: Math.round(deltaASamples * 10) / 10,
        deltaBSamples: Math.round(resMsg.deltaBSamples * 10) / 10,
        snrHostPingDb: Math.round(hostSelfPing.snrDb * 10) / 10,
        snrHostPongDb: Math.round(hostRxPong.snrDb * 10) / 10,
        snrPeerPingDb: Math.round(Number(resMsg.snrPingDb ?? -120) * 10) / 10,
        snrPeerPongDb: Math.round(Number(resMsg.snrPongDb ?? -120) * 10) / 10,
        ok: out.ok,
        distanceM: Math.round(out.distanceM * 1000) / 1000,
        reason: out.reason,
      });

      return { out, band };
    };

    for (let idx = 0; idx < peers.length; idx++) {
      const peer = peers[idx];
      let band: 'ultrasonic' | 'audible' = hostSupportsUltrasonic ? 'ultrasonic' : 'audible';
      const collectedL: Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }> = [];
      const collectedR: Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }> = [];
      let skippedReason: string | undefined;

      // Fast adaptive L/R probing: run 2 rounds per channel (L1, L2 and R1, R2); if the first 2
      // agree within <= 5 cm, stop immediately (4 rounds = ~3.4 s/device!), otherwise run a 3rd
      // tie-breaker round on that channel to reject any multipath bounce!
      const maxPerChannel = Math.max(2, Math.min(3, Math.ceil(targetRounds / 2)));
      let roundSeq = 0;

      const probeChannel = async (
        ch: 'L' | 'R',
        activeBand: 'ultrasonic' | 'audible',
        dest: Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }>,
        alreadyHadFirst?: { out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }
      ): Promise<boolean> => {
        if (alreadyHadFirst) dest.push(alreadyHadFirst);
        while (dest.length < maxPerChannel) {
          if (roundSeq > 0) await sleep(55);
          roundSeq++;
          callbacks.onProgress(
            `Đo khoảng cách sóng âm (${activeBand === 'ultrasonic' ? '16.5–20 kHz' : '7–11 kHz'}): ${peer.name} · lượt ${roundSeq} (${ch})...`
          );
          const rn = await runOneRound(peer, activeBand, roundSeq, ch);
          if (rn.skippedDevice) {
            skippedReason = rn.skipReason;
            return false;
          }
          dest.push({ out: rn.out, band: activeBand });
          // Adaptive early-stop: once 2 rounds on this channel agree within <= 5 cm, no 3rd round needed!
          if (dest.length === 2 && dest[0].out.ok && dest[1].out.ok) {
            if (Math.abs(dest[0].out.distanceM - dest[1].out.distanceM) <= 0.05) {
              break;
            }
          }
        }
        return true;
      };

      callbacks.onProgress(
        `Đang đo khoảng cách sóng âm (${band === 'ultrasonic' ? '16.5–20 kHz' : '7–11 kHz'}): ${peer.name} (${idx + 1}/${peers.length})...`
      );

      // Probe round 1 on Left channel
      roundSeq = 1;
      const r1 = await runOneRound(peer, band, 1, 'L');
      if (r1.skippedDevice) {
        skippedReason = r1.skipReason;
      } else if (!r1.out.ok && band === 'ultrasonic' && r1.out.minSnrDb < MIN_RANGING_SNR_DB) {
        // Automatic fallback to audible 7-11 kHz chirp if speaker/mic rolls off above 16 kHz
        band = 'audible';
        callbacks.onProgress(
          `${peer.name}: loa/mic giảm dải 16.5–20 kHz → tự chuyển dải 7–11 kHz (${idx + 1}/${peers.length})...`
        );
        await sleep(80);
        roundSeq = 0;
        const okL = await probeChannel('L', 'audible', collectedL);
        if (okL) await probeChannel('R', 'audible', collectedR);
      } else {
        const okL = await probeChannel('L', band, collectedL, { out: r1.out, band });
        if (okL) await probeChannel('R', band, collectedR);
      }

      if (skippedReason) {
        results.push({
          ok: false,
          deviceId: peer.deviceId,
          name: peer.name,
          distanceM: 0,
          spreadCm: 0,
          validRounds: 0,
          bandUsed: 'none',
          minSnrDb: -120,
          reason: skippedReason,
        });
      } else {
        const aggL = aggregateRangingRounds(peer.deviceId, peer.name, collectedL);
        const aggR = aggregateRangingRounds(peer.deviceId, peer.name, collectedR);
        const fallbackAll = aggregateRangingRounds(peer.deviceId, peer.name, [...collectedL, ...collectedR]);
        const agg = combineStereoChannelRangingResults(peer.deviceId, peer.name, aggL, aggR, fallbackAll);
        results.push(agg);
        callbacks.onLog?.('Acoustic ranging peer summary', {
          deviceId: agg.deviceId,
          name: agg.name,
          ok: agg.ok,
          distanceM: agg.distanceM,
          distLM: aggL.ok ? aggL.distanceM : null,
          distRM: aggR.ok ? aggR.distanceM : null,
          spreadCm: agg.spreadCm,
          validRounds: agg.validRounds,
          bandUsed: agg.bandUsed,
          minSnrDb: Math.round(agg.minSnrDb * 10) / 10,
          reason: agg.reason,
        });
      }

      if (idx < peers.length - 1) await sleep(70);
    }

    return { ok: true, results };
  } finally {
    try {
      workletNode?.port.postMessage({ type: 'stop' });
      workletNode?.disconnect();
    } catch {
      // ignore
    }
    if (workletUrl) {
      try {
        URL.revokeObjectURL(workletUrl);
      } catch {
        // ignore
      }
    }
    try {
      stream?.getTracks().forEach((t) => t.stop());
    } catch {
      // ignore
    }
    try {
      await micCtx?.close();
    } catch {
      // ignore
    }
    try {
      await playCtx?.close();
    } catch {
      // ignore
    }
  }
}

/**
 * Windows Peer Responder for Two-Way Ping-Pong Acoustic / Near-Ultrasonic (18-20 kHz / 7-11 kHz)
 * Distance Ranging when an Android device initiates ranging against this Windows PC!
 *
 * Mirrors `AcousticRangingResponder.kt`: opens 48 kHz raw Windows mic, notifies initiator via
 * `acoustic_ranging_ready`, plays orthogonal Pong Down-Chirp after `pongDelayMs`, detects exact
 * sub-sample `deltaBSamples = tBSelf - tBRx`, and sends `acoustic_ranging_pingpong_res` back.
 */
export async function handleWindowsAcousticRangingRequest(opts: {
  req: {
    sessionId: string;
    fLowHz?: number;
    fHighHz?: number;
    chirpDurationMs?: number;
    pongDelayMs?: number;
    recordDurationMs?: number;
  };
  deviceId: string;
  selectedMicDeviceId: string;
  sendReply: (msg: AcousticRangingReadyMsg | AcousticRangingResponseMsg) => void;
  onLog?: (message: string, data?: Record<string, unknown>) => void;
}): Promise<void> {
  const { req, deviceId, selectedMicDeviceId, sendReply, onLog } = opts;
  const sessionId = String(req.sessionId || '');
  const fLowHz = Number(req.fLowHz ?? ULTRASONIC_F_LOW_HZ);
  const fHighHz = Number(req.fHighHz ?? ULTRASONIC_F_HIGH_HZ);
  const chirpMs = Math.max(30, Math.min(150, Number(req.chirpDurationMs ?? DEFAULT_CHIRP_DURATION_MS)));
  const pongDelayMs = Math.max(180, Math.min(1200, Number(req.pongDelayMs ?? 300)));
  const recordMs = Math.max(620, Math.min(3000, Number(req.recordDurationMs ?? 800)));

  if (!navigator.mediaDevices?.getUserMedia) {
    sendReply({
      type: 'acoustic_ranging_ready',
      sessionId,
      deviceId,
      ok: false,
      reason: 'Windows không hỗ trợ Micro (getUserMedia)',
    });
    return;
  }

  let stream: MediaStream | null = null;
  let micCtx: AudioContext | null = null;
  let playCtx: AudioContext | null = null;
  let workletNode: AudioWorkletNode | null = null;
  let workletUrl = '';
  const chunks: Float32Array[] = [];
  let totalSamples = 0;

  try {
    let effectiveDeviceId = selectedMicDeviceId && selectedMicDeviceId !== 'default' ? selectedMicDeviceId : undefined;
    if (!effectiveDeviceId) {
      const mics = await listHostMicrophones();
      const firstReal = mics.find(
        (m) => m.deviceId !== 'default' && m.deviceId !== 'communications' && !isVirtualMicLabel(m.label)
      );
      if (firstReal) effectiveDeviceId = firstReal.deviceId;
    }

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
    sendReply({
      type: 'acoustic_ranging_ready',
      sessionId,
      deviceId,
      ok: false,
      reason: `Không mở được Micro PC: ${err instanceof Error ? err.message : String(err)}`,
    });
    return;
  }

  try {
    micCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    const sr = micCtx.sampleRate || 48000;
    if (micCtx.state === 'suspended') await micCtx.resume();

    playCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
    if (playCtx.state === 'suspended') await playCtx.resume();

    const blob = new Blob([RANGING_CAPTURE_WORKLET_CODE], { type: 'application/javascript' });
    workletUrl = URL.createObjectURL(blob);
    await micCtx.audioWorklet.addModule(workletUrl);

    const source = micCtx.createMediaStreamSource(stream);
    workletNode = new AudioWorkletNode(micCtx, 'duo-ranging-mic', {
      numberOfInputs: 1,
      numberOfOutputs: 0,
    });
    workletNode.port.onmessage = (ev) => {
      const data = ev.data as Float32Array;
      if (!data || data.length === 0) return;
      chunks.push(data);
      totalSamples += data.length;
    };
    source.connect(workletNode);

    const waitStart = Date.now();
    while (totalSamples === 0 && Date.now() - waitStart < 1500) {
      await sleep(20);
    }
    if (totalSamples === 0) {
      sendReply({
        type: 'acoustic_ranging_ready',
        sessionId,
        deviceId,
        ok: false,
        reason: 'Micro PC không trả về tín hiệu âm thanh',
      });
      return;
    }

    const startSample = totalSamples;
    sendReply({
      type: 'acoustic_ranging_ready',
      sessionId,
      deviceId,
      ok: true,
      sampleRate: sr,
    });

    const chirpSec = chirpMs / 1000;
    const playSr = playCtx.sampleRate || 48000;
    const pongPlaySamples = generateLinearChirp(playSr, chirpSec, fHighHz, fLowHz, 0.9);

    // Wait pongDelayMs then play orthogonal Pong Down-Chirp
    await sleep(pongDelayMs);
    if (playCtx.state === 'suspended') await playCtx.resume();
    const chCount = playCtx.destination.maxChannelCount >= 2 ? 2 : 1;
    const buf = playCtx.createBuffer(chCount, pongPlaySamples.length, playSr);
    buf.copyToChannel(pongPlaySamples, 0);
    const node = playCtx.createBufferSource();
    node.buffer = buf;
    node.connect(playCtx.destination);
    node.start();

    const remainingMs = Math.max(220, recordMs - pongDelayMs);
    await sleep(remainingMs);

    const recSlice = sliceChunks(chunks, startSample, totalSamples);
    const pingRef = generateLinearChirp(sr, chirpSec, fLowHz, fHighHz, 0.85);
    const pongRef = generateLinearChirp(sr, chirpSec, fHighHz, fLowHz, 0.85);

    const pongSearchStart = Math.max(0, Math.round(((pongDelayMs + 20) * sr) / 1000));
    const pongArrival = findChirpArrivalSample(recSlice, pongRef, sr, fLowHz, fHighHz, pongSearchStart, recSlice.length, 0.30);
    const pingSearchEnd =
      pongArrival.snrDb >= MIN_RANGING_SNR_DB && pongArrival.sampleIdx > sr * 0.1
        ? Math.max(pingRef.length + 1, Math.min(recSlice.length, Math.round(pongArrival.sampleIdx - sr * 0.04)))
        : recSlice.length;
    const pingArrival = findChirpArrivalSample(recSlice, pingRef, sr, fLowHz, fHighHz, 0, pingSearchEnd, 0.08);

    const deltaBSamples = pongArrival.sampleIdx - pingArrival.sampleIdx;
    onLog?.('Windows acoustic ranging responder done', {
      sessionId,
      band: `${Math.round(fLowHz)}-${Math.round(fHighHz)}Hz`,
      sr,
      tBRx: Math.round(pingArrival.sampleIdx * 10) / 10,
      snrPingDb: Math.round(pingArrival.snrDb * 10) / 10,
      tBSelf: Math.round(pongArrival.sampleIdx * 10) / 10,
      snrPongDb: Math.round(pongArrival.snrDb * 10) / 10,
      deltaBSamples: Math.round(deltaBSamples * 10) / 10,
    });

    sendReply({
      type: 'acoustic_ranging_pingpong_res',
      sessionId,
      deviceId,
      ok: true,
      sampleRate: sr,
      tBRxSamples: pingArrival.sampleIdx,
      tBSelfSamples: pongArrival.sampleIdx,
      deltaBSamples,
      snrPingDb: pingArrival.snrDb,
      snrPongDb: pongArrival.snrDb,
    });
  } catch (err) {
    sendReply({
      type: 'acoustic_ranging_pingpong_res',
      sessionId,
      deviceId,
      ok: false,
      reason: err instanceof Error ? err.message : String(err),
    });
  } finally {
    try {
      workletNode?.port.postMessage({ type: 'stop' });
      workletNode?.disconnect();
    } catch {
      // ignore
    }
    if (workletUrl) {
      try {
        URL.revokeObjectURL(workletUrl);
      } catch {
        // ignore
      }
    }
    try {
      stream?.getTracks().forEach((t) => t.stop());
    } catch {
      // ignore
    }
    try {
      await micCtx?.close();
    } catch {
      // ignore
    }
    try {
      await playCtx?.close();
    } catch {
      // ignore
    }
  }
}
