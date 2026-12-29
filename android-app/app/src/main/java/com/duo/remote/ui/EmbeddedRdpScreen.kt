package com.duo.remote.ui

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent as AndroidKeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import java.util.concurrent.atomic.AtomicBoolean
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.duo.remote.network.DuoEmbeddedRdpSession
import com.freerdp.freerdpcore.services.LibFreeRDP
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * High-FPS VSync-coalesced hardware SurfaceView that blits FreeRDP's ARGB_8888 Bitmap onto a
 * dedicated Surface layer completely decoupled from Jetpack Compose's UI tree!
 * Eliminates 30x/frame postInvalidate() spam, software DITHER overhead, and UI thread stalls.
 */
internal class EmbeddedRdpCanvasView(
    context: Context,
    private val session: DuoEmbeddedRdpSession
) : SurfaceView(context), SurfaceHolder.Callback {

    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        style = Paint.Style.FILL
    }
    private val cursorStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.6f
        strokeJoin = Paint.Join.ROUND
    }
    private val cursorPath = Path()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val cursorDstRect = RectF()
    private val vsyncScheduled = AtomicBoolean(false)
    @Volatile private var surfaceReady = false

    var zoomScale: Float = 1f
    var panX: Float = 0f
    var panY: Float = 0f
    @Volatile var showFallbackCursor: Boolean = false

    init {
        holder.addCallback(this)
    }

    private val frameCallback = Choreographer.FrameCallback {
        vsyncScheduled.set(false)
        renderNow()
    }

    fun requestVSyncRender() {
        if (!surfaceReady) return
        if (vsyncScheduled.compareAndSet(false, true)) {
            post {
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        }
    }

    fun renderNow() {
        if (!surfaceReady) return
        val h = holder
        if (!h.surface.isValid) return
        session.frameDirty.set(false)
        val canvas: Canvas? = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) h.lockHardwareCanvas() else h.lockCanvas()
        } catch (_: Throwable) {
            null
        }
        if (canvas == null) return
        try {
            canvas.drawColor(android.graphics.Color.BLACK)
            var frameW = 0
            var frameH = 0
            synchronized(session.bitmapLock) {
                val bmp = session.surfaceBitmap
                if (bmp != null && !bmp.isRecycled && bmp.width > 0 && bmp.height > 0) {
                    frameW = bmp.width
                    frameH = bmp.height
                    srcRect.set(0, 0, frameW, frameH)
                    computeDisplayRect(frameW, frameH, canvas.width, canvas.height)
                    canvas.drawBitmap(bmp, srcRect, dstRect, bmpPaint)
                }
            }
            if (frameW > 0 && frameH > 0) {
                drawRemotePointer(canvas, frameW, frameH)
            }
            session.markFrameDrawn()
        } finally {
            runCatching { h.unlockCanvasAndPost(canvas) }
        }
    }

    private fun drawRemotePointer(canvas: Canvas, frameW: Int, frameH: Int) {
        val rx = session.cursorRemoteX
        val ry = session.cursorRemoteY
        if (rx < 0 || ry < 0) return
        if (session.pointerHidden && !showFallbackCursor) return
        val scaleX = dstRect.width() / frameW.toFloat()
        val scaleY = dstRect.height() / frameH.toFloat()
        val sx = dstRect.left + rx * scaleX
        val sy = dstRect.top + ry * scaleY

        synchronized(session.pointerLock) {
            val pBmp = session.pointerBitmap
            if (pBmp != null && !pBmp.isRecycled && pBmp.width > 0 && pBmp.height > 0) {
                val pScale = maxOf(scaleX, resources.displayMetrics.density * 0.55f)
                val left = sx - session.pointerHotX * pScale
                val top = sy - session.pointerHotY * pScale
                cursorDstRect.set(left, top, left + pBmp.width * pScale, top + pBmp.height * pScale)
                canvas.drawBitmap(pBmp, null, cursorDstRect, bmpPaint)
                return
            }
        }
        if (!showFallbackCursor) return
        val sz = 19f * resources.displayMetrics.density
        cursorPath.reset()
        cursorPath.moveTo(sx, sy)
        cursorPath.lineTo(sx, sy + sz)
        cursorPath.lineTo(sx + sz * 0.28f, sy + sz * 0.74f)
        cursorPath.lineTo(sx + sz * 0.48f, sy + sz * 1.06f)
        cursorPath.lineTo(sx + sz * 0.62f, sy + sz * 0.99f)
        cursorPath.lineTo(sx + sz * 0.42f, sy + sz * 0.68f)
        cursorPath.lineTo(sx + sz * 0.72f, sy + sz * 0.68f)
        cursorPath.close()
        canvas.drawPath(cursorPath, cursorFillPaint)
        canvas.drawPath(cursorPath, cursorStrokePaint)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        renderNow()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
        renderNow()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        vsyncScheduled.set(false)
        runCatching { Choreographer.getInstance().removeFrameCallback(frameCallback) }
    }

    fun mapViewToRemote(vx: Float, vy: Float): Pair<Int, Int>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val rect = computeDisplayRect(bmp.width, bmp.height, width, height)
        if (rect.width() <= 1f || rect.height() <= 1f) return null
        val nx = ((vx - rect.left) / rect.width()).coerceIn(0f, 1f)
        val ny = ((vy - rect.top) / rect.height()).coerceIn(0f, 1f)
        return (nx * (bmp.width - 1)).roundToInt() to (ny * (bmp.height - 1)).roundToInt()
    }

    /**
     * Trackpad mode mapper: places the Windows cursor diagonally UP-LEFT of the touched finger
     * so the fingertip never obscures the cursor tip, while smoothly reaching 100% of edges.
     */
    fun mapTrackpadFingerToRemote(vx: Float, vy: Float): Triple<Int, Int, Pair<Float, Float>>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val rect = computeDisplayRect(bmp.width, bmp.height, width, height)
        if (rect.width() <= 1f || rect.height() <= 1f) return null
        val mapped = WindowsTrackpadMapper.mapFingerToCursor(
            fingerX = vx,
            fingerY = vy,
            rectLeft = rect.left,
            rectTop = rect.top,
            rectWidth = rect.width(),
            rectHeight = rect.height(),
            density = resources.displayMetrics.density
        )
        val rx = (mapped.nx * (bmp.width - 1)).roundToInt().coerceIn(0, bmp.width - 1)
        val ry = (mapped.ny * (bmp.height - 1)).roundToInt().coerceIn(0, bmp.height - 1)
        return Triple(rx, ry, mapped.viewX to mapped.viewY)
    }

    fun getRemoteScale(): Pair<Float, Float>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val rect = computeDisplayRect(bmp.width, bmp.height, width, height)
        if (rect.width() <= 1f || rect.height() <= 1f) return null
        return (bmp.width / rect.width()) to (bmp.height / rect.height())
    }

    fun getRemoteSize(): Pair<Int, Int>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        return bmp.width to bmp.height
    }

    fun getBaseDrawSize(): Pair<Float, Float>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) return null
        val vw = width.coerceAtLeast(1).toFloat()
        val vh = height.coerceAtLeast(1).toFloat()
        val baseScale = minOf(vw / bmp.width.toFloat(), vh / bmp.height.toFloat())
        return (bmp.width * baseScale) to (bmp.height * baseScale)
    }

    fun remoteToView(rx: Int, ry: Int): Pair<Float, Float>? {
        val bmp = session.surfaceBitmap ?: return null
        if (bmp.isRecycled || bmp.width <= 1 || bmp.height <= 1) return null
        val rect = computeDisplayRect(bmp.width, bmp.height, width, height)
        val vx = rect.left + (rx.toFloat() / (bmp.width - 1).toFloat()) * rect.width()
        val vy = rect.top + (ry.toFloat() / (bmp.height - 1).toFloat()) * rect.height()
        return vx to vy
    }

    private fun computeDisplayRect(bw: Int, bh: Int, surfaceW: Int, surfaceH: Int): RectF {
        val vw = surfaceW.coerceAtLeast(1).toFloat()
        val vh = surfaceH.coerceAtLeast(1).toFloat()
        val baseScale = minOf(vw / bw.toFloat(), vh / bh.toFloat())
        val drawW = bw * baseScale * zoomScale
        val drawH = bh * baseScale * zoomScale
        val cx = vw / 2f + panX
        val cy = vh / 2f + panY
        dstRect.set(cx - drawW / 2f, cy - drawH / 2f, cx + drawW / 2f, cy + drawH / 2f)
        return dstRect
    }
}

/**
 * Full-screen Native Windows Remote Desktop (RDP) Viewer rendered 100% INSIDE DUO!
 * Powered by embedded FreeRDP 3.34.1 (GDI / RemoteFX / H.264 AVC444 / Audio / Clipboard).
 * ZERO external Microsoft Windows App required!
 */
