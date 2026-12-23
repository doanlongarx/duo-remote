package com.duo.remote.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.KeyEventType as ComposeKeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.DUO_LANG_OPTIONS
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoCustomKeyBinding

private data class GuideSlide(
    val num: String,
    val tag: String,
    val title: String,
    val desc: String,
    val badges: List<String>
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnboardingOverlay(
    strings: DuoAndroidStrings,
    langPref: String,
    customKeys: Map<String, DuoCustomKeyBinding> = emptyMap(),
    learningSlot: String? = null,
    onStartLearnDpad: (String) -> Unit = {},
    onAssignPreset: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onLearnKeyCode: (Int) -> Boolean = { false },
    onOpenLanguagePicker: () -> Unit,
    onDismiss: () -> Unit
) {
    var step by remember { mutableIntStateOf(0) }

    val slides = listOf(
        GuideSlide("01", strings.step1Tag, strings.step1Title, strings.step1Desc, strings.step1Badges),
        GuideSlide("02", strings.step2Tag, strings.step2Title, strings.step2Desc, strings.step2Badges),
        GuideSlide("03", strings.step3Tag, strings.step3Title, strings.step3Desc, strings.step3Badges),
        GuideSlide("04", strings.step4Tag, strings.step4Title, strings.step4Desc, strings.step4Badges),
        GuideSlide(
            "05",
            "BƯỚC 05 · BÀN PHÍM & D-PAD",
            "Phím chức năng PC → Android (F1–F12)",
            "Khi chuột sang màn phụ Android: phím mũi tên = D-Pad, Tab/Alt+Tab/Win+Tab = Đa nhiệm (←/→ chọn, Enter mở, Esc tắt app), PrtSc = Chụp ảnh, Ctrl+C/X/V/Z/S/N/O/P, Win+E/I, Alt+F4, F8–F12 = Tự học D-Pad.",
            listOf("D-Pad · Đa nhiệm", "Tổ hợp Windows", "F8–F12 Tự học")
        )
    )
    val current = slides[step]
    val isLast = step == slides.lastIndex
    val currentLangLabel = DUO_LANG_OPTIONS.firstOrNull { it.code == langPref }?.shortLabel ?: "AUTO"
    val primaryFocusRequester = remember { FocusRequester() }
    val learnFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { primaryFocusRequester.requestFocus() }
    }
    LaunchedEffect(learningSlot) {
        if (learningSlot != null) {
            runCatching { learnFocusRequester.requestFocus() }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x990A0A0A))
                .focusRequester(learnFocusRequester)
                .onPreviewKeyEvent { ev ->
                    if (learningSlot != null &&
                        ev.type == ComposeKeyEventType.KeyDown &&
                        ev.nativeKeyEvent.repeatCount == 0
                    ) {
                        onLearnKeyCode(ev.nativeKeyEvent.keyCode)
                    } else {
                        false
                    }
                }
                .focusable()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
        val isWide = maxWidth >= 620.dp && maxWidth > maxHeight

        Column(
            modifier = Modifier
                .widthIn(max = if (isWide) 780.dp else 480.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(26.dp))
                .verticalScroll(rememberScrollState())
        ) {
            // Top bar: responsive 2-row header on portrait so Kicker, Index, F1-F12, Lang & Skip NEVER overflow!
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DuoColors.Canvas)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        EditorialKicker(strings.guideKicker)
                        Text(
                            text = "${current.num}/05",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = DuoColors.Accent,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = strings.guideSkip,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            color = DuoColors.InkPrimary
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = strings.guideSkip,
                            tint = DuoColors.InkPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (step == 4) DuoColors.ActivePillBg else DuoColors.Surface)
                            .border(1.dp, if (step == 4) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { step = if (step == 4) 0 else 4 }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Keyboard,
                            contentDescription = "F1-F12 Keymap",
                            tint = if (step == 4) DuoColors.OnActivePill else DuoColors.Accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "F1–F12",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            color = if (step == 4) DuoColors.OnActivePill else DuoColors.InkPrimary
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onOpenLanguagePicker() }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Language,
                            contentDescription = strings.languageTitle,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = currentLangLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            color = DuoColors.InkPrimary
                        )
                    }
                }
            }

            // Responsive Body: Slide 05 interactive Keymap + F9-F12, otherwise Side-by-side / Stacked
            if (step == 4) {
                KvmKeymapReferencePanel(
                    customKeys = customKeys,
                    learningSlot = learningSlot,
                    onStartLearnDpad = onStartLearnDpad,
                    onAssignPreset = onAssignPreset,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp)
                )
            } else if (isWide) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GuideIllustrationCanvas(
                        step = step,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1.62f)
                    )
                    GuideCopyColumn(
                        slide = current,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    GuideIllustrationCanvas(
                        step = step,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1.7f)
                    )
                    GuideCopyColumn(
                        slide = current,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Footer: Stacked cleanly on portrait so Back + Next/Done NEVER squeeze into a vertical sliver!
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.5.dp, DuoColors.Hairline)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    slides.forEachIndexed { idx, _ ->
                        Box(
                            modifier = Modifier
                                .padding(horizontal = 3.5.dp)
                                .width(if (idx == step) 26.dp else 9.dp)
                                .height(9.dp)
                                .clip(CircleShape)
                                .background(if (idx == step) DuoColors.Accent else Color(0xFF4A4642))
                                .duoInteractive(CircleShape) { step = idx }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (step > 0) {
                        OutlinedButton(
                            onClick = { step = (step - 1).coerceAtLeast(0) },
                            shape = CircleShape,
                            modifier = Modifier
                                .weight(1f)
                                .duoFocusRing(CircleShape)
                        ) {
                            Icon(Icons.Rounded.ArrowBack, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = strings.guideBack,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.InkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Button(
                        onClick = { if (isLast) onDismiss() else step += 1 },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isLast) DuoColors.Accent else DuoColors.ActivePillBg,
                            contentColor = if (isLast) DuoColors.OnAccent else DuoColors.OnActivePill
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(primaryFocusRequester)
                            .duoFocusRing(CircleShape)
                    ) {
                        Text(
                            text = if (isLast) strings.guideStart else strings.guideNext,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                        Spacer(Modifier.width(5.dp))
                        Icon(
                            imageVector = if (isLast) Icons.Rounded.Check else Icons.Rounded.ArrowForward,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GuideCopyColumn(slide: GuideSlide, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = slide.tag,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = DuoColors.Accent,
            letterSpacing = 1.sp
        )
        Text(
            text = slide.title,
            fontSize = 22.sp,
            lineHeight = 27.sp,
            fontWeight = FontWeight.Bold,
            color = DuoColors.InkPrimary
        )
        Text(
            text = slide.desc,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            color = DuoColors.InkSecondary
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            slide.badges.forEachIndexed { idx, badge ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (idx == 0) DuoColors.ActivePillBg else DuoColors.Canvas)
                        .border(
                            1.dp,
                            if (idx == 0) DuoColors.ActivePillBg else DuoColors.Hairline,
                            CircleShape
                        )
                        .padding(horizontal = 11.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = badge,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (idx == 0) DuoColors.OnActivePill else DuoColors.InkPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideIllustrationCanvas(step: Int, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(DuoColors.Canvas)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f

            when (step) {
                0 -> {
                    // Step 01: Overlapping PC (Dark) & Android (Pearlescent) + Terracotta 0ms Link
                    val r = (minOf(w, h) * 0.31f)
                    drawCircle(
                        color = DuoColors.Hairline,
                        radius = minOf(w, h) * 0.43f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 2.5f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
                    )
                    // Dark PC circle + crisp contrasting laptop icon
                    val darkCircleColor = Color(0xFF1F1E24)
                    drawCircle(color = darkCircleColor, radius = r, center = Offset(cx - r * 0.68f, cy))
                    drawCircle(color = DuoColors.Accent, radius = r, center = Offset(cx - r * 0.68f, cy), style = Stroke(width = 2.2f))
                    // Laptop outline inside
                    val lx = cx - r * 0.68f
                    drawRoundRect(
                        color = DuoColors.Accent,
                        topLeft = Offset(lx - r * 0.42f, cy - r * 0.28f),
                        size = Size(r * 0.84f, r * 0.50f),
                        cornerRadius = CornerRadius(6f, 6f),
                        style = Stroke(width = 3.2f)
                    )
                    drawLine(
                        color = DuoColors.Accent,
                        start = Offset(lx - r * 0.54f, cy + r * 0.32f),
                        end = Offset(lx + r * 0.54f, cy + r * 0.32f),
                        strokeWidth = 3.6f,
                        cap = StrokeCap.Round
                    )

                    // Pearlescent Android circle + crisp BLACK phone outline
                    val rx = cx + r * 0.68f
                    drawCircle(brush = pearlescentLightCircleBrush(), radius = r, center = Offset(rx, cy))
                    drawCircle(
                        color = DuoColors.Hairline,
                        radius = r,
                        center = Offset(rx, cy),
                        style = Stroke(width = 2f)
                    )
                    // Phone outline inside (always black on white circle!)
                    drawRoundRect(
                        color = Color(0xFF111113),
                        topLeft = Offset(rx - r * 0.24f, cy - r * 0.42f),
                        size = Size(r * 0.48f, r * 0.84f),
                        cornerRadius = CornerRadius(9f, 9f),
                        style = Stroke(width = 3.2f)
                    )
                    // Terracotta center spark
                    drawCircle(color = DuoColors.Accent, radius = r * 0.22f, center = Offset(cx, cy))
                    drawCircle(color = Color.White, radius = r * 0.08f, center = Offset(cx, cy))
                }

                1 -> {
                    // Step 02: Multi-Display (#1 Primary + #2 Extended + #3 Rotated)
                    drawRoundRect(
                        color = DuoColors.InkPrimary,
                        topLeft = Offset(w * 0.08f, h * 0.22f),
                        size = Size(w * 0.40f, h * 0.48f),
                        cornerRadius = CornerRadius(16f, 16f)
                    )
                    // #2 Extended screen
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(w * 0.53f, h * 0.26f),
                        size = Size(w * 0.24f, h * 0.42f),
                        cornerRadius = CornerRadius(14f, 14f)
                    )
                    drawRoundRect(
                        color = DuoColors.InkPrimary,
                        topLeft = Offset(w * 0.53f, h * 0.26f),
                        size = Size(w * 0.24f, h * 0.42f),
                        cornerRadius = CornerRadius(14f, 14f),
                        style = Stroke(width = 3f)
                    )
                    // #3 Portrait rotated screen
                    drawRoundRect(
                        color = Color.White,
                        topLeft = Offset(w * 0.81f, h * 0.18f),
                        size = Size(w * 0.12f, h * 0.54f),
                        cornerRadius = CornerRadius(12f, 12f)
                    )
                    drawRoundRect(
                        color = DuoColors.Accent,
                        topLeft = Offset(w * 0.81f, h * 0.18f),
                        size = Size(w * 0.12f, h * 0.54f),
                        cornerRadius = CornerRadius(12f, 12f),
                        style = Stroke(width = 2.6f)
                    )
                    // Drag path + touch ripple
                    drawLine(
                        color = DuoColors.Accent,
                        start = Offset(w * 0.36f, h * 0.47f),
                        end = Offset(w * 0.65f, h * 0.47f),
                        strokeWidth = 4f,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                    )
                    drawCircle(color = DuoColors.AccentSoft, radius = minOf(w, h) * 0.10f, center = Offset(w * 0.65f, h * 0.47f))
                    drawCircle(color = DuoColors.Accent, radius = minOf(w, h) * 0.04f, center = Offset(w * 0.65f, h * 0.47f))
                }

                2 -> {
                    // Step 03: Hi-Res Vinyl + 2 Pre-Cached 100% Synced Receivers
                    val vr = minOf(w, h) * 0.30f
                    val vx = w * 0.30f
                    drawCircle(color = DuoColors.InkPrimary, radius = vr, center = Offset(vx, cy))
                    drawCircle(color = Color(0x33FFFFFF), radius = vr * 0.72f, center = Offset(vx, cy), style = Stroke(width = 2f))
                    drawCircle(color = Color(0x44FFFFFF), radius = vr * 0.46f, center = Offset(vx, cy), style = Stroke(width = 2f))
                    drawCircle(color = DuoColors.Accent, radius = vr * 0.22f, center = Offset(vx, cy))
                    drawCircle(color = DuoColors.InkPrimary, radius = vr * 0.07f, center = Offset(vx, cy))

                    // Sync lines to receivers
                    drawLine(color = DuoColors.Accent, start = Offset(vx + vr, cy - 10f), end = Offset(w * 0.60f, h * 0.32f), strokeWidth = 3f)
                    drawLine(color = DuoColors.Accent, start = Offset(vx + vr, cy + 10f), end = Offset(w * 0.60f, h * 0.68f), strokeWidth = 3f)

                    // Receiver 1 card + 100% fill bar
                    drawRoundRect(color = Color.White, topLeft = Offset(w * 0.60f, h * 0.20f), size = Size(w * 0.32f, h * 0.24f), cornerRadius = CornerRadius(14f, 14f))
                    drawRoundRect(color = DuoColors.Hairline, topLeft = Offset(w * 0.60f, h * 0.20f), size = Size(w * 0.32f, h * 0.24f), cornerRadius = CornerRadius(14f, 14f), style = Stroke(2f))
                    drawRoundRect(color = DuoColors.Accent, topLeft = Offset(w * 0.64f, h * 0.34f), size = Size(w * 0.24f, 8f), cornerRadius = CornerRadius(4f, 4f))

                    // Receiver 2 card + 100% fill bar
                    drawRoundRect(color = Color.White, topLeft = Offset(w * 0.60f, h * 0.56f), size = Size(w * 0.32f, h * 0.24f), cornerRadius = CornerRadius(14f, 14f))
                    drawRoundRect(color = DuoColors.Hairline, topLeft = Offset(w * 0.60f, h * 0.56f), size = Size(w * 0.32f, h * 0.24f), cornerRadius = CornerRadius(14f, 14f), style = Stroke(2f))
                    drawRoundRect(color = DuoColors.InkPrimary, topLeft = Offset(w * 0.64f, h * 0.70f), size = Size(w * 0.24f, 8f), cornerRadius = CornerRadius(4f, 4f))
                }

                else -> {
                    // Step 04: Hardware Network Bonding Mesh (Helpers -> Primary Speed Boost)
                    drawRoundRect(color = Color.White, topLeft = Offset(w * 0.08f, h * 0.18f), size = Size(w * 0.26f, h * 0.22f), cornerRadius = CornerRadius(14f, 14f))
                    drawRoundRect(color = DuoColors.Hairline, topLeft = Offset(w * 0.08f, h * 0.18f), size = Size(w * 0.26f, h * 0.22f), cornerRadius = CornerRadius(14f, 14f), style = Stroke(2f))

                    drawRoundRect(color = Color.White, topLeft = Offset(w * 0.08f, h * 0.60f), size = Size(w * 0.26f, h * 0.22f), cornerRadius = CornerRadius(14f, 14f))
                    drawRoundRect(color = DuoColors.Hairline, topLeft = Offset(w * 0.08f, h * 0.60f), size = Size(w * 0.26f, h * 0.22f), cornerRadius = CornerRadius(14f, 14f), style = Stroke(2f))

                    drawLine(color = DuoColors.Accent, start = Offset(w * 0.35f, h * 0.29f), end = Offset(w * 0.62f, cy - 8f), strokeWidth = 4.5f, cap = StrokeCap.Round)
                    drawLine(color = DuoColors.InkPrimary, start = Offset(w * 0.35f, h * 0.71f), end = Offset(w * 0.62f, cy + 8f), strokeWidth = 4.5f, cap = StrokeCap.Round)

                    // Primary Hub Node
                    val pr = minOf(w, h) * 0.29f
                    drawCircle(color = DuoColors.InkPrimary, radius = pr, center = Offset(w * 0.76f, cy))
                    drawCircle(color = DuoColors.Accent, radius = pr * 0.38f, center = Offset(w * 0.76f, cy), style = Stroke(width = 4f))
                    drawCircle(color = Color.White, radius = pr * 0.16f, center = Offset(w * 0.76f, cy))
                }
            }
        }
    }
}

private val KVM_KEYMAP_ENTRIES = listOf(
    "↑ ↓ ← →" to "Điều hướng D-Pad",
    "Enter" to "OK / Mở app đang chọn",
    "Insert / Esc" to "Lùi (Back) · Home / Tắt app",
    "Backspace / Del" to "Xóa ký tự (như Windows)",
    "Cuộn (Bản đồ)" to "Phóng to / Thu nhỏ (Zoom)",
    "Tab · Alt/Win+Tab" to "Đa nhiệm (←/→, Enter, Esc)",
    "Home / End" to "Play/Pause · Dừng nhạc/video",
    "PgUp / PgDn" to "Bài trước/sau · Giữ để tua",
    "PrtSc · Win" to "Chụp ảnh · Trợ lý giọng nói",
    "F1 / F2 / F3" to "Tắt tiếng / Giảm / Tăng âm",
    "F4 / F5 / F6" to "Mic · Giảm / Tăng sáng",
    "F7 · Alt+F4" to "Xoay màn · Tắt app hiện tại",
    "Ctrl+C/X/V/Z" to "Chép / Cắt / Dán / Hoàn tác",
    "Ctrl+S/N/O/P" to "Lưu / Mới / Mở tệp / In",
    "Win+E · Win+I" to "Quản lý tệp · Cài đặt",
    "F8–F12" to "Tự thêm hoặc Tự học D-Pad",
    "Phím chữ / số" to "Giữ nguyên nhập liệu gốc"
)

private val F_CUSTOM_PRESETS = listOf(
    Triple("android_action", "recents", "Đa nhiệm"),
    Triple("android_action", "take_screenshot", "Chụp màn"),
    Triple("android_action", "notifications", "Thông báo"),
    Triple("android_action", "quick_settings", "Cài đặt nhanh"),
    Triple("android_action", "power", "Menu nguồn")
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KvmKeymapReferencePanel(
    customKeys: Map<String, DuoCustomKeyBinding>,
    learningSlot: String?,
    onStartLearnDpad: (String) -> Unit,
    onAssignPreset: (String, String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "BẢN ĐỒ PHÍM KHI CHUỘT Ở MÀN PHỤ ANDROID",
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp,
            color = DuoColors.Accent
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = 3
        ) {
            KVM_KEYMAP_ENTRIES.forEach { (keyLabel, desc) ->
                Column(
                    modifier = Modifier
                        .widthIn(min = 148.dp, max = 230.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = keyLabel,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = desc,
                        fontSize = 11.sp,
                        color = DuoColors.InkSecondary
                    )
                }
            }
        }

        Text(
            text = if (learningSlot != null) {
                "ĐANG HỌC CHO $learningSlot — Hãy bấm 1 nút bất kỳ trên D-Pad Android..."
            } else {
                "PHÍM TÙY CHỌN F8–F12 (TỰ THÊM HOẶC TỰ HỌC TỪ D-PAD)"
            },
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            color = if (learningSlot != null) DuoColors.Accent else DuoColors.InkSecondary
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("F8", "F9", "F10", "F11", "F12").forEach { slot ->
                val binding = customKeys[slot] ?: DuoCustomKeyBinding(slot)
                val isLearning = learningSlot == slot
                Column(
                    modifier = Modifier
                        .widthIn(min = 160.dp, max = 350.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (isLearning) Color(0xFFFFF4EE) else DuoColors.Canvas)
                        .border(
                            1.dp,
                            if (isLearning) DuoColors.Accent else DuoColors.Hairline,
                            RoundedCornerShape(12.dp)
                        )
                        .padding(9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = slot,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            color = DuoColors.Accent
                        )
                        Text(
                            text = if (isLearning) "Chờ bấm D-Pad..." else binding.label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = DuoColors.InkPrimary
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (isLearning) DuoColors.Accent else DuoColors.ActivePillBg)
                                .duoInteractive(CircleShape) { onStartLearnDpad(slot) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (isLearning) "Đang chờ..." else "Học D-Pad",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isLearning) DuoColors.OnAccent else DuoColors.OnActivePill
                            )
                        }
                        F_CUSTOM_PRESETS.forEach { (kind, act, lbl) ->
                            val selected = binding.kind == kind && binding.action == act
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) DuoColors.Accent else DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { onAssignPreset(slot, kind, act, lbl) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = lbl,
                                    fontSize = 10.sp,
                                    color = if (selected) DuoColors.OnAccent else DuoColors.InkPrimary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
