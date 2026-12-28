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
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.SuperDeviceEngine
import com.duo.remote.core.SuperDeviceFormFactor
import com.duo.remote.core.TrackInfo
import com.duo.remote.media.AndroidCalSpeaker
import com.duo.remote.media.HostAcousticRanger
import com.duo.remote.media.HostMicCalibrator
import com.duo.remote.media.SpatialAudioConfig
import com.duo.remote.media.SpatialAudioEngine
import com.duo.remote.media.SpatialAudioStore
import com.duo.remote.media.SpatialCalibrationResult
import com.duo.remote.media.SpatialComputeOptions
import com.duo.remote.media.SpatialSpeakerConfig
import com.duo.remote.media.SpatialSpeakerInput
import com.duo.remote.media.SpatialViewport
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Minimalist 2D Spatial Audio Stage for DUO Android Minimalist Mode:
 * - Full-bleed 2D Spatial Speaker Arrangement (Bố trí loa 2D) as the primary overall canvas.
 * - Zero floating/bobbing animation — every speaker stays anchored at its exact room coordinate (x, y)
 *   for effortless drag-and-drop positioning, real-time delay/gain calculation, and 1-tap acoustic ranging.
 * - Pressing Play triggers the warm terracotta expanding ripple wave radiating outward from the Host orb.
 */
