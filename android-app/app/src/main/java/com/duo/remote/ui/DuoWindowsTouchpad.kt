package com.duo.remote.ui

import android.content.Context
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Complete Windows 11 Precision Touchpad + Keyboard + External Display Settings model.
 * Mirrors every control in Windows 11 Settings -> Bluetooth & devices -> Touchpad.
 */
data class WindowsTouchpadSettings(
    val enabled: Boolean = true,
    val leaveOnWithMouse: Boolean = true,
    val cursorSpeed: Float = 1.35f,          // 0.5f..3.0f
    val sensitivity: String = "medium",      // "most" | "high" | "medium" | "low"
    val tapSingleClick: Boolean = true,
    val tapTwoFingerRightClick: Boolean = true,
    val tapTwiceDragSelect: Boolean = true,
    val lowerRightCornerRightClick: Boolean = true,
    val twoFingerScroll: Boolean = true,
    val scrollDirection: String = "down_scrolls_up", // "down_scrolls_up" | "down_scrolls_down"
    val pinchToZoom: Boolean = true,
    val threeFingerSwipe: String = "switch_apps",    // "switch_apps" | "switch_desktops" | "audio_volume" | "nothing"
    val threeFingerTap: String = "open_search",      // "open_search" | "middle_click" | "play_pause" | "notifications" | "nothing"
    val fourFingerSwipe: String = "switch_desktops", // "switch_desktops" | "switch_apps" | "audio_volume" | "nothing"
    val fourFingerTap: String = "notifications",     // "notifications" | "open_search" | "play_pause" | "middle_click" | "nothing"
    val autoTouchpadOnExternalDisplay: Boolean = true,
    val compactKeyboardDefault: Boolean = true,
    val portraitAutoZoomInput: Boolean = true
)

object DuoTouchpadPrefs {
    private const val PREF_FILE = "duo_ui_prefs"
    private const val KEY_JSON = "win_touchpad_settings_v1"

    private val _settings = MutableStateFlow(WindowsTouchpadSettings())
    val settings: StateFlow<WindowsTouchpadSettings> = _settings.asStateFlow()
    @Volatile private var loaded = false

