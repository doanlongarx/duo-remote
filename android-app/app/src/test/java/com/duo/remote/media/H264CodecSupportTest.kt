package com.duo.remote.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

class H264CodecSupportTest {

    @Test
    fun fitAspectAlignedPreserves16x9OnMiBoxTv() {
        val (w1, h1) = H264CodecSupport.fitAspectAligned(1920, 1080, maxLong = 1280, alignment = 16)
        assertEquals(1280, w1)
        assertEquals(720, h1)

        val (w2, h2) = H264CodecSupport.fitAspectAligned(1600, 896, maxLong = 1280, alignment = 16)
        assertEquals(1280, w2)
        assertEquals(720, h2)
    }

    @Test
    fun fitAspectAlignedPreservesAllRealWorldDevicesAndAspectRatios() {
        val matrix = listOf(
            "MiBox 16:9" to (1920 to 1080),
            "HTC 5G Hub 16:9" to (2560 to 1440),
            "MiPad 5 Portrait 10:16" to (1600 to 2560),
            "MiPad 5 Landscape 16:10" to (2560 to 1600),
            "Huawei P60 Pro Portrait 9:20" to (1220 to 2700),
            "Huawei P60 Pro Landscape 20:9" to (2700 to 1220),
            "Phone 20:9" to (1080 to 2400),
            "Phone 19.5:9" to (1080 to 2340),
            "Laptop 1366x768" to (1366 to 768),
            "Tablet 4:3" to (2048 to 1536),
            "Tablet 3:4" to (1536 to 2048),
            "Foldable Inner 5:6" to (1812 to 2176),
            "Square 1:1" to (1080 to 1080),
            "Ultrawide 21:9" to (2560 to 1080),
            "Super Ultrawide 32:9" to (3840 to 1080),
            "4K UHD 16:9" to (3840 to 2160)
        )
        val caps = listOf(854, 1280, 1600, 1920, 2560, 3840)

        for ((label, dims) in matrix) {
            val (srcW, srcH) = dims
            val srcAspect = srcW.toDouble() / srcH.toDouble()
            for (cap in caps) {
                val (w, h) = H264CodecSupport.fitAspectAligned(srcW, srcH, maxLong = cap, alignment = 16)
                assertEquals("$label cap=$cap width not 16px aligned: $w", 0, w % 16)
                assertEquals("$label cap=$cap height not 16px aligned: $h", 0, h % 16)
                assertEquals(
                    "$label cap=$cap orientation flipped: ${srcW}x${srcH} -> ${w}x${h}",
                    srcW >= srcH,
                    w >= h
                )
                val outAspect = w.toDouble() / h.toDouble()
                val relErr = abs(outAspect - srcAspect) / srcAspect
                assertTrue(
                    "$label cap=$cap aspect distortion ${(relErr * 100)}% (${srcW}x${srcH} -> ${w}x${h})",
                    relErr < 0.03
                )
            }
        }
    }

    @Test
    fun activeScreenEncoderGuardEnforcesSingleEncoderAtATime() {
        val stopsA = AtomicInteger(0)
        val stopsB = AtomicInteger(0)
        val tokenA = Any()
        val tokenB = Any()

        ActiveScreenEncoderGuard.claim(tokenA) { stopsA.incrementAndGet() }
        assertEquals(0, stopsA.get())

        // Claiming with encoder B MUST stop encoder A immediately!
        ActiveScreenEncoderGuard.claim(tokenB) { stopsB.incrementAndGet() }
        assertEquals(1, stopsA.get())
        assertEquals(0, stopsB.get())

        // Releasing A after B took over must NOT disturb B
        ActiveScreenEncoderGuard.release(tokenA)
        ActiveScreenEncoderGuard.release(tokenB)
        assertEquals(0, stopsB.get())
    }

    @Test
    fun midStreamStallRecoveryTriggersOnlyAfterSustainedZeroOutputFreeze() {
        // Before any frame rendered, startup watchdog handles it (not mid-stream watchdog)
        assertFalse(
            H264CodecSupport.shouldTriggerMidStreamStallRecovery(
                framesRenderedSinceInit = 0,
                packetsFedSinceLastRender = 10,
                firstFedWithoutRenderMs = 1000L,
                nowMs = 5000L
            )
        )
        // Normal low-motion desktop (only 2 packets fed over 3s) -> must NOT trigger false reset
        assertFalse(
            H264CodecSupport.shouldTriggerMidStreamStallRecovery(
                framesRenderedSinceInit = 25,
                packetsFedSinceLastRender = 2,
                firstFedWithoutRenderMs = 1000L,
                nowMs = 5000L
            )
        )
        // Active burst still within < 2.6s -> must NOT trigger prematurely
        assertFalse(
            H264CodecSupport.shouldTriggerMidStreamStallRecovery(
                framesRenderedSinceInit = 25,
                packetsFedSinceLastRender = 12,
                firstFedWithoutRenderMs = 3000L,
                nowMs = 5000L
            )
        )
        // Real freeze: >= 6 packets fed over >= 2.6s with 0 rendered output -> MUST recover!
        assertTrue(
            H264CodecSupport.shouldTriggerMidStreamStallRecovery(
                framesRenderedSinceInit = 25,
                packetsFedSinceLastRender = 6,
                firstFedWithoutRenderMs = 1000L,
                nowMs = 3600L
            )
        )
    }

    @Test
    fun hasSpsPpsChangedDetectsMidStreamCodecConfigSwitch() {
        val cfgA = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xe0.toByte(), 0x2a, 0, 0, 0, 1, 0x68, 0xce.toByte())
        val cfgASame = cfgA.copyOf()
        val cfgB = byteArrayOf(0, 0, 0, 1, 0x67, 0x4d, 0x00, 0x33, 0, 0, 0, 1, 0x68, 0xce.toByte())

        assertFalse(H264CodecSupport.hasSpsPpsChanged(null, cfgA))
        assertFalse(H264CodecSupport.hasSpsPpsChanged(cfgA, null))
        assertFalse(H264CodecSupport.hasSpsPpsChanged(cfgA, cfgASame))
        assertTrue(H264CodecSupport.hasSpsPpsChanged(cfgA, cfgB))
    }
}
