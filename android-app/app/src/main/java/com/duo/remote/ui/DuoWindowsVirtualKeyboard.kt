package com.duo.remote.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.SentimentSatisfied
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class WinVKeyKind {
    NORMAL,
    LETTER,
    MOD_SHIFT,
    MOD_CTRL,
    MOD_ALT,
    MOD_WIN,
    MOD_CAPS,
    MOD_FN,
    BACKSPACE,
    EMOJI,
    LANG,
    SPACE,
    ARROW_UP,
    ARROW_DOWN,
    ARROW_LEFT,
    ARROW_RIGHT
}

data class WinVKey(
    val id: String,
    val label: String,
    val shiftLabel: String = "",
    val fnLabel: String = "",
    val code: String = "",
    val key: String = "",
    val vk: Int = 0,
    val fnCode: String = "",
    val fnKey: String = "",
    val fnVk: Int = 0,
    val weight: Float = 1f,
    val kind: WinVKeyKind = WinVKeyKind.NORMAL,
    val isDarkKey: Boolean = false,
    val repeatable: Boolean = false
)

/**
 * Exact standard Windows 10/11 Virtual Touch Keyboard (TabTip.exe Full/Standard Dark layout):
 * - Row 1: Esc, ` ~, 1..0, - _, = +, Backspace (switches to PrtSc + F1..F12 when Fn active)
 * - Row 2: Tab, q..p, [ {, ] }, \ |, Del (Del -> Ins when Fn active)
 * - Row 3: Caps, a..l, ; :, ' ", Enter
 * - Row 4: Shift, z..m, , <, . >, / ?, Up (PgUp on Fn), Shift
 * - Row 5: Fn, Emoji (Win+.), Ctrl, Win, Alt, Space, Alt, Ctrl, Left (Home), Down (PgDn), Right (End), ENG/VIE
 */
object WindowsVirtualKeyboardLayout {
    val row1: List<WinVKey> = listOf(
        WinVKey("esc", "Esc", code = "Escape", key = "Escape", vk = 0x1B, weight = 1.45f, isDarkKey = true),
        WinVKey("grave", "`", "~", "PrtSc", "Backquote", "`", 0xC0, "PrintScreen", "PrintScreen", 0x2C),
        WinVKey("1", "1", "!", "F1", "Digit1", "1", 0x31, "F1", "F1", 0x70),
        WinVKey("2", "2", "@", "F2", "Digit2", "2", 0x32, "F2", "F2", 0x71),
        WinVKey("3", "3", "#", "F3", "Digit3", "3", 0x33, "F3", "F3", 0x72),
        WinVKey("4", "4", "$", "F4", "Digit4", "4", 0x34, "F4", "F4", 0x73),
        WinVKey("5", "5", "%", "F5", "Digit5", "5", 0x35, "F5", "F5", 0x74),
        WinVKey("6", "6", "^", "F6", "Digit6", "6", 0x36, "F6", "F6", 0x75),
        WinVKey("7", "7", "&", "F7", "Digit7", "7", 0x37, "F7", "F7", 0x76),
        WinVKey("8", "8", "*", "F8", "Digit8", "8", 0x38, "F8", "F8", 0x77),
        WinVKey("9", "9", "(", "F9", "Digit9", "9", 0x39, "F9", "F9", 0x78),
        WinVKey("0", "0", ")", "F10", "Digit0", "0", 0x30, "F10", "F10", 0x79),
        WinVKey("minus", "-", "_", "F11", "Minus", "-", 0xBD, "F11", "F11", 0x7A),
        WinVKey("equal", "=", "+", "F12", "Equal", "=", 0xBB, "F12", "F12", 0x7B),
        WinVKey(
            "backspace", "", code = "Backspace", key = "Backspace", vk = 0x08,
            weight = 1.75f, kind = WinVKeyKind.BACKSPACE, isDarkKey = true, repeatable = true
        )
    )