@Composable
fun EmbeddedRdpScreen(
    session: DuoEmbeddedRdpSession,
    networkSpeedMbps: Double = 0.0,
    inputAssistEnabled: Boolean = true,
    onToggleInputAssist: () -> Unit = {},
    onRegisterHardwareKeyHandler: (((AndroidKeyEvent) -> Boolean)?) -> Unit = {},
    onSwitchToDuo: () -> Unit = {},
    onClose: () -> Unit
) {
    val context = LocalContext.current
    remember(context) { DuoTouchpadPrefs.ensureLoaded(context) }
    val touchpadSettings by DuoTouchpadPrefs.settings.collectAsState()
    val latestTouchpadSettings by rememberUpdatedState(touchpadSettings)
    val peripherals = rememberConnectedPeripherals(context)
    val latestPeripherals by rememberUpdatedState(peripherals)
    val externalDisplay = rememberExternalPresentationDisplay(context)
    var forcePhoneMirror by remember { mutableStateOf(false) }
    var showKbTouchpadSettingsDialog by remember { mutableStateOf(false) }
    var gestureToastText by remember { mutableStateOf("") }
    var gestureToastSeq by remember { mutableIntStateOf(0) }

    val rdpState by session.state.collectAsState()
    val remoteImeField by session.remoteImeField.collectAsState()
    var lastHandledImeSeq by remember { mutableIntStateOf(0) }
    var lastRemoteImeWasActive by remember { mutableStateOf(false) }
    val isTvHost = remember(context) {
        val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        ui?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
    var hudCollapsed by remember { mutableStateOf(true) }
    var hudToggleFocused by remember { mutableStateOf(false) }
    var hudToggleDragX by remember { mutableFloatStateOf(0f) }
    var hudToggleDragY by remember { mutableFloatStateOf(0f) }
    var viewOnlyLocked by remember { mutableStateOf(false) }
    var showViewOnlyBanner by remember { mutableStateOf(false) }
    var inputMode by remember {
        mutableStateOf(
            if (!isTvHost && context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) "touch"
            else "dpad_cursor"
        )
    }
    val trackpadMode = inputMode == "trackpad"
    val latestTrackpadMode by rememberUpdatedState(trackpadMode)
    val latestInputMode by rememberUpdatedState(inputMode)
    val latestViewOnlyLocked by rememberUpdatedState(viewOnlyLocked)
    val latestInputAssist by rememberUpdatedState(inputAssistEnabled)
    var activeResPresetId by remember { mutableStateOf("auto") }
    var hostImeOpen by remember { mutableStateOf(false) }
    var portraitAutoZoomActive by remember { mutableStateOf(false) }
    var winKbHeightPx by remember { mutableFloatStateOf(0f) }
    var lastTapNormX by remember { mutableFloatStateOf(-1f) }
    var lastTapNormY by remember { mutableFloatStateOf(-1f) }
    var lastTapWallMs by remember { mutableStateOf(0L) }
    var lastVirtualKeyMs by remember { mutableStateOf(0L) }
    var canvasViewRef by remember { mutableStateOf<EmbeddedRdpCanvasView?>(null) }
    var holdRingPx by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var dragSelectActive by remember { mutableStateOf(false) }
    var dragSelectHintText by remember { mutableStateOf("Đang bôi đen · Kéo để mở rộng hoặc thả tay") }
    var textSelectionOverlay by remember { mutableStateOf<RdpTextSelectionOverlayState?>(null) }
    var handleUsedShiftDrag by remember { mutableStateOf(false) }
    val latestHostImeOpen by rememberUpdatedState(hostImeOpen)
    val latestRemoteImeActive by rememberUpdatedState(remoteImeField.active)
    var orientationOverride by remember { mutableIntStateOf(0) }
    val stageFocusRequester = remember { FocusRequester() }
    val hudToggleFocus = remember { FocusRequester() }
    val hudPrimaryFocus = remember { FocusRequester() }

    var lockedZoom by remember { mutableFloatStateOf(1f) }
    var lockedPanX by remember { mutableFloatStateOf(0f) }
    var lockedPanY by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(gestureToastSeq) {
        if (gestureToastSeq > 0) {
            kotlinx.coroutines.delay(1450L)
            gestureToastText = ""
        }
    }

    fun executeTouchpadGestureAction(act: TouchpadGestureAction) {
        when (act) {
            is TouchpadGestureAction.None -> Unit
            is TouchpadGestureAction.MiddleClick -> {
                session.sendMouseMiddleClickAtCurrentCursor()
                gestureToastText = act.label
                gestureToastSeq++
            }
            is TouchpadGestureAction.KeyCombo -> {
                session.sendWindowsShortcutCombo(act.vk, ctrl = act.ctrl, alt = act.alt, shift = act.shift, meta = act.meta)
                gestureToastText = act.label
                gestureToastSeq++
            }
        }
    }
    val latestExecuteGesture by rememberUpdatedState(::executeTouchpadGestureAction)

    LaunchedEffect(viewOnlyLocked) {
        if (viewOnlyLocked) {
            showViewOnlyBanner = true
            hostImeOpen = false
            portraitAutoZoomActive = false
            dragSelectActive = false
            textSelectionOverlay = null
            kotlinx.coroutines.delay(3000L)
            showViewOnlyBanner = false
        } else {
            showViewOnlyBanner = false
        }
    }

    LaunchedEffect(hostImeOpen) {
        if (!hostImeOpen) {
            portraitAutoZoomActive = false
        }
    }

    val hostActivity = remember(context) {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) break
            cur = cur.baseContext
        }
        cur as? Activity
    }

    // External Display Projection (HDMI / USB-C DP Alt Mode / Wireless Cast):
    // Shows crisp full-screen Windows desktop on the external display while phone serves as Precision Touchpad!
    val externalProjectionActive = externalDisplay != null && rdpState.connected && !forcePhoneMirror &&
        touchpadSettings.autoTouchpadOnExternalDisplay

    DisposableEffect(externalDisplay, rdpState.connected, forcePhoneMirror, touchpadSettings.autoTouchpadOnExternalDisplay) {
        val disp = externalDisplay
        var pres: DuoExternalRdpPresentation? = null
        if (disp != null && rdpState.connected && !forcePhoneMirror && touchpadSettings.autoTouchpadOnExternalDisplay) {
            val mode = disp.mode
            val extW = (mode?.physicalWidth ?: 1920).coerceIn(1280, 2560)
            val extH = (mode?.physicalHeight ?: 1080).coerceIn(720, 1440)
            session.requestMonitorResize(extW, extH)
            runCatching {
                pres = DuoExternalRdpPresentation(hostActivity ?: context, disp, session).also { it.show() }
            }
        }
        onDispose {
            runCatching { pres?.dismiss() }
        }
    }

    DisposableEffect(session, canvasViewRef) {
        val listener: () -> Unit = { canvasViewRef?.requestVSyncRender() }
        session.addFrameListener(listener)
        onDispose {
            session.removeFrameListener(listener)
        }
    }

    DisposableEffect(hostActivity) {
        // Auto-open in crisp landscape desktop view right inside DUO; restore orientation on exit
        orientationOverride = 1
        runCatching { hostActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
        onDispose {
            runCatching { hostActivity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
    }

    fun toggleRotation() {
        val act = hostActivity ?: return
        val currentlyPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        if (currentlyPortrait) {
            orientationOverride = 1
            runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
            session.setResolutionPreset(activeResPresetId, isPortrait = false)
        } else {
            orientationOverride = 2
            runCatching { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            session.setResolutionPreset(activeResPresetId, isPortrait = true)
        }
    }

    fun handleRdpDpadKey(native: AndroidKeyEvent): Boolean {
        val code = native.keyCode
        val isDown = native.action == AndroidKeyEvent.ACTION_DOWN
        val repeat = native.repeatCount
        if (isDown && (code == AndroidKeyEvent.KEYCODE_INFO || code == AndroidKeyEvent.KEYCODE_SETTINGS ||
                (code == AndroidKeyEvent.KEYCODE_MENU && latestInputMode != "dpad_cursor" && latestInputMode != "dpad_keys"))
        ) {
            runCatching { hudToggleFocus.requestFocus() }
            return true
        }
        if (latestViewOnlyLocked || !rdpState.connected) return false
        if (latestInputMode == "dpad_keys") {
            if (!isDown) return true
            when (code) {
                AndroidKeyEvent.KEYCODE_DPAD_UP -> session.sendSpecialKey("ArrowUp")
                AndroidKeyEvent.KEYCODE_DPAD_DOWN -> session.sendSpecialKey("ArrowDown")
                AndroidKeyEvent.KEYCODE_DPAD_LEFT -> session.sendSpecialKey("ArrowLeft")
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> session.sendSpecialKey("ArrowRight")
                AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER ->
                    session.sendSpecialKey("Enter")
                AndroidKeyEvent.KEYCODE_DEL -> session.sendSpecialKey("Backspace")
                AndroidKeyEvent.KEYCODE_TAB -> session.sendSpecialKey("Tab")
                AndroidKeyEvent.KEYCODE_ESCAPE -> session.sendSpecialKey("Escape")
                AndroidKeyEvent.KEYCODE_MENU -> session.sendMouseClickAtCurrentCursor(rightButton = true)
                else -> return false
            }
            return true
        }
        if (latestInputMode == "dpad_cursor") {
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
                repeat >= 5 -> 26f
                else -> 14f
            }
            when (code) {
                AndroidKeyEvent.KEYCODE_DPAD_UP -> session.sendMouseMoveRelative(0f, -step)
                AndroidKeyEvent.KEYCODE_DPAD_DOWN -> session.sendMouseMoveRelative(0f, step)
                AndroidKeyEvent.KEYCODE_DPAD_LEFT -> session.sendMouseMoveRelative(-step, 0f)
                AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> session.sendMouseMoveRelative(step, 0f)
                AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_BUTTON_A ->
                    session.sendMouseClickAtCurrentCursor(rightButton = false)
                AndroidKeyEvent.KEYCODE_MENU, AndroidKeyEvent.KEYCODE_BUTTON_B, AndroidKeyEvent.KEYCODE_BUTTON_X ->
                    session.sendMouseClickAtCurrentCursor(rightButton = true)
                AndroidKeyEvent.KEYCODE_PAGE_UP, AndroidKeyEvent.KEYCODE_CHANNEL_UP ->
                    session.sendMouseWheelAtCurrentCursor(180)
                AndroidKeyEvent.KEYCODE_PAGE_DOWN, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN ->
                    session.sendMouseWheelAtCurrentCursor(-180)
                AndroidKeyEvent.KEYCODE_DEL -> session.sendSpecialKey("Backspace")
                AndroidKeyEvent.KEYCODE_ESCAPE -> session.sendSpecialKey("Escape")
                else -> return false
            }
            return true
        }
        return false
    }

    val recommendedResPresetId = remember(rdpState.modeLabel, rdpState.netStats, networkSpeedMbps) {
        val isUsb = rdpState.modeLabel.contains("USB", ignoreCase = true)
        val parsedRtt = Regex("(\\d+)\\s*ms").find(rdpState.netStats)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        recommendResolutionPresetId(isUsb = isUsb, rttMs = parsedRtt, bandwidthMbps = networkSpeedMbps)
    }

    BackHandler(enabled = !rdpState.needsAuthPrompt) {
        if (hostImeOpen) {
            hostImeOpen = false
        } else if (!hudCollapsed) {
            hudCollapsed = true
            runCatching { stageFocusRequester.requestFocus() }
        } else if (!hudToggleFocused) {
            runCatching { hudToggleFocus.requestFocus() }
        } else {
            hudCollapsed = false
            runCatching { hudPrimaryFocus.requestFocus() }
        }
    }

    LaunchedEffect(rdpState.connected, rdpState.needsAuthPrompt) {
        if (rdpState.connected && !rdpState.needsAuthPrompt) {
            kotlinx.coroutines.delay(140L)
            runCatching { stageFocusRequester.requestFocus() }
        }
    }

    // Input Assist ("Hỗ trợ nhập"): opens/closes DUO's built-in Windows Virtual Keyboard
    // instantaneously whenever a Windows text field is tapped, and activates Portrait Auto-Zoom!
    LaunchedEffect(remoteImeField.seq, rdpState.connected, viewOnlyLocked, inputAssistEnabled) {
        if (remoteImeField.seq <= 0 || remoteImeField.seq == lastHandledImeSeq) return@LaunchedEffect
        lastHandledImeSeq = remoteImeField.seq
        if (!rdpState.connected || viewOnlyLocked) return@LaunchedEffect
        val becameActive = remoteImeField.active && !lastRemoteImeWasActive
        lastRemoteImeWasActive = remoteImeField.active
        if (remoteImeField.active) {
            if (inputAssistEnabled && (remoteImeField.fromTap || becameActive)) {
                hostImeOpen = true
                if (latestTouchpadSettings.portraitAutoZoomInput) {
                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                    portraitAutoZoomActive = true
                }
            }
        } else if (inputAssistEnabled && remoteImeField.fromTap && (remoteImeField.allowHide || remoteImeField.explicitReadOnly)) {
            // Only skip hiding if user pressed a virtual keyboard key AFTER this tap!
            if (lastVirtualKeyMs <= lastTapWallMs) {
                hostImeOpen = false
                portraitAutoZoomActive = false
            }
        }
    }

    // Physical USB / Bluetooth / 2.4GHz keyboard & mouse-back-key 1:1 passthrough!
    val hwKeyHandler: (AndroidKeyEvent) -> Boolean = remember(session) {
        { ev ->
            val st = session.state.value
            if (!st.connected || st.needsAuthPrompt || latestViewOnlyLocked) {
                false
            } else if ((ev.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE &&
                (ev.keyCode == AndroidKeyEvent.KEYCODE_BACK || ev.keyCode == AndroidKeyEvent.KEYCODE_FORWARD)
            ) {
                if (ev.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (ev.keyCode == AndroidKeyEvent.KEYCODE_BACK) {
                        session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_LEFT, alt = true)
                    } else {
                        session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_RIGHT, alt = true)
                    }
                }
                true
            } else {
                val spec = WindowsKeyMapper.mapAndroidKeyCode(ev.keyCode)
                if (spec == null) {
                    false
                } else {
                    val isDown = ev.action == AndroidKeyEvent.ACTION_DOWN
                    val isUp = ev.action == AndroidKeyEvent.ACTION_UP
                    if (isDown || isUp) {
                        val isPaste = isDown && ev.isCtrlPressed && !ev.isAltPressed && !ev.isMetaPressed && spec.vk == DuoEmbeddedRdpSession.VK_V
                        session.sendWindowsVkEvent(spec.vk, down = isDown, syncClipboardBeforePaste = isPaste)
                        // Pressing plain Enter on physical keyboard also returns portrait auto-zoom to full screen!
                        if (isDown && spec.vk == DuoEmbeddedRdpSession.VK_RETURN && !ev.isShiftPressed && !ev.isCtrlPressed && !ev.isAltPressed) {
                            portraitAutoZoomActive = false
                        }
                        true
                    } else false
                }
            }
        }
    }
    DisposableEffect(hwKeyHandler) {
        onRegisterHardwareKeyHandler(hwKeyHandler)
        onDispose { onRegisterHardwareKeyHandler(null) }
    }

    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        val viewportW = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val viewportH = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val isPortraitScreen = viewportH > viewportW * 1.05f
        val rdpW = rdpState.width.coerceAtLeast(1).toFloat()
        val rdpH = rdpState.height.coerceAtLeast(1).toFloat()
        val fitScale = minOf(viewportW / rdpW, viewportH / rdpH)
        val fittedContentH = rdpH * fitScale
        val fittedContentTop = (viewportH - fittedContentH) / 2f
        val effectiveWinKbPx = if (hostImeOpen) {
            if (winKbHeightPx > 1f) winKbHeightPx else with(density) { 210.dp.toPx() }
        } else 0f

        // Portrait Auto-Zoom into focused Windows input box width (returns to full screen on Enter!)
        val usePortraitAutoZoom = isPortraitScreen &&
            portraitAutoZoomActive &&
            touchpadSettings.portraitAutoZoomInput &&
            inputAssistEnabled &&
            hostImeOpen &&
            !viewOnlyLocked &&
            rdpState.connected &&
            !externalProjectionActive
        val portraitTarget = remember(
            usePortraitAutoZoom, viewportW, viewportH, rdpW, rdpH, effectiveWinKbPx,
            remoteImeField.rectLeft, remoteImeField.rectTop, remoteImeField.rectRight, remoteImeField.rectBottom,
            lastTapNormX, lastTapNormY, density.density
        ) {
            if (usePortraitAutoZoom) {
                WindowsTouchpadEngine.computePortraitInputZoom(
                    viewportW = viewportW,
                    viewportH = viewportH,
                    rdpW = rdpW,
                    rdpH = rdpH,
                    keyboardHeightPx = effectiveWinKbPx,
                    rectLeft = remoteImeField.rectLeft,
                    rectTop = remoteImeField.rectTop,
                    rectRight = remoteImeField.rectRight,
                    rectBottom = remoteImeField.rectBottom,
                    fallbackTapNx = lastTapNormX,
                    fallbackTapNy = lastTapNormY,
                    density = density.density
                )
            } else {
                PortraitZoomViewport(1f, 0f, 0f)
            }
        }
        val animPortraitZoom by animateFloatAsState(
            targetValue = portraitTarget.zoom,
            animationSpec = tween(durationMillis = 220),
            label = "rdpPortraitZoom"
        )
        val animPortraitPanX by animateFloatAsState(
            targetValue = portraitTarget.panX,
            animationSpec = tween(durationMillis = 220),
            label = "rdpPortraitPanX"
        )
        val animPortraitPanY by animateFloatAsState(
            targetValue = portraitTarget.panY,
            animationSpec = tween(durationMillis = 220),
            label = "rdpPortraitPanY"
        )
        val manualZoomActive = lockedZoom > 1.001f
        val effectiveCanvasZoom = if (manualZoomActive) lockedZoom else animPortraitZoom
        val effectiveCanvasPanX = if (manualZoomActive) lockedPanX else animPortraitPanX
        val effectiveCanvasPanY = if (manualZoomActive) lockedPanY else animPortraitPanY

        val targetImeShiftPx = if (!usePortraitAutoZoom && inputAssistEnabled && hostImeOpen && !viewOnlyLocked && rdpState.connected) {
            WindowsKeyMapper.computeImeViewportShiftPx(
                viewportHeightPx = viewportH,
                contentTopPx = fittedContentTop,
                contentHeightPx = fittedContentH,
                imeBottomPx = effectiveWinKbPx,
                accessoryBarPx = 0f,
                clearanceMarginPx = with(density) { 18.dp.toPx() },
                focusTopNorm = remoteImeField.rectTop,
                focusBottomNorm = remoteImeField.rectBottom,
                fallbackTapNormY = lastTapNormY
            )
        } else 0f
        val animatedImeShiftPx by animateFloatAsState(
            targetValue = targetImeShiftPx,
            animationSpec = tween(durationMillis = 190),
            label = "rdpImeViewportLift"
        )
        val latestImeShiftPx by rememberUpdatedState(animatedImeShiftPx)

        // When plugged into an External Monitor (HDMI/USB-C/Cast), phone screen becomes a full Windows 11 Precision Touchpad!
        val activeExtDisp = if (externalProjectionActive) externalDisplay else null
        if (activeExtDisp != null) {
            val mode = activeExtDisp.mode
            DuoExternalMonitorTouchpadSurface(
                session = session,
                externalDisplayName = activeExtDisp.name?.ifBlank { "Màn hình ngoài" } ?: "Màn hình ngoài",
                externalWidth = mode?.physicalWidth ?: rdpState.width,
                externalHeight = mode?.physicalHeight ?: rdpState.height,
                settings = touchpadSettings,
                peripherals = peripherals,
                keyboardOpen = hostImeOpen,
                gestureFeedback = gestureToastText,
                onGestureAction = { executeTouchpadGestureAction(it) },
                onToggleKeyboard = { hostImeOpen = !hostImeOpen },
                onOpenSettings = { showKbTouchpadSettingsDialog = true },
                onSwitchBackToPhoneScreen = { forcePhoneMirror = true },
                onExit = {
                    hostImeOpen = false
                    onClose()
                }
            )
        } else {

        // 1. Live Native FreeRDP Surface Canvas (lifts/zooms smoothly when Input Assist opens keyboard!)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(0, -animatedImeShiftPx.roundToInt()) }
                .focusRequester(stageFocusRequester)
                .focusProperties {
                    up = if (hudCollapsed) hudToggleFocus else hudPrimaryFocus
                }
                .onPreviewKeyEvent { keyEv ->
                    if (keyEv.type == KeyEventType.KeyDown || keyEv.type == KeyEventType.KeyUp) {
                        handleRdpDpadKey(keyEv.nativeKeyEvent)
                    } else false
                }
                .focusable()
        ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                EmbeddedRdpCanvasView(ctx, session).apply {
                    isFocusable = false
                    isFocusableInTouchMode = false
                    canvasViewRef = this
                    var downX = 0f
                    var downY = 0f
                    var prevX = 0f
                    var prevY = 0f
                    var downTs = 0L
                    var lastTapTs = 0L
                    var lastTapX = 0f
                    var lastTapY = 0f
                    var lastTapRx = -1
                    var lastTapRy = -1
                    var lastTapCount = 0
                    var dragStartViewX = 0f
                    var dragStartViewY = 0f
                    var dragStartRx = -1
                    var dragStartRy = -1
                    var dragMovedAfterStart = 0f
                    var wordLongPressActive = false
                    var movedDist = 0f
                    var maxPointers = 1
                    var dragging = false
                    var twoFingerMode = TwoFingerGestureMode.UNDECIDED
                    var tfStartSpan = 0f
                    var tfStartCx = 0f
                    var tfStartCy = 0f
                    var mfStartCx = 0f
                    var mfStartCy = 0f
                    var mfSwipeFired = false
                    var activePhysMouseBtn = 0
                    var longPressArmed = false
                    var pinchPrevSpan = 0f
                    var pinchPrevCx = 0f
                    var pinchPrevCy = 0f
                    var tpCursorRx = -1
                    var tpCursorRy = -1
                    var tpCursorViewX = 0f
                    var tpCursorViewY = 0f
                    var tpLastLiftX = -10000f
                    var tpLastLiftY = -10000f
                    var tpLastLiftTs = 0L
                    var tpAimStabilized = false
                    var tpDragging = false
                    val screenDensity = ctx.resources.displayMetrics.density
                    var longPressRunnable: Runnable? = null
                    var tapImeShot1: Runnable? = null
                    var tapImeShot2: Runnable? = null

                    fun scheduleTapImeProbe(view: View, nx: Float, ny: Float) {
                        tapImeShot1?.let { view.removeCallbacks(it) }
                        tapImeShot2?.let { view.removeCallbacks(it) }
                        if (nx in 0f..1f) lastTapNormX = nx
                        if (ny in 0f..1f) lastTapNormY = ny
                        val tapTs = System.currentTimeMillis()
                        lastTapWallMs = tapTs
                        val wantAuto = latestInputAssist
                        val r1 = Runnable {
                            session.queryWindowsImeFocusNow(
                                forceSync = true,
                                tapNx = nx,
                                tapNy = ny,
                                fromTap = wantAuto,
                                allowHide = false
                            )
                        }
                        // Second-shot probe catches clicks over 4G/high-RTT, slow-focusing Electron/Web apps,
                        // and confirms blur before hiding an already-open keyboard!
                        val r2 = Runnable {
                            if (wantAuto && lastVirtualKeyMs <= tapTs) {
                                val alreadyActive = session.remoteImeField.value.active
                                session.queryWindowsImeFocusNow(
                                    forceSync = !alreadyActive,
                                    tapNx = nx,
                                    tapNy = ny,
                                    fromTap = true,
                                    allowHide = true
                                )
                            }
                        }
                        tapImeShot1 = r1
                        tapImeShot2 = r2
                        view.postDelayed(r1, 90L)
                        view.postDelayed(r2, 260L)
                    }

                    fun cancelHold(v: View) {
                        longPressRunnable?.let { v.removeCallbacks(it) }
                        longPressRunnable = null
                        holdRingPx = null
                    }

                    // Physical USB / Bluetooth / 2.4GHz mouse hover, buttons (L/R/M/Back/Forward) & V+H wheel support!
                    setOnGenericMotionListener { _, ev ->
                        if (latestViewOnlyLocked) return@setOnGenericMotionListener false
                        if ((ev.source and InputDevice.SOURCE_CLASS_POINTER) == 0 && !WindowsTouchpadEngine.isPhysicalMouseEvent(ev)) {
                            return@setOnGenericMotionListener false
                        }
                        val pt = mapViewToRemote(ev.x, ev.y) ?: return@setOnGenericMotionListener false
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_HOVER_MOVE -> {
                                session.sendMouseMove(pt.first, pt.second)
                                true
                            }
                            MotionEvent.ACTION_SCROLL -> {
                                val vScroll = ev.getAxisValue(MotionEvent.AXIS_VSCROLL)
                                val hScroll = ev.getAxisValue(MotionEvent.AXIS_HSCROLL)
                                if (vScroll != 0f) session.sendMouseWheel(pt.first, pt.second, (vScroll * 120f).roundToInt())
                                if (hScroll != 0f) session.sendMouseHWheel(pt.first, pt.second, (hScroll * 120f).roundToInt())
                                true
                            }
                            MotionEvent.ACTION_BUTTON_PRESS -> {
                                when (ev.actionButton) {
                                    MotionEvent.BUTTON_SECONDARY -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_RBUTTON, true)
                                    MotionEvent.BUTTON_TERTIARY -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_MBUTTON, true)
                                    MotionEvent.BUTTON_BACK -> session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_LEFT, alt = true)
                                    MotionEvent.BUTTON_FORWARD -> session.sendWindowsShortcutCombo(DuoEmbeddedRdpSession.VK_RIGHT, alt = true)
                                    else -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_LBUTTON, true)
                                }
                                true
                            }
                            MotionEvent.ACTION_BUTTON_RELEASE -> {
                                when (ev.actionButton) {
                                    MotionEvent.BUTTON_SECONDARY -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_RBUTTON, false)
                                    MotionEvent.BUTTON_TERTIARY -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_MBUTTON, false)
                                    MotionEvent.BUTTON_BACK, MotionEvent.BUTTON_FORWARD -> Unit
                                    else -> session.sendMouseButton(pt.first, pt.second, LibFreeRDP.PTRFLAGS_LBUTTON, false)
                                }
                                true
                            }
                            else -> false
                        }
                    }

                    setOnTouchListener { v, ev ->
                        // Lock mode: 2-finger pinch zoom + 1-finger pan (Google Maps style!)
                        if (latestViewOnlyLocked) {
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    prevX = ev.x; prevY = ev.y
                                }
                                MotionEvent.ACTION_POINTER_DOWN -> {
                                    if (ev.pointerCount >= 2) {
                                        pinchPrevSpan = hypot(
                                            (ev.getX(0) - ev.getX(1)).toDouble(),
                                            (ev.getY(0) - ev.getY(1)).toDouble()
                                        ).toFloat().coerceAtLeast(1f)
                                        pinchPrevCx = (ev.getX(0) + ev.getX(1)) / 2f
                                        pinchPrevCy = (ev.getY(0) + ev.getY(1)) / 2f
                                    }
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (ev.pointerCount >= 2) {
                                        val span = hypot(
                                            (ev.getX(0) - ev.getX(1)).toDouble(),
                                            (ev.getY(0) - ev.getY(1)).toDouble()
                                        ).toFloat().coerceAtLeast(1f)
                                        val cx = (ev.getX(0) + ev.getX(1)) / 2f
                                        val cy = (ev.getY(0) + ev.getY(1)) / 2f
                                        if (pinchPrevSpan > 1f) {
                                            val base = getBaseDrawSize() ?: (width.toFloat() to height.toFloat())
                                            val next = WindowsTouchpadEngine.computePinchZoomPan(
                                                oldZoom = lockedZoom, oldPanX = lockedPanX, oldPanY = lockedPanY,
                                                spanRatio = span / pinchPrevSpan,
                                                focalX = cx, focalY = cy,
                                                dFocalX = cx - pinchPrevCx, dFocalY = cy - pinchPrevCy,
                                                viewportW = width.toFloat(), viewportH = height.toFloat(),
                                                baseDrawW = base.first, baseDrawH = base.second
                                            )
                                            lockedZoom = next.zoom; lockedPanX = next.panX; lockedPanY = next.panY
                                            zoomScale = lockedZoom; panX = lockedPanX; panY = lockedPanY
                                            requestVSyncRender()
                                        }
                                        pinchPrevSpan = span; pinchPrevCx = cx; pinchPrevCy = cy
                                    } else if (lockedZoom > 1.02f) {
                                        val base = getBaseDrawSize() ?: (width.toFloat() to height.toFloat())
                                        val maxX = ((base.first * lockedZoom - width) / 2f).coerceAtLeast(0f)
                                        val maxY = ((base.second * lockedZoom - height) / 2f).coerceAtLeast(0f)
                                        lockedPanX = (lockedPanX + (ev.x - prevX)).coerceIn(-maxX, maxX)
                                        lockedPanY = (lockedPanY + (ev.y - prevY)).coerceIn(-maxY, maxY)
                                        zoomScale = lockedZoom; panX = lockedPanX; panY = lockedPanY
                                        requestVSyncRender()
                                    }
                                    prevX = ev.x; prevY = ev.y
                                }
                                MotionEvent.ACTION_POINTER_UP -> {
                                    pinchPrevSpan = 0f
                                    if (lockedZoom <= 1.04f) {
                                        lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                        zoomScale = 1f; panX = 0f; panY = 0f
                                        requestVSyncRender()
                                    }
                                }
                            }
                            return@setOnTouchListener true
                        }

                        // Physical USB / Bluetooth / 2.4GHz mouse clicks & dragging (Left, Right, Middle!)
                        if (WindowsTouchpadEngine.isPhysicalMouseEvent(ev)) {
                            val pt = mapViewToRemote(ev.x, ev.y) ?: return@setOnTouchListener true
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    activePhysMouseBtn = when {
                                        (ev.buttonState and MotionEvent.BUTTON_SECONDARY) != 0 -> LibFreeRDP.PTRFLAGS_RBUTTON
                                        (ev.buttonState and MotionEvent.BUTTON_TERTIARY) != 0 -> LibFreeRDP.PTRFLAGS_MBUTTON
                                        else -> LibFreeRDP.PTRFLAGS_LBUTTON
                                    }
                                    session.sendMouseButton(pt.first, pt.second, activePhysMouseBtn, true)
                                }
                                MotionEvent.ACTION_MOVE -> session.sendMouseMove(pt.first, pt.second)
                                MotionEvent.ACTION_POINTER_UP -> {
                                pinchPrevSpan = 0f
                                if (twoFingerMode == TwoFingerGestureMode.PINCH_ZOOM && lockedZoom <= 1.04f) {
                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                    zoomScale = 1f; panX = 0f; panY = 0f
                                    requestVSyncRender()
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (lockedZoom in 1.0001f..1.04f) {
                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                    zoomScale = 1f; panX = 0f; panY = 0f
                                    requestVSyncRender()
                                }
                                    val btn = if (activePhysMouseBtn != 0) activePhysMouseBtn else LibFreeRDP.PTRFLAGS_LBUTTON
                                    session.sendMouseButton(pt.first, pt.second, btn, false)
                                    activePhysMouseBtn = 0
                                }
                            }
                            return@setOnTouchListener true
                        }

                        // Respect Windows Touchpad Master toggle & "Leave touchpad on when a mouse is connected"
                        val tpCfg = latestTouchpadSettings
                        if (!WindowsTouchpadEngine.isTouchpadActive(tpCfg, latestPeripherals.hasExternalMouse)) {
                            return@setOnTouchListener true
                        }

                        // Native Windows Touchscreen / Windows 11 Precision Touchpad gestures inside DUO
                        if (ev.pointerCount > maxPointers) maxPointers = ev.pointerCount
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN -> {
                                cancelHold(v)
                                textSelectionOverlay = null
                                dragSelectActive = false
                                wordLongPressActive = false
                                downX = ev.x; downY = ev.y
                                prevX = ev.x; prevY = ev.y
                                val now = System.currentTimeMillis()
                                downTs = now
                                movedDist = 0f
                                dragMovedAfterStart = 0f
                                maxPointers = 1
                                dragging = false
                                twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                mfSwipeFired = false
                                longPressArmed = false
                                if (latestTrackpadMode) {
                                    tpDragging = tpCfg.tapTwiceDragSelect &&
                                        RdpSelectionGestureHelper.isTapAndDragWindow(now - lastTapTs) && tpCursorRx >= 0
                                    tpAimStabilized = !tpDragging && tpCursorRx >= 0 && WindowsTrackpadMapper.shouldHoldAimedCursor(
                                        downX = ev.x,
                                        downY = ev.y,
                                        lastLiftX = tpLastLiftX,
                                        lastLiftY = tpLastLiftY,
                                        elapsedSinceLiftMs = now - tpLastLiftTs,
                                        density = screenDensity
                                    )
                                    if (!tpAimStabilized && !tpDragging) {
                                        mapTrackpadFingerToRemote(ev.x, ev.y)?.let { (rx, ry, vPt) ->
                                            tpCursorRx = rx; tpCursorRy = ry
                                            tpCursorViewX = vPt.first; tpCursorViewY = vPt.second
                                            session.sendMouseMove(rx, ry)
                                        }
                                    }
                                    if (tpDragging && tpCursorRx >= 0) {
                                        session.beginMouseDrag(tpCursorRx, tpCursorRy, tpCursorRx, tpCursorRy)
                                        dragSelectHintText = "Đang bôi đen · Kéo để mở rộng hoặc thả tay"
                                        dragSelectActive = true
                                        dragStartViewX = tpCursorViewX
                                        dragStartViewY = tpCursorViewY
                                        dragStartRx = tpCursorRx
                                        dragStartRy = tpCursorRy
                                    }
                                } else {
                                    tpDragging = false
                                    mapViewToRemote(ev.x, ev.y)?.let { (rx, ry) ->
                                        session.sendMouseMove(rx, ry)
                                    }
                                }
                                val r = Runnable {
                                    if (maxPointers == 1 && movedDist < 22f && !dragging && !tpDragging && !wordLongPressActive) {
                                        runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                        val isTextCtx = RdpSelectionGestureHelper.shouldLongPressSelectWord(
                                            pointerIsIBeam = session.pointerIsIBeam,
                                            keyboardOpen = latestHostImeOpen,
                                            remoteInputActive = latestRemoteImeActive
                                        )
                                        if (isTextCtx) {
                                            val pt = if (latestTrackpadMode && tpCursorRx >= 0) {
                                                tpCursorRx to tpCursorRy
                                            } else {
                                                mapViewToRemote(downX, downY)
                                            }
                                            if (pt != null) {
                                                wordLongPressActive = true
                                                longPressArmed = false
                                                holdRingPx = null
                                                session.beginWordSelectionDrag(pt.first, pt.second)
                                                dragSelectHintText = "Đã bôi đen từ · Kéo để mở rộng hoặc thả tay"
                                                dragSelectActive = true
                                                if (latestTrackpadMode) {
                                                    tpDragging = true
                                                    dragStartViewX = tpCursorViewX
                                                    dragStartViewY = tpCursorViewY
                                                } else {
                                                    dragging = true
                                                    dragStartViewX = downX
                                                    dragStartViewY = downY
                                                }
                                                dragStartRx = pt.first
                                                dragStartRy = pt.second
                                                dragMovedAfterStart = 0f
                                            }
                                        } else {
                                            longPressArmed = true
                                            holdRingPx = if (latestTrackpadMode && tpCursorRx >= 0) {
                                                tpCursorViewX to tpCursorViewY
                                            } else {
                                                downX to downY
                                            }
                                        }
                                    }
                                }
                                longPressRunnable = r
                                v.postDelayed(r, RdpSelectionGestureHelper.LONG_PRESS_ARM_MS)
                            }
                            MotionEvent.ACTION_POINTER_DOWN -> {
                                cancelHold(v)
                                longPressArmed = false
                                dragSelectActive = false
                                wordLongPressActive = false
                                if (dragging) {
                                    mapViewToRemote(ev.x, ev.y)?.let { (rx, ry) ->
                                        session.sendMouseLeft(rx, ry, false)
                                    }
                                    dragging = false
                                }
                                if (tpDragging && tpCursorRx >= 0) {
                                    session.sendMouseLeft(tpCursorRx, tpCursorRy, false)
                                    tpDragging = false
                                }
                                if (ev.pointerCount == 2) {
                                    tfStartSpan = hypot((ev.getX(0) - ev.getX(1)).toDouble(), (ev.getY(0) - ev.getY(1)).toDouble()).toFloat().coerceAtLeast(1f)
                                    pinchPrevSpan = tfStartSpan
                                    tfStartCx = (ev.getX(0) + ev.getX(1)) / 2f
                                    tfStartCy = (ev.getY(0) + ev.getY(1)) / 2f
                                    pinchPrevCx = tfStartCx; pinchPrevCy = tfStartCy
                                    prevX = tfStartCx; prevY = tfStartCy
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
                                            density = screenDensity,
                                            sensitivity = tpCfg.sensitivity
                                        )
                                        if (dir != null) {
                                            mfSwipeFired = true
                                            val act = WindowsTouchpadEngine.resolveMultiFingerSwipe(ev.pointerCount.coerceIn(3, 4), dir, tpCfg)
                                            if (act != TouchpadGestureAction.None) {
                                                runCatching { v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                                                latestExecuteGesture(act)
                                            }
                                        }
                                    }
                                } else if (ev.pointerCount == 2 && maxPointers == 2) {
                                    val span = hypot((ev.getX(0) - ev.getX(1)).toDouble(), (ev.getY(0) - ev.getY(1)).toDouble()).toFloat().coerceAtLeast(1f)
                                    val cx = (ev.getX(0) + ev.getX(1)) / 2f
                                    val cy = (ev.getY(0) + ev.getY(1)) / 2f
                                    val spanDelta = span - tfStartSpan
                                    val centroidMove = hypot((cx - tfStartCx).toDouble(), (cy - tfStartCy).toDouble()).toFloat()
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
                                            if (pinchPrevSpan > 1f) {
                                                val base = getBaseDrawSize() ?: (width.toFloat() to height.toFloat())
                                                val next = WindowsTouchpadEngine.computePinchZoomPan(
                                                    oldZoom = if (lockedZoom > 1.001f) lockedZoom else zoomScale,
                                                    oldPanX = if (lockedZoom > 1.001f) lockedPanX else panX,
                                                    oldPanY = if (lockedZoom > 1.001f) lockedPanY else panY,
                                                    spanRatio = span / pinchPrevSpan,
                                                    focalX = cx, focalY = cy,
                                                    dFocalX = cx - pinchPrevCx, dFocalY = cy - pinchPrevCy,
                                                    viewportW = width.toFloat(), viewportH = height.toFloat(),
                                                    baseDrawW = base.first, baseDrawH = base.second
                                                )
                                                lockedZoom = next.zoom; lockedPanX = next.panX; lockedPanY = next.panY
                                                zoomScale = lockedZoom; panX = lockedPanX; panY = lockedPanY
                                                requestVSyncRender()
                                            }
                                        }
                                        TwoFingerGestureMode.PARALLEL_SCROLL -> {
                                            val vUnits = WindowsTouchpadEngine.computeWheelDeltaUnits(cy - prevY, tpCfg.scrollDirection, tpCfg.sensitivity)
                                            val hUnits = WindowsTouchpadEngine.computeWheelDeltaUnits(cx - prevX, tpCfg.scrollDirection, tpCfg.sensitivity)
                                            val scrollTarget = if (latestTrackpadMode && tpCursorRx >= 0) {
                                                tpCursorRx to tpCursorRy
                                            } else {
                                                mapViewToRemote(cx, cy)
                                            }
                                            if (scrollTarget != null) {
                                                if (abs(vUnits) >= abs(hUnits)) {
                                                    if (vUnits != 0) session.sendMouseWheel(scrollTarget.first, scrollTarget.second, vUnits)
                                                } else if (hUnits != 0) {
                                                    session.sendMouseHWheel(scrollTarget.first, scrollTarget.second, -hUnits)
                                                }
                                            }
                                        }
                                        TwoFingerGestureMode.UNDECIDED -> Unit
                                    }
                                    pinchPrevSpan = span; pinchPrevCx = cx; pinchPrevCy = cy
                                    prevX = cx; prevY = cy
                                } else if (maxPointers == 1) {
                                    val dx = ev.x - prevX
                                    val dy = ev.y - prevY
                                    val d = hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()).toFloat()
                                    if (d > movedDist) movedDist = d
                                    if (latestTrackpadMode) {
                                        if (longPressArmed && !tpDragging &&
                                            RdpSelectionGestureHelper.shouldStartDrag(d, afterLongPress = true, density = screenDensity)
                                        ) {
                                            cancelHold(v)
                                            longPressArmed = false
                                            if (tpCursorRx >= 0) {
                                                session.beginMouseDrag(tpCursorRx, tpCursorRy, tpCursorRx, tpCursorRy)
                                                tpDragging = true
                                                dragSelectHintText = "Đang bôi đen · Kéo để mở rộng hoặc thả tay"
                                                dragSelectActive = true
                                                dragStartViewX = tpCursorViewX
                                                dragStartViewY = tpCursorViewY
                                                dragStartRx = tpCursorRx
                                                dragStartRy = tpCursorRy
                                                dragMovedAfterStart = 0f
                                            }
                                        } else if (d > 14f) {
                                            cancelHold(v)
                                        }
                                        // Smooth Precision Touchpad relative movement when dragging/aim-stabilized OR zoomed in
                                        if ((tpDragging || tpAimStabilized || lockedZoom > 1.03f) && tpCursorRx >= 0) {
                                            val rSize = getRemoteSize()
                                            if (rSize != null) {
                                                val (rdx, rdy) = WindowsTouchpadEngine.computeRelativeCursorDelta(
                                                    dxPx = dx, dyPx = dy,
                                                    cursorSpeed = tpCfg.cursorSpeed,
                                                    density = screenDensity,
                                                    remoteW = rSize.first, remoteH = rSize.second
                                                )
                                                tpCursorRx = (tpCursorRx + rdx.roundToInt()).coerceIn(0, rSize.first - 1)
                                                tpCursorRy = (tpCursorRy + rdy.roundToInt()).coerceIn(0, rSize.second - 1)
                                                remoteToView(tpCursorRx, tpCursorRy)?.let { (vx, vy) ->
                                                    tpCursorViewX = vx; tpCursorViewY = vy
                                                    if (lockedZoom > 1.03f) {
                                                        val base = getBaseDrawSize() ?: (width.toFloat() to height.toFloat())
                                                        val (npX, npY) = WindowsTouchpadEngine.nudgePanForCursor(
                                                            lockedPanX, lockedPanY, vx, vy,
                                                            width.toFloat(), height.toFloat(),
                                                            base.first * lockedZoom, base.second * lockedZoom,
                                                            screenDensity
                                                        )
                                                        if (npX != lockedPanX || npY != lockedPanY) {
                                                            lockedPanX = npX; lockedPanY = npY
                                                            panX = lockedPanX; panY = lockedPanY
                                                        }
                                                    }
                                                }
                                                if (tpDragging) {
                                                    dragMovedAfterStart = hypot(
                                                        (tpCursorViewX - dragStartViewX).toDouble(),
                                                        (tpCursorViewY - dragStartViewY).toDouble()
                                                    ).toFloat()
                                                }
                                                session.sendMouseMove(tpCursorRx, tpCursorRy)
                                            }
                                        } else {
                                            mapTrackpadFingerToRemote(ev.x, ev.y)?.let { (rx, ry, vPt) ->
                                                tpCursorRx = rx; tpCursorRy = ry
                                                tpCursorViewX = vPt.first; tpCursorViewY = vPt.second
                                                session.sendMouseMove(rx, ry)
                                            }
                                        }
                                    } else {
                                        if (wordLongPressActive) {
                                            mapViewToRemote(ev.x, ev.y)?.let { (rx, ry) ->
                                                session.sendMouseMove(rx, ry)
                                            }
                                            dragMovedAfterStart = d
                                        } else if (RdpSelectionGestureHelper.shouldStartDrag(d, afterLongPress = longPressArmed, density = screenDensity)) {
                                            cancelHold(v)
                                            longPressArmed = false
                                            if (!dragging) {
                                                val startPt = mapViewToRemote(downX, downY)
                                                val curPt = mapViewToRemote(ev.x, ev.y) ?: startPt
                                                if (startPt != null && curPt != null) {
                                                    session.beginMouseDrag(startPt.first, startPt.second, curPt.first, curPt.second)
                                                    dragging = true
                                                    dragSelectHintText = "Đang bôi đen · Kéo để mở rộng hoặc thả tay"
                                                    dragSelectActive = true
                                                    dragStartViewX = downX
                                                    dragStartViewY = downY
                                                    dragStartRx = startPt.first
                                                    dragStartRy = startPt.second
                                                }
                                            } else {
                                                mapViewToRemote(ev.x, ev.y)?.let { (rx, ry) ->
                                                    session.sendMouseMove(rx, ry)
                                                }
                                            }
                                            dragMovedAfterStart = d
                                        }
                                    }
                                    prevX = ev.x; prevY = ev.y
                                }
                            }
                            MotionEvent.ACTION_POINTER_UP -> {
                                pinchPrevSpan = 0f
                                if (twoFingerMode == TwoFingerGestureMode.PINCH_ZOOM && lockedZoom <= 1.04f) {
                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                    zoomScale = 1f; panX = 0f; panY = 0f
                                    requestVSyncRender()
                                }
                            }
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                                if (lockedZoom in 1.0001f..1.04f) {
                                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                                    zoomScale = 1f; panX = 0f; panY = 0f
                                    requestVSyncRender()
                                }
                                cancelHold(v)
                                dragSelectActive = false
                                val isCancel = ev.actionMasked == MotionEvent.ACTION_CANCEL
                                val elapsed = System.currentTimeMillis() - downTs
                                val wasWordHold = wordLongPressActive
                                wordLongPressActive = false

                                if (!isCancel && maxPointers >= 3 && !mfSwipeFired && elapsed < 380L) {
                                    val act = WindowsTouchpadEngine.resolveMultiFingerTap(maxPointers.coerceIn(3, 4), tpCfg)
                                    if (act != TouchpadGestureAction.None) {
                                        runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                        latestExecuteGesture(act)
                                    }
                                    return@setOnTouchListener true
                                }

                                if (latestTrackpadMode) {
                                    if (!isCancel && movedDist >= 12f) {
                                        tpLastLiftX = ev.x
                                        tpLastLiftY = ev.y
                                        tpLastLiftTs = System.currentTimeMillis()
                                    }
                                    when {
                                        tpDragging -> {
                                            if (tpCursorRx >= 0) session.sendMouseLeft(tpCursorRx, tpCursorRy, false)
                                            tpDragging = false
                                            lastTapTs = 0L
                                            lastTapCount = 0
                                            if (!isCancel && tpCursorRx >= 0) {
                                                val draggedFar = RdpSelectionGestureHelper.shouldShowSelectionBarAfterDrag(dragMovedAfterStart, screenDensity)
                                                if (wasWordHold && !draggedFar) {
                                                    val (lPt, rPt) = RdpSelectionGestureHelper.buildWordSelectionHandles(
                                                        tpCursorViewX, tpCursorViewY, v.width.toFloat(), screenDensity
                                                    )
                                                    val lRem = mapViewToRemote(lPt.first, lPt.second) ?: (tpCursorRx to tpCursorRy)
                                                    val rRem = mapViewToRemote(rPt.first, rPt.second) ?: (tpCursorRx to tpCursorRy)
                                                    textSelectionOverlay = RdpTextSelectionOverlayState(
                                                        startViewX = lPt.first, startViewY = lPt.second,
                                                        endViewX = rPt.first, endViewY = rPt.second,
                                                        startRx = lRem.first, startRy = lRem.second,
                                                        endRx = rRem.first, endRy = rRem.second,
                                                        isSingleWordOrigin = true,
                                                        showHandles = true
                                                    )
                                                } else if (draggedFar || wasWordHold) {
                                                    val raw = RdpTextSelectionOverlayState(
                                                        startViewX = dragStartViewX, startViewY = dragStartViewY,
                                                        endViewX = tpCursorViewX, endViewY = tpCursorViewY,
                                                        startRx = dragStartRx.takeIf { it >= 0 } ?: tpCursorRx,
                                                        startRy = dragStartRy.takeIf { it >= 0 } ?: tpCursorRy,
                                                        endRx = tpCursorRx, endRy = tpCursorRy,
                                                        isSingleWordOrigin = false,
                                                        showHandles = true
                                                    )
                                                    textSelectionOverlay = RdpSelectionGestureHelper.normalizeSelectionOrder(raw, 22f * screenDensity)
                                                }
                                            }
                                        }
                                        twoFingerMode != TwoFingerGestureMode.UNDECIDED -> {
                                            twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                        }
                                        !isCancel && maxPointers == 2 && elapsed < 400L && tpCfg.tapTwoFingerRightClick -> {
                                            if (tpCursorRx >= 0) session.sendMouseClick(tpCursorRx, tpCursorRy, rightButton = true)
                                        }
                                        !isCancel && longPressArmed -> {
                                            if (tpCursorRx >= 0) session.sendMouseClick(tpCursorRx, tpCursorRy, rightButton = true)
                                            longPressArmed = false
                                        }
                                        !isCancel && movedDist < 20f && elapsed < 360L && tpCursorRx >= 0 -> {
                                            if (tpCfg.lowerRightCornerRightClick &&
                                                WindowsTouchpadEngine.isInLowerRightCorner(downX, downY, v.width.toFloat(), v.height.toFloat())
                                            ) {
                                                runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                                                session.sendMouseClick(tpCursorRx, tpCursorRy, rightButton = true)
                                            } else if (tpCfg.tapSingleClick) {
                                                val now = System.currentTimeMillis()
                                                val res = RdpSelectionGestureHelper.resolveMultiTap(
                                                    tapViewX = tpCursorViewX,
                                                    tapViewY = tpCursorViewY,
                                                    remoteX = tpCursorRx,
                                                    remoteY = tpCursorRy,
                                                    nowMs = now,
                                                    lastTapMs = lastTapTs,
                                                    lastTapViewX = lastTapX,
                                                    lastTapViewY = lastTapY,
                                                    lastTapRemoteX = lastTapRx,
                                                    lastTapRemoteY = lastTapRy,
                                                    prevTapCount = lastTapCount,
                                                    density = screenDensity
                                                )
                                                session.sendMouseClick(res.clickX, res.clickY, rightButton = false)
                                                lastTapTs = now
                                                lastTapX = tpCursorViewX
                                                lastTapY = tpCursorViewY
                                                lastTapRx = res.clickX
                                                lastTapRy = res.clickY
                                                lastTapCount = res.tapCount
                                                if (res.isWordOrLineSelection) {
                                                    val (lPt, rPt) = RdpSelectionGestureHelper.buildWordSelectionHandles(
                                                        tpCursorViewX, tpCursorViewY, v.width.toFloat(), screenDensity
                                                    )
                                                    val lRem = mapViewToRemote(lPt.first, lPt.second) ?: (res.clickX to res.clickY)
                                                    val rRem = mapViewToRemote(rPt.first, rPt.second) ?: (res.clickX to res.clickY)
                                                    textSelectionOverlay = RdpTextSelectionOverlayState(
                                                        startViewX = lPt.first, startViewY = lPt.second,
                                                        endViewX = rPt.first, endViewY = rPt.second,
                                                        startRx = lRem.first, startRy = lRem.second,
                                                        endRx = rRem.first, endRy = rRem.second,
                                                        isSingleWordOrigin = true,
                                                        showHandles = true
                                                    )
                                                }
                                                val rSz = getRemoteSize()
                                                val nx = if (rSz != null && rSz.first > 0) (res.clickX / rSz.first.toFloat()).coerceIn(0f, 1f) else -1f
                                                val ny = if (rSz != null && rSz.second > 0) (res.clickY / rSz.second.toFloat()).coerceIn(0f, 1f) else -1f
                                                scheduleTapImeProbe(v, nx, ny)
                                            }
                                        }
                                    }
                                } else {
                                    val pt = mapViewToRemote(ev.x, ev.y)
                                    when {
                                        dragging -> {
                                            pt?.let { (rx, ry) -> session.sendMouseLeft(rx, ry, false) }
                                            dragging = false
                                            lastTapTs = 0L
                                            lastTapCount = 0
                                            if (!isCancel && pt != null) {
                                                val draggedFar = RdpSelectionGestureHelper.shouldShowSelectionBarAfterDrag(dragMovedAfterStart, screenDensity)
                                                if (wasWordHold && !draggedFar) {
                                                    val (lPt, rPt) = RdpSelectionGestureHelper.buildWordSelectionHandles(
                                                        downX, downY, v.width.toFloat(), screenDensity
                                                    )
                                                    val lRem = mapViewToRemote(lPt.first, lPt.second) ?: pt
                                                    val rRem = mapViewToRemote(rPt.first, rPt.second) ?: pt
                                                    textSelectionOverlay = RdpTextSelectionOverlayState(
                                                        startViewX = lPt.first, startViewY = lPt.second,
                                                        endViewX = rPt.first, endViewY = rPt.second,
                                                        startRx = lRem.first, startRy = lRem.second,
                                                        endRx = rRem.first, endRy = rRem.second,
                                                        isSingleWordOrigin = true,
                                                        showHandles = true
                                                    )
                                                } else if (draggedFar || wasWordHold) {
                                                    val raw = RdpTextSelectionOverlayState(
                                                        startViewX = dragStartViewX, startViewY = dragStartViewY,
                                                        endViewX = ev.x, endViewY = ev.y,
                                                        startRx = dragStartRx.takeIf { it >= 0 } ?: pt.first,
                                                        startRy = dragStartRy.takeIf { it >= 0 } ?: pt.second,
                                                        endRx = pt.first, endRy = pt.second,
                                                        isSingleWordOrigin = false,
                                                        showHandles = true
                                                    )
                                                    textSelectionOverlay = RdpSelectionGestureHelper.normalizeSelectionOrder(raw, 22f * screenDensity)
                                                }
                                            }
                                        }
                                        twoFingerMode != TwoFingerGestureMode.UNDECIDED -> {
                                            twoFingerMode = TwoFingerGestureMode.UNDECIDED
                                        }
                                        !isCancel && maxPointers == 2 && elapsed < 400L && tpCfg.tapTwoFingerRightClick -> {
                                            mapViewToRemote(downX, downY)?.let { (rx, ry) ->
                                                session.sendMouseClick(rx, ry, rightButton = true)
                                            }
                                        }
                                        !isCancel && longPressArmed -> {
                                            mapViewToRemote(downX, downY)?.let { (rx, ry) ->
                                                session.sendMouseClick(rx, ry, rightButton = true)
                                            }
                                            longPressArmed = false
                                        }
                                        !isCancel && pt != null -> {
                                            val now = System.currentTimeMillis()
                                            val res = RdpSelectionGestureHelper.resolveMultiTap(
                                                tapViewX = ev.x,
                                                tapViewY = ev.y,
                                                remoteX = pt.first,
                                                remoteY = pt.second,
                                                nowMs = now,
                                                lastTapMs = lastTapTs,
                                                lastTapViewX = lastTapX,
                                                lastTapViewY = lastTapY,
                                                lastTapRemoteX = lastTapRx,
                                                lastTapRemoteY = lastTapRy,
                                                prevTapCount = lastTapCount,
                                                density = screenDensity
                                            )
                                            session.sendMouseClick(res.clickX, res.clickY, rightButton = false)
                                            lastTapTs = now
                                            lastTapX = ev.x
                                            lastTapY = ev.y
                                            lastTapRx = res.clickX
                                            lastTapRy = res.clickY
                                            lastTapCount = res.tapCount
                                            if (res.isWordOrLineSelection) {
                                                val (lPt, rPt) = RdpSelectionGestureHelper.buildWordSelectionHandles(
                                                    ev.x, ev.y, v.width.toFloat(), screenDensity
                                                )
                                                val lRem = mapViewToRemote(lPt.first, lPt.second) ?: (res.clickX to res.clickY)
                                                val rRem = mapViewToRemote(rPt.first, rPt.second) ?: (res.clickX to res.clickY)
                                                textSelectionOverlay = RdpTextSelectionOverlayState(
                                                    startViewX = lPt.first, startViewY = lPt.second,
                                                    endViewX = rPt.first, endViewY = rPt.second,
                                                    startRx = lRem.first, startRy = lRem.second,
                                                    endRx = rRem.first, endRy = rRem.second,
                                                    isSingleWordOrigin = true,
                                                    showHandles = true
                                                )
                                            }
                                            val rSz = getRemoteSize()
                                            val nx = if (rSz != null && rSz.first > 0) (res.clickX / rSz.first.toFloat()).coerceIn(0f, 1f) else -1f
                                            val ny = if (rSz != null && rSz.second > 0) (res.clickY / rSz.second.toFloat()).coerceIn(0f, 1f) else -1f
                                            scheduleTapImeProbe(v, nx, ny)
                                        }
                                    }
                                }
                            }
                        }
                        true
                    }
                }
            },
            update = { view ->
                canvasViewRef = view
                val wantFallbackCursor = inputMode == "trackpad" || inputMode == "dpad_cursor" || peripherals.hasExternalMouse
                val needsRedraw = view.zoomScale != effectiveCanvasZoom || view.panX != effectiveCanvasPanX ||
                    view.panY != effectiveCanvasPanY || view.showFallbackCursor != wantFallbackCursor
                view.showFallbackCursor = wantFallbackCursor
                if (needsRedraw) {
                    view.zoomScale = effectiveCanvasZoom
                    view.panX = effectiveCanvasPanX
                    view.panY = effectiveCanvasPanY
                    view.requestVSyncRender()
                }
            }
        )
        }
        } // end else (phone display mode vs external monitor touchpad mode)

        // View-only 3-second banner (identical to DUO)
        if (showViewOnlyBanner) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 26.dp)
                    .clip(CircleShape)
                    .background(Color(0xD9101014))
                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.6f), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "Đã khóa cảm ứng (chỉ xem)",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
        }

        // Hold ring for long-press right-click / drag-select arming (shifted smoothly with keyboard viewport lift!)
        if (!externalProjectionActive) {
            holdRingPx?.let { (rx, ry) ->
                val halfPx = with(density) { 23.dp.toPx() }
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset { IntOffset((rx - halfPx).roundToInt(), (ry - animatedImeShiftPx - halfPx).roundToInt()) }
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(Color(0x33EA6526))
                        .border(2.dp, DuoColors.Accent, CircleShape)
                )
            }
        }

        // Live indicator while dragging finger / teardrop handle to highlight text OR firing 3/4-finger gesture
        if (!externalProjectionActive && dragSelectActive && rdpState.connected && !viewOnlyLocked) {
            RdpDragSelectionIndicatorPill(
                label = dragSelectHintText,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        } else if (!externalProjectionActive && gestureToastText.isNotBlank() && rdpState.connected) {
            RdpDragSelectionIndicatorPill(
                label = gestureToastText,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
            )
        }

        // Compact 1-tap Reset Zoom pill whenever zoomed in manually or auto-zoomed in portrait
        if (!externalProjectionActive && effectiveCanvasZoom > 1.05f && rdpState.connected) {
            RdpZoomResetBadge(
                zoomScale = effectiveCanvasZoom,
                isAutoPortrait = usePortraitAutoZoom && lockedZoom <= 1.03f,
                onReset = {
                    lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                    portraitAutoZoomActive = false
                },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 12.dp, start = 12.dp)
            )
        }

        // Quick 1-tap return to External Monitor Touchpad when user temporarily chose phone mirror
        if (externalDisplay != null && forcePhoneMirror && rdpState.connected) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 14.dp)
                    .clip(CircleShape)
                    .background(Color(0xE0141418))
                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.7f), CircleShape)
                    .duoInteractive(CircleShape) { forcePhoneMirror = false }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("Chiếu màn ngoài + Touchpad", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
        }

        // Authentic Android-style Left & Right Teardrop Drag Handles (works even while virtual keyboard is open!)
        textSelectionOverlay?.takeIf { !externalProjectionActive && !viewOnlyLocked && rdpState.connected }?.let { sel ->
            RdpSelectionHandlesOverlay(
                selection = sel,
                imeShiftPx = animatedImeShiftPx,
                onHandleDragStart = { isStart ->
                    val cur = textSelectionOverlay ?: return@RdpSelectionHandlesOverlay
                    textSelectionOverlay = cur.copy(activeDraggingHandle = true)
                    dragSelectHintText = "Kéo giọt nước để chỉnh vùng bôi đen"
                    dragSelectActive = true
                    if (!isStart && cur.isSingleWordOrigin) {
                        handleUsedShiftDrag = true
                        session.beginShiftSelectionDrag(cur.endRx, cur.endRy)
                    } else {
                        handleUsedShiftDrag = false
                        if (isStart) {
                            session.beginMouseDrag(cur.endRx, cur.endRy, cur.startRx, cur.startRy)
                            textSelectionOverlay = cur.copy(activeDraggingHandle = true, isSingleWordOrigin = false)
                        } else {
                            session.beginMouseDrag(cur.startRx, cur.startRy, cur.endRx, cur.endRy)
                        }
                    }
                },
                onHandleDragDelta = { isStart, dx, dy ->
                    val cur = textSelectionOverlay ?: return@RdpSelectionHandlesOverlay
                    val viewRef = canvasViewRef ?: return@RdpSelectionHandlesOverlay
                    val maxX = viewRef.width.coerceAtLeast(1).toFloat()
                    val maxY = viewRef.height.coerceAtLeast(1).toFloat()
                    if (isStart) {
                        val nx = (cur.startViewX + dx).coerceIn(0f, maxX)
                        val ny = (cur.startViewY + dy).coerceIn(0f, maxY)
                        val rem = viewRef.mapViewToRemote(nx, ny)
                        if (rem != null) {
                            session.sendMouseMove(rem.first, rem.second)
                            textSelectionOverlay = cur.copy(startViewX = nx, startViewY = ny, startRx = rem.first, startRy = rem.second)
                        }
                    } else {
                        val nx = (cur.endViewX + dx).coerceIn(0f, maxX)
                        val ny = (cur.endViewY + dy).coerceIn(0f, maxY)
                        val rem = viewRef.mapViewToRemote(nx, ny)
                        if (rem != null) {
                            session.sendMouseMove(rem.first, rem.second)
                            textSelectionOverlay = cur.copy(endViewX = nx, endViewY = ny, endRx = rem.first, endRy = rem.second)
                        }
                    }
                },
                onHandleDragEnd = { isStart ->
                    val cur = textSelectionOverlay ?: return@RdpSelectionHandlesOverlay
                    dragSelectActive = false
                    if (handleUsedShiftDrag) {
                        session.endShiftSelectionDrag(cur.endRx, cur.endRy)
                        handleUsedShiftDrag = false
                        textSelectionOverlay = cur.copy(activeDraggingHandle = false)
                    } else {
                        val rx = if (isStart) cur.startRx else cur.endRx
                        val ry = if (isStart) cur.startRy else cur.endRy
                        session.sendMouseLeft(rx, ry, down = false)
                        textSelectionOverlay = RdpSelectionGestureHelper.normalizeSelectionOrder(
                            cur.copy(activeDraggingHandle = false, isSingleWordOrigin = false),
                            lineTolerancePx = 22f * density.density
                        )
                    }
                }
            )

            // Floating Copy / Cut / Paste / Select All action bar (hides while dragging handles or when keyboard strip is open)
            if (!sel.activeDraggingHandle && !hostImeOpen) {
                val barW = with(density) { 244.dp.toPx() }
                val barH = with(density) { 30.dp.toPx() }
                val midX = (sel.startViewX + sel.endViewX) / 2f
                val topY = minOf(sel.startViewY, sel.endViewY) - animatedImeShiftPx
                val (bx, by) = RdpSelectionGestureHelper.computeFloatingBarOffsetPx(
                    anchorScreenX = midX,
                    anchorScreenY = topY,
                    viewportW = viewportW,
                    viewportH = viewportH,
                    barWidthPx = barW,
                    barHeightPx = barH,
                    density = density.density
                )
                RdpFloatingSelectionActionBar(
                    offsetX = bx,
                    offsetY = by,
                    onCopy = {
                        session.sendSpecialKey("Ctrl+C")
                        textSelectionOverlay = null
                    },
                    onCut = {
                        session.sendSpecialKey("Ctrl+X")
                        textSelectionOverlay = null
                    },
                    onPaste = {
                        session.sendSpecialKey("Ctrl+V")
                        textSelectionOverlay = null
                    },
                    onSelectAll = {
                        session.sendSpecialKey("Ctrl+A")
                        textSelectionOverlay = sel.copy(showHandles = false)
                    },
                    onDismiss = { textSelectionOverlay = null },
                    modifier = Modifier.align(Alignment.TopStart)
                )
            }
        }

        // 2. Unified DUO / RDP Control HUD (1:1 identical to DUO Control HUD!)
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

        if (!externalProjectionActive) {
        if (hudCollapsed) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 12.dp)
            ) {
                toggleDot()
            }
        } else {
            val isPortraitHud = LocalConfiguration.current.let {
                it.screenWidthDp < 520 || it.screenHeightDp > it.screenWidthDp
            }
            val rdpTelemetry = buildString {
                if (rdpState.fps > 0) append("${rdpState.fps}fps")
                if (rdpState.netStats.isNotBlank()) {
                    if (isNotEmpty()) append(" · ")
                    append(rdpState.netStats)
                }
            }.ifBlank { rdpState.deviceName }
            DuoUnifiedControlToolbar(
                isPortraitHud = isPortraitHud,
                protocolLabel = "RDP",
                canSwitchToRdp = true,
                telemetryText = rdpTelemetry,
                viewOnlyLocked = viewOnlyLocked,
                rotatedActive = orientationOverride == 2,
                activeResPresetId = activeResPresetId,
                recommendedResPresetId = recommendedResPresetId,
                activeInputMode = inputMode,
                keyboardOpen = hostImeOpen,
                primaryFocusRequester = hudPrimaryFocus,
                toggleDot = toggleDot,
                onSwitchProtocol = { proto ->
                    if (proto == "duo") {
                        hostImeOpen = false
                        onSwitchToDuo()
                    }
                },
                onToggleLock = {
                    viewOnlyLocked = !viewOnlyLocked
                    if (!viewOnlyLocked) {
                        lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                    }
                },
                onToggleRotate = { toggleRotation() },
                onSelectResolution = { opt ->
                    activeResPresetId = opt.id
                    val isPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                    session.setResolutionPreset(opt.id, isPortrait = isPortrait)
                },
                onCycleInputMode = {
                    val idx = DUO_UNIFIED_INPUT_MODES.indexOfFirst { it.first == inputMode }
                    inputMode = DUO_UNIFIED_INPUT_MODES[(idx + 1) % DUO_UNIFIED_INPUT_MODES.size].first
                },
                onToggleKeyboard = {
                    hostImeOpen = !hostImeOpen
                    if (hostImeOpen) {
                        session.queryWindowsImeFocusNow(forceSync = true)
                        if (isPortraitScreen && touchpadSettings.portraitAutoZoomInput) {
                            lockedZoom = 1f; lockedPanX = 0f; lockedPanY = 0f
                            portraitAutoZoomActive = true
                        }
                    } else {
                        portraitAutoZoomActive = false
                    }
                },
                onMinimizeOrExit = {
                    hostImeOpen = false
                    onClose()
                },
                modifier = Modifier.align(if (isPortraitHud) Alignment.TopCenter else Alignment.TopEnd)
            )
        }
        } // end if (!externalProjectionActive)

        // 3. Native Windows Virtual Keyboard built directly inside DUO (always used when target is Windows!)
        AnimatedVisibility(
            visible = hostImeOpen && rdpState.connected && !viewOnlyLocked,
            enter = slideInVertically(animationSpec = tween(170)) { it } + fadeIn(tween(130)),
            exit = slideOutVertically(animationSpec = tween(150)) { it } + fadeOut(tween(110)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            DuoWindowsVirtualKeyboard(
                onSendCombo = { _, _, vk, c, a, s, m ->
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendWindowsShortcutCombo(vk, ctrl = c, alt = a, shift = s, meta = m)
                },
                onSendText = { txt ->
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendTextDelta(0, txt)
                },
                onEnterSubmitted = {
                    // When user finishes typing in Portrait orientation and presses Enter, auto-zoom back to full screen!
                    portraitAutoZoomActive = false
                },
                onSelectAll = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendSpecialKey("Ctrl+A")
                },
                onCopy = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendSpecialKey("Ctrl+C")
                },
                onCut = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendSpecialKey("Ctrl+X")
                },
                onPaste = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    textSelectionOverlay = null
                    session.sendSpecialKey("Ctrl+V")
                },
                onUndo = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    session.sendSpecialKey("Ctrl+Z")
                },
                onRedo = {
                    lastVirtualKeyMs = System.currentTimeMillis()
                    session.sendSpecialKey("Ctrl+Y")
                },
                onClose = { hostImeOpen = false },
                autoShowHideKeyboard = inputAssistEnabled,
                onToggleAutoShowHideKeyboard = onToggleInputAssist,
                onHeightChangedPx = { h -> if (h > 0) winKbHeightPx = h.toFloat() }
            )
        }

        // 5. Initial Connecting Overlay (ONLY before the first frame arrives!)
        // When returning from multitasking with an already-rendered/controllable desktop, NEVER cover the screen
        // with a blocking reconnect modal — show at most a tiny non-blocking top pill only if truly stalled.
        val hasDesktopFrame = session.hasRenderedDesktop()
        if (rdpState.connecting && !rdpState.connected && !hasDesktopFrame && !rdpState.needsAuthPrompt) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xC80A0A0D)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .padding(24.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF15151A))
                        .border(1.dp, Color(0x44EA6526), RoundedCornerShape(22.dp))
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        color = DuoColors.Accent,
                        strokeWidth = 3.dp,
                        modifier = Modifier.size(34.dp)
                    )
                    Text(
                        text = "Đang kết nối Windows Remote Desktop...",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "${rdpState.deviceName} · ${rdpState.modeLabel}" +
                            if (rdpState.h264Enabled) " · AVC420/H.264" else "",
                        fontSize = 11.5.sp,
                        color = Color(0xFFA7A39D)
                    )
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Text("Hủy", color = Color.White, fontSize = 12.sp)
                    }
                }
            }
        } else if (rdpState.reconnecting && !rdpState.needsAuthPrompt) {
            // Non-blocking compact pill: user can keep controlling immediately if session is alive
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp)
                    .clip(CircleShape)
                    .background(Color(0xDD15151A))
                    .border(1.dp, Color(0x66EA6526), CircleShape)
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    color = DuoColors.Accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Đang đồng bộ lại RDP...",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
        }

        // 6. Error / Disconnected Overlay inside DUO
        if (!rdpState.connected && !rdpState.connecting && !rdpState.needsAuthPrompt && !rdpState.errorMessage.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xD90A0A0D)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.88f)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF15151A))
                        .border(1.dp, Color(0x55EA6526), RoundedCornerShape(22.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "Windows Remote Desktop (RDP)",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = rdpState.errorMessage ?: "",
                        fontSize = 12.5.sp,
                        color = Color.White
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { session.retryConnect() },
                            modifier = Modifier.weight(1f).duoFocusRing(CircleShape, Color.White),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = DuoColors.Accent,
                                contentColor = DuoColors.OnAccent
                            )
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Kết nối lại", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { session.promptPasswordChange() },
                            modifier = Modifier.weight(1f).duoFocusRing(CircleShape),
                            shape = CircleShape
                        ) {
                            Text("Nhập mật khẩu", fontSize = 11.5.sp, color = Color.White)
                        }
                    }
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Text("Quay về DUO", fontSize = 12.sp, color = Color(0xFFA7A39D))
                    }
                }
            }
        }

        // 7. In-DUO Windows Account Credential Prompt (only shown if PC asks for Windows password)
        if (rdpState.needsAuthPrompt) {
            EmbeddedRdpAuthDialog(
                deviceName = rdpState.deviceName,
                initialUsername = rdpState.username.ifBlank { "ADMIN" },
                authPromptHint = rdpState.authPromptHint,
                onCancel = { session.cancelAuthPrompt() },
                onSubmit = { user, pass, rem -> session.submitAuthCredentials(user, pass, rem) }
            )
        }

        if (showKbTouchpadSettingsDialog) {
            DuoKeyboardAndTouchpadSettingsDialog(
                onDismiss = { showKbTouchpadSettingsDialog = false },
                autoShowHideKeyboard = inputAssistEnabled,
                onToggleAutoShowHideKeyboard = onToggleInputAssist,
                onWindowsVoiceTyping = {
                    session.sendWindowsShortcutCombo(0x48, meta = true)
                },
                onSendPresetCombo = { _, _, vk, ctrl, alt, shift, meta ->
                    session.sendWindowsShortcutCombo(vk, ctrl = ctrl, alt = alt, shift = shift, meta = meta)
                }
            )
        }
    }
}