    fun ensureLoaded(context: Context): WindowsTouchpadSettings {
        if (loaded) return _settings.value
        synchronized(this) {
            if (loaded) return _settings.value
            val prefs = context.applicationContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_JSON, null)
            val parsed = if (!raw.isNullOrBlank()) fromJson(raw) else WindowsTouchpadSettings()
            _settings.value = parsed
            loaded = true
            return parsed
        }
    }

    fun update(context: Context, transform: (WindowsTouchpadSettings) -> WindowsTouchpadSettings) {
        ensureLoaded(context)
        val next = transform(_settings.value)
        _settings.value = next
        context.applicationContext
            .getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JSON, toJson(next))
            .apply()
    }

    fun reset(context: Context) {
        update(context) { WindowsTouchpadSettings() }
    }

    fun toJson(s: WindowsTouchpadSettings): String = JSONObject()
        .put("enabled", s.enabled)
        .put("leaveOnWithMouse", s.leaveOnWithMouse)
        .put("cursorSpeed", s.cursorSpeed.toDouble())
        .put("sensitivity", s.sensitivity)
        .put("tapSingleClick", s.tapSingleClick)
        .put("tapTwoFingerRightClick", s.tapTwoFingerRightClick)
        .put("tapTwiceDragSelect", s.tapTwiceDragSelect)
        .put("lowerRightCornerRightClick", s.lowerRightCornerRightClick)
        .put("twoFingerScroll", s.twoFingerScroll)
        .put("scrollDirection", s.scrollDirection)
        .put("pinchToZoom", s.pinchToZoom)
        .put("threeFingerSwipe", s.threeFingerSwipe)
        .put("threeFingerTap", s.threeFingerTap)
        .put("fourFingerSwipe", s.fourFingerSwipe)
        .put("fourFingerTap", s.fourFingerTap)
        .put("autoTouchpadOnExternalDisplay", s.autoTouchpadOnExternalDisplay)
        .put("compactKeyboardDefault", s.compactKeyboardDefault)
        .put("portraitAutoZoomInput", s.portraitAutoZoomInput)
        .toString()

    fun fromJson(raw: String): WindowsTouchpadSettings = runCatching {
        val o = JSONObject(raw)
        val def = WindowsTouchpadSettings()
        WindowsTouchpadSettings(
            enabled = o.optBoolean("enabled", def.enabled),
            leaveOnWithMouse = o.optBoolean("leaveOnWithMouse", def.leaveOnWithMouse),
            cursorSpeed = o.optDouble("cursorSpeed", def.cursorSpeed.toDouble()).toFloat().coerceIn(0.5f, 3.0f),
            sensitivity = o.optString("sensitivity", def.sensitivity).takeIf { it in setOf("most", "high", "medium", "low") } ?: def.sensitivity,
            tapSingleClick = o.optBoolean("tapSingleClick", def.tapSingleClick),
            tapTwoFingerRightClick = o.optBoolean("tapTwoFingerRightClick", def.tapTwoFingerRightClick),
            tapTwiceDragSelect = o.optBoolean("tapTwiceDragSelect", def.tapTwiceDragSelect),
            lowerRightCornerRightClick = o.optBoolean("lowerRightCornerRightClick", def.lowerRightCornerRightClick),
            twoFingerScroll = o.optBoolean("twoFingerScroll", def.twoFingerScroll),
            scrollDirection = o.optString("scrollDirection", def.scrollDirection).takeIf { it in setOf("down_scrolls_up", "down_scrolls_down") } ?: def.scrollDirection,
            pinchToZoom = o.optBoolean("pinchToZoom", def.pinchToZoom),
            threeFingerSwipe = o.optString("threeFingerSwipe", def.threeFingerSwipe).takeIf { it in setOf("switch_apps", "switch_desktops", "audio_volume", "nothing") } ?: def.threeFingerSwipe,
            threeFingerTap = o.optString("threeFingerTap", def.threeFingerTap).takeIf { it in setOf("open_search", "middle_click", "play_pause", "notifications", "nothing") } ?: def.threeFingerTap,
            fourFingerSwipe = o.optString("fourFingerSwipe", def.fourFingerSwipe).takeIf { it in setOf("switch_desktops", "switch_apps", "audio_volume", "nothing") } ?: def.fourFingerSwipe,
            fourFingerTap = o.optString("fourFingerTap", def.fourFingerTap).takeIf { it in setOf("notifications", "open_search", "play_pause", "middle_click", "nothing") } ?: def.fourFingerTap,
            autoTouchpadOnExternalDisplay = o.optBoolean("autoTouchpadOnExternalDisplay", def.autoTouchpadOnExternalDisplay),
            compactKeyboardDefault = o.optBoolean("compactKeyboardDefault", def.compactKeyboardDefault),
            portraitAutoZoomInput = o.optBoolean("portraitAutoZoomInput", def.portraitAutoZoomInput)
        )
    }.getOrDefault(WindowsTouchpadSettings())
}

data class ConnectedPeripheralsInfo(
    val mouseNames: List<String> = emptyList(),
    val keyboardNames: List<String> = emptyList()
) {
    val hasExternalMouse: Boolean get() = mouseNames.isNotEmpty()
    val hasExternalKeyboard: Boolean get() = keyboardNames.isNotEmpty()
    val summaryLabel: String
        get() = buildString {
            if (hasExternalMouse) append("Chuột (${mouseNames.size})")
            if (hasExternalKeyboard) {
                if (isNotEmpty()) append(" · ")
                append("Phím cứng (${keyboardNames.size})")
            }
        }
}

enum class TwoFingerGestureMode {
    UNDECIDED,
    PINCH_ZOOM,
    PARALLEL_SCROLL
}

enum class TouchpadSwipeDir {
    UP, DOWN, LEFT, RIGHT
}

