package com.duo.remote.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

data class ImeTextDiff(
    val deleteBefore: Int,
    val insertText: String,
    val needsReset: Boolean = false,
    val caretMoveBefore: Int = 0,
    val caretMoveAfter: Int = 0,
    val clearAll: Boolean = false,
    val newCaretInBody: Int = 0
)

/**
 * Pure, unit-testable IME composition & 2-way mirrored editor diff engine.
 * Supports:
 * - Vietnamese Telex/VNI live composing, English autocorrect, swipe-typing, emoji surrogate pairs
 * - Backspace on empty buffer via a leading invisible sentinel char (`\u200B`)
 * - 2-way mirrored Windows field mode (`mirroredMode = true`): preserves the live text of the
 *   Windows input box inside the Android keyboard's edit strip ("Gõ nội dung tại đây"), computes
 *   prefix+suffix mid-string edits with exact cursor movement deltas, and handles full-field Clear ("Xóa").
 */
object RemoteImeDiffEngine {
    const val SENTINEL = "\u200B"

    fun compute(
        previous: String,
        current: String,
        hasComposingSpan: Boolean = false,
        mirroredMode: Boolean = false,
        prevCaretInBody: Int = -1,
        currCaretInBody: Int = -1
    ): ImeTextDiff {
        val prevBody = if (previous.startsWith(SENTINEL)) previous.substring(SENTINEL.length) else previous
        val effectivePrevCaret = if (prevCaretInBody in 0..prevBody.length) prevCaretInBody else prevBody.length

        if (current.isEmpty()) {
            // User pressed Backspace on empty sentinel OR tapped the keyboard's "Xóa" (Clear) button
            if (mirroredMode && prevBody.length >= 2) {
                return ImeTextDiff(
                    deleteBefore = prevBody.length,
                    insertText = "",
                    needsReset = true,
                    caretMoveBefore = 0,
                    caretMoveAfter = 0,
                    clearAll = true,
                    newCaretInBody = 0
                )
            }
            if (mirroredMode && prevBody.length == 1) {
                return ImeTextDiff(
                    deleteBefore = 1,
                    insertText = "",
                    needsReset = true,
                    caretMoveBefore = 0,
                    caretMoveAfter = 0,
                    clearAll = false,
                    newCaretInBody = 0
                )
            }
            val extraDeletes = (previous.length - SENTINEL.length).coerceAtLeast(0)
            return ImeTextDiff(
                deleteBefore = extraDeletes + 1,
                insertText = "",
                needsReset = true,
                caretMoveBefore = 0,
                caretMoveAfter = 0,
                clearAll = false,
                newCaretInBody = 0
            )
        }

        // If the sentinel was somehow replaced/missing at index 0, diff bodies cleanly
        val missingSentinel = !current.startsWith(SENTINEL)
        val currBody = if (missingSentinel) current.replace(SENTINEL, "") else current.substring(SENTINEL.length)

        // Keyboard's "Xóa" (Clear) button cleared all visible text while keeping sentinel
        if (mirroredMode && currBody.isEmpty() && prevBody.length >= 2) {
            return ImeTextDiff(
                deleteBefore = prevBody.length,
                insertText = "",
                needsReset = missingSentinel,
                caretMoveBefore = 0,
                caretMoveAfter = 0,
                clearAll = true,
                newCaretInBody = 0
            )
        }

        if (missingSentinel && !mirroredMode) {
            return ImeTextDiff(
                deleteBefore = prevBody.length,
                insertText = currBody,
                needsReset = !hasComposingSpan,
                caretMoveBefore = 0,
                caretMoveAfter = 0,
                clearAll = false,
                newCaretInBody = currBody.length
            )
        }

        // Longest common prefix (never split a UTF-16 surrogate pair)
        var prefix = 0
        val minLen = minOf(prevBody.length, currBody.length)
        while (prefix < minLen && prevBody[prefix] == currBody[prefix]) {
            prefix++
        }
        if (prefix > 0 && Character.isHighSurrogate(prevBody[prefix - 1])) {
            prefix--
        }

        val hasCurrCaret = currCaretInBody in 0..currBody.length

        // Longest common suffix (mirrored mode: capped to text AFTER currCaretInBody so mid-sentence
        // Vietnamese Telex/VNI replaces cleanly at the caret with minimal keystrokes!)
        var suffix = 0
        if (mirroredMode) {
            var maxSuffix = minLen - prefix
            if (hasCurrCaret) {
                maxSuffix = minOf(maxSuffix, currBody.length - currCaretInBody)
            }
            while (suffix < maxSuffix &&
                prevBody[prevBody.length - 1 - suffix] == currBody[currBody.length - 1 - suffix]
            ) {
                suffix++
            }
            // Never split a UTF-16 surrogate pair at the suffix boundary
            if (suffix > 0 && Character.isLowSurrogate(prevBody[prevBody.length - suffix])) {
                suffix--
            }
        }

        val editEndInPrev = prevBody.length - suffix
        val deleteBefore = (editEndInPrev - prefix).coerceAtLeast(0)
        val insertText = currBody.substring(prefix, (currBody.length - suffix).coerceAtLeast(prefix))
        val caretMoveBefore = if (mirroredMode) (editEndInPrev - effectivePrevCaret) else 0
        val postEditCaret = (prefix + insertText.length).coerceIn(0, currBody.length)
        val caretMoveAfter = if (mirroredMode && hasCurrCaret) (currCaretInBody - postEditCaret) else 0
        val newCaretInBody = if (mirroredMode && hasCurrCaret) currCaretInBody else postEditCaret

        val endedWord = !mirroredMode && !hasComposingSpan && currBody.isNotEmpty() && (
            currBody.endsWith(' ') ||
                currBody.endsWith('\n') ||
                currBody.length >= 24
            )

        return ImeTextDiff(
            deleteBefore = deleteBefore,
            insertText = insertText,
            needsReset = endedWord || (missingSentinel && !hasComposingSpan && !mirroredMode),
            caretMoveBefore = caretMoveBefore,
            caretMoveAfter = caretMoveAfter,
            clearAll = false,
            newCaretInBody = newCaretInBody
        )
    }
}