    val row2: List<WinVKey> = listOf(
        WinVKey("tab", "Tab", code = "Tab", key = "Tab", vk = 0x09, weight = 1.55f, isDarkKey = true),
        WinVKey("q", "q", "Q", code = "KeyQ", key = "q", vk = 0x51, kind = WinVKeyKind.LETTER),
        WinVKey("w", "w", "W", code = "KeyW", key = "w", vk = 0x57, kind = WinVKeyKind.LETTER),
        WinVKey("e", "e", "E", code = "KeyE", key = "e", vk = 0x45, kind = WinVKeyKind.LETTER),
        WinVKey("r", "r", "R", code = "KeyR", key = "r", vk = 0x52, kind = WinVKeyKind.LETTER),
        WinVKey("t", "t", "T", code = "KeyT", key = "t", vk = 0x54, kind = WinVKeyKind.LETTER),
        WinVKey("y", "y", "Y", code = "KeyY", key = "y", vk = 0x59, kind = WinVKeyKind.LETTER),
        WinVKey("u", "u", "U", code = "KeyU", key = "u", vk = 0x55, kind = WinVKeyKind.LETTER),
        WinVKey("i", "i", "I", code = "KeyI", key = "i", vk = 0x49, kind = WinVKeyKind.LETTER),
        WinVKey("o", "o", "O", code = "KeyO", key = "o", vk = 0x4F, kind = WinVKeyKind.LETTER),
        WinVKey("p", "p", "P", code = "KeyP", key = "p", vk = 0x50, kind = WinVKeyKind.LETTER),
        WinVKey("lbracket", "[", "{", code = "BracketLeft", key = "[", vk = 0xDB),
        WinVKey("rbracket", "]", "}", code = "BracketRight", key = "]", vk = 0xDD),
        WinVKey("backslash", "\\", "|", code = "Backslash", key = "\\", vk = 0xDC),
        WinVKey(
            "del", "Del", fnLabel = "Ins", code = "Delete", key = "Delete", vk = 0x2E,
            fnCode = "Insert", fnKey = "Insert", fnVk = 0x2D,
            weight = 1.2f, isDarkKey = true, repeatable = true
        )
    )

    val row3: List<WinVKey> = listOf(
        WinVKey("caps", "Caps", code = "CapsLock", key = "CapsLock", vk = 0x14, weight = 1.95f, kind = WinVKeyKind.MOD_CAPS, isDarkKey = true),
        WinVKey("a", "a", "A", code = "KeyA", key = "a", vk = 0x41, kind = WinVKeyKind.LETTER),
        WinVKey("s", "s", "S", code = "KeyS", key = "s", vk = 0x53, kind = WinVKeyKind.LETTER),
        WinVKey("d", "d", "D", code = "KeyD", key = "d", vk = 0x44, kind = WinVKeyKind.LETTER),
        WinVKey("f", "f", "F", code = "KeyF", key = "f", vk = 0x46, kind = WinVKeyKind.LETTER),
        WinVKey("g", "g", "G", code = "KeyG", key = "g", vk = 0x47, kind = WinVKeyKind.LETTER),
        WinVKey("h", "h", "H", code = "KeyH", key = "h", vk = 0x48, kind = WinVKeyKind.LETTER),
        WinVKey("j", "j", "J", code = "KeyJ", key = "j", vk = 0x4A, kind = WinVKeyKind.LETTER),
        WinVKey("k", "k", "K", code = "KeyK", key = "k", vk = 0x4B, kind = WinVKeyKind.LETTER),
        WinVKey("l", "l", "L", code = "KeyL", key = "l", vk = 0x4C, kind = WinVKeyKind.LETTER),
        WinVKey("semicolon", ";", ":", code = "Semicolon", key = ";", vk = 0xBA),
        WinVKey("quote", "'", "\"", code = "Quote", key = "'", vk = 0xDE),
        WinVKey("enter", "Enter", code = "Enter", key = "Enter", vk = 0x0D, weight = 2.25f, isDarkKey = true)
    )

    val row4: List<WinVKey> = listOf(
        WinVKey("lshift", "Shift", code = "ShiftLeft", key = "Shift", vk = 0xA0, weight = 2.25f, kind = WinVKeyKind.MOD_SHIFT, isDarkKey = true),
        WinVKey("z", "z", "Z", code = "KeyZ", key = "z", vk = 0x5A, kind = WinVKeyKind.LETTER),
        WinVKey("x", "x", "X", code = "KeyX", key = "x", vk = 0x58, kind = WinVKeyKind.LETTER),
        WinVKey("c", "c", "C", code = "KeyC", key = "c", vk = 0x43, kind = WinVKeyKind.LETTER),
        WinVKey("v", "v", "V", code = "KeyV", key = "v", vk = 0x56, kind = WinVKeyKind.LETTER),
        WinVKey("b", "b", "B", code = "KeyB", key = "b", vk = 0x42, kind = WinVKeyKind.LETTER),
        WinVKey("n", "n", "N", code = "KeyN", key = "n", vk = 0x4E, kind = WinVKeyKind.LETTER),
        WinVKey("m", "m", "M", code = "KeyM", key = "m", vk = 0x4D, kind = WinVKeyKind.LETTER),
        WinVKey("comma", ",", "<", code = "Comma", key = ",", vk = 0xBC),
        WinVKey("period", ".", ">", code = "Period", key = ".", vk = 0xBE),
        WinVKey("slash", "/", "?", code = "Slash", key = "/", vk = 0xBF),
        WinVKey(
            "up", "", fnLabel = "PgUp", code = "ArrowUp", key = "ArrowUp", vk = 0x26,
            fnCode = "PageUp", fnKey = "PageUp", fnVk = 0x21,
            weight = 1.05f, kind = WinVKeyKind.ARROW_UP, isDarkKey = true, repeatable = true
        ),
        WinVKey("rshift", "Shift", code = "ShiftRight", key = "Shift", vk = 0xA1, weight = 1.65f, kind = WinVKeyKind.MOD_SHIFT, isDarkKey = true)
    )

