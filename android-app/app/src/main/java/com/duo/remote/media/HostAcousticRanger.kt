package com.duo.remote.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.duo.remote.core.DuoLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Android Host Two-Way Ping-Pong + Synchronized TDMA Broadcast BeepBeep Acoustic Ranger.
 * Mirrors `windows-app/src/audio/hostAcousticRanger.ts` identically: measures Host L/R + all
 * Peer-to-Peer pairwise distances and solves 2D (x, y) coordinates & speaker direction via
 * Trilateration + Stereo L/R axis alignment!
 */
object HostAcousticRanger {

    data class PeerTarget(
        val deviceId: String,
        val name: String,
        val prevX: Double? = null,
        val prevY: Double? = null,
        val hasManualPrior: Boolean = false
    )

    data class RunResult(
        val ok: Boolean,
        val error: String? = null,
        val results: List<AcousticRangingDsp.AggregatedRangingResult> = emptyList(),
        val layout2D: AcousticTrilateration.Layout2DResult? = null
    )

    @SuppressLint("MissingPermission")
    suspend fun run(
        context: Context,
        peers: List<PeerTarget>,
        roundsPerPeer: Int = 3,
        sendRequest: (JSONObject) -> Unit,
        awaitReady: suspend (sessionId: String, timeoutMs: Long) -> JSONObject?,
        awaitResponse: suspend (sessionId: String, timeoutMs: Long) -> JSONObject?,
        onProgress: (String) -> Unit
    ): RunResult = withContext(Dispatchers.IO) {
        if (peers.isEmpty()) return@withContext RunResult(ok = true, results = emptyList())
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext RunResult(ok = false, error = "Chưa cấp quyền Micro (RECORD_AUDIO) để đo khoảng cách sóng âm.")
        }

