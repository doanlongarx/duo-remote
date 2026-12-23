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
import {
  PairwiseDistanceEdge,
  SpatialLayout2DResult,
  solveSpatialLayout2D,
} from './acousticTrilateration';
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

export interface AcousticRangingTdmaReadyMsg {
  type: 'acoustic_ranging_tdma_ready';
  sessionId: string;
  deviceId: string;
  slotIndex: number;
  ok: boolean;
  sampleRate?: number;
  reason?: string;
}

export interface AcousticRangingTdmaArrival {
  slot: number;
  sampleIdx: number;
  snrDb: number;
}

export interface AcousticRangingTdmaResMsg {
  type: 'acoustic_ranging_tdma_res';
  sessionId: string;
  deviceId: string;
  slotIndex: number;
  ok: boolean;
  sampleRate?: number;
  goSampleIdx?: number;
  arrivals?: AcousticRangingTdmaArrival[];
  reason?: string;
}

export interface HostTdmaReqPayload {
  type: 'acoustic_ranging_tdma_req';
  version: 1;
  sessionId: string;
  targetPeerId: string;
  deviceId: string;
  slotIndex: number;
  totalSlots: number;
  slotIntervalMs: number;
  chirpDurationMs: number;
  fLowHz: number;
  fHighHz: number;
  recordAfterGoMs: number;
}

export interface HostTdmaGoPayload {
  type: 'acoustic_ranging_tdma_go';
  version: 1;
  sessionId: string;
  activeSlots: number[];
}

export interface HostAcousticRangingCallbacks {
  sendRangingRequest: (payload: HostRangingRequestPayload) => void;
  waitForReady: (sessionId: string, timeoutMs: number) => Promise<AcousticRangingReadyMsg | null>;
  waitForResponse: (sessionId: string, timeoutMs: number) => Promise<AcousticRangingResponseMsg | null>;
  sendTdmaMessage?: (payload: HostTdmaReqPayload | HostTdmaGoPayload) => void;
  waitForTdmaReady?: (sessionId: string, deviceId: string, timeoutMs: number) => Promise<AcousticRangingTdmaReadyMsg | null>;
  waitForTdmaResponse?: (sessionId: string, deviceId: string, timeoutMs: number) => Promise<AcousticRangingTdmaResMsg | null>;
  onProgress: (text: string) => void;
  onLog?: (message: string, data?: Record<string, unknown>) => void;
}