    val row5: List<WinVKey> = listOf(
        WinVKey("fn", "Fn", weight = 1.12f, kind = WinVKeyKind.MOD_FN, isDarkKey = true),
        WinVKey("emoji", "", weight = 1.02f, kind = WinVKeyKind.EMOJI, isDarkKey = true),
        WinVKey("lctrl", "Ctrl", code = "ControlLeft", key = "Control", vk = 0xA2, weight = 1.15f, kind = WinVKeyKind.MOD_CTRL, isDarkKey = true),
        WinVKey("win", "", code = "MetaLeft", key = "Meta", vk = 0x5B, weight = 1.12f, kind = WinVKeyKind.MOD_WIN, isDarkKey = true),
        WinVKey("lalt", "Alt", code = "AltLeft", key = "Alt", vk = 0xA4, weight = 1.12f, kind = WinVKeyKind.MOD_ALT, isDarkKey = true),
        WinVKey("space", "", code = "Space", key = " ", vk = 0x20, weight = 4.65f, kind = WinVKeyKind.SPACE, repeatable = true),
        WinVKey("ralt", "Alt", code = "AltRight", key = "Alt", vk = 0xA5, weight = 1.12f, kind = WinVKeyKind.MOD_ALT, isDarkKey = true),
        WinVKey("rctrl", "Ctrl", code = "ControlRight", key = "Control", vk = 0xA3, weight = 1.15f, kind = WinVKeyKind.MOD_CTRL, isDarkKey = true),
        WinVKey(
            "left", "", fnLabel = "Home", code = "ArrowLeft", key = "ArrowLeft", vk = 0x25,
            fnCode = "Home", fnKey = "Home", fnVk = 0x24,
            weight = 1.02f, kind = WinVKeyKind.ARROW_LEFT, isDarkKey = true, repeatable = true
        ),
        WinVKey(
            "down", "", fnLabel = "PgDn", code = "ArrowDown", key = "ArrowDown", vk = 0x28,
            fnCode = "PageDown", fnKey = "PageDown", fnVk = 0x22,
            weight = 1.02f, kind = WinVKeyKind.ARROW_DOWN, isDarkKey = true, repeatable = true
        ),
        WinVKey(
            "right", "", fnLabel = "End", code = "ArrowRight", key = "ArrowRight", vk = 0x27,
            fnCode = "End", fnKey = "End", fnVk = 0x23,
            weight = 1.02f, kind = WinVKeyKind.ARROW_RIGHT, isDarkKey = true, repeatable = true
        ),
        WinVKey("lang", "ENG", weight = 1.18f, kind = WinVKeyKind.LANG, isDarkKey = true)
    )

    val allRows: List<List<WinVKey>> = listOf(row1, row2, row3, row4, row5)
}

// Authentic Windows 10/11 Dark Touch Keyboard color palette with DUO accent highlight
private val WinKbBg = Color(0xF519191B)
private val WinKbKeyMain = Color(0xFF333336)
private val WinKbKeyMod = Color(0xFF47474B)
private val WinKbKeyPressed = Color(0xFF636369)
private val WinKbKeyBorder = Color(0x28FFFFFF)
private val WinKbSecondaryText = Color(0xFF9C9CA3)

/**
 * Genuine Windows 10/11 Standard Virtual Touch Keyboard built natively inside DUO Android!
 * Used whenever the controlled target device is Windows (both Embedded RDP and DUO modes).
 * Sends real Windows Virtual-Key (VK_*) events with sticky Ctrl/Alt/Shift/Win modifiers,
 * CapsLock, Fn (F1..F12 + Home/End/PgUp/PgDn/PrtSc/Ins), press-and-hold auto-repeat,
 * and instant Copy/Cut/Paste/SelectAll/Undo/Redo + Windows Clipboard History (Win+V).
 */
