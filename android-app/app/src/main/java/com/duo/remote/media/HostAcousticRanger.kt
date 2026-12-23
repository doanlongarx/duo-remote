package com.duo.remote.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.duo.remote.core.DuoLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Android Host Two-Way Ping-Pong Acoustic / Near-Ultrasonic (18-20 kHz, auto-fallback 7-11 kHz)
 * Distance Ranger. Mirrors `windows-app/src/audio/hostAcousticRanger.ts` so Android Host achieves
 * identical ~1-5 cm two-way buffer-latency-canceling distance ranging!
 */
object HostAcousticRanger {

    data class PeerTarget(val deviceId: String, val name: String)

    data class RunResult(
        val ok: Boolean,
        val error: String? = null,
        val results: List<AcousticRangingDsp.AggregatedRangingResult> = emptyList()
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

            suspend fun runOneRound(peer: PeerTarget, band: String, roundNum: Int): Triple<Boolean, String?, PingPongDistanceResult> {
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
                playMonoChirp(pingPlay, sr)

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

            for ((idx, peer) in peers.withIndex()) {
                var band = "ultrasonic"
                val collected = mutableListOf<Pair<PingPongDistanceResult, String>>()
                var skippedReason: String? = null

                onProgress("Đo khoảng cách sóng âm (16.5–20 kHz): ${peer.name} (${idx + 1}/${peers.size})...")
                val (skip1, reason1, out1) = runOneRound(peer, band, 1)
                if (skip1) {
                    skippedReason = reason1
                } else if (!out1.ok && out1.minSnrDb < AcousticRangingDsp.MIN_RANGING_SNR_DB) {
                    band = "audible"
                    onProgress("${peer.name}: tự chuyển dải 7–11 kHz (${idx + 1}/${peers.size})...")
                    delay(80)
                    for (r in 1..targetRounds) {
                        val (sk, rs, o) = runOneRound(peer, "audible", r)
                        if (sk) {
                            skippedReason = rs
                            break
                        }
                        collected.add(o to "audible")
                        if (collected.size == 2 && collected[0].first.ok && collected[1].first.ok &&
                            kotlin.math.abs(collected[0].first.distanceM - collected[1].first.distanceM) <= 0.05
                        ) {
                            break
                        }
                        if (r < targetRounds) delay(55)
                    }
                } else {
                    collected.add(out1 to band)
                    for (r in 2..targetRounds) {
                        delay(55)
                        onProgress("Đo sóng âm (16.5–20 kHz): ${peer.name} · lượt $r/$targetRounds...")
                        val (sk, rs, o) = runOneRound(peer, band, r)
                        if (sk) {
                            skippedReason = rs
                            break
                        }
                        collected.add(o to band)
                        if (collected.size == 2 && collected[0].first.ok && collected[1].first.ok &&
                            kotlin.math.abs(collected[0].first.distanceM - collected[1].first.distanceM) <= 0.05
                        ) {
                            break
                        }
                    }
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
                    val agg = AcousticRangingDsp.aggregateRangingRounds(peer.deviceId, peer.name, collected)
                    results.add(agg)
                    DuoLogger.info("audio", "Android Host acoustic ranging: ${peer.name} -> ok=${agg.ok} d=${agg.distanceM}m (±${agg.spreadCm}cm · ${agg.bandUsed})")
                }
                if (idx < peers.size - 1) delay(70)
            }
            RunResult(ok = true, results = results)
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

    private fun playMonoChirp(samples: FloatArray, sr: Int) {
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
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
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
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