@Composable
fun MinimalAudioScreen(
    client: DuoClient,
    state: DuoUiState,
    windowsTracks: List<TrackInfo>,
    androidTracks: List<TrackInfo>,
    onRunInBackground: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostClients by client.hostClients.collectAsState()
    val allTracks = remember(windowsTracks, androidTracks) {
        (windowsTracks + androidTracks).distinctBy { "${it.source}:${it.id}" }
    }

    var spatialConfig by remember { mutableStateOf(SpatialAudioStore.load(ctx)) }
    var spatialDelayJob by remember { mutableStateOf<Job?>(null) }
    var calRunning by remember { mutableStateOf(false) }
    var calBannerText by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(0.9f) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var selectedSpeakerId by remember { mutableStateOf<String?>(null) }
    var showTrackSheet by remember { mutableStateOf(false) }
    var showVolumeControl by remember { mutableStateOf(false) }
    var masterHoldPct by remember { mutableStateOf<Int?>(null) }
    var masterHoldJob by remember { mutableStateOf<Job?>(null) }
    var wheelBadgeTarget by remember { mutableStateOf<String?>(null) }
    var wheelBadgePct by remember { mutableStateOf(80) }
    var wheelBadgeJob by remember { mutableStateOf<Job?>(null) }
    val hostFocus = remember { FocusRequester() }

    val liveMasterPct = (masterHoldPct ?: if (state.sourceVolumeMuted) 0 else state.localSystemVolumePct).coerceIn(0, 100)

    fun commitMasterVolumeSmooth(nextPct: Int) {
        val clamped = nextPct.coerceIn(0, 100)
        masterHoldPct = clamped
        masterHoldJob?.cancel()
        masterHoldJob = scope.launch {
            delay(950L)
            masterHoldPct = null
        }
        client.setAllSpeakersVolume(clamped)
    }

    fun triggerWheelMasterAdjust(targetKey: String, scrollDeltaY: Float) {
        val step = if (scrollDeltaY < 0f) 4 else -4
        val next = (liveMasterPct + step).coerceIn(0, 100)
        wheelBadgeTarget = targetKey
        wheelBadgePct = next
        wheelBadgeJob?.cancel()
        wheelBadgeJob = scope.launch {
            delay(1100L)
            wheelBadgeTarget = null
        }
        commitMasterVolumeSmooth(next)
    }

    val selfName = Build.MODEL?.ifBlank { "Android" } ?: "Android"
    val isLiveAppMode = state.liveAudioDirection != "off"
    val isActiveAudio = state.musicPlaying || isLiveAppMode
    val isDark = DuoColors.isDark

    val spatialDevices = remember(state.connected, state.hostName, state.remoteOs, state.remoteDeviceId, hostClients) {
        buildList {
            add(
                SpatialSpeakerDeviceUi(
                    deviceId = "local-android",
                    name = selfName,
                    os = "android",
                    isHost = true,
                    baseSyncDelayMs = 0.0
                )
            )
            val seen = HashSet<String>().apply { add("local-android") }
            if (state.connected && state.hostName.isNotBlank()) {
                val remoteId = state.remoteDeviceId.ifBlank { "remote-peer" }
                if (seen.add(remoteId)) {
                    add(
                        SpatialSpeakerDeviceUi(
                            deviceId = remoteId,
                            name = state.hostName,
                            os = state.remoteOs.ifBlank { "windows" },
                            isHost = false,
                            baseSyncDelayMs = (state.rttMs / 2.0).coerceAtLeast(0.0)
                        )
                    )
                }
            }
            hostClients.forEach { hc ->
                if (seen.add(hc.peerId)) {
                    add(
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
        }
    }

    val resolvedSpeakers = remember(spatialDevices, spatialConfig) {
        var clientIdx = 0
        spatialDevices.map { d ->
            val sp = SpatialAudioEngine.ensureSpeakerConfig(
                spatialConfig,
                d.deviceId,
                d.isHost,
                if (d.isHost) -1 else clientIdx++
            )
            d to sp
        }
    }

    val computedMap = remember(resolvedSpeakers, spatialConfig.mode, spatialConfig.attenuationK, spatialConfig.masterGainDb) {
        SpatialAudioEngine.computeSpatialParams(
            resolvedSpeakers.map { (d, sp) ->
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
                mode = spatialConfig.mode,
                attenuationK = spatialConfig.attenuationK,
                masterGainDb = spatialConfig.masterGainDb
            )
        ).associateBy { it.deviceId }
    }

    fun applySpatialConfig(next: SpatialAudioConfig, delayImmediate: Boolean) {
        spatialConfig = next
        SpatialAudioStore.save(ctx, next)
        var cIdx = 0
        val inputs = spatialDevices.map { d ->
            val sp = SpatialAudioEngine.ensureSpeakerConfig(next, d.deviceId, d.isHost, if (d.isHost) -1 else cIdx++)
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
            SpatialComputeOptions(mode = next.mode, attenuationK = next.attenuationK, masterGainDb = next.masterGainDb)
        )
        val applyAllDelays = {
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
                    "Minimal 2D spatial applied",
                    "id=${p.deviceId} gain=${String.format("%.1f", p.finalGainDb)}dB delay=${String.format("%.1f", p.totalDelayMs)}ms"
                )
            }
        }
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
            applyAllDelays()
        } else {
            spatialDelayJob = scope.launch {
                delay(SpatialAudioEngine.DEFAULT_DELAY_DEBOUNCE_MS)
                applyAllDelays()
            }
        }
    }

    fun updateSpeaker(deviceId: String, updater: (SpatialSpeakerConfig) -> SpatialSpeakerConfig, delayImmediate: Boolean) {
        val cur = resolvedSpeakers.firstOrNull { it.first.deviceId == deviceId }?.second ?: return
        applySpatialConfig(
            spatialConfig.copy(speakers = spatialConfig.speakers + (deviceId to updater(cur))),
            delayImmediate = delayImmediate
        )
    }

    fun fitAllSpeakers() {
        val maxAbs = resolvedSpeakers.maxOfOrNull { maxOf(abs(it.second.xMeters), abs(it.second.yMeters)) } ?: 1.2
        val fitZoom = ((135.0 / maxAbs.coerceAtLeast(0.8)) * spatialConfig.gridCellMeters / 40.0).toFloat()
        zoom = fitZoom.coerceIn(0.30f, 2.4f)
    }

    fun runMinimalCalibration(mode: String) {
        if (calRunning || spatialDevices.isEmpty()) return
        val wasPlaying = state.musicPlaying
        calRunning = true
        calBannerText = when (mode) {
            "distance" -> "Đang đo vị trí & khoảng cách loa..."
            "full_sync" -> "Đang đo khoảng cách, cân bằng loa & All Sync..."
            else -> "Đang đo & cân bằng loa..."
        }
        scope.launch {
            try {
                var workingCfg = spatialConfig
                val secondaryPeers = spatialDevices.filter { it.deviceId != "local-android" }
                val shouldMeasureDistance = mode == "distance" || mode == "full_sync" || workingCfg.measureDistanceBySound
                if (shouldMeasureDistance) {
                    if (secondaryPeers.isEmpty()) {
                        if (mode == "full_sync") {
                            calBannerText = client.triggerAllSync()
                        } else {
                            calBannerText = "Chưa có loa phụ nào đang kết nối."
                        }
                        return@launch
                    }
                    if (state.musicPlaying) client.toggleMusicPlayPause()
                    val rangeRun = HostAcousticRanger.run(
                        context = ctx,
                        peers = secondaryPeers.mapIndexed { pIdx, p ->
                            val cur = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, p.deviceId, false, pIdx)
                            HostAcousticRanger.PeerTarget(
                                deviceId = p.deviceId,
                                name = p.name,
                                prevX = cur.xMeters,
                                prevY = cur.yMeters,
                                hasManualPrior = workingCfg.speakers.containsKey(p.deviceId)
                            )
                        },
                        roundsPerPeer = 5,
                        sendRequest = { req -> client.sendControl(req) },
                        awaitReady = { sid, ms -> client.awaitAcousticRangingReady(sid, ms) },
                        awaitResponse = { sid, ms -> client.awaitAcousticRangingResponse(sid, ms) },
                        onProgress = { msg -> calBannerText = msg }
                    )
                    if (rangeRun.ok && rangeRun.results.isNotEmpty()) {
                        val nextSpeakers = workingCfg.speakers.toMutableMap()
                        var changed = false
                        spatialDevices.forEachIndexed { idx, d ->
                            val cur = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, idx)
                            val rr = rangeRun.results.firstOrNull { it.deviceId == d.deviceId }
                            if (rr != null && rr.ok && rr.distanceM >= 0.1) {
                                nextSpeakers[d.deviceId] = if (rr.xMeters != null && rr.yMeters != null) {
                                    cur.copy(xMeters = rr.xMeters, yMeters = rr.yMeters)
                                } else {
                                    val (nx, ny) = SpatialAudioEngine.setSpeakerDistance(cur.xMeters, cur.yMeters, rr.distanceM)
                                    cur.copy(xMeters = nx, yMeters = ny)
                                }
                                changed = true
                            }
                        }
                        if (changed) {
                            workingCfg = workingCfg.copy(speakers = nextSpeakers)
                            applySpatialConfig(workingCfg, delayImmediate = true)
                        }
                        val okCnt = rangeRun.results.count { it.ok }
                        if (mode == "distance") {
                            calBannerText = "Đã đo xong vị trí $okCnt/${secondaryPeers.size} loa"
                            if (wasPlaying && !state.musicPlaying) client.toggleMusicPlayPause()
                            return@launch
                        }
                    } else if (mode == "distance") {
                        calBannerText = rangeRun.error ?: "Đo khoảng cách thất bại"
                        if (wasPlaying && !state.musicPlaying) client.toggleMusicPlayPause()
                        return@launch
                    }
                }

                // Mic acoustic calibration
                var cIdx = 0
                val inputs = spatialDevices.map { d ->
                    val sp = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, if (d.isHost) -1 else cIdx++)
                    SpatialSpeakerInput(
                        deviceId = d.deviceId,
                        xMeters = sp.xMeters,
                        yMeters = sp.yMeters,
                        manualTrimDb = sp.manualTrimDb,
                        micGainOffsetDb = 0.0,
                        micDelayOffsetMs = 0.0,
                        baseSyncDelayMs = d.baseSyncDelayMs.coerceIn(0.0, 25.0),
                        isMicCalibrated = false
                    )
                }
                val computed = SpatialAudioEngine.computeSpatialParams(
                    inputs,
                    SpatialComputeOptions(
                        mode = workingCfg.mode,
                        attenuationK = workingCfg.attenuationK,
                        masterGainDb = workingCfg.masterGainDb,
                        calibrationCleanMode = true,
                        calibrationBaseLevelDb = -20.0
                    )
                )
                val res = HostMicCalibrator.run(
                    context = ctx,
                    ptpClock = client.ptpClock,
                    speakers = spatialDevices.mapIndexed { idx, d ->
                        AndroidCalSpeaker(d.deviceId, d.name, d.deviceId == "local-android", computed[idx].distanceM, computed[idx])
                    },
                    mode = "calibrate",
                    stabilitySpreadThresholdMs = workingCfg.stabilitySpreadThresholdMs,
                    playHostSweep = { samples, sr, startUs ->
                        client.sampleSyncEngine.playScheduledSweep(samples, sr, startUs, true)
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
                    onProgress = { msg -> calBannerText = msg },
                    pausePlayback = { if (state.musicPlaying) client.toggleMusicPlayPause() },
                    restoreAfter = { applySpatialConfig(workingCfg, delayImmediate = true) }
                )
                if (!res.ok) {
                    if (mode == "full_sync") {
                        if (wasPlaying && !state.musicPlaying) client.toggleMusicPlayPause()
                        val syncMsg = client.triggerAllSync { applySpatialConfig(workingCfg, delayImmediate = true) }
                        calBannerText = "${res.error ?: "Cân bằng micro thất bại"} · $syncMsg"
                    } else {
                        calBannerText = res.error ?: "Cân bằng micro thất bại"
                    }
                } else {
                    val updatedMap = workingCfg.speakers.toMutableMap()
                    var uIdx = 0
                    spatialDevices.forEach { d ->
                        val base = SpatialAudioEngine.ensureSpeakerConfig(workingCfg, d.deviceId, d.isHost, if (d.isHost) -1 else uIdx++)
                        val out = res.results.firstOrNull { it.deviceId == d.deviceId }
                        if (out != null && out.stable) {
                            updatedMap[d.deviceId] = base.copy(
                                micGainOffsetDb = out.micGainOffsetDb,
                                micDelayOffsetMs = if (out.delayWarning) base.micDelayOffsetMs else out.appliedMicDelayOffsetMs,
                                lastCalibration = SpatialCalibrationResult(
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
                    workingCfg = workingCfg.copy(speakers = updatedMap)
                    applySpatialConfig(workingCfg, delayImmediate = true)
                    val stableCount = res.results.count { it.stable }
                    if (wasPlaying && !state.musicPlaying) client.toggleMusicPlayPause()
                    if (mode == "full_sync") {
                        client.triggerAllSync { applySpatialConfig(workingCfg, delayImmediate = true) }
                        calBannerText = "Đã đo khoảng cách, cân bằng $stableCount/${spatialDevices.size} loa & All Sync"
                    } else {
                        calBannerText = "Đã cân bằng $stableCount/${spatialDevices.size} loa"
                    }
                }
            } finally {
                calRunning = false
            }
        }
    }

    LaunchedEffect(Unit) {
        fitAllSpeakers()
        delay(120L)
        runCatching { hostFocus.requestFocus() }
    }

    // Expanding acoustic ripple wave ONLY when playing (radiating out from Host orb, just like v6.14.0; ZERO bobbing!)
    val waveTransition = rememberInfiniteTransition(label = "minimal2DAudioWave")
    val wavePhase by waveTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing), RepeatMode.Restart),
        label = "hostPlayRipple"
    )

    fun triggerPlayPause() {
        if (isLiveAppMode) {
            client.toggleLiveAudioBridge("off")
        } else if (state.currentTrack != null) {
            client.toggleMusicPlayPause()
        } else if (allTracks.isNotEmpty()) {
            client.playTrackSyncedFromUi(allTracks.first())
        } else {
            client.toggleLiveAudioBridge("android_to_win")
            onRunInBackground()
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoColors.Canvas)
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val heightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val baseCellPx = with(density) { 40.dp.toPx() }.toDouble()
        val accentColor = DuoColors.Accent

        val viewport = remember(widthPx, heightPx, baseCellPx, zoom, spatialConfig.gridCellMeters) {
            SpatialViewport(
                widthPx = widthPx.toDouble(),
                heightPx = heightPx.toDouble(),
                gridCellMeters = spatialConfig.gridCellMeters,
                baseCellPx = baseCellPx,
                zoom = zoom.toDouble()
            )
        }
        val (listenerX, listenerY) = SpatialAudioEngine.metersToPixels(0.0, 0.0, viewport)
        val hostEntry = resolvedSpeakers.firstOrNull { it.first.isHost }
        val hostPxPair = hostEntry?.let { SpatialAudioEngine.metersToPixels(it.second.xMeters, it.second.yMeters, viewport) }
            ?: (listenerX to listenerY)

        val hostRadiusDp = if (min(maxWidth.value, maxHeight.value) < 420f) 28.dp else 33.dp
        val peerRadiusDp = if (min(maxWidth.value, maxHeight.value) < 420f) 23.dp else 27.dp
        val hostRadiusPx = with(density) { hostRadiusDp.toPx() }
        val peerRadiusPx = with(density) { peerRadiusDp.toPx() }

        // 1. Minimalist 2D Spatial Grid + Metric Rings + Rays + Host Play Wave Ripple
        Canvas(modifier = Modifier.fillMaxSize()) {
            val dotColor = if (isDark) Color(0x18FFFFFF) else Color(0x180B0B0B)
            val ringMinor = if (isDark) Color(0x16FFFFFF) else Color(0x140B0B0B)
            val rayIdle = if (isDark) Color(0x28FFFFFF) else Color(0x220B0B0B)
            val cellPx = (baseCellPx * zoom).toFloat().coerceAtLeast(18f)
            val dotStep = (cellPx / 2f).coerceAtLeast(14f)

            var gx = (size.width / 2f) % dotStep
            while (gx < size.width) {
                var gy = (size.height / 2f) % dotStep
                while (gy < size.height) {
                    drawCircle(dotColor, radius = 1.3f, center = Offset(gx, gy))
                    gy += dotStep
                }
                gx += dotStep
            }

            // Concentric metric rings centered on Listener (0, 0)
            listOf(0.5, 1.0, 2.0, 3.0, 5.0).forEach { rM ->
                val rPx = ((rM * baseCellPx * zoom) / spatialConfig.gridCellMeters.coerceAtLeast(0.1)).toFloat()
                if (rPx in 26f..maxOf(size.width, size.height)) {
                    val isMajor = rM == 1.0 || rM == 2.0 || rM == 5.0
                    drawCircle(
                        color = if (isMajor) accentColor.copy(alpha = if (isDark) 0.20f else 0.14f) else ringMinor,
                        radius = rPx,
                        center = Offset(listenerX.toFloat(), listenerY.toFloat()),
                        style = Stroke(
                            width = if (isMajor) 1.3f else 1f,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                        )
                    )
                }
            }

            // Soft warm ambient glow around Host's real 2D position
            val hostCenter = Offset(hostPxPair.first.toFloat(), hostPxPair.second.toFloat())
            val maxWaveRadius = min(size.width, size.height) * 0.42f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = if (isActiveAudio) 0.24f else 0.13f),
                        accentColor.copy(alpha = 0.04f),
                        Color.Transparent
                    ),
                    center = hostCenter,
                    radius = maxWaveRadius
                ),
                radius = maxWaveRadius,
                center = hostCenter
            )

            // Acoustic rays from Listener (0, 0) to every speaker
            resolvedSpeakers.forEach { (d, sp) ->
                val (sx, sy) = SpatialAudioEngine.metersToPixels(sp.xMeters, sp.yMeters, viewport)
                val isHighlighted = draggingId == d.deviceId || selectedSpeakerId == d.deviceId
                drawLine(
                    color = if (isHighlighted) accentColor.copy(alpha = 0.72f) else rayIdle,
                    start = Offset(listenerX.toFloat(), listenerY.toFloat()),
                    end = Offset(sx.toFloat(), sy.toFloat()),
                    strokeWidth = if (isHighlighted) 2.2f else 1.2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                )
            }

            // Play acoustic ripple waves radiating OUTWARD from Host's exact 2D position (identical feel to v6.14.0!)
            if (isActiveAudio) {
                listOf(wavePhase, (wavePhase + 0.5f) % 1f).forEach { phase ->
                    val r = hostRadiusPx + (maxWaveRadius - hostRadiusPx) * phase
                    drawCircle(
                        color = accentColor.copy(alpha = (1f - phase) * 0.48f),
                        radius = r,
                        center = hostCenter,
                        style = Stroke(width = 2.6f)
                    )
                }
            }
        }

        // 2. Interactive Listener Sweet-Spot Headphones Button at (0, 0) — Tap to Measure Distance + Mic Balance + All Sync!
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        listenerX.roundToInt() - with(density) { 21.dp.roundToPx() },
                        listenerY.roundToInt() - with(density) { 21.dp.roundToPx() }
                    )
                }
                .size(42.dp),
            contentAlignment = Alignment.Center
        ) {
            // Subtle front-facing direction triangle (+Y)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val tri = Path().apply {
                    moveTo(size.width / 2f, -6f)
                    lineTo(size.width / 2f - 5f, 2f)
                    lineTo(size.width / 2f + 5f, 2f)
                    close()
                }
                drawPath(tri, color = accentColor)
            }
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .shadow(if (calRunning) 12.dp else 6.dp, CircleShape, ambientColor = accentColor, spotColor = accentColor)
                    .clip(CircleShape)
                    .background(if (calRunning) accentColor else if (isDark) Color(0xFF151519) else Color(0xFF18181B))
                    .border(
                        width = if (calRunning) 2.dp else 1.6.dp,
                        color = if (calRunning) Color.White.copy(alpha = 0.7f) else accentColor.copy(alpha = 0.9f),
                        shape = CircleShape
                    )
                    .duoInteractive(CircleShape, focusColor = Color.White) {
                        runMinimalCalibration("full_sync")
                    },
                contentAlignment = Alignment.Center
            ) {
                if (calRunning) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = Color.White)
                } else {
                    Icon(
                        Icons.Rounded.Headphones,
                        contentDescription = "Đo khoảng cách, cân bằng loa và All Sync",
                        tint = Color.White,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        // 3. Stationary Draggable 2D Speaker Orbs (ZERO floating/bobbing animation!)
        val secondaryCount = (resolvedSpeakers.size - 1).coerceAtLeast(0)
        resolvedSpeakers.forEach { (d, sp) ->
            val (sx, sy) = SpatialAudioEngine.metersToPixels(sp.xMeters, sp.yMeters, viewport)
            val comp = computedMap[d.deviceId]
            val radiusDp = if (d.isHost) hostRadiusDp else peerRadiusDp
            val radiusPx = if (d.isHost) hostRadiusPx else peerRadiusPx
            val boxHalfWpx = with(density) { 56.dp.toPx() }
            val clampedCx = sx.toFloat().coerceIn(radiusPx + 10f, (widthPx - radiusPx - 10f).coerceAtLeast(radiusPx + 10f))
            val clampedCy = sy.toFloat().coerceIn(radiusPx + 58f, (heightPx - radiusPx - 118f).coerceAtLeast(radiusPx + 58f))
            val isDragging = draggingId == d.deviceId
            val isSelected = selectedSpeakerId == d.deviceId
            val roleShort = SpatialAudioEngine.classifySpeakerPositionRole(sp.xMeters, sp.yMeters)
            val ff = SuperDeviceEngine.classifyFormFactor(d.name, d.os)

            Column(
                modifier = Modifier
                    .offset {
                        IntOffset((clampedCx - boxHalfWpx).roundToInt(), (clampedCy - radiusPx).roundToInt())
                    }
                    .width(112.dp)
                    .pointerInput(d.deviceId, liveMasterPct) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (event.type == PointerEventType.Scroll) {
                                    val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                    if (dy != 0f) {
                                        event.changes.forEach { it.consume() }
                                        triggerWheelMasterAdjust("orb:${d.deviceId}", dy)
                                    }
                                }
                            }
                        }
                    }
                    .pointerInput(d.deviceId, zoom, widthPx, heightPx) {
                        var curPx = sx
                        var curPy = sy
                        detectDragGestures(
                            onDragStart = {
                                curPx = sx
                                curPy = sy
                                draggingId = d.deviceId
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                curPx += dragAmount.x
                                curPy += dragAmount.y
                                val (xm, ym) = SpatialAudioEngine.pixelsToMeters(curPx, curPy, viewport, snap = true)
                                updateSpeaker(d.deviceId, { it.copy(xMeters = xm, yMeters = ym) }, delayImmediate = false)
                            },
                            onDragEnd = {
                                draggingId = null
                                val (xm, ym) = SpatialAudioEngine.pixelsToMeters(curPx, curPy, viewport, snap = true)
                                updateSpeaker(d.deviceId, { it.copy(xMeters = xm, yMeters = ym) }, delayImmediate = true)
                            },
                            onDragCancel = { draggingId = null }
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(modifier = Modifier.size(radiusDp * 2), contentAlignment = Alignment.Center) {
                    if (wheelBadgeTarget == "orb:${d.deviceId}") {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .offset(y = (-22).dp)
                                .clip(CircleShape)
                                .background(Color(0xF0111115))
                                .border(1.dp, accentColor.copy(alpha = 0.85f), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "$wheelBadgePct%",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color(0xFFFF8A4C)
                            )
                        }
                    }
                    val orbMod = Modifier
                        .matchParentSize()
                        .shadow(if (d.isHost || isDragging) 14.dp else 7.dp, CircleShape, ambientColor = accentColor, spotColor = accentColor)
                        .clip(CircleShape)
                        .background(
                            when {
                                d.isHost -> Brush.radialGradient(listOf(Color(0xFFF48144), Color(0xFFD95D24), Color(0xFFB34212)))
                                isDark -> Brush.radialGradient(listOf(Color(0xFF2D2D36), Color(0xFF1A1A20)))
                                else -> Brush.radialGradient(listOf(Color.White, Color(0xFFF1EDE6)))
                            }
                        )
                        .border(
                            width = if (isDragging || isSelected || d.isHost) 1.8.dp else 1.dp,
                            color = when {
                                d.isHost -> Color.White.copy(alpha = 0.42f)
                                isDragging || isSelected -> accentColor
                                else -> DuoColors.Hairline
                            },
                            shape = CircleShape
                        )
                        .then(if (d.isHost) Modifier.focusRequester(hostFocus) else Modifier)
                        .duoInteractive(CircleShape, focusColor = if (d.isHost) Color.White else accentColor) {
                            if (d.isHost) {
                                triggerPlayPause()
                            } else {
                                selectedSpeakerId = if (selectedSpeakerId == d.deviceId) null else d.deviceId
                                showVolumeControl = false
                            }
                        }

                    Box(modifier = orbMod, contentAlignment = Alignment.Center) {
                        if (d.isHost) {
                            Icon(
                                imageVector = when {
                                    isLiveAppMode -> Icons.Default.GraphicEq
                                    state.musicPlaying -> Icons.Default.Pause
                                    else -> Icons.Default.PlayArrow
                                },
                                contentDescription = "Host Play/Pause",
                                tint = Color.White,
                                modifier = Modifier.size(radiusDp * 0.92f)
                            )
                        } else {
                            Icon(
                                imageVector = when (ff) {
                                    SuperDeviceFormFactor.LAPTOP -> Icons.Default.Computer
                                    SuperDeviceFormFactor.TABLET -> Icons.Default.Tablet
                                    SuperDeviceFormFactor.TV -> Icons.Default.Tv
                                    SuperDeviceFormFactor.SPEAKER -> Icons.Default.Speaker
                                    else -> Icons.Default.Smartphone
                                },
                                contentDescription = d.name,
                                tint = DuoColors.InkPrimary,
                                modifier = Modifier.size(radiusDp * 0.85f)
                            )
                        }
                    }

                    if (d.isHost && secondaryCount > 0) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 2.dp, y = (-2).dp)
                                .size(21.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.4.dp, accentColor, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("$secondaryCount", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = accentColor)
                        }
                    } else if (!d.isHost) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .offset(x = (-1).dp, y = (-1).dp)
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(if (isActiveAudio) Color(0xFF22C55E) else accentColor)
                                .border(1.8.dp, DuoColors.Canvas, CircleShape)
                        )
                    }
                }

                Text(
                    text = d.name,
                    fontSize = 11.sp,
                    fontWeight = if (d.isHost || isSelected) FontWeight.Bold else FontWeight.SemiBold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = if (isDragging) {
                        "${String.format("%.1f", comp?.distanceM ?: 1.0)}m · ${String.format("%.1f", comp?.acousticDelayMs ?: 0.0)}ms"
                    } else {
                        "${String.format("%.1f", comp?.distanceM ?: 1.0)}m · $roleShort"
                    },
                    fontSize = 9.sp,
                    fontWeight = if (isDragging) FontWeight.Bold else FontWeight.Medium,
                    color = if (isDragging || isSelected) accentColor else DuoColors.InkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center
                )
            }
        }

        // 4. Ultra-clean Top Floating Bar (Mode switch + Explicit "Đo vị trí loa" / Mic Calibrate + Fit / Reset)
        MinimalSpatialTopBar(
            isLiveAppMode = isLiveAppMode,
            calRunning = calRunning,
            isCompactWidth = maxWidth < 470.dp,
            calBannerText = calBannerText,
            onSelectMode = { appMode ->
                if (appMode && !isLiveAppMode) {
                    client.toggleLiveAudioBridge("android_to_win")
                    onRunInBackground()
                } else if (!appMode && isLiveAppMode) {
                    client.toggleLiveAudioBridge("off")
                }
            },
            onMeasureDistance = { runMinimalCalibration("distance") },
            onCalibrateMic = { runMinimalCalibration("calibrate") },
            onZoomOut = { zoom = (zoom - 0.15f).coerceIn(0.25f, 3.0f) },
            onFit = { fitAllSpeakers() },
            onZoomIn = { zoom = (zoom + 0.15f).coerceIn(0.25f, 3.0f) },
            onReset = {
                applySpatialConfig(SpatialAudioConfig(speakers = emptyMap()), delayImmediate = true)
                fitAllSpeakers()
            },
            onDismissBanner = { calBannerText = "" },
            modifier = Modifier.align(Alignment.TopCenter)
        )

        // 5. Bottom Floating Stack: Selected Speaker Pill / Volume Pill + Now-Playing Dock
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val selEntry = selectedSpeakerId?.let { id -> resolvedSpeakers.firstOrNull { it.first.deviceId == id } }
            if (selEntry != null) {
                val (selDev, selSp) = selEntry
                val selComp = computedMap[selDev.deviceId]
                MinimalSpatialSelectedSpeakerBar(
                    name = selDev.name,
                    role = SpatialAudioEngine.classifySpeakerPositionRole(selSp.xMeters, selSp.yMeters),
                    distanceM = selComp?.distanceM ?: 1.0,
                    delayMs = selComp?.acousticDelayMs ?: 0.0,
                    trimDb = selSp.manualTrimDb,
                    onAdjustDistance = { delta ->
                        val nextDist = ((selComp?.distanceM ?: 1.0) + delta)
                            .coerceIn(SpatialAudioEngine.MIN_DISTANCE_M, SpatialAudioEngine.MAX_DISTANCE_M)
                        val (nx, ny) = SpatialAudioEngine.setSpeakerDistance(selSp.xMeters, selSp.yMeters, nextDist)
                        updateSpeaker(selDev.deviceId, { it.copy(xMeters = nx, yMeters = ny) }, delayImmediate = true)
                    },
                    onAdjustTrim = { delta ->
                        updateSpeaker(
                            selDev.deviceId,
                            { it.copy(manualTrimDb = SpatialAudioEngine.snapMeters((it.manualTrimDb + delta).coerceIn(-12.0, 12.0))) },
                            delayImmediate = true
                        )
                    },
                    onClose = { selectedSpeakerId = null }
                )
            } else if (showVolumeControl) {
                MinimalAudioVolumePill(
                    volumePct = liveMasterPct,
                    muted = state.sourceVolumeMuted || liveMasterPct == 0,
                    deviceCount = resolvedSpeakers.size,
                    wheelBadgePct = if (wheelBadgeTarget == "master-pill") wheelBadgePct else null,
                    onWheelScroll = { dy -> triggerWheelMasterAdjust("master-pill", dy) },
                    onToggleMute = { client.toggleAllSpeakersMute(!(state.sourceVolumeMuted || liveMasterPct == 0)) },
                    onVolumeChange = { pct -> commitMasterVolumeSmooth(pct) },
                    onClose = { showVolumeControl = false }
                )
            }

            val effDurMs = state.musicDurationMs.takeIf { it > 0 }
                ?: (state.currentTrack?.durationMs?.toInt() ?: 0)
            MinimalSpatialBottomDock(
                isLiveAppMode = isLiveAppMode,
                isPlaying = state.musicPlaying,
                trackSeed = state.currentTrack?.id ?: state.currentTrack?.title ?: "duo-audio",
                trackTitle = state.currentTrack?.title,
                trackCount = allTracks.size,
                speakerCount = resolvedSpeakers.size,
                positionMs = state.musicPositionMs,
                durationMs = effDurMs,
                audioLevel = state.musicAudioLevel,
                wavePhase = wavePhase,
                masterVolumePct = liveMasterPct,
                masterMuted = state.sourceVolumeMuted || liveMasterPct == 0,
                volumeOpen = showVolumeControl,
                dockWheelBadgePct = if (wheelBadgeTarget == "dock-master") wheelBadgePct else null,
                onDockSpeakerWheel = { dy -> triggerWheelMasterAdjust("dock-master", dy) },
                onOpenTracks = { showTrackSheet = true },
                onPrev = { client.skipTrack(-1) },
                onPlayPause = { triggerPlayPause() },
                onNext = { client.skipTrack(1) },
                onSeekMs = { targetMs -> client.seekMusic(targetMs) },
                onToggleVolume = {
                    selectedSpeakerId = null
                    showVolumeControl = !showVolumeControl
                }
            )
        }
    }

    if (showTrackSheet) {
        MinimalAudioTrackDialog(
            allTracks = allTracks,
            currentTrack = state.currentTrack,
            onPlayTrack = { tr ->
                client.playTrackSyncedFromUi(tr)
                showTrackSheet = false
            },
            onDismiss = { showTrackSheet = false }
        )
    }
}

