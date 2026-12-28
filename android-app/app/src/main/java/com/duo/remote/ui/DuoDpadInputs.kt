package com.duo.remote.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * TV / D-Pad-friendly OutlinedTextField that works seamlessly for BOTH Touch/Mouse AND TV Remotes:
 * - While browsing with D-Pad (`editing == false`), `readOnly = true` keeps the native orange focus
 *   border visible WITHOUT automatically popping up the Android TV on-screen keyboard and trapping
 *   D-Pad arrows inside Gboard!
 * - Pressing D-Pad Up / Down / Left / Right / Tab jumps cleanly to neighboring controls.
 * - Pressing OK (`DPAD_CENTER`) / `Enter`, tapping with touch/mouse, or typing on a hardware keyboard
 *   switches into active editing mode (`editing == true`) and opens the soft keyboard cleanly.
 * - After closing the soft keyboard with BACK, pressing D-Pad Up / Down immediately leaves edit mode
 *   and moves focus to the adjacent field without getting stuck.
 */
@Composable
fun DuoDpadOutlinedTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester,
    up: FocusRequester? = null,
    down: FocusRequester? = null,
    left: FocusRequester? = null,
    right: FocusRequester? = null,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    shape: Shape = RoundedCornerShape(14.dp),
    colors: TextFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = DuoColors.Accent,
        unfocusedBorderColor = DuoColors.Hairline,
        focusedTextColor = DuoColors.InkPrimary,
        unfocusedTextColor = DuoColors.InkPrimary
    ),
    onEnterWhileEditing: (() -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    var isFieldFocused by remember { mutableStateOf(false) }
    var reFocusingForEdit by remember { mutableStateOf(false) }

    // Touch / Mouse tap enters editing mode immediately on press so 1 tap opens keyboard as usual.
    LaunchedEffect(interactionSource) {
        interactionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Press && !editing) {
                onEditingChange(true)
            }
        }
    }

    // When entering editing mode, briefly cycle focus so Compose CoreTextField starts a fresh
    // InputMethodManager session even when the field already held D-Pad focus while readOnly=true.
    LaunchedEffect(editing) {
        if (editing) {
            reFocusingForEdit = true
            focusManager.clearFocus(force = true)
            delay(24L)
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
            delay(140L)
            reFocusingForEdit = false
        }
    }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        readOnly = !editing,
        interactionSource = interactionSource,
        modifier = modifier
            .focusRequester(focusRequester)
            .focusProperties {
                if (up != null) this.up = up
                if (down != null) this.down = down
                if (left != null) this.left = left
                if (right != null) this.right = right
            }
            .onFocusChanged { state ->
                isFieldFocused = state.isFocused
                if (!state.hasFocus && editing && !reFocusingForEdit) {
                    onEditingChange(false)
                }
            }
            .onPreviewKeyEvent { ev ->
                val isDown = ev.type == KeyEventType.KeyDown
                val isUp = ev.type == KeyEventType.KeyUp
                when (ev.key) {
                    Key.DirectionDown -> {
                        if (isDown && down != null) {
                            if (editing) {
                                onEditingChange(false)
                                keyboardController?.hide()
                            }
                            runCatching { down.requestFocus() }
                            true
                        } else false
                    }
                    Key.DirectionUp -> {
                        if (isDown && up != null) {
                            if (editing) {
                                onEditingChange(false)
                                keyboardController?.hide()
                            }
                            runCatching { up.requestFocus() }
                            true
                        } else false
                    }
                    Key.DirectionRight -> {
                        if (isDown && !editing && isFieldFocused && right != null) {
                            runCatching { right.requestFocus() }
                            true
                        } else false
                    }
                    Key.DirectionLeft -> {
                        if (isDown && !editing && isFieldFocused && left != null) {
                            runCatching { left.requestFocus() }
                            true
                        } else false
                    }
                    Key.Tab -> {
                        if (isDown && down != null) {
                            if (editing) {
                                onEditingChange(false)
                                keyboardController?.hide()
                            }
                            runCatching { down.requestFocus() }
                            true
                        } else false
                    }
                    Key.DirectionCenter -> {
                        if (!editing && isFieldFocused) {
                            // Consume KeyDown and open keyboard on KeyUp so Gboard TV never gets a stray press.
                            if (isUp) onEditingChange(true)
                            isDown || isUp
                        } else false
                    }
                    Key.Enter, Key.NumPadEnter -> {
                        if (!isFieldFocused) {
                            false
                        } else if (!editing) {
                            if (isUp) onEditingChange(true)
                            isDown || isUp
                        } else if (isDown) {
                            when {
                                onEnterWhileEditing != null -> {
                                    onEnterWhileEditing()
                                    true
                                }
                                down != null -> {
                                    onEditingChange(false)
                                    keyboardController?.hide()
                                    runCatching { down.requestFocus() }
                                    true
                                }
                                else -> false
                            }
                        } else false
                    }
                    else -> {
                        // Allow typing directly from a physical USB/Bluetooth keyboard without pressing OK first.
                        val unicode = ev.nativeKeyEvent.unicodeChar
                        if (isDown && !editing && isFieldFocused && unicode >= 32) {
                            onEditingChange(true)
                        }
                        false
                    }
                }
            },
        singleLine = singleLine,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        label = label,
        placeholder = placeholder,
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        shape = shape,
        colors = colors
    )
}
