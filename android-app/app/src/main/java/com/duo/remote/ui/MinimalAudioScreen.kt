package com.duo.remote.ui

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tablet
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.SuperDeviceEngine
import com.duo.remote.core.SuperDeviceFormFactor
import com.duo.remote.core.TrackInfo
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private data class MinimalAudioSpeakerNode(
    val id: String,
    val name: String,
    val os: String,
    val active: Boolean
)

/**
 * Ultra-minimalist Apple / Super Device–inspired Audio Hub for DUO Android Minimalist Mode:
 * - Same serene terracotta orbital stage as "Thiết bị":
 *   Center Host orb = Play/Pause or Stream All Apps; Surrounding speaker orbs = connected devices.
 * - Clean independent volume control & floating Now-Playing dock + compact Track Drawer.
 * - Full D-Pad / TV Remote navigable.
 */
@Composable
fun MinimalAudioScreen(
    client: DuoClient,
    state: DuoUiState,
    windowsTracks: List<TrackInfo>,
    androidTracks: List<TrackInfo>,
    onRunInBackground: () -> Unit = {}
) {
    val hostClients by client.hostClients.collectAsState()
    val allTracks = remember(windowsTracks, androidTracks) {
        (windowsTracks + androidTracks).distinctBy { "${it.source}:${it.id}" }
    }
    val speakers = remember(state.connected, state.hostName, state.remoteOs, state.remoteDeviceId, hostClients) {
        buildList {
            if (state.connected && state.hostName.isNotBlank()) {
                add(
                    MinimalAudioSpeakerNode(
                        id = state.remoteDeviceId.ifBlank { state.hostIp.ifBlank { "host" } },
                        name = state.hostName,
                        os = state.remoteOs.ifBlank { "windows" },
                        active = state.musicPlaying || state.liveAudioDirection != "off"
                    )
                )
            }
            hostClients.forEach { hc ->
                if (none { it.id == hc.peerId }) {
                    add(
                        MinimalAudioSpeakerNode(
                            id = hc.peerId,
                            name = hc.deviceName,
                            os = hc.platform.ifBlank { "android" },
                            active = state.musicPlaying || state.liveAudioDirection != "off"
                        )
                    )
                }
            }
        }
    }

    var showTrackSheet by remember { mutableStateOf(false) }
    var showVolumeControl by remember { mutableStateOf(false) }
    val isLiveAppMode = state.liveAudioDirection != "off"
    val isActiveAudio = state.musicPlaying || isLiveAppMode
    val isDark = DuoColors.isDark
    val selfName = Build.MODEL?.ifBlank { "Android" } ?: "Android"
    val centerFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(100L)
        runCatching { centerFocus.requestFocus() }
    }

    val pulse = rememberInfiniteTransition(label = "minAudioPulse")
    val wavePhase by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "audioWave"
    )
    val floatPhase by pulse.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(6400, easing = LinearEasing), RepeatMode.Restart),
        label = "speakerFloat"
    )

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoColors.Canvas)
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val minDimPx = min(widthPx, heightPx)
        val cx = widthPx / 2f
        val cy = heightPx * 0.42f
        val centerRadiusPx = (minDimPx * 0.135f).coerceIn(with(density) { 42.dp.toPx() }, with(density) { 58.dp.toPx() })
        val orbRadiusPx = (minDimPx * 0.088f).coerceIn(with(density) { 27.dp.toPx() }, with(density) { 36.dp.toPx() })
        val orbitPx = (minDimPx * 0.31f).coerceIn(centerRadiusPx + orbRadiusPx + with(density) { 28.dp.toPx() }, heightPx * 0.34f)
        val centerRadiusDp = with(density) { centerRadiusPx.toDp() }
        val orbRadiusDp = with(density) { orbRadiusPx.toDp() }
        val accentColor = DuoColors.Accent

        // 1. Minimalist warm terracotta acoustic rings
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(cx, cy)
            val r1 = centerRadiusPx + with(density) { 30.dp.toPx() }
            val r2 = orbitPx
            val r3 = orbitPx + with(density) { 54.dp.toPx() }

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = if (isActiveAudio) 0.24f else 0.14f),
                        accentColor.copy(alpha = 0.05f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = r3 * 1.1f
                ),
                radius = r3 * 1.1f,
                center = center
            )
            drawCircle(accentColor.copy(alpha = if (isDark) 0.18f else 0.12f), r1, center, style = Stroke(1.5f))
            drawCircle(accentColor.copy(alpha = if (isDark) 0.12f else 0.08f), r2, center, style = Stroke(1.3f))
            drawCircle(accentColor.copy(alpha = if (isDark) 0.07f else 0.05f), r3, center, style = Stroke(1.1f))

            if (isActiveAudio) {
                drawCircle(
                    color = accentColor.copy(alpha = (1f - wavePhase) * 0.45f),
                    radius = centerRadiusPx + (r3 - centerRadiusPx) * wavePhase,
                    center = center,
                    style = Stroke(width = 2.6f)
                )
            }
        }

        // 2. Top-center compact audio mode switch (Phát mọi app <-> Thư viện nhạc)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 10.dp)
                .clip(CircleShape)
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, CircleShape)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            listOf(
                false to "Thư viện",
                true to "Mọi ứng dụng"
            ).forEach { (appMode, label) ->
                val active = isLiveAppMode == appMode
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (active) DuoColors.Accent else Color.Transparent)
                        .duoInteractive(CircleShape, focusColor = if (active) Color.White else DuoColors.Accent) {
                            if (appMode && !isLiveAppMode) {
                                client.toggleLiveAudioBridge("android_to_win")
                                onRunInBackground()
                            } else if (!appMode && isLiveAppMode) {
                                client.toggleLiveAudioBridge("off")
                            }
                        }
                        .padding(horizontal = 13.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (active) Color.White else DuoColors.InkSecondary
                    )
                }
            }
        }

        // 3. Center Audio Hub Orb (1-tap Play/Pause or Stream All Apps)
        Box(
            modifier = Modifier
                .offset {
                    IntOffset((cx - centerRadiusPx).roundToInt(), (cy - centerRadiusPx).roundToInt())
                }
                .size(centerRadiusDp * 2),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .shadow(16.dp, CircleShape, ambientColor = DuoColors.Accent, spotColor = DuoColors.Accent)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFFF48144), Color(0xFFD95D24), Color(0xFFB34212))
                        )
                    )
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    .focusRequester(centerFocus)
                    .duoInteractive(CircleShape, focusColor = Color.White) {
                        if (isLiveAppMode) {
                            client.toggleLiveAudioBridge("off")
                        } else if (state.currentTrack != null) {
                            client.toggleMusicPlayPause()
                        } else if (allTracks.isNotEmpty()) {
                            client.playTrackSyncedFromUi(allTracks.first())
                        } else {
                            client.toggleLiveAudioBridge("android_to_win")
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        isLiveAppMode -> Icons.Default.GraphicEq
                        state.musicPlaying -> Icons.Default.Pause
                        else -> Icons.Default.PlayArrow
                    },
                    contentDescription = "Phát / Tạm dừng",
                    tint = Color.White,
                    modifier = Modifier.size(centerRadiusDp * 0.85f)
                )
            }
            if (speakers.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.5.dp, DuoColors.Accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("${speakers.size}", fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, color = DuoColors.Accent)
                }
            }
        }

        // Center label
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (cx - with(density) { 95.dp.toPx() }).roundToInt(),
                        (cy + centerRadiusPx + with(density) { 8.dp.toPx() }).roundToInt()
                    )
                }
                .width(190.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = when {
                    isLiveAppMode -> "Đang phát mọi ứng dụng"
                    state.currentTrack != null -> state.currentTrack.title
                    else -> selfName
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DuoColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }

        // 4. Connected Speaker Orbs floating around the Audio Hub
        speakers.forEachIndexed { idx, sp ->
            val deg = when (speakers.size) {
                1 -> -90.0
                2 -> if (idx == 0) -140.0 else -40.0
                else -> -155.0 + (130.0 * idx) / (speakers.size - 1).coerceAtLeast(1)
            }
            val rad = deg * PI / 180.0
            val phase = (sp.id.hashCode() and 0xFF) * 0.08f
            val floatDy = sin((floatPhase + phase).toDouble()).toFloat() * with(density) { 4.dp.toPx() }
            val sx = (cx + cos(rad) * orbitPx).toFloat()
            val sy = (cy + sin(rad) * orbitPx).toFloat() + floatDy
            val boxHalfW = with(density) { 54.dp.toPx() }
            val ff = SuperDeviceEngine.classifyFormFactor(sp.name, sp.os)

            Column(
                modifier = Modifier
                    .offset { IntOffset((sx - boxHalfW).roundToInt(), (sy - orbRadiusPx).roundToInt()) }
                    .width(108.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(modifier = Modifier.size(orbRadiusDp * 2), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .shadow(8.dp, CircleShape)
                            .clip(CircleShape)
                            .background(
                                if (sp.active) {
                                    Brush.radialGradient(listOf(Color(0xFFF0834A), Color(0xFFD95D24)))
                                } else if (isDark) {
                                    Brush.radialGradient(listOf(Color(0xFF2E2E37), Color(0xFF1C1C22)))
                                } else {
                                    Brush.radialGradient(listOf(Color.White, Color(0xFFF1EDE6)))
                                }
                            )
                            .border(1.dp, if (sp.active) Color.White.copy(alpha = 0.35f) else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape, focusColor = if (sp.active) Color.White else DuoColors.Accent) {
                                showVolumeControl = !showVolumeControl
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (ff) {
                                SuperDeviceFormFactor.LAPTOP -> Icons.Default.Computer
                                SuperDeviceFormFactor.TABLET -> Icons.Default.Tablet
                                SuperDeviceFormFactor.TV -> Icons.Default.Tv
                                SuperDeviceFormFactor.SPEAKER -> Icons.Default.Speaker
                                else -> Icons.Default.Smartphone
                            },
                            contentDescription = sp.name,
                            tint = if (sp.active) Color.White else DuoColors.InkPrimary,
                            modifier = Modifier.size(orbRadiusDp * 0.85f)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (-1).dp, y = (-1).dp)
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(if (sp.active) Color(0xFF22C55E) else DuoColors.Accent)
                            .border(2.dp, DuoColors.Canvas, CircleShape)
                    )
                }
                Text(
                    text = sp.name,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 5. Minimalist Floating Bottom Now-Playing & Independent Volume Dock
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .widthIn(max = 460.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (showVolumeControl) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val volPct = (state.musicVolume * 100f).roundToInt().coerceIn(0, 100)
                    Icon(
                        if (volPct <= 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = null,
                        tint = DuoColors.Accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Slider(
                        value = state.musicVolume.coerceIn(0f, 1f),
                        onValueChange = {
                            client.setMusicVolume(it)
                            client.setLocalSystemVolume((it * 100f).roundToInt())
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(
                            thumbColor = DuoColors.Accent,
                            activeTrackColor = DuoColors.Accent,
                            inactiveTrackColor = DuoColors.Hairline
                        )
                    )
                    Text("$volPct%", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkSecondary)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { showTrackSheet = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Danh sách nhạc", tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                isLiveAppMode -> "Phát nền mọi ứng dụng"
                                state.currentTrack != null -> state.currentTrack.title
                                allTracks.isNotEmpty() -> "${allTracks.size} bài nhạc sẵn sàng"
                                else -> "Chạm tâm để phát âm thanh"
                            },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val dockVolPct = (state.musicVolume * 100f).roundToInt().coerceIn(0, 100)
                        Text(
                            text = if (speakers.isNotEmpty()) "${speakers.size} loa kết nối · Âm lượng $dockVolPct%"
                            else "Âm lượng cục bộ $dockVolPct%",
                            fontSize = 10.sp,
                            color = DuoColors.InkMuted,
                            maxLines = 1
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .duoInteractive(CircleShape) { client.skipTrack(-1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Bài trước", tint = DuoColors.InkPrimary, modifier = Modifier.size(18.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape, focusColor = Color.White) {
                                if (state.currentTrack != null) client.toggleMusicPlayPause()
                                else if (allTracks.isNotEmpty()) client.playTrackSyncedFromUi(allTracks.first())
                                else client.toggleLiveAudioBridge(if (isLiveAppMode) "off" else "android_to_win")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (state.musicPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Phát / Tạm dừng",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .duoInteractive(CircleShape) { client.skipTrack(1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Bài tiếp", tint = DuoColors.InkPrimary, modifier = Modifier.size(18.dp))
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (showVolumeControl) DuoColors.AccentSoft else Color.Transparent)
                            .duoInteractive(CircleShape) { showVolumeControl = !showVolumeControl },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Âm lượng",
                            tint = if (showVolumeControl) DuoColors.Accent else DuoColors.InkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }

    if (showTrackSheet) {
        Dialog(
            onDismissRequest = { showTrackSheet = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.9f)
                    .widthIn(max = 440.dp)
                    .heightIn(max = 460.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Thư viện âm thanh (${allTracks.size})", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .duoInteractive(CircleShape) { showTrackSheet = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(14.dp))
                    }
                }
                if (allTracks.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "Chưa có bài nhạc nào. Chuyển sang \"Mọi ứng dụng\" để phát nhạc từ YouTube / Spotify.",
                            fontSize = 12.sp,
                            color = DuoColors.InkMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(allTracks, key = { "${it.source}:${it.id}" }) { tr ->
                            val isCur = state.currentTrack?.id == tr.id && state.currentTrack.source == tr.source
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isCur) DuoColors.AccentSoft else DuoColors.Canvas)
                                    .border(1.dp, if (isCur) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(14.dp))
                                    .duoInteractive(RoundedCornerShape(14.dp)) {
                                        client.playTrackSyncedFromUi(tr)
                                        showTrackSheet = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = if (isCur) DuoColors.Accent else DuoColors.InkMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        tr.title,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium,
                                        color = if (isCur) DuoColors.Accent else DuoColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${tr.artist.ifBlank { tr.source.uppercase() }} · ${tr.ext.uppercase()}",
                                        fontSize = 10.5.sp,
                                        color = DuoColors.InkMuted,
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
}
