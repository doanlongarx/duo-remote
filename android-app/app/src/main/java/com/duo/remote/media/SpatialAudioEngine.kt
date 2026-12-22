package com.duo.remote.media

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

data class SpatialSpeakerInput(
    val deviceId: String,
    val xMeters: Double,
    val yMeters: Double,
    val manualTrimDb: Double = 0.0,
    val micGainOffsetDb: Double = 0.0,
    val micDelayOffsetMs: Double = 0.0,
    val baseSyncDelayMs: Double = 0.0,
    val isMicCalibrated: Boolean = false
)

data class SpatialComputeOptions(
    val mode: String = "auto", // "auto" | "manual"
    val attenuationK: Double = SpatialAudioEngine.DEFAULT_ATTENUATION_K,
    val masterGainDb: Double = 0.0,
    val calibrationCleanMode: Boolean = false,
    val calibrationBaseLevelDb: Double = 0.0
)

data class ComputedSpeakerParams(
    val deviceId: String,
    val distanceM: Double,
    val distanceGainDb: Double,
    val rawGainDb: Double,
    val ceilingShiftDb: Double,
    val finalGainDb: Double,
    val linearGain: Double,
    val gainPercent: Int,
    val acousticDelayMs: Double,
    val rawTotalDelayMs: Double,
    val clusterDelayShiftMs: Double,
    val totalDelayMs: Double,
    val bypassLimiter: Boolean
)

data class SpatialViewport(
    val widthPx: Double,
    val heightPx: Double,
    val gridCellMeters: Double = 0.5,
    val baseCellPx: Double = 42.0,
    val zoom: Double = 1.0
)

/**
 * Pure Kotlin Spatial Audio Engine (mirrors windows-app/src/audio/spatialAudioEngine.ts identically).
 * No Android framework imports so JUnit tests execute directly on JVM.
 */
object SpatialAudioEngine {
    const val SPEED_OF_SOUND_M_S = 343.0
    const val MIN_DISTANCE_M = 0.1
    const val MAX_DISTANCE_M = 10.0
    const val DEFAULT_ATTENUATION_K = 0.7
    const val MIN_ATTENUATION_K = 0.5
    const val MAX_ATTENUATION_K = 1.0
    const val DEFAULT_GRID_CELL_M = 0.5
    const val DEFAULT_GAIN_RAMP_MS = 35
    const val DEFAULT_DELAY_DEBOUNCE_MS = 220L
    const val DEFAULT_STABILITY_SPREAD_THRESHOLD_MS = 5.0

    fun snapMeters(value: Double): Double {
        if (!value.isFinite()) return 0.0
        return (value * 10.0).roundToInt() / 10.0
    }

    fun clampDistanceMeters(d: Double): Double {
        if (!d.isFinite()) return MIN_DISTANCE_M
        return snapMeters(d.coerceIn(MIN_DISTANCE_M, MAX_DISTANCE_M))
    }

    fun distanceFromCoords(xMeters: Double, yMeters: Double): Double {
        return clampDistanceMeters(hypot(xMeters, yMeters))
    }

    fun setSpeakerDistance(xMeters: Double, yMeters: Double, newDistMeters: Double): Pair<Double, Double> {
        val target = clampDistanceMeters(newDistMeters)
        val cur = hypot(xMeters, yMeters)
        if (cur < 1e-6) return 0.0 to snapMeters(target)
        val scale = target / cur
        return snapMeters(xMeters * scale) to snapMeters(yMeters * scale)
    }

    fun metersToPixels(xMeters: Double, yMeters: Double, view: SpatialViewport): Pair<Double, Double> {
        val pxPerMeter = (view.baseCellPx * view.zoom) / view.gridCellMeters.coerceAtLeast(0.1)
        val cx = view.widthPx * 0.5
        val cy = view.heightPx * 0.5
        return (cx + xMeters * pxPerMeter) to (cy - yMeters * pxPerMeter)
    }

    fun pixelsToMeters(px: Double, py: Double, view: SpatialViewport, snap: Boolean = true): Pair<Double, Double> {
        val pxPerMeter = (view.baseCellPx * view.zoom) / view.gridCellMeters.coerceAtLeast(0.1)
        val cx = view.widthPx * 0.5
        val cy = view.heightPx * 0.5
        var x = (px - cx) / pxPerMeter
        var y = (cy - py) / pxPerMeter
        if (snap) {
            x = snapMeters(x)
            y = snapMeters(y)
        }
        val d = hypot(x, y)
        if (d > MAX_DISTANCE_M) {
            val s = MAX_DISTANCE_M / d
            x = if (snap) snapMeters(x * s) else x * s
            y = if (snap) snapMeters(y * s) else y * s
        } else if (d < MIN_DISTANCE_M) {
            if (d < 1e-6) {
                x = 0.0
                y = MIN_DISTANCE_M
            } else {
                val s = MIN_DISTANCE_M / d
                x = if (snap) snapMeters(x * s) else x * s
                y = if (snap) snapMeters(y * s) else y * s
            }
        }
        return x to y
    }

    fun dbToLinear(db: Double): Double = 10.0.pow(db / 20.0)

    fun softLimitSample(x: Double): Double {
        val threshold = 0.90
        val ceiling = 0.966 // -0.3 dBFS
        val ax = abs(x)
        if (ax <= threshold) return x
        val excess = ax - threshold
        val room = ceiling - threshold
        val limited = threshold + room * tanh(excess / room)
        return if (x < 0.0) -limited else limited
    }

