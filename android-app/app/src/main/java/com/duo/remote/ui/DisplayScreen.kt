package com.duo.remote.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.os.BatteryManager
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.automirrored.filled.ScreenShare
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import kotlin.math.exp
import kotlin.math.hypot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.PendingAndroidStreamReq
import kotlin.math.abs
import kotlin.math.hypot

// Input Modes: "touch" (Direct Touch default on phones/tablets) | "trackpad" | "dpad_cursor" | "dpad_keys"
// Note: Physical USB/Bluetooth Mouse (hover, left/right/middle click, drag, scroll wheel) works ALWAYS in every mode!
private val INPUT_MODES = listOf(
    "touch" to "Cảm ứng",
    "trackpad" to "Trackpad",
    "dpad_cursor" to "D-Pad Cursor",
    "dpad_keys" to "D-Pad Keys"
)

@Composable
fun DisplayScreen(
    client: DuoClient,
    state: DuoUiState,
    isFullscreen: Boolean = false,
    onToggleFullscreen: () -> Unit = {}
) {
    val context = LocalContext.current
    val isTvHost = remember(context) {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
    var inputMode by remember {
        mutableStateOf(
            if (!isTvHost && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) "touch"
            else "dpad_cursor"
        )
    }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showArrangement by remember { mutableStateOf(false) }
    val displayLayout by client.displayLayout.collectAsState()
    val hostClients by client.hostClients.collectAsState()
    val activeKvmPeerId by client.activeHostKvmPeerId.collectAsState()
    val hostKvmCursor by client.hostKvmCursor.collectAsState()
    val showBatteryOverlay by client.prefsStore.showBatteryOverlay.collectAsState()
    val remoteImeSignal by client.remoteImeSignal.collectAsState()
    var imeBridge by remember { mutableStateOf<RemoteHostImeBridge?>(null) }
    var hostImeOpen by remember { mutableStateOf(false) }
    var holdRingPx by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var lastHandledImeSeq by remember { mutableIntStateOf(0) }
    var batteryPct by remember {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val initial = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: -1
        mutableIntStateOf(initial)
    }
    var batteryCharging by remember { mutableStateOf(false) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                if (level >= 0) {
                    batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                }
                val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                batteryCharging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            }
        }
        val sticky = context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (sticky != null) receiver.onReceive(context, sticky)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    var showKeyboardBar by remember { mutableStateOf(false) }
    var keyboardText by remember { mutableStateOf("") }
    var stageFocused by remember { mutableStateOf(false) }
    var viewOnlyLocked by remember { mutableStateOf(false) }
    var showViewOnlyBanner by remember { mutableStateOf(false) }
    var lockedZoom by remember { mutableFloatStateOf(1f) }
    var lockedPanX by remember { mutableFloatStateOf(0f) }
    var lockedPanY by remember { mutableFloatStateOf(0f) }
    // Local viewer screen rotation override (0 = auto/system, 1 = forced landscape, 2 = forced portrait).
    // Rotates the DUO viewer UI directly via Activity.requestedOrientation without needing system Auto-Rotate!
    var viewerOrientationOverride by remember { mutableIntStateOf(0) }
    val hostActivity = remember(context) {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) break
            cur = cur.baseContext
        }
        cur as? Activity
    }
    LaunchedEffect(viewOnlyLocked, state.streamActive, state.streamDirection) {
        if (viewOnlyLocked && state.streamActive && state.streamDirection == "win_to_android") {
            showViewOnlyBanner = true
            imeBridge?.hideSoftKeyboard()
            hostImeOpen = false
            kotlinx.coroutines.delay(3000L)
            showViewOnlyBanner = false
        } else {
            showViewOnlyBanner = false
            if (!viewOnlyLocked) {
                lockedZoom = 1f
                lockedPanX = 0f
                lockedPanY = 0f
            }
            if (!state.streamActive || state.streamDirection != "win_to_android") {
                imeBridge?.hideSoftKeyboard()
                hostImeOpen = false
            }
        }
    }
    LaunchedEffect(remoteImeSignal.seq, state.streamActive, state.streamDirection, viewOnlyLocked) {
        if (remoteImeSignal.seq <= 0 || remoteImeSignal.seq == lastHandledImeSeq) return@LaunchedEffect
        lastHandledImeSeq = remoteImeSignal.seq
        if (!state.streamActive || state.streamDirection != "win_to_android" || viewOnlyLocked) return@LaunchedEffect
        if (remoteImeSignal.active) {
            imeBridge?.openSoftKeyboard()
            hostImeOpen = true
        } else {
            imeBridge?.hideSoftKeyboard()
            hostImeOpen = false
        }
    }
    DisposableEffect(hostActivity) {
        onDispose {
            if (viewerOrientationOverride != 0) {
                runCatching { hostActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
        }
    }
    fun toggleViewerOrientation() {
        val act = hostActivity ?: return
        val currentlyPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        when {
            currentlyPortrait -> {
                viewerOrientationOverride = 1
                runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
            }
            viewerOrientationOverride == 1 -> {
                viewerOrientationOverride = 0
                runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
            viewerOrientationOverride == 2 -> {
                viewerOrientationOverride = 0
                runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
            }
            else -> {
                viewerOrientationOverride = 2
                runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            }
        }
    }
    var hudCollapsed by remember { mutableStateOf(true) }
    var hudToggleFocused by remember { mutableStateOf(false) }
    var hudToggleDragX by remember { mutableStateOf(0f) }
    var hudToggleDragY by remember { mutableStateOf(0f) }
    val stageFocusRequester = remember { FocusRequester() }
    val hudToggleFocus = remember { FocusRequester() }
    val hudPrimaryFocus = remember { FocusRequester() }

    // Supports ALL Portrait & Landscape resolutions
    var resMode by remember { mutableStateOf("auto") }
    var customW by remember { mutableStateOf("1920") }
    var customH by remember { mutableStateOf("1080") }
    var targetFps by remember { mutableIntStateOf(60) }
    var targetBitrate by remember { mutableIntStateOf(10) }
    var showScreenQualityMenu by remember { mutableStateOf(false) }

    val screenQualityPresets = remember {
        listOf(
            Triple("auto", "Độ phân giải tự động (mặc định)", 60 to 10),
            Triple("high", "Độ phân giải cao nhất", 60 to 18),
            Triple("medium", "Độ phân giải trung bình", 60 to 8),
            Triple("low", "Độ phân giải thấp", 30 to 4)
        )
    }

    fun applyScreenQualityPreset(presetMode: String) {
        val chosen = screenQualityPresets.firstOrNull { it.first == presetMode } ?: screenQualityPresets.first()
        resMode = chosen.first
        targetFps = chosen.third.first
        targetBitrate = chosen.third.second
        showScreenQualityMenu = false
        if (state.streamActive && state.streamDirection == "win_to_android") {
            client.updateWindowsStreamConfig(
                mode = chosen.first,
                width = customW.toIntOrNull() ?: 1920,
                height = customH.toIntOrNull() ?: 1080,
                fps = chosen.third.first,
                bitrateMbps = chosen.third.second
            )
        }
    }

    val latestInputMode by rememberUpdatedState(inputMode)
    val latestViewOnlyLocked by rememberUpdatedState(viewOnlyLocked)
    val latestStreamActive by rememberUpdatedState(state.streamActive)
    val latestStreamDirection by rememberUpdatedState(state.streamDirection)
    val latestRemoteOs by rememberUpdatedState(state.remoteOs)
    val latestIsUsbTransport by rememberUpdatedState(state.transport == "USB 0ms")

    fun cycleInputMode() {
        val idx = INPUT_MODES.indexOfFirst { it.first == inputMode }
        inputMode = INPUT_MODES[(idx + 1) % INPUT_MODES.size].first
    }

    val currentInputLabel = INPUT_MODES.firstOrNull { it.first == inputMode }?.second ?: "Trackpad"

    fun handleDpadKey(native: AndroidKeyEvent): Boolean {
        val code = native.keyCode
        val isDown = native.action == AndroidKeyEvent.ACTION_DOWN
        val repeat = native.repeatCount
        // Allow Android TV remote MENU/INFO/SETTINGS to jump D-Pad focus directly to the small orange HUD dot!
        if (isDown && (code == AndroidKeyEvent.KEYCODE_INFO || code == AndroidKeyEvent.KEYCODE_SETTINGS ||
                (code == AndroidKeyEvent.KEYCODE_MENU && latestInputMode != "dpad_cursor" && latestInputMode != "dpad_keys"))
        ) {
            runCatching { hudToggleFocus.requestFocus() }
            return true
        }
        if (latestViewOnlyLocked || !latestStreamActive || latestStreamDirection != "win_to_android") return false

        if (latestInputMode == "dpad_keys") {
            if (!isDown) return true
            when (code) {
                AndroidKeyEvent.KEYCODE_DPAD_UP -> client.sendKeyToWindows("ArrowUp")
                AndroidKeyEvent.KEYCODE_DPAD_DOWN -> client.sendKeyToWindows("ArrowDown")
                AndroidKeyEvent.KEYCODE_DPAD_LEFT -> client.sendKeyToWindows("ArrowLeft")
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> client.sendKeyToWindows("ArrowRight")
                AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER ->
                    client.sendKeyToWindows("Enter")
                AndroidKeyEvent.KEYCODE_DEL -> client.sendKeyToWindows("Backspace")
                AndroidKeyEvent.KEYCODE_TAB -> client.sendKeyToWindows("Tab")
                AndroidKeyEvent.KEYCODE_ESCAPE -> client.sendKeyToWindows("Escape")
                AndroidKeyEvent.KEYCODE_MENU -> client.sendMouseButton("right", "click")
                else -> return false
            }
            return true
        }

        // Default D-Pad Cursor mode (smooth acceleration on hold!)
        if (latestInputMode == "dpad_cursor" || isFullscreen) {
            if (!isDown) return code in setOf(
                AndroidKeyEvent.KEYCODE_DPAD_UP,
                AndroidKeyEvent.KEYCODE_DPAD_DOWN,
                AndroidKeyEvent.KEYCODE_DPAD_LEFT,
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                AndroidKeyEvent.KEYCODE_ENTER,
                AndroidKeyEvent.KEYCODE_BUTTON_A,
                AndroidKeyEvent.KEYCODE_MENU,
                AndroidKeyEvent.KEYCODE_BUTTON_B,
                AndroidKeyEvent.KEYCODE_PAGE_UP,
                AndroidKeyEvent.KEYCODE_PAGE_DOWN
            )
            val step = when {
                repeat >= 12 -> 46f
                repeat >= 5 -> 28f
                else -> 14f
            }
            when (code) {
                AndroidKeyEvent.KEYCODE_DPAD_UP -> client.sendMouseMoveRelative(0f, -step)
                AndroidKeyEvent.KEYCODE_DPAD_DOWN -> client.sendMouseMoveRelative(0f, step)
                AndroidKeyEvent.KEYCODE_DPAD_LEFT -> client.sendMouseMoveRelative(-step, 0f)
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> client.sendMouseMoveRelative(step, 0f)
                AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_BUTTON_A ->
                    client.sendMouseButton("left", "click")
                AndroidKeyEvent.KEYCODE_MENU, AndroidKeyEvent.KEYCODE_BUTTON_B, AndroidKeyEvent.KEYCODE_BUTTON_X ->
                    client.sendMouseButton("right", "click")
                AndroidKeyEvent.KEYCODE_PAGE_UP, AndroidKeyEvent.KEYCODE_CHANNEL_UP ->
                    client.sendMouseScroll(0f, 3f)
                AndroidKeyEvent.KEYCODE_PAGE_DOWN, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN ->
                    client.sendMouseScroll(0f, -3f)
                AndroidKeyEvent.KEYCODE_DEL -> client.sendKeyToWindows("Backspace")
                AndroidKeyEvent.KEYCODE_ESCAPE -> client.sendKeyToWindows("Escape")
                else -> return false
            }
            return true
        }
        return false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                horizontal = if (isFullscreen) 0.dp else 12.dp,
                vertical = if (isFullscreen) 0.dp else 8.dp
            ),
        verticalArrangement = Arrangement.spacedBy(if (isFullscreen) 0.dp else 8.dp)
    ) {
        // Top minimal telemetry & mode bar (2 clean rows on narrow portrait so text never collapses vertically!)
        if (!isFullscreen) {
            val isPortraitScreen = androidx.compose.ui.platform.LocalConfiguration.current.let {
                it.screenWidthDp < 600 || it.screenHeightDp > it.screenWidthDp
            }
            val statusInfo: @Composable (Modifier) -> Unit = { mod ->
                Row(
                    modifier = mod,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (state.streamActive) DuoColors.Accent else Color(0xFF9A968F))
                    )
                    Column(modifier = Modifier.weight(1f, fill = false)) {
                        Text(
                            text = if (state.streamActive) {
                                if (state.streamDirection == "win_to_android") "Controlling ${state.hostName}" else "Sharing Android → PC"
                            } else "Display Standby",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (state.streamActive && state.streamWidth > 0) {
                                "${state.streamWidth}×${state.streamHeight} · ${state.streamFps}fps · ${String.format("%.1f", state.streamBitrateMbps)}Mbps · ${state.rttMs}ms"
                            } else {
                                "Res: ${resMode.uppercase()} · ${targetFps}fps · ${targetBitrate}Mbps"
                            },
                            fontSize = 10.5.sp,
                            color = DuoColors.InkSecondary,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                        )
                    }
                }
            }

            val iconButtonsRow: @Composable () -> Unit = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (isPortraitScreen) 5.dp else 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val btnSize = if (isPortraitScreen) 31.dp else 34.dp
                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(if (showArrangement) DuoColors.ActivePillBg else DuoColors.Canvas)
                            .border(1.dp, if (showArrangement) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                showArrangement = !showArrangement
                                if (showArrangement) client.refreshDisplayLayout()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.GridView,
                            contentDescription = "Arrange Displays",
                            tint = if (showArrangement) DuoColors.OnActivePill else DuoColors.InkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { client.sendRotateWindows("next") },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.RotateRight,
                            contentDescription = "Rotate Controlled PC Screen 90°",
                            tint = DuoColors.InkPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(if (viewOnlyLocked) DuoColors.Accent else DuoColors.Canvas)
                            .border(1.dp, if (viewOnlyLocked) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { viewOnlyLocked = !viewOnlyLocked },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (viewOnlyLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                            contentDescription = if (viewOnlyLocked) "Unlock Control" else "Lock View Only",
                            tint = if (viewOnlyLocked) DuoColors.OnAccent else DuoColors.InkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(if (viewerOrientationOverride != 0) DuoColors.Accent else DuoColors.Canvas)
                            .border(1.dp, if (viewerOrientationOverride != 0) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { toggleViewerOrientation() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.ScreenRotation,
                            contentDescription = "Xoay ngang giao diện xem",
                            tint = if (viewerOrientationOverride != 0) DuoColors.OnAccent else DuoColors.InkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Box {
                        Box(
                            modifier = Modifier
                                .size(btnSize)
                                .clip(CircleShape)
                                .background(if (resMode != "auto") DuoColors.Accent else DuoColors.Canvas)
                                .border(1.dp, if (resMode != "auto") DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { showScreenQualityMenu = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Monitor,
                                contentDescription = "Screen - Chọn độ phân giải",
                                tint = if (resMode != "auto") DuoColors.OnAccent else DuoColors.InkPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        DropdownMenu(
                            expanded = showScreenQualityMenu && !isFullscreen,
                            onDismissRequest = { showScreenQualityMenu = false },
                            containerColor = DuoColors.Surface
                        ) {
                            screenQualityPresets.forEach { (presetId, label, _) ->
                                val selected = resMode == presetId
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = label,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) DuoColors.Accent else DuoColors.InkPrimary
                                            )
                                        }
                                    },
                                    trailingIcon = if (selected) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = DuoColors.Accent,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = { applyScreenQualityPreset(presetId) }
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(if (showBatteryOverlay) DuoColors.ActivePillBg else DuoColors.Canvas)
                            .border(1.dp, if (showBatteryOverlay) DuoColors.ActivePillBg else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { client.setShowBatteryOverlay(!showBatteryOverlay) },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (batteryCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                            contentDescription = "Toggle Battery % Overlay",
                            tint = if (showBatteryOverlay) DuoColors.OnActivePill else DuoColors.InkMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { showSettingsDialog = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Tune,
                            contentDescription = "Resolution Settings",
                            tint = DuoColors.InkPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(btnSize)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onToggleFullscreen() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Fullscreen,
                            contentDescription = "Fullscreen",
                            tint = DuoColors.InkPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }

            val actionButton: @Composable () -> Unit = {
                if (!state.streamActive) {
                    Button(
                        onClick = {
                            client.startControlWindows(
                                mode = resMode,
                                width = customW.toIntOrNull() ?: 1920,
                                height = customH.toIntOrNull() ?: 1080,
                                fps = targetFps,
                                bitrateMbps = targetBitrate,
                                includeAudio = true
                            )
                        },
                        enabled = state.connected,
                        modifier = Modifier.height(36.dp).duoFocusRing(CircleShape, Color.White),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DuoColors.Accent,
                            contentColor = DuoColors.OnAccent,
                            disabledContainerColor = DuoColors.Subtle,
                            disabledContentColor = DuoColors.InkMuted
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Control PC", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = { client.stopAllStreams(notifyHost = true, exitRemote = true) },
                        modifier = Modifier.height(36.dp).duoFocusRing(CircleShape),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary, contentColor = DuoColors.OnInkPrimary),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    }
                }
            }

            if (isPortraitScreen) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        statusInfo(Modifier.weight(1f).padding(end = 8.dp))
                        actionButton()
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        iconButtonsRow()
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    statusInfo(Modifier.weight(1f).padding(end = 8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        iconButtonsRow()
                        actionButton()
                    }
                }
            }
        }

        val hostLoadingDevices by client.hostLoadingDevices.collectAsState()
        if (!isFullscreen && showArrangement) {
            DisplayArrangementCard(
                displays = displayLayout,
                loadingDevices = hostLoadingDevices,
                onApply = { nodes -> client.applyDisplayLayout(nodes) },
                onRename = { id, name -> client.setDisplayAlias(id, name) },
                onIdentify = { client.triggerIdentifyDisplays(3000L) },
                onClose = { showArrangement = false }
            )
        }

        // Android TV / D-Pad Back button handling during fullscreen remote control:
        // 1st Back -> focuses the small orange dot (so D-Pad OK opens the HUD toolbar!)
        // 2nd Back (while already focused on orange dot) -> expands the HUD toolbar immediately
        // Back while HUD is expanded -> collapses HUD back to the orange dot & returns to remote stage
        val isViewingRemoteTop = state.streamActive && state.streamDirection == "win_to_android"
        BackHandler(enabled = isFullscreen || isViewingRemoteTop) {
            when {
                showScreenQualityMenu -> showScreenQualityMenu = false
                !hudCollapsed -> {
                    hudCollapsed = true
                    runCatching { stageFocusRequester.requestFocus() }
                }
                !hudToggleFocused -> {
                    runCatching { hudToggleFocus.requestFocus() }
                }
                else -> {
                    hudCollapsed = false
                    runCatching { hudPrimaryFocus.requestFocus() }
                }
            }
        }
        LaunchedEffect(isFullscreen, isViewingRemoteTop) {
            if (isFullscreen && !isViewingRemoteTop) {
                kotlinx.coroutines.delay(80L)
                runCatching { hudToggleFocus.requestFocus() }
            }
        }
        LaunchedEffect(hudCollapsed) {
            if (!hudCollapsed) {
                kotlinx.coroutines.delay(60L)
                runCatching { hudPrimaryFocus.requestFocus() }
            }
        }

        // Main Video Stage — Exact Aspect Ratio for ANY Portrait / Landscape / Ultrawide Resolution!
        // Supports Touch (Trackpad & Direct) + Physical USB/BT Mouse (Hover, Left/Right/Middle, Wheel) + D-Pad!
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(if (isFullscreen) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp))
                .background(DuoColors.DarkStage)
                .then(
                    if (stageFocused && !isFullscreen) Modifier.border(2.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                    else Modifier
                )
                .focusRequester(stageFocusRequester)
                .focusProperties {
                    if (isFullscreen || isViewingRemoteTop) {
                        up = hudToggleFocus
                        right = hudToggleFocus
                    }
                }
                .onFocusChanged { stageFocused = it.isFocused }
                .onPreviewKeyEvent { keyEv ->
                    // NEVER steal D-Pad events from the small orange dot or expanded HUD toolbar!
                    if (stageFocused && hudCollapsed && !hudToggleFocused &&
                        (keyEv.type == KeyEventType.KeyDown || keyEv.type == KeyEventType.KeyUp)
                    ) {
                        handleDpadKey(keyEv.nativeKeyEvent)
                    } else false
                }
                .focusable(),
            contentAlignment = Alignment.Center
        ) {
            val streamAspect = when {
                state.streamWidth > 0 && state.streamHeight > 0 ->
                    state.streamWidth.toFloat() / state.streamHeight.toFloat()
                state.hostWidth > 0 && state.hostHeight > 0 ->
                    state.hostWidth.toFloat() / state.hostHeight.toFloat()
                else -> 16f / 9f
            }
            val boxAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else 16f / 9f
            val fittedModifier = if (boxAspect > streamAspect) {
                Modifier
                    .height(maxHeight)
                    .width(maxHeight * streamAspect)
            } else {
                Modifier
                    .width(maxWidth)
                    .height(maxWidth / streamAspect)
            }

            if (state.streamActive && state.streamDirection == "win_to_android") {
                Box(modifier = fittedModifier.clipToBounds()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        update = { sv ->
                            sv.scaleX = lockedZoom
                            sv.scaleY = lockedZoom
                            sv.translationX = lockedPanX
                            sv.translationY = lockedPanY
                        },
                        factory = { ctx ->
                            // Direct zero-copy Hardware Overlay SurfaceView: eliminates TextureView/HWUI GPU copy
                            // jank on Android TVs like MiTV-MOEU0 (MT9689/Mali-G52, 92% jank -> smooth HWC scanout!)
                            SurfaceView(ctx).apply {
                                // Keep Android View focus off SurfaceView so Compose D-Pad focus stays on
                                // stageFocusRequester / hudToggleFocus (the orange dot) and toolbar controls!
                                isFocusable = false
                                isFocusableInTouchMode = false
                                holder.addCallback(object : SurfaceHolder.Callback {
                                    override fun surfaceCreated(h: SurfaceHolder) {
                                        client.attachVideoSurface(h.surface)
                                    }

                                    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                                        if (h.surface.isValid) {
                                            client.attachVideoSurface(h.surface)
                                        }
                                    }

                                    override fun surfaceDestroyed(h: SurfaceHolder) {
                                        client.attachVideoSurface(null)
                                    }
                                })

                                val activeMouseButtons = mutableSetOf<String>()
                                var lockPinchPrevDist = 0f
                                var lockPinchPrevMidX = 0f
                                var lockPinchPrevMidY = 0f
                                var lockPanPrevX = 0f
                                var lockPanPrevY = 0f
                                var lockLastTapMs = 0L
                                var lockDownRawX = 0f
                                var lockDownRawY = 0f
                                var lockMoved = false

                                fun applyLockZoomPan(
                                    view: android.view.View,
                                    targetScaleRaw: Float,
                                    focalLocalX: Float,
                                    focalLocalY: Float,
                                    dPanX: Float = 0f,
                                    dPanY: Float = 0f
                                ) {
                                    val vw = view.width.coerceAtLeast(1).toFloat()
                                    val vh = view.height.coerceAtLeast(1).toFloat()
                                    val s0 = lockedZoom
                                    val s1 = targetScaleRaw.coerceIn(1f, 5f)
                                    val dx = focalLocalX - vw / 2f
                                    val dy = focalLocalY - vh / 2f
                                    val ratio = s1 / s0.coerceAtLeast(0.01f)
                                    var nx = dx - (dx - lockedPanX) * ratio + dPanX
                                    var ny = dy - (dy - lockedPanY) * ratio + dPanY
                                    val maxX = (vw * (s1 - 1f)) / 2f
                                    val maxY = (vh * (s1 - 1f)) / 2f
                                    nx = nx.coerceIn(-maxX, maxX)
                                    ny = ny.coerceIn(-maxY, maxY)
                                    if (s1 <= 1.01f) {
                                        lockedZoom = 1f
                                        lockedPanX = 0f
                                        lockedPanY = 0f
                                    } else {
                                        lockedZoom = s1
                                        lockedPanX = nx
                                        lockedPanY = ny
                                    }
                                    view.scaleX = lockedZoom
                                    view.scaleY = lockedZoom
                                    view.translationX = lockedPanX
                                    view.translationY = lockedPanY
                                }

                                var lastHoverSendMs = 0L
                                // ===== PHYSICAL USB/BLUETOOTH MOUSE HOVER & SCROLL WHEEL =====
                                setOnGenericMotionListener { v, ev ->
                                    if (!latestStreamActive || latestStreamDirection != "win_to_android") return@setOnGenericMotionListener false
                                    if (latestViewOnlyLocked) {
                                        if (ev.actionMasked == MotionEvent.ACTION_SCROLL) {
                                            val vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                            if (vScroll != 0f) {
                                                // Google Maps style wheel zoom centered on cursor
                                                val parentPtX = (ev.x - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                val parentPtY = (ev.y - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                val factor = exp((vScroll * 0.22f).toDouble()).toFloat()
                                                applyLockZoomPan(v, lockedZoom * factor, parentPtX, parentPtY)
                                                return@setOnGenericMotionListener true
                                            }
                                        }
                                        return@setOnGenericMotionListener false
                                    }
                                    val w = v.width.coerceAtLeast(1).toFloat()
                                    val h = v.height.coerceAtLeast(1).toFloat()
                                    val nx = (ev.x / w).coerceIn(0f, 1f)
                                    val ny = (ev.y / h).coerceIn(0f, 1f)

                                    when (ev.actionMasked) {
                                        MotionEvent.ACTION_HOVER_MOVE -> {
                                            val nowMs = android.os.SystemClock.uptimeMillis()
                                            val moveMinMs = if (latestIsUsbTransport) 4L else 10L
                                            if (nowMs - lastHoverSendMs >= moveMinMs) {
                                                lastHoverSendMs = nowMs
                                                client.sendMouseMoveAbsolute(nx, ny)
                                            }
                                            true
                                        }
                                        MotionEvent.ACTION_SCROLL -> {
                                            val vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                            val hScroll = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
                                            client.sendMouseScroll(hScroll * 2f, vScroll * 2f)
                                            true
                                        }
                                        MotionEvent.ACTION_BUTTON_PRESS -> {
                                            val btn = when (ev.actionButton) {
                                                MotionEvent.BUTTON_SECONDARY -> "right"
                                                MotionEvent.BUTTON_TERTIARY -> "middle"
                                                else -> "left"
                                            }
                                            if (activeMouseButtons.add(btn)) {
                                                client.sendMouseButton(btn, "down", nx, ny)
                                            }
                                            true
                                        }
                                        MotionEvent.ACTION_BUTTON_RELEASE -> {
                                            val btn = when (ev.actionButton) {
                                                MotionEvent.BUTTON_SECONDARY -> "right"
                                                MotionEvent.BUTTON_TERTIARY -> "middle"
                                                else -> "left"
                                            }
                                            if (activeMouseButtons.remove(btn)) {
                                                client.sendMouseButton(btn, "up", nx, ny)
                                            }
                                            true
                                        }
                                        else -> false
                                    }
                                }

                                // ===== TOUCHSCREEN (WINDOWS DIRECT TOUCH / TRACKPAD + ANDROID NATIVE 1:1) & PHYSICAL MOUSE =====
                                var downX = 0f
                                var downY = 0f
                                var downNx = 0f
                                var downNy = 0f
                                var prevX = 0f
                                var prevY = 0f
                                var movedDist = 0f
                                var downTs = 0L
                                var lastTapTs = 0L
                                var lastTapNx = 0f
                                var lastTapNy = 0f
                                var maxPointers = 1
                                var activeMouseBtn = "left"
                                var trackpadDragging = false
                                var directLeftDragging = false
                                var longPressArmed = false
                                var twoFingerScrolling = false
                                var twoFingerMidPrevX = 0f
                                var twoFingerMidPrevY = 0f
                                var twoFingerStartMidNx = 0.5f
                                var twoFingerStartMidNy = 0.5f
                                var twoFingerMovedDist = 0f
                                var androidMultiActive = false
                                var lastTouchMoveSendMs = 0L
                                var pendingRelDx = 0f
                                var pendingRelDy = 0f
                                var trackpadCursorNx = 0.5f
                                var trackpadCursorNy = 0.5f
                                var trackpadLastLiftX = -10000f
                                var trackpadLastLiftY = -10000f
                                var trackpadLastLiftTs = 0L
                                var trackpadAimStabilized = false
                                val screenDensity = ctx.resources.displayMetrics.density
                                var pendingLongPressRunnable: Runnable? = null

                                fun cancelLongPressTimer(view: android.view.View) {
                                    pendingLongPressRunnable?.let { view.removeCallbacks(it) }
                                    pendingLongPressRunnable = null
                                    holdRingPx = null
                                }

                                setOnTouchListener { v, ev ->
                                    if (!latestStreamActive || latestStreamDirection != "win_to_android") return@setOnTouchListener false
                                    if (latestViewOnlyLocked) {
                                        // Google Maps style 2-finger pinch-to-zoom + drag-pan + double-tap toggle while Locked!
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN -> {
                                                lockPanPrevX = ev.rawX
                                                lockPanPrevY = ev.rawY
                                                lockDownRawX = ev.rawX
                                                lockDownRawY = ev.rawY
                                                lockMoved = false
                                                lockPinchPrevDist = 0f
                                            }
                                            MotionEvent.ACTION_POINTER_DOWN -> {
                                                if (ev.pointerCount >= 2) {
                                                    val p0x = (ev.getX(0) - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                    val p0y = (ev.getY(0) - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                    val p1x = (ev.getX(1) - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                    val p1y = (ev.getY(1) - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                    lockPinchPrevDist = hypot((p1x - p0x).toDouble(), (p1y - p0y).toDouble()).toFloat().coerceAtLeast(1f)
                                                    lockPinchPrevMidX = (p0x + p1x) / 2f
                                                    lockPinchPrevMidY = (p0y + p1y) / 2f
                                                    lockMoved = true
                                                }
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                if (ev.pointerCount >= 2) {
                                                    val p0x = (ev.getX(0) - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                    val p0y = (ev.getY(0) - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                    val p1x = (ev.getX(1) - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                    val p1y = (ev.getY(1) - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                    val dist = hypot((p1x - p0x).toDouble(), (p1y - p0y).toDouble()).toFloat().coerceAtLeast(1f)
                                                    val midX = (p0x + p1x) / 2f
                                                    val midY = (p0y + p1y) / 2f
                                                    if (lockPinchPrevDist > 1f) {
                                                        val factor = dist / lockPinchPrevDist
                                                        applyLockZoomPan(
                                                            v,
                                                            lockedZoom * factor,
                                                            midX,
                                                            midY,
                                                            midX - lockPinchPrevMidX,
                                                            midY - lockPinchPrevMidY
                                                        )
                                                    }
                                                    lockPinchPrevDist = dist
                                                    lockPinchPrevMidX = midX
                                                    lockPinchPrevMidY = midY
                                                    lockMoved = true
                                                } else if (ev.pointerCount == 1) {
                                                    val dx = ev.rawX - lockPanPrevX
                                                    val dy = ev.rawY - lockPanPrevY
                                                    if (hypot((ev.rawX - lockDownRawX).toDouble(), (ev.rawY - lockDownRawY).toDouble()) > 12.0) {
                                                        lockMoved = true
                                                    }
                                                    lockPanPrevX = ev.rawX
                                                    lockPanPrevY = ev.rawY
                                                    if (lockedZoom > 1.01f) {
                                                        applyLockZoomPan(v, lockedZoom, v.width / 2f, v.height / 2f, dx, dy)
                                                    }
                                                }
                                            }
                                            MotionEvent.ACTION_POINTER_UP -> {
                                                lockPinchPrevDist = 0f
                                                if (ev.pointerCount == 2) {
                                                    val remainIdx = if (ev.actionIndex == 0) 1 else 0
                                                    // Anchor remaining finger cleanly for continued panning
                                                    lockPanPrevX = ev.rawX
                                                    lockPanPrevY = ev.rawY
                                                    if (remainIdx >= 0) {
                                                        val rx = (ev.getX(remainIdx) - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                        val ry = (ev.getY(remainIdx) - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                        lockPinchPrevMidX = rx
                                                        lockPinchPrevMidY = ry
                                                    }
                                                }
                                            }
                                            MotionEvent.ACTION_UP -> {
                                                lockPinchPrevDist = 0f
                                                if (!lockMoved) {
                                                    val now = System.currentTimeMillis()
                                                    if (now - lockLastTapMs < 290L) {
                                                        val focalX = (ev.x - v.width / 2f) * lockedZoom + v.width / 2f + lockedPanX
                                                        val focalY = (ev.y - v.height / 2f) * lockedZoom + v.height / 2f + lockedPanY
                                                        if (lockedZoom > 1.08f) {
                                                            applyLockZoomPan(v, 1f, v.width / 2f, v.height / 2f)
                                                        } else {
                                                            applyLockZoomPan(v, 2.4f, focalX, focalY)
                                                        }
                                                        lockLastTapMs = 0L
                                                    } else {
                                                        lockLastTapMs = now
                                                    }
                                                }
                                            }
                                            MotionEvent.ACTION_CANCEL -> {
                                                lockPinchPrevDist = 0f
                                            }
                                        }
                                        return@setOnTouchListener true
                                    }
                                    val w = v.width.coerceAtLeast(1).toFloat()
                                    val h = v.height.coerceAtLeast(1).toFloat()
                                    val nx = (ev.x / w).coerceIn(0f, 1f)
                                    val ny = (ev.y / h).coerceIn(0f, 1f)

                                    val isMouse = ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
                                        (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)

                                    if (isMouse) {
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN -> {
                                                activeMouseBtn = when {
                                                    (ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> "right"
                                                    (ev.buttonState and MotionEvent.BUTTON_TERTIARY) != 0 -> "middle"
                                                    else -> "left"
                                                }
                                                if (activeMouseButtons.add(activeMouseBtn)) {
                                                    client.sendMouseButton(activeMouseBtn, "down", nx, ny)
                                                }
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                val nowMs = android.os.SystemClock.uptimeMillis()
                                                val moveMinMs = if (latestIsUsbTransport) 4L else 10L
                                                if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                    lastTouchMoveSendMs = nowMs
                                                    client.sendMouseMoveAbsolute(nx, ny)
                                                }
                                            }
                                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                                if (activeMouseButtons.remove(activeMouseBtn)) {
                                                    client.sendMouseButton(activeMouseBtn, "up", nx, ny)
                                                }
                                            }
                                        }
                                        return@setOnTouchListener true
                                    }

                                    // Android-to-Android direct 1:1 native touch + 2-finger pinch/multi-touch forwarding!
                                    // Long-press selection, teardrop handles, Copy/Paste/Cut floating menu work identically to native Android.
                                    if (latestRemoteOs == "android") {
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN -> {
                                                imeBridge?.resetComposingBuffer()
                                                androidMultiActive = false
                                                client.sendTouchToRemote("down", nx, ny)
                                            }
                                            MotionEvent.ACTION_POINTER_DOWN -> {
                                                if (ev.pointerCount == 2) {
                                                    androidMultiActive = true
                                                    val x0 = (ev.getX(0) / w).coerceIn(0f, 1f)
                                                    val y0 = (ev.getY(0) / h).coerceIn(0f, 1f)
                                                    val x1 = (ev.getX(1) / w).coerceIn(0f, 1f)
                                                    val y1 = (ev.getY(1) / h).coerceIn(0f, 1f)
                                                    client.sendMultiTouchToRemote("down", x0, y0, x1, y1)
                                                }
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                // Over wired USB/Type-C run at 250Hz (4ms); over Wi-Fi coalesce 240-300Hz -> 100Hz (10ms)
                                                val nowMs = android.os.SystemClock.uptimeMillis()
                                                val moveMinMs = if (latestIsUsbTransport) 4L else 10L
                                                if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                    lastTouchMoveSendMs = nowMs
                                                    if (androidMultiActive && ev.pointerCount >= 2) {
                                                        val x0 = (ev.getX(0) / w).coerceIn(0f, 1f)
                                                        val y0 = (ev.getY(0) / h).coerceIn(0f, 1f)
                                                        val x1 = (ev.getX(1) / w).coerceIn(0f, 1f)
                                                        val y1 = (ev.getY(1) / h).coerceIn(0f, 1f)
                                                        client.sendMultiTouchToRemote("move", x0, y0, x1, y1)
                                                    } else if (!androidMultiActive) {
                                                        client.sendTouchToRemote("move", nx, ny)
                                                    }
                                                }
                                            }
                                            MotionEvent.ACTION_POINTER_UP -> {
                                                if (androidMultiActive && ev.pointerCount <= 2) {
                                                    androidMultiActive = false
                                                    val x0 = (ev.getX(0) / w).coerceIn(0f, 1f)
                                                    val y0 = (ev.getY(0) / h).coerceIn(0f, 1f)
                                                    val x1 = if (ev.pointerCount >= 2) (ev.getX(1) / w).coerceIn(0f, 1f) else x0
                                                    val y1 = if (ev.pointerCount >= 2) (ev.getY(1) / h).coerceIn(0f, 1f) else y0
                                                    client.sendMultiTouchToRemote("up", x0, y0, x1, y1)
                                                }
                                            }
                                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                                val act = if (ev.actionMasked == MotionEvent.ACTION_CANCEL) "cancel" else "up"
                                                if (androidMultiActive) {
                                                    androidMultiActive = false
                                                    client.sendMultiTouchToRemote(act, nx, ny, nx, ny)
                                                } else {
                                                    client.sendTouchToRemote(act, nx, ny)
                                                }
                                            }
                                        }
                                        return@setOnTouchListener true
                                    }

                                    // Windows Touchscreen handling (Direct Touch default + Trackpad option):
                                    // - 1 tap = Left Click (double-tap = word select / open)
                                    // - 2-finger tap = Right Click (Copy/Paste/Cut context menu)
                                    // - 2-finger drag = Smooth Scroll
                                    // - Hold & drag (or immediate drag) = Left-Down drag selection (bôi đen kéo chọn)
                                    // - Stationary hold (>= 460ms) & release = Right Click (Copy/Paste/Cut like Windows touch)
                                    val isDirectTouch = latestInputMode == "touch"
                                    if (ev.pointerCount > maxPointers) maxPointers = ev.pointerCount

                                    when (ev.actionMasked) {
                                        MotionEvent.ACTION_DOWN -> {
                                            imeBridge?.resetComposingBuffer()
                                            cancelLongPressTimer(v)
                                            downX = ev.x
                                            downY = ev.y
                                            downNx = nx
                                            downNy = ny
                                            prevX = ev.x
                                            prevY = ev.y
                                            movedDist = 0f
                                            maxPointers = 1
                                            directLeftDragging = false
                                            longPressArmed = false
                                            twoFingerScrolling = false
                                            twoFingerMovedDist = 0f
                                            val now = System.currentTimeMillis()
                                            trackpadDragging = !isDirectTouch && (now - lastTapTs < 280L)
                                            downTs = now
                                            if (isDirectTouch) {
                                                client.sendMouseMoveAbsolute(nx, ny)
                                            } else {
                                                // Windows Trackpad mode: cursor sits diagonally UP-LEFT of touched finger so fingertip never hides it!
                                                val mapped = WindowsTrackpadMapper.mapFingerToCursor(
                                                    fingerX = ev.x,
                                                    fingerY = ev.y,
                                                    rectLeft = 0f,
                                                    rectTop = 0f,
                                                    rectWidth = w,
                                                    rectHeight = h,
                                                    density = screenDensity
                                                )
                                                trackpadAimStabilized = !trackpadDragging && WindowsTrackpadMapper.shouldHoldAimedCursor(
                                                    downX = ev.x,
                                                    downY = ev.y,
                                                    lastLiftX = trackpadLastLiftX,
                                                    lastLiftY = trackpadLastLiftY,
                                                    elapsedSinceLiftMs = now - trackpadLastLiftTs,
                                                    density = screenDensity
                                                )
                                                if (!trackpadAimStabilized && !trackpadDragging) {
                                                    trackpadCursorNx = mapped.nx
                                                    trackpadCursorNy = mapped.ny
                                                    client.sendMouseMoveAbsolute(trackpadCursorNx, trackpadCursorNy)
                                                }
                                                if (trackpadDragging) {
                                                    client.sendMouseButton("left", "down", trackpadCursorNx, trackpadCursorNy)
                                                }
                                            }
                                            val lpRun = Runnable {
                                                if (maxPointers == 1 && !directLeftDragging && !trackpadDragging && movedDist < 16f) {
                                                    longPressArmed = true
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                    holdRingPx = if (isDirectTouch) {
                                                        downX to downY
                                                    } else {
                                                        (trackpadCursorNx * w) to (trackpadCursorNy * h)
                                                    }
                                                }
                                            }
                                            pendingLongPressRunnable = lpRun
                                            v.postDelayed(lpRun, 460L)
                                        }
                                        MotionEvent.ACTION_POINTER_DOWN -> {
                                            if (ev.pointerCount > maxPointers) maxPointers = ev.pointerCount
                                            cancelLongPressTimer(v)
                                            longPressArmed = false
                                            if (directLeftDragging) {
                                                client.sendMouseButton("left", "up", nx, ny)
                                                directLeftDragging = false
                                            }
                                            if (ev.pointerCount == 2) {
                                                val mx = (ev.getX(0) + ev.getX(1)) / 2f
                                                val my = (ev.getY(0) + ev.getY(1)) / 2f
                                                twoFingerMidPrevX = mx
                                                twoFingerMidPrevY = my
                                                twoFingerStartMidNx = (mx / w).coerceIn(0f, 1f)
                                                twoFingerStartMidNy = (my / h).coerceIn(0f, 1f)
                                                twoFingerMovedDist = 0f
                                                twoFingerScrolling = false
                                            }
                                        }
                                        MotionEvent.ACTION_MOVE -> {
                                            if (ev.pointerCount >= 2 && !trackpadDragging) {
                                                cancelLongPressTimer(v)
                                                longPressArmed = false
                                                val mx = (ev.getX(0) + ev.getX(1)) / 2f
                                                val my = (ev.getY(0) + ev.getY(1)) / 2f
                                                val mdx = mx - twoFingerMidPrevX
                                                val mdy = my - twoFingerMidPrevY
                                                twoFingerMovedDist += hypot(mdx.toDouble(), mdy.toDouble()).toFloat()
                                                if (twoFingerMovedDist >= 20f) {
                                                    twoFingerScrolling = true
                                                    if (abs(mdy) > 2.5f || abs(mdx) > 2.5f) {
                                                        client.sendMouseScroll(
                                                            (mdx / 24f).coerceIn(-3f, 3f),
                                                            (mdy / 22f).coerceIn(-3f, 3f),
                                                            if (isDirectTouch) twoFingerStartMidNx else trackpadCursorNx,
                                                            if (isDirectTouch) twoFingerStartMidNy else trackpadCursorNy
                                                        )
                                                    }
                                                }
                                                twoFingerMidPrevX = mx
                                                twoFingerMidPrevY = my
                                            } else if (maxPointers == 1) {
                                                val dx = ev.x - prevX
                                                val dy = ev.y - prevY
                                                movedDist += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                                val totalDist = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()).toFloat()

                                                val moveMinMs = if (latestIsUsbTransport) 4L else 10L
                                                if (isDirectTouch) {
                                                    if (!directLeftDragging && totalDist >= 14f) {
                                                        cancelLongPressTimer(v)
                                                        longPressArmed = false
                                                        directLeftDragging = true
                                                        lastTouchMoveSendMs = android.os.SystemClock.uptimeMillis()
                                                        // Start left-drag at original press anchor so drag-to-select (bôi đen) starts accurately!
                                                        client.sendMouseButton("left", "down", downNx, downNy)
                                                        client.sendMouseMoveAbsolute(nx, ny)
                                                    } else if (directLeftDragging) {
                                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                                        if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                            lastTouchMoveSendMs = nowMs
                                                            client.sendMouseMoveAbsolute(nx, ny)
                                                        }
                                                    }
                                                } else {
                                                    if (longPressArmed && !trackpadDragging && totalDist >= 14f) {
                                                        cancelLongPressTimer(v)
                                                        longPressArmed = false
                                                        trackpadDragging = true
                                                        client.sendMouseButton("left", "down", trackpadCursorNx, trackpadCursorNy)
                                                    } else if (totalDist >= 16f) {
                                                        cancelLongPressTimer(v)
                                                    }
                                                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                                                        if (trackpadAimStabilized) {
                                                            trackpadCursorNx = (trackpadCursorNx + dx / w).coerceIn(0f, 1f)
                                                            trackpadCursorNy = (trackpadCursorNy + dy / h).coerceIn(0f, 1f)
                                                        } else {
                                                            val mapped = WindowsTrackpadMapper.mapFingerToCursor(
                                                                fingerX = ev.x,
                                                                fingerY = ev.y,
                                                                rectLeft = 0f,
                                                                rectTop = 0f,
                                                                rectWidth = w,
                                                                rectHeight = h,
                                                                density = screenDensity
                                                            )
                                                            trackpadCursorNx = mapped.nx
                                                            trackpadCursorNy = mapped.ny
                                                        }
                                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                                        if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                            lastTouchMoveSendMs = nowMs
                                                            client.sendMouseMoveAbsolute(trackpadCursorNx, trackpadCursorNy)
                                                        }
                                                    }
                                                }
                                                prevX = ev.x
                                                prevY = ev.y
                                            }
                                        }
                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                            cancelLongPressTimer(v)
                                            if (abs(pendingRelDx) > 0.1f || abs(pendingRelDy) > 0.1f) {
                                                client.sendMouseMoveRelative(pendingRelDx, pendingRelDy)
                                                pendingRelDx = 0f
                                                pendingRelDy = 0f
                                            }
                                            val isCancel = ev.actionMasked == MotionEvent.ACTION_CANCEL
                                            if (!isDirectTouch && !isCancel && movedDist >= 12f) {
                                                client.sendMouseMoveAbsolute(trackpadCursorNx, trackpadCursorNy)
                                                trackpadLastLiftX = ev.x
                                                trackpadLastLiftY = ev.y
                                                trackpadLastLiftTs = System.currentTimeMillis()
                                            }
                                            if (isCancel) {
                                                if (directLeftDragging) client.sendMouseButton("left", "up", nx, ny)
                                                if (trackpadDragging) client.sendMouseButton("left", "up", trackpadCursorNx, trackpadCursorNy)
                                                directLeftDragging = false
                                                trackpadDragging = false
                                                longPressArmed = false
                                            } else if (isDirectTouch) {
                                                when {
                                                    maxPointers >= 2 -> {
                                                        val elapsed = System.currentTimeMillis() - downTs
                                                        if (!twoFingerScrolling && twoFingerMovedDist < 28f && elapsed < 450L) {
                                                            runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                            client.sendMouseButton("right", "click", twoFingerStartMidNx, twoFingerStartMidNy)
                                                        }
                                                    }
                                                    directLeftDragging -> {
                                                        client.sendMouseButton("left", "up", nx, ny)
                                                        directLeftDragging = false
                                                    }
                                                    longPressArmed -> {
                                                        // Stationary hold & release -> Context Menu (Copy / Paste / Cut)
                                                        client.sendMouseButton("right", "click", downNx, downNy)
                                                        longPressArmed = false
                                                    }
                                                    else -> {
                                                        val now = System.currentTimeMillis()
                                                        val tapDeltaPx = hypot(
                                                            ((nx - lastTapNx) * w).toDouble(),
                                                            ((ny - lastTapNy) * h).toDouble()
                                                        )
                                                        if (now - lastTapTs < 300L && tapDeltaPx < 44.0) {
                                                            client.sendMouseButton("left", "dblclick", nx, ny)
                                                            lastTapTs = 0L
                                                        } else {
                                                            client.sendMouseButton("left", "click", nx, ny)
                                                            lastTapTs = now
                                                            lastTapNx = nx
                                                            lastTapNy = ny
                                                        }
                                                    }
                                                }
                                            } else if (trackpadDragging) {
                                                client.sendMouseButton("left", "up", trackpadCursorNx, trackpadCursorNy)
                                                trackpadDragging = false
                                                lastTapTs = 0L
                                            } else if (longPressArmed) {
                                                client.sendMouseButton("right", "click", trackpadCursorNx, trackpadCursorNy)
                                                longPressArmed = false
                                            } else {
                                                val elapsed = System.currentTimeMillis() - downTs
                                                if (maxPointers >= 2 && !twoFingerScrolling && twoFingerMovedDist < 28f && elapsed < 450L) {
                                                    client.sendMouseButton("right", "click", trackpadCursorNx, trackpadCursorNy)
                                                } else if (movedDist < 20f && elapsed < 360L) {
                                                    val now = System.currentTimeMillis()
                                                    if (now - lastTapTs < 280L) {
                                                        client.sendMouseButton("left", "dblclick", trackpadCursorNx, trackpadCursorNy)
                                                        lastTapTs = 0L
                                                    } else {
                                                        client.sendMouseButton("left", "click", trackpadCursorNx, trackpadCursorNy)
                                                        lastTapTs = now
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    true
                                }
                            }
                        }
                    )

                    // Pixel-accurate touch-hold ring directly over the finger on the video surface
                    holdRingPx?.let { (rx, ry) ->
                        val halfPx = with(LocalDensity.current) { 23.dp.toPx() }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .offset { IntOffset((rx - halfPx).roundToInt(), (ry - halfPx).roundToInt()) }
                                .size(46.dp)
                                .clip(CircleShape)
                                .background(Color(0x33EA6526))
                                .border(2.dp, DuoColors.Accent, CircleShape)
                        )
                    }
                }
            } else if (state.streamActive && state.streamDirection == "android_to_win") {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    EditorialKicker("Mirroring Android", textColor = Color.White)
                    Text(
                        text = "Sharing to ${state.hostName}",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = "${state.streamWidth}×${state.streamHeight} · ${state.streamFps}fps · HW H.264",
                        fontSize = 12.sp,
                        color = Color(0xFF9F9C96)
                    )
                }
            } else if (hostClients.any { it.mode == "kvm" }) {
                // ANDROID HOST MULTI-SCREEN KVM STAGE:
                // Move USB/BT mouse, touchscreen trackpad, keyboard & D-pad seamlessly across ALL Android + Windows clients!
                val kvmClients = hostClients.filter { it.mode == "kvm" }
                val focusedClient = kvmClients.firstOrNull { it.peerId == activeKvmPeerId } ?: kvmClients.first()
                var kvmTyped by remember { mutableStateOf("") }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "KVM HOST:",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.Accent
                        )
                        kvmClients.forEach { kc ->
                            val isFocus = kc.peerId == focusedClient.peerId
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (isFocus) DuoColors.Accent else Color(0xFF1F1F24))
                                    .border(1.dp, if (isFocus) DuoColors.Accent else Color(0xFF3A3A44), CircleShape)
                                    .duoInteractive(CircleShape) { client.focusHostKvmClient(kc.peerId) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "#${kc.displayIndex} ${kc.deviceName} (${if (kc.platform == "windows") "PC" else "Android"})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isFocus) DuoColors.OnAccent else Color.White
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xFF18181D))
                            .border(1.5.dp, DuoColors.Accent.copy(alpha = 0.65f), RoundedCornerShape(18.dp))
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                android.view.View(ctx).apply {
                                    isFocusable = true
                                    isFocusableInTouchMode = true
                                    var prevX = 0f
                                    var prevY = 0f
                                    var moved = 0f
                                    var downTs = 0L
                                    var maxPointers = 1
                                    var dragging = false
                                    var lastTapTs = 0L

                                    setOnGenericMotionListener { v, ev ->
                                        val w = v.width.coerceAtLeast(1).toFloat()
                                        val h = v.height.coerceAtLeast(1).toFloat()
                                        val nx = (ev.x / w).coerceIn(0f, 1f)
                                        val ny = (ev.y / h).coerceIn(0f, 1f)
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_HOVER_MOVE -> {
                                                client.sendHostKvmMove(nx, ny, false)
                                                true
                                            }
                                            MotionEvent.ACTION_SCROLL -> {
                                                val vs = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                                val hs = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
                                                client.sendHostKvmScroll(hs * 2f, vs * 2f)
                                                true
                                            }
                                            MotionEvent.ACTION_BUTTON_PRESS -> {
                                                val btn = when (ev.actionButton) {
                                                    MotionEvent.BUTTON_SECONDARY -> "right"
                                                    MotionEvent.BUTTON_TERTIARY -> "middle"
                                                    else -> "left"
                                                }
                                                client.sendHostKvmButton(btn, "down", nx, ny)
                                                true
                                            }
                                            MotionEvent.ACTION_BUTTON_RELEASE -> {
                                                val btn = when (ev.actionButton) {
                                                    MotionEvent.BUTTON_SECONDARY -> "right"
                                                    MotionEvent.BUTTON_TERTIARY -> "middle"
                                                    else -> "left"
                                                }
                                                client.sendHostKvmButton(btn, "up", nx, ny)
                                                true
                                            }
                                            else -> false
                                        }
                                    }

                                    setOnTouchListener { v, ev ->
                                        val w = v.width.coerceAtLeast(1).toFloat()
                                        val h = v.height.coerceAtLeast(1).toFloat()
                                        val isMouse = ev.isFromSource(InputDevice.SOURCE_MOUSE) ||
                                            (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
                                        if (isMouse) {
                                            val nx = (ev.x / w).coerceIn(0f, 1f)
                                            val ny = (ev.y / h).coerceIn(0f, 1f)
                                            when (ev.actionMasked) {
                                                MotionEvent.ACTION_DOWN -> {
                                                    val btn = if ((ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0) "right" else "left"
                                                    client.sendHostKvmButton(btn, "down", nx, ny)
                                                }
                                                MotionEvent.ACTION_MOVE -> client.sendHostKvmMove(nx, ny, true)
                                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> client.sendHostKvmButton("left", "up", nx, ny)
                                            }
                                            return@setOnTouchListener true
                                        }
                                        when (ev.actionMasked) {
                                            MotionEvent.ACTION_DOWN -> {
                                                v.requestFocus()
                                                prevX = ev.x; prevY = ev.y
                                                moved = 0f; downTs = System.currentTimeMillis(); maxPointers = 1
                                                dragging = (downTs - lastTapTs) < 260L
                                                if (dragging) client.sendHostKvmButton("left", "down")
                                            }
                                            MotionEvent.ACTION_POINTER_DOWN -> {
                                                maxPointers = maxOf(maxPointers, ev.pointerCount)
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                val dx = (ev.x - prevX) / w
                                                val dy = (ev.y - prevY) / h
                                                moved += hypot((ev.x - prevX).toDouble(), (ev.y - prevY).toDouble()).toFloat()
                                                prevX = ev.x; prevY = ev.y
                                                if (ev.pointerCount >= 2) {
                                                    client.sendHostKvmScroll(dx * 8f, dy * 10f)
                                                } else {
                                                    client.sendHostKvmMoveRelative(dx * 1.45f, dy * 1.45f, dragging)
                                                }
                                            }
                                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                                if (dragging) {
                                                    client.sendHostKvmButton("left", "up")
                                                    dragging = false
                                                } else if (moved < 18f && (System.currentTimeMillis() - downTs) < 280L) {
                                                    if (maxPointers >= 2) {
                                                        client.sendHostKvmButton("right", "click")
                                                    } else {
                                                        client.sendHostKvmButton("left", "click")
                                                        lastTapTs = System.currentTimeMillis()
                                                    }
                                                }
                                            }
                                        }
                                        true
                                    }
                                }
                            }
                        )

                        Column(
                            modifier = Modifier.align(Alignment.Center),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "ĐANG ĐIỀU KHIỂN KVM → #${focusedClient.displayIndex} ${focusedClient.deviceName}",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                            Text(
                                text = "Di chuột/chạm ở đây · Trượt quá mép trái/phải để nhảy sang màn kế tiếp · Chạm 1 ngón = Click · 2 ngón = Chuột phải / Cuộn",
                                fontSize = 10.5.sp,
                                color = Color(0xFFA7A39D)
                            )
                            Text(
                                text = "Con trỏ: ${(hostKvmCursor.first * 100).toInt()}%, ${(hostKvmCursor.second * 100).toInt()}%",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.Accent
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = kvmTyped,
                            onValueChange = { kvmTyped = it },
                            placeholder = { Text("Gõ phím gửi sang ${focusedClient.deviceName}...", fontSize = 11.5.sp, color = Color(0xFF9A968F)) },
                            singleLine = true,
                            modifier = Modifier.weight(1f).height(48.dp)
                        )
                        Button(
                            onClick = {
                                if (kvmTyped.isNotEmpty()) {
                                    client.sendHostKvmText(kvmTyped)
                                    kvmTyped = ""
                                } else {
                                    client.sendHostKvmKey("Enter", "Enter")
                                }
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.height(40.dp).duoFocusRing(CircleShape, Color.White)
                        ) {
                            Text("Gửi", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                        }
                        if (focusedClient.platform == "android") {
                            listOf("back" to "←", "home" to "○", "recents" to "□").forEach { (act, sym) ->
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF232329))
                                        .duoInteractive(CircleShape) { client.sendHostKvmAndroidAction(act) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(sym, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        } else {
                            listOf("Escape" to "Esc", "Backspace" to "⌫").forEach { (k, lbl) ->
                                Box(
                                    modifier = Modifier
                                        .height(38.dp)
                                        .clip(CircleShape)
                                        .background(Color(0xFF232329))
                                        .duoInteractive(CircleShape) { client.sendHostKvmKey(k, k) }
                                        .padding(horizontal = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(lbl, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    EditorialKicker("Zero-Latency Display", textColor = Color.White)
                    Text(
                        text = "Hardware H.264 Mirror",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = if (state.connected) "Supports Touch, USB/BT Mouse & D-Pad in both Portrait and Landscape."
                        else "Connect to your Windows PC on LAN, USB 0ms, or Global Relay first.",
                        fontSize = 12.5.sp,
                        color = Color(0xFFA09D97)
                    )
                    if (state.connected) {
                        OutlinedButton(
                            onClick = {
                                val (dw, dh) = client.getDeviceResolution()
                                val aspect = dw.toFloat() / dh.coerceAtLeast(1).toFloat()
                                val maxLong = 1600
                                val (tw, th) = if (dw >= dh) {
                                    val w = dw.coerceAtMost(maxLong)
                                    w to (w / aspect).toInt()
                                } else {
                                    val h = dh.coerceAtMost(maxLong)
                                    (h * aspect).toInt() to h
                                }
                                client.startShareAndroidToWindows(
                                    PendingAndroidStreamReq(
                                        width = tw,
                                        height = th,
                                        fps = targetFps,
                                        bitrateMbps = targetBitrate.toFloat(),
                                        includeAudio = true
                                    )
                                )
                            },
                            modifier = Modifier.duoFocusRing(CircleShape),
                            shape = CircleShape
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ScreenShare, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share Android → PC", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }

            if (viewOnlyLocked && lockedZoom > 1.02f && state.streamActive && state.streamDirection == "win_to_android") {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = 12.dp, bottom = 14.dp)
                        .clip(CircleShape)
                        .background(Color(0xE00D0D0F))
                        .border(1.dp, DuoColors.Accent, CircleShape)
                        .duoInteractive(CircleShape) {
                            lockedZoom = 1f
                            lockedPanX = 0f
                            lockedPanY = 0f
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = "${String.format("%.1f", lockedZoom)}× · Đặt lại",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent
                    )
                }
            }

            if (showViewOnlyBanner && viewOnlyLocked && state.streamActive && state.streamDirection == "win_to_android") {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp)
                        .clip(CircleShape)
                        .background(Color(0xD80B0B0B))
                        .border(1.dp, DuoColors.Accent, CircleShape)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                    Text(
                        text = "Đã khóa cảm ứng (Chỉ xem)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                }
            }

            // Subtle top-left battery watermark when acting as secondary display (Extend / Duplicate / Second-only)
            val isSecondaryDisplayActive = state.projectMode in listOf("extend", "duplicate", "second_only") &&
                (state.projectDirection == "win_to_android" || (state.streamActive && state.streamDirection == "win_to_android"))
            if (showBatteryOverlay && isSecondaryDisplayActive && batteryPct >= 0) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .alpha(0.46f)
                        .clip(CircleShape)
                        .background(Color(0x66000000))
                        .border(0.75.dp, Color(0x33FFFFFF), CircleShape)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        if (batteryCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(10.dp)
                    )
                    Text(
                        text = "$batteryPct%",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                }
            }

            // Default collapsed: tiny glowing ORANGE dot at top-right (ALWAYS visible in fullscreen,
            // including Standby / Share Android->PC screens, so the user can ALWAYS exit fullscreen cleanly!).
            // Expanded: tiny glowing GRAY dot sits next to the HUD toolbar.
            val isViewingRemote = state.streamActive && state.streamDirection == "win_to_android"
            if (isFullscreen || isViewingRemote) {
                val toggleDot: @Composable () -> Unit = {
                    Box(
                        modifier = Modifier
                            .offset { IntOffset(hudToggleDragX.roundToInt(), hudToggleDragY.roundToInt()) }
                            .size(if (hudToggleFocused) 30.dp else 26.dp)
                            .clip(CircleShape)
                            .focusRequester(hudToggleFocus)
                            .focusProperties {
                                if (hudCollapsed) {
                                    down = stageFocusRequester
                                    left = stageFocusRequester
                                } else {
                                    right = hudPrimaryFocus
                                    down = stageFocusRequester
                                }
                            }
                            .onFocusChanged { hudToggleFocused = it.isFocused || it.hasFocus }
                            .pointerInput(Unit) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    hudToggleDragX += dragAmount.x
                                    hudToggleDragY += dragAmount.y
                                }
                            }
                            .duoInteractive(CircleShape, focusColor = Color.White) {
                                hudCollapsed = !hudCollapsed
                                hudToggleDragX = 0f
                                hudToggleDragY = 0f
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (hudToggleFocused) 20.dp else 14.dp)
                                .clip(CircleShape)
                                .background(
                                    if (hudCollapsed) Color(0x66D95D24) else Color(0x4D8C8984)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (hudToggleFocused) 10.dp else 7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (hudCollapsed) DuoColors.Accent else Color(0xFF8C8984)
                                    )
                            )
                        }
                    }
                }

                if (hudCollapsed) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 12.dp, end = 12.dp)
                    ) {
                        toggleDot()
                    }
                } else if (isFullscreen && !isViewingRemote) {
                    // Fullscreen Standby / Android->PC HUD: compact pill with 1-tap Exit Fullscreen button
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        toggleDot()
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xD80A0A0A))
                                .border(1.dp, Color(0x2EFFFFFF), CircleShape)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (state.streamActive) "Đang chiếu Android → PC" else "Chế độ chờ",
                                fontSize = 11.sp,
                                color = Color(0xFFEAE7E0),
                                maxLines = 1,
                                softWrap = false
                            )
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Accent)
                                    .focusRequester(hudPrimaryFocus)
                                    .duoInteractive(CircleShape, focusColor = Color.White) {
                                        hudCollapsed = true
                                        onToggleFullscreen()
                                    }
                                    .padding(horizontal = 9.dp, vertical = 4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Default.FullscreenExit,
                                        contentDescription = "Thoát toàn màn hình",
                                        tint = DuoColors.OnAccent,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "Thoát",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DuoColors.OnAccent,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                } else if (isFullscreen) {
                    val isPortraitHud = androidx.compose.ui.platform.LocalConfiguration.current.let {
                        it.screenWidthDp < 520 || it.screenHeightDp > it.screenWidthDp
                    }
                    val chipBgInactive = if (isPortraitHud) Color(0xFF1A1A1F) else Color.Transparent
                    val chipBorderInactive = if (isPortraitHud) Color(0x2EFFFFFF) else Color.Transparent
                    val chipHPad = if (isPortraitHud) 9.dp else 6.dp
                    val chipVPad = if (isPortraitHud) 5.dp else 2.dp

                    val viewLockChip: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (viewOnlyLocked) DuoColors.Accent else chipBgInactive)
                                .border(1.dp, if (viewOnlyLocked) DuoColors.Accent else chipBorderInactive, CircleShape)
                                .focusRequester(hudPrimaryFocus)
                                .duoInteractive(CircleShape, focusColor = if (viewOnlyLocked) Color.White else DuoColors.Accent) { viewOnlyLocked = !viewOnlyLocked }
                                .padding(horizontal = chipHPad, vertical = chipVPad)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(
                                    if (viewOnlyLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                                    contentDescription = "Toggle View Lock",
                                    tint = if (viewOnlyLocked) DuoColors.OnAccent else DuoColors.Accent,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = if (viewOnlyLocked) "Khóa" else "Chỉ xem",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (viewOnlyLocked) DuoColors.OnAccent else Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    val rotateChip: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (viewerOrientationOverride != 0) DuoColors.Accent else chipBgInactive)
                                .border(1.dp, if (viewerOrientationOverride != 0) DuoColors.Accent else chipBorderInactive, CircleShape)
                                .duoInteractive(CircleShape) { toggleViewerOrientation() }
                                .padding(horizontal = chipHPad, vertical = chipVPad)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Icon(
                                    Icons.Default.ScreenRotation,
                                    contentDescription = "Xoay màn hình giao diện xem",
                                    tint = if (viewerOrientationOverride != 0) DuoColors.OnAccent else DuoColors.Accent,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = "Xoay",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (viewerOrientationOverride != 0) DuoColors.OnAccent else Color.White,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    val screenQualityChip: @Composable () -> Unit = {
                        Box {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (resMode != "auto") DuoColors.Accent else chipBgInactive)
                                    .border(1.dp, if (resMode != "auto") DuoColors.Accent else chipBorderInactive, CircleShape)
                                    .duoInteractive(CircleShape) { showScreenQualityMenu = true }
                                    .padding(horizontal = chipHPad, vertical = chipVPad)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(
                                        Icons.Default.Monitor,
                                        contentDescription = "Screen - Chọn độ phân giải",
                                        tint = if (resMode != "auto") DuoColors.OnAccent else DuoColors.Accent,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "Screen",
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (resMode != "auto") DuoColors.OnAccent else Color.White,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showScreenQualityMenu && isFullscreen,
                                onDismissRequest = { showScreenQualityMenu = false },
                                containerColor = Color(0xF218181C)
                            ) {
                                screenQualityPresets.forEach { (presetId, label, _) ->
                                    val selected = resMode == presetId
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = label,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) DuoColors.Accent else Color.White
                                            )
                                        },
                                        trailingIcon = if (selected) {
                                            {
                                                Icon(
                                                    Icons.Default.Check,
                                                    contentDescription = null,
                                                    tint = DuoColors.Accent,
                                                    modifier = Modifier.size(15.dp)
                                                )
                                            }
                                        } else null,
                                        onClick = { applyScreenQualityPreset(presetId) }
                                    )
                                }
                            }
                        }
                    }

                    val inputModeChip: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(chipBgInactive)
                                .border(1.dp, if (isPortraitHud) DuoColors.Accent.copy(alpha = 0.55f) else Color.Transparent, CircleShape)
                                .duoInteractive(CircleShape) { cycleInputMode() }
                                .padding(horizontal = chipHPad, vertical = chipVPad)
                        ) {
                            Text(
                                text = currentInputLabel,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.Accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    val keyboardBtn: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .size(if (isPortraitHud) 26.dp else 22.dp)
                                .clip(CircleShape)
                                .background(if (hostImeOpen) DuoColors.Accent else if (isPortraitHud) Color(0xFF1F1F25) else Color.Transparent)
                                .duoInteractive(CircleShape) {
                                    if (hostImeOpen) imeBridge?.hideSoftKeyboard()
                                    else imeBridge?.openSoftKeyboard()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Keyboard,
                                contentDescription = "Bàn phím Host",
                                tint = if (hostImeOpen) DuoColors.OnAccent else Color.White,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }

                    val exitFullscreenBtn: @Composable () -> Unit = {
                        Box(
                            modifier = Modifier
                                .size(if (isPortraitHud) 26.dp else 22.dp)
                                .clip(CircleShape)
                                .background(if (isPortraitHud) Color(0xFF1F1F25) else Color.Transparent)
                                .duoInteractive(CircleShape) { onToggleFullscreen() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.FullscreenExit,
                                contentDescription = "Exit Fullscreen",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    if (isPortraitHud) {
                        // Portrait Phone Fullscreen HUD: Clean compact 2-row floating card — NEVER wraps text vertically!
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 10.dp)
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xD80A0A0A))
                                .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(18.dp))
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    toggleDot()
                                    Text(
                                        text = "${state.streamFps}fps · ${state.rttMs}ms",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color(0xFFEAE7E0),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    keyboardBtn()
                                    exitFullscreenBtn()
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                viewLockChip()
                                rotateChip()
                                screenQualityChip()
                                inputModeChip()
                            }
                        }
                    } else {
                        // Landscape Fullscreen HUD: Sleek single-row floating pill with horizontalScroll safeguard
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            toggleDot()
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(Color(0xB80A0A0A))
                                    .border(1.dp, Color(0x28FFFFFF), CircleShape)
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "${state.streamFps}fps · ${state.rttMs}ms",
                                    fontSize = 11.sp,
                                    color = Color(0xFFEAE7E0),
                                    maxLines = 1,
                                    softWrap = false
                                )
                                viewLockChip()
                                rotateChip()
                                screenQualityChip()
                                inputModeChip()
                                keyboardBtn()
                                exitFullscreenBtn()
                            }
                        }
                    }
                } else {
                    // Non-fullscreen remote control expanded: keep toggle dot visible at top-right so D-Pad/touch can toggle back!
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 12.dp, end = 12.dp)
                    ) {
                        toggleDot()
                    }
                }
            }

            // Native Android Host IME Bridge (alpha 0.01f — NEVER 0f so Android IMM/WindowInsets never rejects keyboard popup!):
            // Pops up the Host's OWN default keyboard automatically whenever the user selects an input field on controlled Android OR Windows!
            if (state.streamActive && state.streamDirection == "win_to_android") {
                AndroidView(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(2.dp)
                        .alpha(0.01f),
                    factory = { ctx ->
                        RemoteHostImeBridge(ctx).apply {
                            onTextDelta = { deleteBefore, text ->
                                client.sendTextDeltaToRemote(deleteBefore, text)
                            }
                            onSpecialKey = { key ->
                                client.sendKeyToWindows(key)
                            }
                            onKeyboardVisibilityHint = { visible ->
                                hostImeOpen = visible
                            }
                            imeBridge = this
                        }
                    },
                    update = { view ->
                        imeBridge = view
                    }
                )
            }

            // Ultra-compact edit toolbar floating directly above Android Host keyboard (Select All / Copy / Cut / Paste / Undo / Hide)
            if (hostImeOpen && state.streamActive && state.streamDirection == "win_to_android" && !viewOnlyLocked) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 8.dp)
                        .clip(CircleShape)
                        .background(Color(0xE8141418))
                        .border(1.dp, Color(0x55EA6526), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        "Chọn hết" to { client.sendSelectAllToRemote() },
                        "Chép" to { client.sendCopyToRemote() },
                        "Cắt" to { client.sendCutToRemote() },
                        "Dán" to { client.sendPasteToRemote() },
                        "Hoàn tác" to { client.sendUndoToRemote() },
                        "Ẩn phím" to {
                            imeBridge?.hideSoftKeyboard()
                            hostImeOpen = false
                        }
                    ).forEach { (label, action) ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (label == "Ẩn phím") DuoColors.Accent else Color(0xFF24242A))
                                .duoInteractive(CircleShape) { action() }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = label,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (label == "Ẩn phím") DuoColors.OnAccent else Color.White
                            )
                        }
                    }
                }
            }

            // Default Android navigation bar when Android 1 controls Android 2
            if (state.streamActive && state.streamDirection == "win_to_android" && state.remoteOs == "android" && !hudCollapsed && !hostImeOpen) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(CircleShape)
                        .background(Color(0xCC0A0A0A))
                        .border(1.dp, Color(0x33FFFFFF), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(
                        "back" to "← Lùi",
                        "home" to "○ Home",
                        "recents" to "□ Đa nhiệm",
                        "notifications" to "☰ TB",
                        "rotate" to "↻ Xoay"
                    ).forEach { (act, lbl) ->
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .duoInteractive(CircleShape) {
                                    if (act == "rotate") client.sendRotateWindows("next")
                                    else client.sendRemoteAndroidAction(act)
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(lbl, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }
            }
        }

        // Inline Text/Keyboard Sender Bar (Supports Vietnamese / Unicode)
        if (!isFullscreen && showKeyboardBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = keyboardText,
                    onValueChange = { keyboardText = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("Type text to Windows (Unicode/VN)...", fontSize = 12.sp) }
                )
                Button(
                    onClick = {
                        if (keyboardText.isNotEmpty()) {
                            client.sendTextToWindows(keyboardText)
                            keyboardText = ""
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary, contentColor = DuoColors.Surface)
                ) {
                    Text("Send", fontSize = 12.sp)
                }
            }
        }

        // Quick Control Bar — D-Pad, Mouse & Touch navigable!
        if (!isFullscreen && !viewOnlyLocked) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.remoteOs == "android") {
                    QuickChip("Bàn phím", hostImeOpen) {
                        if (hostImeOpen) imeBridge?.hideSoftKeyboard()
                        else imeBridge?.openSoftKeyboard()
                    }
                    QuickChip("← Back", false) { client.sendRemoteAndroidAction("back") }
                    QuickChip("Home", false) { client.sendRemoteAndroidAction("home") }
                    QuickChip("Recents", false) { client.sendRemoteAndroidAction("recents") }
                    QuickChip("Shade", false) { client.sendRemoteAndroidAction("notifications") }
                    QuickChip("Rotate ↻", false) { client.sendRotateWindows("next") }
                    QuickChip("Vol-", false) { client.sendRemoteAndroidAction("volume_down") }
                    QuickChip("Vol+", false) { client.sendRemoteAndroidAction("volume_up") }
                } else {
                    QuickChip(
                        label = "Input: $currentInputLabel",
                        active = true,
                        onClick = {
                            cycleInputMode()
                            if (inputMode.startsWith("dpad")) {
                                runCatching { stageFocusRequester.requestFocus() }
                            }
                        }
                    )
                    QuickChip(
                        label = "Bàn phím",
                        active = hostImeOpen,
                        onClick = {
                            if (hostImeOpen) imeBridge?.hideSoftKeyboard()
                            else imeBridge?.openSoftKeyboard()
                        }
                    )
                    QuickChip("Rotate PC ↻", false) { client.sendRotateWindows("next") }
                    QuickChip("Right Click", false) { client.sendMouseButton("right", "click") }
                    QuickChip("Enter", false) { client.sendKeyToWindows("Enter") }
                    QuickChip("Backspace", false) { client.sendKeyToWindows("Backspace") }
                    QuickChip("Esc", false) { client.sendWinShortcut("esc") }
                    QuickChip("Win", false) { client.sendWinShortcut("win") }
                    QuickChip("Alt+Tab", false) { client.sendWinShortcut("alt_tab") }
                    QuickChip("Ctrl+C", false) { client.sendCopyToRemote() }
                    QuickChip("Ctrl+X", false) { client.sendCutToRemote() }
                    QuickChip("Ctrl+V", false) { client.sendPasteToRemote() }
                    QuickChip("Task Mgr", false) { client.sendWinShortcut("task_manager") }
                }
            }
        }
    }

    // All-Resolution (Portrait & Landscape Auto / Custom W×H) Dialog
    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            containerColor = DuoColors.Surface,
            title = { Text("Resolution & Orientation", fontWeight = FontWeight.SemiBold, fontSize = 17.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Resolution (Landscape & Portrait)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            "auto" to "Tự động",
                            "high" to "Cao nhất",
                            "medium" to "Trung bình",
                            "low" to "Thấp",
                            "720p" to "720p",
                            "1080p" to "1080p",
                            "1440p" to "1440p",
                            "4k" to "4K",
                            "portrait_720" to "720×1280",
                            "portrait_1080" to "1080×1920",
                            "native" to "Native",
                            "custom" to "Custom"
                        ).forEach { (id, label) ->
                            QuickChip(label, resMode == id) { resMode = id }
                        }
                    }

                    if (resMode == "custom") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = customW,
                                onValueChange = { customW = it.filter(Char::isDigit) },
                                label = { Text("Width") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(DuoColors.Canvas)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        val tmp = customW
                                        customW = customH
                                        customH = tmp
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.SwapHoriz, contentDescription = "Swap Portrait/Landscape", modifier = Modifier.size(18.dp))
                            }
                            OutlinedTextField(
                                value = customH,
                                onValueChange = { customH = it.filter(Char::isDigit) },
                                label = { Text("Height") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Text("Frame Rate (FPS)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(30, 60, 90, 120).forEach { fps ->
                            QuickChip("${fps}fps", targetFps == fps) { targetFps = fps }
                        }
                    }

                    Text("Bitrate (Mbps)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(4, 10, 18, 30).forEach { mb ->
                            QuickChip("${mb}M", targetBitrate == mb) { targetBitrate = mb }
                        }
                    }

                    Text("Màn hình phụ (Extend / Duplicate)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QuickChip("Hiện % pin", showBatteryOverlay) { client.setShowBatteryOverlay(true) }
                        QuickChip("Ẩn % pin", !showBatteryOverlay) { client.setShowBatteryOverlay(false) }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSettingsDialog = false
                        if (state.streamActive && state.streamDirection == "win_to_android") {
                            client.updateWindowsStreamConfig(
                                mode = resMode,
                                width = customW.toIntOrNull() ?: 1920,
                                height = customH.toIntOrNull() ?: 1080,
                                fps = targetFps,
                                bitrateMbps = targetBitrate
                            )
                        }
                    },
                    shape = CircleShape,
                    modifier = Modifier.duoFocusRing(CircleShape),
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary, contentColor = DuoColors.Surface)
                ) {
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showSettingsDialog = false },
                    modifier = Modifier.duoFocusRing(CircleShape)
                ) {
                    Text("Cancel", color = DuoColors.InkSecondary)
                }
            }
        )
    }
}

@Composable
private fun QuickChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) DuoColors.ActivePillBg else DuoColors.Surface)
            .border(1.dp, if (active) DuoColors.ActivePillBg else DuoColors.Hairline, CircleShape)
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) DuoColors.OnActivePill else DuoColors.InkPrimary
        )
    }
}
