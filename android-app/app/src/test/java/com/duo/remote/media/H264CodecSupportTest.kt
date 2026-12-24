package com.duo.remote.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class H264CodecSupportTest {

    @Test
    fun `extractSpsPps extracts SPS and PPS from combined SPS+PPS+IDR keyframe`() {
        val sps = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0xE0.toByte(), 0x2A, 0x99.toByte())
        val pps = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val idr = byteArrayOf(0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21, 0x43)
        val combined = sps + pps + idr

        val parsed = H264CodecSupport.extractSpsPps(combined)
        assertNotNull(parsed.sps)
        assertNotNull(parsed.pps)
        assertNotNull(parsed.combined)
        assertArrayEquals(sps, parsed.sps)
        assertArrayEquals(pps, parsed.pps)
        assertArrayEquals(sps + pps, parsed.combined)
        assertTrue(H264CodecSupport.containsIdr(combined))
        assertTrue(H264CodecSupport.containsSpsOrPps(combined))
        assertFalse(H264CodecSupport.containsIdr(sps + pps))
    }

    @Test
    fun `fitAspectAligned aligns every odd and portrait resolution to 16px macroblocks`() {
        val cases = listOf(
            Triple(1366, 768, 1920),   // Common Windows laptop
            Triple(1080, 2340, 1600),  // Tall portrait Android phone (Huawei/Xiaomi)
            Triple(640, 1138, 1280),   // Portrait tablet/phone scaled
            Triple(3440, 1440, 2560),  // Ultrawide monitor
            Triple(3840, 2160, 1920),  // 4K -> 1080p
            Triple(2560, 1600, 1600)   // Xiaomi Pad / 16:10 tablet
        )
        for ((srcW, srcH, maxLong) in cases) {
            val (w, h) = H264CodecSupport.fitAspectAligned(srcW, srcH, maxLong, alignment = 16)
            assertEquals("Width $w from ${srcW}x$srcH must be 16-aligned", 0, w % 16)
            assertEquals("Height $h from ${srcW}x$srcH must be 16-aligned", 0, h % 16)
            assertTrue("Longest edge must be <= $maxLong", maxOf(w, h) <= maxLong)
            val srcAspect = srcW.toDouble() / srcH.toDouble()
            val outAspect = w.toDouble() / h.toDouble()
            val relErr = kotlin.math.abs(srcAspect - outAspect) / srcAspect
            assertTrue("Aspect ratio drift $relErr too high for ${srcW}x$srcH -> ${w}x$h", relErr < 0.04)
        }
    }
}
