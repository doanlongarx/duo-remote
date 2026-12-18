package com.duo.remote.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Rock-Solid Android Remote Touch, Live Continuous Drag/Swipe, Long-Press, Scroll, Key & Nav Service.
 *
 * - Runs all Accessibility API calls safely on the Main Looper.
 * - Normal clicks (< 420ms) always dispatch as crisp one-shot taps with explicit non-zero segment.
 * - Live mouse drags use API 26+ continuous strokes (`willContinue` / `continueStroke`) with exact
 *   endpoint tracking (`strokeLastX/Y == exact Path end`) so Android 9 never rejects continuations.
 * - Automatic one-shot fallback if a continuous stroke is ever cancelled mid-gesture.
 */
class DuoAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "DuoAccessibility"
        private const val LONG_PRESS_START_MS = 420L

        @Volatile
        var instance: DuoAccessibilityService? = null
            private set

        @Volatile
        var isOverlayAttached: Boolean = false
            private set

        @Volatile
        var suppressOverlayWhileAppForeground: Boolean = false
            private set

        fun setAppForeground(inForeground: Boolean) {
            suppressOverlayWhileAppForeground = inForeground
            if (inForeground) {
                instance?.hideOverlayNow()
            }
        }

        private val _enabled = MutableStateFlow(false)
        val isServiceEnabled: StateFlow<Boolean> = _enabled.asStateFlow()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // Active pointer & continuous-stroke state (Main Looper thread only)
    private var pointerDown = false
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var latestX = 0f
    private var latestY = 0f
    private var strokeLastX = 0f
    private var strokeLastY = 0f
    private var screenW = 1920f
    private var screenH = 1080f
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var strokeInFlight = false
    private var pendingRelease = false
    private var continuousWasCancelled = false
    private val activePoints = mutableListOf<Pair<Float, Float>>()

    // Floating KVM Hardware/Software Pointer Overlay (full-screen MATCH_PARENT TYPE_ACCESSIBILITY_OVERLAY -> zero WindowManager relayout stutter!)
    private var cursorView: KvmPointerView? = null
    private var lastCursorNx = 0.5f
    private var lastCursorNy = 0.5f
    private val hideKvmCursorRunnable = Runnable { removeKvmCursorView() }

    private class KvmPointerView(context: Context) : View(context) {
        private val dm = context.resources.displayMetrics
        private val density = dm.density
        private var showPointer = false
        private var curX = -1000f
        private var curY = -1000f
        private var curScale = 1f
        private val arrowPath = Path()

        init {
            setWillNotDraw(false)
        }

        private val outerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(216, 0, 0, 0)
            style = Paint.Style.STROKE
            strokeWidth = 3.0f * density
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val innerOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * density
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }
        private val tipOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D95D24")
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
        }

        fun setPointer(visible: Boolean, x: Float, y: Float, scale: Float = 1f) {
            showPointer = visible
            curX = x
            curY = y
            curScale = scale.coerceIn(0.55f, 1.85f)
            postInvalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            postInvalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (!showPointer) return
            val wPx = (if (width > 0) width else dm.widthPixels).toFloat()
            val hPx = (if (height > 0) height else dm.heightPixels).toFloat()
            val diagIn = hypot(
                (wPx / dm.xdpi.coerceAtLeast(72f)).toDouble(),
                (hPx / dm.ydpi.coerceAtLeast(72f)).toDouble()
            ).toFloat().coerceIn(3.5f, 16f)
            val physRatio = (diagIn / 8.5f).coerceIn(0.65f, 1.45f)
            val s = (24f * density * physRatio * curScale).coerceIn(18f * density, 52f * density)

            arrowPath.reset()
            arrowPath.moveTo(0f, 0f)
            arrowPath.lineTo(0f, s)
            arrowPath.lineTo(s * 0.28f, s * 0.74f)
            arrowPath.lineTo(s * 0.48f, s * 1.08f)
            arrowPath.lineTo(s * 0.62f, s * 1.01f)
            arrowPath.lineTo(s * 0.43f, s * 0.68f)
            arrowPath.lineTo(s * 0.74f, s * 0.68f)
            arrowPath.close()

            canvas.save()
            canvas.translate(curX, curY)
            // Hollow transparent interior — ONLY crisp contrast border outlines are drawn!
            canvas.drawPath(arrowPath, outerOutlinePaint)
            canvas.drawPath(arrowPath, innerOutlinePaint)
            canvas.drawCircle(0f, 0f, 2.2f * density, tipOutlinePaint)
            canvas.restore()
        }
    }

    private val longPressStartRunnable = Runnable {
        if (pointerDown && activeStroke == null && !strokeInFlight) {
            beginContinuousStroke(downX, downY, latestX, latestY, 60L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _enabled.value = true
        Log.i(TAG, "DuoAccessibilityService connected and ready")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Commands arrive over low-latency WebSocket
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        mainHandler.removeCallbacksAndMessages(null)
        removeKvmCursorView()
        if (instance === this) instance = null
        _enabled.value = false
        Log.i(TAG, "DuoAccessibilityService destroyed")
    }

    fun hideOverlayNow() {
        mainHandler.post { removeKvmCursorView() }
    }

    fun updateKvmCursor(visible: Boolean, nx: Float, ny: Float, scale: Float = 1f) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideKvmCursorRunnable)
            if (!visible || suppressOverlayWhileAppForeground) {
                removeKvmCursorView()
                return@post
            }
            lastCursorNx = nx.coerceIn(0f, 1f)
            lastCursorNy = ny.coerceIn(0f, 1f)
            val (w, h) = screenSize()
            val px = lastCursorNx * (w - 1f)
            val py = lastCursorNy * (h - 1f)
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager

            if (cursorView == null) {
                runCatching {
                    // Always use TYPE_ACCESSIBILITY_OVERLAY inside AccessibilityService so:
                    // 1) WindowManager accepts AccessibilityService's window token cleanly (no BadTokenException)
                    // 2) Cursor stays visible over ALL apps including Settings / system screens (never hidden by HIDE_NON_SYSTEM_OVERLAY_WINDOWS)
                    val lp = WindowManager.LayoutParams(
                        w.toInt().coerceAtLeast(1),
                        h.toInt().coerceAtLeast(1),
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = 0
                        y = 0
                    }
                    val v = KvmPointerView(this)
                    v.setPointer(true, px, py, scale)
                    wm.addView(v, lp)
                    cursorView = v
                    isOverlayAttached = true
                    v.invalidate()
                }.onFailure {
                    isOverlayAttached = false
                    Log.w(TAG, "Failed to attach KVM cursor overlay: ${it.message}")
                }
            } else {
                cursorView?.let { v ->
                    if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                    v.setPointer(true, px, py, scale)
                    v.invalidate()
                }
            }
            mainHandler.postDelayed(hideKvmCursorRunnable, 12_000L)
        }
    }

    private fun removeKvmCursorView() {
        isOverlayAttached = false
        val v = cursorView ?: return
        cursorView = null
        v.setPointer(false, -1000f, -1000f)
        runCatching {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeViewImmediate(v)
        }
    }

    private fun screenSize(): Pair<Float, Float> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }

    fun handleTouch(action: String, nx: Float, ny: Float) {
        mainHandler.post {
            val (w, h) = screenSize()
            screenW = w
            screenH = h
            val px = (nx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
            val py = (ny.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))

            when (action) {
                "down" -> {
                    mainHandler.removeCallbacks(longPressStartRunnable)
                    if (activeStroke != null && !strokeInFlight) {
                        finishContinuousStroke(strokeLastX, strokeLastY)
                    }
                    pointerDown = true
                    pendingRelease = false
                    continuousWasCancelled = false
                    downX = px
                    downY = py
                    latestX = px
                    latestY = py
                    downTimeMs = System.currentTimeMillis()
                    activePoints.clear()
                    activePoints.add(px to py)
                    mainHandler.postDelayed(longPressStartRunnable, LONG_PRESS_START_MS)
                }

                "move" -> {
                    if (!pointerDown) return@post
                    latestX = px
                    latestY = py
                    val last = activePoints.lastOrNull()
                    if (last == null || hypot((px - last.first).toDouble(), (py - last.second).toDouble()) >= 4.0) {
                        activePoints.add(px to py)
                    }

                    val distFromDown = hypot((px - downX).toDouble(), (py - downY).toDouble())
                    if (activeStroke == null && !strokeInFlight && !continuousWasCancelled && distFromDown >= 12.0) {
                        mainHandler.removeCallbacks(longPressStartRunnable)
                        beginContinuousStroke(downX, downY, px, py, 45L)
                    }
                }

                "up", "cancel" -> {
                    mainHandler.removeCallbacks(longPressStartRunnable)
                    latestX = px
                    latestY = py
                    if (!pointerDown && activeStroke == null) return@post
                    pointerDown = false
                    activePoints.add(px to py)

                    if (activeStroke != null || strokeInFlight) {
                        pendingRelease = true
                        if (!strokeInFlight && activeStroke != null) {
                            finishContinuousStroke(px, py)
                        }
                        return@post
                    }

                    // Either a crisp click/fast flick OR fallback after a cancelled continuous stroke
                    dispatchOneShotFromActivePoints(px, py)
                }
            }
        }
    }

    private fun dispatchOneShotFromActivePoints(endX: Float, endY: Float) {
        val pointsCopy = activePoints.toList()
        activePoints.clear()
        val elapsed = (System.currentTimeMillis() - downTimeMs).coerceIn(45L, 900L)
        val dist = hypot((endX - downX).toDouble(), (endY - downY).toDouble())

        val path = Path()
        if (dist < 14.0 || pointsCopy.size <= 1) {
            val tx = (downX + 1f).coerceAtMost(screenW - 2f)
            val ty = (downY + 1f).coerceAtMost(screenH - 2f)
            path.moveTo(downX, downY)
            path.lineTo(tx, ty)
            val tapDuration = if (elapsed > 380L) elapsed else 55L
            dispatchOneShotPath(path, tapDuration)
        } else {
            path.moveTo(pointsCopy.first().first, pointsCopy.first().second)
            val step = (pointsCopy.size / 24).coerceAtLeast(1)
            var i = step
            while (i < pointsCopy.size - 1) {
                path.lineTo(pointsCopy[i].first, pointsCopy[i].second)
                i += step
            }
            path.lineTo(pointsCopy.last().first, pointsCopy.last().second)
            dispatchOneShotPath(path, elapsed.coerceIn(75L, 480L))
        }
    }

    private fun beginContinuousStroke(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val endX: Float
        val endY: Float
        val path = Path().apply {
            moveTo(x0, y0)
            if (hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()) < 0.5) {
                // Stationary hold: keep exact endpoint identical to start!
                endX = x0
                endY = y0
            } else {
                lineTo(x1, y1)
                endX = x1
                endY = y1
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(30L), true)
        activeStroke = stroke
        // CRITICAL: store exact path end coordinates so continueStroke() matches to 0.0px!
        strokeLastX = endX
        strokeLastY = endY
        strokeInFlight = true
        dispatchContinuousSegment(stroke, isFinal = false)
    }

    private fun continueActiveStroke() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val prev = activeStroke ?: return
        val isFinal = !pointerDown || pendingRelease
        val targetX = latestX
        val targetY = latestY
        val endX: Float
        val endY: Float

        val path = Path().apply {
            moveTo(strokeLastX, strokeLastY)
            if (hypot((targetX - strokeLastX).toDouble(), (targetY - strokeLastY).toDouble()) >= 0.5) {
                lineTo(targetX, targetY)
                endX = targetX
                endY = targetY
            } else {
                // Stationary hold continuation: exact same point, zero drift!
                endX = strokeLastX
                endY = strokeLastY
            }
        }
        val segDur = if (isFinal) 30L else 40L
        val next = runCatching { prev.continueStroke(path, 0L, segDur, !isFinal) }.getOrNull()
        if (next == null) {
            resetStrokeState()
            return
        }
        activeStroke = if (isFinal) null else next
        strokeLastX = endX
        strokeLastY = endY
        strokeInFlight = true
        dispatchContinuousSegment(next, isFinal)
    }

    private fun finishContinuousStroke(endX: Float, endY: Float) {
        latestX = endX
        latestY = endY
        pendingRelease = true
        continueActiveStroke()
    }

    private fun dispatchContinuousSegment(stroke: GestureDescription.StrokeDescription, isFinal: Boolean) {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        mainHandler.post {
                            strokeInFlight = false
                            if (isFinal) {
                                resetStrokeState()
                                activePoints.clear()
                            } else if (activeStroke != null) {
                                continueActiveStroke()
                            }
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        mainHandler.post {
                            Log.w(TAG, "Continuous gesture cancelled (fallback armed)")
                            continuousWasCancelled = true
                            val shouldFallbackNow = !pointerDown && activePoints.isNotEmpty()
                            resetStrokeState()
                            if (shouldFallbackNow) {
                                dispatchOneShotFromActivePoints(latestX, latestY)
                            }
                        }
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)

        if (!ok) {
            Log.w(TAG, "dispatchGesture returned false for continuous segment")
            continuousWasCancelled = true
            resetStrokeState()
        }
    }

    private fun resetStrokeState() {
        activeStroke = null
        strokeInFlight = false
        pendingRelease = false
    }

    fun handleScroll(dx: Float, dy: Float, nx: Float, ny: Float) {
        mainHandler.post {
            val (w, h) = screenSize()
            val cx = (nx.coerceIn(0.12f, 0.88f) * w)
            val cy = (ny.coerceIn(0.15f, 0.85f) * h)
            val deltaX = if (abs(dx) > 0.01f) (w * 0.20f) * if (dx >= 0) 1f else -1f else 0f
            val deltaY = if (abs(dy) > 0.01f) (h * 0.22f) * if (dy >= 0) 1f else -1f else 0f
            if (deltaX == 0f && deltaY == 0f) return@post
            val endX = (cx + deltaX).coerceIn(20f, w - 20f)
            val endY = (cy + deltaY).coerceIn(20f, h - 20f)
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(endX, endY)
            }
            dispatchOneShotPath(path, 140L)
        }
    }

    fun handleSystemAction(action: String) {
        mainHandler.post {
            val ok = when (action) {
                "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                "volume_up" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    true
                }
                "volume_down" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    true
                }
                else -> false
            }
            Log.d(TAG, "System action '$action' -> $ok")
        }
    }

    fun handleTextInput(text: String) {
        if (text.isEmpty()) return
        mainHandler.post {
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
            val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
            val current = if (isHint) "" else (focused.text?.toString() ?: "")
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    fun handleSpecialKey(key: String) {
        mainHandler.post {
            when (key) {
                "Backspace" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
                    val current = if (isHint) "" else (focused.text?.toString() ?: "")
                    if (current.isNotEmpty()) {
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                current.dropLast(1)
                            )
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                }
                "Enter", "DPadCenter" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (focused != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        } else {
                            focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    } else {
                        // Tap at current KVM pointer position when no input field is focused
                        val (w, h) = screenSize()
                        val px = (lastCursorNx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
                        val py = (lastCursorNy.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))
                        val path = Path().apply {
                            moveTo(px, py)
                            lineTo((px + 1f).coerceAtMost(w - 2f), (py + 1f).coerceAtMost(h - 2f))
                        }
                        dispatchOneShotPath(path, 55L)
                    }
                }
                "Space" -> handleTextInput(" ")
                "Tab" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    focused?.focusSearch(View.FOCUS_FORWARD)?.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                }
                "Delete" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val args = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                }
                "Copy" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_COPY)
                "Paste" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                "Cut" -> findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.performAction(AccessibilityNodeInfo.ACTION_CUT)
                "SelectAll" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val len = focused.text?.length ?: 0
                    val args = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
                }
                "Escape" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "Home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "ArrowUp" -> handleScroll(0f, 1f, lastCursorNx, lastCursorNy)
                "ArrowDown" -> handleScroll(0f, -1f, lastCursorNx, lastCursorNy)
                "ArrowLeft" -> handleScroll(1f, 0f, lastCursorNx, lastCursorNy)
                "ArrowRight" -> handleScroll(-1f, 0f, lastCursorNx, lastCursorNy)
                "VolumeUp" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                }
                "VolumeDown" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                }
                "VolumeMute" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                "MediaPlayPause" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
                }
                "MediaNext" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT))
                }
                "MediaPrevious" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                    am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS))
                }
            }
        }
    }

    private fun dispatchOneShotPath(path: Path, durationMs: Long) {
        val ok = runCatching {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(35L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.d(TAG, "One-shot gesture completed")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "One-shot gesture cancelled")
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)
        if (!ok) Log.w(TAG, "dispatchOneShotPath returned false")
    }
}
