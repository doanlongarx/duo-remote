package com.duo.remote.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.floor

class AcousticRangingDspTest {

    private fun addDelayedSignal(dst: FloatArray, src: FloatArray, delaySamples: Double, gain: Float) {
        val base = floor(delaySamples).toInt()
        val frac = (delaySamples - base).toFloat()
        for (i in src.indices) {
            val i0 = base + i
            val i1 = i0 + 1
            val v = src[i] * gain
            if (i0 in dst.indices) dst[i0] += v * (1f - frac)
            if (i1 in dst.indices) dst[i1] += v * frac
        }
    }

    private fun addNoise(buf: FloatArray, amp: Float, seedStart: Long) {
        var s = seedStart
        for (i in buf.indices) {
            s = (s * 1664525L + 1013904223L) and 0xFFFFFFFFL
            val u = (s.toDouble() / 0xFFFFFFFFL.toDouble()) * 2.0 - 1.0
            buf[i] += (u * amp).toFloat()
        }
    }

    private fun simulatePingPong(
        trueDistM: Double,
        hostSr: Int = 48000,
        peerSr: Int = 48000,
        fLow: Double = AcousticRangingDsp.ULTRASONIC_F_LOW_HZ,
        fHigh: Double = AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ
    ): PingPongDistanceResult {
        val chirpSec = 0.065
        val c = AcousticRangingDsp.SPEED_OF_SOUND_M_S
        val dAA = 0.08
        val dBB = 0.08

        val hostMicStart = 0.025
        val peerMicStart = 0.175
        val pingEmit = 0.265
        val pongEmit = 0.795

        val tPingAtHost = pingEmit + dAA / c
        val tPingAtPeer = pingEmit + trueDistM / c
        val tPongAtPeer = pongEmit + dBB / c
        val tPongAtHost = pongEmit + trueDistM / c

        val hostRec = FloatArray((hostSr * 1.4).toInt())
        val peerRec = FloatArray((peerSr * 1.4).toInt())

        val pingH = AcousticRangingDsp.generateLinearChirp(hostSr, chirpSec, fLow, fHigh, 0.85f)
        val pongH = AcousticRangingDsp.generateLinearChirp(hostSr, chirpSec, fHigh, fLow, 0.85f)
        val pingP = AcousticRangingDsp.generateLinearChirp(peerSr, chirpSec, fLow, fHigh, 0.85f)
        val pongP = AcousticRangingDsp.generateLinearChirp(peerSr, chirpSec, fHigh, fLow, 0.85f)

        addDelayedSignal(hostRec, pingH, (tPingAtHost - hostMicStart) * hostSr, 0.9f)
        addDelayedSignal(hostRec, pongH, (tPongAtHost - hostMicStart) * hostSr, 0.25f)
        addDelayedSignal(peerRec, pingP, (tPingAtPeer - peerMicStart) * peerSr, 0.25f)
        addDelayedSignal(peerRec, pongP, (tPongAtPeer - peerMicStart) * peerSr, 0.9f)

        // Add room echo (+8ms) and background noise
        addDelayedSignal(hostRec, pongH, (tPongAtHost + 0.008 - hostMicStart) * hostSr, 0.11f)
        addDelayedSignal(peerRec, pingP, (tPingAtPeer + 0.008 - peerMicStart) * peerSr, 0.11f)
        addNoise(hostRec, 0.014f, 111L)
        addNoise(peerRec, 0.014f, 222L)

        val hPing = AcousticRangingDsp.findChirpArrivalSample(hostRec, pingH, hostSr, fLow, fHigh)
        val hPong = AcousticRangingDsp.findChirpArrivalSample(
            hostRec, pongH, hostSr, fLow, fHigh,
            searchStart = (hPing.sampleIdx + hostSr * 0.12).toInt()
        )
        val pPong = AcousticRangingDsp.findChirpArrivalSample(
            peerRec, pongP, peerSr, fLow, fHigh,
            searchStart = (peerSr * 0.4).toInt()
        )
        val pPing = AcousticRangingDsp.findChirpArrivalSample(
            peerRec, pingP, peerSr, fLow, fHigh,
            searchStart = 0,
            searchEnd = (pPong.sampleIdx - peerSr * 0.04).toInt()
        )

        return AcousticRangingDsp.computePingPongDistanceMeters(
            deltaASamples = hPong.sampleIdx - hPing.sampleIdx,
            deltaBSamples = pPong.sampleIdx - pPing.sampleIdx,
            sampleRate = hostSr,
            snrHostPingDb = hPing.snrDb,
            snrHostPongDb = hPong.snrDb,
            snrPeerPingDb = pPing.snrDb,
            snrPeerPongDb = pPong.snrDb,
            dSelfHostM = dAA,
            dSelfPeerM = dBB,
            peerSampleRate = peerSr
        )
    }

    @Test
    fun ultrasonicPingPongCancelsAsymmetricBufferLatenciesWithin2Cm() {
        for (dist in listOf(0.50, 1.45, 3.20)) {
            val res = simulatePingPong(dist)
            assertTrue("Expected ok for $dist m, got ${res.reason}", res.ok)
            val errCm = abs(res.distanceM - dist) * 100.0
            assertTrue("Expected < 2.0 cm error for $dist m, got $errCm cm", errCm < 2.0)
        }
    }

    @Test
    fun mismatchedSampleRatesAndAudibleFallbackStayWithin2Cm() {
        val res = simulatePingPong(
            trueDistM = 2.15,
            hostSr = 44100,
            peerSr = 48000,
            fLow = AcousticRangingDsp.AUDIBLE_FALLBACK_F_LOW_HZ,
            fHigh = AcousticRangingDsp.AUDIBLE_FALLBACK_F_HIGH_HZ
        )
        assertTrue(res.ok)
        val errCm = abs(res.distanceM - 2.15) * 100.0
        assertTrue("Expected < 2.0 cm error, got $errCm cm", errCm < 2.0)
    }

