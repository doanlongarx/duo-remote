package com.duo.remote.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowsTrackpadMapperTest {

    @Test
    fun cursorIsOffsetDiagonallyUpLeftInMainArea() {
        val density = 3.0f
        val viewW = 2400f
        val viewH = 1200f
        val fingerX = 1200f
        val fingerY = 600f

        val pt = WindowsTrackpadMapper.mapFingerToCursor(
            fingerX = fingerX,
            fingerY = fingerY,
            rectLeft = 0f,
            rectTop = 0f,
            rectWidth = viewW,
            rectHeight = viewH,
            density = density
        )

        val expectedOffX = WindowsTrackpadMapper.OFFSET_LEFT_DP * density // 114 px
        val expectedOffY = WindowsTrackpadMapper.OFFSET_UP_DP * density   // 138 px
        assertTrue("Cursor X must be strictly left of finger", pt.viewX < fingerX)
        assertTrue("Cursor Y must be strictly above finger", pt.viewY < fingerY)
        assertEquals(fingerX - expectedOffX, pt.viewX, 0.5f)
        assertEquals(fingerY - expectedOffY, pt.viewY, 0.5f)
    }

    @Test
    fun bottomRightCornerAndTaskbarAreFullyReachableAndMonotonic() {
        val density = 3.0f
        val viewW = 2400f
        val viewH = 1200f

        var prevX = -1f
        var prevY = -1f
        for (step in 0..100) {
            val fx = viewW * (step / 100f)
            val fy = viewH * (step / 100f)
            val pt = WindowsTrackpadMapper.mapFingerToCursor(fx, fy, 0f, 0f, viewW, viewH, density)
            assertTrue("Monotonic X at step $step", pt.viewX >= prevX - 0.001f)
            assertTrue("Monotonic Y at step $step", pt.viewY >= prevY - 0.001f)
            if (step in 10..99) {
                assertTrue("Cursor stays left of finger at step $step", pt.viewX < fx)
                assertTrue("Cursor stays above finger at step $step", pt.viewY < fy)
            }
            prevX = pt.viewX
            prevY = pt.viewY
        }

        val br = WindowsTrackpadMapper.mapFingerToCursor(viewW, viewH, 0f, 0f, viewW, viewH, density)
        assertEquals(1f, br.nx, 0.0001f)
        assertEquals(1f, br.ny, 0.0001f)

        val tl = WindowsTrackpadMapper.mapFingerToCursor(0f, 0f, 0f, 0f, viewW, viewH, density)
        assertEquals(0f, tl.nx, 0.0001f)
        assertEquals(0f, tl.ny, 0.0001f)
    }

    @Test
    fun aimStabilizationHoldsCursorForImmediateClickAfterLift() {
        assertTrue(
            WindowsTrackpadMapper.shouldHoldAimedCursor(
                downX = 505f, downY = 408f,
                lastLiftX = 500f, lastLiftY = 400f,
                elapsedSinceLiftMs = 250L,
                density = 3f
            )
        )
        assertFalse(
            WindowsTrackpadMapper.shouldHoldAimedCursor(
                downX = 900f, downY = 400f,
                lastLiftX = 500f, lastLiftY = 400f,
                elapsedSinceLiftMs = 250L,
                density = 3f
            )
        )
        assertFalse(
            WindowsTrackpadMapper.shouldHoldAimedCursor(
                downX = 500f, downY = 400f,
                lastLiftX = 500f, lastLiftY = 400f,
                elapsedSinceLiftMs = 1500L,
                density = 3f
            )
        )
    }
}
