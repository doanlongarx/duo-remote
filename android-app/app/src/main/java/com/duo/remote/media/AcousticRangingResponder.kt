package com.duo.remote.media

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import androidx.core.content.ContextCompat
import com.duo.remote.core.DuoLogger
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Android Peer Responder for Two-Way Ping-Pong Acoustic / Near-Ultrasonic (18-20 kHz) Distance Ranging.
 *
 * Opens a single continuous 48 kHz raw microphone capture (`UNPROCESSED` -> `VOICE_RECOGNITION` -> `MIC`),
 * notifies Host that recording is live (`acoustic_ranging_ready`), captures Host's Ping Up-Chirp,
 * emits its own orthogonal Pong Down-Chirp after `pongDelayMs`, and computes exact sub-sample
 * `deltaBSamples = tBSelf - tBRx` so Host cancels 100% of Android + Windows audio buffer latencies!
 */
object AcousticRangingResponder {

    @Volatile
    private var lastSpeakerWakeMs: Long = 0L

    @SuppressLint("MissingPermission")
    fun handlePingPongRequest(
        context: Context,
        req: JSONObject,
        deviceId: String,
        sendControl: (JSONObject) -> Unit
    ) {
        val sessionId = req.optString("sessionId", "")
        val fLowHz = req.optDouble("fLowHz", AcousticRangingDsp.ULTRASONIC_F_LOW_HZ)
        val fHighHz = req.optDouble("fHighHz", AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ)
        val chirpMs = req.optInt("chirpDurationMs", AcousticRangingDsp.DEFAULT_CHIRP_DURATION_MS).coerceIn(30, 150)
        val pongDelayMs = req.optInt("pongDelayMs", 280).coerceIn(180, 1200)
        val recordMs = req.optInt("recordDurationMs", 800).coerceIn(620, 3000)
        val sr = 48000

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            sendControl(
                JSONObject()
                    .put("type", "acoustic_ranging_ready")
                    .put("sessionId", sessionId)
                    .put("deviceId", deviceId)
                    .put("ok", false)
                    .put("reason", "Thiết bị chưa cấp quyền Micro (RECORD_AUDIO)")
            )
            return
        }

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        // Fast hardware mic check: Android TV boxes (e.g. MiTV-AFKR0) have no built-in mic
        // and would otherwise hang inside AudioRecord.read() waiting for a voice remote button!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val inputs = audioManager?.getDevices(AudioManager.GET_DEVICES_INPUTS).orEmpty()
            val hasPhysicalMic = inputs.any { dev ->
                dev.type == AudioDeviceInfo.TYPE_BUILTIN_MIC ||
                    dev.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                    dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    dev.type == AudioDeviceInfo.TYPE_LINE_ANALOG
            }
            if (!hasPhysicalMic) {
                DuoLogger.info("audio", "Acoustic ranging skipped: no physical mic on this device (TV/Soundbar)")
                sendControl(
                    JSONObject()
                        .put("type", "acoustic_ranging_ready")
                        .put("sessionId", sessionId)
                        .put("deviceId", deviceId)
                        .put("ok", false)
                        .put("reason", "Không có Micro (TV/Bộ dàn — chạm số mét để nhập tay)")
                )
                return
            }
        }

        // Ensure system-wide hardware mic mute (e.g. Qualcomm HAL `mic_mute=true` left over from a
        // remote-control mute toggle) is cleared so AudioRecord does not return all-zero PCM!
        runCatching {
            if (audioManager != null) {
                if (audioManager.isMicrophoneMute) audioManager.isMicrophoneMute = false
                audioManager.setParameters("mic_mute=false")
            }
        }

        val minBuf = AudioRecord.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            sendControl(
                JSONObject()
                    .put("type", "acoustic_ranging_ready")
                    .put("sessionId", sessionId)
                    .put("deviceId", deviceId)
                    .put("ok", false)
                    .put("reason", "Thiết bị không có Micro 48 kHz")
            )
            return
        }

        // Wake up cold Android speaker amplifier BEFORE opening AudioRecord so zero stale DMA audio
        // or DAC click ever enters recorded[]! Skipped on subsequent rounds (< 4s -> 0 ms overhead).
        val wakeCheckMs = android.os.SystemClock.elapsedRealtime()
        if (wakeCheckMs - lastSpeakerWakeMs > 4000L) {
            runCatching { playChirpMono(FloatArray((sr * 15) / 1000) { 0.0002f }, sr) }
            lastSpeakerWakeMs = android.os.SystemClock.elapsedRealtime()
        }

        val sources = mutableListOf<Int>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            sources.add(MediaRecorder.AudioSource.UNPROCESSED)
        }
        sources.add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
        sources.add(MediaRecorder.AudioSource.CAMCORDER)
        sources.add(MediaRecorder.AudioSource.MIC)

        var recorder: AudioRecord? = null
        var usedSource = -1
        var gotAllZeroEverySource = false
        for (src in sources) {
            val cand = runCatching {
                AudioRecord(
                    src,
                    sr,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuf * 4, sr / 2)
                )
            }.getOrNull()
            if (cand != null && cand.state == AudioRecord.STATE_INITIALIZED) {
                // Disable AEC/NS/AGC on this session so hardware DSP never introduces variable delay
                val sid = cand.audioSessionId
                runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sid)?.enabled = false }
                runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sid)?.enabled = false }
                runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sid)?.enabled = false }

                // Read up to 11 x 20ms (220 ms) warmup chunks so slow Qualcomm/Huawei 4-mic HALs
                // never get falsely rejected during DMA startup!
                var probeOutcome = 0 // 0=timeout/err, 1=allZero, 2=liveAudio
                val warmOk = runCatching {
                    cand.startRecording()
                    val warm = ShortArray(960)
                    val probeThread = Thread({
                        var anyNonZero = false
                        var totalRead = 0
                        for (attempt in 0 until 11) {
                            val n = runCatching { cand.read(warm, 0, warm.size) }.getOrDefault(-1)
                            if (n <= 0) break
                            totalRead += n
                            for (i in 0 until n) {
                                if (warm[i].toInt() != 0) {
                                    anyNonZero = true
                                    break
                                }
                            }
                            if (anyNonZero) break
                        }
                        probeOutcome = when {
                            anyNonZero -> 2
                            totalRead > 0 -> 1
                            else -> 0
                        }
                    }, "DUO-MicProbe").apply {
                        isDaemon = true
                        start()
                    }
                    probeThread.join(900L)
                    if (probeThread.isAlive || probeOutcome != 2) {
                        if (probeOutcome == 1) gotAllZeroEverySource = true
                        runCatching { cand.stop() }
                        runCatching { cand.release() }
                        false
                    } else {
                        true
                    }
                }.getOrDefault(false)
                if (warmOk) {
                    recorder = cand
                    usedSource = src
                    break
                }
            } else {
                runCatching { cand?.release() }
            }
        }

        if (recorder == null) {
            val msg = if (gotAllZeroEverySource) {
                "Micro đang bị Android tắt tiếng (DUO đang chạy nền — hãy mở DUO trên màn hình máy này rồi đo lại)"
            } else {
                "Không thể khởi tạo Micro trên thiết bị này"
            }
            sendControl(
                JSONObject()
                    .put("type", "acoustic_ranging_ready")
                    .put("sessionId", sessionId)
                    .put("deviceId", deviceId)
                    .put("ok", false)
                    .put("reason", msg)
            )
            return
        }

        val totalTargetSamples = (sr * recordMs) / 1000
        val recorded = FloatArray(totalTargetSamples)
        var written = 0

        try {
            if (recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                recorder.startRecording()
            }

            sendControl(
                JSONObject()
                    .put("type", "acoustic_ranging_ready")
                    .put("sessionId", sessionId)
                    .put("deviceId", deviceId)
                    .put("ok", true)
                    .put("sampleRate", sr)
            )

            // Spawn clean Pong Down-Chirp playback thread scheduled at exact pongDelayMs
            val chirpSec = chirpMs / 1000.0
            val pongChirp = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fHighHz, fLowHz, 0.90f)
            val pongThread = Thread({
                runCatching {
                    Thread.sleep(pongDelayMs.toLong())
                    playChirpMono(pongChirp, sr)
                    lastSpeakerWakeMs = android.os.SystemClock.elapsedRealtime()
                }
            }, "DUO-RangingPong").apply {
                isDaemon = true
                start()
            }

            val readChunk = ShortArray(1920)
            while (written < totalTargetSamples) {
                val want = minOf(readChunk.size, totalTargetSamples - written)
                val n = recorder.read(readChunk, 0, want)
                if (n <= 0) break
                for (i in 0 until n) {
                    recorded[written + i] = readChunk[i] / 32768f
                }
                written += n
            }

            runCatching { pongThread.join(600) }
        } catch (t: Throwable) {
            DuoLogger.warn("audio", "Acoustic ranging responder error: ${t.message}")
            sendControl(
                JSONObject()
                    .put("type", "acoustic_ranging_pingpong_res")
                    .put("sessionId", sessionId)
                    .put("deviceId", deviceId)
                    .put("ok", false)
                    .put("reason", t.message ?: "Lỗi ghi âm đo khoảng cách")
            )
            return
        } finally {
            runCatching { recorder.stop() }
            runCatching { recorder.release() }
        }

        val actualRec = if (written < recorded.size) recorded.copyOf(written) else recorded
        val chirpSec = chirpMs / 1000.0
        val pingRef = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fLowHz, fHighHz, 0.85f)
        val pongRef = AcousticRangingDsp.generateLinearChirp(sr, chirpSec, fHighHz, fLowHz, 0.85f)

        // Pong playback is triggered AFTER pongDelayMs + AudioTrack output latency (> 30 ms),
        // so tBSelf can NEVER physically occur before pongDelayMs + 25 ms! Starting search there
        // completely prevents false locks onto Host Ping's room reverb tail!
        val pongArrival = AcousticRangingDsp.findChirpArrivalSample(
            recording = actualRec,
            chirpRef = pongRef,
            sampleRate = sr,
            fLowHz = fLowHz,
            fHighHz = fHighHz,
            searchStart = ((pongDelayMs + 25) * sr) / 1000,
            firstPeakRatio = 0.30
        )
        val pingSearchEnd = if (pongArrival.snrDb >= AcousticRangingDsp.MIN_RANGING_SNR_DB && pongArrival.sampleIdx > sr * 0.1) {
            (pongArrival.sampleIdx - sr * 0.04).toInt().coerceIn(pingRef.size + 1, actualRec.size)
        } else {
            actualRec.size
        }
        val pingArrival = AcousticRangingDsp.findChirpArrivalSample(
            recording = actualRec,
            chirpRef = pingRef,
            sampleRate = sr,
            fLowHz = fLowHz,
            fHighHz = fHighHz,
            searchStart = 0,
            searchEnd = pingSearchEnd,
            firstPeakRatio = 0.08
        )

        val deltaBSamples = pongArrival.sampleIdx - pingArrival.sampleIdx
        DuoLogger.info(
            "audio",
            "Acoustic ranging responder done ($sessionId)",
            "src=$usedSource band=${fLowHz.toInt()}-${fHighHz.toInt()}Hz tBRx=${String.format("%.1f", pingArrival.sampleIdx)} (SNR ${String.format("%.1f", pingArrival.snrDb)}dB) tBSelf=${String.format("%.1f", pongArrival.sampleIdx)} (SNR ${String.format("%.1f", pongArrival.snrDb)}dB) deltaB=${String.format("%.1f", deltaBSamples)}"
        )

        sendControl(
            JSONObject()
                .put("type", "acoustic_ranging_pingpong_res")
                .put("sessionId", sessionId)
                .put("deviceId", deviceId)
                .put("ok", true)
                .put("sampleRate", sr)
                .put("tBRxSamples", pingArrival.sampleIdx)
                .put("tBSelfSamples", pongArrival.sampleIdx)
                .put("deltaBSamples", deltaBSamples)
                .put("snrPingDb", pingArrival.snrDb)
                .put("snrPongDb", pongArrival.snrDb)
        )
    }

    private fun playChirpMono(samples: FloatArray, sr: Int) {
        val pcm = ShortArray(samples.size) { i ->
            (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        }
        val bytesLen = pcm.size * 2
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
            .setBufferSizeInBytes(maxOf(bytesLen, 4096))
            .build()
        try {
            track.write(pcm, 0, pcm.size)
            track.setVolume(1.0f)
            track.play()
            Thread.sleep(((samples.size * 1000L) / sr) + 90L)
        } finally {
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }
}