@Composable
private fun MinimalSpatialTopBar(
    isLiveAppMode: Boolean,
    calRunning: Boolean,
    isCompactWidth: Boolean,
    calBannerText: String,
    onSelectMode: (Boolean) -> Unit,
    onMeasureDistance: () -> Unit,
    onCalibrateMic: () -> Unit,
    onZoomOut: () -> Unit,
    onFit: () -> Unit,
    onZoomIn: () -> Unit,
    onReset: () -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, start = 12.dp, end = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val measureGroup: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, if (calRunning) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onMeasureDistance() }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (calRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = DuoColors.Accent)
                    } else {
                        Icon(Icons.Rounded.Straighten, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        text = if (calRunning) "Đang đo..." else "Đo vị trí loa",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onCalibrateMic() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = "Cân bằng bằng micro", tint = DuoColors.InkPrimary, modifier = Modifier.size(14.dp))
                }
            }
        }

        val modeSwitchGroup: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                listOf(false to "Thư viện", true to "Mọi ứng dụng").forEach { (appMode, label) ->
                    val active = isLiveAppMode == appMode
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) DuoColors.Accent else Color.Transparent)
                            .duoInteractive(CircleShape, focusColor = if (active) Color.White else DuoColors.Accent) {
                                onSelectMode(appMode)
                            }
                            .padding(horizontal = 11.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (active) Color.White else DuoColors.InkSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        val zoomGroup: @Composable () -> Unit = {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onZoomOut() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ZoomOut, contentDescription = "Thu nhỏ", tint = DuoColors.InkSecondary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onFit() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "Vừa khung", tint = DuoColors.InkSecondary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onZoomIn() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.ZoomIn, contentDescription = "Phóng to", tint = DuoColors.InkSecondary, modifier = Modifier.size(14.dp))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onReset() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.RestartAlt, contentDescription = "Đặt lại 2D", tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                }
            }
        }

        if (isCompactWidth) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                modeSwitchGroup()
                zoomGroup()
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
                verticalAlignment = Alignment.CenterVertically
            ) {
                measureGroup()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                measureGroup()
                modeSwitchGroup()
                zoomGroup()
            }
        }

        if (calBannerText.isNotBlank()) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.55f), CircleShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = calBannerText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 260.dp)
                )
                if (!calRunning) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Đóng",
                        tint = DuoColors.InkMuted,
                        modifier = Modifier
                            .size(14.dp)
                            .duoInteractive(CircleShape) { onDismissBanner() }
                    )
                }
            }
        }
    }
}