export interface HostAcousticRangingRunResult {
  ok: boolean;
  error?: string;
  results: AggregatedRangingResult[];
  layout2D?: SpatialLayout2DResult;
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
  peers: Array<{ deviceId: string; name: string; prevX?: number; prevY?: number; hasManualPrior?: boolean }>;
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
      error: 'TrĂ¬nh duyá»‡t/Electron khĂ´ng há»— trá»£ Micro Ä‘á»ƒ Ä‘o khoáº£ng cĂ¡ch sĂ³ng Ă¢m.',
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
      error: `KhĂ´ng thá»ƒ má»Ÿ Micro Host Ä‘á»ƒ Ä‘o khoáº£ng cĂ¡ch sĂ³ng Ă¢m: ${err instanceof Error ? err.message : String(err)}`,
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
      return { ok: false, error: 'Micro Host khĂ´ng tráº£ vá» tĂ­n hiá»‡u khi Ä‘o khoáº£ng cĂ¡ch sĂ³ng Ă¢m.', results: [] };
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
          skipReason: 'Thiáº¿t bá»‹ chÆ°a há»— trá»£ Ä‘o sĂ³ng Ă¢m (hĂ£y cáº­p nháº­t DUO hoáº·c kiá»ƒm tra káº¿t ná»‘i)',
          out: { ok: false, distanceM: 0, roundTripSamples: 0, minSnrDb: -120, reason: 'Timeout ready' },
          band,
        };
      }
      if (!readyMsg.ok) {
        return {
          skippedDevice: true,
          skipReason: readyMsg.reason || 'Thiáº¿t bá»‹ khĂ´ng cĂ³ micro hoáº·c chÆ°a cáº¥p quyá»n Micro',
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
            reason: resMsg?.reason || 'KhĂ´ng nháº­n Ä‘Æ°á»£c káº¿t quáº£ pháº£n há»“i tá»« thiáº¿t bá»‹',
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
        out.reason = 'Loa mĂ¡y Host Ä‘ang táº¯t tiáº¿ng hoáº·c Ă¢m lÆ°á»£ng quĂ¡ nhá» â€” hĂ£y má»Ÿ loa PC rá»“i Ä‘o láº¡i';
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

    // =========================================================================
    // FAST SYNCHRONIZED MULTI-DEVICE TDMA BROADCAST BEEPBEEP (when >= 2 peers)
    // Measures Host-L <-> Peer i, Host-R <-> Peer i, AND ALL Peer i <-> Peer j
    // pairwise distances simultaneously in 2-3 passes (~5-7s TOTAL for 4 devices!)
    // so Host can run true 2D Trilateration + Stereo L/R direction alignment!
    // =========================================================================
    const tdmaHandledIds = new Set<string>();
    const pairwiseByKey = new Map<string, { idA: string; idB: string; rounds: Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }> }>();
    const canUseTdma =
      peers.length >= 2 &&
      hostSupportsUltrasonic &&
      typeof callbacks.sendTdmaMessage === 'function' &&
      typeof callbacks.waitForTdmaReady === 'function' &&
      typeof callbacks.waitForTdmaResponse === 'function';

    if (canUseTdma) {
      const slotIntervalMs = 420;
      const tdmaChirpMs = 50;
      const tdmaChirpSec = tdmaChirpMs / 1000;
      const fLowHz = ULTRASONIC_F_LOW_HZ;
      const fHighHz = ULTRASONIC_F_HIGH_HZ;
      const maxTdmaRounds = 3;

      const peerSlotMap = new Map<string, number>();
      peers.forEach((p, idx) => peerSlotMap.set(p.deviceId, 2 + idx));
      const hostCollectedL = new Map<string, Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }>>();
      const hostCollectedR = new Map<string, Array<{ out: PingPongDistanceOutput; band: 'ultrasonic' | 'audible' }>>();
      const tdmaSkipReason = new Map<string, string>();
      const tdmaUnsupportedIds = new Set<string>();
      peers.forEach((p) => {
        hostCollectedL.set(p.deviceId, []);
        hostCollectedR.set(p.deviceId, []);
      });

      let activePeers = [...peers];
      const upPlay = generateLinearChirp(playCtx.sampleRate || 48000, tdmaChirpSec, fLowHz, fHighHz, 0.9);
      const downPlay = generateLinearChirp(playCtx.sampleRate || 48000, tdmaChirpSec, fHighHz, fLowHz, 0.9);
      const upRef = generateLinearChirp(sampleRate, tdmaChirpSec, fLowHz, fHighHz, 0.85);
      const downRef = generateLinearChirp(sampleRate, tdmaChirpSec, fHighHz, fLowHz, 0.85);

      for (let round = 1; round <= maxTdmaRounds && activePeers.length >= 2; round++) {
        const sid = `tdma-${Date.now()}-r${round}`;
        const totalSlots = 2 + activePeers.length;
        const recordAfterGoMs = totalSlots * slotIntervalMs + 420;
        const roundSlotOfPeer = new Map<string, number>();
        activePeers.forEach((p, i) => roundSlotOfPeer.set(p.deviceId, 2 + i));

        callbacks.onProgress(
          `Äo sĂ³ng Ă¢m Ä‘a thiáº¿t bá»‹ + giao há»™i 2D (${activePeers.length} loa Â· lÆ°á»£t ${round}/${maxTdmaRounds})...`
        );

        const readyPromises = activePeers.map((p) => {
          const slotIndex = roundSlotOfPeer.get(p.deviceId)!;
          const rp = callbacks.waitForTdmaReady!(sid, p.deviceId, 1300);
          callbacks.sendTdmaMessage!({
            type: 'acoustic_ranging_tdma_req',
            version: 1,
            sessionId: sid,
            targetPeerId: p.deviceId,
            deviceId: p.deviceId,
            slotIndex,
            totalSlots,
            slotIntervalMs,
            chirpDurationMs: tdmaChirpMs,
            fLowHz,
            fHighHz,
            recordAfterGoMs,
          });
          return rp.then((msg) => ({ peer: p, slotIndex, msg }));
        });

        const readyResults = await Promise.all(readyPromises);
        const readyPeers: Array<{ peer: { deviceId: string; name: string }; slotIndex: number; sr: number }> = [];
        for (const r of readyResults) {
          if (!r.msg) {
            // Peer did not understand TDMA -> fall back to legacy ping-pong for this peer
            tdmaUnsupportedIds.add(r.peer.deviceId);
          } else if (!r.msg.ok) {
            tdmaSkipReason.set(r.peer.deviceId, r.msg.reason || 'Thiáº¿t bá»‹ khĂ´ng cĂ³ micro');
            tdmaHandledIds.add(r.peer.deviceId);
          } else {
            readyPeers.push({ peer: r.peer, slotIndex: r.slotIndex, sr: r.msg.sampleRate || 48000 });
          }
        }

        if (readyPeers.length < 2) {
          // Broadcast empty go so any single ready peer exits promptly, then fall back to sequential
          if (readyPeers.length === 1) {
            callbacks.sendTdmaMessage!({
              type: 'acoustic_ranging_tdma_go',
              version: 1,
              sessionId: sid,
              activeSlots: [0, 1],
            });
          }
          break;
        }

        // Prune non-ready peers for next rounds
        activePeers = readyPeers.map((rp) => rp.peer);
        const activeSlots = [0, 1, ...readyPeers.map((rp) => rp.slotIndex)];
        const resPromises = readyPeers.map((rp) =>
          callbacks.waitForTdmaResponse!(sid, rp.peer.deviceId, recordAfterGoMs + 2200).then((msg) => ({
            ...rp,
            msg,
          }))
        );

        // Broadcast GO simultaneously to ALL ready peers and snapshot Host's goSampleIdx!
        const hostGoSample = totalSamples;
        callbacks.sendTdmaMessage!({
          type: 'acoustic_ranging_tdma_go',
          version: 1,
          sessionId: sid,
          activeSlots,
        });

        // Host plays Slot 0 (Left, Up-Chirp) at +60 ms and Slot 1 (Right, Down-Chirp) at +60+slotIntervalMs
        await sleep(60);
        await playHostChirp(upPlay, playCtx.sampleRate || 48000, 'L');
        await sleep(slotIntervalMs);
        await playHostChirp(downPlay, playCtx.sampleRate || 48000, 'R');

        const neededEnd = hostGoSample + Math.round((recordAfterGoMs * sampleRate) / 1000);
        const waitDeadline = Date.now() + recordAfterGoMs + 900;
        while (totalSamples < neededEnd && Date.now() < waitDeadline) {
          await sleep(15);
        }

        const peerResponses = await Promise.all(resPromises);
        const sliceStart = Math.max(0, hostGoSample - Math.round(sampleRate * 0.04));
        const sliceEnd = Math.min(totalSamples, neededEnd + Math.round(sampleRate * 0.1));
        const hostSlice = sliceChunks(chunks, sliceStart, sliceEnd);
        const hostGoOffset = hostGoSample - sliceStart;

        // Detect Host's own L (slot 0) and R (slot 1) first, then use each peer's reported self-emission
        // offset (pSelf - pGo) to lock Host's search window cleanly onto that peer's true arrival!
        const hostArrivals = new Map<number, { sampleIdx: number; snrDb: number }>();
        const peerEmitOffsetSec = new Map<number, number>();
        for (const pr of peerResponses) {
          if (!pr.msg || !pr.msg.ok || !Array.isArray(pr.msg.arrivals)) continue;
          const pGo = Number(pr.msg.goSampleIdx ?? 0);
          const pSr = pr.msg.sampleRate || pr.sr || 48000;
          const selfArr = pr.msg.arrivals.find((a) => a.slot === pr.slotIndex);
          if (selfArr && selfArr.snrDb >= MIN_RANGING_SNR_DB && selfArr.sampleIdx > pGo) {
            peerEmitOffsetSec.set(pr.slotIndex, (selfArr.sampleIdx - pGo) / pSr);
          }
        }
        for (const slot of activeSlots) {
          const ref = slot % 2 === 0 ? upRef : downRef;
          const base = hostGoOffset + Math.round(((60 + slot * slotIntervalMs) * sampleRate) / 1000);
          let s0 = Math.max(0, base + Math.round(sampleRate * 0.04));
          let s1 = Math.min(hostSlice.length, base + Math.round(sampleRate * 0.40));
          const knownOff = peerEmitOffsetSec.get(slot);
          if (slot >= 2 && typeof knownOff === 'number' && knownOff > 0.1) {
            const center = hostGoOffset + Math.round(knownOff * sampleRate);
            s0 = Math.max(s0, center - Math.round(sampleRate * 0.11));
            s1 = Math.min(s1, center + Math.round(sampleRate * 0.14));
          }
          const ratio = slot === 0 || slot === 1 ? 0.30 : 0.08;
          const det = findChirpArrivalSample(hostSlice, ref, sampleRate, fLowHz, fHighHz, s0, s1, ratio);
          hostArrivals.set(slot, { sampleIdx: det.sampleIdx, snrDb: det.snrDb });
        }

        const hSlot0 = hostArrivals.get(0);
        const hSlot1 = hostArrivals.get(1);
        const validPeerMap = new Map<number, { deviceId: string; sr: number; arrivals: Map<number, { sampleIdx: number; snrDb: number }> }>();

        for (const pr of peerResponses) {
          if (!pr.msg || !pr.msg.ok || !Array.isArray(pr.msg.arrivals)) continue;
          const arrMap = new Map<number, { sampleIdx: number; snrDb: number }>();
          for (const a of pr.msg.arrivals) {
            arrMap.set(a.slot, { sampleIdx: a.sampleIdx, snrDb: a.snrDb });
          }
          const peerSr = pr.msg.sampleRate || pr.sr || 48000;
          validPeerMap.set(pr.slotIndex, { deviceId: pr.peer.deviceId, sr: peerSr, arrivals: arrMap });
          tdmaHandledIds.add(pr.peer.deviceId);

          const hPeer = hostArrivals.get(pr.slotIndex);
          const pSelf = arrMap.get(pr.slotIndex);
          const pFromL = arrMap.get(0);
          const pFromR = arrMap.get(1);

          // Host Left (Slot 0) <-> Peer (pr.slotIndex)
          if (hSlot0 && hPeer && pSelf && pFromL) {
            const outL = computePingPongDistanceMeters({
              deltaASamples: hPeer.sampleIdx - hSlot0.sampleIdx,
              deltaBSamples: pSelf.sampleIdx - pFromL.sampleIdx,
              sampleRate,
              peerSampleRate: peerSr,
              snrHostPingDb: hSlot0.snrDb,
              snrHostPongDb: hPeer.snrDb,
              snrPeerPingDb: pFromL.snrDb,
              snrPeerPongDb: pSelf.snrDb,
              dSelfHostM: 0.16,
              dSelfPeerM: 0.08,
              band: 'ultrasonic',
            });
            hostCollectedL.get(pr.peer.deviceId)?.push({ out: outL, band: 'ultrasonic' });
          }
          // Host Right (Slot 1) <-> Peer (pr.slotIndex)
          if (hSlot1 && hPeer && pSelf && pFromR) {
            const outR = computePingPongDistanceMeters({
              deltaASamples: hPeer.sampleIdx - hSlot1.sampleIdx,
              deltaBSamples: pSelf.sampleIdx - pFromR.sampleIdx,
              sampleRate,
              peerSampleRate: peerSr,
              snrHostPingDb: hSlot1.snrDb,
              snrHostPongDb: hPeer.snrDb,
              snrPeerPingDb: pFromR.snrDb,
              snrPeerPongDb: pSelf.snrDb,
              dSelfHostM: 0.16,
              dSelfPeerM: 0.08,
              band: 'ultrasonic',
            });
            hostCollectedR.get(pr.peer.deviceId)?.push({ out: outR, band: 'ultrasonic' });
          }
        }

        // Compute ALL Peer i <-> Peer j pairwise BeepBeep distances!
        const respondedSlots = Array.from(validPeerMap.keys()).sort((a, b) => a - b);
        for (let ai = 0; ai < respondedSlots.length; ai++) {
          for (let bi = ai + 1; bi < respondedSlots.length; bi++) {
            const sA = respondedSlots[ai];
            const sB = respondedSlots[bi];
            const devA = validPeerMap.get(sA)!;
            const devB = validPeerMap.get(sB)!;
            const aSelf = devA.arrivals.get(sA);
            const aFromB = devA.arrivals.get(sB);
            const bSelf = devB.arrivals.get(sB);
            const bFromA = devB.arrivals.get(sA);
            if (!aSelf || !aFromB || !bSelf || !bFromA) continue;
            const outPair = computePingPongDistanceMeters({
              deltaASamples: aFromB.sampleIdx - aSelf.sampleIdx,
              deltaBSamples: bSelf.sampleIdx - bFromA.sampleIdx,
              sampleRate: devA.sr,
              peerSampleRate: devB.sr,
              snrHostPingDb: aSelf.snrDb,
              snrHostPongDb: aFromB.snrDb,
              snrPeerPingDb: bFromA.snrDb,
              snrPeerPongDb: bSelf.snrDb,
              dSelfHostM: 0.08,
              dSelfPeerM: 0.08,
              band: 'ultrasonic',
            });
            const key = `${devA.deviceId}|${devB.deviceId}`;
            if (!pairwiseByKey.has(key)) {
              pairwiseByKey.set(key, { idA: devA.deviceId, idB: devB.deviceId, rounds: [] });
            }
            pairwiseByKey.get(key)!.rounds.push({ out: outPair, band: 'ultrasonic' });
          }
        }

        // Adaptive early-stop after Round 2 if EVERY active peer's L & R rounds agree within <= 6 cm!
        if (round === 2 && activePeers.length >= 2) {
          const allConverged = activePeers.every((p) => {
            const ls = hostCollectedL.get(p.deviceId) || [];
            const rs = hostCollectedR.get(p.deviceId) || [];
            const lOk = ls.length >= 2 && ls[0].out.ok && ls[1].out.ok && Math.abs(ls[0].out.distanceM - ls[1].out.distanceM) <= 0.06;
            const rOk = rs.length >= 2 && rs[0].out.ok && rs[1].out.ok && Math.abs(rs[0].out.distanceM - rs[1].out.distanceM) <= 0.06;
            return lOk && rOk;
          });
          if (allConverged) break;
        }
        if (round < maxTdmaRounds) await sleep(65);
      }

      // Finalize TDMA peer results (any peer that got 0 valid ultrasonic rounds falls through to sequential audible fallback!)
      for (const p of peers) {
        if (tdmaSkipReason.has(p.deviceId)) {
          results.push({
            ok: false,
            deviceId: p.deviceId,
            name: p.name,
            distanceM: 0,
            spreadCm: 0,
            validRounds: 0,
            bandUsed: 'none',
            minSnrDb: -120,
            reason: tdmaSkipReason.get(p.deviceId),
          });
          continue;
        }
        if (!tdmaHandledIds.has(p.deviceId) || tdmaUnsupportedIds.has(p.deviceId)) continue;
        const ls = hostCollectedL.get(p.deviceId) || [];
        const rs = hostCollectedR.get(p.deviceId) || [];
        const aggL = aggregateRangingRounds(p.deviceId, p.name, ls);
        const aggR = aggregateRangingRounds(p.deviceId, p.name, rs);
        const fallbackAll = aggregateRangingRounds(p.deviceId, p.name, [...ls, ...rs]);
        const agg = combineStereoChannelRangingResults(p.deviceId, p.name, aggL, aggR, fallbackAll);
        if (agg.ok) {
          results.push(agg);
          callbacks.onLog?.('Acoustic TDMA peer summary', {
            deviceId: agg.deviceId,
            name: agg.name,
            distanceM: agg.distanceM,
            distLM: agg.distLM ?? null,
            distRM: agg.distRM ?? null,
            spreadCm: agg.spreadCm,
            validRounds: agg.validRounds,
            minSnrDb: Math.round(agg.minSnrDb * 10) / 10,
          });
        } else {
          // Let sequential loop try audible 7-11 kHz fallback for this peer
          tdmaHandledIds.delete(p.deviceId);
        }
      }
    }

    // Sequential fallback for single-peer mode, legacy peers without TDMA, or audible 7-11 kHz fallback
    for (let idx = 0; idx < peers.length; idx++) {
      const peer = peers[idx];
      if (tdmaHandledIds.has(peer.deviceId)) continue;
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
            `Äo khoáº£ng cĂ¡ch sĂ³ng Ă¢m (${activeBand === 'ultrasonic' ? '16.5â€“20 kHz' : '7â€“11 kHz'}): ${peer.name} Â· lÆ°á»£t ${roundSeq} (${ch})...`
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
        `Äang Ä‘o khoáº£ng cĂ¡ch sĂ³ng Ă¢m (${band === 'ultrasonic' ? '16.5â€“20 kHz' : '7â€“11 kHz'}): ${peer.name} (${idx + 1}/${peers.length})...`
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
          `${peer.name}: loa/mic giáº£m dáº£i 16.5â€“20 kHz â†’ tá»± chuyá»ƒn dáº£i 7â€“11 kHz (${idx + 1}/${peers.length})...`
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

    // Aggregate pairwise Peer <-> Peer BeepBeep distances for 2D Trilateration!
    const pairwiseEdges: PairwiseDistanceEdge[] = [];
    for (const entry of pairwiseByKey.values()) {
      const aggPair = aggregateRangingRounds(`${entry.idA}|${entry.idB}`, 'pair', entry.rounds);
      if (aggPair.ok && aggPair.distanceM >= 0.08) {
        pairwiseEdges.push({
          idA: entry.idA,
          idB: entry.idB,
          distanceM: aggPair.distanceM,
          spreadCm: aggPair.spreadCm,
          weight: aggPair.validRounds >= 2 ? 1.2 : 0.7,
        });
      }
    }

    // Solve 2D (x, y) coordinates & directions (Trilateration + Stereo L/R axis alignment!)
    const peerLookup = new Map(peers.map((p) => [p.deviceId, p]));
    const layout2D = solveSpatialLayout2D({
      hostId: 'windows-host',
      hostOrientation: 'landscape',
      defaultStereoBaselineM: 0.28,
      peers: results
        .filter((r) => r.ok && r.distanceM >= 0.1)
        .map((r) => {
          const meta = peerLookup.get(r.deviceId);
          return {
            deviceId: r.deviceId,
            name: r.name,
            distanceM: r.distanceM,
            distLM: r.distLM ?? null,
            distRM: r.distRM ?? null,
            prevX: meta?.prevX,
            prevY: meta?.prevY,
            hasManualPrior: meta?.hasManualPrior,
          };
        }),
      pairwiseDistances: pairwiseEdges,
    });

    const posById = new Map(layout2D.positions.map((p) => [p.deviceId, p]));
    const enrichedResults = results.map((r) => {
      const pos = posById.get(r.deviceId);
      if (!pos) return r;
      return {
        ...r,
        xMeters: pos.xMeters,
        yMeters: pos.yMeters,
        azimuthDeg: pos.azimuthDeg,
        speakerRole: pos.role,
        directionMethod: pos.method,
      };
    });

    callbacks.onLog?.('Acoustic 2D layout solved', {
      solvedByTrilateration: layout2D.solvedByTrilateration,
      anchorCount: layout2D.anchorCount,
      pairwiseCount: layout2D.pairwiseCount,
      rmsErrorCm: layout2D.rmsErrorCm,
      estimatedBaselineM: layout2D.estimatedBaselineM,
      positions: layout2D.positions.map((p) => ({
        name: p.name,
        x: p.xMeters,
        y: p.yMeters,
        d: p.distanceM,
        az: p.azimuthDeg,
        role: p.role,
        method: p.method,
      })),
    });

    return { ok: true, results: enrichedResults, layout2D };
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

const windowsTdmaGoWaiters = new Map<string, (activeSlots: number[]) => void>();
const windowsTdmaGoCache = new Map<string, number[]>();

export function notifyWindowsTdmaGo(sessionId: string, activeSlots: number[]): void {
  if (!sessionId) return;
  const cb = windowsTdmaGoWaiters.get(sessionId);
  if (cb) {
    windowsTdmaGoWaiters.delete(sessionId);
    cb(activeSlots);
  } else {
    if (windowsTdmaGoCache.size > 32) windowsTdmaGoCache.clear();
    windowsTdmaGoCache.set(sessionId, activeSlots);
  }
}

/**
 * Windows Peer Responder for Synchronized Multi-Device TDMA Broadcast BeepBeep
 * when an Android phone/tablet initiates 2D Trilateration!
 */
export async function handleWindowsTdmaRangingRequest(opts: {
  req: {
    sessionId: string;
    slotIndex?: number;
    totalSlots?: number;
    slotIntervalMs?: number;
    chirpDurationMs?: number;
    fLowHz?: number;
    fHighHz?: number;
    recordAfterGoMs?: number;
  };
  deviceId: string;
  selectedMicDeviceId: string;
  sendReply: (msg: AcousticRangingTdmaReadyMsg | AcousticRangingTdmaResMsg) => void;
  onLog?: (message: string, data?: Record<string, unknown>) => void;
}): Promise<void> {
  const { req, deviceId, selectedMicDeviceId, sendReply, onLog } = opts;
  const sessionId = String(req.sessionId || '');
  const slotIndex = Math.max(0, Number(req.slotIndex ?? 2));
  const totalSlots = Math.max(2, Math.min(16, Number(req.totalSlots ?? slotIndex + 1)));
  const slotIntervalMs = Math.max(260, Math.min(700, Number(req.slotIntervalMs ?? 420)));
  const chirpMs = Math.max(30, Math.min(120, Number(req.chirpDurationMs ?? 50)));
  const fLowHz = Number(req.fLowHz ?? ULTRASONIC_F_LOW_HZ);
  const fHighHz = Number(req.fHighHz ?? ULTRASONIC_F_HIGH_HZ);
  const recordAfterGoMs = Math.max(700, Math.min(6500, Number(req.recordAfterGoMs ?? totalSlots * slotIntervalMs + 360)));

  if (!navigator.mediaDevices?.getUserMedia) {
    sendReply({
      type: 'acoustic_ranging_tdma_ready',
      sessionId,
      deviceId,
      slotIndex,
      ok: false,
      reason: 'Windows khĂ´ng há»— trá»£ Micro (getUserMedia)',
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
      type: 'acoustic_ranging_tdma_ready',
      sessionId,
      deviceId,
      slotIndex,
      ok: false,
      reason: `KhĂ´ng má»Ÿ Ä‘Æ°á»£c Micro PC: ${err instanceof Error ? err.message : String(err)}`,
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
    workletNode = new AudioWorkletNode(micCtx, 'duo-ranging-mic', { numberOfInputs: 1, numberOfOutputs: 0 });
    workletNode.port.onmessage = (ev) => {
      const data = ev.data as Float32Array;
      if (!data || data.length === 0) return;
      chunks.push(data);
      totalSamples += data.length;
    };
    source.connect(workletNode);

    const t0 = Date.now();
    while (totalSamples === 0 && Date.now() - t0 < 1200) await sleep(15);
    if (totalSamples === 0) {
      sendReply({
        type: 'acoustic_ranging_tdma_ready',
        sessionId,
        deviceId,
        slotIndex,
        ok: false,
        reason: 'Micro PC khĂ´ng tráº£ vá» tĂ­n hiá»‡u Ă¢m thanh',
      });
      return;
    }

    const waitGo = new Promise<number[] | null>((resolve) => {
      const cached = windowsTdmaGoCache.get(sessionId);
      if (cached) {
        windowsTdmaGoCache.delete(sessionId);
        resolve(cached);
        return;
      }
      const timer = setTimeout(() => {
        windowsTdmaGoWaiters.delete(sessionId);
        resolve(null);
      }, 2600);
      windowsTdmaGoWaiters.set(sessionId, (slots) => {
        clearTimeout(timer);
        resolve(slots);
      });
    });

    sendReply({
      type: 'acoustic_ranging_tdma_ready',
      sessionId,
      deviceId,
      slotIndex,
      ok: true,
      sampleRate: sr,
    });

    const activeSlots = await waitGo;
    if (!activeSlots) {
      sendReply({
        type: 'acoustic_ranging_tdma_res',
        sessionId,
        deviceId,
        slotIndex,
        ok: false,
        reason: 'Timeout chá» Ä‘á»“ng bá»™ TDMA',
      });
      return;
    }

    const goSampleIdx = totalSamples;
    const playSr = playCtx.sampleRate || 48000;
    const chirpSec = chirpMs / 1000;
    const isEven = slotIndex % 2 === 0;
    const myChirp = isEven
      ? generateLinearChirp(playSr, chirpSec, fLowHz, fHighHz, 0.9)
      : generateLinearChirp(playSr, chirpSec, fHighHz, fLowHz, 0.9);

    const playDelayMs = 60 + slotIndex * slotIntervalMs;
    setTimeout(() => {
      if (!playCtx) return;
      try {
        const chCount = playCtx.destination.maxChannelCount >= 2 ? 2 : 1;
        const buf = playCtx.createBuffer(chCount, myChirp.length, playSr);
        buf.copyToChannel(myChirp, 0); // Single Left speaker avoids stereo cancellation
        const node = playCtx.createBufferSource();
        node.buffer = buf;
        node.connect(playCtx.destination);
        node.start();
      } catch {
        // ignore
      }
    }, playDelayMs);

    const neededEnd = goSampleIdx + Math.round((recordAfterGoMs * sr) / 1000);
    const deadline = Date.now() + recordAfterGoMs + 900;
    while (totalSamples < neededEnd && Date.now() < deadline) await sleep(15);

    const recStart = Math.max(0, goSampleIdx - Math.round(sr * 0.04));
    const recSlice = sliceChunks(chunks, recStart, totalSamples);
    const goOff = goSampleIdx - recStart;
    const upRef = generateLinearChirp(sr, chirpSec, fLowHz, fHighHz, 0.85);
    const downRef = generateLinearChirp(sr, chirpSec, fHighHz, fLowHz, 0.85);
    const slotsToScan = activeSlots.length > 0 ? activeSlots : Array.from({ length: totalSlots }, (_, i) => i);

    const arrivals: AcousticRangingTdmaArrival[] = slotsToScan.map((slot) => {
      const ref = slot % 2 === 0 ? upRef : downRef;
      const base = goOff + Math.round(((60 + slot * slotIntervalMs) * sr) / 1000);
      const s0 = Math.max(0, base + Math.round(sr * 0.04));
      const s1 = Math.min(recSlice.length, base + Math.round(sr * 0.40));
      const ratio = slot === slotIndex ? 0.30 : 0.08;
      const det = findChirpArrivalSample(recSlice, ref, sr, fLowHz, fHighHz, s0, s1, ratio);
      return { slot, sampleIdx: det.sampleIdx, snrDb: det.snrDb };
    });

    onLog?.('Windows TDMA ranging responder done', { sessionId, slotIndex, slotsScanned: arrivals.length });
    sendReply({
      type: 'acoustic_ranging_tdma_res',
      sessionId,
      deviceId,
      slotIndex,
      ok: true,
      sampleRate: sr,
      goSampleIdx: goOff,
      arrivals,
    });
  } catch (err) {
    sendReply({
      type: 'acoustic_ranging_tdma_res',
      sessionId,
      deviceId,
      slotIndex,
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
      reason: 'Windows khĂ´ng há»— trá»£ Micro (getUserMedia)',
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
      reason: `KhĂ´ng má»Ÿ Ä‘Æ°á»£c Micro PC: ${err instanceof Error ? err.message : String(err)}`,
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
        reason: 'Micro PC khĂ´ng tráº£ vá» tĂ­n hiá»‡u Ă¢m thanh',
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
