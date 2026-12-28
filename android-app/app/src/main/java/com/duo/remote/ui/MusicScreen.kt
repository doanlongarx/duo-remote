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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.TrackInfo
import com.duo.remote.media.AndroidCalSpeaker
import com.duo.remote.media.AuracastController
import com.duo.remote.media.HostMicCalibrator
import com.duo.remote.media.SpatialAudioConfig
import com.duo.remote.media.SpatialAudioEngine
import com.duo.remote.media.SpatialAudioStore
import com.duo.remote.media.SpatialComputeOptions
import com.duo.remote.media.SpatialSpeakerInput
import com.duo.remote.network.HotspotSyncState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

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
    spatialCardTransparencyPct: Int = 50,
    hasExternalNetwork: Boolean = true,
    hotspotState: HotspotSyncState = HotspotSyncState(),
    onStartHotspotSync: () -> Unit = {},
    onStopHotspotSync: () -> Unit = {},
    onOpenHotspotSettings: (android.content.Context) -> Unit = {},
    onRunInBackground: () -> Unit = {}
) {
    var selectedTab by remember { mutableStateOf("windows") }
    var searchQuery by remember { mutableStateOf("") }
    var sortBy by remember { mutableStateOf("quality") } // quality | name | size | album
    var sortAsc by remember { mutableStateOf(false) }
    var allSyncStatus by remember { mutableStateOf("") }
    var allSyncJob by remember { mutableStateOf<Job?>(null) }
    var showOfflineMultiroomDialog by remember { mutableStateOf(false) }
    var offlineModeTab by remember { mutableStateOf("hotspot") } // hotspot | auracast
    var auracastStatusMsg by remember { mutableStateOf("") }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var spatialConfig by remember { mutableStateOf(SpatialAudioStore.load(ctx)) }
    var showSpatialCard by remember { mutableStateOf(true) }
    var spatialDelayJob by remember { mutableStateOf<Job?>(null) }
    var spatialCalState by remember { mutableStateOf(SpatialCalibrationUiState()) }

    val hostClients by client.hostClients.collectAsState()
    val spatialDevices = remember(state.connected, state.hostName, state.remoteDeviceId, state.isActingAsHost, hostClients) {
        val myName = android.os.Build.MODEL ?: "Android"
        val list = mutableListOf<SpatialSpeakerDeviceUi>()
        list.add(
            SpatialSpeakerDeviceUi(
                deviceId = "local-android",
                name = "$myName (Host/Loa)",
                os = "android",
                isHost = true,
                baseSyncDelayMs = 0.0
            )
        )
        val seenIds = HashSet<String>().apply { add("local-android") }
        if (state.connected) {
            val remoteId = state.remoteDeviceId.ifBlank { "remote-peer" }
            if (seenIds.add(remoteId)) {
                list.add(
                    SpatialSpeakerDeviceUi(
                        deviceId = remoteId,
                        name = state.hostName.ifBlank { "Remote Peer" },
                        os = state.remoteOs.ifBlank { "windows" },
                        isHost = false,
                        baseSyncDelayMs = (state.rttMs / 2.0).coerceAtLeast(0.0)
                    )
                )
            }
        }
        hostClients.forEach { hc ->
            if (seenIds.add(hc.peerId)) {
                list.add(
                    SpatialSpeakerDeviceUi(
                        deviceId = hc.peerId,
                        name = hc.deviceName.ifBlank { hc.ip },
                        os = hc.platform.ifBlank { "android" },
                        isHost = false,
                        baseSyncDelayMs = 2.0
                    )
                )
            }
        }
        list
    }

    fun applySpatialConfig(next: SpatialAudioConfig, delayImmediate: Boolean) {
        spatialConfig = next
        SpatialAudioStore.save(ctx, next)
        val inputs = spatialDevices.mapIndexed { idx, d ->
            val sp = SpatialAudioEngine.ensureSpeakerConfig(next, d.deviceId, d.isHost, idx)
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
        }
        val params = SpatialAudioEngine.computeSpatialParams(
            inputs,
            SpatialComputeOptions(
                mode = next.mode,
                attenuationK = next.attenuationK,
                masterGainDb = next.masterGainDb
            )
        )
        val applyDelays = {
            params.forEach { p ->
                if (p.deviceId == "local-android") {
                    client.sampleSyncEngine.setSpatialParams(
                        linearGain = p.linearGain.toFloat(),
                        totalDelayMs = p.totalDelayMs,
                        gainRampMs = SpatialAudioEngine.DEFAULT_GAIN_RAMP_MS,
                        bypassLimiterFlag = p.bypassLimiter
                    )
                }
                DuoLogger.info(
                    "audio",
                    "Spatial audio applied",
                    "deviceId=${p.deviceId} finalGainDb=${String.format("%.2f", p.finalGainDb)} totalDelayMs=${String.format("%.2f", p.totalDelayMs)}"
                )
            }
        }
        // Always ramp gain immediately; debounce delay updates (220ms) while dragging
        params.firstOrNull { it.deviceId == "local-android" }?.let { localP ->
            client.sampleSyncEngine.setSpatialParams(
                linearGain = localP.linearGain.toFloat(),
                totalDelayMs = localP.totalDelayMs,
                gainRampMs = SpatialAudioEngine.DEFAULT_GAIN_RAMP_MS,
                bypassLimiterFlag = localP.bypassLimiter
            )
        }
        spatialDelayJob?.cancel()
        if (delayImmediate) {
            applyDelays()
        } else {
            spatialDelayJob = scope.launch {
                delay(SpatialAudioEngine.DEFAULT_DELAY_DEBOUNCE_MS)
                applyDelays()
            }
        }
    }

    fun runCalibration(mode: String) {
        if (spatialDevices.isEmpty() || spatialCalState.running) return
        spatialCalState = SpatialCalibrationUiState(
            running = true,
            mode = mode,
            progressText = if (mode == "distance" || (mode == "calibrate" && spatialConfig.measureDistanceBySound)) {
                "Đang khởi tạo đo khoảng cách sóng âm (15.5–20.5 kHz)..."
            } else {
                "Đang khởi tạo micro..."
            }
        )
        scope.launch {
            var workingCfg = spatialConfig
            val rangedById = HashMap<String, com.duo.remote.media.AcousticRangingDsp.AggregatedRangingResult>()

            if (mode == "distance" || (mode == "calibrate" && workingCfg.measureDistanceBySound)) {
                val secondaryPeers = spatialDevices.filter { it.deviceId != "local-android" }
                if (secondaryPeers.isNotEmpty()) {
                    if (state.musicPlaying) client.toggleMusicPlayPause()
                    val rangeRun = com.duo.remote.media.HostAcousticRanger.run(
                        context = ctx,
                        peers = secondaryPeers.mapIndexed { pIdx, p ->
                            val existing = workingCfg.speakers[p.deviceId]
                            val cur = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, p.deviceId, false, pIdx)
                            com.duo.remote.media.HostAcousticRanger.PeerTarget(
                                deviceId = p.deviceId,
                                name = p.name,
                                prevX = cur.xMeters,
                                prevY = cur.yMeters,
                                hasManualPrior = existing != null
                            )
                        },
                        roundsPerPeer = 5,
                        sendRequest = { req -> client.sendControl(req) },
                        awaitReady = { sid, ms -> client.awaitAcousticRangingReady(sid, ms) },
                        awaitResponse = { sid, ms -> client.awaitAcousticRangingResponse(sid, ms) },
                        onProgress = { msg -> spatialCalState = spatialCalState.copy(progressText = msg) }
                    )
                    if (rangeRun.ok && rangeRun.results.isNotEmpty()) {
                        val nextSpeakers = workingCfg.speakers.toMutableMap()
                        var updatedAny = false
                        spatialDevices.forEachIndexed { idx, d ->
                            val cur = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, idx)
                            val rr = rangeRun.results.firstOrNull { it.deviceId == d.deviceId }
                            if (rr != null) {
                                rangedById[d.deviceId] = rr
                                if (rr.ok && rr.distanceM >= 0.1) {
                                    if (rr.xMeters != null && rr.yMeters != null) {
                                        nextSpeakers[d.deviceId] = cur.copy(xMeters = rr.xMeters, yMeters = rr.yMeters)
                                    } else {
                                        val (nx, ny) = SpatialAudioEngine.setSpeakerDistance(cur.xMeters, cur.yMeters, rr.distanceM)
                                        nextSpeakers[d.deviceId] = cur.copy(xMeters = nx, yMeters = ny)
                                    }
                                    updatedAny = true
                                }
                            }
                        }
                        if (updatedAny) {
                            workingCfg = workingCfg.copy(speakers = nextSpeakers)
                            applySpatialConfig(workingCfg, delayImmediate = true)
                        }
                    } else if (!rangeRun.ok && mode == "distance") {
                        spatialCalState = SpatialCalibrationUiState(errorText = rangeRun.error ?: "Đo khoảng cách thất bại")
                        return@launch
                    }
                    if (mode == "distance") {
                        val distRows = secondaryPeers.map { p ->
                            val rr = rangedById[p.deviceId]
                            SpatialCalibrationRowUi(
                                deviceId = p.deviceId,
                                name = p.name,
                                stable = rr?.ok == true,
                                measuredRmsDb = 0.0,
                                snrDb = rr?.minSnrDb ?: 0.0,
                                residualMs = 0.0,
                                measuredDistanceM = if (rr?.ok == true) rr.distanceM else null,
                                distanceSpreadCm = if (rr?.ok == true) rr.spreadCm else null,
                                distanceBand = if (rr?.ok == true) (if (rr.bandUsed == "ultrasonic") "15.5–20.5kHz" else "7–11kHz") else null,
                                distanceNote = if (rr != null && !rr.ok) rr.reason else null,
                                azimuthDeg = if (rr?.ok == true) rr.azimuthDeg else null,
                                speakerRole = if (rr?.ok == true) rr.speakerRole else null,
                                directionMethod = if (rr?.ok == true) rr.directionMethod else null,
                                distanceOnly = true
                            )
                        }
                        val okCnt = distRows.count { it.stable }
                        val l2d = rangeRun.layout2D
                        val modeTag = when {
                            l2d?.solvedByTrilateration == true ->
                                " · Giao hội 2D (${l2d.anchorCount} neo · ${l2d.pairwiseCount} cặp · RMS ${String.format("%.1f", l2d.rmsErrorCm)}cm)"
                            okCnt > 0 -> " · Hướng L/R"
                            else -> ""
                        }
                        spatialCalState = SpatialCalibrationUiState(
                            progressText = "Hoàn tất đo khoảng cách & hướng: $okCnt/${secondaryPeers.size} loa$modeTag",
                            errorText = "",
                            rows = distRows
                        )
                        return@launch
                    }
                }
                if (mode == "distance") {
                    spatialCalState = SpatialCalibrationUiState(
                        progressText = "Hoàn tất đo khoảng cách sóng âm: 0/0 loa",
                        errorText = "Chưa có thiết bị loa phụ nào đang kết nối.",
                        rows = emptyList()
                    )
                    return@launch
                }
            }

            val inputs = spatialDevices.mapIndexed { idx, d ->
                val sp = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, idx)
                SpatialSpeakerInput(
                    deviceId = d.deviceId,
                    xMeters = sp.xMeters,
                    yMeters = sp.yMeters,
                    manualTrimDb = sp.manualTrimDb,
                    micGainOffsetDb = if (mode == "calibrate") 0.0 else sp.micGainOffsetDb,
                    micDelayOffsetMs = if (mode == "calibrate") 0.0 else sp.micDelayOffsetMs,
                    baseSyncDelayMs = d.baseSyncDelayMs.coerceIn(0.0, 25.0),
                    isMicCalibrated = if (mode == "verify") sp.lastCalibration?.stable == true else false
                )
            }
            val computed = SpatialAudioEngine.computeSpatialParams(
                inputs,
                SpatialComputeOptions(
                    mode = workingCfg.mode,
                    attenuationK = workingCfg.attenuationK,
                    masterGainDb = workingCfg.masterGainDb,
                    calibrationCleanMode = mode == "calibrate",
                    calibrationBaseLevelDb = -20.0
                )
            )

            val res = HostMicCalibrator.run(
                context = ctx,
                ptpClock = client.ptpClock,
                speakers = spatialDevices.mapIndexed { idx, d ->
                    AndroidCalSpeaker(d.deviceId, d.name, d.deviceId == "local-android", computed[idx].distanceM, computed[idx])
                },
                mode = mode,
                stabilitySpreadThresholdMs = workingCfg.stabilitySpreadThresholdMs,
                playHostSweep = { samples, sr, startUs ->
                    client.sampleSyncEngine.playScheduledSweep(samples, sr, startUs, mode == "calibrate")
                },
                sendClientSweep = { devId, testId, startUs, levelDb, acDelayMs, clean ->
                    client.sendControl(
                        JSONObject()
                            .put("type", "spatial_calibration_sweep")
                            .put("version", 1)
                            .put("testId", testId)
                            .put("targetPeerId", devId)
                            .put("deviceId", devId)
                            .put("scheduledStartHostUs", startUs)
                            .put("durationMs", 1200)
                            .put("fStartHz", 200.0)
                            .put("fEndHz", 8000.0)
                            .put("levelDb", levelDb)
                            .put("acousticDelayMs", acDelayMs)
                            .put("bypassNormalization", clean)
                            .put("bypassMasterGain", clean)
                            .put("bypassLimiter", clean)
                    )
                },
                onProgress = { msg -> spatialCalState = spatialCalState.copy(progressText = msg) },
                pausePlayback = { if (state.musicPlaying) client.toggleMusicPlayPause() },
                restoreAfter = { applySpatialConfig(workingCfg, delayImmediate = true) }
            )
            if (!res.ok) {
                spatialCalState = SpatialCalibrationUiState(errorText = res.error ?: "Đo micro thất bại")
                return@launch
            }
            val names = spatialDevices.associate { it.deviceId to it.name }
            val rows = res.results.map {
                val rr = rangedById[it.deviceId]
                SpatialCalibrationRowUi(
                    deviceId = it.deviceId,
                    name = names[it.deviceId] ?: it.deviceId,
                    stable = it.stable,
                    measuredRmsDb = it.measuredRmsDb,
                    snrDb = it.snrDb,
                    residualMs = it.residualMs,
                    measuredDistanceM = if (rr?.ok == true) rr.distanceM else null,
                    distanceSpreadCm = if (rr?.ok == true) rr.spreadCm else null,
                    distanceBand = if (rr?.ok == true) (if (rr.bandUsed == "ultrasonic") "15.5–20.5kHz" else "7–11kHz") else null,
                    distanceNote = if (rr != null && !rr.ok) rr.reason else null,
                    warning = if (it.delayWarning) it.reason else null
                )
            }
            if (mode == "calibrate") {
                val updatedMap = workingCfg.speakers.toMutableMap()
                spatialDevices.forEachIndexed { idx, d ->
                    val base = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, idx)
                    val out = res.results.firstOrNull { it.deviceId == d.deviceId }
                    if (out != null && out.stable) {
                        updatedMap[d.deviceId] = base.copy(
                            micGainOffsetDb = out.micGainOffsetDb,
                            micDelayOffsetMs = if (out.delayWarning) base.micDelayOffsetMs else out.appliedMicDelayOffsetMs,
                            lastCalibration = com.duo.remote.media.SpatialCalibrationResult(
                                measuredAtMs = System.currentTimeMillis(),
                                stable = true,
                                measuredRmsDb = out.measuredRmsDb,
                                snrDb = out.snrDb,
                                residualMs = out.residualMs,
                                spreadMs = out.spreadMs,
                                reason = out.reason
                            )
                        )
                    }
                }
                applySpatialConfig(workingCfg.copy(speakers = updatedMap), delayImmediate = true)
            }
            val rangedOk = rangedById.values.count { it.ok }
            val rangeSuffix = if (mode == "calibrate" && workingCfg.measureDistanceBySound && rangedById.isNotEmpty()) {
                " · Đo sóng âm $rangedOk/${rangedById.size} loa"
            } else ""
            spatialCalState = SpatialCalibrationUiState(
                progressText = if (mode == "verify") "Hoàn tất đo xác nhận" else "Hoàn tất hiệu chỉnh Micro Host$rangeSuffix",
                rows = rows
            )
        }
    }

    LaunchedEffect(spatialDevices.size) {
        if (spatialDevices.isNotEmpty()) applySpatialConfig(spatialConfig, delayImmediate = true)
    }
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
            if (metrics.isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        EditorialKicker("Lossless Audio & Music Stream")
                        DualWeightHeadline(
                            listOf("Lossless " to false, "Audio " to true, "Every " to false, "Room" to true),
                            fontSizeSp = metrics.headlineSizeSp
                        )
                    }
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditorialIndexRule("04", "04")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Accent)
                                    .duoInteractive(CircleShape) {
                                        val msg = client.triggerAllSync {
                                            applySpatialConfig(spatialConfig, delayImmediate = true)
                                        }
                                        allSyncStatus = msg
                                        allSyncJob?.cancel()
                                        allSyncJob = scope.launch {
                                            delay(4200L)
                                            allSyncStatus = ""
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 7.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(Icons.Default.Sync, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(13.dp))
                                    Text(
                                        "All Sync",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DuoColors.OnAccent,
                                        maxLines = 1
                                    )
                                }
                            }
                            if (!hasExternalNetwork) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(Color(0xFF1F1F26))
                                        .border(1.dp, DuoColors.Accent, CircleShape)
                                        .duoInteractive(CircleShape) { showOfflineMultiroomDialog = true }
                                        .padding(horizontal = 12.dp, vertical = 7.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                                        Text(
                                            "Phát nhạc đa phòng offline",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (showSpatialCard) DuoColors.Accent else DuoColors.Surface)
                                    .border(1.dp, if (showSpatialCard) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { showSpatialCard = !showSpatialCard }
                                    .padding(horizontal = 12.dp, vertical = 7.dp)
                            ) {
                                Text(
                                    if (showSpatialCard) "Thu gọn Bố trí loa 2D & Micro" else "Mở Bố trí loa 2D & Micro Host",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (showSpatialCard) DuoColors.OnAccent else DuoColors.InkPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                        if (allSyncStatus.isNotBlank()) {
                            Text(
                                text = allSyncStatus,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.Accent
                            )
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EditorialKicker("Lossless Audio & Music Stream")
                            DualWeightHeadline(
                                listOf("Lossless " to false, "Audio " to true, "Every " to false, "Room" to true),
                                fontSizeSp = (metrics.headlineSizeSp - 2f).coerceAtLeast(18f)
                            )
                        }
                        EditorialIndexRule("04", "04")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) {
                                    val msg = client.triggerAllSync {
                                        applySpatialConfig(spatialConfig, delayImmediate = true)
                                    }
                                    allSyncStatus = msg
                                    allSyncJob?.cancel()
                                    allSyncJob = scope.launch {
                                        delay(4200L)
                                        allSyncStatus = ""
                                    }
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Default.Sync, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(13.dp))
                                Text(
                                    "All Sync",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DuoColors.OnAccent,
                                    maxLines = 1
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (showSpatialCard) DuoColors.Accent else DuoColors.Surface)
                                .border(1.dp, if (showSpatialCard) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { showSpatialCard = !showSpatialCard }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (showSpatialCard) "Thu gọn Loa 2D" else "Mở Loa 2D",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (showSpatialCard) DuoColors.OnAccent else DuoColors.InkPrimary,
                                maxLines = 1
                            )
                        }
                    }
                    if (!hasExternalNetwork) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(Color(0xFF1F1F26))
                                .border(1.dp, DuoColors.Accent, CircleShape)
                                .duoInteractive(CircleShape) { showOfflineMultiroomDialog = true }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                                Text(
                                    "Phát nhạc đa phòng offline (Auracast / HotspotAudio)",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    if (allSyncStatus.isNotBlank()) {
                        Text(
                            text = allSyncStatus,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.Accent
                        )
                    }
                }
            }

            val spatialPanel: @Composable (Modifier) -> Unit = { mod ->
                val spatialScroll = if (metrics.isWide) Modifier.verticalScroll(rememberScrollState()) else Modifier
                Column(modifier = mod.then(spatialScroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SpatialSpeakerArrangement(
                        devices = spatialDevices,
                        config = spatialConfig.copy(speakerCardTransparencyPct = spatialCardTransparencyPct),
                        onChangeConfig = { next, immediate -> applySpatialConfig(next, immediate) },
                        onResetLayout = {
                            applySpatialConfig(
                                spatialConfig.copy(masterGainDb = 0.0, attenuationK = SpatialAudioEngine.DEFAULT_ATTENUATION_K, speakers = emptyMap()),
                                delayImmediate = true
                            )
                        },
                        onResetMicCalibration = {
                            val cleared = spatialConfig.speakers.mapValues { (_, sp) ->
                                sp.copy(micGainOffsetDb = 0.0, micDelayOffsetMs = 0.0, lastCalibration = null)
                            }
                            spatialCalState = SpatialCalibrationUiState()
                            applySpatialConfig(spatialConfig.copy(speakers = cleared), delayImmediate = true)
                        },
                        onRunCalibration = { runCalibration("calibrate") },
                        onRunVerification = { runCalibration("distance") },
                        calibrationState = spatialCalState
                    )
                }
            }

            val controlsColumn: @Composable (Modifier) -> Unit = { mod ->
                val ctrlScroll = if (metrics.isWide) Modifier.verticalScroll(rememberScrollState()) else Modifier
                Column(modifier = mod.then(ctrlScroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                                Text(
                                    strings.liveAudioBridge,
                                    color = DuoColors.InkPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                "48kHz PCM",
                                color = DuoColors.InkMuted,
                                fontSize = 10.5.sp,
                                maxLines = 1,
                                softWrap = false
                            )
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
                                    containerColor = if (state.liveAudioDirection == "win_to_android") DuoColors.Accent else DuoColors.ActivePillBg,
                                    contentColor = if (state.liveAudioDirection == "win_to_android") DuoColors.OnAccent else DuoColors.OnActivePill,
                                    disabledContainerColor = DuoColors.Subtle,
                                    disabledContentColor = DuoColors.InkMuted
                                ),
                                contentPadding = PaddingValues(horizontal = 8.dp)
                            ) {
                                Text(
                                    if (state.liveAudioDirection == "win_to_android") "Dừng nghe PC" else "Nghe từ PC",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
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
                                    contentColor = if (state.liveAudioDirection == "android_to_win") DuoColors.OnAccent else Color.White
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
                                        .background(DuoColors.ActivePillBg)
                                        .duoInteractive(CircleShape) { client.toggleMusicPlayPause() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        if (state.musicPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = "Play/Pause",
                                        tint = DuoColors.OnActivePill,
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
                                        tint = if (state.sourceVolumeMuted) DuoColors.OnAccent else DuoColors.OnInkPrimary,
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

                    // Sort pills: Chất lượng, Name, Size, Album (clean single row)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically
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
                                    color = if (active) DuoColors.OnAccent else DuoColors.InkSecondary
                                )
                                if (active) {
                                    Icon(
                                        if (sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                        contentDescription = null,
                                        tint = DuoColors.OnAccent,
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
                                                color = if (active) DuoColors.OnInkPrimary else DuoColors.InkPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                track.artist,
                                                fontSize = 11.sp,
                                                color = if (active) (if (DuoColors.isDark) Color(0xFF4A4742) else Color(0xFFA4A19B)) else DuoColors.InkSecondary,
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
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (showSpatialCard) {
                        controlsColumn(Modifier.weight(0.85f).fillMaxHeight())
                        spatialPanel(Modifier.weight(1.65f).fillMaxHeight())
                        libraryColumn(Modifier.weight(0.88f).fillMaxHeight())
                    } else {
                        controlsColumn(Modifier.weight(0.95f).fillMaxHeight())
                        libraryColumn(Modifier.weight(1.15f).fillMaxHeight())
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (showSpatialCard) {
                        spatialPanel(Modifier.fillMaxWidth())
                    }
                    controlsColumn(Modifier.fillMaxWidth())
                    libraryColumn(Modifier.fillMaxWidth().height(if (tracks.isEmpty()) 200.dp else 420.dp))
                }
            }
        }

        if (showOfflineMultiroomDialog) {
            val auracastCap = remember(showOfflineMultiroomDialog, offlineModeTab) {
                AuracastController.inspectCapability(ctx)
            }
            Dialog(
                onDismissRequest = { showOfflineMultiroomDialog = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.94f)
                        .widthIn(max = 540.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF161619))
                        .border(1.dp, Color(0xFF34343D), RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(DuoColors.Accent),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Radio, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                            }
                            Column {
                                Text("Phát nhạc đa phòng offline", fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                Text("Không cần Internet, Wi-Fi, 4G/5G hay mạng dây", fontSize = 11.sp, color = Color(0xFFA8A8B4))
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF282830))
                                .duoInteractive(CircleShape) { showOfflineMultiroomDialog = false },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }

                    // 2 Offline Mode Tabs: HotspotAudio | Bluetooth Auracast (LE Audio)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0E0E12))
                            .border(1.dp, Color(0xFF2A2A32), RoundedCornerShape(12.dp))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val isHotspot = offlineModeTab == "hotspot"
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (isHotspot) DuoColors.Accent else Color.Transparent)
                                .duoInteractive(RoundedCornerShape(9.dp)) { offlineModeTab = "hotspot" }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(Icons.Default.Wifi, contentDescription = null, tint = if (isHotspot) DuoColors.OnAccent else Color.White, modifier = Modifier.size(14.dp))
                                Text("HotspotAudio", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (isHotspot) DuoColors.OnAccent else Color.White)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (!isHotspot) DuoColors.Accent else Color.Transparent)
                                .duoInteractive(RoundedCornerShape(9.dp)) { offlineModeTab = "auracast" }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, tint = if (!isHotspot) DuoColors.OnAccent else Color.White, modifier = Modifier.size(14.dp))
                                Text("Auracast (LE Audio)", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = if (!isHotspot) DuoColors.OnAccent else Color.White)
                            }
                        }
                    }

                    if (offlineModeTab == "hotspot") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1F1F26))
                                .border(1.dp, Color(0xFF2F2F39), RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "HotspotAudio dùng HotspotSync tạo mạng Wi-Fi cục bộ ngay trên máy này. Cách hoạt động giống hệt mục Truyền âm thanh (Hi-Res PTP, Bố trí loa 2D và All Sync).",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = Color(0xFFE0E0E8)
                            )
                            if (hotspotState.active) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color(0xFF111116))
                                        .border(1.dp, DuoColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text("HotspotAudio đang phát", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                                    Text("SSID: ${hotspotState.ssid}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                    Text("Mật khẩu: ${hotspotState.password}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                    Text("Host IP: ${hotspotState.hostIp}:19843", fontSize = 11.5.sp, color = Color(0xFFB4B4BE))
                                }
                                Button(
                                    onClick = onStopHotspotSync,
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C2C35), contentColor = Color.White),
                                    shape = CircleShape,
                                    modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape)
                                ) {
                                    Text("Tắt HotspotAudio", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                if (!hotspotState.error.isNullOrBlank()) {
                                    Text(hotspotState.error!!, fontSize = 11.5.sp, color = Color(0xFFFCA5A5))
                                }
                                Button(
                                    onClick = onStartHotspotSync,
                                    enabled = !hotspotState.starting,
                                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                    shape = CircleShape,
                                    modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape, Color.White)
                                ) {
                                    Text(
                                        if (hotspotState.starting) "Đang bật HotspotAudio..." else "Bật HotspotAudio (HotspotSync)",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Button(
                                    onClick = { onOpenHotspotSettings(ctx) },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C2C35), contentColor = Color.White),
                                    shape = CircleShape,
                                    modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape)
                                ) {
                                    Text("Mở Cài đặt Điểm phát sóng", fontSize = 11.5.sp)
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1F1F26))
                                .border(1.dp, Color(0xFF2F2F39), RoundedCornerShape(14.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Bluetooth Auracast (LE Audio) cho phép thiết bị đời mới phát sóng âm thanh tới không giới hạn loa/tai nghe/điện thoại hỗ trợ Auracast cùng lúc mà không cần mạng hay ghép đôi từng chiếc.",
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                color = Color(0xFFE0E0E8)
                            )
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF111116))
                                    .border(1.dp, Color(0xFF2E2E38), RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = if (auracastCap.broadcastSourceSupported) "Hỗ trợ phát sóng Auracast (LE Audio)" else "Trạng thái phần cứng Auracast",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (auracastCap.broadcastSourceSupported) Color(0xFF4ADE80) else DuoColors.Accent
                                )
                                Text(
                                    text = auracastCap.statusText,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = Color(0xFFC8C8D2)
                                )
                            }
                            if (auracastStatusMsg.isNotBlank()) {
                                Text(auracastStatusMsg, fontSize = 11.sp, color = DuoColors.Accent)
                            }
                            Button(
                                onClick = {
                                    auracastStatusMsg = AuracastController.openAuracastSettings(ctx, "DUO Auracast")
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape, Color.White)
                            ) {
                                Icon(Icons.Default.Bluetooth, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Mở phát / nhận Auracast (LE Audio)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryTab(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) DuoColors.ActivePillBg else Color.Transparent)
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (active) DuoColors.OnActivePill else DuoColors.InkPrimary
        )
    }
}
