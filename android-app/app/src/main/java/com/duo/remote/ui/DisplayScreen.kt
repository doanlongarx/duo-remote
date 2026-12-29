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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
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
import com.duo.remote.core.AndroidHostClient
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.PendingAndroidStreamReq
import kotlin.math.abs
import kotlin.math.hypot

// Input Modes: "touch" (Direct Touch default on phones/tablets) | "trackpad" | "dpad_cursor" | "dpad_keys"
// Note: Physical USB/Bluetooth Mouse (hover, left/right/middle click, drag, scroll wheel) works ALWAYS in every mode!
@Composable
fun DisplayScreen(
    client: DuoClient,
    state: DuoUiState,
    isFullscreen: Boolean = false,
    networkSpeedMbps: Double = 0.0,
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
    val inputAssistEnabled by client.prefsStore.inputAssistEnabled.collectAsState()
    val remoteImeSignal by client.remoteImeSignal.collectAsState()
    val remoteCursorIsIBeam by client.remoteCursorIsIBeam.collectAsState()
    var imeBridge by remember { mutableStateOf<RemoteHostImeBridge?>(null) }
    var hostImeOpen by remember { mutableStateOf(false) }
    var winKbHeightPx by remember { mutableFloatStateOf(0f) }
    var imeSeenOpen by remember { mutableStateOf(false) }
    var holdRingPx by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var duoDragSelectActive by remember { mutableStateOf(false) }
    var duoDragSelectHint by remember { mutableStateOf("Đang bôi đen · Kéo để mở rộng hoặc thả tay") }
    var duoSelectionOverlay by remember { mutableStateOf<DuoNormalizedTextSelection?>(null) }
    val latestRemoteCursorIBeam by rememberUpdatedState(remoteCursorIsIBeam)
    val latestHostImeOpen by rememberUpdatedState(hostImeOpen)
    val latestRemoteImeActive by rememberUpdatedState(remoteImeSignal.active)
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
    remember(context) { DuoTouchpadPrefs.ensureLoaded(context) }
    val touchpadSettings by DuoTouchpadPrefs.settings.collectAsState()
    val latestTouchpadSettings by rememberUpdatedState(touchpadSettings)
    var portraitAutoZoomActive by remember { mutableStateOf(false) }
    var lastTapNormX by remember { mutableFloatStateOf(-1f) }
    var lastTapNormY by remember { mutableFloatStateOf(-1f) }
    var duoGestureToastText by remember { mutableStateOf("") }
    var duoGestureToastSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(duoGestureToastSeq) {
        if (duoGestureToastSeq > 0) {
            kotlinx.coroutines.delay(1450L)
            duoGestureToastText = ""
        }
    }
    LaunchedEffect(hostImeOpen) {
        if (!hostImeOpen) portraitAutoZoomActive = false
    }
    fun executeDuoTouchpadGesture(act: TouchpadGestureAction) {
        when (act) {
            is TouchpadGestureAction.None -> Unit
            is TouchpadGestureAction.MiddleClick -> {
                client.sendMouseButton("middle", "click")
                duoGestureToastText = act.label
                duoGestureToastSeq++
            }
            is TouchpadGestureAction.KeyCombo -> {
                client.sendRawKeyToWindows("press", act.code, act.key, ctrl = act.ctrl, alt = act.alt, shift = act.shift, meta = act.meta)
                duoGestureToastText = act.label
                duoGestureToastSeq++
            }
        }
    }
    val latestExecuteDuoGesture by rememberUpdatedState(::executeDuoTouchpadGesture)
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
            duoSelectionOverlay = null
            duoDragSelectActive = false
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
                duoSelectionOverlay = null
                duoDragSelectActive = false
            }
        }
    }
    LaunchedEffect(remoteImeSignal.seq, state.streamActive, state.streamDirection, state.remoteOs, viewOnlyLocked, inputAssistEnabled) {
        if (remoteImeSignal.seq <= 0 || remoteImeSignal.seq == lastHandledImeSeq) return@LaunchedEffect
        lastHandledImeSeq = remoteImeSignal.seq
        if (!state.streamActive || state.streamDirection != "win_to_android" || viewOnlyLocked) return@LaunchedEffect
        if (state.remoteOs == "windows") {
            // Target is Windows -> always use DUO's built-in Windows Virtual Keyboard (never Android system IME!)
            if (inputAssistEnabled && !remoteImeSignal.textOnly) {
                hostImeOpen = remoteImeSignal.active
                if (remoteImeSignal.active && latestTouchpadSettings.portraitAutoZoomInput) {
                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                    portraitAutoZoomActive = true
                } else if (!remoteImeSignal.active) {
                    portraitAutoZoomActive = false
                }
            }
        } else {
            // Target is Android -> always use the controlling device's default Android system keyboard!
            if (remoteImeSignal.active) {
                if (!remoteImeSignal.textOnly) {
                    imeBridge?.openSoftKeyboard(preserveMirroredBuffer = false)
                    hostImeOpen = true
                }
            } else if (!remoteImeSignal.textOnly) {
                imeBridge?.hideSoftKeyboard()
                hostImeOpen = false
            }
        }
    }

    LaunchedEffect(state.remoteOs) {
        if (state.remoteOs == "windows") {
            imeBridge?.hideSoftKeyboard()
        }
    }

    // Physical USB/Bluetooth keyboard 1:1 passthrough to Windows in DUO mode (all Windows keys & shortcuts!)
    val winHwKeyHandler: (AndroidKeyEvent) -> Boolean = remember(client) {
        { ev ->
            val st = client.state.value
            if (!st.streamActive || st.streamDirection != "win_to_android" || st.remoteOs != "windows" || viewOnlyLocked) {
                false
            } else {
                val spec = WindowsKeyMapper.mapAndroidKeyCode(ev.keyCode)
                if (spec == null) {
                    false
                } else {
                    val isDown = ev.action == AndroidKeyEvent.ACTION_DOWN
                    val isUp = ev.action == AndroidKeyEvent.ACTION_UP
                    if (isDown || isUp) {
                        client.sendRawKeyToWindows(
                            action = if (isDown) "down" else "up",
                            code = spec.code,
                            key = spec.key,
                            ctrl = ev.isCtrlPressed,
                            alt = ev.isAltPressed,
                            shift = ev.isShiftPressed,
                            meta = ev.isMetaPressed
                        )
                        if (isDown && spec.vk == 0x0D && !ev.isShiftPressed && !ev.isCtrlPressed && !ev.isAltPressed) {
                            portraitAutoZoomActive = false
                        }
                        true
                    } else false
                }
            }
        }
    }
    DisposableEffect(winHwKeyHandler, state.streamActive, state.remoteOs) {
        if (state.streamActive && state.streamDirection == "win_to_android" && state.remoteOs == "windows") {
            client.activeHardwareKeyHandler = winHwKeyHandler
        }
        onDispose {
            if (client.activeHardwareKeyHandler === winHwKeyHandler) {
                client.activeHardwareKeyHandler = null
            }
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

    val recommendedResPresetId = remember(state.transport, state.hostIp, state.rttMs, state.streamBitrateMbps, networkSpeedMbps) {
        val isUsb = state.transport.contains("USB", ignoreCase = true) ||
            state.hostIp == "127.0.0.1" ||
            state.hostIp == "localhost"
        val speed = if (networkSpeedMbps > 0.5) networkSpeedMbps else state.streamBitrateMbps.toDouble()
        recommendResolutionPresetId(isUsb = isUsb, rttMs = state.rttMs, bandwidthMbps = speed)
    }

    fun applyScreenQualityPreset(opt: DuoResolutionOption) {
        resMode = opt.id
        targetFps = opt.fps
        targetBitrate = opt.bitrateMbps
        showScreenQualityMenu = false
        if (state.streamActive && state.streamDirection == "win_to_android") {
            client.updateWindowsStreamConfig(
                mode = opt.id,
                width = customW.toIntOrNull() ?: 1920,
                height = customH.toIntOrNull() ?: 1080,
                fps = opt.fps,
                bitrateMbps = opt.bitrateMbps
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
        val idx = DUO_UNIFIED_INPUT_MODES.indexOfFirst { it.first == inputMode }
        inputMode = DUO_UNIFIED_INPUT_MODES[(idx + 1) % DUO_UNIFIED_INPUT_MODES.size].first
    }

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
                            DUO_UNIFIED_RESOLUTIONS.forEach { opt ->
                                val selected = resMode.equals(opt.id, ignoreCase = true)
                                val recommended = recommendedResPresetId.equals(opt.id, ignoreCase = true)
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Text(
                                                text = opt.label,
                                                fontSize = 12.5.sp,
                                                fontWeight = if (selected || recommended) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) DuoColors.Accent else DuoColors.InkPrimary
                                            )
                                            Text(
                                                text = opt.detail,
                                                fontSize = 10.sp,
                                                color = DuoColors.InkMuted
                                            )
                                            if (recommended) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(7.dp)
                                                        .clip(CircleShape)
                                                        .background(DuoColors.Accent)
                                                )
                                            }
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
                                    onClick = { applyScreenQualityPreset(opt) }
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
                duoSelectionOverlay != null -> duoSelectionOverlay = null
                state.remoteOs == "windows" && hostImeOpen -> hostImeOpen = false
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

            val stageDensity = LocalDensity.current
            val stageImeBottomPx = WindowInsets.ime.getBottom(stageDensity).toFloat()
            LaunchedEffect(stageImeBottomPx, state.remoteOs) {
                if (state.remoteOs == "android") {
                    if (stageImeBottomPx > 80f) {
                        imeSeenOpen = true
                        if (!hostImeOpen) hostImeOpen = true
                    } else if (imeSeenOpen && stageImeBottomPx <= 10f) {
                        imeSeenOpen = false
                        hostImeOpen = false
                    }
                }
            }
            val stageW = with(stageDensity) { maxWidth.toPx() }.coerceAtLeast(1f)
            val stageH = with(stageDensity) { maxHeight.toPx() }.coerceAtLeast(1f)
            val isPortraitStage = stageH > stageW * 1.05f
            val contentW = if (boxAspect > streamAspect) (stageH * streamAspect).coerceAtLeast(1f) else stageW
            val contentH = if (boxAspect > streamAspect) stageH else (stageW / streamAspect).coerceAtLeast(1f)
            val contentTop = (stageH - contentH) / 2f
            val latestContentW by rememberUpdatedState(contentW)
            val latestContentH by rememberUpdatedState(contentH)
            var stageWinX by remember { mutableFloatStateOf(0f) }
            var stageWinY by remember { mutableFloatStateOf(0f) }
            val latestStageWinX by rememberUpdatedState(stageWinX)
            val latestStageWinY by rememberUpdatedState(stageWinY)
            val effectiveWinKbPx = if (state.remoteOs == "windows" && hostImeOpen) {
                if (winKbHeightPx > 1f) winKbHeightPx else with(stageDensity) { 210.dp.toPx() }
            } else 0f

            // Portrait Auto-Zoom into focused Windows input box width (returns to full screen on Enter!)
            val useDuoPortraitAutoZoom = state.remoteOs == "windows" &&
                isPortraitStage &&
                portraitAutoZoomActive &&
                touchpadSettings.portraitAutoZoomInput &&
                inputAssistEnabled &&
                hostImeOpen &&
                !viewOnlyLocked &&
                state.streamActive &&
                state.streamDirection == "win_to_android"
            val duoPortraitTarget = remember(
                useDuoPortraitAutoZoom, stageW, stageH, contentW, contentH, effectiveWinKbPx,
                remoteImeSignal.rectLeft, remoteImeSignal.rectTop, remoteImeSignal.rectRight, remoteImeSignal.rectBottom,
                lastTapNormX, lastTapNormY, stageDensity.density
            ) {
                if (useDuoPortraitAutoZoom) {
                    WindowsTouchpadEngine.computePortraitInputZoom(
                        viewportW = stageW,
                        viewportH = stageH,
                        rdpW = contentW,
                        rdpH = contentH,
                        keyboardHeightPx = effectiveWinKbPx,
                        rectLeft = remoteImeSignal.rectLeft,
                        rectTop = remoteImeSignal.rectTop,
                        rectRight = remoteImeSignal.rectRight,
                        rectBottom = remoteImeSignal.rectBottom,
                        fallbackTapNx = lastTapNormX,
                        fallbackTapNy = lastTapNormY,
                        density = stageDensity.density
                    )
                } else {
                    PortraitZoomViewport(1f, 0f, 0f)
                }
            }
            val animDuoPortraitZoom by animateFloatAsState(
                targetValue = duoPortraitTarget.zoom,
                animationSpec = tween(durationMillis = 220),
                label = "duoPortraitZoom"
            )
            val animDuoPortraitPanX by animateFloatAsState(
                targetValue = duoPortraitTarget.panX,
                animationSpec = tween(durationMillis = 220),
                label = "duoPortraitPanX"
            )
            val animDuoPortraitPanY by animateFloatAsState(
                targetValue = duoPortraitTarget.panY,
                animationSpec = tween(durationMillis = 220),
                label = "duoPortraitPanY"
            )
            val duoManualZoom = lockedZoom > 1.001f
            val effectiveDuoZoom = if (duoManualZoom) lockedZoom else animDuoPortraitZoom
            val effectiveDuoPanX = if (duoManualZoom) lockedPanX else animDuoPortraitPanX
            val effectiveDuoPanY = if (duoManualZoom) lockedPanY else animDuoPortraitPanY
            val latestStageW by rememberUpdatedState(stageW)
            val latestStageH by rememberUpdatedState(stageH)
            val latestEffectiveDuoZoom by rememberUpdatedState(effectiveDuoZoom)
            val latestEffectiveDuoPanX by rememberUpdatedState(effectiveDuoPanX)
            val latestEffectiveDuoPanY by rememberUpdatedState(effectiveDuoPanY)

            val targetStageLiftPx = if (!useDuoPortraitAutoZoom && state.remoteOs == "windows" && inputAssistEnabled &&
                hostImeOpen && !viewOnlyLocked && state.streamActive && state.streamDirection == "win_to_android"
            ) {
                WindowsKeyMapper.computeImeViewportShiftPx(
                    viewportHeightPx = stageH,
                    contentTopPx = contentTop,
                    contentHeightPx = contentH,
                    imeBottomPx = effectiveWinKbPx,
                    accessoryBarPx = 0f,
                    clearanceMarginPx = with(stageDensity) { 18.dp.toPx() },
                    focusTopNorm = remoteImeSignal.rectTop,
                    focusBottomNorm = remoteImeSignal.rectBottom,
                    fallbackTapNormY = lastTapNormY
                )
            } else 0f
            val animatedStageLiftPx by animateFloatAsState(
                targetValue = targetStageLiftPx,
                animationSpec = tween(durationMillis = 190),
                label = "duoImeViewportLift"
            )

            // Anchor helper to measure full stage position in window for exact layout-invariant pinch coordinates
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        val p = coords.positionInWindow()
                        stageWinX = p.x
                        stageWinY = p.y
                    }
            )

            if (state.streamActive && state.streamDirection == "win_to_android") {
                // Resize ACTUAL SurfaceView layout bounds (not View.scaleX!) so Huawei HarmonyOS / EMUI / MIUI
                // SurfaceFlinger ALWAYS scales the MediaCodec H.264 hardware buffer cleanly at 60fps!
                val zoomedWdp = with(stageDensity) { (contentW * effectiveDuoZoom).toDp() }
                val zoomedHdp = with(stageDensity) { (contentH * effectiveDuoZoom).toDp() }
                Box(
                    modifier = Modifier
                        .requiredSize(width = zoomedWdp, height = zoomedHdp)
                        .offset {
                            IntOffset(
                                effectiveDuoPanX.roundToInt(),
                                (effectiveDuoPanY - animatedStageLiftPx).roundToInt()
                            )
                        }
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        update = { sv ->
                            if (sv.scaleX != 1f) sv.scaleX = 1f
                            if (sv.scaleY != 1f) sv.scaleY = 1f
                            if (sv.translationX != 0f) sv.translationX = 0f
                            if (sv.translationY != 0f) sv.translationY = 0f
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

                                val winLocBuf = IntArray(2)
                                fun pointerInStage(view: android.view.View, ev: MotionEvent, idx: Int): Pair<Float, Float> {
                                    view.getLocationInWindow(winLocBuf)
                                    return (winLocBuf[0] + ev.getX(idx) - latestStageWinX) to
                                        (winLocBuf[1] + ev.getY(idx) - latestStageWinY)
                                }

                                fun applyLockZoomPan(
                                    view: android.view.View,
                                    targetScaleRaw: Float,
                                    focalLocalX: Float,
                                    focalLocalY: Float,
                                    dPanX: Float = 0f,
                                    dPanY: Float = 0f
                                ) {
                                    val next = WindowsTouchpadEngine.computePinchZoomPan(
                                        oldZoom = lockedZoom,
                                        oldPanX = lockedPanX,
                                        oldPanY = lockedPanY,
                                        spanRatio = targetScaleRaw / lockedZoom.coerceAtLeast(0.01f),
                                        focalX = focalLocalX,
                                        focalY = focalLocalY,
                                        dFocalX = dPanX,
                                        dFocalY = dPanY,
                                        viewportW = latestStageW,
                                        viewportH = latestStageH,
                                        baseDrawW = latestContentW,
                                        baseDrawH = latestContentH
                                    )
                                    lockedZoom = next.zoom
                                    lockedPanX = next.panX
                                    lockedPanY = next.panY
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
                                var wordLongPressActive = false
                                var hadLongPressDrag = false
                                var dragStartNx = 0f
                                var dragStartNy = 0f
                                var dragMovedAfterStart = 0f
                                var twoFingerScrolling = false
                                var twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                var twoFingerStartSpan = 0f
                                var twoFingerPrevSpan = 0f
                                var twoFingerStartScreenCx = 0f
                                var twoFingerStartScreenCy = 0f
                                var twoFingerPrevScreenCx = 0f
                                var twoFingerPrevScreenCy = 0f
                                var twoFingerMidPrevX = 0f
                                var twoFingerMidPrevY = 0f
                                var twoFingerStartMidNx = 0.5f
                                var twoFingerStartMidNy = 0.5f
                                var twoFingerMovedDist = 0f
                                var multiStartCx = 0f
                                var multiStartCy = 0f
                                var multiSwipeFired = false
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
                                                    val (p0x, p0y) = pointerInStage(v, ev, 0)
                                                    val (p1x, p1y) = pointerInStage(v, ev, 1)
                                                    lockPinchPrevDist = hypot((p1x - p0x).toDouble(), (p1y - p0y).toDouble()).toFloat().coerceAtLeast(1f)
                                                    lockPinchPrevMidX = (p0x + p1x) / 2f
                                                    lockPinchPrevMidY = (p0y + p1y) / 2f
                                                    lockMoved = true
                                                }
                                            }
                                            MotionEvent.ACTION_MOVE -> {
                                                if (ev.pointerCount >= 2) {
                                                    val (p0x, p0y) = pointerInStage(v, ev, 0)
                                                    val (p1x, p1y) = pointerInStage(v, ev, 1)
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
                                                        applyLockZoomPan(v, lockedZoom, latestStageW / 2f, latestStageH / 2f, dx, dy)
                                                    }
                                                }
                                            }
                                            MotionEvent.ACTION_POINTER_UP -> {
                                                lockPinchPrevDist = 0f
                                                if (lockedZoom <= 1.04f) {
                                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                                }
                                                if (ev.pointerCount == 2) {
                                                    lockPanPrevX = ev.rawX
                                                    lockPanPrevY = ev.rawY
                                                }
                                            }
                                            MotionEvent.ACTION_UP -> {
                                                lockPinchPrevDist = 0f
                                                if (lockedZoom in 1.0001f..1.04f) {
                                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                                }
                                                if (!lockMoved) {
                                                    val now = System.currentTimeMillis()
                                                    if (now - lockLastTapMs < 290L) {
                                                        val (focalX, focalY) = pointerInStage(v, ev, 0)
                                                        if (lockedZoom > 1.08f) {
                                                            lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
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
                                            duoSelectionOverlay = null
                                            duoDragSelectActive = false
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
                                            wordLongPressActive = false
                                            hadLongPressDrag = false
                                            dragMovedAfterStart = 0f
                                            twoFingerScrolling = false
                                            twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                            multiSwipeFired = false
                                            twoFingerMovedDist = 0f
                                            lastTapNormX = nx
                                            lastTapNormY = ny
                                            val now = System.currentTimeMillis()
                                            trackpadDragging = !isDirectTouch && (now - lastTapTs < 280L)
                                            downTs = now
                                            if (isDirectTouch) {
                                                client.sendMouseMoveAbsolute(nx, ny, probeCursor = true)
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
                                                    client.sendMouseMoveAbsolute(trackpadCursorNx, trackpadCursorNy, probeCursor = true)
                                                } else {
                                                    client.sendMouseMoveAbsolute(trackpadCursorNx, trackpadCursorNy, probeCursor = true)
                                                }
                                                if (trackpadDragging) {
                                                    dragStartNx = trackpadCursorNx
                                                    dragStartNy = trackpadCursorNy
                                                    client.sendMouseButton("left", "down", trackpadCursorNx, trackpadCursorNy)
                                                }
                                            }
                                            val lpRun = Runnable {
                                                if (maxPointers == 1 && !directLeftDragging && !trackpadDragging && !wordLongPressActive && movedDist < 22f) {
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                    val isTextCtx = RdpSelectionGestureHelper.shouldLongPressSelectWord(
                                                        pointerIsIBeam = latestRemoteCursorIBeam,
                                                        keyboardOpen = latestHostImeOpen,
                                                        remoteInputActive = latestRemoteImeActive
                                                    )
                                                    if (isTextCtx) {
                                                        // Authentic Android-style Long-Press Word Highlight!
                                                        val sx = if (isDirectTouch) downNx else trackpadCursorNx
                                                        val sy = if (isDirectTouch) downNy else trackpadCursorNy
                                                        wordLongPressActive = true
                                                        longPressArmed = false
                                                        holdRingPx = null
                                                        dragStartNx = sx
                                                        dragStartNy = sy
                                                        dragMovedAfterStart = 0f
                                                        client.beginWordSelectionDragWindows(sx, sy)
                                                        duoDragSelectHint = "Đã bôi đen từ · Kéo để mở rộng hoặc thả tay"
                                                        duoDragSelectActive = true
                                                        if (isDirectTouch) directLeftDragging = true else trackpadDragging = true
                                                    } else {
                                                        longPressArmed = true
                                                        holdRingPx = if (isDirectTouch) {
                                                            downX to downY
                                                        } else {
                                                            (trackpadCursorNx * w) to (trackpadCursorNy * h)
                                                        }
                                                    }
                                                }
                                            }
                                            pendingLongPressRunnable = lpRun
                                            v.postDelayed(lpRun, RdpSelectionGestureHelper.LONG_PRESS_ARM_MS)
                                        }
                                        MotionEvent.ACTION_POINTER_DOWN -> {
                                            if (ev.pointerCount > maxPointers) maxPointers = ev.pointerCount
                                            cancelLongPressTimer(v)
                                            longPressArmed = false
                                            wordLongPressActive = false
                                            duoDragSelectActive = false
                                            if (directLeftDragging) {
                                                client.sendMouseButton("left", "up", nx, ny)
                                                directLeftDragging = false
                                            }
                                            if (trackpadDragging) {
                                                client.sendMouseButton("left", "up", trackpadCursorNx, trackpadCursorNy)
                                                trackpadDragging = false
                                            }
                                            if (ev.pointerCount == 2) {
                                                val (p0x, p0y) = pointerInStage(v, ev, 0)
                                                val (p1x, p1y) = pointerInStage(v, ev, 1)
                                                twoFingerStartSpan = hypot((p1x - p0x).toDouble(), (p1y - p0y).toDouble()).toFloat().coerceAtLeast(1f)
                                                twoFingerPrevSpan = twoFingerStartSpan
                                                twoFingerStartScreenCx = (p0x + p1x) / 2f
                                                twoFingerStartScreenCy = (p0y + p1y) / 2f
                                                twoFingerPrevScreenCx = twoFingerStartScreenCx
                                                twoFingerPrevScreenCy = twoFingerStartScreenCy
                                                twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                                val mx = (ev.getX(0) + ev.getX(1)) / 2f
                                                val my = (ev.getY(0) + ev.getY(1)) / 2f
                                                twoFingerMidPrevX = mx
                                                twoFingerMidPrevY = my
                                                twoFingerStartMidNx = (mx / w).coerceIn(0f, 1f)
                                                twoFingerStartMidNy = (my / h).coerceIn(0f, 1f)
                                                twoFingerMovedDist = 0f
                                                twoFingerScrolling = false
                                            } else if (ev.pointerCount >= 3) {
                                                var sx = 0f; var sy = 0f
                                                for (i in 0 until ev.pointerCount) {
                                                    val (px, py) = pointerInStage(v, ev, i)
                                                    sx += px; sy += py
                                                }
                                                multiStartCx = sx / ev.pointerCount
                                                multiStartCy = sy / ev.pointerCount
                                                multiSwipeFired = false
                                            }
                                        }
                                        MotionEvent.ACTION_MOVE -> {
                                            val tpCfg = latestTouchpadSettings
                                            if (ev.pointerCount >= 3) {
                                                cancelLongPressTimer(v)
                                                longPressArmed = false
                                                if (!multiSwipeFired) {
                                                    var sx = 0f; var sy = 0f
                                                    for (i in 0 until ev.pointerCount) {
                                                        val (px, py) = pointerInStage(v, ev, i)
                                                        sx += px; sy += py
                                                    }
                                                    val dir = WindowsTouchpadEngine.classifySwipeDirection(
                                                        dx = (sx / ev.pointerCount) - multiStartCx,
                                                        dy = (sy / ev.pointerCount) - multiStartCy,
                                                        density = screenDensity,
                                                        sensitivity = tpCfg.sensitivity
                                                    )
                                                    if (dir != null) {
                                                        multiSwipeFired = true
                                                        val act = WindowsTouchpadEngine.resolveMultiFingerSwipe(ev.pointerCount.coerceIn(3, 4), dir, tpCfg)
                                                        if (act != TouchpadGestureAction.None) {
                                                            runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                            latestExecuteDuoGesture(act)
                                                        }
                                                    }
                                                }
                                            } else if (ev.pointerCount == 2 && maxPointers == 2 && !trackpadDragging) {
                                                cancelLongPressTimer(v)
                                                longPressArmed = false
                                                val (p0x, p0y) = pointerInStage(v, ev, 0)
                                                val (p1x, p1y) = pointerInStage(v, ev, 1)
                                                val curSpan = hypot((p1x - p0x).toDouble(), (p1y - p0y).toDouble()).toFloat().coerceAtLeast(1f)
                                                val curScCx = (p0x + p1x) / 2f
                                                val curScCy = (p0y + p1y) / 2f
                                                val spanDelta = curSpan - twoFingerStartSpan
                                                val centroidMove = hypot((curScCx - twoFingerStartScreenCx).toDouble(), (curScCy - twoFingerStartScreenCy).toDouble()).toFloat()

                                                if (twoFingerMode == TwoFingerGestureMode.UNDECIDED) {
                                                    twoFingerMode = WindowsTouchpadEngine.classifyTwoFingerGesture(
                                                        spanDeltaPx = spanDelta,
                                                        centroidMovePx = centroidMove,
                                                        pinchEnabled = tpCfg.pinchToZoom,
                                                        scrollEnabled = tpCfg.twoFingerScroll,
                                                        density = screenDensity,
                                                        sensitivity = tpCfg.sensitivity
                                                    )
                                                } else if (twoFingerMode == TwoFingerGestureMode.PARALLEL_SCROLL &&
                                                    WindowsTouchpadEngine.shouldUpgradeScrollToPinch(spanDelta, centroidMove, tpCfg.pinchToZoom, screenDensity)
                                                ) {
                                                    twoFingerMode = TwoFingerGestureMode.PINCH_ZOOM
                                                }

                                                when (twoFingerMode) {
                                                    TwoFingerGestureMode.PINCH_ZOOM -> {
                                                        portraitAutoZoomActive = false
                                                        duoSelectionOverlay = null
                                                        twoFingerScrolling = true
                                                        if (twoFingerPrevSpan > 1f) {
                                                            val z = if (lockedZoom > 1.001f) lockedZoom else latestEffectiveDuoZoom.coerceAtLeast(1f)
                                                            val px = if (lockedZoom > 1.001f) lockedPanX else latestEffectiveDuoPanX
                                                            val py = if (lockedZoom > 1.001f) lockedPanY else latestEffectiveDuoPanY
                                                            val next = WindowsTouchpadEngine.computePinchZoomPan(
                                                                oldZoom = z,
                                                                oldPanX = px,
                                                                oldPanY = py,
                                                                spanRatio = curSpan / twoFingerPrevSpan,
                                                                focalX = curScCx,
                                                                focalY = curScCy,
                                                                dFocalX = curScCx - twoFingerPrevScreenCx,
                                                                dFocalY = curScCy - twoFingerPrevScreenCy,
                                                                viewportW = latestStageW,
                                                                viewportH = latestStageH,
                                                                baseDrawW = latestContentW,
                                                                baseDrawH = latestContentH
                                                            )
                                                            lockedZoom = next.zoom
                                                            lockedPanX = next.panX
                                                            lockedPanY = next.panY
                                                        }
                                                    }
                                                    TwoFingerGestureMode.PARALLEL_SCROLL -> {
                                                        duoSelectionOverlay = null
                                                        twoFingerScrolling = true
                                                        val mdx = curScCx - twoFingerPrevScreenCx
                                                        val mdy = curScCy - twoFingerPrevScreenCy
                                                        val sign = if (tpCfg.scrollDirection == "down_scrolls_down") -1f else 1f
                                                        if (abs(mdy) > 2.5f || abs(mdx) > 2.5f) {
                                                            client.sendMouseScroll(
                                                                ((mdx * sign) / 24f).coerceIn(-3f, 3f),
                                                                ((mdy * sign) / 22f).coerceIn(-3f, 3f),
                                                                if (isDirectTouch) twoFingerStartMidNx else trackpadCursorNx,
                                                                if (isDirectTouch) twoFingerStartMidNy else trackpadCursorNy
                                                            )
                                                        }
                                                    }
                                                    TwoFingerGestureMode.UNDECIDED -> Unit
                                                }
                                                twoFingerPrevSpan = curSpan
                                                twoFingerPrevScreenCx = curScCx
                                                twoFingerPrevScreenCy = curScCy
                                                twoFingerMovedDist = centroidMove
                                            } else if (maxPointers == 1) {
                                                val dx = ev.x - prevX
                                                val dy = ev.y - prevY
                                                movedDist += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                                val totalDist = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()).toFloat()

                                                val moveMinMs = if (latestIsUsbTransport) 4L else 10L
                                                if (isDirectTouch) {
                                                    if (wordLongPressActive) {
                                                        dragMovedAfterStart = totalDist
                                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                                        if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                            lastTouchMoveSendMs = nowMs
                                                            client.sendMouseMoveAbsolute(nx, ny)
                                                        }
                                                    } else if (!directLeftDragging && RdpSelectionGestureHelper.shouldStartDrag(totalDist, afterLongPress = longPressArmed, density = screenDensity)) {
                                                        val wasArmed = longPressArmed
                                                        cancelLongPressTimer(v)
                                                        longPressArmed = false
                                                        hadLongPressDrag = wasArmed
                                                        directLeftDragging = true
                                                        dragStartNx = downNx
                                                        dragStartNy = downNy
                                                        dragMovedAfterStart = totalDist
                                                        if (wasArmed || latestRemoteCursorIBeam || latestHostImeOpen || latestRemoteImeActive) {
                                                            duoDragSelectHint = "Đang bôi đen · Kéo để mở rộng hoặc thả tay"
                                                            duoDragSelectActive = true
                                                        }
                                                        lastTouchMoveSendMs = android.os.SystemClock.uptimeMillis()
                                                        // Start left-drag at original press anchor so drag-to-select (bôi đen) starts accurately!
                                                        client.sendMouseButton("left", "down", downNx, downNy)
                                                        client.sendMouseMoveAbsolute(nx, ny)
                                                    } else if (directLeftDragging) {
                                                        dragMovedAfterStart = totalDist
                                                        val nowMs = android.os.SystemClock.uptimeMillis()
                                                        if (nowMs - lastTouchMoveSendMs >= moveMinMs) {
                                                            lastTouchMoveSendMs = nowMs
                                                            client.sendMouseMoveAbsolute(nx, ny)
                                                        }
                                                    }
                                                } else {
                                                    if (longPressArmed && !trackpadDragging && RdpSelectionGestureHelper.shouldStartDrag(totalDist, afterLongPress = true, density = screenDensity)) {
                                                        cancelLongPressTimer(v)
                                                        longPressArmed = false
                                                        hadLongPressDrag = true
                                                        trackpadDragging = true
                                                        dragStartNx = trackpadCursorNx
                                                        dragStartNy = trackpadCursorNy
                                                        dragMovedAfterStart = 0f
                                                        duoDragSelectHint = "Đang bôi đen · Kéo để mở rộng hoặc thả tay"
                                                        duoDragSelectActive = true
                                                        client.sendMouseButton("left", "down", trackpadCursorNx, trackpadCursorNy)
                                                    } else if (totalDist >= 16f && !wordLongPressActive) {
                                                        cancelLongPressTimer(v)
                                                    }
                                                    if (abs(dx) > 0.5f || abs(dy) > 0.5f) {
                                                        if (trackpadAimStabilized || trackpadDragging) {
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
                                                        if (trackpadDragging) {
                                                            dragMovedAfterStart = hypot(
                                                                ((trackpadCursorNx - dragStartNx) * w).toDouble(),
                                                                ((trackpadCursorNy - dragStartNy) * h).toDouble()
                                                            ).toFloat()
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
                                        MotionEvent.ACTION_POINTER_UP -> {
                                            twoFingerPrevSpan = 0f
                                            if (twoFingerMode == TwoFingerGestureMode.PINCH_ZOOM && lockedZoom <= 1.04f) {
                                                lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                                v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f
                                            }
                                        }
                                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                            cancelLongPressTimer(v)
                                            val wasWordHold = wordLongPressActive
                                            val wasLpDrag = hadLongPressDrag
                                            wordLongPressActive = false
                                            hadLongPressDrag = false
                                            duoDragSelectActive = false
                                            if (lockedZoom in 1.0001f..1.04f) {
                                                lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                                v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f
                                            }
                                            if (ev.actionMasked != MotionEvent.ACTION_CANCEL && maxPointers >= 3 && !multiSwipeFired && (System.currentTimeMillis() - downTs) < 380L) {
                                                val act = WindowsTouchpadEngine.resolveMultiFingerTap(maxPointers.coerceIn(3, 4), latestTouchpadSettings)
                                                if (act != TouchpadGestureAction.None) {
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                                    latestExecuteDuoGesture(act)
                                                }
                                                return@setOnTouchListener true
                                            }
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
                                                        val draggedFar = RdpSelectionGestureHelper.shouldShowSelectionBarAfterDrag(dragMovedAfterStart, screenDensity)
                                                        val textCtx = latestRemoteCursorIBeam || latestHostImeOpen || latestRemoteImeActive
                                                        if (wasWordHold && !draggedFar) {
                                                            duoSelectionOverlay = RdpSelectionGestureHelper.buildNormalizedWordSelection(
                                                                centerNx = dragStartNx,
                                                                centerNy = dragStartNy,
                                                                drawWidthPx = w,
                                                                density = screenDensity
                                                            )
                                                        } else if (wasWordHold || (draggedFar && (wasLpDrag || textCtx))) {
                                                            duoSelectionOverlay = RdpSelectionGestureHelper.normalizeNormalizedSelectionOrder(
                                                                DuoNormalizedTextSelection(
                                                                    startNx = dragStartNx,
                                                                    startNy = dragStartNy,
                                                                    endNx = nx,
                                                                    endNy = ny,
                                                                    isSingleWordOrigin = false,
                                                                    showHandles = true
                                                                ),
                                                                drawHeightPx = h,
                                                                density = screenDensity
                                                            )
                                                        }
                                                    }
                                                    longPressArmed -> {
                                                        // Stationary hold & release on non-text area -> Context Menu (Right Click)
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
                                                            if (latestRemoteCursorIBeam || latestHostImeOpen || latestRemoteImeActive) {
                                                                duoSelectionOverlay = RdpSelectionGestureHelper.buildNormalizedWordSelection(
                                                                    centerNx = nx,
                                                                    centerNy = ny,
                                                                    drawWidthPx = w,
                                                                    density = screenDensity
                                                                )
                                                            }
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
                                                val draggedFar = RdpSelectionGestureHelper.shouldShowSelectionBarAfterDrag(dragMovedAfterStart, screenDensity)
                                                val textCtx = latestRemoteCursorIBeam || latestHostImeOpen || latestRemoteImeActive
                                                if (wasWordHold && !draggedFar) {
                                                    duoSelectionOverlay = RdpSelectionGestureHelper.buildNormalizedWordSelection(
                                                        centerNx = dragStartNx,
                                                        centerNy = dragStartNy,
                                                        drawWidthPx = w,
                                                        density = screenDensity
                                                    )
                                                } else if (wasWordHold || (draggedFar && (wasLpDrag || textCtx))) {
                                                    duoSelectionOverlay = RdpSelectionGestureHelper.normalizeNormalizedSelectionOrder(
                                                        DuoNormalizedTextSelection(
                                                            startNx = dragStartNx,
                                                            startNy = dragStartNy,
                                                            endNx = trackpadCursorNx,
                                                            endNy = trackpadCursorNy,
                                                            isSingleWordOrigin = false,
                                                            showHandles = true
                                                        ),
                                                        drawHeightPx = h,
                                                        density = screenDensity
                                                    )
                                                }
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
                                                        if (latestRemoteCursorIBeam || latestHostImeOpen || latestRemoteImeActive) {
                                                            duoSelectionOverlay = RdpSelectionGestureHelper.buildNormalizedWordSelection(
                                                                centerNx = trackpadCursorNx,
                                                                centerNy = trackpadCursorNy,
                                                                drawWidthPx = w,
                                                                density = screenDensity
                                                            )
                                                        }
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
                AndroidHostKvmStage(
                    client = client,
                    hostClients = hostClients,
                    activeKvmPeerId = activeKvmPeerId,
                    hostKvmCursor = hostKvmCursor
                )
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
                    DuoUnifiedControlToolbar(
                        isPortraitHud = isPortraitHud,
                        protocolLabel = "DUO",
                        canSwitchToRdp = state.remoteOs.equals("windows", ignoreCase = true),
                        telemetryText = "${state.streamFps}fps · ${state.rttMs}ms",
                        viewOnlyLocked = viewOnlyLocked,
                        rotatedActive = viewerOrientationOverride != 0,
                        activeResPresetId = resMode,
                        recommendedResPresetId = recommendedResPresetId,
                        activeInputMode = inputMode,
                        keyboardOpen = hostImeOpen,
                        primaryFocusRequester = hudPrimaryFocus,
                        toggleDot = toggleDot,
                        onSwitchProtocol = { proto -> client.switchControlProtocol(proto) },
                        onToggleLock = { viewOnlyLocked = !viewOnlyLocked },
                        onToggleRotate = { toggleViewerOrientation() },
                        onSelectResolution = { opt -> applyScreenQualityPreset(opt) },
                        onCycleInputMode = { cycleInputMode() },
                        onToggleKeyboard = {
                            if (state.remoteOs == "windows") {
                                hostImeOpen = !hostImeOpen
                                if (hostImeOpen) {
                                    client.queryRemoteImeState()
                                    if (isPortraitStage && touchpadSettings.portraitAutoZoomInput) {
                                        lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                        portraitAutoZoomActive = true
                                    }
                                } else {
                                    portraitAutoZoomActive = false
                                }
                            } else if (hostImeOpen) {
                                imeBridge?.hideSoftKeyboard()
                            } else {
                                imeBridge?.openSoftKeyboard(preserveMirroredBuffer = false)
                            }
                        },
                        onMinimizeOrExit = { onToggleFullscreen() },
                        showInputAssistToggle = state.remoteOs == "windows",
                        inputAssistEnabled = inputAssistEnabled,
                        onToggleInputAssist = { client.prefsStore.setInputAssistEnabled(!inputAssistEnabled) },
                        modifier = Modifier.align(if (isPortraitHud) Alignment.TopCenter else Alignment.TopEnd)
                    )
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

            // Native Android Host IME Bridge — ONLY used when controlling an Android device!
            // (When controlling Windows, DUO's built-in Windows Virtual Keyboard is used instead.)
            if (state.streamActive && state.streamDirection == "win_to_android" && state.remoteOs == "android") {
                AndroidView(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .size(2.dp)
                        .alpha(0.01f),
                    factory = { ctx ->
                        RemoteHostImeBridge(ctx).apply {
                            mirroredMode = false
                            onTextDelta = { deleteBefore, text ->
                                client.sendTextDeltaToRemote(deleteBefore, text)
                            }
                            onSpecialKey = { key ->
                                if (key == "ClearAll") {
                                    client.sendSelectAllToRemote()
                                    client.sendKeyToWindows("Backspace")
                                } else {
                                    client.sendKeyToWindows(key)
                                }
                            }
                            onKeyboardVisibilityHint = { visible ->
                                hostImeOpen = visible
                            }
                            imeBridge = this
                        }
                    },
                    update = { view ->
                        view.mirroredMode = false
                        imeBridge = view
                    }
                )
            }

            // Compact 1-tap Reset Zoom pill & 3/4-finger gesture feedback in DUO Windows mode
            if (state.remoteOs == "windows" && state.streamActive && state.streamDirection == "win_to_android") {
                if (effectiveDuoZoom > 1.05f) {
                    RdpZoomResetBadge(
                        zoomScale = effectiveDuoZoom,
                        isAutoPortrait = useDuoPortraitAutoZoom && lockedZoom <= 1.001f,
                        onReset = {
                            lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                            portraitAutoZoomActive = false
                        },
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 12.dp, start = 12.dp)
                    )
                }
                if (duoDragSelectActive && !viewOnlyLocked) {
                    RdpDragSelectionIndicatorPill(
                        label = duoDragSelectHint,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                    )
                } else if (duoGestureToastText.isNotBlank()) {
                    RdpDragSelectionIndicatorPill(
                        label = duoGestureToastText,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 12.dp)
                    )
                }
                duoSelectionOverlay?.takeIf { !viewOnlyLocked }?.let { sel ->
                    DuoWindowsSelectionOverlay(
                        selection = sel,
                        stageW = stageW,
                        stageH = stageH,
                        drawW = contentW * effectiveDuoZoom,
                        drawH = contentH * effectiveDuoZoom,
                        panX = effectiveDuoPanX,
                        panY = effectiveDuoPanY,
                        stageLiftPx = animatedStageLiftPx,
                        hostImeOpen = hostImeOpen,
                        onUpdateSelection = { duoSelectionOverlay = it },
                        onDragHintChanged = { act, hint ->
                            duoDragSelectActive = act
                            if (hint.isNotBlank()) duoDragSelectHint = hint
                        },
                        onBeginShiftDrag = { x, y -> client.beginShiftSelectionDragWindows(x, y) },
                        onEndShiftDrag = { x, y -> client.endShiftSelectionDragWindows(x, y) },
                        onMouseButton = { btn, act, x, y -> client.sendMouseButton(btn, act, x, y) },
                        onMouseMove = { x, y -> client.sendMouseMoveAbsolute(x, y) },
                        onCopy = { client.sendCopyToRemote() },
                        onCut = { client.sendCutToRemote() },
                        onPaste = { client.sendPasteToRemote() },
                        onSelectAll = { client.sendSelectAllToRemote() },
                        modifier = Modifier.align(Alignment.TopStart)
                    )
                }
            }

            // Built-in Windows Virtual Keyboard (used whenever controlled target is Windows!)
            androidx.compose.animation.AnimatedVisibility(
                visible = hostImeOpen && state.streamActive && state.streamDirection == "win_to_android" &&
                    state.remoteOs == "windows" && !viewOnlyLocked,
                enter = slideInVertically(animationSpec = tween(170)) { it } + fadeIn(tween(130)),
                exit = slideOutVertically(animationSpec = tween(150)) { it } + fadeOut(tween(110)),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                DuoWindowsVirtualKeyboard(
                    onSendCombo = { code, key, _, c, a, s, m ->
                        duoSelectionOverlay = null
                        client.sendRawKeyToWindows("press", code, key, ctrl = c, alt = a, shift = s, meta = m)
                    },
                    onSendText = { txt ->
                        duoSelectionOverlay = null
                        client.sendTextToWindows(txt)
                    },
                    onEnterSubmitted = {
                        portraitAutoZoomActive = false
                    },
                    onSelectAll = { duoSelectionOverlay = null; client.sendSelectAllToRemote() },
                    onCopy = { duoSelectionOverlay = null; client.sendCopyToRemote() },
                    onCut = { duoSelectionOverlay = null; client.sendCutToRemote() },
                    onPaste = { duoSelectionOverlay = null; client.sendPasteToRemote() },
                    onUndo = { client.sendUndoToRemote() },
                    onRedo = { client.sendRawKeyToWindows("press", "KeyY", "y", ctrl = true) },
                    onClose = { hostImeOpen = false },
                    onHeightChangedPx = { h -> if (h > 0) winKbHeightPx = h.toFloat() }
                )
            }

            // Compact edit toolbar above Android Host's default keyboard when controlling an Android device!
            if (hostImeOpen && state.streamActive && state.streamDirection == "win_to_android" &&
                state.remoteOs == "android" && !viewOnlyLocked
            ) {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .imePadding()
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
                    val inputChipLabel = DUO_UNIFIED_INPUT_MODES.firstOrNull { it.first == inputMode }?.second ?: "Chuột"
                    QuickChip(
                        label = "Input: $inputChipLabel",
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
                            hostImeOpen = !hostImeOpen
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
private fun AndroidHostKvmStage(
    client: DuoClient,
    hostClients: List<AndroidHostClient>,
    activeKvmPeerId: String?,
    hostKvmCursor: Pair<Float, Float>
) {
    val kvmClients = hostClients.filter { it.mode == "kvm" }
    val focusedClient = kvmClients.firstOrNull { it.peerId == activeKvmPeerId } ?: kvmClients.firstOrNull() ?: return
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
