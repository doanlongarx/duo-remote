package com.duo.remote.ui

import android.os.Build
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent

data class WindowsKeySpec(
    val vk: Int,
    val code: String,
    val key: String,
    val isModifier: Boolean = false
)

/**
 * Full 1:1 Android Hardware (USB / Bluetooth / 2.4GHz) & Touch Keyboard -> Windows Virtual-Key (VK_*) mapper
 * plus exact IME viewport-lift geometry calculator so the focused Windows input line
 * is ALWAYS pushed smoothly into view right above Android's keyboard & shortcut bar!
 */
object WindowsKeyMapper {

    fun isPhysicalKeyboardEvent(event: KeyEvent): Boolean {
        val kc = event.keyCode
        // Never hijack phone power/camera/home/recents system hardware buttons
        if (kc == KeyEvent.KEYCODE_POWER ||
            kc == KeyEvent.KEYCODE_HOME ||
            kc == KeyEvent.KEYCODE_APP_SWITCH ||
            kc == KeyEvent.KEYCODE_CAMERA
        ) {
            return false
        }
        if (event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        val dev = event.device ?: return false
        val isExternal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) dev.isExternal else true
        // Keep phone side volume buttons local; forward media/volume keys on external USB/BT/2.4GHz keyboards
        if ((kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_VOLUME_MUTE) && !isExternal) {
            return false
        }
        val src = event.source
        // Some Bluetooth / 2.4GHz mice convert Right-Click / Side Back-Forward into KEYCODE_BACK / KEYCODE_FORWARD
        if ((src and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE &&
            (kc == KeyEvent.KEYCODE_BACK || kc == KeyEvent.KEYCODE_FORWARD)
        ) {
            return true
        }
        if ((src and InputDevice.SOURCE_KEYBOARD) != InputDevice.SOURCE_KEYBOARD) return false
        if (dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) return true
        // Support external standalone USB/BT/2.4GHz numpads & media keypads (non-TV D-pad remotes)
        if (isExternal && kc in setOf(
                KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_NUMPAD_2,
                KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_NUMPAD_5,
                KeyEvent.KEYCODE_NUMPAD_6, KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_NUMPAD_8,
                KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
                KeyEvent.KEYCODE_NUMPAD_MULTIPLY, KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_NUMPAD_DOT,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_NUMPAD_COMMA, KeyEvent.KEYCODE_NUMPAD_EQUALS,
                KeyEvent.KEYCODE_NUM_LOCK, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MUTE,
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE
            )
        ) {
            return true
        }
        return false
    }

    fun mapAndroidKeyCode(keyCode: Int): WindowsKeySpec? = when (keyCode) {
        // Letters A..Z (0x41..0x5A)
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> {
            val ch = ('A'.code + (keyCode - KeyEvent.KEYCODE_A)).toChar()
            WindowsKeySpec(ch.code, "Key$ch", ch.lowercaseChar().toString())
        }
        // Digits 0..9 (0x30..0x39)
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
            val ch = ('0'.code + (keyCode - KeyEvent.KEYCODE_0)).toChar()
            WindowsKeySpec(ch.code, "Digit$ch", ch.toString())
        }
        // Function keys F1..F12 (0x70..0x7B)
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> {
            val n = 1 + (keyCode - KeyEvent.KEYCODE_F1)
            WindowsKeySpec(0x70 + (n - 1), "F$n", "F$n")
        }
        // Numpad 0..9 (0x60..0x69)
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
            val n = keyCode - KeyEvent.KEYCODE_NUMPAD_0
            WindowsKeySpec(0x60 + n, "Numpad$n", n.toString())
        }
        // Modifiers (exact Left/Right VK codes for Ctrl, Alt, Shift, Win)
        KeyEvent.KEYCODE_CTRL_LEFT -> WindowsKeySpec(0xA2, "ControlLeft", "Control", isModifier = true)
        KeyEvent.KEYCODE_CTRL_RIGHT -> WindowsKeySpec(0xA3, "ControlRight", "Control", isModifier = true)
        KeyEvent.KEYCODE_ALT_LEFT -> WindowsKeySpec(0xA4, "AltLeft", "Alt", isModifier = true)
        KeyEvent.KEYCODE_ALT_RIGHT -> WindowsKeySpec(0xA5, "AltRight", "Alt", isModifier = true)
        KeyEvent.KEYCODE_SHIFT_LEFT -> WindowsKeySpec(0xA0, "ShiftLeft", "Shift", isModifier = true)
        KeyEvent.KEYCODE_SHIFT_RIGHT -> WindowsKeySpec(0xA1, "ShiftRight", "Shift", isModifier = true)
        KeyEvent.KEYCODE_META_LEFT -> WindowsKeySpec(0x5B, "MetaLeft", "Meta", isModifier = true)
        KeyEvent.KEYCODE_META_RIGHT -> WindowsKeySpec(0x5C, "MetaRight", "Meta", isModifier = true)
        // Core editing & navigation
        KeyEvent.KEYCODE_DEL -> WindowsKeySpec(0x08, "Backspace", "Backspace")
        KeyEvent.KEYCODE_FORWARD_DEL -> WindowsKeySpec(0x2E, "Delete", "Delete")
        KeyEvent.KEYCODE_TAB -> WindowsKeySpec(0x09, "Tab", "Tab")
        KeyEvent.KEYCODE_ENTER -> WindowsKeySpec(0x0D, "Enter", "Enter")
        KeyEvent.KEYCODE_NUMPAD_ENTER -> WindowsKeySpec(0x0D, "NumpadEnter", "Enter")
        KeyEvent.KEYCODE_ESCAPE -> WindowsKeySpec(0x1B, "Escape", "Escape")
        KeyEvent.KEYCODE_SPACE -> WindowsKeySpec(0x20, "Space", " ")
        KeyEvent.KEYCODE_PAGE_UP -> WindowsKeySpec(0x21, "PageUp", "PageUp")
        KeyEvent.KEYCODE_PAGE_DOWN -> WindowsKeySpec(0x22, "PageDown", "PageDown")
        KeyEvent.KEYCODE_MOVE_END -> WindowsKeySpec(0x23, "End", "End")
        KeyEvent.KEYCODE_MOVE_HOME -> WindowsKeySpec(0x24, "Home", "Home")
        KeyEvent.KEYCODE_DPAD_LEFT -> WindowsKeySpec(0x25, "ArrowLeft", "ArrowLeft")
        KeyEvent.KEYCODE_DPAD_UP -> WindowsKeySpec(0x26, "ArrowUp", "ArrowUp")
        KeyEvent.KEYCODE_DPAD_RIGHT -> WindowsKeySpec(0x27, "ArrowRight", "ArrowRight")
        KeyEvent.KEYCODE_DPAD_DOWN -> WindowsKeySpec(0x28, "ArrowDown", "ArrowDown")
        KeyEvent.KEYCODE_INSERT -> WindowsKeySpec(0x2D, "Insert", "Insert")
        // OEM punctuation (needed for Ctrl+/, Ctrl+`, Ctrl+-, Ctrl+=, Ctrl+[, Ctrl+], etc.)
        KeyEvent.KEYCODE_SEMICOLON -> WindowsKeySpec(0xBA, "Semicolon", ";")
        KeyEvent.KEYCODE_EQUALS -> WindowsKeySpec(0xBB, "Equal", "=")
        KeyEvent.KEYCODE_COMMA -> WindowsKeySpec(0xBC, "Comma", ",")
        KeyEvent.KEYCODE_MINUS -> WindowsKeySpec(0xBD, "Minus", "-")
        KeyEvent.KEYCODE_PERIOD -> WindowsKeySpec(0xBE, "Period", ".")
        KeyEvent.KEYCODE_SLASH -> WindowsKeySpec(0xBF, "Slash", "/")
        KeyEvent.KEYCODE_GRAVE -> WindowsKeySpec(0xC0, "Backquote", "`")
        KeyEvent.KEYCODE_LEFT_BRACKET -> WindowsKeySpec(0xDB, "BracketLeft", "[")
        KeyEvent.KEYCODE_BACKSLASH -> WindowsKeySpec(0xDC, "Backslash", "\\")
        KeyEvent.KEYCODE_RIGHT_BRACKET -> WindowsKeySpec(0xDD, "BracketRight", "]")
        KeyEvent.KEYCODE_APOSTROPHE -> WindowsKeySpec(0xDE, "Quote", "'")
        // Locks, system & numpad operators
        KeyEvent.KEYCODE_CAPS_LOCK -> WindowsKeySpec(0x14, "CapsLock", "CapsLock")
        KeyEvent.KEYCODE_NUM_LOCK -> WindowsKeySpec(0x90, "NumLock", "NumLock")
        KeyEvent.KEYCODE_SCROLL_LOCK -> WindowsKeySpec(0x91, "ScrollLock", "ScrollLock")
        KeyEvent.KEYCODE_SYSRQ -> WindowsKeySpec(0x2C, "PrintScreen", "PrintScreen")
        KeyEvent.KEYCODE_BREAK -> WindowsKeySpec(0x13, "Pause", "Pause")
        KeyEvent.KEYCODE_MENU -> WindowsKeySpec(0x5D, "ContextMenu", "ContextMenu")
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> WindowsKeySpec(0x6A, "NumpadMultiply", "*")
        KeyEvent.KEYCODE_NUMPAD_ADD -> WindowsKeySpec(0x6B, "NumpadAdd", "+")
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> WindowsKeySpec(0x6D, "NumpadSubtract", "-")
        KeyEvent.KEYCODE_NUMPAD_DOT -> WindowsKeySpec(0x6E, "NumpadDecimal", ".")
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> WindowsKeySpec(0x6F, "NumpadDivide", "/")
        KeyEvent.KEYCODE_NUMPAD_COMMA -> WindowsKeySpec(0xBC, "NumpadComma", ",")
        KeyEvent.KEYCODE_NUMPAD_EQUALS -> WindowsKeySpec(0xBB, "NumpadEqual", "=")
        // Media, audio & browser navigation keys on USB / Bluetooth / 2.4GHz keyboards
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> WindowsKeySpec(0xB3, "MediaPlayPause", "MediaPlayPause")
        KeyEvent.KEYCODE_MEDIA_STOP -> WindowsKeySpec(0xB2, "MediaStop", "MediaStop")
        KeyEvent.KEYCODE_MEDIA_NEXT -> WindowsKeySpec(0xB0, "MediaTrackNext", "MediaTrackNext")
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> WindowsKeySpec(0xB1, "MediaTrackPrevious", "MediaTrackPrevious")
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE -> WindowsKeySpec(0xAD, "AudioVolumeMute", "AudioVolumeMute")
        KeyEvent.KEYCODE_VOLUME_DOWN -> WindowsKeySpec(0xAE, "AudioVolumeDown", "AudioVolumeDown")
        KeyEvent.KEYCODE_VOLUME_UP -> WindowsKeySpec(0xAF, "AudioVolumeUp", "AudioVolumeUp")
        KeyEvent.KEYCODE_FORWARD -> WindowsKeySpec(0xA7, "BrowserForward", "BrowserForward")
        KeyEvent.KEYCODE_SEARCH -> WindowsKeySpec(0xAA, "BrowserSearch", "BrowserSearch")
        else -> null
    }

    /**
     * Maps a typed character from a touch keyboard into a Windows Virtual-Key spec
     * so sticky modifiers (Ctrl / Alt / Win / Shift) work for EVERY Windows shortcut
     * (e.g., Ctrl+S, Ctrl+/, Ctrl+`, Win+E, Win+R, Win+D, Win+L, Alt+F4, Ctrl+Shift+P).
     */
    fun mapCharToWindowsKey(ch: Char): Pair<WindowsKeySpec, Boolean>? {
        val u = ch.uppercaseChar()
        if (u in 'A'..'Z') {
            return WindowsKeySpec(u.code, "Key$u", u.lowercaseChar().toString()) to ch.isUpperCase()
        }
        if (ch in '0'..'9') {
            return WindowsKeySpec(ch.code, "Digit$ch", ch.toString()) to false
        }
        return when (ch) {
            ' ' -> WindowsKeySpec(0x20, "Space", " ") to false
            ';' -> WindowsKeySpec(0xBA, "Semicolon", ";") to false
            ':' -> WindowsKeySpec(0xBA, "Semicolon", ";") to true
            '=' -> WindowsKeySpec(0xBB, "Equal", "=") to false
            '+' -> WindowsKeySpec(0xBB, "Equal", "=") to true
            ',' -> WindowsKeySpec(0xBC, "Comma", ",") to false
            '<' -> WindowsKeySpec(0xBC, "Comma", ",") to true
            '-' -> WindowsKeySpec(0xBD, "Minus", "-") to false
            '_' -> WindowsKeySpec(0xBD, "Minus", "-") to true
            '.' -> WindowsKeySpec(0xBE, "Period", ".") to false
            '>' -> WindowsKeySpec(0xBE, "Period", ".") to true
            '/' -> WindowsKeySpec(0xBF, "Slash", "/") to false
            '?' -> WindowsKeySpec(0xBF, "Slash", "/") to true
            '`' -> WindowsKeySpec(0xC0, "Backquote", "`") to false
            '~' -> WindowsKeySpec(0xC0, "Backquote", "`") to true
            '[' -> WindowsKeySpec(0xDB, "BracketLeft", "[") to false
            '{' -> WindowsKeySpec(0xDB, "BracketLeft", "[") to true
            '\\' -> WindowsKeySpec(0xDC, "Backslash", "\\") to false
            '|' -> WindowsKeySpec(0xDC, "Backslash", "\\") to true
            ']' -> WindowsKeySpec(0xDD, "BracketRight", "]") to false
            '}' -> WindowsKeySpec(0xDD, "BracketRight", "]") to true
            '\'' -> WindowsKeySpec(0xDE, "Quote", "'") to false
            '"' -> WindowsKeySpec(0xDE, "Quote", "'") to true
            '!' -> WindowsKeySpec('1'.code, "Digit1", "1") to true
            '@' -> WindowsKeySpec('2'.code, "Digit2", "2") to true
            '#' -> WindowsKeySpec('3'.code, "Digit3", "3") to true
            '$' -> WindowsKeySpec('4'.code, "Digit4", "4") to true
            '%' -> WindowsKeySpec('5'.code, "Digit5", "5") to true
            '^' -> WindowsKeySpec('6'.code, "Digit6", "6") to true
            '&' -> WindowsKeySpec('7'.code, "Digit7", "7") to true
            '*' -> WindowsKeySpec('8'.code, "Digit8", "8") to true
            '(' -> WindowsKeySpec('9'.code, "Digit9", "9") to true
            ')' -> WindowsKeySpec('0'.code, "Digit0", "0") to true
            else -> null
        }
    }

    /**
     * Computes the exact upward viewport shift (in pixels, >= 0f) required so the focused Windows
     * input line sits completely visible right above the Android soft keyboard + accessory bar!
     *
     * - Returns 0f when Input Assist is off, keyboard is closed, or the Windows input line is
     *   already fully visible above the keyboard.
     * - Shifts smoothly by the minimal delta needed when the Windows input line would be covered
     *   by the keyboard (including bottom taskbars / chat inputs at y = 0.90..1.00!).
     */
    fun computeImeViewportShiftPx(
        viewportHeightPx: Float,
        contentTopPx: Float,
        contentHeightPx: Float,
        imeBottomPx: Float,
        accessoryBarPx: Float,
        clearanceMarginPx: Float,
        focusTopNorm: Float,
        focusBottomNorm: Float,
        fallbackTapNormY: Float = -1f
    ): Float {
        if (viewportHeightPx <= 1f || contentHeightPx <= 1f || imeBottomPx <= 1f) return 0f

        val hasExactRect = focusTopNorm in 0f..1f && focusBottomNorm in 0f..1f && focusBottomNorm >= focusTopNorm
        val targetBottomNorm = when {
            hasExactRect -> {
                // If UIA returned a giant full-window editor (height > 28% of screen) instead of a single line,
                // prefer the tapped Y + small line height so we lift cleanly to the exact line the user tapped!
                val rectHeight = focusBottomNorm - focusTopNorm
                if (rectHeight > 0.28f && fallbackTapNormY in 0f..1f) {
                    (fallbackTapNormY + 0.045f).coerceIn(0f, 1f)
                } else {
                    focusBottomNorm
                }
            }
            fallbackTapNormY in 0f..1f -> (fallbackTapNormY + 0.045f).coerceIn(0f, 1f)
            else -> return 0f
        }

        val inputBottomScreenY = contentTopPx + targetBottomNorm * contentHeightPx
        val visibleSafeBottomY = (viewportHeightPx - imeBottomPx - accessoryBarPx - clearanceMarginPx).coerceAtLeast(48f)
        if (inputBottomScreenY <= visibleSafeBottomY) return 0f

        val needed = inputBottomScreenY - visibleSafeBottomY
        val maxShift = (imeBottomPx + accessoryBarPx + clearanceMarginPx).coerceAtLeast(0f)
        return needed.coerceIn(0f, maxShift)
    }
}