@Composable
private fun MinimalSpatialSelectedSpeakerBar(
    name: String,
    role: String,
    distanceM: Double,
    delayMs: Double,
    trimDb: Double,
    onAdjustDistance: (Double) -> Unit,
    onAdjustTrim: (Double) -> Unit,
    onClose: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(name, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "$role · ${String.format("%.1f", delayMs)}ms",
                fontSize = 10.sp,
                color = DuoColors.InkMuted,
                maxLines = 1
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onAdjustDistance(-0.1) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                }
                Text("${String.format("%.1f", distanceM)}m", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onAdjustDistance(0.1) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onAdjustTrim(-0.5) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                }
                Text(
                    "${if (trimDb >= 0) "+" else ""}${String.format("%.1f", trimDb)}dB",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onAdjustTrim(0.5) },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                }
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onClose() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkMuted, modifier = Modifier.size(13.dp))
            }
        }
    }
}

@Composable
private fun MinimalAudioVolumePill(
    volumePct: Int,
    muted: Boolean,
    deviceCount: Int,
    wheelBadgePct: Int? = null,
    onWheelScroll: (Float) -> Unit = {},
    onToggleMute: () -> Unit,
    onVolumeChange: (Int) -> Unit,
    onClose: () -> Unit
) {
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var lastDispatchMs by remember { mutableStateOf(0L) }
    val displayFraction = (dragFraction ?: (volumePct.coerceIn(0, 100) / 100f)).coerceIn(0f, 1f)
    val displayPct = (displayFraction * 100f).roundToInt().coerceIn(0, 100)

    Box(modifier = Modifier.fillMaxWidth()) {
        if (wheelBadgePct != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = 8.dp, y = (-24).dp)
                    .clip(CircleShape)
                    .background(Color(0xF0111115))
                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.85f), CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text("$wheelBadgePct%", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFFFF8A4C))
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(18.dp))
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type == PointerEventType.Scroll) {
                                val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                if (dy != 0f) {
                                    event.changes.forEach { it.consume() }
                                    onWheelScroll(dy)
                                }
                            }
                        }
                    }
                }
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onToggleMute() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (muted || displayPct <= 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Tắt/bật tiếng tổng thể",
                    tint = DuoColors.Accent,
                    modifier = Modifier.size(16.dp)
                )
            }
            Column(modifier = Modifier.widthIn(min = 86.dp)) {
                Text("Âm lượng tổng thể", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary, maxLines = 1)
                Text("$deviceCount thiết bị", fontSize = 9.5.sp, color = DuoColors.InkMuted, maxLines = 1)
            }
            Slider(
                value = displayFraction,
                onValueChange = { v ->
                    dragFraction = v
                    val now = System.currentTimeMillis()
                    if (now - lastDispatchMs >= 75L) {
                        lastDispatchMs = now
                        onVolumeChange((v * 100f).roundToInt().coerceIn(0, 100))
                    }
                },
                onValueChangeFinished = {
                    val finalPct = ((dragFraction ?: displayFraction) * 100f).roundToInt().coerceIn(0, 100)
                    dragFraction = null
                    onVolumeChange(finalPct)
                },
                valueRange = 0f..1f,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = DuoColors.Accent,
                    activeTrackColor = DuoColors.Accent,
                    inactiveTrackColor = DuoColors.Hairline
                )
            )
            Text("$displayPct%", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onClose() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkMuted, modifier = Modifier.size(13.dp))
            }
        }
    }
}

