package com.duo.remote.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.media.AudioManager
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.hypot

class DuoAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: DuoAccessibilityService? = null
            private set

        private val _enabled = MutableStateFlow(false)
        val isServiceEnabled: StateFlow<Boolean> = _enabled.asStateFlow()
    }

    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private val activePoints = mutableListOf<Pair<Float, Float>>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _enabled.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Event-driven updates not needed; commands arrive over low-latency WebSocket
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) instance = null
        _enabled.value = false
    }

    private fun screenSize(): Pair<Float, Float> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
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
        val (w, h) = screenSize()
        val px = (nx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(0f, w - 1f)
        val py = (ny.coerceIn(0f, 1f) * (h - 1f)).coerceIn(0f, h - 1f)

        when (action) {
            "down" -> {
                downX = px
                downY = py
                downTimeMs = System.currentTimeMillis()
                synchronized(activePoints) {
                    activePoints.clear()
                    activePoints.add(px to py)
                }
            }
            "move" -> {
                synchronized(activePoints) {
                    val last = activePoints.lastOrNull()
                    if (last == null || hypot((px - last.first).toDouble(), (py - last.second).toDouble()) >= 4.0) {
                        activePoints.add(px to py)
                    }
                }
            }
            "up", "cancel" -> {
                val pointsCopy = synchronized(activePoints) {
                    activePoints.add(px to py)
                    activePoints.toList().also { activePoints.clear() }
                }
                val elapsed = (System.currentTimeMillis() - downTimeMs).coerceIn(35L, 900L)
                val dist = hypot((px - downX).toDouble(), (py - downY).toDouble())

                val path = Path()
                if (dist < 14.0 || pointsCopy.size <= 1) {
                    path.moveTo(downX, downY)
                    val tapDuration = if (elapsed > 380L) elapsed else 45L
                    dispatchPath(path, tapDuration)
                } else {
                    path.moveTo(pointsCopy.first().first, pointsCopy.first().second)
                    // Downsample cleanly if path has many points
                    val step = (pointsCopy.size / 24).coerceAtLeast(1)
                    var i = step
                    while (i < pointsCopy.size - 1) {
                        path.lineTo(pointsCopy[i].first, pointsCopy[i].second)
                        i += step
                    }
                    path.lineTo(pointsCopy.last().first, pointsCopy.last().second)
                    dispatchPath(path, elapsed.coerceIn(60L, 600L))
                }
            }
        }
    }

    fun handleScroll(dy: Float, nx: Float, ny: Float) {
        val (w, h) = screenSize()
        val cx = (nx.coerceIn(0.1f, 0.9f) * w)
        val cy = (ny.coerceIn(0.15f, 0.85f) * h)
        val deltaPx = (h * 0.18f) * if (dy >= 0) 1f else -1f
        val endY = (cy + deltaPx).coerceIn(20f, h - 20f)
        val path = Path().apply {
            moveTo(cx, cy)
            lineTo(cx, endY)
        }
        dispatchPath(path, 120L)
    }

    fun handleSystemAction(action: String) {
        when (action) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
            "volume_up" -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            }
            "volume_down" -> {
                val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            }
        }
    }

    fun handleTextInput(text: String) {
        if (text.isEmpty()) return
        val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        val current = focused.text?.toString() ?: ""
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, current + text)
        }
        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun handleSpecialKey(key: String) {
        when (key) {
            "Backspace" -> {
                val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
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
                if (focused != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    focused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                }
            }
            "Escape" -> performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun dispatchPath(path: Path, durationMs: Long) {
        runCatching {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(25L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }
}
