package com.duo.remote.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class H264CodecSupportTest {

    @Test
    fun fitAspectAlignedPreserves16x9OnMiBoxTv() {
        // 1920x1080 capped to 1280 -> 1280x720 (exact 16:9, ZERO vertical stretch!)
        val (w1, h1) = H264CodecSupport.fitAspectAligned(1920, 1080, maxLong = 1280, alignment = 16)
        assertEquals(1280, w1)
        assertEquals(720, h1)
        assertEquals(0, w1 % 16)
        assertEquals(0, h1 % 16)

        // 1600x896 capped to 1280 -> 1280x720 (NOT 1280x896!)
        val (w2, h2) = H264CodecSupport.fitAspectAligned(1600, 896, maxLong = 1280, alignment = 16)
        assertEquals(1280, w2)
        assertEquals(720, h2)
        val aspectErr = abs((w2.toDouble() / h2.toDouble()) - (1920.0 / 1080.0))
        assertTrue("Expected < 2% aspect error, got $aspectErr", aspectErr < 0.02)
    }

    @Test
    fun fitAspectAlignedPreserves10x16PortraitAndLandscapeOnMiPad5() {
        // MiPad 5 portrait 1600x2560 capped to 1280 -> 800x1280 (exact 10:16, NOT 992x1280!)
        val (wp, hp) = H264CodecSupport.fitAspectAligned(1600, 2560, maxLong = 1280, alignment = 16)
        assertEquals(800, wp)
        assertEquals(1280, hp)

        // MiPad 5 landscape 2560x1600 capped to 1280 -> 1280x800 (exact 16:10)
        val (wl, hl) = H264CodecSupport.fitAspectAligned(2560, 1600, maxLong = 1280, alignment = 16)
        assertEquals(1280, wl)
        assertEquals(800, hl)
    }
}