private fun formatMinimalClock(ms: Int): String {
    if (ms <= 0) return "0:00"
    val totalSec = ms / 1000
    val m = totalSec / 60
    val s = totalSec % 60
    return "$m:${if (s < 10) "0" else ""}$s"
}

@Composable
private fun MinimalSoundWaveSeekBar(
    trackSeed: String,
    isLiveAppMode: Boolean,
    isPlaying: Boolean,
    progressRatio: Float,
    audioLevel: Float,
    wavePhase: Float,
    durationMs: Int,
    onSeekRatio: (Float) -> Unit
) {
    val seedHash = remember(trackSeed) {
        var h = 2166136261L
        for (ch in trackSeed) {
            h = (h xor ch.code.toLong()) * 16777619L
        }
        h
    }
    var dragRatio by remember { mutableStateOf<Float?>(null) }
    val displayRatio = (dragRatio ?: progressRatio).coerceIn(0f, 1f)
    val accentColor = DuoColors.Accent
    val idleColor = DuoColors.Hairline

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(26.dp)
            .pointerInput(isLiveAppMode, durationMs) {
                if (isLiveAppMode || durationMs <= 0) return@pointerInput
                detectTapGestures { offset ->
                    val r = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onSeekRatio(r)
                }
            }
            .pointerInput(isLiveAppMode, durationMs) {
                if (isLiveAppMode || durationMs <= 0) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragRatio = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        dragRatio = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        dragRatio?.let { onSeekRatio(it) }
                        dragRatio = null
                    },
                    onDragCancel = { dragRatio = null }
                )
            }
    ) {
        val barCount = (size.width / 6.5.dp.toPx()).toInt().coerceIn(36, 76)
        val gap = 2.6.dp.toPx()
        val rawBarW = (size.width - gap * (barCount - 1)) / barCount
        val barW = rawBarW.coerceIn(2.dp.toPx(), 3.4.dp.toPx())
        val step = if (barCount > 1) (size.width - barW) / (barCount - 1).toFloat() else 0f
        val liveAmp = (audioLevel * 2.1f).coerceIn(0f, 1f)
        val angleBase = wavePhase * 2f * PI.toFloat()

        for (i in 0 until barCount) {
            val t = i.toFloat() / (barCount - 1).coerceAtLeast(1)
            val s = sin(((seedHash % 97).toDouble()) * 0.13 + i * 0.68) * 0.34 + cos(i * 1.27 + (seedHash and 31L) * 0.2) * 0.26
            val env = 0.62 + 0.38 * sin(t * PI)
            val baseVal = ((0.50 + s) * env).toFloat().coerceIn(0.18f, 0.96f)
            val barPos = (i + 0.5f) / barCount.toFloat()
            val played = isLiveAppMode || barPos <= displayRatio
            val distHead = abs(barPos - displayRatio)
            val normH = when {
                isLiveAppMode -> (
                    0.18f + liveAmp *
                        (0.35f + 0.65f * abs(sin(angleBase * 2f + i * 0.42f))) *
                        (0.65f + 0.35f * sin((i.toFloat() / barCount) * PI.toFloat()))
                    ).coerceIn(0.16f, 1f)
                isPlaying -> (
                    baseVal * (
                        0.76f + liveAmp * 0.42f * (if (distHead < 0.14f) 1f else 0.45f) *
                            (0.6f + 0.4f * sin(angleBase * 2.5f + i * 0.55f))
                        )
                    ).coerceIn(0.18f, 1f)
                else -> (baseVal * 0.85f).coerceIn(0.18f, 0.92f)
            }
            val barH = (size.height * normH).coerceAtLeast(4.dp.toPx())
            val x = i * step
            val y = (size.height - barH) / 2f
            val isPlayhead = !isLiveAppMode && durationMs > 0 && distHead < 0.5f / barCount
            val col = when {
                isPlayhead -> Color(0xFFFF8A4C)
                played && isLiveAppMode -> accentColor.copy(alpha = (0.42f + normH * 0.58f).coerceIn(0.35f, 1f))
                played -> accentColor
                else -> idleColor.copy(alpha = 0.82f)
            }
            drawRoundRect(
                color = col,
                topLeft = Offset(x, y),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f, barW / 2f)
            )
        }
    }
}

