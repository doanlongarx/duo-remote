package com.duo.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.duo.remote.core.DuoAndroidStrings

private data class ProjectOptionItem(
    val id: String,
    val title: String,
    val desc: String
)

@Composable
fun ProjectDialog(
    strings: DuoAndroidStrings,
    direction: String, // "win_to_android" | "android_to_win"
    activeMode: String, // "source_only" | "duplicate" | "extend" | "second_only"
    connected: Boolean,
    onChangeDirection: (String) -> Unit,
    onSelectMode: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val isPcSource = direction == "win_to_android"
    val items = listOf(
        ProjectOptionItem(
            id = "source_only",
            title = if (isPcSource) strings.projectPcOnly else strings.projectAndroidOnly,
            desc = if (isPcSource) strings.projectPcOnlyDesc else strings.projectAndroidOnlyDesc
        ),
        ProjectOptionItem(
            id = "duplicate",
            title = strings.projectDuplicate,
            desc = strings.projectDuplicateDesc
        ),
        ProjectOptionItem(
            id = "extend",
            title = strings.projectExtend,
            desc = strings.projectExtendDesc
        ),
        ProjectOptionItem(
            id = "second_only",
            title = strings.projectSecondOnly,
            desc = strings.projectSecondOnlyDesc
        ),
        ProjectOptionItem(
            id = "kvm",
            title = "Chuột & Phím chung (KVM)",
            desc = "Giữ nguyên màn hình riêng từng thiết bị; 1 chuột, bàn phím & D-Pad chạy qua lại giữa các màn."
        )
    )

    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Canvas)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    EditorialKicker("WIN + P")
                    Text(
                        text = strings.projectTitle,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = DuoColors.InkPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // Direction Toggle (PC -> Android vs Android -> PC)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "win_to_android" to strings.projectDirectionPcToAnd,
                    "android_to_win" to strings.projectDirectionAndToPc
                ).forEach { (dir, label) ->
                    val sel = direction == dir
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(if (sel) DuoColors.ActivePillBg else Color.Transparent)
                            .duoInteractive(CircleShape) { onChangeDirection(dir) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (sel) DuoColors.OnActivePill else DuoColors.InkPrimary
                        )
                    }
                }
            }

            // 4 Classic Project Cards
            items.forEach { item ->
                val active = activeMode == item.id
                val enabled = connected || item.id == "source_only"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (active) DuoColors.ActivePillBg else DuoColors.Surface)
                        .border(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) DuoColors.Accent else DuoColors.Hairline,
                            shape = RoundedCornerShape(16.dp)
                        )
                        .duoInteractive(RoundedCornerShape(16.dp), enabled = enabled) {
                            onSelectMode(item.id)
                            onDismiss()
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    ProjectSchematicCanvas(mode = item.id, active = active)

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.title,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) DuoColors.OnActivePill else DuoColors.InkPrimary
                            )
                            if (active) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = DuoColors.Accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Text(
                            text = item.desc,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = if (active) {
                                if (DuoColors.isDark) Color(0xFF44413C) else Color(0xFFB8B4AC)
                            } else {
                                DuoColors.InkSecondary
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectSchematicCanvas(mode: String, active: Boolean) {
    val accent = DuoColors.Accent
    val mainStroke = if (active) DuoColors.OnActivePill else DuoColors.InkPrimary
    val mutedStroke = if (active) {
        if (DuoColors.isDark) Color(0x550A0A0A) else Color(0x4DFFFFFF)
    } else Color(0xFF7F7B74)
    val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 4f))

    Canvas(modifier = Modifier.width(54.dp).height(34.dp)) {
        val w = size.width
        val h = size.height
        when (mode) {
            "source_only" -> {
                drawRoundRect(
                    color = mainStroke,
                    topLeft = Offset(w * 0.05f, h * 0.14f),
                    size = Size(w * 0.43f, h * 0.54f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawLine(
                    color = mainStroke,
                    start = Offset(w * 0.18f, h * 0.80f),
                    end = Offset(w * 0.35f, h * 0.80f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
                drawRoundRect(
                    color = mutedStroke,
                    topLeft = Offset(w * 0.57f, h * 0.24f),
                    size = Size(w * 0.37f, h * 0.44f),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2.2f, pathEffect = dash)
                )
            }

            "duplicate" -> {
                drawRoundRect(
                    color = mainStroke,
                    topLeft = Offset(w * 0.08f, h * 0.10f),
                    size = Size(w * 0.48f, h * 0.54f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.38f, h * 0.32f),
                    size = Size(w * 0.50f, h * 0.56f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawCircle(
                    color = Color.White,
                    radius = 4.2f,
                    center = Offset(w * 0.63f, h * 0.60f)
                )
            }

            "extend" -> {
                drawRoundRect(
                    color = mainStroke,
                    topLeft = Offset(w * 0.04f, h * 0.16f),
                    size = Size(w * 0.43f, h * 0.54f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.53f, h * 0.16f),
                    size = Size(w * 0.43f, h * 0.54f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawLine(
                    color = mainStroke,
                    start = Offset(w * 0.16f, h * 0.82f),
                    end = Offset(w * 0.35f, h * 0.82f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = accent,
                    start = Offset(w * 0.65f, h * 0.82f),
                    end = Offset(w * 0.84f, h * 0.82f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
            }

            "kvm" -> {
                drawRoundRect(
                    color = mainStroke,
                    topLeft = Offset(w * 0.04f, h * 0.16f),
                    size = Size(w * 0.40f, h * 0.56f),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2.6f)
                )
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.56f, h * 0.16f),
                    size = Size(w * 0.40f, h * 0.56f),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2.6f)
                )
                drawLine(
                    color = accent,
                    start = Offset(w * 0.34f, h * 0.44f),
                    end = Offset(w * 0.66f, h * 0.44f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = accent,
                    radius = 4.2f,
                    center = Offset(w * 0.68f, h * 0.44f)
                )
            }

            else -> {
                // second_only
                drawRoundRect(
                    color = mutedStroke,
                    topLeft = Offset(w * 0.05f, h * 0.24f),
                    size = Size(w * 0.36f, h * 0.44f),
                    cornerRadius = CornerRadius(6f, 6f),
                    style = Stroke(width = 2.2f, pathEffect = dash)
                )
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(w * 0.49f, h * 0.14f),
                    size = Size(w * 0.46f, h * 0.54f),
                    cornerRadius = CornerRadius(6f, 6f)
                )
                drawLine(
                    color = accent,
                    start = Offset(w * 0.62f, h * 0.80f),
                    end = Offset(w * 0.82f, h * 0.80f),
                    strokeWidth = 3f,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = Color.White,
                    radius = 4.5f,
                    center = Offset(w * 0.72f, h * 0.41f)
                )
            }
        }
    }
}
