package com.duo.remote.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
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

        private val MEDIA_SESSION_KEYCODES = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_HEADSETHOOK
        )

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

        @Volatile
        var onForwardForegroundDpad: ((Int) -> Boolean)? = null

        @Volatile
        var onHardwareLearnKeyCaptured: ((Int) -> Boolean)? = null

        @Volatile
        var onCustomSlotKeyPressed: ((String) -> Unit)? = null

        @Volatile
        var onAdjustBrightnessFallback: ((Int) -> Unit)? = null

        @Volatile
        var onToggleAutoRotateFallback: (() -> Unit)? = null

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
    private var recentsModeActive = false
    private var recentsOpenedAtMs = 0L
    private val undoTextHistory = java.util.ArrayDeque<String>()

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
        if (recentsModeActive && event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (System.currentTimeMillis() - recentsOpenedAtMs > 550L) {
                val pkg = event.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
                val stillInRecents = pkg.contains("systemui") || pkg.contains("launcher") || pkg.contains("recents") || pkg.contains("miui.home")
                if (pkg.isNotEmpty() && !stillInRecents) {
                    recentsModeActive = false
                }
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.action == KeyEvent.ACTION_DOWN) {
            val cb = onHardwareLearnKeyCaptured
            if (cb != null && cb.invoke(event.keyCode)) {
                return true
            }
        }
        return super.onKeyEvent(event)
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

    fun updateKvmCursor(visible: Boolean, nx: Float, ny: Float, scale: Float = 1f, shape: String = "crosshair") {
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
                    v.setPointer(true, px, py, scale, shape)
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
                    v.setPointer(true, px, py, scale, shape)
                    v.invalidate()
                }
            }
            mainHandler.postDelayed(hideKvmCursorRunnable, 120_000L)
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
                "back" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                "home" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                "recents" -> {
                    recentsOpenedAtMs = System.currentTimeMillis()
                    recentsModeActive = performGlobalAction(GLOBAL_ACTION_RECENTS)
                    recentsModeActive
                }
                "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                "take_screenshot" -> {
                    takeSystemScreenshot()
                    true
                }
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
            pushUndoSnapshot(current)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
            }
            focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }
    }

    private fun pushUndoSnapshot(text: String) {
        if (undoTextHistory.peekLast() != text) {
            undoTextHistory.addLast(text)
            while (undoTextHistory.size > 30) undoTextHistory.removeFirst()
        }
    }

    fun handleSpecialKey(key: String) {
        mainHandler.post {
            when (key) {
                "Back", "Escape" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                "EscapeHomeOrRecentsClose" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        dismissSelectedRecentsApp()
                    } else {
                        recentsModeActive = false
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                }
                "RecentsOpen" -> {
                    recentsOpenedAtMs = System.currentTimeMillis()
                    recentsModeActive = performGlobalAction(GLOBAL_ACTION_RECENTS)
                    if (recentsModeActive) {
                        showFeedbackToast("Đa nhiệm: ← / → chọn · Enter mở · Esc tắt app")
                    }
                }
                "Backspace" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
                    val current = if (isHint) "" else (focused.text?.toString() ?: "")
                    if (current.isNotEmpty()) {
                        pushUndoSnapshot(current)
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
                    if (isRecentsOverlayLikelyOpen()) {
                        openSelectedRecentsApp()
                    } else {
                        handleDpadCenterAction()
                    }
                }
                "Space" -> handleTextInput(" ")
                "Tab" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    focused?.focusSearch(View.FOCUS_FORWARD)?.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                }
                "Delete" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
                    val current = if (isHint) "" else (focused.text?.toString() ?: "")
                    if (current.isNotEmpty()) {
                        pushUndoSnapshot(current)
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                current.dropLast(1)
                            )
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                }
                "Copy" -> {
                    val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    node?.performAction(AccessibilityNodeInfo.ACTION_COPY)
                    showFeedbackToast("Đã sao chép (Ctrl+C)")
                }
                "Paste" -> {
                    val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (node != null) {
                        val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
                        pushUndoSnapshot(if (isHint) "" else (node.text?.toString() ?: ""))
                        node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    }
                }
                "Cut" -> {
                    val node = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    if (node != null) {
                        val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
                        pushUndoSnapshot(if (isHint) "" else (node.text?.toString() ?: ""))
                        node.performAction(AccessibilityNodeInfo.ACTION_CUT)
                    }
                    showFeedbackToast("Đã cắt (Ctrl+X)")
                }
                "Undo" -> performUndoAction()
                "Save" -> clickActionButtonByLabel(listOf("save", "lưu", "done", "xong"), "Lưu (Ctrl+S)")
                "New" -> clickActionButtonByLabel(listOf("new", "create", "tạo", "thêm", "add"), "Tạo mới (Ctrl+N)")
                "OpenFile", "OpenFilesManager" -> openFileManagerOrDownloads()
                "Print" -> triggerPrintOrShare()
                "OpenSettings" -> openAndroidSettings()
                "CloseCurrentApp" -> closeCurrentForegroundApp()
                "SelectAll" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return@post
                    val len = focused.text?.length ?: 0
                    val args = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
                }
                "Home" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                "DPadUp", "ArrowUp" -> performDpadMove(View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_UP, 0f, 1f)
                "DPadDown", "ArrowDown" -> performDpadMove(View.FOCUS_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0f, -1f)
                "DPadLeft", "ArrowLeft" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        navigateRecentsHorizontal(moveLeft = true)
                    } else {
                        performDpadMove(View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, 1f, 0f)
                    }
                }
                "DPadRight", "ArrowRight" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        navigateRecentsHorizontal(moveLeft = false)
                    } else {
                        performDpadMove(View.FOCUS_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, -1f, 0f)
                    }
                }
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
                "MicMuteToggle" -> toggleMicMute()
                "BrightnessDown" -> adjustScreenBrightness(-28)
                "BrightnessUp" -> adjustScreenBrightness(28)
                "ToggleAutoRotate" -> toggleAutoRotate()
                "TakeScreenshot" -> takeSystemScreenshot()
                "VoiceAssist" -> launchVoiceAssistant()
                "MediaPlayPause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "MediaStop" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP)
                "MediaNext" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                "MediaPrevious" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "MediaRewind" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_REWIND)
                "MediaFastForward" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                "F8", "F9", "F10", "F11", "F12" -> onCustomSlotKeyPressed?.invoke(key)
            }
        }
    }

    private fun isRecentsOverlayLikelyOpen(): Boolean {
        if (!recentsModeActive) return false
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
        if (pkg.isNotEmpty() && !pkg.contains("systemui") && !pkg.contains("launcher") && !pkg.contains("recents") && !pkg.contains("miui.home")) {
            if (System.currentTimeMillis() - recentsOpenedAtMs > 550L) {
                recentsModeActive = false
                return false
            }
        }
        return true
    }

    private fun navigateRecentsHorizontal(moveLeft: Boolean) {
        val (w, h) = screenSize()
        val startX = if (moveLeft) w * 0.24f else w * 0.76f
        val endX = if (moveLeft) w * 0.76f else w * 0.24f
        val py = h * 0.48f
        val path = Path().apply {
            moveTo(startX, py)
            lineTo(endX, py)
        }
        dispatchOneShotPath(path, 160L)
    }

    private fun openSelectedRecentsApp() {
        recentsModeActive = false
        val a11y = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (a11y != null && a11y.isClickable && a11y.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        val (w, h) = screenSize()
        val px = w * 0.50f
        val py = h * 0.50f
        val path = Path().apply {
            moveTo(px, py)
            lineTo(px + 2f, py + 2f)
        }
        dispatchOneShotPath(path, 55L)
    }

    private fun dismissSelectedRecentsApp() {
        val root = rootInActiveWindow
        val closeBtn = findClickableByLabels(root, listOf("close", "dismiss", "xóa", "đóng", "clear"))
        if (closeBtn != null && closeBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast("Đã đóng ứng dụng")
            return
        }
        val (w, h) = screenSize()
        val px = w * 0.50f
        val path = Path().apply {
            moveTo(px, h * 0.58f)
            lineTo(px, h * 0.08f)
        }
        dispatchOneShotPath(path, 130L)
        showFeedbackToast("Đã tắt ứng dụng đang chọn")
    }

    private fun performUndoAction() {
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && undoTextHistory.isNotEmpty()) {
            val prev = undoTextHistory.removeLast()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prev)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                showFeedbackToast("Đã hoàn tác (Ctrl+Z)")
                return
            }
        }
        showFeedbackToast("Hoàn tác (Ctrl+Z)")
    }

    private fun findClickableByLabels(node: AccessibilityNodeInfo?, labels: List<String>, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 12) return null
        val txt = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).lowercase(java.util.Locale.ROOT)
        if (node.isVisibleToUser && node.isEnabled && node.isClickable && labels.any { txt.contains(it) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val hit = findClickableByLabels(node.getChild(i), labels, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun clickActionButtonByLabel(labels: List<String>, fallbackToast: String) {
        val hit = findClickableByLabels(rootInActiveWindow, labels)
        if (hit != null && hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast(fallbackToast)
            return
        }
        showFeedbackToast(fallbackToast)
    }

    private fun openFileManagerOrDownloads() {
        val candidates = listOf(
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (i in candidates) {
            if (runCatching { startActivity(i) }.isSuccess) return
        }
        showFeedbackToast("Quản lý tệp")
    }

    private fun openAndroidSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            showFeedbackToast("Không mở được Cài đặt")
        }
    }

    private fun triggerPrintOrShare() {
        val hit = findClickableByLabels(rootInActiveWindow, listOf("print", "in ", "share", "chia sẻ"))
        if (hit != null && hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast("Đã mở lệnh In (Ctrl+P)")
            return
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_PRINT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        showFeedbackToast("In (Ctrl+P)")
    }

    private fun closeCurrentForegroundApp() {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
        val isHome = pkg.contains("launcher") || pkg.contains("launchpad") || pkg.contains("miui.home")
        if (isHome) {
            showFeedbackToast("Đang ở màn hình chính")
            return
        }
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        mainHandler.postDelayed({
            val (w, h) = screenSize()
            val px = w * 0.50f
            val path = Path().apply {
                moveTo(px, h * 0.58f)
                lineTo(px, h * 0.08f)
            }
            dispatchOneShotPath(path, 130L)
            mainHandler.postDelayed({
                recentsModeActive = false
                performGlobalAction(GLOBAL_ACTION_HOME)
                showFeedbackToast("Đã đóng ứng dụng hiện tại (Alt+F4)")
            }, 260L)
        }, 320L)
    }

    fun showFeedbackToast(msg: String) {
        mainHandler.post {
            runCatching { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private fun performDpadMove(focusDir: Int, keyCode: Int, scrollDx: Float, scrollDy: Float) {
        if (suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(keyCode) == true) {
            return
        }
        val cur = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (cur != null) {
            val next = cur.focusSearch(focusDir)
            if (next != null) {
                next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                next.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                return
            }
        }
        val root = rootInActiveWindow
        if (cur == null && root != null) {
            val first = findFirstFocusableNode(root)
            if (first != null) {
                first.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                first.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                return
            }
        }
        handleScroll(scrollDx, scrollDy, lastCursorNx, lastCursorNy)
    }

    private fun findFirstFocusableNode(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 10) return null
        if (node.isVisibleToUser && node.isEnabled && (node.isFocusable || node.isClickable)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val hit = findFirstFocusableNode(child, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun handleDpadCenterAction() {
        if (suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(KeyEvent.KEYCODE_DPAD_CENTER) == true) {
            return
        }
        val inputFocused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val a11yFocused = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        val target = a11yFocused ?: inputFocused
        if (target != null) {
            if (target.isEditable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                return
            }
            if (target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return
            }
        }
        val (w, h) = screenSize()
        val px = (lastCursorNx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
        val py = (lastCursorNy.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))
        val path = Path().apply {
            moveTo(px, py)
            lineTo((px + 1f).coerceAtMost(w - 2f), (py + 1f).coerceAtMost(h - 2f))
        }
        dispatchOneShotPath(path, 55L)
    }

    fun dispatchAndroidKeyCode(keyCode: Int) {
        mainHandler.post {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                KeyEvent.KEYCODE_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                KeyEvent.KEYCODE_APP_SWITCH -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                KeyEvent.KEYCODE_NOTIFICATION -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                KeyEvent.KEYCODE_POWER -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                KeyEvent.KEYCODE_DPAD_UP -> performDpadMove(View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_UP, 0f, 1f)
                KeyEvent.KEYCODE_DPAD_DOWN -> performDpadMove(View.FOCUS_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0f, -1f)
                KeyEvent.KEYCODE_DPAD_LEFT -> performDpadMove(View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, 1f, 0f)
                KeyEvent.KEYCODE_DPAD_RIGHT -> performDpadMove(View.FOCUS_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, -1f, 0f)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> handleDpadCenterAction()
                KeyEvent.KEYCODE_VOLUME_UP -> handleSpecialKey("VolumeUp")
                KeyEvent.KEYCODE_VOLUME_DOWN -> handleSpecialKey("VolumeDown")
                KeyEvent.KEYCODE_VOLUME_MUTE -> handleSpecialKey("VolumeMute")
                KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> launchVoiceAssistant()
                else -> {
                    if (keyCode in MEDIA_SESSION_KEYCODES) {
                        dispatchMediaKey(keyCode)
                    } else if (!(suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(keyCode) == true)) {
                        showFeedbackToast("Đã chạy phím ${KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")}")
                    }
                }
            }
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun launchVoiceAssistant() {
        val primary = Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(primary) }.isSuccess) return
        val search = Intent(RecognizerIntent.ACTION_WEB_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(search) }.isSuccess) return
        dispatchMediaKey(KeyEvent.KEYCODE_VOICE_ASSIST)
        showFeedbackToast("Trợ lý giọng nói")
    }

    private fun toggleMicMute() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val nextMute = !am.isMicrophoneMute
        am.isMicrophoneMute = nextMute
        showFeedbackToast(if (nextMute) "Mic: Đã tắt" else "Mic: Đã bật")
    }

    private fun adjustScreenBrightness(delta: Int) {
        if (Settings.System.canWrite(this)) {
            runCatching {
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                val cur = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                val next = (cur + delta).coerceIn(15, 255)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
                val pct = ((next / 255f) * 100f).toInt().coerceIn(5, 100)
                showFeedbackToast("Độ sáng: $pct%")
                return
            }
        }
        onAdjustBrightnessFallback?.invoke(delta)
    }

    private fun toggleAutoRotate() {
        if (Settings.System.canWrite(this)) {
            runCatching {
                val cur = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                val next = if (cur == 0) 1 else 0
                Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, next)
                showFeedbackToast(if (next == 1) "Xoay màn hình: Tự động" else "Xoay màn hình: Đã khóa")
                return
            }
        }
        onToggleAutoRotateFallback?.invoke()
    }

    private fun takeSystemScreenshot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            if (ok) {
                showFeedbackToast("Đã chụp ảnh màn hình")
                return
            }
        }
        showFeedbackToast("Thiết bị không hỗ trợ chụp ảnh qua Accessibility")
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