@Composable
private fun MinimalSpatialBottomDock(
    isLiveAppMode: Boolean,
    isPlaying: Boolean,
    trackSeed: String,
    trackTitle: String?,
    trackCount: Int,
    speakerCount: Int,
    positionMs: Int,
    durationMs: Int,
    audioLevel: Float,
    wavePhase: Float,
    masterVolumePct: Int,
    masterMuted: Boolean,
    volumeOpen: Boolean,
    dockWheelBadgePct: Int? = null,
    onDockSpeakerWheel: (Float) -> Unit = {},
    onOpenTracks: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeekMs: (Int) -> Unit,
    onToggleVolume: () -> Unit
) {
    val isLiveOrPlaying = isPlaying || isLiveAppMode
    val progressRatio = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
                        .duoInteractive(CircleShape) { onOpenTracks() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = "Danh sách nhạc", tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            isLiveAppMode -> "Phát nền mọi ứng dụng"
                            !trackTitle.isNullOrBlank() -> trackTitle
                            trackCount > 0 -> "$trackCount bài nhạc sẵn sàng"
                            else -> "Kéo loa để bố trí 2D"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            isLiveAppMode -> "$speakerCount loa 2D · Sóng âm trực tiếp"
                            durationMs > 0 -> "${formatMinimalClock(positionMs)} / ${formatMinimalClock(durationMs)} · $speakerCount loa 2D"
                            else -> "$speakerCount loa 2D · Tổng $masterVolumePct%"
                        },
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
                        .duoInteractive(CircleShape) { onPrev() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Bài trước", tint = DuoColors.InkPrimary, modifier = Modifier.size(18.dp))
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Accent)
                        .duoInteractive(CircleShape, focusColor = Color.White) { onPlayPause() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (isLiveOrPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = "Phát / Tạm dừng",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .duoInteractive(CircleShape) { onNext() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Bài tiếp", tint = DuoColors.InkPrimary, modifier = Modifier.size(18.dp))
                }
                Box(contentAlignment = Alignment.Center) {
                    if (dockWheelBadgePct != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .offset(y = (-24).dp)
                                .clip(CircleShape)
                                .background(Color(0xF0111115))
                                .border(1.dp, DuoColors.Accent.copy(alpha = 0.85f), CircleShape)
                                .padding(horizontal = 7.dp, vertical = 2.dp)
                        ) {
                            Text("$dockWheelBadgePct%", fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, color = Color(0xFFFF8A4C))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(if (volumeOpen) DuoColors.AccentSoft else Color.Transparent)
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.type == PointerEventType.Scroll) {
                                            val dy = event.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                                            if (dy != 0f) {
                                                event.changes.forEach { it.consume() }
                                                onDockSpeakerWheel(dy)
                                            }
                                        }
                                    }
                                }
                            }
                            .duoInteractive(CircleShape) { onToggleVolume() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (masterMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Âm lượng tổng thể",
                            tint = if (volumeOpen) DuoColors.Accent else DuoColors.InkSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // Integrated Sound-Wave Seek Bar directly inside the bottom music dock
        MinimalSoundWaveSeekBar(
            trackSeed = trackSeed,
            isLiveAppMode = isLiveAppMode,
            isPlaying = isPlaying,
            progressRatio = progressRatio,
            audioLevel = audioLevel,
            wavePhase = wavePhase,
            durationMs = durationMs,
            onSeekRatio = { ratio ->
                if (durationMs > 0) onSeekMs((ratio * durationMs).roundToInt())
            }
        )
    }
}

@Composable
private fun MinimalAudioTrackDialog(
    allTracks: List<TrackInfo>,
    currentTrack: TrackInfo?,
    onPlayTrack: (TrackInfo) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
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
                        .duoInteractive(CircleShape) { onDismiss() },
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
                        val isCur = currentTrack?.id == tr.id && currentTrack.source == tr.source
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isCur) DuoColors.AccentSoft else DuoColors.Canvas)
                                .border(1.dp, if (isCur) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(14.dp))
                                .duoInteractive(RoundedCornerShape(14.dp)) { onPlayTrack(tr) }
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
