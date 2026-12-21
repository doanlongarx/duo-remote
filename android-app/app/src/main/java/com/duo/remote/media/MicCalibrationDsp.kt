package com.duo.remote.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SweepRepeatMeasurement(
    val tTriggerMs: Double,
    val tPeakMs: Double,
    val measuredRmsDb: Double
)

data class RepeatAnalysisResult(
    val stable: Boolean,
    val reason: String? = null,
    val validCount: Int,
    val rejectedSnrCount: Int,
    val rejectedOutlierCount: Int,
    val medianTMicMs: Double,
    val medianRmsDb: Double,
    val spreadMs: Double,
    val rmsSpreadDb: Double,
    val snrDb: Double
)

data class SpeakerCalibrationInput(
    val deviceId: String,
    val distanceM: Double,
    val analysis: RepeatAnalysisResult
)

data class SpeakerCalibrationOutput(
    val deviceId: String,
    val stable: Boolean,
    val measuredRmsDb: Double,
    val snrDb: Double,
    val spreadMs: Double,
    val residualMs: Double,
    val micGainOffsetDb: Double,
    val micDelayOffsetMs: Double,
    val appliedMicDelayOffsetMs: Double,
    val delayWarning: Boolean,
    val reason: String? = null
)

/**
 * Pure Kotlin DSP for Host Microphone Auto-Calibration (mirrors micCalibrationDsp.ts identically).
 * Zero Android framework imports so JUnit runs directly on JVM.
 */