@Composable
fun DuoWindowsVirtualKeyboard(
    onSendCombo: (code: String, key: String, vk: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit,
    onSendText: (String) -> Unit = {},
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClose: () -> Unit,
    onHeightChangedPx: (Int) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val cfg = LocalConfiguration.current
    val isNarrow = cfg.screenWidthDp < 540
    var compactHeight by remember { mutableStateOf(false) }
    var mods by remember { mutableStateOf(StickyWinMods()) }
    var capsOn by remember { mutableStateOf(false) }
    var fnOn by remember { mutableStateOf(false) }
    var langLabel by remember { mutableStateOf("ENG") }

    val latestOnSendCombo by rememberUpdatedState(onSendCombo)
    val latestOnSendText by rememberUpdatedState(onSendText)
    val voiceState = rememberDuoVoiceInputState(
        onCommitText = { text -> latestOnSendText(text) },
        onWindowsFallback = { latestOnSendCombo("KeyH", "h", 0x48, false, false, false, true) }
    )

    val keyHeight: Dp = when {
        compactHeight && isNarrow -> 31.dp
        compactHeight -> 34.dp
        isNarrow -> 36.dp
        cfg.screenHeightDp < 440 -> 37.dp
        else -> 43.dp
    }
    val keyGap: Dp = if (isNarrow) 2.5.dp else 4.dp
    val rowGap: Dp = if (isNarrow) 3.dp else 4.5.dp
    val horizPad: Dp = if (isNarrow) 3.dp else 8.dp

    fun dispatchVirtualKey(vkey: WinVKey, isLongPress: Boolean = false) {
        when (vkey.kind) {
            WinVKeyKind.MOD_SHIFT -> {
                mods = mods.toggleShift(lock = isLongPress)
            }
            WinVKeyKind.MOD_CTRL -> {
                mods = mods.toggleCtrl(lock = isLongPress)
            }
            WinVKeyKind.MOD_ALT -> {
                mods = mods.toggleAlt(lock = isLongPress)
            }
            WinVKeyKind.MOD_WIN -> {
                if (!isLongPress && mods.win > 0) {
                    // Second tap on active Win key opens Windows Start Menu directly!
                    mods = mods.copy(win = 0)
                    latestOnSendCombo("MetaLeft", "Meta", 0x5B, false, false, false, false)
                } else {
                    mods = mods.toggleWin(lock = isLongPress)
                }
            }
            WinVKeyKind.MOD_CAPS -> {
                capsOn = !capsOn
                latestOnSendCombo("CapsLock", "CapsLock", 0x14, false, false, false, false)
            }
            WinVKeyKind.MOD_FN -> {
                fnOn = !fnOn
            }
            WinVKeyKind.EMOJI -> {
                // Native Windows Emoji & Symbols panel (Win + .)
                latestOnSendCombo("Period", ".", 0xBE, false, false, false, true)
                mods = mods.consumeOneShots()
            }
            WinVKeyKind.LANG -> {
                // Native Windows keyboard layout switcher (Win + Space)
                latestOnSendCombo("Space", " ", 0x20, false, false, false, true)
                langLabel = if (langLabel == "ENG") "VIE" else "ENG"
                mods = mods.consumeOneShots()
            }
            else -> {
                if (vkey.id == "enter" && (voiceState.isListening || voiceState.isProcessing)) {
                    voiceState.flushPartialAndStop()
                } else {
                    voiceState.notifyNonVoiceInput()
                }
                val useFn = fnOn && vkey.fnVk != 0
                val targetCode = if (useFn) vkey.fnCode else vkey.code
                val targetKey = if (useFn) vkey.fnKey else vkey.key
                val targetVk = if (useFn) vkey.fnVk else vkey.vk
                if (targetVk != 0) {
                    latestOnSendCombo(
                        targetCode,
                        targetKey,
                        targetVk,
                        mods.ctrl > 0,
                        mods.alt > 0,
                        mods.shift > 0,
                        mods.win > 0
                    )
                    if (mods.hasAny) {
                        mods = mods.consumeOneShots()
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChangedPx(it.height) }
            .background(WinKbBg)
            .border(width = 1.dp, color = Color(0x22FFFFFF))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .navigationBarsPadding()
            .padding(start = horizPad, end = horizPad, top = 4.dp, bottom = 5.dp),
        verticalArrangement = Arrangement.spacedBy(rowGap)
    ) {
        WinKbTopStrip(
            isNarrow = isNarrow,
            compactHeight = compactHeight,
            voiceState = voiceState,
            onToggleCompact = { compactHeight = !compactHeight },
            onWindowsVoiceTyping = {
                // Native Windows PC Voice Typing (Win + H)
                latestOnSendCombo("KeyH", "h", 0x48, false, false, false, true)
            },
            onWinClipboardHistory = {
                // Native Windows Clipboard History (Win + V)
                latestOnSendCombo("KeyV", "v", 0x56, false, false, false, true)
            },
            onSendPresetCombo = { c, k, vk, ctrl, alt, shift, meta ->
                voiceState.notifyNonVoiceInput()
                latestOnSendCombo(c, k, vk, ctrl, alt, shift, meta)
            },
            onSelectAll = { voiceState.notifyNonVoiceInput(); onSelectAll() },
            onCopy = { voiceState.notifyNonVoiceInput(); onCopy() },
            onCut = { voiceState.notifyNonVoiceInput(); onCut() },
            onPaste = { voiceState.notifyNonVoiceInput(); onPaste() },
            onUndo = { voiceState.notifyNonVoiceInput(); onUndo() },
            onRedo = { voiceState.notifyNonVoiceInput(); onRedo() },
            onClose = { voiceState.cancel(); onClose() }
        )

        WindowsVirtualKeyboardLayout.allRows.forEach { rowKeys ->
            WinKbRow(
                keys = rowKeys,
                keyHeight = keyHeight,
                keyGap = keyGap,
                isNarrow = isNarrow,
                mods = mods,
                capsOn = capsOn,
                fnOn = fnOn,
                langLabel = langLabel,
                onKeyTrigger = { k, isLong -> dispatchVirtualKey(k, isLong) }
            )
        }
    }
}

@Composable
private fun WinKbTopStrip(
    isNarrow: Boolean,
    compactHeight: Boolean,
    voiceState: DuoVoiceInputState,
    onToggleCompact: () -> Unit,
    onWindowsVoiceTyping: () -> Unit,
    onWinClipboardHistory: () -> Unit,
    onSendPresetCombo: (code: String, key: String, vk: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClose: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val voiceActive = voiceState.isListening || voiceState.isProcessing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(30.dp)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        // Left Windows Touch Keyboard icons (Layout/Shortcuts, Mic Android STT, Clipboard Win+V)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isNarrow) 2.dp else 6.dp)
        ) {
            Box {
                WinKbTopIconBtn(
                    onClick = { showMenu = true }
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Keyboard,
                        contentDescription = "Tùy chọn bàn phím Windows",
                        tint = Color(0xFFDCDCE0),
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = Color(0xF51F1F24)
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (compactHeight) "Kích thước bàn phím: Tiêu chuẩn" else "Kích thước bàn phím: Thu gọn",
                                fontSize = 12.sp,
                                color = DuoColors.Accent,
                                fontWeight = FontWeight.SemiBold
                            )
                        },
                        onClick = { showMenu = false; onToggleCompact() }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Ngôn ngữ giọng nói: ${if (voiceState.shortLangLabel == "VI") "Tiếng Việt (đổi EN)" else "English (đổi VI)"}",
                                fontSize = 12.sp,
                                color = Color.White
                            )
                        },
                        onClick = { showMenu = false; voiceState.toggleLocale() }
                    )
                    DropdownMenuItem(
                        text = { Text("Giọng nói Windows trên PC (Win+H)", fontSize = 12.sp, color = Color(0xFFC8C8D0)) },
                        onClick = { showMenu = false; onWindowsVoiceTyping() }
                    )
                    listOf(
                        "Alt+Tab (Chuyển cửa sổ)" to { onSendPresetCombo("Tab", "Tab", 0x09, false, true, false, false) },
                        "Alt+F4 (Đóng cửa sổ)" to { onSendPresetCombo("F4", "F4", 0x73, false, true, false, false) },
                        "Ctrl+Shift+Esc (Task Manager)" to { onSendPresetCombo("Escape", "Escape", 0x1B, true, false, true, false) },
                        "Win+D (Hiện màn hình chính)" to { onSendPresetCombo("KeyD", "d", 0x44, false, false, false, true) },
                        "Win+E (Mở File Explorer)" to { onSendPresetCombo("KeyE", "e", 0x45, false, false, false, true) },
                        "Win+R (Mở hộp thoại Run)" to { onSendPresetCombo("KeyR", "r", 0x52, false, false, false, true) },
                        "Win+L (Khóa máy tính)" to { onSendPresetCombo("KeyL", "l", 0x4C, false, false, false, true) },
                        "PrtSc (Chụp màn hình)" to { onSendPresetCombo("PrintScreen", "PrintScreen", 0x2C, false, false, false, false) }
                    ).forEach { (title, act) ->
                        DropdownMenuItem(
                            text = { Text(title, fontSize = 12.sp, color = Color.White) },
                            onClick = { showMenu = false; act() }
                        )
                    }
                }
            }

            // Mic button: Android Speech-to-Text -> direct Unicode injection into Windows!
            val micBg = if (voiceActive) DuoColors.Accent else Color.Transparent
            val micRingAlpha = if (voiceState.isListening) (0.35f + (voiceState.rmsDb / 18f)).coerceIn(0.35f, 1f) else 0f
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(micBg)
                    .then(
                        if (voiceState.isListening) {
                            Modifier.border(1.2.dp, Color.White.copy(alpha = micRingAlpha), RoundedCornerShape(7.dp))
                        } else Modifier
                    )
                    .duoInteractive(RoundedCornerShape(7.dp)) { voiceState.toggleListening() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (voiceState.isListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                    contentDescription = if (voiceActive) "Dừng nhận dạng giọng nói" else "Nhập bằng giọng nói",
                    tint = if (voiceActive) DuoColors.OnAccent else Color(0xFFDCDCE0),
                    modifier = Modifier.size(16.dp)
                )
            }

            WinKbTopIconBtn(onClick = onWinClipboardHistory) {
                Icon(
                    imageVector = Icons.Outlined.ContentPaste,
                    contentDescription = "Lịch sử Clipboard Windows (Win+V)",
                    tint = Color(0xFFDCDCE0),
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        // Center area: Live Voice Dictation bar when listening/reporting status, otherwise quick edit pills
        if (voiceActive || voiceState.statusMessage.isNotEmpty()) {
            WinKbVoiceStatusBar(
                voiceState = voiceState,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
            )
        } else {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 6.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    "Chọn hết" to onSelectAll,
                    "Chép" to onCopy,
                    "Cắt" to onCut,
                    "Dán" to onPaste,
                    "Hoàn tác" to onUndo,
                    "Làm lại" to onRedo
                ).forEach { (lbl, act) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xFF28282C))
                            .border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(6.dp))
                            .duoInteractive(RoundedCornerShape(6.dp)) { act() }
                            .padding(horizontal = 7.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = lbl,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFE5E5EA),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // Right close icon (X) matching Windows Virtual Keyboard
        WinKbTopIconBtn(onClick = onClose) {
            Icon(
                imageVector = Icons.Outlined.Close,
                contentDescription = "Đóng bàn phím",
                tint = Color(0xFFE5E5EA),
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

@Composable
private fun WinKbVoiceStatusBar(
    voiceState: DuoVoiceInputState,
    modifier: Modifier = Modifier
) {
    val active = voiceState.isListening || voiceState.isProcessing
    val pillBg = when {
        voiceState.isListening -> Color(0x33EA6526)
        voiceState.statusIsSuccess -> Color(0x2822C55E)
        else -> Color(0xFF28282C)
    }
    val pillBorder = when {
        voiceState.isListening -> DuoColors.Accent.copy(alpha = 0.75f)
        voiceState.statusIsSuccess -> Color(0x6622C55E)
        else -> Color(0x2AFFFFFF)
    }

    Row(
        modifier = modifier
            .height(24.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(pillBg)
            .border(1.dp, pillBorder, RoundedCornerShape(7.dp))
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (active) {
            val dotSize = (6f + (voiceState.rmsDb * 0.35f)).coerceIn(6f, 10f).dp
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(if (voiceState.isListening) DuoColors.Accent else Color(0xFFFBBF24))
            )
            val liveText = when {
                voiceState.partialText.isNotBlank() -> voiceState.partialText
                voiceState.isProcessing -> "Đang chuyển giọng nói thành chữ..."
                else -> "Đang nghe (${voiceState.shortLangLabel})... nói ngay"
            }
            Text(
                text = liveText,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0xFF34343A))
                    .duoInteractive(RoundedCornerShape(5.dp)) { voiceState.toggleLocale() }
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = voiceState.shortLangLabel,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.Accent,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0x33FFFFFF))
                    .duoInteractive(RoundedCornerShape(5.dp)) { voiceState.cancel() }
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = "Hủy",
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    softWrap = false
                )
            }
        } else {
            Text(
                text = voiceState.statusMessage,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                color = if (voiceState.statusIsSuccess) Color(0xFF86EFAC) else Color(0xFFFDE68A),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clickable { voiceState.dismissStatus() }
            )
        }
    }
}

