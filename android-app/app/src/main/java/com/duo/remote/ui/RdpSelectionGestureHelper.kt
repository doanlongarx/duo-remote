package com.duo.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Tracks an active Android-style text selection on Windows RDP (with start/end teardrop handles
 * in view coordinates and exact remote Windows pixel anchors).
 */
data class RdpTextSelectionOverlayState(
    val startViewX: Float,
    val startViewY: Float,
    val endViewX: Float,
    val endViewY: Float,
    val startRx: Int,
    val startRy: Int,
    val endRx: Int,
    val endRy: Int,
    val isSingleWordOrigin: Boolean = false,
    val showHandles: Boolean = true,
    val activeDraggingHandle: Boolean = false
)

/**
 * Resolution- and zoom-invariant normalized [0..1] text selection state for DUO Windows mode
 * (stays pixel-aligned across pinch zoom, portrait auto-zoom, and virtual keyboard lift!).
 */
data class DuoNormalizedTextSelection(
    val startNx: Float,
    val startNy: Float,
    val endNx: Float,
    val endNy: Float,
    val isSingleWordOrigin: Boolean = false,
    val showHandles: Boolean = true,
    val activeDraggingHandle: Boolean = false
)

/**
 * Pure, unit-testable gesture & positioning logic for Android-style long-press word highlighting,
 * teardrop drag handles (giọt nước kéo đầu/cuối bôi đen), and floating Copy/Cut/Paste bar in RDP.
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
     * Returns true when a long-press at the cursor should immediately highlight the word under the
     * finger (Android-style Double-Click-and-Hold) instead of waiting for right-click on an icon.
     */
    fun shouldLongPressSelectWord(
        pointerIsIBeam: Boolean,
        keyboardOpen: Boolean,
        remoteInputActive: Boolean
    ): Boolean = pointerIsIBeam || keyboardOpen || remoteInputActive

    /**
     * Computes clean initial left/right teardrop handle coordinates around a single long-pressed
     * or double-tapped word so both handles sit comfortably separated below the word without overlap.
     */
    fun buildWordSelectionHandles(
        centerViewX: Float,
        centerViewY: Float,
        viewportW: Float,
        density: Float
    ): Pair<Pair<Float, Float>, Pair<Float, Float>> {
        val halfSpread = (14f * density.coerceIn(1f, 5f)).coerceIn(22f, 56f)
        val margin = (8f * density.coerceIn(1f, 5f)).coerceIn(10f, 32f)
        val maxW = viewportW.coerceAtLeast(margin * 2f + 1f)
        val lx = (centerViewX - halfSpread).coerceIn(margin, maxW - margin)
        val rx = (centerViewX + halfSpread).coerceIn(margin, maxW - margin)
        return (lx to centerViewY) to (rx to centerViewY)
    }

    /**
     * Ensures start handle always precedes end handle in reading order (top-to-bottom, left-to-right)
     * whenever the user drags a handle backwards across the anchor.
     */
    fun normalizeSelectionOrder(state: RdpTextSelectionOverlayState, lineTolerancePx: Float): RdpTextSelectionOverlayState {
        val sameLine = abs(state.startViewY - state.endViewY) <= lineTolerancePx
        val inverted = if (sameLine) state.startViewX > state.endViewX else state.startViewY > state.endViewY
        return if (inverted) {
            state.copy(
                startViewX = state.endViewX,
                startViewY = state.endViewY,
                endViewX = state.startViewX,
                endViewY = state.startViewY,
                startRx = state.endRx,
                startRy = state.endRy,
                endRx = state.startRx,
                endRy = state.startRy,
                isSingleWordOrigin = false
            )
        } else {
            state
        }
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
     * Builds cleanly separated normalized [0..1] start/end teardrop coordinates around a single
     * long-pressed or double-tapped word in DUO Windows mode.
     */
    fun buildNormalizedWordSelection(
        centerNx: Float,
        centerNy: Float,
        drawWidthPx: Float,
        density: Float
    ): DuoNormalizedTextSelection {
        val safeW = drawWidthPx.coerceAtLeast(1f)
        val halfSpreadPx = (14f * density.coerceIn(1f, 5f)).coerceIn(22f, 56f)
        val halfSpreadNorm = (halfSpreadPx / safeW).coerceIn(0.008f, 0.12f)
        val cy = centerNy.coerceIn(0.01f, 0.99f)
        val lx = (centerNx - halfSpreadNorm).coerceIn(0.005f, 0.995f)
        val rx = (centerNx + halfSpreadNorm).coerceIn(0.005f, 0.995f)
        return DuoNormalizedTextSelection(
            startNx = lx,
            startNy = cy,
            endNx = rx,
            endNy = cy,
            isSingleWordOrigin = true,
            showHandles = true
        )
    }

    /**
     * Keeps start handle before end handle in reading order (top-to-bottom, left-to-right) in normalized [0..1] space.
     */
    fun normalizeNormalizedSelectionOrder(
        sel: DuoNormalizedTextSelection,
        drawHeightPx: Float,
        density: Float
    ): DuoNormalizedTextSelection {
        val lineTolNorm = ((22f * density.coerceIn(1f, 5f)) / drawHeightPx.coerceAtLeast(1f)).coerceIn(0.01f, 0.12f)
        val sameLine = abs(sel.startNy - sel.endNy) <= lineTolNorm
        val inverted = if (sameLine) sel.startNx > sel.endNx else sel.startNy > sel.endNy
        return if (inverted) {
            sel.copy(
                startNx = sel.endNx,
                startNy = sel.endNy,
                endNx = sel.startNx,
                endNy = sel.startNy,
                isSingleWordOrigin = false
            )
        } else {
            sel
        }
    }

    /**
     * Projects a normalized Windows coordinate (nx, ny) into stage-local px coordinates inside
     * DisplayScreen's BoxWithConstraints (accounting for zoom, pan, and virtual keyboard lift).
     */
    fun projectNormalizedToStage(
        nx: Float,
        ny: Float,
        stageW: Float,
        stageH: Float,
        drawW: Float,
        drawH: Float,
        panX: Float,
        panY: Float,
        stageLiftPx: Float
    ): Pair<Float, Float> {
        val originX = (stageW - drawW) / 2f + panX
        val originY = (stageH - drawH) / 2f + panY - stageLiftPx
        return (originX + nx.coerceIn(0f, 1f) * drawW) to (originY + ny.coerceIn(0f, 1f) * drawH)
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
            (anchorScreenY + 46f * d).coerceIn(topSafe, bottomSafe)
        }
        return x.roundToInt() to y.roundToInt()
    }
}

