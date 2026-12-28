package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DisplayLayoutMath
import com.duo.remote.core.DisplayNode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Windows Settings -> System -> Display style interactive drag-and-drop Multi-Display Arrangement Card.
 * - Proportional display boxes with snap-to-edge magnetic alignment (no gaps / no overlaps)
 * - Direct display index (1, 2, 3...), platform icon, specs (W×H · Hz), and Custom Alias rename
 * - Identify (3s overlay on every physical display), Apply, and Cancel
 */
@Composable
fun DisplayArrangementCard(
    displays: List<DisplayNode>,
    loadingDevices: Map<String, String> = emptyMap(),
    onApply: (List<DisplayNode>) -> Unit,
    onRename: (deviceId: String, customName: String) -> Unit,
    onIdentify: () -> Unit,
    onClose: () -> Unit
) {
    var draft by remember { mutableStateOf(displays) }
    var dirty by remember { mutableStateOf(false) }
    var selectedId by remember { mutableStateOf<String?>(displays.firstOrNull()?.deviceId) }
    var renamingNode by remember { mutableStateOf<DisplayNode?>(null) }
    var renameText by remember { mutableStateOf("") }

    LaunchedEffect(displays) {
        if (!dirty) {
            draft = displays
            if (selectedId == null || displays.none { it.deviceId == selectedId }) {
                selectedId = displays.firstOrNull()?.deviceId
            }
        }
    }

    val selectedNode = draft.firstOrNull { it.deviceId == selectedId } ?: draft.firstOrNull()
    val rawSpanW = if (draft.isEmpty()) 1600f else max(320f, (draft.maxOf { it.x + it.width } - draft.minOf { it.x }).toFloat())
    val rawSpanH = if (draft.isEmpty()) 1000f else max(240f, (draft.maxOf { it.y + it.height } - draft.minOf { it.y }).toFloat())
    val isVerticalArrangement = draft.size >= 2 && rawSpanH > rawSpanW * 0.92f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
            .padding(14.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "SẮP XẾP ĐA MÀN HÌNH (${draft.size})",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = "Kéo thả tự hít cạnh (Snap-to-edge) · Mỗi thiết bị là màn hình độc lập",
                    fontSize = 10.sp,
                    color = DuoColors.InkSecondary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onIdentify() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Visibility, contentDescription = "Identify", tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                    Text("Identify", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                }
            }
        }

        // Interactive Proportional Drag-and-Drop Canvas (Expands from most text-dense monitor benchmark)
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Canvas2DGrey)
                .border(1.dp, if (DuoColors.isDark) Color(0xFF4B4B56) else Color(0xFFBDBAB3), RoundedCornerShape(16.dp))
        ) {
            val density = LocalDensity.current
            val canvasWpx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val padPx = with(density) { 14.dp.toPx() }

            if (draft.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().height(180.dp)) {
                    Text(
                        text = "Đang tải danh sách màn hình...",
                        fontSize = 12.sp,
                        color = DuoColors.InkMuted,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            } else {
                val minX = draft.minOf { it.x }.toFloat()
                val minY = draft.minOf { it.y }.toFloat()
                val maxX = draft.maxOf { it.x + it.width }.toFloat()
                val maxY = draft.maxOf { it.y + it.height }.toFloat()
                val spanW = max(320f, maxX - minX)
                val spanH = max(240f, maxY - minY)

                var benchmarkScale = 0.05f
                draft.forEach { n ->
                    val nameLen = n.customName.ifBlank { n.deviceName }.length
                    val specLen = "${n.width}x${n.height}".length
                    val modeTxt = when {
                        n.isPrimary -> "PRIMARY"
                        n.mode == "extend" -> "EXTEND #${n.displayIndex}"
                        n.mode == "kvm" -> "KVM"
                        n.mode == "duplicate" -> "DUPLICATE"
                        n.mode == "second_only" -> "MÀN PHỤ"
                        else -> "TẮT"
                    }
                    val reqWdp = max(106f, max(max(26f + nameLen * 6.4f, 24f + specLen * 5.6f), 28f + modeTxt.length * 6.2f))
                    val reqHdp = 96f
                    val reqWpx = with(density) { reqWdp.dp.toPx() }
                    val reqHpx = with(density) { reqHdp.dp.toPx() }
                    benchmarkScale = max(
                        benchmarkScale,
                        max(reqWpx / max(320f, n.width.toFloat()), reqHpx / max(240f, n.height.toFloat()))
                    )
                }

                val fitWScale = ((canvasWpx - padPx * 2f) / spanW).coerceAtLeast(0.02f)
                val isVert = draft.size >= 2 && spanH > spanW * 0.92f
                val comfortScale = if (isVert || draft.size >= 4) benchmarkScale * 1.05f else max(benchmarkScale * 1.05f, min(0.18f, fitWScale * 0.72f))
                val scale = min(fitWScale, comfortScale).coerceIn(0.02f, 0.20f)
                val textRatio = (scale / benchmarkScale.coerceAtLeast(0.01f)).coerceIn(0.75f, 1f)

                val contentW = (maxX - minX) * scale
                val contentH = (maxY - minY) * scale
                val canvasHpx = max(with(density) { (if (isVerticalArrangement) 280.dp else 190.dp).toPx() }, contentH + padPx * 2f)
                val canvasHdp = with(density) { canvasHpx.toDp() }
                val originX = (canvasWpx - contentW) / 2f - minX * scale
                val originY = (canvasHpx - contentH) / 2f - minY * scale

                Box(modifier = Modifier.fillMaxWidth().height(canvasHdp)) {
                draft.forEach { node ->
                    val boxWdp = with(density) { (node.width * scale).coerceAtLeast(44f).toDp() }
                    val boxHdp = with(density) { (node.height * scale).coerceAtLeast(40f).toDp() }
                    val leftPx = (originX + node.x * scale).roundToInt()
                    val topPx = (originY + node.y * scale).roundToInt()
                    val isSel = node.deviceId == selectedId
                    val isExt = node.mode == "extend" || node.mode == "kvm"

                    Box(
                        modifier = Modifier
                            .offset { IntOffset(leftPx, topPx) }
                            .width(boxWdp)
                            .height(boxHdp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                when {
                                    isSel -> DuoColors.InkPrimary
                                    node.isPrimary -> Color(0xFF232220)
                                    isExt -> Color.White
                                    else -> Color(0xFFEFEDE7)
                                }
                            )
                            .border(
                                width = if (isSel) 2.dp else 1.dp,
                                color = when {
                                    isSel -> DuoColors.Accent
                                    isExt -> DuoColors.Accent.copy(alpha = 0.7f)
                                    else -> DuoColors.Hairline
                                },
                                shape = RoundedCornerShape(10.dp)
                            )
                            .pointerInput(node.deviceId, scale) {
                                var rawX = node.x.toFloat()
                                var rawY = node.y.toFloat()
                                detectDragGestures(
                                    onDragStart = {
                                        selectedId = node.deviceId
                                        val latest = draft.firstOrNull { it.deviceId == node.deviceId } ?: node
                                        rawX = latest.x.toFloat()
                                        rawY = latest.y.toFloat()
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        rawX += dragAmount.x / scale
                                        rawY += dragAmount.y / scale
                                        val current = draft.firstOrNull { it.deviceId == node.deviceId } ?: return@detectDragGestures
                                        val others = draft.filter { it.deviceId != node.deviceId }
                                        val (snappedX, snappedY) = DisplayLayoutMath.snapDisplayPosition(current, rawX, rawY, others)
                                        draft = draft.map {
                                            if (it.deviceId == node.deviceId) it.copy(x = snappedX, y = snappedY) else it
                                        }
                                        dirty = true
                                    },
                                    onDragEnd = {
                                        draft = DisplayLayoutMath.normalizeLayout(draft)
                                        dirty = true
                                    }
                                )
                            }
                            .padding(5.dp)
                    ) {
                        val darkCard = isSel || node.isPrimary
                        val fg = if (darkCard) Color.White else DuoColors.InkPrimary
                        val sub = if (darkCard) Color(0xFFCBC6BE) else DuoColors.InkSecondary

                        val modeLabel = when {
                            node.isPrimary -> "PRIMARY"
                            node.mode == "extend" -> "EXTEND #${node.displayIndex}"
                            node.mode == "kvm" -> "KVM"
                            node.mode == "duplicate" -> "DUPLICATE"
                            node.mode == "second_only" -> "MÀN PHỤ"
                            else -> "TẮT"
                        }
                        val modeActive = !node.isPrimary && node.mode != "source_only"

                        // Top-left platform icon + status dot + mode badge directly in frame
                        Row(
                            modifier = Modifier.align(Alignment.TopStart),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                imageVector = if (node.platform == "windows") Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                contentDescription = node.platform,
                                tint = if (isExt || node.isPrimary) DuoColors.Accent else sub,
                                modifier = Modifier.size(11.dp)
                            )
                            Box(
                                modifier = Modifier
                                    .size(5.dp)
                                    .clip(CircleShape)
                                    .background(if (node.connected) Color(0xFF2FA85B) else Color(0xFFB5B0A6))
                            )
                            Text(
                                text = modeLabel,
                                fontSize = (7.2f * textRatio).coerceAtLeast(6.0f).sp,
                                fontWeight = FontWeight.Bold,
                                color = if (modeActive) DuoColors.Accent else sub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Center big display index & alias
                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "${node.displayIndex}",
                                fontSize = (18f * textRatio).coerceAtLeast(13f).sp,
                                fontWeight = FontWeight.Black,
                                color = if (isSel) DuoColors.Accent else fg
                            )
                            Text(
                                text = node.customName,
                                fontSize = (9.5f * textRatio).coerceAtLeast(7.5f).sp,
                                fontWeight = FontWeight.SemiBold,
                                color = fg,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${node.width}×${node.height}",
                                fontSize = (8.2f * textRatio).coerceAtLeast(6.5f).sp,
                                color = sub,
                                maxLines = 1
                            )
                        }

                        val loadingLabel = loadingDevices[node.deviceId]
                        if (!loadingLabel.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color(0xC80B0B0E)),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = DuoColors.Accent,
                                        strokeWidth = 2.2.dp
                                    )
                                    Text(
                                        text = loadingLabel,
                                        fontSize = 7.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                }
            }
        }

        // Selected Display Details + Custom Alias Rename (auto-switches to vertical layout when monitors stack vertically)
        if (selectedNode != null) {
            if (isVerticalArrangement) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "#${selectedNode.displayIndex} · ${selectedNode.customName}" +
                            if (selectedNode.isPrimary) " (Chính)" else "",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = "${selectedNode.width}×${selectedNode.height} · ${selectedNode.refreshRate}Hz · pos(${selectedNode.x}, ${selectedNode.y}) · ${selectedNode.mode.uppercase()}",
                        fontSize = 10.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                renamingNode = selectedNode
                                renameText = selectedNode.customName
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Rename", tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                        Text("Đổi tên", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "#${selectedNode.displayIndex} · ${selectedNode.customName}" +
                                if (selectedNode.isPrimary) " (Chính)" else "",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${selectedNode.width}×${selectedNode.height} · ${selectedNode.refreshRate}Hz · pos(${selectedNode.x}, ${selectedNode.y}) · ${selectedNode.mode.uppercase()}",
                            fontSize = 10.sp,
                            color = DuoColors.InkSecondary
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                renamingNode = selectedNode
                                renameText = selectedNode.customName
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Rename", tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                        Text("Đổi tên", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                }
            }
        }

        // Apply / Cancel Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .duoInteractive(CircleShape, enabled = dirty) {
                        draft = displays
                        dirty = false
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Cancel",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (dirty) DuoColors.InkPrimary else DuoColors.InkMuted
                )
            }
            Spacer(Modifier.width(8.dp))
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (dirty) DuoColors.Accent else Color(0xFFD5D1C8))
                    .duoInteractive(CircleShape, enabled = dirty) {
                        val normalized = DisplayLayoutMath.normalizeLayout(draft)
                        draft = normalized
                        dirty = false
                        onApply(normalized)
                    }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(Icons.Rounded.Check, contentDescription = "Apply", tint = Color.White, modifier = Modifier.size(14.dp))
                Text("Apply", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
            }
        }
    }

    if (renamingNode != null) {
        val target = renamingNode!!
        AlertDialog(
            onDismissRequest = { renamingNode = null },
            title = { Text("Đổi tên màn hình #${target.displayIndex}", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Tên tùy chỉnh được lưu cố định theo deviceId (${target.deviceId}).",
                        fontSize = 12.sp,
                        color = DuoColors.InkSecondary
                    )
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it.take(48) },
                        singleLine = true,
                        label = { Text("Custom Alias") }
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = renameText.trim()
                        onRename(target.deviceId, clean)
                        draft = draft.map {
                            if (it.deviceId == target.deviceId) it.copy(customName = clean.ifBlank { it.deviceName }) else it
                        }
                        renamingNode = null
                    },
                    modifier = Modifier.duoFocusRing(CircleShape)
                ) {
                    Text("Lưu", fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { renamingNode = null },
                    modifier = Modifier.duoFocusRing(CircleShape)
                ) {
                    Text("Hủy")
                }
            }
        )
    }
}