    fun defaultSpeakerPosition(isHost: Boolean, clientIndex: Int): Pair<Double, Double> {
        if (isHost) return 0.0 to 1.0
        val ring = listOf(
            -1.2 to 1.2,  // Front Left
            1.2 to 1.2,   // Front Right
            -1.8 to 0.0,  // Surround Left
            1.8 to 0.0,   // Surround Right
            -1.2 to -1.2, // Rear Left
            1.2 to -1.2   // Rear Right
        )
        return if (clientIndex in ring.indices) {
            ring[clientIndex]
        } else {
            val angle = (clientIndex * Math.PI * 2.0) / 6.0
            snapMeters(kotlin.math.cos(angle) * 2.0) to snapMeters(kotlin.math.sin(angle) * 2.0)
        }
    }

    /**
     * Standard 7.0 surround speaker role classifier from 2D coordinates relative to listener at (0, 0).
     * Mirrors windows-app/src/audio/spatialAudioEngine.ts identically (+Y = Front, -X = Left, +X = Right).
     */
    fun classifySpeakerPositionRole(xMeters: Double, yMeters: Double): String {
        val x = if (xMeters.isFinite()) xMeters else 0.0
        val y = if (yMeters.isFinite()) yMeters else 1.0
        val angleDeg = Math.toDegrees(kotlin.math.atan2(x, y))
        val absAngle = abs(angleDeg)
        return when {
            absAngle <= 18.0 -> "Centre"
            absAngle <= 65.0 -> if (angleDeg < 0.0) "Front Left" else "Front Right"
            absAngle <= 120.0 -> if (angleDeg < 0.0) "Surround Left" else "Surround Right"
            else -> if (angleDeg < 0.0) "Rear Left" else "Rear Right"
        }
    }

    fun ensureSpeakerConfig(
        cfg: SpatialAudioConfig,
        deviceId: String,
        isHost: Boolean,
        clientIndex: Int
    ): SpatialSpeakerConfig {
        val existing = cfg.speakers[deviceId]
        if (existing != null && existing.xMeters.isFinite() && existing.yMeters.isFinite()) {
            return existing
        }
        val (x, y) = defaultSpeakerPosition(isHost, clientIndex)
        return SpatialSpeakerConfig(deviceId = deviceId, xMeters = x, yMeters = y)
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    fun computeSpatialParams(
        speakers: List<SpatialSpeakerInput>,
        options: SpatialComputeOptions
    ): List<ComputedSpeakerParams> {
        if (speakers.isEmpty()) return emptyList()
        val k = options.attenuationK.coerceIn(MIN_ATTENUATION_K, MAX_ATTENUATION_K)
        val cleanMode = options.calibrationCleanMode
        val baseCalDb = options.calibrationBaseLevelDb

        val distances = speakers.map { distanceFromCoords(it.xMeters, it.yMeters) }
        val dRef = distances.minOrNull() ?: MIN_DISTANCE_M
        val dMax = distances.maxOrNull() ?: MIN_DISTANCE_M

        data class RawRow(
            val s: SpatialSpeakerInput,
            val d: Double,
            val distanceGainDb: Double,
            val rawGainDb: Double,
            val acousticDelayMs: Double,
            val rawTotalDelayMs: Double
        )

        val anyMicCal = speakers.any { it.isMicCalibrated }
        val rows = speakers.mapIndexed { idx, s ->
            val d = distances[idx]
            val micCal = s.isMicCalibrated
            val distanceGainDb = if (options.mode == "auto" && !cleanMode && !micCal && !anyMicCal) {
                (k * 20.0 * log10(d / dRef.coerceAtLeast(MIN_DISTANCE_M))).coerceIn(-12.0, 12.0)
            } else {
                0.0
            }
            val manualTrim = if (cleanMode) 0.0 else s.manualTrimDb
            val micGain = if (cleanMode) 0.0 else s.micGainOffsetDb
            val rawGainDb = distanceGainDb + manualTrim + micGain
            val acousticDelayMs = if (cleanMode || micCal) 0.0 else ((dMax - d) / SPEED_OF_SOUND_M_S) * 1000.0
            val micDelay = if (cleanMode) 0.0 else s.micDelayOffsetMs
            val baseDelay = if (cleanMode || micCal) 0.0 else s.baseSyncDelayMs.coerceIn(0.0, 25.0)
            val rawTotalDelayMs = baseDelay + acousticDelayMs + micDelay
            RawRow(s, d, distanceGainDb, rawGainDb, acousticDelayMs, rawTotalDelayMs)
        }

        val maxRawGain = rows.maxOf { it.rawGainDb }
        val ceilingShiftDb = if (cleanMode) 0.0 else maxOf(0.0, maxRawGain)

        val minRawDelay = rows.minOf { it.rawTotalDelayMs }
        val clusterDelayShiftMs = if (minRawDelay < 0.0) -minRawDelay else 0.0

        return rows.map { r ->
            val finalGainDb = if (cleanMode) {
                baseCalDb + r.distanceGainDb
            } else {
                r.rawGainDb - ceilingShiftDb + options.masterGainDb
            }
            val linearGain = dbToLinear(finalGainDb)
            val totalDelayMs = r.rawTotalDelayMs + clusterDelayShiftMs
            ComputedSpeakerParams(
                deviceId = r.s.deviceId,
                distanceM = r.d,
                distanceGainDb = round2(r.distanceGainDb),
                rawGainDb = round2(r.rawGainDb),
                ceilingShiftDb = round2(ceilingShiftDb),
                finalGainDb = round2(finalGainDb),
                linearGain = (linearGain * 10000.0).roundToInt() / 10000.0,
                gainPercent = (linearGain * 100.0).roundToInt(),
                acousticDelayMs = round2(r.acousticDelayMs),
                rawTotalDelayMs = round2(r.rawTotalDelayMs),
                clusterDelayShiftMs = round2(clusterDelayShiftMs),
                totalDelayMs = round2(totalDelayMs),
                bypassLimiter = cleanMode
            )
        }
    }
}
