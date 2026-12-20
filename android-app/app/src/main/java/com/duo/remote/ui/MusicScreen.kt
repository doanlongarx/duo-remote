package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.TrackInfo

private fun musicQualityScore(t: TrackInfo): Long {
    val sr = if (t.sampleRateHz > 0) t.sampleRateHz.toLong() else 44100L
    val bd = if (t.bitDepth > 0) t.bitDepth.toLong() else 16L
    val tier = when {
        t.isDsd -> 3L
        t.isLossless -> 2L
        else -> 1L
    }
    return tier * 100_000_000L + sr * bd
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MusicScreen(
    strings: DuoAndroidStrings,
    client: DuoClient,
    state: DuoUiState,
    windowsTracks: List<TrackInfo>,
    androidTracks: List<TrackInfo>,
    onRunInBackground: () -> Unit = {}
) {
    var selectedTab by remember { mutableStateOf("windows") }
    var searchQuery by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf("quality") } // quality | name | size | album
    var sortAsc by remember { mutableStateOf(false) }
    val rawTracks = if (selectedTab == "windows") windowsTracks else androidTracks
    val tracks = remember(rawTracks, searchQuery, sortBy, sortAsc) {
        val q = searchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) {
            rawTracks
        } else {
            rawTracks.filter {
                it.title.lowercase().contains(q) ||
                    it.artist.lowercase().contains(q) ||
                    it.album.lowercase().contains(q) ||
                    it.formatBadge.lowercase().contains(q) ||
                    it.ext.lowercase().contains(q)
            }
        }
        val cmp = when (sortBy) {
            "quality" -> compareBy<TrackInfo>({ musicQualityScore(it) }, { it.size }, { it.title.lowercase() })
            "size" -> compareBy<TrackInfo>({ it.size }, { it.title.lowercase() })
            "album" -> compareBy<TrackInfo>({ it.album.lowercase() }, { it.title.lowercase() })
            else -> compareBy<TrackInfo> { it.title.lowercase() }
        }
        if (sortAsc) matched.sortedWith(cmp) else matched.sortedWith(cmp.reversed())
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
                    EditorialKicker("Lossless Audio & Music Stream")
                    DualWeightHeadline(
                        if (metrics.isWide) {
                            listOf("Lossless " to false, "Audio " to true, "Every " to false, "Room" to true)
                        } else {
                            listOf("Lossless " to false, "Audio\n" to true, "Every " to false, "Room" to true)
                        },
                        fontSizeSp = metrics.headlineSizeSp
                    )
                }
                EditorialIndexRule("04", "04")
            }

            val controlsColumn: @Composable (Modifier) -> Unit = { mod ->
                Column(modifier = mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // Live 48kHz System Audio Bridge Card
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(DuoColors.HeroCard)
                            .border(1.dp, if (DuoColors.isDark) DuoColors.Hairline else Color.Transparent, RoundedCornerShape(22.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                                Text(strings.liveAudioBridge, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text("48kHz PCM", color = Color(0xFF9C9993), fontSize = 11.sp)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { client.toggleLiveAudioBridge("win_to_android") },
                                enabled = state.connected,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (state.liveAudioDirection == "win_to_android") DuoColors.Accent else Color.White,
                                    contentColor = if (state.liveAudioDirection == "win_to_android") Color.White else Color(0xFF0A0A0A)
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(
                                    if (state.liveAudioDirection == "win_to_android") strings.stopPcAudio else strings.listenPcAudio,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Button(
                                onClick = { client.toggleLiveAudioBridge("android_to_win") },
                                enabled = state.connected || state.isActingAsHost,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (state.liveAudioDirection == "android_to_win") DuoColors.Accent else Color(0xFF232323),
                                    contentColor = Color.White
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(
                                    if (state.liveAudioDirection == "android_to_win") strings.stopSending else strings.androidToPc,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(if (state.liveAudioDirection == "android_to_win") DuoColors.Accent.copy(alpha = 0.22f) else Color(0xFF1F1F24))
                                .border(1.dp, if (state.liveAudioDirection == "android_to_win") DuoColors.Accent else Color(0xFF36363F), CircleShape)
                                .duoInteractive(CircleShape) {
                                    if (state.liveAudioDirection != "android_to_win") {
                                        client.toggleLiveAudioBridge("android_to_win")
                                    }
                                    onRunInBackground()
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Chạy nền & Stream âm thanh từ mọi ứng dụng",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }

                    // Now Playing Deck
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.currentTrack?.title ?: strings.selectTrack,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = state.currentTrack?.let {
                                        val badge = it.formatBadge.ifBlank { it.ext.removePrefix(".").uppercase() }
                                        "${it.artist} · $badge"
                                    } ?: "DSD · FLAC · Lossless Pre-Cached Sync",
                                    fontSize = 11.5.sp,
                                    color = DuoColors.InkSecondary,
                                    maxLines = 1
                                )
                                Text(
                                    text = if (state.ptpRttUs > 0L) {
                                        "Cache: ${String.format("%.1f", state.musicCachedMb)} MB · Sync: ${if (state.musicSyncErrorUs >= 0) "+" else ""}${state.musicSyncErrorUs}µs · ${state.musicClockSkewPpm}ppm"
                                    } else {
                                        "Cache: ${String.format("%.1f", state.musicCachedMb)} MB · Sync Drift: ${state.musicSyncDriftMs}ms · RTT ${state.rttMs}ms"
                                    },
                                    fontSize = 10.sp,
                                    color = DuoColors.Accent,
                                    maxLines = 1
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .duoInteractive(CircleShape) { client.skipTrack(-1) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(20.dp))
                                }
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(DuoColors.InkPrimary)
                                        .duoInteractive(CircleShape) { client.toggleMusicPlayPause() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (state.musicPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = Color.White,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .duoInteractive(CircleShape) { client.skipTrack(1) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.SkipNext, contentDescription = "Next", modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        if (state.currentTrack != null && state.musicDurationMs > 0) {
                            Slider(
                                value = state.musicPositionMs.toFloat().coerceIn(0f, state.musicDurationMs.toFloat()),
                                onValueChange = { client.seekMusic(it.toInt()) },
                                valueRange = 0f..state.musicDurationMs.toFloat().coerceAtLeast(1f),
                                colors = SliderDefaults.colors(
                                    thumbColor = DuoColors.Accent,
                                    activeTrackColor = DuoColors.Accent,
                                    inactiveTrackColor = DuoColors.Hairline
                                )
                            )
                            if (state.musicPlaying || state.ptpRttUs > 0L) {
                                Text(
                                    text = "PTP Sync · ${(if (state.musicSyncErrorUs >= 0) "+" else "")}${state.musicSyncErrorUs}µs · ${if (state.musicClockSkewPpm >= 0) "+" else ""}${state.musicClockSkewPpm}ppm · RTT ${state.ptpRttUs}µs",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = DuoColors.Accent
                                )
                            }
                        }

                        if (state.actingAsAudioSyncHost) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(DuoColors.Accent.copy(alpha = 0.14f))
                                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                                Text(
                                    "Đang làm Host đồng bộ âm thanh dự phòng (tự trả lại khi Host gốc quay lại)",
                                    color = DuoColors.InkPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        if (state.musicSyncLagSkipped) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0xFFEF4444).copy(alpha = 0.16f))
                                    .border(1.dp, Color(0xFFEF4444).copy(alpha = 0.65f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Quá lag · Tạm bỏ qua khỏi nhóm đồng bộ",
                                    color = Color(0xFFEF4444),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(99.dp))
                                        .background(Color(0xFFEF4444))
                                        .duoInteractive(RoundedCornerShape(99.dp)) { client.retryAudioSync() }
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text("Thử lại", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        // Real Hardware Source Device Volume Control (Windows Master / Remote Android Media!)
                        if (state.connected) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(DuoColors.Canvas)
                                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(30.dp)
                                        .clip(CircleShape)
                                        .background(if (state.sourceVolumeMuted) DuoColors.Accent else DuoColors.InkPrimary)
                                        .duoInteractive(CircleShape) { client.toggleRemoteSourceMute() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (state.sourceVolumeMuted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                        contentDescription = "Mute Source",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "${strings.sourceVolumeLabel} (${state.hostName})",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = DuoColors.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (state.sourceVolumeMuted) "MUTE" else "${state.sourceVolumeLevel}%",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.Accent
                                        )
                                    }
                                    Slider(
                                        value = state.sourceVolumeLevel.toFloat(),
                                        onValueChange = { client.setRemoteSourceVolume(it.toInt()) },
                                        valueRange = 0f..100f,
                                        modifier = Modifier.height(26.dp),
                                        colors = SliderDefaults.colors(
                                            thumbColor = DuoColors.InkPrimary,
                                            activeTrackColor = DuoColors.Accent,
                                            inactiveTrackColor = DuoColors.Hairline
                                        )
                                    )
                                }
                            }
                        }

                        // Local Receiver Output Volume
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.VolumeUp, contentDescription = null, tint = DuoColors.InkSecondary, modifier = Modifier.size(15.dp))
                            Text(strings.localVolumeLabel, fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                            Slider(
                                value = state.musicVolume,
                                onValueChange = {
                                    client.setMusicVolume(it)
                                    client.setLocalSystemVolume((it * 100f).toInt())
                                },
                                valueRange = 0f..1f,
                                modifier = Modifier.weight(1f).height(26.dp),
                                colors = SliderDefaults.colors(
                                    thumbColor = DuoColors.InkPrimary,
                                    activeTrackColor = DuoColors.InkPrimary,
                                    inactiveTrackColor = DuoColors.Hairline
                                )
                            )
                            Text("${(state.musicVolume * 100).toInt()}%", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                    }
                }
            }

            val libraryColumn: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod
                        .clip(RoundedCornerShape(20.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LibraryTab("Windows (${windowsTracks.size})", selectedTab == "windows") { selectedTab = "windows" }
                        LibraryTab("Android (${androidTracks.size})", selectedTab == "android") { selectedTab = "android" }
                    }

                    // Search bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, tint = DuoColors.InkMuted, modifier = Modifier.size(16.dp))
                        Box(modifier = Modifier.weight(1f)) {
                            if (searchQuery.isEmpty()) {
                                Text(
                                    "Tìm bài hát, nghệ sĩ, album, định dạng...",
                                    fontSize = 12.sp,
                                    color = DuoColors.InkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = searchQuery,
                                onValueChange = { searchQuery = it },
                                singleLine = true,
                                textStyle = TextStyle(color = DuoColors.InkPrimary, fontSize = 12.sp),
                                cursorBrush = SolidColor(DuoColors.Accent),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (searchQuery.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .duoInteractive(CircleShape) { searchQuery = "" }
                                    .padding(2.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Xóa tìm kiếm", tint = DuoColors.InkMuted, modifier = Modifier.size(14.dp))
                            }
                        }
                    }

                    // Sort pills: Chất lượng, Name, Size, Album
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "quality" to "Chất lượng",
                            "name" to "Name",
                            "size" to "Size",
                            "album" to "Album"
                        ).forEach { (key, label) ->
                            val active = sortBy == key
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) DuoColors.Accent else DuoColors.Canvas)
                                    .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        if (sortBy == key) {
                                            sortAsc = !sortAsc
                                        } else {
                                            sortBy = key
                                            sortAsc = (key == "name" || key == "album")
                                        }
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    label,
                                    fontSize = 10.5.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    color = if (active) Color.White else DuoColors.InkSecondary
                                )
                                if (active) {
                                    Icon(
                                        if (sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(10.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (tracks.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = if (selectedTab == "windows") "Add music folders in Windows DUO to stream here."
                                else "No local audio files found on Android.",
                                fontSize = 12.5.sp,
                                color = DuoColors.InkMuted
                            )
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(tracks, key = { _, t -> "${t.source}:${t.id}" }) { index, track ->
                                val active = state.currentTrack?.id == track.id && state.currentTrack?.source == track.source
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (active) DuoColors.InkPrimary else Color.Transparent)
                                        .duoInteractive(RoundedCornerShape(12.dp)) { client.playTrackSyncedFromUi(track) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = (index + 1).toString().padStart(2, '0'),
                                            fontSize = 11.sp,
                                            color = if (active) DuoColors.Accent else DuoColors.InkMuted
                                        )
                                        Column {
                                            Text(
                                                track.title,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (active) Color.White else DuoColors.InkPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                track.artist,
                                                fontSize = 11.sp,
                                                color = if (active) Color(0xFFA4A19B) else DuoColors.InkSecondary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (active && state.musicPlaying) "Synced"
                                        else track.formatBadge.ifBlank { track.ext.removePrefix(".").uppercase() },
                                        fontSize = 10.sp,
                                        fontWeight = if (track.isDsd || track.isLossless) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (track.isDsd || active) DuoColors.Accent else DuoColors.InkMuted
                                    )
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
                    controlsColumn(Modifier.weight(0.95f).fillMaxHeight())
                    libraryColumn(Modifier.weight(1.15f).fillMaxHeight())
                }
            } else {
                controlsColumn(Modifier.fillMaxWidth())
                libraryColumn(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LibraryTab(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) DuoColors.InkPrimary else Color.Transparent)
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) Color.White else DuoColors.InkSecondary
        )
    }
}
