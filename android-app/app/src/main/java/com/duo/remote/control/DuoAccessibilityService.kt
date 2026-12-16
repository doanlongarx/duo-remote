package com.duo.remote.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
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
        if (instance === this) instance = null
        _enabled.value = false
        Log.i(TAG, "DuoAccessibilityService destroyed")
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
            val current = focused.text?.toString() ?: ""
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
                    val current = focused.text?.toString() ?: ""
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
                "Enter" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (focused != null) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                        } else {
                            focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                        }
                    }
                }
                "Escape" -> performGlobalAction(GLOBAL_ACTION_BACK)
                "Home" -> performGlobalAction(GLOBAL_ACTION_HOME)
                "ArrowUp" -> handleScroll(0f, 1f, 0.5f, 0.5f)
                "ArrowDown" -> handleScroll(0f, -1f, 0.5f, 0.5f)
                "ArrowLeft" -> handleScroll(1f, 0f, 0.5f, 0.5f)
                "ArrowRight" -> handleScroll(-1f, 0f, 0.5f, 0.5f)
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
