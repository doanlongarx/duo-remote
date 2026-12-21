package com.duo.remote.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpatialAudioTest {

    @Test
    fun test01_distanceGainDelayBoundariesAndShift() {
        assertEquals(0.1, SpatialAudioEngine.clampDistanceMeters(0.01), 0.001)
        assertEquals(10.0, SpatialAudioEngine.clampDistanceMeters(25.0), 0.001)
        assertEquals(1.2, SpatialAudioEngine.snapMeters(1.24), 0.001)
        assertEquals(1.3, SpatialAudioEngine.snapMeters(1.26), 0.001)

        val (px, py) = SpatialAudioEngine.setSpeakerDistance(0.0, 0.0, 2.5)
        assertEquals(2.5, SpatialAudioEngine.distanceFromCoords(px, py), 0.001)

        val res = SpatialAudioEngine.computeSpatialParams(
            listOf(
                SpatialSpeakerInput("near", 0.0, 0.1, manualTrimDb = 4.0),
                SpatialSpeakerInput("far", 0.0, 10.0, manualTrimDb = 2.0)
            ),
            SpatialComputeOptions(mode = "auto", attenuationK = 0.7, masterGainDb = 0.0)
        )
        val near = res.first { it.deviceId == "near" }
        val far = res.first { it.deviceId == "far" }
        assertEquals(12.0, far.distanceGainDb, 0.01)
        assertEquals(14.0, far.ceilingShiftDb, 0.01)
        assertEquals(0.0, far.finalGainDb, 0.01)
        assertEquals(0.0, far.acousticDelayMs, 0.01)
        assertEquals(((10.0 - 0.1) / 343.0) * 1000.0, near.acousticDelayMs, 0.05)

        val shifted = SpatialAudioEngine.computeSpatialParams(
            listOf(
                SpatialSpeakerInput("a", 0.0, 2.0, micDelayOffsetMs = -12.0, baseSyncDelayMs = 2.0),
                SpatialSpeakerInput("b", 0.0, 2.0, micDelayOffsetMs = 3.0, baseSyncDelayMs = 2.0)
            ),
            SpatialComputeOptions(mode = "auto", attenuationK = 0.7)
        )
        assertEquals(0.0, shifted[0].totalDelayMs, 0.01)
        assertEquals(15.0, shifted[1].totalDelayMs, 0.01)
        assertEquals(10.0, shifted[0].clusterDelayShiftMs, 0.01)
    }

    @Test
    fun test02_metersPixelsRoundtripZoomLevels() {
        for (zoom in listOf(0.5, 1.0, 1.5, 2.0)) {
            val view = SpatialViewport(800.0, 600.0, gridCellMeters = 0.5, baseCellPx = 42.0, zoom = zoom)
            val (px, py) = SpatialAudioEngine.metersToPixels(-1.5, 2.3, view)
            val (x, y) = SpatialAudioEngine.pixelsToMeters(px, py, view, snap = true)
            assertEquals(-1.5, x, 0.001)
            assertEquals(2.3, y, 0.001)
        }
    }

    @Test
    fun test03_filteredRms200To4k() {
        val sr = 48000
        fun tone(freq: Double, amp: Double = 0.5): FloatArray {
            return FloatArray(sr / 2) { i -> (amp * sin(2.0 * PI * freq * i / sr)).toFloat() }
        }
        val db50 = MicCalibrationDsp.computeFilteredRmsDb(tone(50.0), sr)
        val db1k = MicCalibrationDsp.computeFilteredRmsDb(tone(1000.0), sr)
        val db12k = MicCalibrationDsp.computeFilteredRmsDb(tone(12000.0), sr)
        assertEquals(-9.03, db1k, 0.5)
        assertTrue("50Hz attenuated", db50 < db1k - 20.0)
        assertTrue("12kHz attenuated", db12k < db1k - 15.0)
    }

    @Test
    fun test04_tMicExcludesInterRepeatGap() {
        val a = MicCalibrationDsp.analyzeSpeakerRepeats(
            listOf(
                SweepRepeatMeasurement(1000.0, 1025.0, -25.0),
                SweepRepeatMeasurement(2600.0, 2626.0, -25.2),
                SweepRepeatMeasurement(4200.0, 4225.5, -24.8)
            ),
            noiseFloorDb = -55.0,
            stabilitySpreadThresholdMs = 5.0
        )
        assertTrue(a.stable)
        assertEquals(25.5, a.medianTMicMs, 0.01)
    }

    @Test
    fun test05_firstArrivalPeakBeforeLouderEcho() {
        val sr = 48000
        val ref = MicCalibrationDsp.generateLogSineSweep(sr, durationSec = 0.08)
        val rec = FloatArray(ref.size + 12000)
        val directIdx = 1200
        val echoIdx = 4800
        for (i in ref.indices) {
            rec[directIdx + i] += ref[i] * 1.0f
            rec[echoIdx + i] += ref[i] * 1.5f
        }
        val peak = MicCalibrationDsp.findFirstArrivalPeakSample(rec, ref, 0, 8000, 0.45)
        assertTrue("expected direct ~$directIdx got ${peak.peakSampleIdx}", abs(peak.peakSampleIdx - directIdx) <= 8)
    }

    @Test
    fun test06_medianOutlierStabilityFilter() {
        val a = MicCalibrationDsp.analyzeSpeakerRepeats(
            listOf(
                SweepRepeatMeasurement(0.0, 100.0, -25.0),
                SweepRepeatMeasurement(0.0, 101.0, -25.0),
                SweepRepeatMeasurement(0.0, 120.0, -25.0)
            ),
            -55.0,
            5.0
        )
        assertTrue(a.stable)
        assertEquals(100.5, a.medianTMicMs, 0.01)
        assertEquals(1, a.rejectedOutlierCount)

        val b = MicCalibrationDsp.analyzeSpeakerRepeats(
            listOf(
                SweepRepeatMeasurement(0.0, 100.0, -25.0),
                SweepRepeatMeasurement(0.0, 108.0, -25.0),
                SweepRepeatMeasurement(0.0, 117.0, -25.0)
            ),
            -55.0,
            5.0
        )
        assertFalse(b.stable)

        val c = MicCalibrationDsp.analyzeSpeakerRepeats(
            listOf(
                SweepRepeatMeasurement(0.0, 100.0, -25.0),
                SweepRepeatMeasurement(0.0, 103.5, -25.0),
                SweepRepeatMeasurement(0.0, 107.0, -25.0)
            ),
            -55.0,
            5.0
        )
        assertFalse(c.stable)
    }

    @Test
    fun test07_offsetsSignSnrClampAnd250msCutoff() {
        val lowSnr = MicCalibrationDsp.analyzeSpeakerRepeats(
            listOf(
                SweepRepeatMeasurement(0.0, 20.0, -48.0),
                SweepRepeatMeasurement(0.0, 20.5, -48.0),
                SweepRepeatMeasurement(0.0, 20.2, -48.0)
            ),
            -55.0,
            5.0
        )
        assertFalse(lowSnr.stable)

        val offsets = MicCalibrationDsp.computeCalibrationOffsets(
            listOf(
                SpeakerCalibrationInput("ref", 0.4, RepeatAnalysisResult(true, null, 3, 0, 0, 106.13, -23.59, 0.25, 0.2, 30.0)),
                SpeakerCalibrationInput("fastAndroid", 1.8, RepeatAnalysisResult(true, null, 3, 0, 0, 41.53, -35.0, 0.36, 0.2, 28.0)),
                SpeakerCalibrationInput("slowHuawei", 1.8, RepeatAnalysisResult(true, null, 2, 1, 0, 153.54, -28.73, 0.01, 0.2, 25.0)),
                SpeakerCalibrationInput("bogus300", 2.0, RepeatAnalysisResult(true, null, 3, 0, 0, 420.0, -15.0, 0.5, 0.2, 40.0))
            ),
            refDeviceId = "ref"
        )
        val fast = offsets.first { it.deviceId == "fastAndroid" }
        val slow = offsets.first { it.deviceId == "slowHuawei" }
        val bogus = offsets.first { it.deviceId == "bogus300" }
        assertEquals(-64.6, fast.residualMs, 0.02)
        assertEquals(64.6, fast.appliedMicDelayOffsetMs, 0.02)
        assertFalse(fast.delayWarning)
        assertEquals(6.0, fast.micGainOffsetDb, 0.01)

        assertEquals(47.41, slow.residualMs, 0.02)
        assertEquals(-47.41, slow.appliedMicDelayOffsetMs, 0.02)
        assertFalse(slow.delayWarning)

        assertTrue(bogus.delayWarning)
        assertEquals(0.0, bogus.appliedMicDelayOffsetMs, 0.01)
        assertEquals(-6.0, bogus.micGainOffsetDb, 0.01)
    }

    @Test
    fun test08_cleanRecalibrationAndMicCalibratedAvoidDoubleGainOrRttSpike() {
        val clean = SpatialAudioEngine.computeSpatialParams(
            listOf(
                SpatialSpeakerInput("s1", 0.0, 0.4, manualTrimDb = 5.0, micGainOffsetDb = -3.0, micDelayOffsetMs = 9.0, baseSyncDelayMs = 10.0),
                SpatialSpeakerInput("s2", 0.0, 2.1, manualTrimDb = -4.0, micGainOffsetDb = 4.0, micDelayOffsetMs = -8.0, baseSyncDelayMs = 444.0)
            ),
            SpatialComputeOptions(mode = "auto", attenuationK = 0.7, masterGainDb = 6.0, calibrationCleanMode = true, calibrationBaseLevelDb = -14.0)
        )
        val s1 = clean.first { it.deviceId == "s1" }
        val s2 = clean.first { it.deviceId == "s2" }
        assertTrue(s1.bypassLimiter)
        assertEquals(0.0, s1.ceilingShiftDb, 0.01)
        assertEquals(-14.0, s1.finalGainDb, 0.01)
        assertEquals(-14.0, s2.finalGainDb, 0.01)
        assertEquals(0.0, s1.totalDelayMs, 0.01)
        assertEquals(0.0, s2.totalDelayMs, 0.01)

        val aligned = SpatialAudioEngine.computeSpatialParams(
            listOf(
                SpatialSpeakerInput("pc", 0.0, 0.4, 0.0, -0.12, 0.0, 0.0, isMicCalibrated = true),
                SpatialSpeakerInput("xiaomi", -1.2, -1.3, 0.0, -0.03, 64.6, 444.0, isMicCalibrated = true),
                SpatialSpeakerInput("huawei", 1.2, -1.3, 0.0, -0.13, -47.41, 18.0, isMicCalibrated = true)
            ),
            SpatialComputeOptions(mode = "auto", attenuationK = 0.7, masterGainDb = 0.0)
        )
        assertEquals(-0.12, aligned.first { it.deviceId == "pc" }.finalGainDb, 0.01)
        assertEquals(0.0, aligned.first { it.deviceId == "huawei" }.totalDelayMs, 0.01)
        assertEquals(47.41, aligned.first { it.deviceId == "pc" }.totalDelayMs, 0.01)
        assertEquals(112.01, aligned.first { it.deviceId == "xiaomi" }.totalDelayMs, 0.01)
    }
}