sealed class TouchpadGestureAction {
    data object None : TouchpadGestureAction()
    data class MiddleClick(val label: String) : TouchpadGestureAction()
    data class KeyCombo(
        val code: String,
        val key: String,
        val vk: Int,
        val ctrl: Boolean = false,
        val alt: Boolean = false,
        val shift: Boolean = false,
        val meta: Boolean = false,
        val label: String
    ) : TouchpadGestureAction()
}

data class PortraitZoomViewport(
    val zoom: Float,
    val panX: Float,
    val panY: Float
)

/**
 * Pure, unit-testable Windows 11 Precision Touchpad gesture classifier, pinch-zoom & portrait
 * input-box auto-zoom calculator, and USB/Bluetooth/2.4GHz peripheral inspector.
 */
object WindowsTouchpadEngine {

    fun isPhysicalMouseEvent(ev: MotionEvent): Boolean {
        val src = ev.source
        if ((src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) return true
        if ((src and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE) return true
        if ((src and InputDevice.SOURCE_TRACKBALL) == InputDevice.SOURCE_TRACKBALL) return true
        if (ev.pointerCount > 0 && ev.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return true
        return false
    }

    fun inspectConnectedPeripherals(context: Context): ConnectedPeripheralsInfo {
        val im = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return ConnectedPeripheralsInfo()
        val mice = LinkedHashSet<String>()
        val keyboards = LinkedHashSet<String>()
        for (id in im.inputDeviceIds) {
            val dev = im.getInputDevice(id) ?: continue
            if (dev.isVirtual) continue
            val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dev.isExternal else true
            val name = dev.name?.trim().orEmpty().ifBlank { "Thiết bị #$id" }
            val lower = name.lowercase()
            if (lower.contains("uinput") || lower.contains("virtual") || lower.contains("fingerprint") ||
                lower.contains("gpio") || lower.contains("pwrkey") || lower.contains("headset")
            ) {
                continue
            }
            val src = dev.sources
            val hasMouse = ((src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE ||
                (src and InputDevice.SOURCE_MOUSE_RELATIVE) == InputDevice.SOURCE_MOUSE_RELATIVE ||
                (src and InputDevice.SOURCE_TRACKBALL) == InputDevice.SOURCE_TRACKBALL) &&
                (src and InputDevice.SOURCE_TOUCHSCREEN) != InputDevice.SOURCE_TOUCHSCREEN
            val hasKbd = (src and InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD &&
                dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC &&
                isExternal
            if (hasMouse && isExternal) mice.add(name)
            if (hasKbd) keyboards.add(name)
        }
        return ConnectedPeripheralsInfo(mouseNames = mice.toList(), keyboardNames = keyboards.toList())
    }

    fun sensitivityMultiplier(sensitivity: String): Float = when (sensitivity) {
        "most" -> 0.72f
        "high" -> 0.86f
        "low" -> 1.32f
        else -> 1.0f
    }

    fun isTouchpadActive(settings: WindowsTouchpadSettings, hasExternalMouse: Boolean): Boolean {
        if (!settings.enabled) return false
        if (!settings.leaveOnWithMouse && hasExternalMouse) return false
        return true
    }

    fun isInLowerRightCorner(x: Float, y: Float, width: Float, height: Float): Boolean {
        if (width <= 1f || height <= 1f) return false
        return (x / width) >= 0.72f && (y / height) >= 0.76f
    }

    /**
     * Smooth Windows Precision Touchpad cursor acceleration curve (precise slow aiming + fast full-screen sweep).
     */
    fun computeRelativeCursorDelta(
        dxPx: Float,
        dyPx: Float,
        cursorSpeed: Float,
        density: Float,
        remoteW: Int,
        remoteH: Int
    ): Pair<Float, Float> {
        val d = density.coerceIn(1f, 5f)
        val dxDp = dxPx / d
        val dyDp = dyPx / d
        val magDp = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat()
        if (magDp < 0.05f) return 0f to 0f
        val baseGain = (remoteW.coerceAtLeast(800) / 560f) * cursorSpeed.coerceIn(0.5f, 3.0f)
        val accel = (1f + (magDp / 14f).pow(0.45f) * 0.65f).coerceIn(1f, 2.75f)
        val scaleY = (remoteH.coerceAtLeast(480).toFloat() / remoteW.coerceAtLeast(800).toFloat())
            .coerceIn(0.5f, 1.8f) * 1.15f
        return (dxDp * baseGain * accel) to (dyDp * baseGain * accel * (if (scaleY > 1f) 1f else 1f))
    }

    /**
     * Cleanly separates 2-finger pinch/spread (screen zoom) from 2-finger parallel drag (page scroll).
     * - Pinch trigger is lower than scroll trigger so spreading fingers (even with one thumb anchored)
     *   immediately zooms smoothly instead of getting trapped in scroll!
     * - Parallel finger motion (both fingers moving together with steady distance) scrolls cleanly.
     */
    fun classifyTwoFingerGesture(
        spanDeltaPx: Float,
        centroidMovePx: Float,
        pinchEnabled: Boolean,
        scrollEnabled: Boolean,
        density: Float,
        sensitivity: String = "medium"
    ): TwoFingerGestureMode {
        val d = density.coerceIn(1f, 5f) * sensitivityMultiplier(sensitivity)
        val pinchTrigger = (9f * d).coerceIn(14f, 40f)
        val scrollTrigger = (13f * d).coerceIn(20f, 56f)
        val absSpan = abs(spanDeltaPx)

        if (pinchEnabled && absSpan >= pinchTrigger && absSpan >= centroidMovePx * 0.65f) {
            return TwoFingerGestureMode.PINCH_ZOOM
        }
        if (scrollEnabled && centroidMovePx >= scrollTrigger && absSpan < centroidMovePx * 0.55f) {
            return TwoFingerGestureMode.PARALLEL_SCROLL
        }
        if (pinchEnabled && !scrollEnabled && absSpan >= pinchTrigger * 0.75f) {
            return TwoFingerGestureMode.PINCH_ZOOM
        }
        if (scrollEnabled && !pinchEnabled && centroidMovePx >= scrollTrigger) {
            return TwoFingerGestureMode.PARALLEL_SCROLL
        }
        return TwoFingerGestureMode.UNDECIDED
    }

    /**
     * Allows upgrading an accidental early PARALLEL_SCROLL classification into PINCH_ZOOM if the
     * user's two fingers clearly spread/pinch apart during the gesture.
     */
    fun shouldUpgradeScrollToPinch(
        spanDeltaPx: Float,
        centroidMovePx: Float,
        pinchEnabled: Boolean,
        density: Float
    ): Boolean {
        if (!pinchEnabled) return false
        val upgradeThreshold = (20f * density.coerceIn(1f, 5f)).coerceIn(32f, 84f)
        val absSpan = abs(spanDeltaPx)
        return absSpan >= upgradeThreshold && absSpan >= centroidMovePx * 0.72f
    }

    /**
     * Computes clamped zoom & focal pan for smooth Google-Maps-style 2-finger pinch zoom.
     * IMPORTANT: Never snaps small zoom increments (e.g. 1.015x at 120Hz/240Hz) back to 1.0x
     * mid-gesture — snap <= 1.04x -> 1.0x ONLY when fingers lift on ACTION_POINTER_UP / ACTION_UP!
     */
    fun computePinchZoomPan(
        oldZoom: Float,
        oldPanX: Float,
        oldPanY: Float,
        spanRatio: Float,
        focalX: Float,
        focalY: Float,
        dFocalX: Float,
        dFocalY: Float,
        viewportW: Float,
        viewportH: Float,
        baseDrawW: Float,
        baseDrawH: Float
    ): PortraitZoomViewport {
        val safeOldZoom = oldZoom.coerceAtLeast(1f)
        val newZoom = (safeOldZoom * spanRatio.coerceIn(0.6f, 1.6f)).coerceIn(1f, 4.5f)
        if (newZoom <= 1.0005f) {
            return PortraitZoomViewport(1f, 0f, 0f)
        }
        val ratio = newZoom / safeOldZoom
        val fx = focalX - viewportW / 2f
        val fy = focalY - viewportH / 2f
        val rawPanX = fx - (fx - oldPanX) * ratio + dFocalX
        val rawPanY = fy - (fy - oldPanY) * ratio + dFocalY
        val maxPanX = ((baseDrawW * newZoom - viewportW) / 2f).coerceAtLeast(0f)
        val maxPanY = ((baseDrawH * newZoom - viewportH) / 2f).coerceAtLeast(0f)
        return PortraitZoomViewport(
            zoom = newZoom,
            panX = rawPanX.coerceIn(-maxPanX, maxPanX),
            panY = rawPanY.coerceIn(-maxPanY, maxPanY)
        )
    }

    /**
     * Converts finger drag delta (px) into Windows RDP wheel units respecting scrollDirection setting.
     * - "down_scrolls_up" (Windows 11 default): dragging down (+dy) scrolls UP (+wheel).
     * - "down_scrolls_down" (classic): dragging down (+dy) scrolls DOWN (-wheel).
     */
    fun computeWheelDeltaUnits(
        rawDeltaPx: Float,
        scrollDirection: String,
        sensitivity: String = "medium"
    ): Int {
        if (abs(rawDeltaPx) < 1.5f) return 0
        val gain = when (sensitivity) {
            "most" -> 5.2f
            "high" -> 4.5f
            "low" -> 2.8f
            else -> 3.8f
        }
        val signed = if (scrollDirection == "down_scrolls_down") -rawDeltaPx else rawDeltaPx
        return (signed * gain).roundToInt().coerceIn(-240, 240)
    }

    fun classifySwipeDirection(dx: Float, dy: Float, density: Float, sensitivity: String = "medium"): TouchpadSwipeDir? {
        val threshold = (34f * density.coerceIn(1f, 5f) * sensitivityMultiplier(sensitivity)).coerceIn(48f, 150f)
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (dist < threshold) return null
        return if (abs(dx) >= abs(dy)) {
            if (dx > 0f) TouchpadSwipeDir.RIGHT else TouchpadSwipeDir.LEFT
        } else {
            if (dy > 0f) TouchpadSwipeDir.DOWN else TouchpadSwipeDir.UP
        }
    }

    fun resolveMultiFingerSwipe(
        fingerCount: Int,
        dir: TouchpadSwipeDir,
        settings: WindowsTouchpadSettings
    ): TouchpadGestureAction {
        val mode = when (fingerCount) {
            3 -> settings.threeFingerSwipe
            4 -> settings.fourFingerSwipe
            else -> "nothing"
        }
        val prefix = "${fingerCount} ngón"
        return when (mode) {
            "switch_apps" -> when (dir) {
                TouchpadSwipeDir.UP -> TouchpadGestureAction.KeyCombo("Tab", "Tab", 0x09, meta = true, label = "$prefix ↑ · Đa nhiệm (Win+Tab)")
                TouchpadSwipeDir.DOWN -> TouchpadGestureAction.KeyCombo("KeyD", "d", 0x44, meta = true, label = "$prefix ↓ · Màn hình chính (Win+D)")
                TouchpadSwipeDir.LEFT -> TouchpadGestureAction.KeyCombo("Tab", "Tab", 0x09, alt = true, shift = true, label = "$prefix ← · Chuyển ứng dụng")
                TouchpadSwipeDir.RIGHT -> TouchpadGestureAction.KeyCombo("Tab", "Tab", 0x09, alt = true, label = "$prefix → · Chuyển ứng dụng")
            }
            "switch_desktops" -> when (dir) {
                TouchpadSwipeDir.UP -> TouchpadGestureAction.KeyCombo("Tab", "Tab", 0x09, meta = true, label = "$prefix ↑ · Đa nhiệm (Win+Tab)")
                TouchpadSwipeDir.DOWN -> TouchpadGestureAction.KeyCombo("KeyD", "d", 0x44, meta = true, label = "$prefix ↓ · Màn hình chính (Win+D)")
                TouchpadSwipeDir.LEFT -> TouchpadGestureAction.KeyCombo("ArrowLeft", "ArrowLeft", 0x25, ctrl = true, meta = true, label = "$prefix ← · Desktop trái")
                TouchpadSwipeDir.RIGHT -> TouchpadGestureAction.KeyCombo("ArrowRight", "ArrowRight", 0x27, ctrl = true, meta = true, label = "$prefix → · Desktop phải")
            }
            "audio_volume" -> when (dir) {
                TouchpadSwipeDir.UP -> TouchpadGestureAction.KeyCombo("AudioVolumeUp", "AudioVolumeUp", 0xAF, label = "$prefix ↑ · Tăng âm lượng")
                TouchpadSwipeDir.DOWN -> TouchpadGestureAction.KeyCombo("AudioVolumeDown", "AudioVolumeDown", 0xAE, label = "$prefix ↓ · Giảm âm lượng")
                TouchpadSwipeDir.LEFT -> TouchpadGestureAction.KeyCombo("MediaTrackPrevious", "MediaTrackPrevious", 0xB1, label = "$prefix ← · Bài trước")
                TouchpadSwipeDir.RIGHT -> TouchpadGestureAction.KeyCombo("MediaTrackNext", "MediaTrackNext", 0xB0, label = "$prefix → · Bài tiếp")
            }
            else -> TouchpadGestureAction.None
        }
    }

    fun resolveMultiFingerTap(
        fingerCount: Int,
        settings: WindowsTouchpadSettings
    ): TouchpadGestureAction {
        val mode = when (fingerCount) {
            3 -> settings.threeFingerTap
            4 -> settings.fourFingerTap
            else -> "nothing"
        }
        val prefix = "Chạm ${fingerCount} ngón"
        return when (mode) {
            "open_search" -> TouchpadGestureAction.KeyCombo("KeyS", "s", 0x53, meta = true, label = "$prefix · Tìm kiếm (Win+S)")
            "notifications" -> TouchpadGestureAction.KeyCombo("KeyN", "n", 0x4E, meta = true, label = "$prefix · Thông báo (Win+N)")
            "play_pause" -> TouchpadGestureAction.KeyCombo("MediaPlayPause", "MediaPlayPause", 0xB3, label = "$prefix · Phát / Tạm dừng")
            "middle_click" -> TouchpadGestureAction.MiddleClick("$prefix · Nhấp chuột giữa")
            else -> TouchpadGestureAction.None
        }
    }

    /**
     * Computes exact auto-zoom scale & pan for Portrait Phone screens when tapping a Windows input box:
     * - Fits the input box horizontally to ~92% of the portrait screen width so typed characters are crisp & readable!
     * - Positions the input box cleanly in the visible space right ABOVE the virtual keyboard!
     * - Returns (1f, 0f, 0f) when not in portrait orientation.
     */
    fun computePortraitInputZoom(
        viewportW: Float,
        viewportH: Float,
        rdpW: Float,
        rdpH: Float,
        keyboardHeightPx: Float,
        rectLeft: Float,
        rectTop: Float,
        rectRight: Float,
        rectBottom: Float,
        fallbackTapNx: Float,
        fallbackTapNy: Float,
        density: Float
    ): PortraitZoomViewport {
        if (viewportW <= 1f || viewportH <= 1f || viewportH <= viewportW * 1.05f) {
            return PortraitZoomViewport(1f, 0f, 0f)
        }
        val rw = rdpW.coerceAtLeast(1f)
        val rh = rdpH.coerceAtLeast(1f)
        val baseScale = minOf(viewportW / rw, viewportH / rh)
        val baseDrawW = rw * baseScale
        val baseDrawH = rh * baseScale
        val d = density.coerceIn(1f, 5f)

        val hasExactRect = rectLeft in 0f..1f && rectRight in 0f..1f &&
            rectTop in 0f..1f && rectBottom in 0f..1f &&
            rectRight > rectLeft + 0.02f && rectBottom > rectTop + 0.005f

        val boxW = if (hasExactRect) (rectRight - rectLeft) else 0f
        val boxH = if (hasExactRect) (rectBottom - rectTop) else 0f

        val targetZoom = when {
            hasExactRect && boxW in 0.08f..0.92f -> {
                // Fit input box width cleanly to ~92% of portrait screen width
                (0.92f / boxW).coerceIn(1.65f, 3.6f)
            }
            hasExactRect -> 1.85f
            fallbackTapNx in 0f..1f && fallbackTapNy in 0f..1f -> 2.25f
            else -> return PortraitZoomViewport(1f, 0f, 0f)
        }

        val centerNx = when {
            hasExactRect && boxW <= 0.85f -> ((rectLeft + rectRight) / 2f).coerceIn(0f, 1f)
            fallbackTapNx in 0f..1f -> fallbackTapNx
            hasExactRect -> ((rectLeft + rectRight) / 2f).coerceIn(0f, 1f)
            else -> 0.5f
        }
        val targetBottomNy = when {
            hasExactRect && boxH <= 0.30f -> rectBottom.coerceIn(0f, 1f)
            fallbackTapNy in 0f..1f -> (fallbackTapNy + 0.035f).coerceIn(0f, 1f)
            hasExactRect -> rectBottom.coerceIn(0f, 1f)
            else -> 0.5f
        }
        val targetCenterNy = when {
            hasExactRect && boxH <= 0.30f -> ((rectTop + rectBottom) / 2f).coerceIn(0f, 1f)
            fallbackTapNy in 0f..1f -> fallbackTapNy
            else -> targetBottomNy
        }

        val drawW = baseDrawW * targetZoom
        val drawH = baseDrawH * targetZoom

        val maxPanX = ((drawW - viewportW) / 2f).coerceAtLeast(0f)
        val panX = ((0.5f - centerNx) * drawW).coerceIn(-maxPanX, maxPanX)

        val topSafe = 46f * d
        val availBottom = (viewportH - keyboardHeightPx - 18f * d).coerceAtLeast(topSafe + 80f * d)
        val availMidY = (topSafe + availBottom) / 2f

        // Prefer centering the input box vertically in the clear zone above the keyboard,
        // while guaranteeing its bottom line never slips underneath the virtual keyboard!
        val panYCentered = availMidY - viewportH / 2f - (targetCenterNy - 0.5f) * drawH
        val screenBottomIfCentered = (viewportH / 2f + panYCentered) + (targetBottomNy - 0.5f) * drawH
        val desiredPanY = if (screenBottomIfCentered > availBottom) {
            availBottom - viewportH / 2f - (targetBottomNy - 0.5f) * drawH
        } else {
            panYCentered
        }

        // Clamp so top of desktop doesn't drop far below topSafe and bottom can always lift above keyboard
        val maxPanY = (topSafe - viewportH / 2f + drawH / 2f).coerceAtLeast(0f)
        val minPanY = (availBottom - viewportH / 2f - drawH / 2f).coerceAtMost(maxPanY)
        val panY = desiredPanY.coerceIn(minPanY, maxPanY)

        return PortraitZoomViewport(zoom = targetZoom, panX = panX, panY = panY)
    }

    /**
     * Gentle edge-pan helper when zoomed in manually in Touchpad mode so moving the cursor
     * near screen borders smoothly brings off-screen areas into view.
     */
    fun nudgePanForCursor(
        curPanX: Float,
        curPanY: Float,
        cursorScreenX: Float,
        cursorScreenY: Float,
        viewportW: Float,
        viewportH: Float,
        drawW: Float,
        drawH: Float,
        density: Float
    ): Pair<Float, Float> {
        val edge = 28f * density.coerceIn(1f, 5f)
        var nx = curPanX
        var ny = curPanY
        if (cursorScreenX < edge) nx += (edge - cursorScreenX)
        else if (cursorScreenX > viewportW - edge) nx -= (cursorScreenX - (viewportW - edge))
        if (cursorScreenY < edge) ny += (edge - cursorScreenY)
        else if (cursorScreenY > viewportH - edge) ny -= (cursorScreenY - (viewportH - edge))
        val maxX = ((drawW - viewportW) / 2f).coerceAtLeast(0f)
        val maxY = ((drawH - viewportH) / 2f).coerceAtLeast(0f)
        return nx.coerceIn(-maxX, maxX) to ny.coerceIn(-maxY, maxY)
    }
}
