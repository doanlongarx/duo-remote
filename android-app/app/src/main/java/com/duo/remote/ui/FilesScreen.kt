package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.TransferRecord
import kotlinx.coroutines.launch

private fun formatFileBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    strings: DuoAndroidStrings,
    state: DuoUiState,
    transfers: List<TransferRecord>,
    downloadLocationLabel: String = "Download/DUO",
    hasCustomDownloadFolder: Boolean = false,
    contentEntryFocus: FocusRequester = remember { FocusRequester() },
    onPickFilesToSend: () -> Unit,
    onPickStorageFolder: () -> Unit = {},
    onResetStorageFolder: () -> Unit = {},
    onOpenTransfer: (TransferRecord) -> String = { "" },
    onDeleteTransfers: (List<String>) -> Unit = {},
    onClearAllTransfers: () -> Unit = {}
) {
    var selectedTransferId by remember { mutableStateOf<String?>(null) }
    var selectionNote by remember { mutableStateOf("") }
    var selectionMode by remember { mutableStateOf(false) }
    var slideSelectArmed by remember { mutableStateOf(false) }
    var slideAnchorIdx by remember { mutableIntStateOf(-1) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    val firstTransferFocus = remember { FocusRequester() }
    val toolbarFocus = remember { FocusRequester() }
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val uiScope = rememberCoroutineScope()

    val exitSelectionMode = {
        selectionMode = false
        slideSelectArmed = false
        slideAnchorIdx = -1
        selectedIds = emptySet()
    }

    val applySweepSelection = { targetIdx: Int ->
        val anchor = slideAnchorIdx.coerceIn(0, transfers.lastIndex.coerceAtLeast(0))
        val lo = minOf(anchor, targetIdx)
        val hi = maxOf(anchor, targetIdx)
        val rangeIds = (lo..hi).mapNotNull { transfers.getOrNull(it)?.id }
        selectedIds = selectedIds + rangeIds
        selectionNote = "Đã quét chọn ${selectedIds.size} tệp (↑/↓ để trượt thêm · OK chốt)"
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val metrics = computeLayoutMetrics(maxWidth, maxHeight)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = metrics.horizontalPad, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorialKicker("Bidirectional File Bridge")
                    DualWeightHeadline(
                        if (metrics.isWide) {
                            listOf("Instant " to false, "Transfer " to true, "No " to false, "Limits" to true)
                        } else {
                            listOf("Instant " to false, "Transfer\n" to true, "No " to false, "Limits" to true)
                        },
                        fontSizeSp = metrics.headlineSizeSp
                    )
                }
                EditorialIndexRule("03", "04")
            }

            val handleSendFilesClick = {
                if (!state.connected) {
                    selectionNote = "Chưa kết nối thiết bị — hãy kết nối ở mục 01 Kết nối trước"
                } else {
                    onPickFilesToSend()
                }
            }

            val sendCard: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(if (metrics.isWide) 20.dp else 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    // Focusable Upload Logo for D-Pad -> pressing OK opens device folder/file picker!
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .focusRequester(contentEntryFocus)
                            .clip(CircleShape)
                            .background(if (state.connected) DuoColors.InkPrimary else DuoColors.Subtle)
                            .focusProperties {
                                if (transfers.isNotEmpty()) {
                                    if (metrics.isWide) right = firstTransferFocus
                                }
                            }
                            .duoInteractive(CircleShape) { handleSendFilesClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.UploadFile,
                            contentDescription = strings.selectFilesToSend,
                            tint = if (state.connected) Color.White else DuoColors.InkPrimary,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(strings.sendFilesToWin, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Chọn logo hoặc nút dưới bằng OK D-Pad để duyệt thư mục & gửi tệp.",
                        fontSize = 11.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = handleSendFilesClick,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.connected) DuoColors.InkPrimary else Color(0xFF44413C)
                        ),
                        modifier = Modifier
                            .height(40.dp)
                            .focusProperties {
                                if (transfers.isNotEmpty()) {
                                    if (metrics.isWide) right = firstTransferFocus
                                }
                            }
                            .duoFocusRing(CircleShape)
                    ) {
                        Text(strings.selectFilesToSend, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .focusProperties {
                                    if (transfers.isNotEmpty()) {
                                        if (metrics.isWide) right = firstTransferFocus
                                        else down = firstTransferFocus
                                    }
                                }
                                .duoInteractive(CircleShape) { onPickStorageFolder() }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Lưu vào: $downloadLocationLabel (Đổi)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = DuoColors.InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (hasCustomDownloadFolder) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { onResetStorageFolder() }
                                    .padding(horizontal = 9.dp, vertical = 7.dp)
                            ) {
                                Text("Mặc định", fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                            }
                        }
                    }
                }
            }

            val listCard: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(strings.transferActivity, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            val subtitle = selectionNote.ifBlank {
                                if (transfers.isNotEmpty()) "OK: Mở tệp · Giữ OK: Hiện ✕ & trượt ↑/↓ chọn xóa nhiều tệp" else ""
                            }
                            if (subtitle.isNotBlank()) {
                                Text(
                                    text = subtitle,
                                    fontSize = 10.5.sp,
                                    color = if (selectionMode || selectionNote.isNotBlank()) DuoColors.Accent else DuoColors.InkMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Text("${transfers.size}", fontSize = 11.5.sp, color = DuoColors.InkMuted)
                    }

                    // Multi-Select / Delete Toolbar (shown on Hold-OK or when files exist & selectionMode active)
                    if (selectionMode && transfers.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFFFFF4EE))
                                .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val allSelected = selectedIds.size >= transfers.size
                            Box(
                                modifier = Modifier
                                    .focusRequester(toolbarFocus)
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        slideSelectArmed = false
                                        selectedIds = if (allSelected) emptySet() else transfers.map { it.id }.toSet()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(if (allSelected) "Bỏ chọn hết" else "Chọn tất cả", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selectedIds.isNotEmpty()) DuoColors.Accent else DuoColors.Hairline)
                                    .duoInteractive(CircleShape, enabled = selectedIds.isNotEmpty()) {
                                        val toDel = selectedIds.toList()
                                        exitSelectionMode()
                                        onDeleteTransfers(toDel)
                                        selectionNote = "Đã xóa ${toDel.size} tệp"
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "Xóa đã chọn (${selectedIds.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selectedIds.isNotEmpty()) Color.White else DuoColors.InkMuted
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.InkPrimary)
                                    .duoInteractive(CircleShape) {
                                        exitSelectionMode()
                                        onClearAllTransfers()
                                        selectionNote = "Đã xóa toàn bộ tệp"
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                    Text("Xóa toàn bộ", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { exitSelectionMode() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Hủy", fontSize = 11.sp, color = DuoColors.InkSecondary)
                            }
                        }
                    }

                    if (transfers.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(strings.noTransfersYet, fontSize = 13.sp, color = DuoColors.InkMuted)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(transfers, key = { _, item -> item.id }) { idx, item ->
                                val frac = if (item.size > 0L) (item.transferred.toFloat() / item.size.toFloat()).coerceIn(0f, 1f) else 0f
                                val rowFr = rowFocusRequesters.getOrPut(item.id) { FocusRequester() }
                                val isChecked = item.id in selectedIds
                                val isHighlighted = isChecked || selectedTransferId == item.id
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(rowFr)
                                        .then(if (idx == 0) Modifier.focusRequester(firstTransferFocus) else Modifier)
                                        .onPreviewKeyEvent { ev ->
                                            if (!selectionMode || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            when (ev.key) {
                                                Key.Escape, Key.Insert -> {
                                                    exitSelectionMode()
                                                    true
                                                }
                                                Key.DirectionDown -> {
                                                    val next = (idx + 1).coerceAtMost(transfers.lastIndex)
                                                    if (next != idx) {
                                                        if (slideSelectArmed) applySweepSelection(next)
                                                        uiScope.launch {
                                                            runCatching { rowFocusRequesters[transfers[next].id]?.requestFocus() }
                                                        }
                                                        true
                                                    } else false
                                                }
                                                Key.DirectionUp -> {
                                                    if (idx > 0) {
                                                        val prev = idx - 1
                                                        if (slideSelectArmed) applySweepSelection(prev)
                                                        uiScope.launch {
                                                            runCatching { rowFocusRequesters[transfers[prev].id]?.requestFocus() }
                                                        }
                                                        true
                                                    } else {
                                                        slideSelectArmed = false
                                                        runCatching { toolbarFocus.requestFocus() }
                                                        true
                                                    }
                                                }
                                                else -> false
                                            }
                                        }
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isHighlighted) Color(0xFFFFF7F3) else DuoColors.Canvas)
                                        .border(
                                            if (isHighlighted) 1.5.dp else 1.dp,
                                            if (isHighlighted) DuoColors.Accent else DuoColors.Hairline,
                                            RoundedCornerShape(14.dp)
                                        )
                                        .duoInteractiveHoldable(
                                            shape = RoundedCornerShape(14.dp),
                                            onLongClick = {
                                                selectionMode = true
                                                slideSelectArmed = true
                                                slideAnchorIdx = idx
                                                selectedIds = selectedIds + item.id
                                                selectionNote = "Giữ/trượt ↑/↓ để chọn nhiều tệp · hiện ✕ xóa"
                                            }
                                        ) {
                                            if (selectionMode) {
                                                if (slideSelectArmed) {
                                                    slideSelectArmed = false
                                                    selectionNote = "Đã chốt chọn ${selectedIds.size} tệp"
                                                } else {
                                                    selectedIds = if (isChecked) selectedIds - item.id else selectedIds + item.id
                                                }
                                            } else {
                                                selectedTransferId = item.id
                                                val msg = onOpenTransfer(item)
                                                selectionNote = msg.ifBlank { "Đã chọn: ${item.name}" }
                                            }
                                        }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            if (selectionMode) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isChecked) DuoColors.Accent else DuoColors.Surface)
                                                        .border(1.5.dp, if (isChecked) DuoColors.Accent else DuoColors.Hairline, CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (isChecked) {
                                                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                                                    }
                                                }
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(if (item.direction == "outgoing") DuoColors.InkPrimary else Color.White)
                                                        .border(1.dp, DuoColors.Hairline, CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        if (item.direction == "outgoing") Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                        contentDescription = null,
                                                        tint = if (item.direction == "outgoing") Color.White else DuoColors.InkPrimary,
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                            Column {
                                                Text(
                                                    item.name,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = buildString {
                                                        append(if (item.direction == "outgoing") "Android → PC" else "PC → Android")
                                                        append(" · ")
                                                        append(formatFileBytes(item.transferred))
                                                        append(" / ")
                                                        append(formatFileBytes(item.size))
                                                        if (item.speedBps > 0) append(" · ${formatFileBytes(item.speedBps)}/s")
                                                    },
                                                    fontSize = 11.sp,
                                                    color = DuoColors.InkSecondary
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        if (selectionMode) {
                                            Box(
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(DuoColors.Accent)
                                                    .border(1.dp, DuoColors.InkPrimary, CircleShape)
                                                    .duoInteractive(CircleShape) {
                                                        selectedIds = selectedIds - item.id
                                                        onDeleteTransfers(listOf(item.id))
                                                        if (transfers.size <= 1) exitSelectionMode()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.Close, contentDescription = "Xóa tệp", tint = Color.White, modifier = Modifier.size(14.dp))
                                            }
                                        } else {
                                            Text(
                                                text = when (item.status) {
                                                    "done" -> "Done"
                                                    "error" -> "Error"
                                                    else -> "${(frac * 100).toInt()}%"
                                                },
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (item.status == "done") DuoColors.Accent else DuoColors.InkPrimary
                                            )
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFE1DDD5))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(if (item.status == "done") 1f else frac)
                                                .height(3.dp)
                                                .background(DuoColors.Accent)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (metrics.isWide) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    sendCard(Modifier.weight(0.85f).fillMaxHeight())
                    listCard(Modifier.weight(1.25f).fillMaxHeight())
                }
            } else {
                sendCard(Modifier.fillMaxWidth())
                listCard(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}