        val sr = 48000
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            return@withContext RunResult(ok = false, error = "Thiết bị Host không hỗ trợ ghi âm 48 kHz.")
        }

        // Ensure system-wide hardware mic mute (e.g. Qualcomm HAL `mic_mute=true`) is cleared before recording
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (am != null) {
                if (am.isMicrophoneMute) am.isMicrophoneMute = false
                am.setParameters("mic_mute=false")
            }
        }

        val sources = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) sources.add(MediaRecorder.AudioSource.UNPROCESSED)
        sources.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        sources.add(MediaRecorder.AudioSource.MIC)

        var recorder: AudioRecord? = null
        for (src in sources) {
            val cand = runCatching {
                AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf * 4, sr / 2))
            }.getOrNull()
            if (cand != null && cand.state == AudioRecord.STATE_INITIALIZED) {
                val warmOk = runCatching {
                    cand.startRecording()
                    val warm = ShortArray(960)
                    var nonZero = false
                    for (attempt in 0 until 4) {
                        val n = cand.read(warm, 0, warm.size)
                        if (n <= 0) break
                        for (i in 0 until n) {
                            if (warm[i].toInt() != 0) {
                                nonZero = true
                                break
                            }
                        }
                        if (nonZero) break
                    }
                    if (!nonZero && src != MediaRecorder.AudioSource.MIC) {
                        cand.stop()
                        cand.release()
                        false
                    } else true
                }.getOrDefault(false)
                if (warmOk) {
                    recorder = cand
                    break
                }
            } else {
                runCatching { cand?.release() }
            }
        }
        if (recorder == null) {
            return@withContext RunResult(ok = false, error = "Không thể mở Micro Host để đo khoảng cách sóng âm.")
        }

        val chunks = CopyOnWriteArrayList<FloatArray>()
        val totalSamples = AtomicInteger(0)
        val running = AtomicBoolean(true)

        val captureThread = Thread({
            val buf = ShortArray(1920)
            while (running.get()) {
                val n = recorder.read(buf, 0, buf.size)
                if (n <= 0) break
                val f = FloatArray(n) { i -> buf[i] / 32768f }
                chunks.add(f)
                totalSamples.addAndGet(n)
            }
        }, "DUO-HostRangingMic").apply {
            isDaemon = true
        }

        val results = mutableListOf<AcousticRangingDsp.AggregatedRangingResult>()
        val pongDelayMs = 280
        val recordDurationMs = 800
        val chirpMs = 50
        val chirpSec = chirpMs / 1000.0
        val targetRounds = roundsPerPeer.coerceIn(1, 5)

        try {
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                recorder.startRecording()
            }
            captureThread.start()
            val waitStart = System.currentTimeMillis()
            while (totalSamples.get() == 0 && System.currentTimeMillis() - waitStart < 1500) {
                delay(20)
            }
            if (totalSamples.get() == 0) {
                return@withContext RunResult(ok = false, error = "Micro Host không trả về tín hiệu âm thanh.")
            }

            suspend fun runOneRound(peer: PeerTarget, band: String, roundNum: Int, channel: Int = 0): Triple<Boolean, String?, PingPongDistanceResult> {
                val fLow = if (band == "ultrasonic") AcousticRangingDsp.ULTRASONIC_F_LOW_HZ else AcousticRangingDsp.AUDIBLE_FALLBACK_F_LOW_HZ
                val fHigh = if (band == "ultrasonic") AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ else AcousticRangingDsp.AUDIBLE_FALLBACK_F_HIGH_HZ
                val sessionId = "arng-${System.currentTimeMillis()}-r$roundNum"

                sendRequest(
                    JSONObject()
                        .put("type", "acoustic_ranging_pingpong_req")
                        .put("version", 1)
                        .put("sessionId", sessionId)
                        .put("targetPeerId", peer.deviceId)
                        .put("deviceId", peer.deviceId)
                        .put("fLowHz", fLow)
                        .put("fHighHz", fHigh)
                        .put("chirpDurationMs", chirpMs)
                        .put("pongDelayMs", pongDelayMs)
                        .put("recordDurationMs", recordDurationMs)
                )

                val ready = awaitReady(sessionId, 2400L)
                if (ready == null) {
                    return Triple(
                        true,
                        "Thiết bị chưa hỗ trợ đo sóng âm",
                        PingPongDistanceResult(false, 0.0, 0.0, -120.0, "Timeout ready")
                    )
                }
                if (!ready.optBoolean("ok", false)) {
                    val reason = ready.optString("reason", "Thiết bị không có Micro")
                    return Triple(
                        true,
                        reason,
                        PingPongDistanceResult(false, 0.0, 0.0, -120.0, reason)
                    )
                }

                delay(20)
                val pingSentSample = totalSamples.get()
                val pingPlay = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fLow, fHigh, 0.90f)
                playStereoChannelChirp(pingPlay, sr, channel)

                val resMsg = awaitResponse(sessionId, 3200L)
                val neededEnd = pingSentSample + (sr * 78) / 100
                val deadline = System.currentTimeMillis() + 1250L
                while (totalSamples.get() < neededEnd && System.currentTimeMillis() < deadline) {
                    delay(15)
                }

                if (resMsg == null || !resMsg.optBoolean("ok", false)) {
                    val reason = resMsg?.optString("reason", "Không nhận được kết quả từ thiết bị") ?: "Timeout response"
                    return Triple(false, null, PingPongDistanceResult(false, 0.0, 0.0, -120.0, reason))
                }

                val sliceStart = (pingSentSample - (sr * 4) / 100).coerceAtLeast(0)
                val sliceEnd = minOf(totalSamples.get(), pingSentSample + (sr * 90) / 100)
                val hostSlice = sliceChunks(chunks, sliceStart, sliceEnd)

                val pingRef = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fLow, fHigh, 0.85f)
                val pongRef = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fHigh, fLow, 0.85f)

                val selfEnd = minOf(hostSlice.size, (sr * 34) / 100)
                val hostSelfPing = AcousticRangingDsp.findChirpArrivalSample(hostSlice, pingRef, sr, fLow, fHigh, 0, selfEnd, 0.30)

                val deltaB = resMsg.optDouble("deltaBSamples", 0.0)
                val peerSr = resMsg.optInt("sampleRate", sr).coerceAtLeast(8000)
                val deltaBInHost = deltaB * (sr.toDouble() / peerSr.toDouble())
                val minPhysStart = (hostSelfPing.sampleIdx + sr * 0.14).toInt().coerceAtLeast(0)
                val expectedPong = hostSelfPing.sampleIdx + deltaBInHost
                val pongStart = maxOf(minPhysStart, (expectedPong - sr * 0.045).toInt()).coerceIn(0, hostSlice.size)
                val pongEnd = maxOf(pongStart + pongRef.size + 64, (expectedPong + sr * 0.145).toInt()).coerceIn(pongStart, hostSlice.size)
                val hostRxPong = AcousticRangingDsp.findChirpArrivalSample(hostSlice, pongRef, sr, fLow, fHigh, pongStart, pongEnd, 0.08)

                val deltaA = hostRxPong.sampleIdx - hostSelfPing.sampleIdx

                val out = AcousticRangingDsp.computePingPongDistanceMeters(
                    deltaASamples = deltaA,
                    deltaBSamples = deltaB,
                    sampleRate = sr,
                    snrHostPingDb = hostSelfPing.snrDb,
                    snrHostPongDb = hostRxPong.snrDb,
                    snrPeerPingDb = resMsg.optDouble("snrPingDb", -120.0),
                    snrPeerPongDb = resMsg.optDouble("snrPongDb", -120.0),
                    peerSampleRate = peerSr
                )
                return Triple(false, null, out)
            }

            // Warm up Android Host speaker amp before Round 1
            runCatching { playStereoChannelChirp(FloatArray((sr * 15) / 1000) { 0.0002f }, sr, 0) }
            delay(80)

            val tdmaHandledIds = HashSet<String>()
            val pairwiseByKey = LinkedHashMap<String, Triple<String, String, MutableList<Pair<PingPongDistanceResult, String>>>>()

            // Synchronized Multi-Device TDMA Broadcast BeepBeep when >= 2 peers!
            if (peers.size >= 2) {
                val slotIntervalMs = 420
                val tdmaChirpMs = 55
                val tdmaChirpSec = tdmaChirpMs / 1000.0
                val fLow = AcousticRangingDsp.ULTRASONIC_F_LOW_HZ
                val fHigh = AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ
                val maxTdmaRounds = 3

                val hostCollectedL = peers.associate { it.deviceId to mutableListOf<Pair<PingPongDistanceResult, String>>() }
                val hostCollectedR = peers.associate { it.deviceId to mutableListOf<Pair<PingPongDistanceResult, String>>() }
                val tdmaSkipReason = HashMap<String, String>()
                val tdmaUnsupportedIds = HashSet<String>()

                var activePeers = peers.toList()
                val upPlay = AcousticRangingDsp.generateLinearChirp(sr, tdmaChirpSec, fLow, fHigh, 0.90f)
                val downPlay = AcousticRangingDsp.generateLinearChirp(sr, tdmaChirpSec, fHigh, fLow, 0.90f)
                val upRef = AcousticRangingDsp.generateLinearChirp(sr, tdmaChirpSec, fLow, fHigh, 0.85f)
                val downRef = AcousticRangingDsp.generateLinearChirp(sr, tdmaChirpSec, fHigh, fLow, 0.85f)

                for (round in 1..maxTdmaRounds) {
                    if (activePeers.size < 2) break
                    val sid = "atdma-${System.currentTimeMillis()}-r$round"
                    val totalSlots = 2 + activePeers.size
                    val recordAfterGoMs = totalSlots * slotIntervalMs + 420
                    val slotMap = activePeers.withIndex().associate { it.value.deviceId to (2 + it.index) }

                    onProgress("Đo sóng âm đa thiết bị + giao hội 2D (${activePeers.size} loa · lượt $round/$maxTdmaRounds)...")

                    val readyDefs = activePeers.map { p ->
                        val slotIndex = slotMap[p.deviceId]!!
                        async {
                            val d = awaitReady("$sid:${p.deviceId}", 1300L)
                            Triple(p, slotIndex, d)
                        }
                    }
                    // Send requests right after launching waiters
                    activePeers.forEach { p ->
                        val slotIndex = slotMap[p.deviceId]!!
                        sendRequest(
                            JSONObject()
                                .put("type", "acoustic_ranging_tdma_req")
                                .put("version", 1)
                                .put("sessionId", sid)
                                .put("targetPeerId", p.deviceId)
                                .put("deviceId", p.deviceId)
                                .put("slotIndex", slotIndex)
                                .put("totalSlots", totalSlots)
                                .put("slotIntervalMs", slotIntervalMs)
                                .put("chirpDurationMs", tdmaChirpMs)
                                .put("fLowHz", fLow)
                                .put("fHighHz", fHigh)
                                .put("recordAfterGoMs", recordAfterGoMs)
                        )
                    }

                    val readyRes = readyDefs.awaitAll()
                    val readyPeers = mutableListOf<Triple<PeerTarget, Int, Int>>()
                    for ((p, slotIdx, msg) in readyRes) {
                        when {
                            msg == null -> tdmaUnsupportedIds.add(p.deviceId)
                            !msg.optBoolean("ok", false) -> {
                                tdmaSkipReason[p.deviceId] = msg.optString("reason", "Thiết bị không có micro")
                                tdmaHandledIds.add(p.deviceId)
                            }
                            else -> readyPeers.add(Triple(p, slotIdx, msg.optInt("sampleRate", 48000)))
                        }
                    }

                    if (readyPeers.size < 2) {
                        if (readyPeers.size == 1) {
                            sendRequest(
                                JSONObject()
                                    .put("type", "acoustic_ranging_tdma_go")
                                    .put("version", 1)
                                    .put("sessionId", sid)
                                    .put("activeSlots", JSONArray(listOf(0, 1)))
                            )
                        }
                        break
                    }

                    activePeers = readyPeers.map { it.first }
                    val activeSlots = listOf(0, 1) + readyPeers.map { it.second }

                    val resDefs = readyPeers.map { (p, slotIdx, peerSr) ->
                        async {
                            val msg = awaitResponse("$sid:${p.deviceId}", recordAfterGoMs + 2200L)
                            Triple(Triple(p, slotIdx, peerSr), msg, Unit)
                        }
                    }

                    val hostGoSample = totalSamples.get()
                    sendRequest(
                        JSONObject()
                            .put("type", "acoustic_ranging_tdma_go")
                            .put("version", 1)
                            .put("sessionId", sid)
                            .put("activeSlots", JSONArray(activeSlots))
                    )

                    delay(60)
                    val p0 = Thread({ runCatching { playStereoChannelChirp(upPlay, sr, 0) } }, "DUO-HostSlot0").apply { isDaemon = true; start() }
                    delay(slotIntervalMs.toLong())
                    val p1 = Thread({ runCatching { playStereoChannelChirp(downPlay, sr, 1) } }, "DUO-HostSlot1").apply { isDaemon = true; start() }

                    val neededEnd = hostGoSample + ((recordAfterGoMs.toLong() * sr) / 1000L).toInt()
                    val deadline = System.currentTimeMillis() + recordAfterGoMs + 900L
                    while (totalSamples.get() < neededEnd && System.currentTimeMillis() < deadline) {
                        delay(15)
                    }
                    runCatching { p0.join(300) }
                    runCatching { p1.join(300) }

                    val peerResList = resDefs.awaitAll()
                    val sliceStart = (hostGoSample - (sr * 4) / 100).coerceAtLeast(0)
                    val sliceEnd = minOf(totalSamples.get(), neededEnd + (sr * 10) / 100)
                    val hostSlice = sliceChunks(chunks, sliceStart, sliceEnd)
                    val hostGoOff = hostGoSample - sliceStart

                    val hostArrivals = HashMap<Int, ChirpArrivalResult>()
                    val peerEmitOffsetSec = HashMap<Int, Double>()
                    for ((meta, msg, _) in peerResList) {
                        if (msg == null || !msg.optBoolean("ok", false)) continue
                        val pGo = msg.optDouble("goSampleIdx", 0.0)
                        val pSr = msg.optInt("sampleRate", meta.third).coerceAtLeast(8000).toDouble()
                        val arrJson = msg.optJSONArray("arrivals") ?: continue
                        for (k in 0 until arrJson.length()) {
                            val o = arrJson.optJSONObject(k) ?: continue
                            if (o.optInt("slot") == meta.second && o.optDouble("snrDb", -120.0) >= AcousticRangingDsp.MIN_RANGING_SNR_DB) {
                                val si = o.optDouble("sampleIdx", 0.0)
                                if (si > pGo) peerEmitOffsetSec[meta.second] = (si - pGo) / pSr
                            }
                        }
                    }
                    for (slot in activeSlots) {
                        val ref = if (slot % 2 == 0) upRef else downRef
                        val base = hostGoOff + (((60L + slot.toLong() * slotIntervalMs.toLong()) * sr) / 1000L).toInt()
                        var s0 = (base + (sr * 40) / 1000).coerceIn(0, hostSlice.size)
                        var s1 = (base + (sr * 400) / 1000).coerceIn(s0, hostSlice.size)
                        val knownOff = peerEmitOffsetSec[slot]
                        if (slot >= 2 && knownOff != null && knownOff > 0.1) {
                            val center = hostGoOff + (knownOff * sr).toInt()
                            s0 = maxOf(s0, (center - (sr * 110) / 1000).coerceIn(0, hostSlice.size))
                            s1 = minOf(s1, (center + (sr * 140) / 1000).coerceIn(s0, hostSlice.size))
                        }
                        val ratio = if (slot == 0 || slot == 1) 0.30 else 0.08
                        hostArrivals[slot] = AcousticRangingDsp.findChirpArrivalSample(hostSlice, ref, sr, fLow, fHigh, s0, s1, ratio)
                    }

                    val hSlot0 = hostArrivals[0]
                    val hSlot1 = hostArrivals[1]
                    data class PeerTdmaRec(val deviceId: String, val sr: Int, val arrivals: Map<Int, Pair<Double, Double>>)
                    val validPeersMap = HashMap<Int, PeerTdmaRec>()

                    for ((meta, msg, _) in peerResList) {
                        val (peer, slotIdx, defaultSr) = meta
                        if (msg == null || !msg.optBoolean("ok", false)) continue
                        val arrJson = msg.optJSONArray("arrivals") ?: continue
                        val aMap = HashMap<Int, Pair<Double, Double>>()
                        for (k in 0 until arrJson.length()) {
                            val o = arrJson.optJSONObject(k) ?: continue
                            aMap[o.optInt("slot")] = o.optDouble("sampleIdx") to o.optDouble("snrDb", -120.0)
                        }
                        val peerSr = msg.optInt("sampleRate", defaultSr).coerceAtLeast(8000)
                        validPeersMap[slotIdx] = PeerTdmaRec(peer.deviceId, peerSr, aMap)
                        tdmaHandledIds.add(peer.deviceId)

                        val hPeer = hostArrivals[slotIdx]
                        val pSelf = aMap[slotIdx]
                        val pFromL = aMap[0]
                        val pFromR = aMap[1]
                        if (hSlot0 != null && hPeer != null && pSelf != null && pFromL != null) {
                            val outL = AcousticRangingDsp.computePingPongDistanceMeters(
                                deltaASamples = hPeer.sampleIdx - hSlot0.sampleIdx,
                                deltaBSamples = pSelf.first - pFromL.first,
                                sampleRate = sr,
                                snrHostPingDb = hSlot0.snrDb,
                                snrHostPongDb = hPeer.snrDb,
                                snrPeerPingDb = pFromL.second,
                                snrPeerPongDb = pSelf.second,
                                dSelfHostM = 0.08,
                                dSelfPeerM = 0.08,
                                peerSampleRate = peerSr
                            )
                            hostCollectedL[peer.deviceId]?.add(outL to "ultrasonic")
                        }
                        if (hSlot1 != null && hPeer != null && pSelf != null && pFromR != null) {
                            val outR = AcousticRangingDsp.computePingPongDistanceMeters(
                                deltaASamples = hPeer.sampleIdx - hSlot1.sampleIdx,
                                deltaBSamples = pSelf.first - pFromR.first,
                                sampleRate = sr,
                                snrHostPingDb = hSlot1.snrDb,
                                snrHostPongDb = hPeer.snrDb,
                                snrPeerPingDb = pFromR.second,
                                snrPeerPongDb = pSelf.second,
                                dSelfHostM = 0.08,
                                dSelfPeerM = 0.08,
                                peerSampleRate = peerSr
                            )
                            hostCollectedR[peer.deviceId]?.add(outR to "ultrasonic")
                        }
                    }

                    val respSlots = validPeersMap.keys.sorted()
                    for (ai in respSlots.indices) {
                        for (bi in ai + 1 until respSlots.size) {
                            val sA = respSlots[ai]; val sB = respSlots[bi]
                            val devA = validPeersMap[sA]!!; val devB = validPeersMap[sB]!!
                            val aSelf = devA.arrivals[sA]; val aFromB = devA.arrivals[sB]
                            val bSelf = devB.arrivals[sB]; val bFromA = devB.arrivals[sA]
                            if (aSelf == null || aFromB == null || bSelf == null || bFromA == null) continue
                            val outPair = AcousticRangingDsp.computePingPongDistanceMeters(
                                deltaASamples = aFromB.first - aSelf.first,
                                deltaBSamples = bSelf.first - bFromA.first,
                                sampleRate = devA.sr,
                                snrHostPingDb = aSelf.second,
                                snrHostPongDb = aFromB.second,
                                snrPeerPingDb = bFromA.second,
                                snrPeerPongDb = bSelf.second,
                                dSelfHostM = 0.08,
                                dSelfPeerM = 0.08,
                                peerSampleRate = devB.sr
                            )
                            val key = "${devA.deviceId}|${devB.deviceId}"
                            val bucket = pairwiseByKey.getOrPut(key) { Triple(devA.deviceId, devB.deviceId, mutableListOf()) }
                            bucket.third.add(outPair to "ultrasonic")
                        }
                    }

                    if (round == 2 && activePeers.size >= 2) {
                        val converged = activePeers.all { p ->
                            val ls = hostCollectedL[p.deviceId].orEmpty()
                            val rs = hostCollectedR[p.deviceId].orEmpty()
                            val lOk = ls.size >= 2 && ls[0].first.ok && ls[1].first.ok && abs(ls[0].first.distanceM - ls[1].first.distanceM) <= 0.06
                            val rOk = rs.size >= 2 && rs[0].first.ok && rs[1].first.ok && abs(rs[0].first.distanceM - rs[1].first.distanceM) <= 0.06
                            lOk && rOk
                        }
                        if (converged) break
                    }
                    if (round < maxTdmaRounds) delay(65)
                }

                for (p in peers) {
                    if (tdmaSkipReason.containsKey(p.deviceId)) {
                        results.add(
                            AcousticRangingDsp.AggregatedRangingResult(
                                ok = false,
                                deviceId = p.deviceId,
                                name = p.name,
                                distanceM = 0.0,
                                spreadCm = 0.0,
                                validRounds = 0,
                                bandUsed = "none",
                                minSnrDb = -120.0,
                                reason = tdmaSkipReason[p.deviceId]
                            )
                        )
                        continue
                    }
                    if (!tdmaHandledIds.contains(p.deviceId) || tdmaUnsupportedIds.contains(p.deviceId)) continue
                    val ls = hostCollectedL[p.deviceId].orEmpty()
                    val rs = hostCollectedR[p.deviceId].orEmpty()
                    val aggL = AcousticRangingDsp.aggregateRangingRounds(p.deviceId, p.name, ls)
                    val aggR = AcousticRangingDsp.aggregateRangingRounds(p.deviceId, p.name, rs)
                    val fallbackAll = AcousticRangingDsp.aggregateRangingRounds(p.deviceId, p.name, ls + rs)
                    val agg = AcousticRangingDsp.combineStereoChannelRangingResults(p.deviceId, p.name, aggL, aggR, fallbackAll)
                    if (agg.ok) {
                        results.add(agg)
                    } else {
                        tdmaHandledIds.remove(p.deviceId)
                    }
                }
            }

            // Sequential fallback for single-peer mode, legacy peers, or audible 7-11 kHz fallback
            for ((idx, peer) in peers.withIndex()) {
                if (tdmaHandledIds.contains(peer.deviceId)) continue
                var band = "ultrasonic"
                val collectedL = mutableListOf<Pair<PingPongDistanceResult, String>>()
                val collectedR = mutableListOf<Pair<PingPongDistanceResult, String>>()
                var skippedReason: String? = null

                suspend fun probeCh(ch: Int, activeBand: String, dest: MutableList<Pair<PingPongDistanceResult, String>>, first: Pair<PingPongDistanceResult, String>? = null): Boolean {
                    if (first != null) dest.add(first)
                    val chLabel = if (ch == 0) "L" else "R"
                    while (dest.size < 3) {
                        delay(55)
                        onProgress("Đo sóng âm (${if (activeBand == "ultrasonic") "15.5–20.5 kHz" else "7–11 kHz"}): ${peer.name} ($chLabel)...")
                        val (sk, rs, o) = runOneRound(peer, activeBand, dest.size + 1, ch)
                        if (sk) {
                            skippedReason = rs
                            return false
                        }
                        dest.add(o to activeBand)
                        if (dest.size == 2 && dest[0].first.ok && dest[1].first.ok &&
                            abs(dest[0].first.distanceM - dest[1].first.distanceM) <= 0.05
                        ) break
                    }
                    return true
                }

                onProgress("Đo khoảng cách sóng âm (15.5–20.5 kHz): ${peer.name} (${idx + 1}/${peers.size})...")
                val (skip1, reason1, out1) = runOneRound(peer, band, 1, 0)
                if (skip1) {
                    skippedReason = reason1
                } else if (!out1.ok && out1.minSnrDb < AcousticRangingDsp.MIN_RANGING_SNR_DB) {
                    band = "audible"
                    onProgress("${peer.name}: tự chuyển dải 7–11 kHz (${idx + 1}/${peers.size})...")
                    delay(80)
                    if (probeCh(0, "audible", collectedL)) probeCh(1, "audible", collectedR)
                } else {
                    if (probeCh(0, band, collectedL, out1 to band)) probeCh(1, band, collectedR)
                }

                if (skippedReason != null) {
                    results.add(
                        AcousticRangingDsp.AggregatedRangingResult(
                            ok = false,
                            deviceId = peer.deviceId,
                            name = peer.name,
                            distanceM = 0.0,
                            spreadCm = 0.0,
                            validRounds = 0,
                            bandUsed = "none",
                            minSnrDb = -120.0,
                            reason = skippedReason
                        )
                    )
                } else {
                    val aggL = AcousticRangingDsp.aggregateRangingRounds(peer.deviceId, peer.name, collectedL)
                    val aggR = AcousticRangingDsp.aggregateRangingRounds(peer.deviceId, peer.name, collectedR)
                    val fallbackAll = AcousticRangingDsp.aggregateRangingRounds(peer.deviceId, peer.name, collectedL + collectedR)
                    val agg = AcousticRangingDsp.combineStereoChannelRangingResults(peer.deviceId, peer.name, aggL, aggR, fallbackAll)
                    results.add(agg)
                    DuoLogger.info("audio", "Android Host acoustic ranging: ${peer.name} -> ok=${agg.ok} d=${agg.distanceM}m (±${agg.spreadCm}cm · ${agg.bandUsed})")
                }
                if (idx < peers.size - 1) delay(70)
            }

            // Aggregate pairwise distances & solve 2D coordinates + direction!
            val pairwiseEdges = mutableListOf<AcousticTrilateration.PairwiseEdge>()
            for ((_, bucket) in pairwiseByKey) {
                val (idA, idB, rList) = bucket
                val aggPair = AcousticRangingDsp.aggregateRangingRounds("$idA|$idB", "pair", rList)
                if (aggPair.ok && aggPair.distanceM >= 0.08) {
                    pairwiseEdges.add(
                        AcousticTrilateration.PairwiseEdge(
                            idA = idA,
                            idB = idB,
                            distanceM = aggPair.distanceM,
                            weight = if (aggPair.validRounds >= 2) 1.2 else 0.7
                        )
                    )
                }
            }

            val hostOrientation = if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT) {
                "portrait"
            } else {
                "landscape"
            }
            val peerMeta = peers.associateBy { it.deviceId }
            val layout2D = AcousticTrilateration.solveSpatialLayout2D(
                hostId = "local-android",
                peers = results.filter { it.ok && it.distanceM >= 0.1 }.map { r ->
                    val m = peerMeta[r.deviceId]
                    AcousticTrilateration.PeerGeometryInput(
                        deviceId = r.deviceId,
                        name = r.name,
                        distanceM = r.distanceM,
                        distLM = r.distLM,
                        distRM = r.distRM,
                        prevX = m?.prevX,
                        prevY = m?.prevY,
                        hasManualPrior = m?.hasManualPrior ?: false
                    )
                },
                pairwiseDistances = pairwiseEdges,
                hostOrientation = hostOrientation,
                defaultStereoBaselineM = 0.18
            )

            val posById = layout2D.positions.associateBy { it.deviceId }
            val enriched = results.map { r ->
                val pos = posById[r.deviceId]
                if (pos == null) r else r.copy(
                    xMeters = pos.xMeters,
                    yMeters = pos.yMeters,
                    azimuthDeg = pos.azimuthDeg,
                    speakerRole = pos.role,
                    directionMethod = pos.method
                )
            }
            DuoLogger.info(
                "audio",
                "Android Host 2D layout solved",
                "trilat=${layout2D.solvedByTrilateration} anchors=${layout2D.anchorCount} pairs=${layout2D.pairwiseCount} rms=${layout2D.rmsErrorCm}cm orient=$hostOrientation"
            )

            RunResult(ok = true, results = enriched, layout2D = layout2D)
        } finally {
            running.set(false)
            runCatching { recorder.stop() }
            runCatching { captureThread.join(400) }
            runCatching { recorder.release() }
        }
    }

    private fun sliceChunks(chunks: List<FloatArray>, startSample: Int, endSample: Int): FloatArray {
        val s0 = startSample.coerceAtLeast(0)
        val s1 = endSample.coerceAtLeast(s0)
        val out = FloatArray(s1 - s0)
        var cursor = 0
        var written = 0
        for (c in chunks) {
            val cEnd = cursor + c.size
            if (cEnd > s0 && cursor < s1) {
                val from = (s0 - cursor).coerceAtLeast(0)
                val to = (s1 - cursor).coerceAtMost(c.size)
                val len = to - from
                System.arraycopy(c, from, out, written, len)
                written += len
            }
            cursor = cEnd
            if (cursor >= s1) break
        }
        return out
    }

    private fun playStereoChannelChirp(samples: FloatArray, sr: Int, channel: Int) {
        val pcm = ShortArray(samples.size * 2)
        val chOffset = if (channel == 1) 1 else 0
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            pcm[i * 2 + chOffset] = v
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(maxOf(pcm.size * 2, 4096))
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.setVolume(1.0f)
            track.play()
            Thread.sleep(((samples.size * 1000L) / sr) + 60L)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }
}
