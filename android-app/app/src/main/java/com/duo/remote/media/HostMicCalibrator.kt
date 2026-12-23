package com.duo.remote.media

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.duo.remote.core.PtpClockEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToInt

data class AndroidCalSpeaker(
    val deviceId: String,
    val name: String,
    val isHost: Boolean,
    val distanceM: Double,
    val computed: ComputedSpeakerParams
)

data class AndroidCalResult(
    val ok: Boolean,
    val error: String? = null,
    val noiseFloorDb: Double = -120.0,
    val results: List<SpeakerCalibrationOutput> = emptyList()
)

/**
 * Single-session continuous raw AudioRecord calibrator for Android Host.
 * - Uses UNPROCESSED (fallback VOICE_RECOGNITION -> MIC) and disables AEC/NS/AGC when supported
 * - Anchors sample index once against SystemClock.elapsedRealtimeNanos() via PtpClockEngine
 * - Measures 1.0s ambient noise floor + 3x (or 1x verify) 1.2s log sine sweeps per speaker
 */
object HostMicCalibrator {

    @SuppressLint("MissingPermission")
    suspend fun run(
        context: Context,
        ptpClock: PtpClockEngine,
        speakers: List<AndroidCalSpeaker>,
        mode: String, // "calibrate" | "verify"
        stabilitySpreadThresholdMs: Double = MicCalibrationDsp.DEFAULT_STABILITY_SPREAD_MS,
        playHostSweep: (samples: FloatArray, sr: Int, scheduledStartHostUs: Long) -> Unit,
        sendClientSweep: (deviceId: String, testId: String, scheduledStartHostUs: Long, levelDb: Double, acousticDelayMs: Double, cleanMode: Boolean) -> Unit,
        onProgress: (String) -> Unit,
        pausePlayback: () -> Unit,
        restoreAfter: () -> Unit
    ): AndroidCalResult = withContext(Dispatchers.Default) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext AndroidCalResult(
                ok = false,
                error = "Chưa cấp quyền Micro (RECORD_AUDIO). Vui lòng cấp quyền trong Cài đặt."
            )
        }

        // Ensure system-wide hardware mic mute (e.g. Qualcomm HAL `mic_mute=true`) is cleared before recording
        runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
            if (am != null) {
                if (am.isMicrophoneMute) am.isMicrophoneMute = false
                am.setParameters("mic_mute=false")
            }
        }

        val sr = 48000
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(sr / 10 * 2)
        val sources = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) add(MediaRecorder.AudioSource.UNPROCESSED)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            add(MediaRecorder.AudioSource.MIC)
        }

        var recorder: AudioRecord? = null
        for (src in sources) {
            val candidate = runCatching {
                AudioRecord(src, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2)
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                // Probe up to 4 x 20ms (80ms) warmup so HAL DMA boot zeroes on UNPROCESSED never trigger false fallback to MIC
                val warmOk = runCatching {
                    candidate.startRecording()
                    val probe = ShortArray(960)
                    var anyNonZero = false
                    for (attempt in 0 until 4) {
                        val n = candidate.read(probe, 0, probe.size)
                        if (n <= 0) break
                        for (i in 0 until n) {
                            if (probe[i].toInt() != 0) {
                                anyNonZero = true
                                break
                            }
                        }
                        if (anyNonZero) break
                    }
                    if (!anyNonZero && src != MediaRecorder.AudioSource.MIC) {
                        candidate.stop()
                        candidate.release()
                        false
                    } else {
                        true
                    }
                }.getOrDefault(false)
                if (warmOk) {
                    recorder = candidate
                    break
                }
            } else {
                runCatching { candidate?.release() }
            }
        }
        val activeRec = recorder ?: return@withContext AndroidCalResult(
            ok = false,
            error = "Không thể khởi tạo Micro Android."
        )

        val sid = activeRec.audioSessionId
        runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(sid)?.enabled = false }
        runCatching { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(sid)?.enabled = false }
        runCatching { if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(sid)?.enabled = false }

        val recorded = ArrayList<Short>(sr * 20)
        val recording = java.util.concurrent.atomic.AtomicBoolean(true)
        var anchorHostUs = 0L

        val readThread = Thread {
            val buf = ShortArray(1024)
            while (recording.get()) {
                val read = activeRec.read(buf, 0, buf.size)
                if (read > 0) {
                    if (anchorHostUs == 0L) {
                        // Must use System.nanoTime() (CLOCK_MONOTONIC) — exact same clock base as ptpClock.hostNowUs()!
                        anchorHostUs = ptpClock.monoNsToHostUs(System.nanoTime())
                    }
                    synchronized(recorded) {
                        for (i in 0 until read) recorded.add(buf[i])
                    }
                }
            }
        }.apply { isDaemon = true }

        try {
            pausePlayback()
            if (activeRec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                activeRec.startRecording()
            }
            readThread.start()

            val t0 = System.currentTimeMillis()
            while (anchorHostUs == 0L && System.currentTimeMillis() - t0 < 1500L) {
                delay(25L)
            }
            if (anchorHostUs == 0L) {
                return@withContext AndroidCalResult(ok = false, error = "Micro không trả về mẫu âm thanh.")
            }

            onProgress("Đang đo ồn nền (1.0 s)... Giữ yên lặng!")
            delay((MicCalibrationDsp.DEFAULT_NOISE_DURATION_SEC * 1000).toLong())

            val noiseSnap = synchronized(recorded) {
                val count = recorded.size.coerceAtMost(sr)
                FloatArray(count) { recorded[it] / 32768f }
            }
            val noiseFloorDb = MicCalibrationDsp.computeFilteredRmsDb(noiseSnap, sr)
            if (noiseFloorDb > -25.0) {
                return@withContext AndroidCalResult(
                    ok = false,
                    error = "Phòng quá ồn (${String.format("%.1f", noiseFloorDb)} dBFS). Vui lòng giữ yên lặng rồi thử lại.",
                    noiseFloorDb = noiseFloorDb
                )
            }

            val repeatsPerSpeaker = if (mode == "verify") 1 else 3
            val refSweep = MicCalibrationDsp.generateLogSineSweep(sr)
            val testId = "cal-${System.currentTimeMillis()}"
            data class SchedEv(val deviceId: String, val tTriggerUs: Long, val delayMs: Double)
            val events = mutableListOf<SchedEv>()

            for (sp in speakers) {
                for (k in 0 until repeatsPerSpeaker) {
                    onProgress("${if (mode == "verify") "Đo xác nhận" else "Đo loa"} ${sp.name} (${k + 1}/$repeatsPerSpeaker)...")
                    val leadUs = if (sp.isHost) 200_000L else if (k == 0) 600_000L else 400_000L
                    val tTrigUs = ptpClock.hostNowUs() + leadUs
                    val appliedDelayMs = if (mode == "verify") sp.computed.totalDelayMs else sp.computed.acousticDelayMs
                    val extraDb = if (mode == "verify") sp.computed.finalGainDb else sp.computed.distanceGainDb
                    val sweep = MicCalibrationDsp.generateLogSineSweep(sr, extraGainDb = extraDb)
                    events.add(SchedEv(sp.deviceId, tTrigUs, appliedDelayMs))
                    val startUs = tTrigUs + (appliedDelayMs * 1000.0).toLong()
                    if (sp.isHost) {
                        playHostSweep(sweep, sr, startUs)
                    } else {
                        sendClientSweep(
                            sp.deviceId,
                            testId,
                            startUs,
                            MicCalibrationDsp.DEFAULT_SWEEP_LEVEL_DBFS + extraDb,
                            appliedDelayMs,
                            mode == "calibrate"
                        )
                    }
                    val waitMs = (leadUs / 1000L) + ceil(appliedDelayMs).toLong() +
                        (MicCalibrationDsp.DEFAULT_SWEEP_DURATION_SEC * 1000).toLong() +
                        MicCalibrationDsp.DEFAULT_INTER_SWEEP_GAP_MS
                    delay(waitMs)
                }
            }

            recording.set(false)
            readThread.join(1000L)
            val fullFloat = synchronized(recorded) {
                FloatArray(recorded.size) { recorded[it] / 32768f }
            }

            val inputs = speakers.map { sp ->
                val spEvents = events.filter { it.deviceId == sp.deviceId }
                val repeats = mutableListOf<SweepRepeatMeasurement>()
                for (ev in spEvents) {
                    val offSec = (ev.tTriggerUs - anchorHostUs) / 1_000_000.0
                    val sIdx = (offSec * sr).toInt().coerceAtLeast(0)
                    val len = (sr * (MicCalibrationDsp.DEFAULT_SWEEP_DURATION_SEC + 0.35)).roundToInt()
                    val eIdx = (sIdx + len).coerceAtMost(fullFloat.size)
                    if (eIdx <= sIdx + 256) continue
                    val seg = fullFloat.copyOfRange(sIdx, eIdx)
                    val searchStart = (sr * 0.012).toInt().coerceAtMost(seg.size - 1)
                    val searchEnd = (sr * 0.35).toInt().coerceAtMost(seg.size - 1)
                    val peak = MicCalibrationDsp.findFirstArrivalPeakSample(seg, refSweep, searchStart, searchEnd)
                    val tPeakMs = ((sIdx + peak.peakSampleIdx).toDouble() / sr) * 1000.0 + anchorHostUs / 1000.0
                    val rmsStart = peak.peakSampleIdx.coerceAtLeast(0)
                    val rmsEnd = (rmsStart + refSweep.size).coerceAtMost(seg.size)
                    val rmsDb = MicCalibrationDsp.computeFilteredRmsDb(seg.copyOfRange(rmsStart, rmsEnd), sr)
                    repeats.add(SweepRepeatMeasurement(ev.tTriggerUs / 1000.0, tPeakMs, rmsDb))
                }
                val analysis = if (mode == "verify" && repeats.size == 1) {
                    val snr = repeats[0].measuredRmsDb - noiseFloorDb
                    RepeatAnalysisResult(
                        stable = snr >= 10.0,
                        reason = if (snr >= 10.0) null else "SNR < 10 dB",
                        validCount = 1,
                        rejectedSnrCount = 0,
                        rejectedOutlierCount = 0,
                        medianTMicMs = repeats[0].tPeakMs - repeats[0].tTriggerMs,
                        medianRmsDb = repeats[0].measuredRmsDb,
                        spreadMs = 0.0,
                        rmsSpreadDb = 0.0,
                        snrDb = snr
                    )
                } else {
                    MicCalibrationDsp.analyzeSpeakerRepeats(repeats, noiseFloorDb, stabilitySpreadThresholdMs)
                }
                SpeakerCalibrationInput(sp.deviceId, sp.distanceM, analysis)
            }

            val results = MicCalibrationDsp.computeCalibrationOffsets(inputs)
            AndroidCalResult(ok = true, noiseFloorDb = (noiseFloorDb * 100.0).roundToInt() / 100.0, results = results)
        } catch (t: Throwable) {
            AndroidCalResult(ok = false, error = "Lỗi đo micro: ${t.message}")
        } finally {
            recording.set(false)
            runCatching { readThread.join(500L) }
            runCatching { activeRec.stop() }
            runCatching { activeRec.release() }
            restoreAfter()
        }
    }
}
