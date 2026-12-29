package com.duo.remote.ui

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.Phonelink
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.duo.remote.core.DuoLogger
import com.duo.remote.network.DuoEmbeddedRdpSession
import com.freerdp.freerdpcore.services.LibFreeRDP
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full-screen External Monitor Presentation (USB-C DP Alt Mode / HDMI / Wireless Cast).
 * Projects crisp 60fps Windows RDP desktop onto the external monitor while the Android phone
 * screen simultaneously works as a dedicated Windows 11 Precision Touchpad + Virtual Keyboard!
 */
internal class DuoExternalRdpPresentation(
    outerContext: Context,
    display: Display,
    private val session: DuoEmbeddedRdpSession
) : Presentation(outerContext, display) {

    private var canvasView: EmbeddedRdpCanvasView? = null
    private val frameListener: () -> Unit = {
        canvasView?.requestVSyncRender()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val view = EmbeddedRdpCanvasView(context, session).apply {
            showFallbackCursor = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        canvasView = view
        root.addView(view)
        setContentView(root)
    }

    override fun onStart() {
        super.onStart()
        session.addFrameListener(frameListener)
        canvasView?.requestVSyncRender()
    }

    override fun onStop() {
        session.removeFrameListener(frameListener)
        super.onStop()
    }
}

@Composable
internal fun rememberExternalPresentationDisplay(context: Context): Display? {
    fun findExternal(): Display? {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return null
        val pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.isValid && it.state != Display.STATE_OFF }
        if (pres != null) return pres
        return dm.displays
            .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.isValid && it.state != Display.STATE_OFF }
    }

    var extDisplay by remember(context) { mutableStateOf(findExternal()) }

    DisposableEffect(context) {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { extDisplay = findExternal() }
            override fun onDisplayRemoved(displayId: Int) { extDisplay = findExternal() }
            override fun onDisplayChanged(displayId: Int) { extDisplay = findExternal() }
        }
        dm?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            runCatching { dm?.unregisterDisplayListener(listener) }
        }
    }
    return extDisplay
}

@Composable
internal fun rememberConnectedPeripherals(context: Context): ConnectedPeripheralsInfo {
    var info by remember(context) { mutableStateOf(WindowsTouchpadEngine.inspectConnectedPeripherals(context)) }
    DisposableEffect(context) {
        val im = context.getSystemService(Context.INPUT_SERVICE) as? InputManager
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { info = WindowsTouchpadEngine.inspectConnectedPeripherals(context) }
            override fun onInputDeviceRemoved(deviceId: Int) { info = WindowsTouchpadEngine.inspectConnectedPeripherals(context) }
            override fun onInputDeviceChanged(deviceId: Int) { info = WindowsTouchpadEngine.inspectConnectedPeripherals(context) }
        }
        im?.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            runCatching { im?.unregisterInputDeviceListener(listener) }
        }
    }
    return info
}

/**
 * Dedicated full-screen Windows 11 Precision Touchpad UI displayed on the Android phone whenever
 * the Windows desktop is projected onto an external monitor (HDMI / Type-C / Wireless Cast).
 * Supports ALL 1/2/3/4-finger Windows Touchpad gestures + lower-right-corner right-click +
 * physical USB/Bluetooth/2.4GHz mouse Pointer Capture (unlimited relative movement across big screen!).
 */
