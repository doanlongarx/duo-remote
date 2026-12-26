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
    val needsReset: Boolean = false
)

/**
 * Pure, unit-testable IME composition diff engine.
 * Supports Vietnamese Telex/VNI live composing, English autocorrect, swipe-typing,
 * emoji surrogate pairs, and Backspace on empty buffer via a leading sentinel char.
 */
object RemoteImeDiffEngine {
    const val SENTINEL = "\u200B"

    fun compute(previous: String, current: String, hasComposingSpan: Boolean = false): ImeTextDiff {
        if (current.isEmpty()) {
            // User pressed Backspace and deleted the leading sentinel -> send single Backspace
            val extraDeletes = (previous.length - SENTINEL.length).coerceAtLeast(0)
            return ImeTextDiff(
                deleteBefore = extraDeletes + 1,
                insertText = "",
                needsReset = true
            )
        }

        // If the sentinel was somehow replaced/missing at index 0, treat entire current as replacement
        if (!current.startsWith(SENTINEL)) {
            val prevBody = if (previous.startsWith(SENTINEL)) previous.substring(SENTINEL.length) else previous
            val clean = current.replace(SENTINEL, "")
            return ImeTextDiff(
                deleteBefore = prevBody.length,
                insertText = clean,
                needsReset = !hasComposingSpan
            )
        }

        val prevBody = if (previous.startsWith(SENTINEL)) previous.substring(SENTINEL.length) else previous
        val currBody = current.substring(SENTINEL.length)

        var common = 0
        val minLen = minOf(prevBody.length, currBody.length)
        while (common < minLen && prevBody[common] == currBody[common]) {
            common++
        }
        // Never split a UTF-16 surrogate pair (emoji / astral Unicode)
        if (common > 0 && Character.isHighSurrogate(prevBody[common - 1])) {
            common--
        }

        val deleteBefore = prevBody.length - common
        val insertText = currBody.substring(common)
        val endedWord = !hasComposingSpan && currBody.isNotEmpty() && (
            currBody.endsWith(' ') ||
                currBody.endsWith('\n') ||
                currBody.length >= 24
            )

        return ImeTextDiff(
            deleteBefore = deleteBefore,
            insertText = insertText,
            needsReset = endedWord
        )
    }
}

/**
 * Invisible native EditText bridge that lets the Android Host's OWN default system keyboard
 * (Gboard, Laban Key, Huawei Celia, Samsung Keyboard, etc.) type directly into any controlled
 * Android or Windows text box with full Vietnamese Telex/VNI, autocorrect, emoji, Backspace & Enter.
 */
class RemoteHostImeBridge(context: Context) : EditText(context) {

    var onTextDelta: ((deleteBefore: Int, text: String) -> Unit)? = null
    var onSpecialKey: ((key: String) -> Unit)? = null
    var onKeyboardVisibilityHint: ((visible: Boolean) -> Unit)? = null

    private var lastSyncedText: String = RemoteImeDiffEngine.SENTINEL
    private var suppressWatcher = false

    init {
        setBackgroundColor(Color.TRANSPARENT)
        setTextColor(Color.TRANSPARENT)
        setHintTextColor(Color.TRANSPARENT)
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
                resetComposingBuffer()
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

                val composingStart = BaseInputConnection.getComposingSpanStart(s)
                val composingEnd = BaseInputConnection.getComposingSpanEnd(s)
                val hasComposing = composingStart >= 0 && composingEnd > composingStart

                val diff = RemoteImeDiffEngine.compute(lastSyncedText, current, hasComposing)

                if (diff.insertText == "\n" && diff.deleteBefore == 0) {
                    onSpecialKey?.invoke("Enter")
                    resetComposingBuffer()
                    return
                }

                if (diff.deleteBefore > 0 || diff.insertText.isNotEmpty()) {
                    onTextDelta?.invoke(diff.deleteBefore, diff.insertText)
                }

                if (diff.needsReset) {
                    resetComposingBuffer()
                } else {
                    lastSyncedText = current
                }
            }
        })
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        outAttrs.imeOptions = outAttrs.imeOptions or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : InputConnectionWrapper(base, true) {
            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                val cur = text?.toString().orEmpty()
                if (beforeLength > 0 && (cur.isEmpty() || cur == RemoteImeDiffEngine.SENTINEL)) {
                    for (i in 0 until beforeLength.coerceAtMost(8)) {
                        onSpecialKey?.invoke("Backspace")
                    }
                    return true
                }
                return super.deleteSurroundingText(beforeLength, afterLength)
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DEL -> {
                            val cur = text?.toString().orEmpty()
                            if (cur.isEmpty() || cur == RemoteImeDiffEngine.SENTINEL) {
                                onSpecialKey?.invoke("Backspace")
                                return true
                            }
                        }
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("Enter")
                            return true
                        }
                        KeyEvent.KEYCODE_TAB -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("Tab")
                            return true
                        }
                        KeyEvent.KEYCODE_ESCAPE -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("Escape")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowLeft")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowRight")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowUp")
                            return true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            resetComposingBuffer()
                            onSpecialKey?.invoke("ArrowDown")
                            return true
                        }
                    }
                }
                return super.sendKeyEvent(event)
            }
        }
    }

    override fun onKeyPreIme(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && event?.action == KeyEvent.ACTION_UP) {
            clearFocus()
            isFocusable = false
            isFocusableInTouchMode = false
            onKeyboardVisibilityHint?.invoke(false)
        }
        return super.onKeyPreIme(keyCode, event)
    }

    fun resetComposingBuffer() {
        suppressWatcher = true
        try {
            lastSyncedText = RemoteImeDiffEngine.SENTINEL
            setText(RemoteImeDiffEngine.SENTINEL)
            setSelection(RemoteImeDiffEngine.SENTINEL.length)
        } finally {
            suppressWatcher = false
        }
    }

    private fun findHostActivity(): Activity? {
        var cur: Context? = context
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    private fun showImeNow() {
        isFocusable = true
        isFocusableInTouchMode = true
        requestFocusFromTouch()
        requestFocus()
        findHostActivity()?.window?.let { win ->
            runCatching {
                WindowInsetsControllerCompat(win, this).show(WindowInsetsCompat.Type.ime())
            }
        }
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        @Suppress("DEPRECATION")
        val shown = imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT) ?: false
        if (!shown) {
            @Suppress("DEPRECATION")
            imm?.showSoftInput(this, InputMethodManager.SHOW_FORCED)
        }
    }

    fun openSoftKeyboard() {
        resetComposingBuffer()
        val alreadyVisible = ViewCompat.getRootWindowInsets(this)
            ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (alreadyVisible && hasFocus()) {
            onKeyboardVisibilityHint?.invoke(true)
            return
        }
        showImeNow()
        onKeyboardVisibilityHint?.invoke(true)
        post { showImeNow() }
        postDelayed({
            if (!isFocusable) return@postDelayed
            val imeVisible = ViewCompat.getRootWindowInsets(this)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
            if (!imeVisible) {
                showImeNow()
            }
        }, 120L)
    }

    fun hideSoftKeyboard() {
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
