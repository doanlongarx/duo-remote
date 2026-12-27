package com.duo.remote.ui

import kotlin.math.hypot

data class TrackpadCursorPoint(
    val nx: Float,
    val ny: Float,
    val viewX: Float,
    val viewY: Float
)

/**
 * Ergonomic Trackpad pointer mapper for Android -> Windows control.
 *
 * Places the Windows mouse cursor DIAGONALLY UP-LEFT relative to the touched finger so the
 * fingertip never obscures the cursor tip, while smoothly ramping near the bottom/right edges
 * so 100% of the Windows screen (taskbar, clock, scrollbars, corners) remains effortlessly reachable.
 */
object WindowsTrackpadMapper {
    const val OFFSET_LEFT_DP = 38f
    const val OFFSET_UP_DP = 46f
    private const val MAX_OFFSET_X_FRAC = 0.14f
    private const val MAX_OFFSET_Y_FRAC = 0.16f
    const val AIM_STABILIZE_WINDOW_MS = 900L
    const val AIM_STABILIZE_RADIUS_DP = 36f

    internal fun mapAxis(pos: Float, size: Float, offset: Float): Float {
        val safeSize = size.coerceAtLeast(1f)
        val clampedPos = pos.coerceIn(0f, safeSize)
        val safeOffset = offset.coerceIn(0f, safeSize * 0.25f)
        val rampStart = (safeSize - 2f * safeOffset).coerceAtLeast(safeOffset)
        return if (clampedPos <= rampStart) {
            (clampedPos - safeOffset).coerceIn(0f, safeSize)
        } else {
            val rampSpan = (safeSize - rampStart).coerceAtLeast(1f)
            val t = ((clampedPos - rampStart) / rampSpan).coerceIn(0f, 1f)
            val startVal = (rampStart - safeOffset).coerceIn(0f, safeSize)
            (startVal + t * (safeSize - startVal)).coerceIn(0f, safeSize)
        }
    }

    fun mapFingerToCursor(
        fingerX: Float,
        fingerY: Float,
        rectLeft: Float,
        rectTop: Float,
        rectWidth: Float,
        rectHeight: Float,
        density: Float
    ): TrackpadCursorPoint {
        val safeW = rectWidth.coerceAtLeast(1f)
        val safeH = rectHeight.coerceAtLeast(1f)
        val safeDensity = density.coerceAtLeast(1f)
        val offX = minOf(OFFSET_LEFT_DP * safeDensity, safeW * MAX_OFFSET_X_FRAC)
        val offY = minOf(OFFSET_UP_DP * safeDensity, safeH * MAX_OFFSET_Y_FRAC)
        val localX = fingerX - rectLeft
        val localY = fingerY - rectTop
        val cursorLocalX = mapAxis(localX, safeW, offX)
        val cursorLocalY = mapAxis(localY, safeH, offY)
        return TrackpadCursorPoint(
            nx = (cursorLocalX / safeW).coerceIn(0f, 1f),
            ny = (cursorLocalY / safeH).coerceIn(0f, 1f),
            viewX = rectLeft + cursorLocalX,
            viewY = rectTop + cursorLocalY
        )
    }

    fun shouldHoldAimedCursor(
        downX: Float,
        downY: Float,
        lastLiftX: Float,
        lastLiftY: Float,
        elapsedSinceLiftMs: Long,
        density: Float
    ): Boolean {
        if (elapsedSinceLiftMs !in 0L..AIM_STABILIZE_WINDOW_MS) return false
        val radiusPx = AIM_STABILIZE_RADIUS_DP * density.coerceAtLeast(1f)
        return hypot((downX - lastLiftX).toDouble(), (downY - lastLiftY).toDouble()) <= radiusPx
    }
}
