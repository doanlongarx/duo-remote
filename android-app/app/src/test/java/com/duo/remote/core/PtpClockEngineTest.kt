package com.duo.remote.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class PtpClockEngineTest {

    @Test
    fun recoversFromCpuDozeClockStepAfter3CleanConsensusSamples() {
        val ptp = PtpClockEngine()
        var t = 1_000_000L
        val baseOffset = 50_000_000L

        // Lock cleanly onto initial offset with 10 low-RTT samples
        for (i in 0 until 10) {
            ptp.recordSampleForTest(t, baseOffset, 2_000L)
            t += 650_000L
        }
        assertTrue(ptp.stats.locked)
        assertTrue(abs(ptp.stats.offsetUs - baseOffset) <= 500L)

        // Single isolated +162ms spike must be rejected (no false jump)
        ptp.recordSampleForTest(t, baseOffset + 162_800L, 2_200L)
        t += 650_000L
        assertTrue(abs(ptp.stats.offsetUs - baseOffset) <= 500L)

        // Normal sample clears pending step
        ptp.recordSampleForTest(t, baseOffset, 2_000L)
        t += 650_000L
        assertTrue(abs(ptp.stats.offsetUs - baseOffset) <= 500L)

        // Real CPU Doze step (+162.8ms persistent across 3 clean samples) MUST recover cleanly
        val newOffset = baseOffset + 162_800L
        ptp.recordSampleForTest(t, newOffset, 2_100L)
        t += 25_000L
        ptp.recordSampleForTest(t, newOffset + 200L, 2_300L)
        t += 25_000L
        ptp.recordSampleForTest(t, newOffset - 150L, 1_900L)

        assertTrue(
            "Expected PTP to recover to ~${newOffset}us after 3 consensus samples, got ${ptp.stats.offsetUs}us",
            abs(ptp.stats.offsetUs - newOffset) <= 1_000L
        )
        assertEquals(0, ptp.stats.skewPpm)
    }

    @Test
    fun wifiJitterOverShortWindowNeverInducesRunawaySkewPpm() {
        val ptp = PtpClockEngine()
        var t = 5_000_000L
        val baseOffset = 10_000_000L
        val jitterPattern = longArrayOf(0, 4200, -3500, 1200, 5000, -2800, 3900, -4100, 2500, -1500, 4800, -3200)
        val rttPattern = longArrayOf(2100, 11000, 9500, 3200, 12500, 8200, 10400, 11800, 5400, 2400, 13000, 9000)

        // Simulate 16 seconds of noisy Wi-Fi (like MNA-AL00 with 11ms RTT)
        for (i in 0 until 24) {
            val idx = i % jitterPattern.size
            ptp.recordSampleForTest(t, baseOffset + jitterPattern[idx], rttPattern[idx])
            t += 650_000L
        }

        // Over <45s span, skewPpm must remain 0 (no runaway +500/+1500 ppm!)
        assertEquals(0, ptp.stats.skewPpm)
        // Min-RTT NTP filter must keep offset anchored close to the low-RTT samples (within ±1.5ms)
        assertTrue(
            "Expected min-RTT filtered offset within 1500us of true offset, got diff=${ptp.stats.offsetUs - baseOffset}us",
            abs(ptp.stats.offsetUs - baseOffset) <= 1_500L
        )

        // Even after 60s with realistic 30ppm drift, skewPpm is bounded within ±80ppm
        t += 60_000_000L
        ptp.recordSampleForTest(t, baseOffset + 1_800L, 2_000L)
        assertTrue(abs(ptp.stats.skewPpm) <= 80)
    }
}