@Composable
internal fun RdpZoomResetBadge(
    zoomScale: Float,
    isAutoPortrait: Boolean,
    onReset: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xDC141418))
            .border(1.dp, DuoColors.Accent.copy(alpha = 0.65f), CircleShape)
            .duoInteractive(CircleShape) { onReset() }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(
            text = String.format(java.util.Locale.US, "%.1f×", zoomScale) + if (isAutoPortrait) " · Thu nhỏ" else " · 100%",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
        Icon(
            imageVector = Icons.Default.Close,
            contentDescription = "Về 100%",
            tint = DuoColors.Accent,
            modifier = Modifier.size(13.dp)
        )
    }
}

@Composable
private fun EmbeddedRdpAuthDialog(
    deviceName: String,
    initialUsername: String,
    authPromptHint: String,
    onCancel: () -> Unit,
    onSubmit: (username: String, password: String, rememberCred: Boolean) -> Unit
) {
    var userDraft by remember(initialUsername) { mutableStateOf(initialUsername) }
    var passDraft by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var rememberCred by remember { mutableStateOf(true) }
    var editingUser by remember { mutableStateOf(false) }
    var editingPass by remember { mutableStateOf(false) }

    val userFocus = remember { FocusRequester() }
    val passFocus = remember { FocusRequester() }
    val eyeFocus = remember { FocusRequester() }
    val rememberFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val loginFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(90L)
        runCatching { passFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xDC08080B)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF17171D))
                .border(1.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Đăng nhập Windows ($deviceName)",
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.Accent
            )
            Text(
                text = authPromptHint.ifBlank {
                    "Nhập tài khoản & mật khẩu Windows (để trống nếu PC không đặt mật khẩu)."
                },
                fontSize = 11.5.sp,
                color = Color(0xFFB5B0A6)
            )
            DuoDpadOutlinedTextField(
                value = userDraft,
                onValueChange = { userDraft = it },
                modifier = Modifier.fillMaxWidth(),
                focusRequester = userFocus,
                down = passFocus,
                editing = editingUser,
                onEditingChange = { editingUser = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(
                    onNext = {
                        editingUser = false
                        editingPass = true
                    }
                ),
                onEnterWhileEditing = {
                    editingUser = false
                    editingPass = true
                },
                label = { Text("Tài khoản Windows", fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DuoColors.Accent,
                    unfocusedBorderColor = Color(0xFF3A3A44),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                )
            )
            DuoDpadOutlinedTextField(
                value = passDraft,
                onValueChange = { passDraft = it },
                modifier = Modifier.fillMaxWidth(),
                focusRequester = passFocus,
                up = userFocus,
                down = rememberFocus,
                right = eyeFocus,
                editing = editingPass,
                onEditingChange = { editingPass = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        editingPass = false
                        onSubmit(userDraft, passDraft, rememberCred)
                    }
                ),
                onEnterWhileEditing = {
                    editingPass = false
                    onSubmit(userDraft, passDraft, rememberCred)
                },
                label = { Text("Mật khẩu Windows", fontSize = 12.sp) },
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(
                        onClick = { showPass = !showPass },
                        modifier = Modifier
                            .focusRequester(eyeFocus)
                            .focusProperties {
                                up = userFocus
                                down = rememberFocus
                                left = passFocus
                            }
                            .duoFocusRing(CircleShape)
                    ) {
                        Icon(
                            if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = null,
                            tint = Color(0xFFA7A39D)
                        )
                    }
                },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DuoColors.Accent,
                    unfocusedBorderColor = Color(0xFF3A3A44),
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White
                )
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .focusRequester(rememberFocus)
                    .focusProperties {
                        up = passFocus
                        down = loginFocus
                    }
                    .duoInteractive(RoundedCornerShape(8.dp)) { rememberCred = !rememberCred }
            ) {
                Checkbox(
                    checked = rememberCred,
                    onCheckedChange = null,
                    colors = CheckboxDefaults.colors(
                        checkedColor = DuoColors.Accent,
                        checkmarkColor = DuoColors.OnAccent
                    )
                )
                Spacer(Modifier.width(6.dp))
                Text("Tự động đăng nhập cho máy này (nhớ & đồng bộ)", fontSize = 12.sp, color = Color.White)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(cancelFocus)
                        .focusProperties {
                            up = rememberFocus
                            right = loginFocus
                        }
                        .duoFocusRing(CircleShape),
                    shape = CircleShape
                ) {
                    Text("Hủy", color = Color(0xFFA7A39D), fontSize = 12.sp)
                }
                Button(
                    onClick = { onSubmit(userDraft, passDraft, rememberCred) },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(loginFocus)
                        .focusProperties {
                            up = rememberFocus
                            left = cancelFocus
                        }
                        .duoFocusRing(CircleShape, Color.White),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuoColors.Accent,
                        contentColor = DuoColors.OnAccent
                    )
                ) {
                    Text("Đăng nhập", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