@Composable
internal fun DuoExternalMonitorTouchpadSurface(
    session: DuoEmbeddedRdpSession,
    externalDisplayName: String,
    externalWidth: Int,
    externalHeight: Int,
    settings: WindowsTouchpadSettings,
    peripherals: ConnectedPeripheralsInfo,
    keyboardOpen: Boolean,
    gestureFeedback: String,
    onGestureAction: (TouchpadGestureAction) -> Unit,
    onToggleKeyboard: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchBackToPhoneScreen: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latestSettings by rememberUpdatedState(settings)
    val latestPeripherals by rememberUpdatedState(peripherals)
    val latestOnGesture by rememberUpdatedState(onGestureAction)
    var pointerCaptured by remember { mutableStateOf(false) }
    var touchpadViewRef by remember { mutableStateOf<View?>(null) }

    LaunchedEffect(peripherals.hasExternalMouse, touchpadViewRef) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && peripherals.hasExternalMouse && !keyboardOpen) {
            runCatching {
                touchpadViewRef?.let { v ->
                    v.requestFocus()
                    v.requestPointerCapture()
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0E0E12))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Compact header strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF17171E))
                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(14.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Outlined.DesktopWindows, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                Column {
                    Text(
                        text = "$externalDisplayName · ${externalWidth}×${externalHeight}",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (peripherals.summaryLabel.isNotBlank()) {
                            "Ngoại vi: ${peripherals.summaryLabel}${if (pointerCaptured) " · Đã khóa chuột" else ""}"
                        } else {
                            "Điện thoại đang làm Touchpad Windows 11"
                        },
                        fontSize = 10.sp,
                        color = if (peripherals.summaryLabel.isNotBlank()) DuoColors.Accent else Color(0xFF9F9FA8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && peripherals.hasExternalMouse) {
                    TouchpadHeaderBtn(
                        active = pointerCaptured,
                        contentDescription = "Khóa chuột cứng cho màn hình ngoài",
                        onClick = {
                            touchpadViewRef?.let { v ->
                                runCatching {
                                    if (pointerCaptured) v.releasePointerCapture()
                                    else {
                                        v.requestFocus()
                                        v.requestPointerCapture()
                                    }
                                }
                            }
                        }
                    ) {
                        Icon(
                            Icons.Outlined.Mouse,
                            contentDescription = null,
                            tint = if (pointerCaptured) DuoColors.OnAccent else Color.White,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                TouchpadHeaderBtn(
                    active = keyboardOpen,
                    contentDescription = "Bật/tắt bàn phím Windows",
                    onClick = onToggleKeyboard
                ) {
                    Icon(
                        Icons.Outlined.Keyboard,
                        contentDescription = null,
                        tint = if (keyboardOpen) DuoColors.OnAccent else Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                }
                TouchpadHeaderBtn(
                    active = false,
                    contentDescription = "Cài đặt Bàn phím & Touchpad",
                    onClick = onOpenSettings
                ) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                }
                TouchpadHeaderBtn(
                    active = false,
                    contentDescription = "Hiển thị lại màn hình Windows trên điện thoại",
                    onClick = onSwitchBackToPhoneScreen
                ) {
                    Icon(Icons.Outlined.Phonelink, contentDescription = null, tint = Color.White, modifier = Modifier.size(15.dp))
                }
                TouchpadHeaderBtn(
                    active = false,
                    contentDescription = "Thoát RDP",
                    onClick = onExit
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = null, tint = Color(0xFFFF7B72), modifier = Modifier.size(15.dp))
                }
            }
        }

        // Precision Touchpad Deck
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF15151B))
                .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(20.dp))
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    View(ctx).apply {
                        isFocusable = true
                        isFocusableInTouchMode = true
                        touchpadViewRef = this
                        val density = ctx.resources.displayMetrics.density

                        var downX = 0f
                        var downY = 0f
                        var prevX = 0f
                        var prevY = 0f
                        var downTs = 0L
                        var lastTapTs = 0L
                        var movedDist = 0f
                        var peakPointers = 1
                        var dragging = false
                        var twoFingerMode = TwoFingerGestureMode.UNDECIDED
                        var tfStartSpan = 0f
                        var tfPrevSpan = 0f
                        var tfStartCx = 0f
                        var tfStartCy = 0f
                        var tfPrevCx = 0f
                        var tfPrevCy = 0f
                        var mfStartCx = 0f
                        var mfStartCy = 0f
                        var mfSwipeFired = false
                        var pinchAccum = 0f
                        var activePhysMouseBtn = 0

                        fun handlePhysicalMouse(ev: MotionEvent, relative: Boolean): Boolean {
                            val st = session.state.value
                            val rw = st.width.coerceAtLeast(1)
                            val rh = st.height.coerceAtLeast(1)
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                                    if (relative) {
                                        val spd = latestSettings.cursorSpeed.coerceIn(0.5f, 3.0f)
                                        session.sendMouseMoveRelative(ev.x * spd * 1.15f, ev.y * spd * 1.15f)
                                    } else {
                                        val rx = ((ev.x / width.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) * (rw - 1)).roundToInt()
                                        val ry = ((ev.y / height.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f) * (rh - 1)).roundToInt()
                                        session.sendMouseMove(rx, ry)
                                    }
                                    return true
                                }
                                MotionEvent.ACTION_SCROLL -> {
                                    val vs = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                    val hs = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
                                    session.sendMouseWheelAtCurrentCursor((vs * 120f).roundToInt(), (hs * 120f).roundToInt())
                                    return true
                                }
                                MotionEvent.ACTION_BUTTON_PRESS -> {
                                    when (ev.actionButton) {
                                        MotionEvent.BUTTON_SECONDARY -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_RBUTTON, true)
                                        MotionEvent.BUTTON_TERTIARY -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_MBUTTON, true)
                                        MotionEvent.BUTTON_BACK -> session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_LEFT, alt = true)
                                        MotionEvent.BUTTON_FORWARD -> session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_RIGHT, alt = true)
                                        else -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_LBUTTON, true)
                                    }
                                    return true
                                }
                                MotionEvent.ACTION_BUTTON_RELEASE -> {
                                    when (ev.actionButton) {
                                        MotionEvent.BUTTON_SECONDARY -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_RBUTTON, false)
                                        MotionEvent.BUTTON_TERTIARY -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_MBUTTON, false)
                                        MotionEvent.BUTTON_BACK, MotionEvent.BUTTON_FORWARD -> Unit
                                        else -> session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_LBUTTON, false)
                                    }
                                    return true
                                }
                                MotionEvent.ACTION_DOWN -> {
                                    activePhysMouseBtn = when {
                                        (ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> LibFreeRDP.PTRFLAGS_RBUTTON
                                        (ev.buttonState and MotionEvent.BUTTON_TERTIARY) != 0 -> LibFreeRDP.PTRFLAGS_MBUTTON
                                        else -> LibFreeRDP.PTRFLAGS_LBUTTON
                                    }
                                    session.sendMouseButtonAtCurrentCursor(activePhysMouseBtn, true)
                                    return true
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    if (activePhysMouseBtn != 0) {
                                        session.sendMouseButtonAtCurrentCursor(activePhysMouseBtn, false)
                                        activePhysMouseBtn = 0
                                    }
                                    return true
                                }
                            }
                            return false
                        }

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            setOnCapturedPointerListener { _, ev ->
                                pointerCaptured = hasPointerCapture()
                                handlePhysicalMouse(ev, relative = true)
                            }
                        }

                        setOnGenericMotionListener { _, ev ->
                            if (WindowsTouchpadEngine.isPhysicalMouseEvent(ev)) {
                                handlePhysicalMouse(ev, relative = false)
                            } else false
                        }

                        setOnTouchListener { v, ev ->
                            if (WindowsTouchpadEngine.isPhysicalMouseEvent(ev)) {
                                return@setOnTouchListener handlePhysicalMouse(ev, relative = false)
                            }
                            val cfg = latestSettings
                            if (!WindowsTouchpadEngine.isTouchpadActive(cfg, latestPeripherals.hasExternalMouse)) {
                                return@setOnTouchListener true
                            }
                            val st = session.state.value
                            val rw = st.width.coerceAtLeast(1)
                            val rh = st.height.coerceAtLeast(1)

                            if (ev.pointerCount > peakPointers) peakPointers = ev.pointerCount

                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = ev.x; downY = ev.y
                                    prevX = ev.x; prevY = ev.y
                                    val now = System.currentTimeMillis()
                                    downTs = now
                                    movedDist = 0f
                                    peakPointers = 1
                                    twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                    mfSwipeFired = false
                                    pinchAccum = 0f
                                    dragging = cfg.tapTwiceDragSelect && RdpSelectionGestureHelper.isTapAndDragWindow(now - lastTapTs)
                                    if (dragging) {
                                        session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_LBUTTON, true)
                                    }
                                }
                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    if (dragging) {
                                        session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_LBUTTON, false)
                                        dragging = false
                                    }
                                    if (ev.pointerCount == 2) {
                                        tfStartSpan = hypot((ev.getX(0) - ev.getX(1)).toDouble(), (ev.getY(0) - ev.getY(1)).toDouble()).toFloat().coerceAtLeast(1f)
                                        tfPrevSpan = tfStartSpan
                                        tfStartCx = (ev.getX(0) + ev.getX(1)) / 2f
                                        tfStartCy = (ev.getY(0) + ev.getY(1)) / 2f
                                        tfPrevCx = tfStartCx; tfPrevCy = tfStartCy
                                        twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                    } else if (ev.pointerCount >= 3) {
                                        var sx = 0f; var sy = 0f
                                        for (i in 0 until ev.pointerCount) { sx += ev.getX(i); sy += ev.getY(i) }
                                        mfStartCx = sx / ev.pointerCount
                                        mfStartCy = sy / ev.pointerCount
                                        mfSwipeFired = false
                                    }
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (ev.pointerCount >= 3) {
                                        if (!mfSwipeFired) {
                                            var sx = 0f; var sy = 0f
                                            for (i in 0 until ev.pointerCount) { sx += ev.getX(i); sy += ev.getY(i) }
                                            val dir = WindowsTouchpadEngine.classifySwipeDirection(
                                                dx = (sx / ev.pointerCount) - mfStartCx,
                                                dy = (sy / ev.pointerCount) - mfStartCy,
                                                density = density,
                                                sensitivity = cfg.sensitivity
                                            )
                                            if (dir != null) {
                                                mfSwipeFired = true
                                                val act = WindowsTouchpadEngine.resolveMultiFingerSwipe(ev.pointerCount.coerceIn(3, 4), dir, cfg)
                                                if (act != TouchpadGestureAction.None) {
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                    latestOnGesture(act)
                                                }
                                            }
                                        }
                                    } else if (ev.pointerCount == 2 && peakPointers == 2) {
                                        val span = hypot((ev.getX(0) - ev.getX(1)).toDouble(), (ev.getY(0) - ev.getY(1)).toDouble()).toFloat().coerceAtLeast(1f)
                                        val cx = (ev.getX(0) + ev.getX(1)) / 2f
                                        val cy = (ev.getY(0) + ev.getY(1)) / 2f
                                        if (twoFingerMode == TwoFingerGestureMode.UNDECIDED) {
                                            twoFingerMode = WindowsTouchpadEngine.classifyTwoFingerGesture(
                                                spanDeltaPx = span - tfStartSpan,
                                                centroidMovePx = hypot((cx - tfStartCx).toDouble(), (cy - tfStartCy).toDouble()).toFloat(),
                                                pinchEnabled = cfg.pinchToZoom,
                                                scrollEnabled = cfg.twoFingerScroll,
                                                density = density,
                                                sensitivity = cfg.sensitivity
                                            )
                                        }
                                        when (twoFingerMode) {
                                            TwoFingerGestureMode.PINCH_ZOOM -> {
                                                pinchAccum += (span - tfPrevSpan)
                                                val stepPx = 18f * density
                                                if (abs(pinchAccum) >= stepPx) {
                                                    val wheel = if (pinchAccum > 0f) 120 else -120
                                                    pinchAccum = 0f
                                                    val curX = session.cursorRemoteX.coerceIn(0, rw - 1)
                                                    val curY = session.cursorRemoteY.coerceIn(0, rh - 1)
                                                    session.sendCtrlWheelZoom(curX, curY, wheel)
                                                }
                                            }
                                            TwoFingerGestureMode.PARALLEL_SCROLL -> {
                                                val vUnits = WindowsTouchpadEngine.computeWheelDeltaUnits(cy - tfPrevCy, cfg.scrollDirection, cfg.sensitivity)
                                                val hUnits = WindowsTouchpadEngine.computeWheelDeltaUnits(cx - tfPrevCx, cfg.scrollDirection, cfg.sensitivity)
                                                if (abs(vUnits) >= abs(hUnits)) {
                                                    if (vUnits != 0) session.sendMouseWheelAtCurrentCursor(vUnits, 0)
                                                } else if (hUnits != 0) {
                                                    session.sendMouseWheelAtCurrentCursor(0, -hUnits)
                                                }
                                            }
                                            TwoFingerGestureMode.UNDECIDED -> Unit
                                        }
                                        tfPrevSpan = span; tfPrevCx = cx; tfPrevCy = cy
                                    } else if (peakPointers == 1) {
                                        val dx = ev.x - prevX
                                        val dy = ev.y - prevY
                                        movedDist += hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                        val (rdx, rdy) = WindowsTouchpadEngine.computeRelativeCursorDelta(
                                            dxPx = dx,
                                            dyPx = dy,
                                            cursorSpeed = cfg.cursorSpeed,
                                            density = density,
                                            remoteW = rw,
                                            remoteH = rh
                                        )
                                        if (abs(rdx) >= 0.4f || abs(rdy) >= 0.4f) {
                                            session.sendMouseMoveRelative(rdx, rdy)
                                        }
                                        prevX = ev.x; prevY = ev.y
                                    }
                                }
                                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                    val isCancel = ev.actionMasked == MotionEvent.ACTION_CANCEL
                                    val elapsed = System.currentTimeMillis() - downTs
                                    if (dragging) {
                                        session.sendMouseButtonAtCurrentCursor(LibFreeRDP.PTRFLAGS_LBUTTON, false)
                                        dragging = false
                                        lastTapTs = 0L
                                    } else if (!isCancel) {
                                        when {
                                            peakPointers >= 3 && !mfSwipeFired && elapsed < 380L -> {
                                                val act = WindowsTouchpadEngine.resolveMultiFingerTap(peakPointers.coerceIn(3, 4), cfg)
                                                if (act != TouchpadGestureAction.None) {
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                                    latestOnGesture(act)
                                                }
                                            }
                                            peakPointers == 2 && twoFingerMode == TwoFingerGestureMode.UNDECIDED && elapsed < 360L && cfg.tapTwoFingerRightClick -> {
                                                runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                                session.sendMouseClickAtCurrentCursor(rightButton = true)
                                            }
                                            peakPointers == 1 && movedDist < (14f * density) && elapsed < 320L -> {
                                                if (cfg.lowerRightCornerRightClick &&
                                                    WindowsTouchpadEngine.isInLowerRightCorner(downX, downY, v.width.toFloat(), v.height.toFloat())
                                                ) {
                                                    runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                                    session.sendMouseClickAtCurrentCursor(rightButton = true)
                                                } else if (cfg.tapSingleClick) {
                                                    session.sendMouseClickAtCurrentCursor(rightButton = false)
                                                    lastTapTs = System.currentTimeMillis()
                                                }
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

            // Subtle centered touchpad guide watermark
            Column(
                modifier = Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.TouchApp,
                    contentDescription = null,
                    tint = Color(0x28FFFFFF),
                    modifier = Modifier.size(34.dp)
                )
                Text(
                    text = if (gestureFeedback.isNotBlank()) gestureFeedback else "Windows Precision Touchpad",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (gestureFeedback.isNotBlank()) DuoColors.Accent else Color(0x40FFFFFF)
                )
                Text(
                    text = "1 ngón di chuột · 2 ngón cuộn / chụm zoom · 3–4 ngón đa nhiệm",
                    fontSize = 10.sp,
                    color = Color(0x2FFFFFFF)
                )
            }
        }

        // Physical-style Left / Right click bar at bottom (just like a Windows Precision Touchpad)
        if (!keyboardOpen) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF191920))
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                        .duoInteractive(RoundedCornerShape(14.dp)) {
                            session.sendMouseClickAtCurrentCursor(rightButton = false)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("Chuột trái", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = Color(0xFF9C9CA6))
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF191920))
                        .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
                        .duoInteractive(RoundedCornerShape(14.dp)) {
                            session.sendMouseClickAtCurrentCursor(rightButton = true)
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("Chuột phải", fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = Color(0xFF9C9CA6))
                }
            }
        }
    }
}

@Composable
private fun TouchpadHeaderBtn(
    active: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(if (active) DuoColors.Accent else Color(0xFF25252E))
            .border(1.dp, if (active) DuoColors.Accent else Color(0x24FFFFFF), CircleShape)
            .duoInteractive(CircleShape) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}