object MicCalibrationDsp {
    const val DEFAULT_SWEEP_DURATION_SEC = 1.2
    const val DEFAULT_SWEEP_F_START_HZ = 200.0
    const val DEFAULT_SWEEP_F_END_HZ = 8000.0
    const val DEFAULT_SWEEP_LEVEL_DBFS = -20.0
    const val DEFAULT_NOISE_DURATION_SEC = 1.0
    const val DEFAULT_INTER_SWEEP_GAP_MS = 400L
    const val DEFAULT_STABILITY_SPREAD_MS = 5.0
    const val MIN_SNR_DB = 10.0
    const val MAX_RMS_SPREAD_DB = 3.0
    const val MAX_GAIN_OFFSET_DB = 6.0
    const val MAX_SAFE_RESIDUAL_MS = 250.0

    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) * 0.5
    }

    fun generateLogSineSweep(
        sampleRate: Int,
        durationSec: Double = DEFAULT_SWEEP_DURATION_SEC,
        fStartHz: Double = DEFAULT_SWEEP_F_START_HZ,
        fEndHz: Double = DEFAULT_SWEEP_F_END_HZ,
        rmsDbfs: Double = DEFAULT_SWEEP_LEVEL_DBFS,
        extraGainDb: Double = 0.0
    ): FloatArray {
        val n = max(1, (sampleRate * durationSec).roundToInt())
        val out = FloatArray(n)
        val k = ln(fEndHz / max(1.0, fStartHz))
        val w1 = 2.0 * PI * fStartHz * durationSec
        val fadeSamples = min(n / 4, max(1, (sampleRate * 0.025).roundToInt()))

        var sumSq = 0.0
        for (i in 0 until n) {
            val tNorm = i.toDouble() / max(1, n - 1).toDouble()
            val phase = (w1 / k) * (exp(k * tNorm) - 1.0)
            var s = sin(phase)
            if (i < fadeSamples) {
                s *= 0.5 * (1.0 - cos((PI * i) / fadeSamples))
            } else if (i >= n - fadeSamples) {
                val r = n - 1 - i
                s *= 0.5 * (1.0 - cos((PI * r) / fadeSamples))
            }
            out[i] = s.toFloat()
            sumSq += s * s
        }

        val currentRms = sqrt(sumSq / n)
        val targetRms = 10.0.pow((rmsDbfs + extraGainDb) / 20.0)
        val scale = if (currentRms > 1e-12) (targetRms / currentRms).toFloat() else 0f
        for (i in 0 until n) out[i] *= scale
        return out
    }

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double)

    private fun makeHp(freqHz: Double, sr: Int): Biquad {
        val w0 = (2.0 * PI * freqHz) / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * sqrt(0.5))
        val a0 = 1.0 + alpha
        return Biquad(
            b0 = ((1.0 + cosW0) * 0.5) / a0,
            b1 = -(1.0 + cosW0) / a0,
            b2 = ((1.0 + cosW0) * 0.5) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha) / a0
        )
    }

    private fun makeLp(freqHz: Double, sr: Int): Biquad {
        val w0 = (2.0 * PI * freqHz) / sr
        val cosW0 = cos(w0)
        val alpha = sin(w0) / (2.0 * sqrt(0.5))
        val a0 = 1.0 + alpha
        return Biquad(
            b0 = ((1.0 - cosW0) * 0.5) / a0,
            b1 = (1.0 - cosW0) / a0,
            b2 = ((1.0 - cosW0) * 0.5) / a0,
            a1 = (-2.0 * cosW0) / a0,
            a2 = (1.0 - alpha) / a0
        )
    }

    private fun applyBiquad(input: FloatArray, c: Biquad): FloatArray {
        val out = FloatArray(input.size)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in input.indices) {
            val x0 = input[i].toDouble()
            val y0 = c.b0 * x0 + c.b1 * x1 + c.b2 * x2 - c.a1 * y1 - c.a2 * y2
            out[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
        return out
    }

    fun bandpassFilter200To4000(samples: FloatArray, sampleRate: Int): FloatArray {
        if (samples.isEmpty()) return FloatArray(0)
        val nyq = sampleRate * 0.5
        val hp = makeHp(min(200.0, nyq * 0.8), sampleRate)
        val lp = makeLp(min(4000.0, nyq * 0.9), sampleRate)
        return applyBiquad(applyBiquad(samples, hp), lp)
    }

    fun computeFilteredRmsDb(samples: FloatArray, sampleRate: Int): Double {
        if (samples.isEmpty()) return -120.0
        val filtered = bandpassFilter200To4000(samples, sampleRate)
        var sumSq = 0.0
        for (v in filtered) sumSq += v.toDouble() * v.toDouble()
        val rms = sqrt(sumSq / filtered.size)
        return 20.0 * log10(max(rms, 1e-12))
    }

    private fun nextPow2(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    private fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val ang = (sign * 2.0 * PI) / len
            val wRe = cos(ang)
            val wIm = sin(ang)
            val half = len shr 1
            var i = 0
            while (i < n) {
                var uRe = 1.0
                var uIm = 0.0
                for (k in 0 until half) {
                    val a = i + k
                    val b = a + half
                    val tRe = re[b] * uRe - im[b] * uIm
                    val tIm = re[b] * uIm + im[b] * uRe
                    re[b] = re[a] - tRe
                    im[b] = im[a] - tIm
                    re[a] += tRe
                    im[a] += tIm
                    val nRe = uRe * wRe - uIm * wIm
                    uIm = uRe * wIm + uIm * wRe
                    uRe = nRe
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }

    data class PeakResult(val peakSampleIdx: Int, val peakCorr: Double, val globalMaxCorr: Double)

    fun findFirstArrivalPeakSample(
        recordedSegment: FloatArray,
        referenceSweep: FloatArray,
        searchStartIdx: Int = 0,
        searchEndIdx: Int = recordedSegment.size - 1,
        firstPeakRatio: Double = 0.62
    ): PeakResult {
        val nRec = recordedSegment.size
        val nRef = referenceSweep.size
        if (nRec == 0 || nRef == 0) return PeakResult(0, 0.0, 0.0)
        val size = nextPow2(nRec + nRef - 1)
        val reA = DoubleArray(size)
        val imA = DoubleArray(size)
        val reB = DoubleArray(size)
        val imB = DoubleArray(size)
        for (i in 0 until nRec) reA[i] = recordedSegment[i].toDouble()
        for (i in 0 until nRef) reB[i] = referenceSweep[i].toDouble()

        fft(reA, imA, false)
        fft(reB, imB, false)
        for (i in 0 until size) {
            val aR = reA[i]; val aI = imA[i]
            val bR = reB[i]; val bI = -imB[i]
            reA[i] = aR * bR - aI * bI
            imA[i] = aR * bI + aI * bR
        }
        fft(reA, imA, true)

        val start = searchStartIdx.coerceIn(0, nRec - 1)
        val end = searchEndIdx.coerceIn(start, nRec - 1)
        var globalMax = 0.0
        var globalIdx = start
        for (i in start..end) {
            val mag = abs(reA[i])
            if (mag > globalMax) {
                globalMax = mag
                globalIdx = i
            }
        }
        if (globalMax <= 1e-12) return PeakResult(start, 0.0, 0.0)

        val threshold = globalMax * firstPeakRatio.coerceIn(0.2, 0.95)
        for (i in start..end) {
            val mag = abs(reA[i])
            if (mag >= threshold) {
                val refineEnd = min(end, i + 64)
                var bestIdx = i
                var bestMag = mag
                for (j in i + 1..refineEnd) {
                    val mj = abs(reA[j])
                    if (mj > bestMag) {
                        bestMag = mj
                        bestIdx = j
                    }
                }
                return PeakResult(bestIdx, bestMag, globalMax)
            }
        }
        return PeakResult(globalIdx, globalMax, globalMax)
    }

    fun analyzeSpeakerRepeats(
        repeats: List<SweepRepeatMeasurement>,
        noiseFloorDb: Double,
        stabilitySpreadThresholdMs: Double = DEFAULT_STABILITY_SPREAD_MS
    ): RepeatAnalysisResult {
        data class ValidItem(val tMicMs: Double, val rmsDb: Double, val snrDb: Double)
        val snrValid = mutableListOf<ValidItem>()
        var rejectedSnr = 0
        for (r in repeats) {
            val snr = r.measuredRmsDb - noiseFloorDb
            if (!snr.isFinite() || snr < MIN_SNR_DB) {
                rejectedSnr++
                continue
            }
            snrValid.add(ValidItem(r.tPeakMs - r.tTriggerMs, r.measuredRmsDb, snr))
        }

        if (snrValid.size < 2) {
            return RepeatAnalysisResult(
                stable = false,
                reason = "SNR < 10 dB hoặc không đủ mẫu hợp lệ",
                validCount = snrValid.size,
                rejectedSnrCount = rejectedSnr,
                rejectedOutlierCount = 0,
                medianTMicMs = snrValid.firstOrNull()?.tMicMs ?: 0.0,
                medianRmsDb = snrValid.firstOrNull()?.rmsDb ?: -120.0,
                spreadMs = 0.0,
                rmsSpreadDb = 0.0,
                snrDb = snrValid.firstOrNull()?.snrDb ?: 0.0
            )
        }

        val prelimMedian = median(snrValid.map { it.tMicMs })
        val inliers = snrValid.filter { abs(it.tMicMs - prelimMedian) <= stabilitySpreadThresholdMs }
        val rejectedOutliers = snrValid.size - inliers.size

        if (inliers.size < 2) {
            return RepeatAnalysisResult(
                stable = false,
                reason = "Đo không ổn định (còn < 2 mẫu sau lọc outlier)",
                validCount = inliers.size,
                rejectedSnrCount = rejectedSnr,
                rejectedOutlierCount = rejectedOutliers,
                medianTMicMs = prelimMedian,
                medianRmsDb = median(snrValid.map { it.rmsDb }),
                spreadMs = snrValid.maxOf { it.tMicMs } - snrValid.minOf { it.tMicMs },
                rmsSpreadDb = snrValid.maxOf { it.rmsDb } - snrValid.minOf { it.rmsDb },
                snrDb = median(snrValid.map { it.snrDb })
            )
        }

        val times = inliers.map { it.tMicMs }
        val rmsVals = inliers.map { it.rmsDb }
        val spreadMs = times.max() - times.min()
        val rmsSpreadDb = rmsVals.max() - rmsVals.min()
        val medTime = median(times)
        val medRms = median(rmsVals)
        val medSnr = median(inliers.map { it.snrDb })

        if (spreadMs > stabilitySpreadThresholdMs) {
            return RepeatAnalysisResult(
                stable = false,
                reason = "Đo không ổn định (độ lệch trễ ${String.format("%.2f", spreadMs)} ms > $stabilitySpreadThresholdMs ms)",
                validCount = inliers.size,
                rejectedSnrCount = rejectedSnr,
                rejectedOutlierCount = rejectedOutliers,
                medianTMicMs = medTime,
                medianRmsDb = medRms,
                spreadMs = spreadMs,
                rmsSpreadDb = rmsSpreadDb,
                snrDb = medSnr
            )
        }

        if (rmsSpreadDb > MAX_RMS_SPREAD_DB) {
            return RepeatAnalysisResult(
                stable = false,
                reason = "Đo không ổn định (độ lệch RMS ${String.format("%.2f", rmsSpreadDb)} dB > $MAX_RMS_SPREAD_DB dB)",
                validCount = inliers.size,
                rejectedSnrCount = rejectedSnr,
                rejectedOutlierCount = rejectedOutliers,
                medianTMicMs = medTime,
                medianRmsDb = medRms,
                spreadMs = spreadMs,
                rmsSpreadDb = rmsSpreadDb,
                snrDb = medSnr
            )
        }

        return RepeatAnalysisResult(
            stable = true,
            validCount = inliers.size,
            rejectedSnrCount = rejectedSnr,
            rejectedOutlierCount = rejectedOutliers,
            medianTMicMs = (medTime * 1000.0).roundToInt() / 1000.0,
            medianRmsDb = (medRms * 100.0).roundToInt() / 100.0,
            spreadMs = (spreadMs * 1000.0).roundToInt() / 1000.0,
            rmsSpreadDb = (rmsSpreadDb * 100.0).roundToInt() / 100.0,
            snrDb = (medSnr * 100.0).roundToInt() / 100.0
        )
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    fun computeCalibrationOffsets(
        speakers: List<SpeakerCalibrationInput>,
        refDeviceId: String? = null
    ): List<SpeakerCalibrationOutput> {
        val stableList = speakers.filter { it.analysis.stable }
        if (stableList.isEmpty()) {
            return speakers.map {
                SpeakerCalibrationOutput(
                    deviceId = it.deviceId,
                    stable = false,
                    measuredRmsDb = it.analysis.medianRmsDb,
                    snrDb = it.analysis.snrDb,
                    spreadMs = it.analysis.spreadMs,
                    residualMs = 0.0,
                    micGainOffsetDb = 0.0,
                    micDelayOffsetMs = 0.0,
                    appliedMicDelayOffsetMs = 0.0,
                    delayWarning = false,
                    reason = it.analysis.reason ?: "Đo không ổn định"
                )
            }
        }

        val targetRmsDb = median(stableList.map { it.analysis.medianRmsDb })
        val chosenRef = (refDeviceId?.let { id -> stableList.firstOrNull { it.deviceId == id } })
            ?: stableList.minBy { it.distanceM }
        val refTMicMs = chosenRef.analysis.medianTMicMs

        return speakers.map { s ->
            if (!s.analysis.stable) {
                SpeakerCalibrationOutput(
                    deviceId = s.deviceId,
                    stable = false,
                    measuredRmsDb = s.analysis.medianRmsDb,
                    snrDb = s.analysis.snrDb,
                    spreadMs = s.analysis.spreadMs,
                    residualMs = 0.0,
                    micGainOffsetDb = 0.0,
                    micDelayOffsetMs = 0.0,
                    appliedMicDelayOffsetMs = 0.0,
                    delayWarning = false,
                    reason = s.analysis.reason ?: "Đo không ổn định"
                )
            } else {
                val gainOffset = (targetRmsDb - s.analysis.medianRmsDb).coerceIn(-MAX_GAIN_OFFSET_DB, MAX_GAIN_OFFSET_DB)
                val residualMs = s.analysis.medianTMicMs - refTMicMs
                val rawDelayOffsetMs = -residualMs
                val delayWarning = abs(residualMs) > MAX_SAFE_RESIDUAL_MS
                val appliedDelay = if (delayWarning) 0.0 else rawDelayOffsetMs
                SpeakerCalibrationOutput(
                    deviceId = s.deviceId,
                    stable = true,
                    measuredRmsDb = round2(s.analysis.medianRmsDb),
                    snrDb = round2(s.analysis.snrDb),
                    spreadMs = round2(s.analysis.spreadMs),
                    residualMs = round2(residualMs),
                    micGainOffsetDb = round2(gainOffset),
                    micDelayOffsetMs = round2(rawDelayOffsetMs),
                    appliedMicDelayOffsetMs = round2(appliedDelay),
                    delayWarning = delayWarning,
                    reason = if (delayWarning) "|residualMs| = ${String.format("%.2f", abs(residualMs))} ms > $MAX_SAFE_RESIDUAL_MS ms (không áp dụng delay)" else null
                )
            }
        }
    }
}
