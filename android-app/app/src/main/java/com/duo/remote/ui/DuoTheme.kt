package com.duo.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object DuoColors {
    val Canvas = Color(0xFFF6F4F0)
    val Surface = Color(0xFFFFFFFF)
    val Subtle = Color(0xFFEEEBE5)
    val InkPrimary = Color(0xFF0A0A0A)
    val InkSecondary = Color(0xFF5F5C57)
    val InkMuted = Color(0xFF9A968F)
    val Accent = Color(0xFFD95D24)
    val AccentSoft = Color(0x1FD95D24)
    val Hairline = Color(0xFFE4E0D8)
    val DarkStage = Color(0xFF0D0D0D)
}

private val DuoLightScheme = lightColorScheme(
    primary = DuoColors.InkPrimary,
    onPrimary = Color.White,
    secondary = DuoColors.Accent,
    onSecondary = Color.White,
    background = DuoColors.Canvas,
    onBackground = DuoColors.InkPrimary,
    surface = DuoColors.Surface,
    onSurface = DuoColors.InkPrimary,
    outline = DuoColors.Hairline
)

@Composable
fun DuoTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DuoLightScheme, content = content)
}

/**
 * D-Pad focus highlight ring ONLY (no extra clickable modifier) — safe to attach to
 * Material Button / OutlinedButton which already handle Touch, Mouse, and D-Pad clicks natively!
 */
fun Modifier.duoFocusRing(shape: Shape = CircleShape): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) Modifier.border(2.5.dp, DuoColors.Accent, shape)
            else Modifier
        )
}

/**
 * First-class D-Pad, Keyboard, Mouse, and Touch interactive modifier for custom Box/Row elements.
 * Draws a crisp burnt-terracotta focus outline whenever focused via D-Pad / TV Remote / Arrow Keys.
 */
fun Modifier.duoInteractive(
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    onClick: () -> Unit
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .then(
            if (focused) Modifier.border(2.5.dp, DuoColors.Accent, shape)
            else Modifier
        )
        .onKeyEvent { ev ->
            if (enabled && ev.type == KeyEventType.KeyUp &&
                (ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter || ev.key == Key.Spacebar)
            ) {
                onClick()
                true
            } else {
                false
            }
        }
        .clickable(enabled = enabled, onClick = onClick)
}

/**
 * Interactive modifier supporting short tap/click/OK AND hold/long-press (Mouse, Touch, or D-Pad OK >= 480ms).
 */
fun Modifier.duoInteractiveHoldable(
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    onLongClick: () -> Unit,
    onClick: () -> Unit
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    var okDownAtMs by remember { mutableLongStateOf(0L) }
    var okLongTriggered by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val holdScope = rememberCoroutineScope()

    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .then(
            if (focused) Modifier.border(2.5.dp, DuoColors.Accent, shape)
            else Modifier
        )
        .onKeyEvent { ev ->
            val isOk = ev.key == Key.DirectionCenter ||
                ev.key == Key.Enter ||
                ev.key == Key.NumPadEnter ||
                ev.key == Key.Spacebar
            if (!enabled || !isOk) return@onKeyEvent false
            when (ev.type) {
                KeyEventType.KeyDown -> {
                    if (okDownAtMs == 0L) {
                        okDownAtMs = System.currentTimeMillis()
                        okLongTriggered = false
                        holdJob?.cancel()
                        holdJob = holdScope.launch {
                            delay(480L)
                            if (okDownAtMs > 0L && !okLongTriggered) {
                                okLongTriggered = true
                                onLongClick()
                            }
                        }
                    }
                    true
                }
                KeyEventType.KeyUp -> {
                    holdJob?.cancel()
                    holdJob = null
                    val wasLong = okLongTriggered ||
                        (okDownAtMs > 0L && System.currentTimeMillis() - okDownAtMs >= 480L)
                    okDownAtMs = 0L
                    okLongTriggered = false
                    if (wasLong) {
                        true
                    } else {
                        onClick()
                        true
                    }
                }
                else -> false
            }
        }
        .pointerInput(enabled) {
            detectTapGestures(
                onLongPress = {
                    if (enabled) onLongClick()
                },
                onTap = {
                    if (enabled) onClick()
                }
            )
        }
        .focusable(enabled)
}

