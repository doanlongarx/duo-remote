package com.duo.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.media.SpatialAudioConfig
import com.duo.remote.media.SpatialAudioEngine
import com.duo.remote.media.SpatialComputeOptions
import com.duo.remote.media.SpatialSpeakerConfig
import com.duo.remote.media.SpatialSpeakerInput
import com.duo.remote.media.SpatialViewport
import kotlin.math.roundToInt

data class SpatialSpeakerDeviceUi(
    val deviceId: String,
    val name: String,
    val os: String, // "windows" | "android"
    val isHost: Boolean,
    val baseSyncDelayMs: Double = 0.0
)

data class SpatialCalibrationRowUi(
    val deviceId: String,
    val name: String,
    val stable: Boolean,
    val measuredRmsDb: Double,
    val snrDb: Double,
    val residualMs: Double,
    val measuredDistanceM: Double? = null,
    val distanceSpreadCm: Double? = null,
    val distanceBand: String? = null,
    val distanceNote: String? = null,
    val azimuthDeg: Int? = null,
    val speakerRole: String? = null,
    val directionMethod: String? = null,
    val distanceOnly: Boolean = false,
    val warning: String? = null
)

data class SpatialCalibrationUiState(
    val running: Boolean = false,
    val mode: String? = null, // "calibrate" | "verify"
    val progressText: String = "",
    val errorText: String = "",
    val rows: List<SpatialCalibrationRowUi> = emptyList()
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SpatialSpeakerArrangement(
    devices: List<SpatialSpeakerDeviceUi>,
    config: SpatialAudioConfig,
    onChangeConfig: (SpatialAudioConfig, delayImmediate: Boolean) -> Unit,
    onResetLayout: () -> Unit,
    onResetMicCalibration: () -> Unit,
    onRunCalibration: () -> Unit = {},
    onRunVerification: () -> Unit = {},
    calibrationState: SpatialCalibrationUiState = SpatialCalibrationUiState()
) {
    var zoom by remember { mutableFloatStateOf(0.85f) }
    var expandedFullscreen by remember { mutableStateOf(false) }
    var editingDistDevice by remember { mutableStateOf<Pair<SpatialSpeakerDeviceUi, SpatialSpeakerConfig>?>(null) }
    var distInput by remember { mutableStateOf("") }

    val resolved = remember(devices, config) {
        var clientIdx = 0
        devices.map { d ->
            val sp = SpatialAudioEngine.ensureSpeakerConfig(
                config,
                d.deviceId,
                d.isHost,
                if (d.isHost) -1 else clientIdx++
            )
            d to sp
        }
    }

    val computedMap = remember(resolved, config.mode, config.attenuationK, config.masterGainDb) {
        val list = SpatialAudioEngine.computeSpatialParams(
            resolved.map { (d, sp) ->
                SpatialSpeakerInput(
                    deviceId = d.deviceId,
                    xMeters = sp.xMeters,
                    yMeters = sp.yMeters,
                    manualTrimDb = sp.manualTrimDb,
                    micGainOffsetDb = sp.micGainOffsetDb,
                    micDelayOffsetMs = sp.micDelayOffsetMs,
                    baseSyncDelayMs = d.baseSyncDelayMs.coerceIn(0.0, 25.0),
                    isMicCalibrated = sp.lastCalibration?.stable == true
                )
            },
            SpatialComputeOptions(
                mode = config.mode,
                attenuationK = config.attenuationK,
                masterGainDb = config.masterGainDb
            )
        )
        list.associateBy { it.deviceId }
    }

    fun updateSpeaker(deviceId: String, updater: (SpatialSpeakerConfig) -> SpatialSpeakerConfig, delayImmediate: Boolean) {
        val cur = resolved.firstOrNull { it.first.deviceId == deviceId }?.second ?: return
        val next = updater(cur)
        onChangeConfig(
            config.copy(speakers = config.speakers + (deviceId to next)),
            delayImmediate
        )
    }

    fun fitAllSpeakers() {
        val maxAbs = resolved.maxOfOrNull { maxOf(kotlin.math.abs(it.second.xMeters), kotlin.math.abs(it.second.yMeters)) } ?: 1.2
        val fitZoom = ((150.0 / maxAbs.coerceAtLeast(0.8)) * config.gridCellMeters / 40.0).toFloat()
        zoom = fitZoom.coerceIn(0.25f, 3.0f)
    }

    val spatialCanvasContent: @Composable (Modifier, Boolean) -> Unit = { boxMod, isFs ->
        BoxWithConstraints(
            modifier = boxMod
                .clip(RoundedCornerShape(if (isFs) 14.dp else 18.dp))
                .background(DuoColors.Canvas2DGrey)
                .border(1.dp, if (DuoColors.isDark) Color(0xFF4B4B56) else Color(0xFFBDBAB3), RoundedCornerShape(if (isFs) 14.dp else 18.dp))
        ) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val baseCellPx = with(density) { 40.dp.toPx() }.toDouble()

            val view = remember(widthPx, heightPx, baseCellPx, zoom, config.gridCellMeters) {
                SpatialViewport(
                    widthPx = widthPx.toDouble(),
                    heightPx = heightPx.toDouble(),
                    gridCellMeters = config.gridCellMeters,
                    baseCellPx = baseCellPx,
                    zoom = zoom.toDouble()
                )
            }
            val (centerX, centerY) = SpatialAudioEngine.metersToPixels(0.0, 0.0, view)
            val gridDotColor = DuoColors.GridDot2D
            val gridRayColor = DuoColors.GridRay2D
            val ringMinorColor = if (DuoColors.isDark) Color(0x28FFFFFF) else Color(0x280B0B0B)

            Canvas(modifier = Modifier.fillMaxSize()) {
                val cellPx = (baseCellPx * zoom).toFloat().coerceAtLeast(16f)
                val dotStep = (cellPx / 2f).coerceAtLeast(12f)
                var x = (size.width / 2f) % dotStep
                while (x < size.width) {
                    var y = (size.height / 2f) % dotStep
                    while (y < size.height) {
                        drawCircle(gridDotColor, radius = 1.5f, center = Offset(x, y))
                        y += dotStep
                    }
                    x += dotStep
                }
                listOf(0.5, 1.0, 2.0, 3.0, 5.0).forEach { rM ->
                    val rPx = ((rM * baseCellPx * zoom) / config.gridCellMeters.coerceAtLeast(0.1)).toFloat()
                    if (rPx in 22f..maxOf(size.width, size.height)) {
                        val major = rM == 1.0 || rM == 2.0 || rM == 5.0
                        drawCircle(
                            color = if (major) Color(0x66EA6526) else ringMinorColor,
                            radius = rPx,
                            center = Offset(centerX.toFloat(), centerY.toFloat()),
                            style = Stroke(width = if (major) 1.6f else 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
                        )
                    }
                }
                resolved.forEach { (_, sp) ->
                    val (sx, sy) = SpatialAudioEngine.metersToPixels(sp.xMeters, sp.yMeters, view)
                    drawLine(
                        color = gridRayColor,
                        start = Offset(centerX.toFloat(), centerY.toFloat()),
                        end = Offset(sx.toFloat(), sy.toFloat()),
                        strokeWidth = 2f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f))
                    )
                }
            }

            // Distance pills (tappable to input exact 0.1m)
            resolved.forEach { (d, sp) ->
                val (sx, sy) = SpatialAudioEngine.metersToPixels(sp.xMeters, sp.yMeters, view)
                val comp = computedMap[d.deviceId]
                val mx = ((centerX + sx) * 0.5).roundToInt()
                val my = ((centerY + sy) * 0.5).roundToInt()
                Box(
                    modifier = Modifier
                        .offset { IntOffset(mx - with(density) { 22.dp.roundToPx() }, my - with(density) { 10.dp.roundToPx() }) }
                        .clip(CircleShape)
                        .background(Color.White)
                        .border(1.dp, DuoColors.Accent, CircleShape)
                        .duoInteractive(CircleShape) {
                            distInput = String.format("%.1f", comp?.distanceM ?: 1.0)
                            editingDistDevice = d to sp
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        "${String.format("%.1f", comp?.distanceM ?: 1.0)} m",
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF0A0A0A)
                    )
                }
            }

            // Fixed Listener at (0, 0)
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            centerX.roundToInt() - with(density) { 21.dp.roundToPx() },
                            centerY.roundToInt() - with(density) { 21.dp.roundToPx() }
                        )
                    }
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF0B0B0B))
                    .border(2.dp, DuoColors.Accent, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Headphones, contentDescription = "Listener", tint = Color.White, modifier = Modifier.size(15.dp))
                    Text("0,0", fontSize = 8.sp, color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            // Floating Fullscreen Expand/Exit Button at top-right corner of 2D canvas
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC0D0D0F))
                    .border(1.dp, DuoColors.Accent, CircleShape)
                    .duoInteractive(CircleShape) { expandedFullscreen = !expandedFullscreen }
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    if (isFs) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (isFs) "Thu nhỏ" else "Phóng to toàn màn hình",
                    tint = DuoColors.Accent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    if (isFs) "Thu gọn" else "Mở rộng",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.Accent
                )
            }

            // Draggable Compact Speaker Cards (default 50% transparency, configurable in Settings)
            val cardTransparencyPct = config.speakerCardTransparencyPct.coerceIn(0, 100)
            val cardBgAlpha = (100 - cardTransparencyPct) / 100f
            resolved.forEach { (d, sp) ->
                val (sx, sy) = SpatialAudioEngine.metersToPixels(sp.xMeters, sp.yMeters, view)
                val comp = computedMap[d.deviceId]
                val cardWdp = if (maxWidth < 360.dp) 96.dp else 106.dp
                val cardWpx = with(density) { cardWdp.roundToPx() }
                val cardHpx = with(density) { 58.dp.roundToPx() }
                val left = (sx.roundToInt() - cardWpx / 2).coerceIn(4, (widthPx.roundToInt() - cardWpx - 4).coerceAtLeast(4))
                val top = (sy.roundToInt() - cardHpx / 2).coerceIn(4, (heightPx.roundToInt() - cardHpx - 4).coerceAtLeast(4))
                val useDarkCard = DuoColors.isDark || d.isHost
                val cardBgColor = if (useDarkCard) {
                    Color(0xFF151517).copy(alpha = cardBgAlpha)
                } else {
                    Color.White.copy(alpha = cardBgAlpha)
                }
                val cardBorderColor = when {
                    d.isHost -> DuoColors.Accent
                    DuoColors.isDark -> Color(0x55EA6526)
                    else -> Color(0xFFD5D0C5)
                }

                Column(
                    modifier = Modifier
                        .offset { IntOffset(left, top) }
                        .width(cardWdp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(cardBgColor)
                        .border(1.5.dp, cardBorderColor, RoundedCornerShape(10.dp))
                        .pointerInput(d.deviceId, zoom, isFs) {
                            var curPx = sx
                            var curPy = sy
                            detectDragGestures(
                                onDrag = { change, dragAmount ->
                                    change.consume()
                                    curPx += dragAmount.x
                                    curPy += dragAmount.y
                                    val (xm, ym) = SpatialAudioEngine.pixelsToMeters(curPx, curPy, view, snap = true)
                                    updateSpeaker(d.deviceId, { it.copy(xMeters = xm, yMeters = ym) }, delayImmediate = false)
                                },
                                onDragEnd = {
                                    val (xm, ym) = SpatialAudioEngine.pixelsToMeters(curPx, curPy, view, snap = true)
                                    updateSpeaker(d.deviceId, { it.copy(xMeters = xm, yMeters = ym) }, delayImmediate = true)
                                }
                            )
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                        Icon(
                            if (d.os == "windows") Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                            contentDescription = null,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(10.dp)
                        )
                        Text(
                            d.name,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (useDarkCard) DuoColors.InkPrimary else Color(0xFF0B0B0B),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        SpatialAudioEngine.classifySpeakerPositionRole(sp.xMeters, sp.yMeters),
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoColors.Accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "${String.format("%.1f", comp?.distanceM ?: 1.0)}m",
                            fontSize = 8.5.sp,
                            color = if (useDarkCard) Color(0xFFB4AFA6) else Color(0xFF55524C)
                        )
                        Text(
                            "${if ((comp?.finalGainDb ?: 0.0) >= 0) "+" else ""}${String.format("%.1f", comp?.finalGainDb ?: 0.0)}dB",
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.Accent
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${String.format("%.1f", comp?.acousticDelayMs ?: 0.0)}ms",
                            fontSize = 8.sp,
                            color = if (useDarkCard) Color(0xFF9A968F) else Color(0xFF6B6760)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .border(1.dp, Color(0x66EA6526), RoundedCornerShape(4.dp))
                                    .duoInteractive(RoundedCornerShape(4.dp)) {
                                        updateSpeaker(d.deviceId, { it.copy(manualTrimDb = SpatialAudioEngine.snapMeters(it.manualTrimDb - 0.5)) }, true)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = null, tint = if (useDarkCard) DuoColors.InkPrimary else Color.Black, modifier = Modifier.size(9.dp))
                            }
                            Text(
                                "${if (sp.manualTrimDb >= 0) "+" else ""}${String.format("%.1f", sp.manualTrimDb)}",
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (useDarkCard) DuoColors.InkPrimary else Color.Black
                            )
                            Box(
                                modifier = Modifier
                                    .size(15.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .border(1.dp, Color(0x66EA6526), RoundedCornerShape(4.dp))
                                    .duoInteractive(RoundedCornerShape(4.dp)) {
                                        updateSpeaker(d.deviceId, { it.copy(manualTrimDb = SpatialAudioEngine.snapMeters(it.manualTrimDb + 0.5)) }, true)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, tint = if (useDarkCard) DuoColors.InkPrimary else Color.Black, modifier = Modifier.size(9.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Compact Header + Unified Single Zoom/Fit/Fullscreen/Reset Toolbar (maximizes 2D canvas size!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Rounded.Speaker, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                Text(
                    "LOA KHÔNG GIAN 2D (${devices.size})",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { zoom = (zoom - 0.15f).coerceIn(0.25f, 3.0f) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ZoomOut, contentDescription = "Thu nhỏ", tint = DuoColors.InkPrimary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { fitAllSpeakers() }
                        .padding(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text("${(zoom * 100).roundToInt()}%", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { zoom = (zoom + 0.15f).coerceIn(0.25f, 3.0f) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ZoomIn, contentDescription = "Phóng to", tint = DuoColors.InkPrimary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onResetLayout() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset", tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                }
            }
        }

        // LARGE Inline 2D Spatial Canvas (420dp tall — nearly 2x larger for effortless dragging + 1-tap Fullscreen button!)
        spatialCanvasContent(Modifier.fillMaxWidth().height(420.dp), false)

        // Compact Mode toggle + Vừa khung + Master Gain below the big 2D stage
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("auto" to "Tự động", "manual" to "Tinh chỉnh tay").forEach { (m, label) ->
                val active = config.mode == m
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) DuoColors.Accent else DuoColors.Canvas)
                        .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onChangeConfig(config.copy(mode = m), true) }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        label,
                        fontSize = 10.5.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                        color = if (active) DuoColors.OnAccent else DuoColors.InkPrimary
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .duoInteractive(CircleShape) { fitAllSpeakers() }
                    .padding(horizontal = 9.dp, vertical = 5.dp)
            ) {
                Text("Vừa khung", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(DuoColors.Canvas)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("Master Gain", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
            Slider(
                value = config.masterGainDb.toFloat(),
                onValueChange = { onChangeConfig(config.copy(masterGainDb = (it * 2f).roundToInt() / 2.0), false) },
                valueRange = -12f..12f,
                modifier = Modifier.weight(1f).height(24.dp),
                colors = SliderDefaults.colors(
                    thumbColor = DuoColors.Accent,
                    activeTrackColor = DuoColors.Accent,
                    inactiveTrackColor = DuoColors.Hairline
                )
            )
            Text(
                "${if (config.masterGainDb >= 0) "+" else ""}${String.format("%.1f", config.masterGainDb)} dB",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.Accent
            )
        }

        // Host Mic Calibration Toolbar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(DuoColors.Canvas)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "Hướng dẫn: Đặt micro (hoặc điện thoại/laptop làm Host) đúng tại vị trí người nghe; giữ yên lặng vài giây.",
                fontSize = 10.5.sp,
                color = DuoColors.InkSecondary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (config.measureDistanceBySound) DuoColors.Accent.copy(alpha = 0.14f) else DuoColors.Surface)
                        .border(
                            1.dp,
                            if (config.measureDistanceBySound) DuoColors.Accent else DuoColors.Hairline,
                            CircleShape
                        )
                        .duoInteractive(CircleShape, enabled = !calibrationState.running) {
                            onChangeConfig(
                                config.copy(measureDistanceBySound = !config.measureDistanceBySound),
                                false
                            )
                        }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(14.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (config.measureDistanceBySound) DuoColors.Accent else Color.Transparent)
                            .border(
                                1.2.dp,
                                if (config.measureDistanceBySound) DuoColors.Accent else DuoColors.InkSecondary,
                                RoundedCornerShape(4.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (config.measureDistanceBySound) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = DuoColors.OnAccent,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    Text(
                        "Xác định khoảng cách bằng sóng âm",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Accent)
                        .duoInteractive(CircleShape, enabled = !calibrationState.running && devices.isNotEmpty()) { onRunCalibration() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(13.dp))
                    Text(
                        if (calibrationState.running && calibrationState.mode == "calibrate") "Đang đo..." else "Đo & Cân bằng bằng Micro Host",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.OnAccent
                    )
                }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.ActivePillBg)
                        .duoInteractive(CircleShape, enabled = !calibrationState.running && devices.size >= 2) { onRunVerification() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Straighten, contentDescription = null, tint = DuoColors.OnActivePill, modifier = Modifier.size(13.dp))
                    Text(
                        if (calibrationState.running && calibrationState.mode == "distance") "Đang đo khoảng cách..." else "Đo khoảng cách",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.OnActivePill
                    )
                }
                if (devices.size >= 2) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape, enabled = !calibrationState.running) {
                                val nextSpeakers = config.speakers.toMutableMap()
                                var idx = 0
                                devices.forEach { d ->
                                    if (!d.isHost) {
                                        val cur = SpatialAudioEngine.ensureSpeakerConfig(config, d.deviceId, false, idx++)
                                        nextSpeakers[d.deviceId] = cur.copy(yMeters = -cur.yMeters)
                                    }
                                }
                                onChangeConfig(config.copy(speakers = nextSpeakers), true)
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text("↕ Đảo Trước/Sau", fontSize = 10.5.sp, color = DuoColors.InkPrimary)
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape, enabled = !calibrationState.running) { onResetMicCalibration() }
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Reset hiệu chỉnh Micro", fontSize = 10.5.sp, color = DuoColors.InkPrimary)
                }
            }
            if (calibrationState.progressText.isNotBlank()) {
                Text(calibrationState.progressText, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.Accent)
            }
            if (calibrationState.errorText.isNotBlank()) {
                Text(calibrationState.errorText, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFDC2626))
            }
            calibrationState.rows.forEach { r ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, if (r.stable && r.warning == null) DuoColors.Hairline else Color(0x66DC2626), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(r.name, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                    val detailText = if (r.distanceOnly) {
                        if (r.measuredDistanceM != null) {
                            "${String.format("%.2f", r.measuredDistanceM)} m" +
                                (if (!r.speakerRole.isNullOrBlank()) " · ${r.speakerRole}" else "") +
                                (if (r.azimuthDeg != null) " (${if (r.azimuthDeg >= 0) "+" else ""}${r.azimuthDeg}°)" else "") +
                                (when (r.directionMethod) {
                                    "trilateration_2d" -> " · Giao hội 2D"
                                    "stereo_tdoa" -> " · Hướng L/R"
                                    else -> ""
                                }) +
                                (if (r.distanceSpreadCm != null) " · ±${String.format("%.1f", r.distanceSpreadCm)}cm" else "") +
                                " · ✓ 2D"
                        } else {
                            "⚠ ${r.distanceNote ?: "Không đo được — chạm số mét để nhập tay"}"
                        }
                    } else {
                        val distPrefix = when {
                            r.measuredDistanceM != null ->
                                "${String.format("%.2f", r.measuredDistanceM)}m" +
                                    (if (r.distanceSpreadCm != null) " (±${String.format("%.1f", r.distanceSpreadCm)}cm" else "") +
                                    (if (r.distanceBand != null) " · ${r.distanceBand}" else "") +
                                    (if (r.distanceSpreadCm != null) ")" else "") + " · "
                            !r.distanceNote.isNullOrBlank() -> "[${r.distanceNote}] · "
                            else -> ""
                        }
                        "${distPrefix}RMS ${String.format("%.1f", r.measuredRmsDb)}dB · SNR ${String.format("%.1f", r.snrDb)}dB · ${if (r.residualMs >= 0) "+" else ""}${String.format("%.2f", r.residualMs)}ms"
                    }
                    Text(
                        detailText,
                        fontSize = 9.5.sp,
                        color = if (r.stable && r.warning == null) DuoColors.InkSecondary else Color(0xFFDC2626)
                    )
                }
            }
        }
    }

    if (expandedFullscreen) {
        Dialog(
            onDismissRequest = { expandedFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DuoColors.Canvas)
                    .padding(10.dp),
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
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.Speaker, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                        Text(
                            "BỐ TRÍ LOA 2D (${devices.size})",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { zoom = (zoom - 0.15f).coerceIn(0.25f, 3.0f) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.ZoomOut, contentDescription = "Thu nhỏ", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { fitAllSpeakers() }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Text("${(zoom * 100).roundToInt()}%", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { zoom = (zoom + 0.15f).coerceIn(0.25f, 3.0f) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.ZoomIn, contentDescription = "Phóng to", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { onResetLayout() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = "Reset", tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(DuoColors.ActivePillBg)
                                .duoInteractive(CircleShape) { expandedFullscreen = false },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Đóng", tint = DuoColors.OnActivePill, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                // Full-height interactive 2D stage!
                spatialCanvasContent(Modifier.fillMaxWidth().weight(1f), true)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Zoom", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    Slider(
                        value = zoom,
                        onValueChange = { zoom = it.coerceIn(0.25f, 3.0f) },
                        valueRange = 0.25f..3.0f,
                        modifier = Modifier.weight(1f).height(26.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = DuoColors.Accent,
                            activeTrackColor = DuoColors.Accent,
                            inactiveTrackColor = DuoColors.Hairline
                        )
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { fitAllSpeakers() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text("Vừa khung", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                    }
                }
            }
        }
    }

    editingDistDevice?.let { (dev, sp) ->
        AlertDialog(
            onDismissRequest = { editingDistDevice = null },
            title = { Text("Khoảng cách loa: ${dev.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = distInput,
                    onValueChange = { distInput = it },
                    label = { Text("Mét (0.1 – 10.0 m)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val v = distInput.replace(',', '.').toDoubleOrNull()
                        if (v != null) {
                            val (nx, ny) = SpatialAudioEngine.setSpeakerDistance(sp.xMeters, sp.yMeters, v)
                            updateSpeaker(dev.deviceId, { it.copy(xMeters = nx, yMeters = ny) }, true)
                        }
                        editingDistDevice = null
                    },
                    modifier = Modifier.duoFocusRing(CircleShape)
                ) {
                    Text("Áp dụng")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { editingDistDevice = null },
                    modifier = Modifier.duoFocusRing(CircleShape)
                ) {
                    Text("Hủy")
                }
            }
        )
    }
}
