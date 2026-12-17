package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.TransferRecord

private fun formatFileBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
fun FilesScreen(
    strings: DuoAndroidStrings,
    state: DuoUiState,
    transfers: List<TransferRecord>,
    onPickFilesToSend: () -> Unit
) {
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

            val sendCard: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(DuoColors.InkPrimary),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.UploadFile, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(strings.sendFilesToWin, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Direct binary stream over LAN, USB 0ms, or Global Relay. Received files save to Downloads/DUO.",
                        fontSize = 12.sp,
                        color = DuoColors.InkSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onPickFilesToSend,
                        enabled = state.connected,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary),
                        modifier = Modifier
                            .height(42.dp)
                            .duoFocusRing(CircleShape)
                    ) {
                        Text(strings.selectFilesToSend, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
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
                        Text(strings.transferActivity, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text("${transfers.size}", fontSize = 11.5.sp, color = DuoColors.InkMuted)
                    }

                    if (transfers.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(strings.noTransfersYet, fontSize = 13.sp, color = DuoColors.InkMuted)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(transfers, key = { it.id }) { item ->
                                val frac = if (item.size > 0L) (item.transferred.toFloat() / item.size.toFloat()).coerceIn(0f, 1f) else 0f
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(DuoColors.Canvas)
                                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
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