/**
 * Compact sticky-modifier bit-state holder (0 = off, 1 = one-shot, 2 = locked) for touch shortcut bar.
 */
data class StickyWinMods(
    val ctrl: Int = 0,
    val alt: Int = 0,
    val shift: Int = 0,
    val win: Int = 0
) {
    val hasCommandMod: Boolean get() = ctrl > 0 || alt > 0 || win > 0
    val hasAny: Boolean get() = ctrl > 0 || alt > 0 || shift > 0 || win > 0

    fun toggleCtrl(lock: Boolean): StickyWinMods = copy(ctrl = nextMode(ctrl, lock))
    fun toggleAlt(lock: Boolean): StickyWinMods = copy(alt = nextMode(alt, lock))
    fun toggleShift(lock: Boolean): StickyWinMods = copy(shift = nextMode(shift, lock))
    fun toggleWin(lock: Boolean): StickyWinMods = copy(win = nextMode(win, lock))
    fun consumeOneShots(): StickyWinMods = copy(
        ctrl = if (ctrl == 1) 0 else ctrl,
        alt = if (alt == 1) 0 else alt,
        shift = if (shift == 1) 0 else shift,
        win = if (win == 1) 0 else win
    )

    private fun nextMode(cur: Int, lock: Boolean): Int = when {
        lock -> if (cur == 2) 0 else 2
        cur > 0 -> 0
        else -> 1
    }
}