/**
 * Native Android EditText bridge that lets the Android Host's OWN default system keyboard
 * (Gboard, Laban Key, Huawei Celia, Samsung Keyboard, etc.) act 1:1 like the remote Windows PC's
 * own keyboard — including 2-way live mirroring between the Windows text field and Android's
 * keyboard input bar ("Gõ nội dung tại đây"), full Vietnamese Telex/VNI, Backspace/Delete,
 * mid-string editing, cursor movement, Clear ("Xóa"), and Enter/Tab/Arrow shortcuts.
 */
class RemoteHostImeBridge(context: Context) : EditText(context) {

    var onTextDelta: ((deleteBefore: Int, text: String) -> Unit)? = null
    var onSpecialKey: ((key: String) -> Unit)? = null
    var onKeyboardVisibilityHint: ((visible: Boolean) -> Unit)? = null
    /** Optional sticky-modifier interceptor for touch keyboard shortcuts (Ctrl+S, Win+E, Alt+F4, etc.). */
    var onModifiedChar: ((ch: Char) -> Boolean)? = null
    /** Optional physical USB/Bluetooth keyboard interceptor so hardware keys never get mangled by EditText. */
    var onHardwareKeyEvent: ((KeyEvent) -> Boolean)? = null

    /**
     * When true (controlling Windows via RDP or DUO), keeps the live mirrored text of the focused
     * Windows field inside this EditText instead of wiping after every word so both Windows and
     * Android's keyboard input box always show the exact same text & caret!
     */
    var mirroredMode: Boolean = false

    private var lastSyncedText: String = RemoteImeDiffEngine.SENTINEL
    private var lastCaretInBody: Int = 0
    private var suppressWatcher = false
    private var monitoredExtractToken: Int = -1
    @Volatile
    private var lastLocalEditMs: Long = 0L

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setTextColor(Color.TRANSPARENT)
        setHintTextColor(Color.TRANSPARENT)
        hint = "Gõ nội dung tại đây..."
        isCursorVisible = false
        setPadding(0, 0, 0, 0)
        isSingleLine = false
        maxLines = 1
        inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE
        imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_ACTION_SEND
        // Keep unfocusable by default (Windows Tablet Mode behavior): Android MUST NOT
        // auto-focus this hidden EditText or pop up the keyboard until a real text field is tapped!
        isFocusable = false
        isFocusableInTouchMode = false

        resetComposingBuffer()

        setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEND ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_NEXT ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                lastLocalEditMs = System.currentTimeMillis()
                if (!mirroredMode) resetComposingBuffer()
                onSpecialKey?.invoke("Enter")
                true
            } else {
                false
            }
        }

        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (suppressWatcher || s == null) return
                val current = s.toString()
                if (current == lastSyncedText) return
                lastLocalEditMs = System.currentTimeMillis()

                val composingStart = BaseInputConnection.getComposingSpanStart(s)
                val composingEnd = BaseInputConnection.getComposingSpanEnd(s)
                val hasComposing = composingStart >= 0 && composingEnd > composingStart
                val prefixOffset = if (current.startsWith(RemoteImeDiffEngine.SENTINEL)) RemoteImeDiffEngine.SENTINEL.length else 0
                val bodyLen = (current.length - prefixOffset).coerceAtLeast(0)
                val rawSelEnd = selectionEnd
                val currCaretInBody = if (rawSelEnd >= 0) (rawSelEnd - prefixOffset).coerceIn(0, bodyLen) else bodyLen

                val diff = RemoteImeDiffEngine.compute(
                    previous = lastSyncedText,
                    current = current,
                    hasComposingSpan = hasComposing,
                    mirroredMode = mirroredMode,
                    prevCaretInBody = lastCaretInBody,
                    currCaretInBody = currCaretInBody
                )

                if (diff.clearAll) {
                    onSpecialKey?.invoke("ClearAll")
                    resetComposingBuffer()
                    return
                }

                if (diff.insertText == "\n" && diff.deleteBefore == 0) {
                    onSpecialKey?.invoke("Enter")
                    if (!mirroredMode) {
                        resetComposingBuffer()
                    } else {
                        // Strip the newline from single-line mirrored buffer so text stays clean
                        val restored = lastSyncedText
                        applyBufferSilently(restored, lastCaretInBody)
                    }
                    return
                }

                if (diff.deleteBefore == 0 && diff.insertText.length == 1 && onModifiedChar != null) {
                    val ch = diff.insertText[0]
                    if (ch != '\n' && ch != '\r' && onModifiedChar?.invoke(ch) == true) {
                        // Sticky modifier consumed this touch key as a Windows shortcut combo; restore mirrored text cleanly!
                        applyBufferSilently(lastSyncedText, lastCaretInBody)
                        return
                    }
                }

                // Forward-delete optimization (caret stayed right before deleted 1 char)
                if (diff.caretMoveBefore == 1 && diff.deleteBefore == 1 && diff.insertText.isEmpty() && diff.caretMoveAfter == 0) {
                    onSpecialKey?.invoke("Delete")
                } else {
                    emitCaretShift(diff.caretMoveBefore)
                    if (diff.deleteBefore > 0 || diff.insertText.isNotEmpty()) {
                        onTextDelta?.invoke(diff.deleteBefore, diff.insertText)
                    }
                    emitCaretShift(diff.caretMoveAfter)
                }

                if (diff.needsReset) {
                    resetComposingBuffer()
                } else if (mirroredMode && !current.startsWith(RemoteImeDiffEngine.SENTINEL) && !hasComposing) {
                    val body = current.replace(RemoteImeDiffEngine.SENTINEL, "")
                    applyBufferSilently(RemoteImeDiffEngine.SENTINEL + body, diff.newCaretInBody)
                } else {
                    lastSyncedText = current
                    lastCaretInBody = diff.newCaretInBody
                }
            }
        })
    }

    private fun emitCaretShift(delta: Int) {
        if (delta == 0) return
        val key = if (delta < 0) "ArrowLeft" else "ArrowRight"
        repeat(kotlin.math.abs(delta).coerceAtMost(128)) {
            onSpecialKey?.invoke(key)
        }
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        if (suppressWatcher || !mirroredMode) return
        val editable = text ?: return
        val cur = editable.toString()
        // Only emit explicit caret moves when the user moved the cursor WITHOUT modifying text
        if (cur != lastSyncedText) return
        val composingStart = BaseInputConnection.getComposingSpanStart(editable)
        val composingEnd = BaseInputConnection.getComposingSpanEnd(editable)
        if (composingStart >= 0 && composingEnd > composingStart) return

        val offset = if (cur.startsWith(RemoteImeDiffEngine.SENTINEL)) RemoteImeDiffEngine.SENTINEL.length else 0
        // Keep cursor from ever landing BEFORE the invisible sentinel
        if (offset > 0 && selStart == 0 && selEnd == 0 && cur.isNotEmpty()) {
            suppressWatcher = true
            try {
                setSelection(offset)
            } finally {
                suppressWatcher = false
            }
            return
        }
        val bodyLen = (cur.length - offset).coerceAtLeast(0)
        val newCaret = (selEnd - offset).coerceIn(0, bodyLen)
        if (selStart == selEnd && newCaret != lastCaretInBody) {
            val delta = newCaret - lastCaretInBody
            lastCaretInBody = newCaret
            lastLocalEditMs = System.currentTimeMillis()
            emitCaretShift(delta)
        }
    }

    fun isRecentlyEditedLocally(windowMs: Long = 700L): Boolean =
        System.currentTimeMillis() - lastLocalEditMs < windowMs

    fun hasActiveComposingSpan(): Boolean {
        val s = text ?: return false
        val cs = BaseInputConnection.getComposingSpanStart(s)
        val ce = BaseInputConnection.getComposingSpanEnd(s)
        return cs >= 0 && ce > cs
    }

    /**
     * 2-Way Windows -> Android sync: mirrors the focused Windows input box text & cursor directly
     * into this EditText (and notifies Android IMM so landscape/floating keyboard input bars like
     * "Gõ nội dung tại đây" immediately display the exact Windows text!).
     */
    fun applyRemoteTextSnapshot(
        remoteText: String,
        selStart: Int = remoteText.length,
        selEnd: Int = selStart,
        force: Boolean = false
    ) {
        if (!force && (hasActiveComposingSpan() || isRecentlyEditedLocally(700L))) return
        val normalized = remoteText.replace("\r\n", "\n").replace('\r', '\n')
        val clean = normalized.replace(RemoteImeDiffEngine.SENTINEL, "")
        val targetFull = RemoteImeDiffEngine.SENTINEL + clean
        val clampedStart = selStart.coerceIn(0, clean.length)
        val clampedEnd = selEnd.coerceIn(clampedStart, clean.length)

        val curFull = text?.toString().orEmpty()
        val textChanged = curFull != targetFull
        if (!textChanged && lastCaretInBody == clampedEnd) return

        applyBufferSilently(targetFull, clampedEnd, clampedStart)
        runCatching {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            val s = RemoteImeDiffEngine.SENTINEL.length + clampedStart
            val e = RemoteImeDiffEngine.SENTINEL.length + clampedEnd
            val token = monitoredExtractToken
            if (token >= 0) {
                val et = ExtractedText().apply {
                    text = targetFull
                    startOffset = 0
                    partialStartOffset = -1
                    partialEndOffset = -1
                    selectionStart = s
                    selectionEnd = e
                }
                imm?.updateExtractedText(this, token, et)
            }
            imm?.updateSelection(this, s, e, -1, -1)
            // OEM landscape input bars (Huawei Celia / HarmonyOS / Laban Key "Gõ nội dung tại đây")
            // frequently read initial text in onStartInputView without GET_EXTRACTED_TEXT_MONITOR;
            // restartInput refreshes their text box live without closing or flickering the keyboard!
            if (textChanged && token < 0 && imm?.isActive(this) == true) {
                imm.restartInput(this)
            }
        }
    }

    private fun applyBufferSilently(fullText: String, caretEndInBody: Int, caretStartInBody: Int = caretEndInBody) {
        suppressWatcher = true
        try {
            val prefixLen = if (fullText.startsWith(RemoteImeDiffEngine.SENTINEL)) RemoteImeDiffEngine.SENTINEL.length else 0
            val bodyLen = (fullText.length - prefixLen).coerceAtLeast(0)
            val s = prefixLen + caretStartInBody.coerceIn(0, bodyLen)
            val e = prefixLen + caretEndInBody.coerceIn(caretStartInBody.coerceIn(0, bodyLen), bodyLen)
            lastSyncedText = fullText
            lastCaretInBody = (e - prefixLen).coerceIn(0, bodyLen)
            setText(fullText)
            setSelection(s.coerceIn(0, fullText.length), e.coerceIn(0, fullText.length))
        } finally {
            suppressWatcher = false
        }
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        monitoredExtractToken = -1
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.imeOptions = outAttrs.imeOptions or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : InputConnectionWrapper(base, true) {
            override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? {
                if (request != null) {
                    monitoredExtractToken = if ((flags and InputConnection.GET_EXTRACTED_TEXT_MONITOR) != 0) {
                        request.token
                    } else {
                        -1
                    }
                }
                return super.getExtractedText(request, flags)
            }
            private fun handleEmptyBoundaryDelete(beforeLength: Int, afterLength: Int): Boolean {
                val cur = text?.toString().orEmpty()
                val atEmptySentinel = cur.isEmpty() || cur == RemoteImeDiffEngine.SENTINEL
                if (beforeLength > 0 && atEmptySentinel) {
                    lastLocalEditMs = System.currentTimeMillis()
                    repeat(beforeLength.coerceAtMost(8)) {
                        onSpecialKey?.invoke("Backspace")
                    }
                    return true
                }
                if (afterLength > 0 && beforeLength == 0 && atEmptySentinel) {
                    lastLocalEditMs = System.currentTimeMillis()
                    repeat(afterLength.coerceAtMost(8)) {
                        onSpecialKey?.invoke("Delete")
                    }
                    return true
                }
                return false
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                if (handleEmptyBoundaryDelete(beforeLength, afterLength)) return true
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
                if (handleEmptyBoundaryDelete(beforeLength, afterLength)) return true
                return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            val cur = text?.toString().orEmpty()
                            if (cur.isEmpty() || cur == RemoteImeDiffEngine.SENTINEL || selectionEnd <= RemoteImeDiffEngine.SENTINEL.length) {
                                onSpecialKey?.invoke("Backspace")
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_FORWARD_DEL -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            val cur = text?.toString().orEmpty()
                            if (cur.isEmpty() || cur == RemoteImeDiffEngine.SENTINEL || selectionEnd >= cur.length) {
                                onSpecialKey?.invoke("Delete")
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("Enter")
                            return true
                        }
                        KeyEvent.KEYCODE_TAB -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("Tab")
                            return true
                        }
                        KeyEvent.KEYCODE_ESCAPE -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("Escape")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowLeft")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowRight")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowUp")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            lastLocalEditMs = System.currentTimeMillis()
                            if (!mirroredMode) resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowDown")
                            return true
                        }
                    }
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (onHardwareKeyEvent != null && WindowsKeyMapper.isPhysicalKeyboardEvent(event)) {
            if (onHardwareKeyEvent?.invoke(event) == true) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && onHardwareKeyEvent != null && WindowsKeyMapper.isPhysicalKeyboardEvent(event)) {
            if (onHardwareKeyEvent?.invoke(event) == true) return true
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.action == KeyEvent.ACTION_UP) {
            clearFocus()
            isFocusable = false
            isFocusableInTouchMode = false
            onKeyboardVisibilityHint?.invoke(false)
        }
        return super.onKeyPreIme(keyCode, event)
    }

    fun resetComposingBuffer() {
        applyBufferSilently(RemoteImeDiffEngine.SENTINEL, 0, 0)
    }

    private fun findHostActivity(): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    private var pendingShowRunnables: MutableList<Runnable> = mutableListOf()

    private fun cancelPendingShowRetries() {
        for (r in pendingShowRunnables) {
            removeCallbacks(r)
        }
        pendingShowRunnables.clear()
    }

    private fun isImeVisibleNow(): Boolean =
        ViewCompat.getRootWindowInsets(this)?.isVisible(WindowInsetsCompat.Type.ime()) == true

    private fun showImeNow() {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocusFromTouch()
        requestFocus()
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        if (imm != null) {
            // On Huawei HarmonyOS / MIUI / Android 11+, asynchronously focusing a previously
            // non-focusable EditText requires restartInput() so IMM binds `this` as servedView
            // BEFORE showSoftInput / WindowInsetsController.show(ime) is called!
            if (!imm.isActive(this)) {
                runCatching { imm.restartInput(this) }
            }
            @Suppress("DEPRECATION")
            val shown = imm.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            if (!shown) {
                @Suppress("DEPRECATION")
                imm.showSoftInput(this, InputMethodManager.SHOW_FORCED)
            }
        }
        findHostActivity()?.window?.let { win ->
            runCatching {
                WindowInsetsControllerCompat(win, this).show(WindowInsetsCompat.Type.ime())
            }
        }
    }

    fun openSoftKeyboard(preserveMirroredBuffer: Boolean = mirroredMode) {
        cancelPendingShowRetries()
        if (!preserveMirroredBuffer) {
            resetComposingBuffer()
        }
        if (isImeVisibleNow() && hasFocus()) {
            onKeyboardVisibilityHint?.invoke(true)
            return
        }
        showImeNow()
        onKeyboardVisibilityHint?.invoke(true)
        listOf(16L, 95L, 220L).forEach { delayMs ->
            val r = Runnable {
                if (!isFocusable) return@Runnable
                if (!isImeVisibleNow() || !hasFocus()) {
                    showImeNow()
                }
            }
            pendingShowRunnables.add(r)
            postDelayed(r, delayMs)
        }
    }

    fun hideSoftKeyboard() {
        cancelPendingShowRetries()
        resetComposingBuffer()
        findHostActivity()?.window?.let { win ->
            runCatching {
                WindowInsetsControllerCompat(win, this).hide(WindowInsetsCompat.Type.ime())
            }
        }
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(windowToken, 0)
        clearFocus()
        isFocusable = false
        isFocusableInTouchMode = false
        onKeyboardVisibilityHint?.invoke(false)
    }
}
