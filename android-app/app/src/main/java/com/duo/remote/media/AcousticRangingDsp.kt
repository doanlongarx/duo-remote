package com.duo.remote.media

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class ChirpArrivalResult(
    val sampleIdx: Double,
    val snrDb: Double,
    val peakEnv: Double
)

data class PingPongDistanceResult(
    val ok: Boolean,
    val distanceM: Double,
    val roundTripSamples: Double,
    val minSnrDb: Double,
    val reason: String? = null
)

/**
 * Pure-Kotlin Two-Way Ping-Pong Acoustic / Near-Ultrasonic (18-20 kHz) Distance Ranging DSP.
 * Mirrors windows-app/src/audio/acousticRangingDsp.ts identically.
 */
object AcousticRangingDsp {
    const val SPEED_OF_SOUND_M_S = 343.0
    const val ULTRASONIC_F_LOW_HZ = 15500.0
    const val ULTRASONIC_F_HIGH_HZ = 20500.0
    const val AUDIBLE_FALLBACK_F_LOW_HZ = 7000.0
    const val AUDIBLE_FALLBACK_F_HIGH_HZ = 11000.0
    const val DEFAULT_CHIRP_DURATION_MS = 55
    const val DEFAULT_SELF_OFFSET_M = 0.08
    const val MIN_RANGING_SNR_DB = 8.5

