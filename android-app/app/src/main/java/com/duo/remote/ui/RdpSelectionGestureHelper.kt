package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure, unit-testable gesture & positioning logic for finger text-selection (bôi đen)
 * and floating Copy/Cut/Paste action bar in Embedded Windows RDP mode.
 */
object RdpSelectionGestureHelper {
    const val LONG_PRESS_ARM_MS = 380L
    const val TAP_AND_DRAG_WINDOW_MS = 380L
    const val MULTI_TAP_WINDOW_MS = 340L

    data class MultiTapResolution(
        val clickX: Int,
        val clickY: Int,
        val tapCount: Int,
        val isWordOrLineSelection: Boolean
    )

    fun dragThresholdPx(afterLongPress: Boolean, density: Float): Float {
        val d = density.coerceIn(1f, 5f)
        return if (afterLongPress) {
            (4.5f * d).coerceIn(8f, 16f)
        } else {
            (5.5f * d).coerceIn(11f, 20f)
        }
    }

    fun shouldStartDrag(distancePx: Float, afterLongPress: Boolean, density: Float): Boolean =
        distancePx >= dragThresholdPx(afterLongPress, density)

    fun isTapAndDragWindow(elapsedSinceLastTapMs: Long): Boolean =
        elapsedSinceLastTapMs in 1L..TAP_AND_DRAG_WINDOW_MS

    fun shouldShowSelectionBarAfterDrag(dragDistancePx: Float, density: Float): Boolean {
        val minSelectionPx = (10f * density.coerceIn(1f, 5f)).coerceIn(16f, 44f)
        return dragDistancePx >= minSelectionPx
    }

    /**
     * Resolves rapid consecutive finger taps so tap #2 sends a SINGLE click at tap #1's exact
     * remote coordinates (true Windows Double-Click = select word, NOT 3 clicks!), and tap #3
     * sends a 3rd click at the exact same coordinates (true Windows Triple-Click = select line).
     */
    fun resolveMultiTap(
        tapViewX: Float,
        tapViewY: Float,
        remoteX: Int,
        remoteY: Int,
        nowMs: Long,
        lastTapMs: Long,
        lastTapViewX: Float,
        lastTapViewY: Float,
        lastTapRemoteX: Int,
        lastTapRemoteY: Int,
        prevTapCount: Int,
        density: Float
    ): MultiTapResolution {
        val maxSlopPx = (18f * density.coerceIn(1f, 5f)).coerceIn(36f, 72f)
        val elapsed = nowMs - lastTapMs
        val deltaPx = hypot((tapViewX - lastTapViewX).toDouble(), (tapViewY - lastTapViewY).toDouble()).toFloat()
        val sameSpot = lastTapMs > 0L && lastTapRemoteX >= 0 && lastTapRemoteY >= 0 &&
            elapsed in 1L..MULTI_TAP_WINDOW_MS && deltaPx <= maxSlopPx
        return if (sameSpot) {
            val nextCount = if (prevTapCount >= 3) 1 else (prevTapCount + 1)
            MultiTapResolution(
                clickX = lastTapRemoteX,
                clickY = lastTapRemoteY,
                tapCount = nextCount,
                isWordOrLineSelection = nextCount >= 2
            )
        } else {
            MultiTapResolution(
                clickX = remoteX,
                clickY = remoteY,
                tapCount = 1,
                isWordOrLineSelection = false
            )
        }
    }

    /**
     * Computes clamped top-left IntOffset (in px) for the floating Copy/Cut/Paste bar
     * positioned cleanly above the selected text (or below if near the top edge/HUD).
     */
    fun computeFloatingBarOffsetPx(
        anchorScreenX: Float,
        anchorScreenY: Float,
        viewportW: Float,
        viewportH: Float,
        barWidthPx: Float,
        barHeightPx: Float,
        density: Float
    ): Pair<Int, Int> {
        val d = density.coerceIn(1f, 5f)
        val marginX = 12f * d
        val topSafe = 54f * d
        val bottomSafe = (viewportH - barHeightPx - 14f * d).coerceAtLeast(topSafe)
        val gap = 34f * d
        val x = (anchorScreenX - barWidthPx / 2f)
            .coerceIn(marginX, (viewportW - barWidthPx - marginX).coerceAtLeast(marginX))
        val preferredAbove = anchorScreenY - barHeightPx - gap
        val y = if (preferredAbove >= topSafe) {
            preferredAbove.coerceAtMost(bottomSafe)
        } else {
            (anchorScreenY + gap * 0.85f).coerceIn(topSafe, bottomSafe)
        }
        return x.roundToInt() to y.roundToInt()
    }
}

@Composable
fun RdpDragSelectionIndicatorPill(
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xE0141418))
            .border(1.dp, DuoColors.Accent.copy(alpha = 0.78f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(DuoColors.Accent)
        )
        Text(
            text = "Đang bôi đen · Thả tay để Sao chép / Cắt",
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1
        )
    }
}

@Composable
fun RdpFloatingSelectionActionBar(
    offsetX: Int,
    offsetY: Int,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .offset { IntOffset(offsetX, offsetY) }
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xF217171C))
            .border(1.dp, DuoColors.Accent.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        SelectionBarChip(Icons.Outlined.ContentCopy, "Chép", accent = true, onClick = onCopy)
        SelectionBarChip(Icons.Outlined.ContentCut, "Cắt", accent = false, onClick = onCut)
        SelectionBarChip(Icons.Outlined.ContentPaste, "Dán", accent = false, onClick = onPaste)
        SelectionBarChip(Icons.Outlined.SelectAll, "Chọn hết", accent = false, onClick = onSelectAll)
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(CircleShape)
                .background(Color(0xFF28282F))
                .duoInteractive(CircleShape) { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Đóng thanh chọn",
                tint = Color(0xFFB5B5BE),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@Composable
private fun SelectionBarChip(
    icon: ImageVector,
    label: String,
    accent: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (accent) DuoColors.Accent else Color(0xFF26262D))
            .duoInteractive(RoundedCornerShape(10.dp)) { onClick() }
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (accent) DuoColors.OnAccent else Color.White,
            modifier = Modifier.size(13.dp)
        )
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (accent) DuoColors.OnAccent else Color.White,
            maxLines = 1,
            softWrap = false
        )
    }
}