@Composable
fun RdpDragSelectionIndicatorPill(
    label: String = "Đang bôi đen · Kéo để mở rộng hoặc thả tay",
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
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White,
            maxLines = 1
        )
    }
}

/**
 * Authentic Android-style Left & Right Teardrop Selection Handles (giọt nước kéo đầu/cuối bôi đen).
 * Positioned just BELOW the selected Windows text baseline so the user's thumb NEVER blocks
 * the characters while dragging to expand or shrink the highlight!
 */
@Composable
fun RdpSelectionHandlesOverlay(
    selection: RdpTextSelectionOverlayState,
    imeShiftPx: Float,
    onHandleDragStart: (isStartHandle: Boolean) -> Unit,
    onHandleDragDelta: (isStartHandle: Boolean, dx: Float, dy: Float) -> Unit,
    onHandleDragEnd: (isStartHandle: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (!selection.showHandles) return
    val density = LocalDensity.current
    val hitSizePx = with(density) { 40.dp.toPx() }
    val tipOffsetYPx = with(density) { 4.dp.toPx() }

    Box(modifier = modifier.fillMaxSize()) {
        RdpTeardropHandle(
            isStartHandle = true,
            tipScreenX = selection.startViewX,
            tipScreenY = selection.startViewY - imeShiftPx + tipOffsetYPx,
            hitSizePx = hitSizePx,
            onDragStart = { onHandleDragStart(true) },
            onDragDelta = { dx, dy -> onHandleDragDelta(true, dx, dy) },
            onDragEnd = { onHandleDragEnd(true) }
        )
        RdpTeardropHandle(
            isStartHandle = false,
            tipScreenX = selection.endViewX,
            tipScreenY = selection.endViewY - imeShiftPx + tipOffsetYPx,
            hitSizePx = hitSizePx,
            onDragStart = { onHandleDragStart(false) },
            onDragDelta = { dx, dy -> onHandleDragDelta(false, dx, dy) },
            onDragEnd = { onHandleDragEnd(false) }
        )
    }
}

@Composable
private fun RdpTeardropHandle(
    isStartHandle: Boolean,
    tipScreenX: Float,
    tipScreenY: Float,
    hitSizePx: Float,
    onDragStart: () -> Unit,
    onDragDelta: (Float, Float) -> Unit,
    onDragEnd: () -> Unit
) {
    val latestStart by rememberUpdatedState(onDragStart)
    val latestDelta by rememberUpdatedState(onDragDelta)
    val latestEnd by rememberUpdatedState(onDragEnd)
    var boxCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }

    // For Left (start) handle, the pointed tip sits at top-right of the bulb so the bulb hangs left;
    // for Right (end) handle, the pointed tip sits at top-left of the bulb so the bulb hangs right!
    val offsetX = if (isStartHandle) (tipScreenX - hitSizePx * 0.72f) else (tipScreenX - hitSizePx * 0.28f)
    val offsetY = tipScreenY - hitSizePx * 0.08f

    Box(
        modifier = Modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .onGloballyPositioned { boxCoords = it }
            .size(40.dp)
            .pointerInput(isStartHandle) {
                var lastWinPos: Offset? = null
                detectDragGestures(
                    onDragStart = { localPos ->
                        val coords = boxCoords
                        lastWinPos = if (coords != null && coords.isAttached) coords.localToWindow(localPos) else null
                        latestStart()
                    },
                    onDragEnd = {
                        lastWinPos = null
                        latestEnd()
                    },
                    onDragCancel = {
                        lastWinPos = null
                        latestEnd()
                    },
                    onDrag = { change, fallbackDelta ->
                        change.consume()
                        val coords = boxCoords
                        if (coords != null && coords.isAttached) {
                            val curWin = coords.localToWindow(change.position)
                            val prev = lastWinPos
                            lastWinPos = curWin
                            if (prev != null) {
                                val dx = curWin.x - prev.x
                                val dy = curWin.y - prev.y
                                if (dx != 0f || dy != 0f) {
                                    latestDelta(dx, dy)
                                }
                            }
                        } else {
                            latestDelta(fallbackDelta.x, fallbackDelta.y)
                        }
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val tipX = if (isStartHandle) size.width * 0.72f else size.width * 0.28f
            val tipY = size.height * 0.08f
            val bulbR = size.minDimension * 0.15f
            val bulbCx = if (isStartHandle) (tipX - bulbR * 0.72f) else (tipX + bulbR * 0.72f)
            val bulbCy = tipY + bulbR * 1.48f

            val path = Path().apply {
                moveTo(tipX, tipY)
                if (isStartHandle) {
                    cubicTo(
                        tipX, tipY + bulbR * 0.85f,
                        bulbCx + bulbR, bulbCy - bulbR * 0.5f,
                        bulbCx + bulbR, bulbCy
                    )
                    cubicTo(
                        bulbCx + bulbR, bulbCy + bulbR,
                        bulbCx - bulbR, bulbCy + bulbR,
                        bulbCx - bulbR, bulbCy
                    )
                    cubicTo(
                        bulbCx - bulbR, bulbCy - bulbR * 0.78f,
                        tipX - bulbR * 0.85f, tipY + bulbR * 0.12f,
                        tipX, tipY
                    )
                } else {
                    cubicTo(
                        tipX + bulbR * 0.85f, tipY + bulbR * 0.12f,
                        bulbCx + bulbR, bulbCy - bulbR * 0.78f,
                        bulbCx + bulbR, bulbCy
                    )
                    cubicTo(
                        bulbCx + bulbR, bulbCy + bulbR,
                        bulbCx - bulbR, bulbCy + bulbR,
                        bulbCx - bulbR, bulbCy
                    )
                    cubicTo(
                        bulbCx - bulbR, bulbCy - bulbR * 0.5f,
                        tipX, tipY + bulbR * 0.85f,
                        tipX, tipY
                    )
                }
                close()
            }

            drawPath(path = path, color = Color(0x66000000))
            drawPath(path = path, color = DuoColors.Accent)
            drawPath(path = path, color = Color.White, style = Stroke(width = 1.6f))
            drawCircle(
                color = Color.White.copy(alpha = 0.85f),
                radius = bulbR * 0.24f,
                center = Offset(bulbCx, bulbCy)
            )
        }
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
            .clip(CircleShape)
            .background(Color(0xF017171C))
            .border(1.dp, DuoColors.Accent.copy(alpha = 0.6f), CircleShape)
            .padding(horizontal = 5.dp, vertical = 3.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.5.dp)
    ) {
        SelectionBarChip(Icons.Outlined.ContentCopy, "Chép", accent = true, onClick = onCopy)
        SelectionBarChip(Icons.Outlined.ContentCut, "Cắt", accent = false, onClick = onCut)
        SelectionBarChip(Icons.Outlined.ContentPaste, "Dán", accent = false, onClick = onPaste)
        SelectionBarChip(Icons.Outlined.SelectAll, "Chọn hết", accent = false, onClick = onSelectAll)
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Color(0xFF28282F))
                .duoInteractive(CircleShape) { onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Đóng thanh chọn",
                tint = Color(0xFFB5B5BE),
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

/**
 * Complete Android-style text selection overlay for DUO Windows mode:
 * - Renders left & right orange teardrop handles projected cleanly across zoom, pan, and keyboard lift.
 * - Renders floating Copy / Cut / Paste / Select All toolbar cleanly above (or below near top edge) the selection.
 * - Extracted into its own composable so DisplayScreen stays compact and JIT-compiled cleanly.
 */
@Composable
fun DuoWindowsSelectionOverlay(
    selection: DuoNormalizedTextSelection,
    stageW: Float,
    stageH: Float,
    drawW: Float,
    drawH: Float,
    panX: Float,
    panY: Float,
    stageLiftPx: Float,
    hostImeOpen: Boolean,
    onUpdateSelection: (DuoNormalizedTextSelection?) -> Unit,
    onDragHintChanged: (active: Boolean, hint: String) -> Unit,
    onBeginShiftDrag: (nx: Float, ny: Float) -> Unit,
    onEndShiftDrag: (nx: Float, ny: Float) -> Unit,
    onMouseButton: (button: String, action: String, nx: Float, ny: Float) -> Unit,
    onMouseMove: (nx: Float, ny: Float) -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
    onSelectAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val latestSel by rememberUpdatedState(selection)
    val latestDrawW by rememberUpdatedState(drawW.coerceAtLeast(1f))
    val latestDrawH by rememberUpdatedState(drawH.coerceAtLeast(1f))
    var usedShiftDrag by remember { mutableStateOf(false) }

    val (sx, sy) = RdpSelectionGestureHelper.projectNormalizedToStage(
        selection.startNx, selection.startNy, stageW, stageH, drawW, drawH, panX, panY, stageLiftPx
    )
    val (ex, ey) = RdpSelectionGestureHelper.projectNormalizedToStage(
        selection.endNx, selection.endNy, stageW, stageH, drawW, drawH, panX, panY, stageLiftPx
    )
    val projected = RdpTextSelectionOverlayState(
        startViewX = sx,
        startViewY = sy,
        endViewX = ex,
        endViewY = ey,
        startRx = (selection.startNx * 10000f).roundToInt(),
        startRy = (selection.startNy * 10000f).roundToInt(),
        endRx = (selection.endNx * 10000f).roundToInt(),
        endRy = (selection.endNy * 10000f).roundToInt(),
        isSingleWordOrigin = selection.isSingleWordOrigin,
        showHandles = selection.showHandles,
        activeDraggingHandle = selection.activeDraggingHandle
    )

    Box(modifier = modifier.fillMaxSize()) {
        RdpSelectionHandlesOverlay(
            selection = projected,
            imeShiftPx = 0f,
            onHandleDragStart = { isStart ->
                val cur = latestSel
                onDragHintChanged(true, "Kéo giọt nước để chỉnh vùng bôi đen")
                if (!isStart && cur.isSingleWordOrigin) {
                    usedShiftDrag = true
                    onUpdateSelection(cur.copy(activeDraggingHandle = true))
                    onBeginShiftDrag(cur.endNx, cur.endNy)
                } else {
                    usedShiftDrag = false
                    if (isStart) {
                        onUpdateSelection(cur.copy(activeDraggingHandle = true, isSingleWordOrigin = false))
                        onMouseButton("left", "down", cur.endNx, cur.endNy)
                        onMouseMove(cur.startNx, cur.startNy)
                    } else {
                        onUpdateSelection(cur.copy(activeDraggingHandle = true))
                        onMouseButton("left", "down", cur.startNx, cur.startNy)
                        onMouseMove(cur.endNx, cur.endNy)
                    }
                }
            },
            onHandleDragDelta = { isStart, dx, dy ->
                val cur = latestSel
                val dw = latestDrawW
                val dh = latestDrawH
                if (isStart) {
                    val nx = (cur.startNx + dx / dw).coerceIn(0f, 1f)
                    val ny = (cur.startNy + dy / dh).coerceIn(0f, 1f)
                    onMouseMove(nx, ny)
                    onUpdateSelection(cur.copy(startNx = nx, startNy = ny))
                } else {
                    val nx = (cur.endNx + dx / dw).coerceIn(0f, 1f)
                    val ny = (cur.endNy + dy / dh).coerceIn(0f, 1f)
                    onMouseMove(nx, ny)
                    onUpdateSelection(cur.copy(endNx = nx, endNy = ny))
                }
            },
            onHandleDragEnd = { isStart ->
                val cur = latestSel
                onDragHintChanged(false, "")
                if (usedShiftDrag) {
                    usedShiftDrag = false
                    onEndShiftDrag(cur.endNx, cur.endNy)
                    onUpdateSelection(cur.copy(activeDraggingHandle = false))
                } else {
                    val fx = if (isStart) cur.startNx else cur.endNx
                    val fy = if (isStart) cur.startNy else cur.endNy
                    onMouseButton("left", "up", fx, fy)
                    onUpdateSelection(
                        RdpSelectionGestureHelper.normalizeNormalizedSelectionOrder(
                            cur.copy(activeDraggingHandle = false, isSingleWordOrigin = false),
                            drawHeightPx = latestDrawH,
                            density = density.density
                        )
                    )
                }
            }
        )

        if (!selection.activeDraggingHandle && !hostImeOpen) {
            val barW = with(density) { 244.dp.toPx() }
            val barH = with(density) { 30.dp.toPx() }
            val midX = (sx + ex) / 2f
            val topY = minOf(sy, ey)
            val (bx, by) = RdpSelectionGestureHelper.computeFloatingBarOffsetPx(
                anchorScreenX = midX,
                anchorScreenY = topY,
                viewportW = stageW,
                viewportH = stageH,
                barWidthPx = barW,
                barHeightPx = barH,
                density = density.density
            )
            RdpFloatingSelectionActionBar(
                offsetX = bx,
                offsetY = by,
                onCopy = {
                    onCopy()
                    onUpdateSelection(null)
                },
                onCut = {
                    onCut()
                    onUpdateSelection(null)
                },
                onPaste = {
                    onPaste()
                    onUpdateSelection(null)
                },
                onSelectAll = {
                    onSelectAll()
                    onUpdateSelection(selection.copy(showHandles = false))
                },
                onDismiss = { onUpdateSelection(null) },
                modifier = Modifier.align(Alignment.TopStart)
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
            .clip(CircleShape)
            .background(if (accent) DuoColors.Accent else Color(0xFF26262D))
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 7.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (accent) DuoColors.OnAccent else Color.White,
            modifier = Modifier.size(11.5.dp)
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (accent) DuoColors.OnAccent else Color.White,
            maxLines = 1,
            softWrap = false
        )
    }
}