    private fun nextPow2(n: Int): Int {
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    private fun fftRadix2(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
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
            val half = len shr 1
            val ang = (sign * 2.0 * PI) / len
            val wRe = cos(ang)
            val wIm = sin(ang)
            var i = 0
            while (i < n) {
                var curRe = 1.0
                var curIm = 0.0
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * curRe - im[i + k + half] * curIm
                    val vIm = re[i + k + half] * curIm + im[i + k + half] * curRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = nextRe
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

    fun generateLinearChirp(
        sampleRate: Int,
        durationSec: Double,
        fStartHz: Double,
        fEndHz: Double,
        amplitude: Float = 0.85f
    ): FloatArray {
        val n = max(64, (sampleRate * durationSec).toInt())
        val out = FloatArray(n)
        val k = (fEndHz - fStartHz) / max(1e-6, durationSec)
        val denom = max(1, n - 1).toDouble()
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRate.toDouble()
            val phase = 2.0 * PI * (fStartHz * t + 0.5 * k * t * t)
            val hann = 0.5 * (1.0 - cos((2.0 * PI * i) / denom))
            out[i] = (sin(phase) * hann * amplitude).toFloat()
        }
        return out
    }

    fun bandpassFilterZeroPhase(
        signal: FloatArray,
        sampleRate: Int,
        fLowHz: Double,
        fHighHz: Double
    ): FloatArray {
        val n = signal.size
        if (n < 8) return signal.copyOf()
        val nyq = sampleRate * 0.49
        val lo = max(200.0, min(fLowHz, nyq - 200.0))
        val hi = max(lo + 200.0, min(fHighHz, nyq))
        val f0 = sqrt(lo * hi)
        val bw = max(300.0, hi - lo)
        val w0 = (2.0 * PI * f0) / sampleRate
        val cosW0 = cos(w0)
        val sinW0 = sin(w0)
        val q = max(0.5, f0 / bw)
        val alpha = sinW0 / (2.0 * q)

        val a0 = 1.0 + alpha
        val nb0 = alpha / a0
        val nb2 = -alpha / a0
        val na1 = (-2.0 * cosW0) / a0
        val na2 = (1.0 - alpha) / a0

        val fwd = FloatArray(n)
        var x1 = 0.0
        var x2 = 0.0
        var y1 = 0.0
        var y2 = 0.0
        for (i in 0 until n) {
            val x0 = signal[i].toDouble()
            val y0 = nb0 * x0 + nb2 * x2 - na1 * y1 - na2 * y2
            fwd[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }

        val out = FloatArray(n)
        x1 = 0.0
        x2 = 0.0
        y1 = 0.0
        y2 = 0.0
        for (i in n - 1 downTo 0) {
            val x0 = fwd[i].toDouble()
            val y0 = nb0 * x0 + nb2 * x2 - na1 * y1 - na2 * y2
            out[i] = y0.toFloat()
            x2 = x1
            x1 = x0
            y2 = y1
            y1 = y0
        }
        return out
    }

    fun findChirpArrivalSample(
        recording: FloatArray,
        chirpRef: FloatArray,
        sampleRate: Int,
        fLowHz: Double,
        fHighHz: Double,
        searchStart: Int = 0,
        searchEnd: Int = recording.size,
        firstPeakRatio: Double = 0.08
    ): ChirpArrivalResult {
        val s0 = searchStart.coerceIn(0, recording.size)
        val s1 = searchEnd.coerceIn(s0, recording.size)
        val segLen = s1 - s0
        val refLen = chirpRef.size
        if (segLen < refLen || refLen < 32) {
            return ChirpArrivalResult(s0.toDouble(), -120.0, 0.0)
        }

        val loEdge = max(200.0, min(fLowHz, fHighHz))
        val hiEdge = max(loEdge + 200.0, min(max(fLowHz, fHighHz), sampleRate * 0.485))

        val nFft = nextPow2(segLen + refLen)
        val rRe = DoubleArray(nFft)
        val rIm = DoubleArray(nFft)
        val fRe = DoubleArray(nFft)
        val fIm = DoubleArray(nFft)

        // Subtract DC mean + 64-sample cosine edge taper directly (flat passband + zero FFT edge ringing)
        var segMean = 0.0
        for (i in 0 until segLen) segMean += recording[s0 + i].toDouble()
        segMean /= segLen.toDouble()
        val edgeTaper = min(64, segLen shr 2)
        for (i in 0 until segLen) {
            val w = when {
                i < edgeTaper -> 0.5 * (1.0 - cos((PI * i) / edgeTaper.toDouble()))
                i >= segLen - edgeTaper -> 0.5 * (1.0 - cos((PI * (segLen - 1 - i)) / edgeTaper.toDouble()))
                else -> 1.0
            }
            rRe[i] = (recording[s0 + i].toDouble() - segMean) * w
        }
        for (i in 0 until refLen) fRe[i] = chirpRef[i].toDouble()

        fftRadix2(rRe, rIm, false)
        fftRadix2(fRe, fIm, false)

        // Band-limited Wiener-Hann Deconvolution + exact Hilbert Analytic Signal:
        // Cuts mainlobe width in half compared to standard Hann^2 matched filtering so close
        // desk/tabletop reflections (+0.4-0.9 ms) separate cleanly from the direct wave,
        // while keeping sidelobes at -27 dB (0.043) and brick-walling out-of-band noise.
        val halfN = nFft shr 1
        var maxRefPow = 0.0
        for (i in 0..halfN) {
            val p = fRe[i] * fRe[i] + fIm[i] * fIm[i]
            if (p > maxRefPow) maxRefPow = p
        }
        val reg = max(1e-12, maxRefPow * 0.025)
        val df = sampleRate.toDouble() / nFft.toDouble()
        val bwEdge = max(1.0, hiEdge - loEdge)

        for (i in 0 until nFft) {
            if (i > halfN) {
                rRe[i] = 0.0
                rIm[i] = 0.0
                continue
            }
            val freq = i * df
            if (freq < loEdge || freq > hiEdge) {
                rRe[i] = 0.0
                rIm[i] = 0.0
                continue
            }
            val a = rRe[i]
            val b = rIm[i]
            val c = fRe[i]
            val d = -fIm[i]
            val cr = a * c - b * d
            val ci = a * d + b * c
            val u = (freq - loEdge) / bwEdge
            val specHann = 0.5 * (1.0 - cos(2.0 * PI * u))
            val refPow = fRe[i] * fRe[i] + fIm[i] * fIm[i]
            val mult = if (i == 0 || i == halfN) 1.0 else 2.0
            val scale = mult * (specHann / (refPow + reg))
            rRe[i] = cr * scale
            rIm[i] = ci * scale
        }
        fftRadix2(rRe, rIm, true)

        val validLen = max(1, segLen - refLen + 1)
        val env = DoubleArray(validLen)
        var maxEnv = 0.0
        var maxIdx = 0
        var envSumSq = 0.0
        for (i in 0 until validLen) {
            val e = kotlin.math.hypot(rRe[i], rIm[i])
            env[i] = e
            envSumSq += e * e
            if (e > maxEnv) {
                maxEnv = e
                maxIdx = i
            }
        }
        if (maxEnv <= 1e-12) {
            return ChirpArrivalResult(s0.toDouble(), -120.0, 0.0)
        }

        val excl = (sampleRate * 0.025).toInt()
        var noiseSq = 0.0
        var noiseCount = 0
        for (i in 0 until validLen) {
            if (abs(i - maxIdx) > excl) {
                noiseSq += env[i] * env[i]
                noiseCount++
            }
        }
        val outOfWinRms = if (noiseCount > 16) sqrt(noiseSq / noiseCount) else sqrt(envSumSq / validLen)
        var noiseRms = outOfWinRms
        if (maxIdx >= (sampleRate * 0.035).toInt()) {
            val preLen = min((sampleRate * 0.03).toInt(), max(64, maxIdx - excl))
            var preSq = 0.0
            for (i in 0 until preLen) preSq += env[i] * env[i]
            val preRms = sqrt(preSq / max(1, preLen).toDouble())
            if (preRms > 1e-12 && preRms < noiseRms) {
                noiseRms = preRms
            }
        }

        val farThreshold = max(maxEnv * firstPeakRatio, noiseRms * 5.5)
        val nearThreshold = max(maxEnv * max(firstPeakRatio, 0.16), noiseRms * 5.5)
        val nearGuard = (sampleRate * 0.0012).toInt()
        val climbWin = max(6, (sampleRate * 0.0002).toInt())
        val scanStart = min(validLen - 4, max(2, edgeTaper))
        val scanEnd = max(scanStart + 1, validLen - max(3, edgeTaper))
        var chosenIdx = maxIdx
        for (i in scanStart until scanEnd) {
            val thr = if (i >= maxIdx - nearGuard) nearThreshold else farThreshold
            if (env[i] >= thr && env[i + 1] >= thr) {
                val winEnd = min(validLen - 2, i + climbWin)
                var bestIdx = i
                var bestVal = env[i]
                for (j in i + 1..winEnd) {
                    if (env[j] > bestVal) {
                        bestVal = env[j]
                        bestIdx = j
                    }
                }
                while (bestIdx < validLen - 2 && env[bestIdx + 1] > env[bestIdx]) {
                    bestIdx++
                }
                chosenIdx = bestIdx
                break
            }
        }

        var frac = 0.0
        if (chosenIdx in 1 until validLen - 1) {
            val y0 = env[chosenIdx - 1]
            val y1 = env[chosenIdx]
            val y2 = env[chosenIdx + 1]
            val denom = y0 - 2.0 * y1 + y2
            if (abs(denom) > 1e-12) {
                frac = ((0.5 * (y0 - y2)) / denom).coerceIn(-0.5, 0.5)
            }
        }

        val snrDb = 20.0 * log10(max(1e-12, env[chosenIdx]) / max(1e-12, noiseRms))

        return ChirpArrivalResult(
            sampleIdx = s0 + chosenIdx + frac,
            snrDb = snrDb,
            peakEnv = env[chosenIdx]
        )
    }

    data class AggregatedRangingResult(
        val ok: Boolean,
        val deviceId: String,
        val name: String,
        val distanceM: Double,
        val spreadCm: Double,
        val validRounds: Int,
        val bandUsed: String, // "ultrasonic" | "audible" | "none"
        val minSnrDb: Double,
        val reason: String? = null,
        val distLM: Double? = null,
        val distRM: Double? = null,
        val xMeters: Double? = null,
        val yMeters: Double? = null,
        val azimuthDeg: Int? = null,
        val speakerRole: String? = null,
        val directionMethod: String? = null
    )

    fun computePingPongDistanceMeters(
        deltaASamples: Double,
        deltaBSamples: Double,
        sampleRate: Int,
        snrHostPingDb: Double,
        snrHostPongDb: Double,
        snrPeerPingDb: Double,
        snrPeerPongDb: Double,
        dSelfHostM: Double = DEFAULT_SELF_OFFSET_M,
        dSelfPeerM: Double = DEFAULT_SELF_OFFSET_M,
        peerSampleRate: Int = sampleRate
    ): PingPongDistanceResult {
        val srHost = max(8000, sampleRate).toDouble()
        val srPeer = max(8000, peerSampleRate).toDouble()
        val minSnr = min(min(snrHostPingDb, snrHostPongDb), min(snrPeerPingDb, snrPeerPongDb))
        val tofRoundTripSec = (deltaASamples / srHost) - (deltaBSamples / srPeer)
        val rtSamples = tofRoundTripSec * srHost
        if (minSnr < MIN_RANGING_SNR_DB) {
            return PingPongDistanceResult(
                ok = false,
                distanceM = 0.0,
                roundTripSamples = rtSamples,
                minSnrDb = minSnr,
                reason = "SNR sóng âm thấp (${String.format("%.1f", minSnr)} dB)"
            )
        }
        val d = (SPEED_OF_SOUND_M_S * tofRoundTripSec + dSelfHostM + dSelfPeerM) / 2.0
        if (!d.isFinite() || d < 0.08 || d > 10.5) {
            return PingPongDistanceResult(
                ok = false,
                distanceM = 0.0,
                roundTripSamples = rtSamples,
                minSnrDb = minSnr,
                reason = "Khoảng cách đo bất thường (${String.format("%.2f", d)} m)"
            )
        }
        return PingPongDistanceResult(
            ok = true,
            distanceM = d,
            roundTripSamples = rtSamples,
            minSnrDb = minSnr
        )
    }

    fun aggregateRangingRounds(
        deviceId: String,
        name: String,
        rounds: List<Pair<PingPongDistanceResult, String>>
    ): AggregatedRangingResult {
        val valid = rounds.filter { it.first.ok }
        if (valid.isEmpty()) {
            val bestErr = rounds.lastOrNull()?.first?.reason ?: "Không thu được phản hồi sóng âm"
            val bestSnr = rounds.maxOfOrNull { it.first.minSnrDb } ?: -120.0
            return AggregatedRangingResult(
                ok = false,
                deviceId = deviceId,
                name = name,
                distanceM = 0.0,
                spreadCm = 0.0,
                validRounds = 0,
                bandUsed = "none",
                minSnrDb = bestSnr,
                reason = bestErr
            )
        }
        val sorted = valid.sortedBy { it.first.distanceM }
        var bestCluster: List<Pair<PingPongDistanceResult, String>> = emptyList()
        for (i in sorted.indices) {
            val anchor = sorted[i].first.distanceM
            val cluster = sorted.filter { it.first.distanceM >= anchor && (it.first.distanceM - anchor) <= 0.10 }
            if (cluster.size >= 2) {
                bestCluster = cluster
                break
            }
        }
        val kept = if (bestCluster.size >= 2) {
            bestCluster
        } else {
            val rawMedian = sorted[sorted.size / 2].first.distanceM
            val inliers = sorted.filter { abs(it.first.distanceM - rawMedian) <= 0.12 }
            if (inliers.isNotEmpty()) inliers else sorted
        }
        val mid = kept[kept.size / 2]
        val avgDist = kept.sumOf { it.first.distanceM } / kept.size
        val spreadM = if (kept.size > 1) kept.last().first.distanceM - kept.first().first.distanceM else 0.0
        val bandUsed = if (kept.any { it.second == "ultrasonic" }) "ultrasonic" else "audible"
        return AggregatedRangingResult(
            ok = true,
            deviceId = deviceId,
            name = name,
            distanceM = kotlin.math.round(avgDist * 100.0) / 100.0,
            spreadCm = kotlin.math.round(spreadM * 1000.0) / 10.0,
            validRounds = kept.size,
            bandUsed = bandUsed,
            minSnrDb = mid.first.minSnrDb
        )
    }

    fun combineStereoChannelRangingResults(
        deviceId: String,
        name: String,
        aggL: AggregatedRangingResult,
        aggR: AggregatedRangingResult,
        fallbackAll: AggregatedRangingResult
    ): AggregatedRangingResult {
        if (aggL.ok && aggR.ok) {
            val diffM = abs(aggL.distanceM - aggR.distanceM)
            if (diffM <= 0.25) {
                return AggregatedRangingResult(
                    ok = true,
                    deviceId = deviceId,
                    name = name,
                    distanceM = kotlin.math.round(((aggL.distanceM + aggR.distanceM) / 2.0) * 100.0) / 100.0,
                    spreadCm = kotlin.math.round(max(aggL.spreadCm, aggR.spreadCm) * 10.0) / 10.0,
                    validRounds = aggL.validRounds + aggR.validRounds,
                    bandUsed = if (aggL.bandUsed == aggR.bandUsed) aggL.bandUsed else "ultrasonic",
                    minSnrDb = min(aggL.minSnrDb, aggR.minSnrDb),
                    distLM = aggL.distanceM,
                    distRM = aggR.distanceM
                )
            }
            val chosen = if (aggL.distanceM <= aggR.distanceM) aggL else aggR
            return chosen.copy(distLM = aggL.distanceM, distRM = aggR.distanceM)
        }
        if (aggL.ok) return aggL.copy(distLM = aggL.distanceM, distRM = null)
        if (aggR.ok) return aggR.copy(distLM = null, distRM = aggR.distanceM)
        return fallbackAll
    }
}