    @Test
    fun lowSnrRejectedAndOutlierFilteredInAggregation() {
        val lowSnr = AcousticRangingDsp.computePingPongDistanceMeters(
            deltaASamples = 24000.0,
            deltaBSamples = 23600.0,
            sampleRate = 48000,
            snrHostPingDb = 24.0,
            snrHostPongDb = 4.0,
            snrPeerPingDb = 20.0,
            snrPeerPongDb = 25.0
        )
        assertFalse(lowSnr.ok)

        val agg = AcousticRangingDsp.aggregateRangingRounds(
            deviceId = "and-1",
            name = "MNA-AL00",
            rounds = listOf(
                PingPongDistanceResult(true, 2.68, 726.0, 21.0) to "ultrasonic",
                PingPongDistanceResult(true, 3.81, 1042.0, 18.0) to "ultrasonic",
                PingPongDistanceResult(true, 3.82, 1045.0, 19.0) to "ultrasonic",
                PingPongDistanceResult(true, 2.71, 734.0, 22.0) to "ultrasonic"
            )
        )
        assertTrue(agg.ok)
        assertEquals(2, agg.validRounds)
        assertEquals("ultrasonic", agg.bandUsed)
        assertTrue(abs(agg.distanceM - 2.695) <= 0.02)
    }

    @Test
    fun directPathLockBeatsStrongerWallReflection() {
        val sr = 48000
        val fLow = AcousticRangingDsp.ULTRASONIC_F_LOW_HZ
        val fHigh = AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ
        val chirp = AcousticRangingDsp.generateLinearChirp(sr, 0.065, fLow, fHigh, 0.85f)
        val rec = FloatArray(sr)
        val trueSample = 9600.0
        addDelayedSignal(rec, chirp, trueSample, 0.20f)
        addDelayedSignal(rec, chirp, trueSample + sr * 0.0065, 0.44f)
        addNoise(rec, 0.008f, 777L)
        val arrival = AcousticRangingDsp.findChirpArrivalSample(rec, chirp, sr, fLow, fHigh)
        assertTrue("Expected direct-path lock within 3 samples, got ${abs(arrival.sampleIdx - trueSample)}", abs(arrival.sampleIdx - trueSample) < 3.0)
    }

    @Test
    fun wienerHannResolvesCloseTabletopReflectionWithin2Samples() {
        val sr = 48000
        val fLow = AcousticRangingDsp.ULTRASONIC_F_LOW_HZ
        val fHigh = AcousticRangingDsp.ULTRASONIC_F_HIGH_HZ
        val chirp = AcousticRangingDsp.generateLinearChirp(sr, 0.055, fLow, fHigh, 0.85f)
        val rec = FloatArray(sr)
        val trueSample = 8000.0
        addDelayedSignal(rec, chirp, trueSample, 0.45f)
        addDelayedSignal(rec, chirp, trueSample + 23.0, 1.0f)
        addNoise(rec, 0.004f, 2026L)
        val arrival = AcousticRangingDsp.findChirpArrivalSample(rec, chirp, sr, fLow, fHigh, 0, rec.size, 0.08)
        assertTrue(
            "Expected Wiener-Hann direct-path lock within 2 samples, got ${abs(arrival.sampleIdx - trueSample)}",
            abs(arrival.sampleIdx - trueSample) < 2.0
        )
    }

    @Test
    fun trilateration2DRecoversCoordinatesAndRolesForFiveDevices() {
        val b = 0.24
        data class Truth(val id: String, val x: Double, val y: Double, val role: String)
        val truth = listOf(
            Truth("hub1", 0.0, 1.5, "Centre"),
            Truth("hub2", -1.2, 1.1, "Front Left"),
            Truth("pad", 1.4, 1.1, "Front Right"),
            Truth("mna", 2.2, -4.5, "Rear Right")
        )
        val peers = truth.map { t ->
            AcousticTrilateration.PeerGeometryInput(
                deviceId = t.id,
                name = t.id,
                distanceM = kotlin.math.hypot(t.x, t.y),
                distLM = kotlin.math.hypot(t.x + b / 2.0, t.y),
                distRM = kotlin.math.hypot(t.x - b / 2.0, t.y)
            )
        }
        val edges = mutableListOf<AcousticTrilateration.PairwiseEdge>()
        for (i in truth.indices) {
            for (j in i + 1 until truth.size) {
                edges.add(
                    AcousticTrilateration.PairwiseEdge(
                        truth[i].id,
                        truth[j].id,
                        kotlin.math.hypot(truth[i].x - truth[j].x, truth[i].y - truth[j].y)
                    )
                )
            }
        }
        val solved = AcousticTrilateration.solveSpatialLayout2D(
            hostId = "local-android",
            peers = peers,
            pairwiseDistances = edges,
            hostOrientation = "landscape"
        )
        assertTrue(solved.solvedByTrilateration)
        assertEquals(5, solved.anchorCount)
        assertEquals(6, solved.pairwiseCount)
        assertTrue("Expected < 2 cm RMS, got ${solved.rmsErrorCm}", solved.rmsErrorCm < 2.0)
        for (t in truth) {
            val p = solved.positions.first { it.deviceId == t.id }
            val errM = kotlin.math.hypot(p.xMeters - t.x, p.yMeters - t.y)
            assertTrue("Expected ${t.id} within 15cm, got err=$errM", errM <= 0.15)
            assertEquals(t.role, p.role)
        }
    }
}