/**
 * Responsive screen classification supporting ALL resolutions in both Portrait & Landscape.
 */
data class DuoLayoutMetrics(
    val isLandscape: Boolean,
    val isWide: Boolean,
    val horizontalPad: Dp,
    val circleDiameter: Dp,
    val headlineSizeSp: Float
)

fun computeLayoutMetrics(maxWidth: Dp, maxHeight: Dp): DuoLayoutMetrics {
    val isLandscape = maxWidth > maxHeight
    val isWide = maxWidth >= 640.dp && (isLandscape || maxWidth >= 720.dp)
    val minSide = if (maxWidth < maxHeight) maxWidth else maxHeight
    val circle = if (isWide) {
        (minSide * 0.35f).coerceIn(144.dp, 192.dp)
    } else {
        (minSide * 0.48f).coerceIn(144.dp, 206.dp)
    }
    return DuoLayoutMetrics(
        isLandscape = isLandscape,
        isWide = isWide,
        horizontalPad = if (isWide) 24.dp else 16.dp,
        circleDiameter = circle,
        headlineSizeSp = when {
            maxWidth < 380.dp -> 22f
            isWide -> 26f
            else -> 25f
        }
    )
}

@Composable
fun EditorialKicker(label: String, textColor: Color = DuoColors.InkPrimary) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Canvas(modifier = Modifier.size(width = 7.dp, height = 7.dp)) {
            val p = Path().apply {
                moveTo(size.width, 0f)
                lineTo(0f, size.height / 2f)
                lineTo(size.width, size.height)
                close()
            }
            drawPath(p, DuoColors.Accent)
        }
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = textColor,
            letterSpacing = 0.2.sp
        )
        Canvas(modifier = Modifier.size(width = 7.dp, height = 7.dp)) {
            val p = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width, size.height / 2f)
                lineTo(0f, size.height)
                close()
            }
            drawPath(p, DuoColors.Accent)
        }
    }
}

@Composable
fun EditorialIndexRule(current: String, total: String = "04") {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text = current, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = DuoColors.InkPrimary)
        Spacer(Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .width(36.dp)
                .height(1.5.dp)
                .background(DuoColors.Accent)
        )
        Spacer(Modifier.width(10.dp))
        Text(text = total, fontSize = 12.sp, color = DuoColors.InkMuted)
    }
}

@Composable
fun DualWeightHeadline(segments: List<Pair<String, Boolean>>, fontSizeSp: Float = 26f) {
    Text(
        text = buildAnnotatedString {
            segments.forEach { (text, isBold) ->
                withStyle(
                    SpanStyle(
                        fontWeight = if (isBold) FontWeight.Bold else FontWeight.Light,
                        color = DuoColors.InkPrimary
                    )
                ) {
                    append(text)
                }
            }
        },
        fontSize = fontSizeSp.sp,
        lineHeight = (fontSizeSp * 1.18f).sp,
        letterSpacing = (-0.5).sp
    )
}

fun pearlescentLightCircleBrush(): Brush = Brush.radialGradient(
    colorStops = arrayOf(
        0.0f to Color(0xFF8C8A86),
        0.22f to Color(0xFFD0CECA),
        0.46f to Color(0xFFF2F0EC),
        0.74f to Color(0xFFFFFFFF)
    ),
    center = Offset(58f, 58f),
    radius = 460f
)

@Composable
fun DuoLogoMark() {
    Box(modifier = Modifier.size(width = 28.dp, height = 18.dp)) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .align(Alignment.CenterStart)
                .background(DuoColors.InkPrimary, CircleShape)
        )
        Box(
            modifier = Modifier
                .size(14.dp)
                .align(Alignment.CenterEnd)
                .background(Color.White, CircleShape)
                .border(1.dp, Color(0x260A0A0A), CircleShape)
        )
    }
}