@Composable
private fun WinKbTopIconBtn(
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .duoInteractive(RoundedCornerShape(6.dp)) { onClick() },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@Composable
private fun WinKbRow(
    keys: List<WinVKey>,
    keyHeight: Dp,
    keyGap: Dp,
    isNarrow: Boolean,
    mods: StickyWinMods,
    capsOn: Boolean,
    fnOn: Boolean,
    langLabel: String,
    onKeyTrigger: (WinVKey, Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(keyHeight),
        horizontalArrangement = Arrangement.spacedBy(keyGap),
        verticalAlignment = Alignment.CenterVertically
    ) {
        keys.forEach { vkey ->
            val modState = when (vkey.kind) {
                WinVKeyKind.MOD_SHIFT -> mods.shift
                WinVKeyKind.MOD_CTRL -> mods.ctrl
                WinVKeyKind.MOD_ALT -> mods.alt
                WinVKeyKind.MOD_WIN -> mods.win
                WinVKeyKind.MOD_CAPS -> if (capsOn) 2 else 0
                WinVKeyKind.MOD_FN -> if (fnOn) 2 else 0
                else -> 0
            }
            WinKbKeyCap(
                vkey = vkey,
                isNarrow = isNarrow,
                modState = modState,
                shiftVisual = mods.shift > 0,
                capsVisual = capsOn,
                fnVisual = fnOn,
                langLabel = langLabel,
                onTrigger = { isLong -> onKeyTrigger(vkey, isLong) },
                modifier = Modifier
                    .weight(vkey.weight)
                    .fillMaxHeight()
            )
        }
    }
}

@Composable
private fun WinKbKeyCap(
    vkey: WinVKey,
    isNarrow: Boolean,
    modState: Int, // 0 = off, 1 = active one-shot, 2 = locked
    shiftVisual: Boolean,
    capsVisual: Boolean,
    fnVisual: Boolean,
    langLabel: String,
    onTrigger: (isLongPress: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var pressed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val latestTrigger by rememberUpdatedState(onTrigger)
    val isStickyMod = vkey.kind == WinVKeyKind.MOD_SHIFT ||
        vkey.kind == WinVKeyKind.MOD_CTRL ||
        vkey.kind == WinVKeyKind.MOD_ALT ||
        vkey.kind == WinVKeyKind.MOD_WIN

    val bgColor = when {
        pressed -> WinKbKeyPressed
        modState > 0 -> DuoColors.Accent
        vkey.isDarkKey -> WinKbKeyMod
        else -> WinKbKeyMain
    }
    val borderColor = when {
        modState == 2 -> Color.White
        modState == 1 -> DuoColors.Accent
        else -> WinKbKeyBorder
    }
    val fgColor = if (modState > 0) DuoColors.OnAccent else Color.White
    val shape = RoundedCornerShape(if (isNarrow) 4.dp else 5.dp)

    Box(
        modifier = modifier
            .clip(shape)
            .background(bgColor)
            .border(width = if (modState == 2) 1.2.dp else 0.6.dp, color = borderColor, shape = shape)
            .pointerInput(vkey.id, vkey.repeatable, isStickyMod) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    runCatching { view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

                    if (vkey.repeatable) {
                        latestTrigger(false)
                        val repeatJob = scope.launch {
                            delay(360L)
                            while (true) {
                                latestTrigger(false)
                                delay(52L)
                            }
                        }
                        waitForUpOrCancellation()
                        repeatJob.cancel()
                        pressed = false
                    } else if (isStickyMod) {
                        var longFired = false
                        val lockJob = scope.launch {
                            delay(420L)
                            longFired = true
                            runCatching { view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
                            latestTrigger(true)
                        }
                        val up = waitForUpOrCancellation()
                        lockJob.cancel()
                        if (!longFired && up != null) {
                            latestTrigger(false)
                        }
                        pressed = false
                    } else {
                        // Instant key-down typing (zero tap-release latency, supports fast multi-thumb typing!)
                        latestTrigger(false)
                        waitForUpOrCancellation()
                        pressed = false
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val showFn = fnVisual && vkey.fnLabel.isNotEmpty()
        val mainFontSp = when {
            isNarrow && vkey.label.length >= 4 -> 8.5.sp
            isNarrow && vkey.label.length >= 2 -> 9.5.sp
            isNarrow -> 12.sp
            vkey.label.length >= 4 -> 11.5.sp
            vkey.label.length >= 2 -> 12.sp
            else -> 14.5.sp
        }

        when {
            showFn -> {
                Text(
                    text = vkey.fnLabel,
                    fontSize = if (isNarrow) 9.sp else 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (modState > 0) fgColor else DuoColors.Accent,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip
                )
            }
            vkey.kind == WinVKeyKind.BACKSPACE -> {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Backspace,
                    contentDescription = "Backspace",
                    tint = fgColor,
                    modifier = Modifier.size(if (isNarrow) 14.dp else 17.dp)
                )
            }
            vkey.kind == WinVKeyKind.EMOJI -> {
                Icon(
                    imageVector = Icons.Outlined.SentimentSatisfied,
                    contentDescription = "Emoji",
                    tint = fgColor,
                    modifier = Modifier.size(if (isNarrow) 14.dp else 17.dp)
                )
            }
            vkey.kind == WinVKeyKind.MOD_WIN -> {
                WindowsLogoGlyph(
                    color = fgColor,
                    size = if (isNarrow) 12.dp else 14.dp
                )
            }
            vkey.kind == WinVKeyKind.ARROW_UP -> {
                Icon(Icons.Outlined.KeyboardArrowUp, "Up", tint = fgColor, modifier = Modifier.size(if (isNarrow) 16.dp else 19.dp))
            }
            vkey.kind == WinVKeyKind.ARROW_DOWN -> {
                Icon(Icons.Outlined.KeyboardArrowDown, "Down", tint = fgColor, modifier = Modifier.size(if (isNarrow) 16.dp else 19.dp))
            }
            vkey.kind == WinVKeyKind.ARROW_LEFT -> {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Left", tint = fgColor, modifier = Modifier.size(if (isNarrow) 16.dp else 19.dp))
            }
            vkey.kind == WinVKeyKind.ARROW_RIGHT -> {
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Right", tint = fgColor, modifier = Modifier.size(if (isNarrow) 16.dp else 19.dp))
            }
            vkey.kind == WinVKeyKind.LANG -> {
                Text(
                    text = langLabel,
                    fontSize = if (isNarrow) 9.sp else 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fgColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
            vkey.kind == WinVKeyKind.SPACE -> {
                // Clean subtle spacebar mark
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 2.dp)
                        .clip(CircleShape)
                        .background(Color(0x33FFFFFF))
                )
            }
            vkey.kind == WinVKeyKind.LETTER -> {
                val upper = shiftVisual xor capsVisual
                Text(
                    text = if (upper) vkey.shiftLabel else vkey.label,
                    fontSize = mainFontSp,
                    fontWeight = FontWeight.Normal,
                    color = fgColor,
                    maxLines = 1,
                    softWrap = false
                )
            }
            vkey.shiftLabel.isNotEmpty() -> {
                // Authentic Windows dual-legend key: subtle top-left shifted symbol + primary bottom-center char
                val topChar = if (shiftVisual) vkey.label else vkey.shiftLabel
                val mainChar = if (shiftVisual) vkey.shiftLabel else vkey.label
                Box(modifier = Modifier.fillMaxSize()) {
                    if (!isNarrow) {
                        Text(
                            text = topChar,
                            fontSize = 9.sp,
                            color = WinKbSecondaryText,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(start = 4.dp, top = 2.dp)
                        )
                    }
                    Text(
                        text = mainChar,
                        fontSize = mainFontSp,
                        fontWeight = FontWeight.Normal,
                        color = fgColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .align(if (isNarrow) Alignment.Center else Alignment.BottomCenter)
                            .padding(bottom = if (isNarrow) 0.dp else 4.dp)
                    )
                }
            }
            else -> {
                Text(
                    text = vkey.label,
                    fontSize = mainFontSp,
                    fontWeight = if (vkey.isDarkKey) FontWeight.Medium else FontWeight.Normal,
                    color = fgColor,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip
                )
            }
        }

        // Tiny lock indicator dot at top-right when Shift/Ctrl/Alt/Win/Caps/Fn is locked
        if (modState == 2) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(Color.White)
            )
        }
    }
}

@Composable
private fun WindowsLogoGlyph(color: Color, size: Dp) {
    Canvas(modifier = Modifier.size(size)) {
        val gap = this.size.width * 0.12f
        val cellW = (this.size.width - gap) / 2f
        val cellH = (this.size.height - gap) / 2f
        drawRect(color = color, topLeft = Offset(0f, 0f), size = Size(cellW, cellH))
        drawRect(color = color, topLeft = Offset(cellW + gap, 0f), size = Size(cellW, cellH))
        drawRect(color = color, topLeft = Offset(0f, cellH + gap), size = Size(cellW, cellH))
        drawRect(color = color, topLeft = Offset(cellW + gap, cellH + gap), size = Size(cellW, cellH))
    }
}
