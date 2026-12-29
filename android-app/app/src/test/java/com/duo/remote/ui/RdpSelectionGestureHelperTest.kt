package com.duo.remote.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RdpSelectionGestureHelperTest {

    @Test
    fun shouldLongPressSelectWordTriggersOnIBeamOrActiveTextEntry() {
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = true, keyboardOpen = false, remoteInputActive = false))
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = true, remoteInputActive = false))
        assertTrue(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = false, remoteInputActive = true))
        assertFalse(RdpSelectionGestureHelper.shouldLongPressSelectWord(pointerIsIBeam = false, keyboardOpen = false, remoteInputActive = false))
    }

    @Test
    fun buildNormalizedWordSelectionSpreadsLeftAndRightHandlesCleanly() {
        val sel = RdpSelectionGestureHelper.buildNormalizedWordSelection(
            centerNx = 0.5f,
            centerNy = 0.4f,
            drawWidthPx = 1220f,
            density = 3.25f
        )
        assertTrue(sel.isSingleWordOrigin)
        assertTrue(sel.showHandles)
        assertTrue(sel.startNx < 0.5f)
        assertTrue(sel.endNx > 0.5f)
        assertEquals(0.4f, sel.startNy, 0.001f)
        assertEquals(0.4f, sel.endNy, 0.001f)

        // Near left edge must stay safely inside [0.005, 0.995]
        val edge = RdpSelectionGestureHelper.buildNormalizedWordSelection(
            centerNx = 0.002f,
            centerNy = 0.999f,
            drawWidthPx = 1080f,
            density = 3.0f
        )
        assertTrue(edge.startNx >= 0.005f)
        assertTrue(edge.endNx <= 0.995f)
        assertTrue(edge.startNy <= 0.99f)
    }

    @Test
    fun normalizeNormalizedSelectionOrderSwapsReversedSingleLineAndMultiLine() {
        val sameLineReversed = DuoNormalizedTextSelection(
            startNx = 0.72f, startNy = 0.40f,
            endNx = 0.28f, endNy = 0.405f,
            isSingleWordOrigin = true
        )
        val norm1 = RdpSelectionGestureHelper.normalizeNormalizedSelectionOrder(sameLineReversed, drawHeightPx = 1000f, density = 3f)
        assertEquals(0.28f, norm1.startNx, 0.0001f)
        assertEquals(0.72f, norm1.endNx, 0.0001f)
        assertFalse(norm1.isSingleWordOrigin)

        val multiLineReversed = DuoNormalizedTextSelection(
            startNx = 0.20f, startNy = 0.70f,
            endNx = 0.80f, endNy = 0.30f
        )
        val norm2 = RdpSelectionGestureHelper.normalizeNormalizedSelectionOrder(multiLineReversed, drawHeightPx = 1000f, density = 3f)
        assertEquals(0.30f, norm2.startNy, 0.0001f)
        assertEquals(0.70f, norm2.endNy, 0.0001f)
        assertEquals(0.80f, norm2.startNx, 0.0001f)
        assertEquals(0.20f, norm2.endNx, 0.0001f)
    }

    @Test
    fun projectNormalizedToStageTracksZoomPanAndKeyboardLiftAccurately() {
        // Centered unzoomed letterboxed 1920x1080 inside 1220x2700 portrait stage -> drawW=1220, drawH=686
        val (cx, cy) = RdpSelectionGestureHelper.projectNormalizedToStage(
            nx = 0.5f, ny = 0.5f,
            stageW = 1220f, stageH = 2700f,
            drawW = 1220f, drawH = 686f,
            panX = 0f, panY = 0f, stageLiftPx = 0f
        )
        assertEquals(610f, cx, 0.01f)
        assertEquals(1350f, cy, 0.01f)

        // Zoomed 2x + panned + lifted by virtual keyboard 300px
        val (zx, zy) = RdpSelectionGestureHelper.projectNormalizedToStage(
            nx = 0.25f, ny = 0.5f,
            stageW = 1220f, stageH = 2700f,
            drawW = 2440f, drawH = 1372f,
            panX = 120f, panY = -80f, stageLiftPx = 300f
        )
        // originX = (1220 - 2440)/2 + 120 = -490; + 0.25*2440 = 120
        // originY = (2700 - 1372)/2 - 80 - 300 = 284; + 0.5*1372 = 970
        assertEquals(120f, zx, 0.01f)
        assertEquals(970f, zy, 0.01f)
    }
}
