package com.duo.remote.ui

import android.os.Build
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Tablet
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.SuperDeviceEngine
import com.duo.remote.core.SuperDeviceFormFactor
import com.duo.remote.core.SuperDeviceNode
import com.duo.remote.network.AndroidAccountSyncSnapshot
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

private fun iconForFormFactor(form: SuperDeviceFormFactor): ImageVector = when (form) {
    SuperDeviceFormFactor.LAPTOP -> Icons.Default.Computer
    SuperDeviceFormFactor.TABLET -> Icons.Default.Tablet
    SuperDeviceFormFactor.TV -> Icons.Default.Tv
    SuperDeviceFormFactor.SPEAKER -> Icons.Default.Speaker
    SuperDeviceFormFactor.PHONE -> Icons.Default.Smartphone
}

/**
 * Ultra-minimalist Apple / Huawei Super Device Orbital Stage styled in DUO's warm editorial palette.
 * - Concentric soft burnt-orange rings around THIS device's hub orb
 * - Connected devices magnetically dock onto the center orb's rim
 * - Tap OR drag any device orb to the center orb -> instant zero-question Smart Auto-Connect
 *   (automatically picks USB 0ms -> LAN -> Direct VPN -> Embedded Windows RDP / DUO H.264)
 * - Long-press any orb -> sleek floating action capsule (Điều khiển · Màn hình phụ · Gửi tệp · Ngắt)
 */
@Composable
fun SuperDeviceScreen(
    selfName: String,
    selfFormFactor: SuperDeviceFormFactor,
    devices: List<SuperDeviceNode>,
    connectingKey: String?,
    bulkBusy: Boolean = false,
    statusHint: String,
    internetError: String?,
    accountSync: AndroidAccountSyncSnapshot,
    activeControlLabel: String,
    onReturnToControl: () -> Unit,
    onSmartConnect: (SuperDeviceNode) -> Unit,
    onExtendScreen: (SuperDeviceNode) -> Unit,
    onProjectMode: (SuperDeviceNode, String) -> Unit = { n, m -> if (m == "extend") onExtendScreen(n) else onSmartConnect(n) },
    onOpenDisplayMode: () -> Unit = {},
    onSendFiles: (SuperDeviceNode) -> Unit,
    onDisconnectDevice: (SuperDeviceNode) -> Unit,
    onRenameDevice: (SuperDeviceNode, String) -> Unit,
    onRemoveDevice: (SuperDeviceNode) -> Unit,
    onToggleAllDevices: () -> Unit,
    onOpenAccountDialog: () -> Unit
) {
    var showOfflineDevices by remember { mutableStateOf(false) }
    var actionSheetKey by remember { mutableStateOf<String?>(null) }
    var renameTargetNode by remember { mutableStateOf<SuperDeviceNode?>(null) }
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffsetX by remember { mutableFloatStateOf(0f) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var nearCenter by remember { mutableStateOf(false) }
    var pullingAwayKey by remember { mutableStateOf<String?>(null) }
    var hubPulseEpoch by remember { mutableIntStateOf(0) }

    val hubRipple = remember { Animatable(0f) }
    LaunchedEffect(hubPulseEpoch) {
        hubRipple.snapTo(0f)
        hubRipple.animateTo(1f, tween(860, easing = FastOutSlowInEasing))
    }

    val floatTransition = rememberInfiniteTransition(label = "superOrbFloat")
    val floatPhase by floatTransition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "superOrbFloatPhase"
    )

    val centerScale by animateFloatAsState(
        targetValue = if (nearCenter) 1.11f else 1.0f,
        animationSpec = tween(220, easing = FastOutSlowInEasing),
        label = "centerMagnetScale"
    )

    val liveSheetNode = remember(actionSheetKey, devices) {
        actionSheetKey?.let { key -> devices.firstOrNull { it.key == key } }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoColors.Canvas)
            .pointerInput(Unit) {
                detectTapGestures(onTap = { actionSheetKey = null })
            }
    ) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val hPx = with(density) { maxHeight.toPx() }
        if (wPx < 2f || hPx < 2f) return@BoxWithConstraints
        val minDimPx = minOf(wPx, hPx)

        val cx = wPx * 0.5f
        val cy = hPx * 0.56f
        val centerRadiusDp = (with(density) { (minDimPx * 0.125f).toDp() }).coerceIn(44.dp, 54.dp)
        val orbRadiusDp = (with(density) { (minDimPx * 0.086f).toDp() }).coerceIn(30.dp, 36.dp)
        val centerRadiusPx = with(density) { centerRadiusDp.toPx() }
        val orbRadiusPx = with(density) { orbRadiusDp.toPx() }
        val dockedOrbitPx = centerRadiusPx + orbRadiusPx - with(density) { 4.dp.toPx() }
        val minOrbitPx = centerRadiusPx + orbRadiusPx * 2.5f
        val maxOrbitPx = maxOf(minOrbitPx + 1f, with(density) { 210.dp.toPx() })
        val outerOrbitPx = (minDimPx * 0.36f).coerceIn(minOrbitPx, maxOrbitPx)

        val accentColor = DuoColors.Accent
        val isDark = DuoColors.isDark

        // 1. Concentric Huawei Super Device radar rings in DUO warm orange palette
        Canvas(modifier = Modifier.fillMaxSize()) {
            val r0 = centerRadiusPx + with(density) { 38.dp.toPx() }
            val r1 = outerOrbitPx
            val r2 = outerOrbitPx + with(density) { 64.dp.toPx() }
            val r3 = outerOrbitPx + with(density) { 128.dp.toPx() }
            val center = Offset(cx, cy)

            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        accentColor.copy(alpha = if (isDark) 0.24f else 0.18f),
                        accentColor.copy(alpha = if (isDark) 0.10f else 0.07f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = r3
                ),
                radius = r3,
                center = center
            )

            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.11f else 0.08f),
                radius = r0,
                center = center
            )
            drawCircle(
                color = accentColor.copy(alpha = if (nearCenter) 0.65f else if (isDark) 0.22f else 0.14f),
                radius = r0,
                center = center,
                style = Stroke(width = if (nearCenter) 4f else 2f)
            )
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.06f else 0.045f),
                radius = r1,
                center = center
            )
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.18f else 0.12f),
                radius = r1,
                center = center,
                style = Stroke(width = 1.6f)
            )
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.12f else 0.08f),
                radius = r2,
                center = center,
                style = Stroke(width = 1.4f)
            )
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.08f else 0.05f),
                radius = r3,
                center = center,
                style = Stroke(width = 1.2f)
            )

            // Expanding warm radar ripple emitted from center Host orb on open & tap
            val rp = hubRipple.value
            if (rp > 0.01f && rp < 0.99f) {
                drawCircle(
                    color = accentColor.copy(alpha = (1f - rp) * 0.55f),
                    radius = centerRadiusPx + (outerOrbitPx * 1.45f) * rp,
                    center = center,
                    style = Stroke(width = 3f * (1f - rp * 0.5f))
                )
            }

            // Subtle glowing orbital dust dots
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.36f else 0.26f),
                radius = with(density) { 3.5.dp.toPx() },
                center = Offset(cx - r1 * 0.72f, cy - r1 * 0.68f)
            )
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.30f else 0.22f),
                radius = with(density) { 5.dp.toPx() },
                center = Offset(cx + r1 * 0.56f, cy - r1 * 0.82f)
            )
        }

        // 2. Quick-return pill when an active control session is already running
        if (activeControlLabel.isNotBlank()) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), CircleShape)
                    .duoInteractive(CircleShape) { onReturnToControl() }
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Accent)
                )
                Text(
                    text = activeControlLabel,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Mở →",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.Accent
                )
            }
        }

        val dockedDevices = remember(devices) { devices.filter { it.connected } }
        val offlineDevices = remember(devices) { devices.filter { !it.connected && !it.online } }
        val orbitalDevices = remember(devices, showOfflineDevices) {
            devices.filter { !it.connected && (showOfflineDevices || it.online) }
        }

        // 3. Center Hub Orb: THIS DEVICE — 1st tap connects all secondary devices, 2nd tap disconnects all
        // Outer Box is intentionally UNCLIPPED so the top-right connected count badge renders crisply outside the circle rim!
        val centerHubFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(120L)
            runCatching { centerHubFocus.requestFocus() }
        }
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (cx - centerRadiusPx).roundToInt(),
                        (cy - centerRadiusPx).roundToInt()
                    )
                }
                .size(centerRadiusDp * 2)
                .graphicsLayer {
                    scaleX = centerScale
                    scaleY = centerScale
                },
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .shadow(elevation = 16.dp, shape = CircleShape, ambientColor = DuoColors.Accent, spotColor = DuoColors.Accent)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(
                            colors = listOf(Color(0xFFF48144), Color(0xFFD95D24), Color(0xFFB34212))
                        )
                    )
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    .focusRequester(centerHubFocus)
                    .duoInteractive(CircleShape, focusColor = Color.White) {
                        actionSheetKey = null
                        hubPulseEpoch++
                        onToggleAllDevices()
                    },
                contentAlignment = Alignment.Center
            ) {
                if (bulkBusy) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.6.dp,
                        modifier = Modifier.size(centerRadiusDp * 0.72f)
                    )
                } else {
                    Icon(
                        imageVector = iconForFormFactor(selfFormFactor),
                        contentDescription = selfName,
                        tint = Color.White,
                        modifier = Modifier.size(centerRadiusDp * 0.82f)
                    )
                }
            }
            if (dockedDevices.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = 2.dp, y = (-2).dp)
                        .size(24.dp)
                        .shadow(elevation = 4.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.5.dp, DuoColors.Accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${dockedDevices.size}",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoColors.Accent,
                        maxLines = 1
                    )
                }
            }
        }

        // Center device name
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (cx - with(density) { 80.dp.toPx() }).roundToInt(),
                        (cy + centerRadiusPx + with(density) { 10.dp.toPx() }).roundToInt()
                    )
                }
                .width(160.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = selfName,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = DuoColors.InkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }

        // 4. Surrounding Device Orbs (bloom radially outward from Host orb, then float weightlessly)
        val dockedAngles = listOf(-215.0, -325.0, -185.0, -355.0, -245.0, -295.0)
        val allPositioned = remember(dockedDevices, orbitalDevices, cx, cy, dockedOrbitPx, outerOrbitPx) {
            buildList {
                dockedDevices.forEachIndexed { idx, node ->
                    val deg = dockedAngles[idx % dockedAngles.size]
                    val rad = deg * PI / 180.0
                    val r = dockedOrbitPx + (idx / dockedAngles.size) * orbRadiusPx * 1.6f
                    add(Triple(node, (cx + cos(rad) * r).toFloat(), (cy + sin(rad) * r).toFloat()))
                }
                val count = orbitalDevices.size
                orbitalDevices.forEachIndexed { idx, node ->
                    val deg = when {
                        count == 1 -> -90.0
                        count == 2 -> if (idx == 0) -135.0 else -45.0
                        count == 3 -> listOf(-162.0, -90.0, -18.0)[idx]
                        count <= 5 -> {
                            val span = 184.0
                            val start = -90.0 - span / 2.0
                            start + (span * idx) / (count - 1).coerceAtLeast(1)
                        }
                        else -> -90.0 + (360.0 * idx) / count
                    }
                    val rad = deg * PI / 180.0
                    val r = if (count > 5 && idx % 2 == 1) outerOrbitPx + orbRadiusPx * 1.15f else outerOrbitPx
                    add(Triple(node, (cx + cos(rad) * r).toFloat(), (cy + sin(rad) * r).toFloat()))
                }
            }
        }

        allPositioned.forEachIndexed { orbIndex, (node, targetX, targetY) ->
            key(node.key) {
            val docked = node.connected
            val isDragging = draggingKey == node.key
            val isPullingAway = pullingAwayKey == node.key
            val isConnecting = connectingKey == node.key

            // Radial burst outward from Host center orb (cx, cy) -> orbital position
            val burstProgress = remember { Animatable(0f) }
            LaunchedEffect(Unit) {
                delay((orbIndex.coerceAtMost(9)) * 42L)
                burstProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = 0.74f,
                        stiffness = Spring.StiffnessLow
                    )
                )
            }

            val animX by animateDpAsState(
                targetValue = with(density) { targetX.toDp() },
                animationSpec = tween(420, easing = FastOutSlowInEasing),
                label = "orbX_${node.key}"
            )
            val animY by animateDpAsState(
                targetValue = with(density) { targetY.toDp() },
                animationSpec = tween(420, easing = FastOutSlowInEasing),
                label = "orbY_${node.key}"
            )

            val p = burstProgress.value
            val settledX = with(density) { animX.toPx() }
            val settledY = with(density) { animY.toPx() }
            val seedPhase = remember(node.key) { (node.key.hashCode() and 0xFF) * 0.085f }
            val floatAmpPx = with(density) { (if (docked) 2.2.dp else 5.2.dp).toPx() } * p.coerceIn(0f, 1f)
            val floatDx = if (isDragging) 0f else cos((floatPhase + seedPhase).toDouble()).toFloat() * floatAmpPx * 0.55f
            val floatDy = if (isDragging) 0f else sin((floatPhase + seedPhase * 1.3f).toDouble()).toFloat() * floatAmpPx

            val drawX = if (isDragging) targetX + dragOffsetX else cx + (settledX - cx) * p + floatDx
            val drawY = if (isDragging) targetY + dragOffsetY else cy + (settledY - cy) * p + floatDy
            val diameterDp = if (docked) orbRadiusDp * 1.72f else orbRadiusDp * 2f
            val boxHalfW = with(density) { 58.dp.toPx() }
            val halfOrbPx = with(density) { (diameterDp / 2f).toPx() }
            val orbScale = 0.30f + 0.70f * p.coerceIn(0f, 1.06f)

            Column(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            (drawX - boxHalfW).roundToInt(),
                            (drawY - halfOrbPx).roundToInt()
                        )
                    }
                    .graphicsLayer {
                        scaleX = orbScale
                        scaleY = orbScale
                        alpha = p.coerceIn(0f, 1f)
                    }
                    .width(116.dp)
                    .pointerInput(node.key, targetX, targetY, docked) {
                        val detachThresholdPx = dockedOrbitPx + orbRadiusPx * 1.45f
                        detectDragGestures(
                            onDragStart = {
                                draggingKey = node.key
                                dragOffsetX = 0f
                                dragOffsetY = 0f
                                nearCenter = false
                                pullingAwayKey = null
                            },
                            onDragCancel = {
                                draggingKey = null
                                dragOffsetX = 0f
                                dragOffsetY = 0f
                                nearCenter = false
                                pullingAwayKey = null
                            },
                            onDragEnd = {
                                val dist = hypot(
                                    (targetX + dragOffsetX - cx).toDouble(),
                                    (targetY + dragOffsetY - cy).toDouble()
                                ).toFloat()
                                val pulledAway = docked && dist >= detachThresholdPx
                                val snapped = !docked && dist <= centerRadiusPx + orbRadiusPx * 1.05f
                                draggingKey = null
                                dragOffsetX = 0f
                                dragOffsetY = 0f
                                nearCenter = false
                                pullingAwayKey = null
                                if (pulledAway) {
                                    actionSheetKey = null
                                    onDisconnectDevice(node)
                                } else if (snapped) {
                                    actionSheetKey = null
                                    onSmartConnect(node)
                                }
                            },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                dragOffsetX += dragAmount.x
                                dragOffsetY += dragAmount.y
                                val dist = hypot(
                                    (targetX + dragOffsetX - cx).toDouble(),
                                    (targetY + dragOffsetY - cy).toDouble()
                                ).toFloat()
                                if (docked) {
                                    pullingAwayKey = if (dist >= detachThresholdPx) node.key else null
                                    nearCenter = false
                                } else {
                                    pullingAwayKey = null
                                    nearCenter = dist <= centerRadiusPx + orbRadiusPx * 1.0f
                                }
                            }
                        )
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Outer Box is intentionally UNCLIPPED so the bottom-right status dot renders cleanly on the orb rim!
                Box(
                    modifier = Modifier.size(diameterDp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .shadow(
                                elevation = if (docked) 10.dp else 8.dp,
                                shape = CircleShape,
                                ambientColor = if (docked) DuoColors.Accent else Color.Black,
                                spotColor = if (docked) DuoColors.Accent else Color.Black
                            )
                            .clip(CircleShape)
                            .background(
                                if (docked) {
                                    Brush.radialGradient(
                                        colors = listOf(Color(0xFFF0834A), Color(0xFFD95D24), Color(0xFFB84414))
                                    )
                                } else if (isDark) {
                                    Brush.radialGradient(
                                        colors = listOf(Color(0xFF2E2E37), Color(0xFF1C1C22))
                                    )
                                } else {
                                    Brush.radialGradient(
                                        colors = listOf(Color(0xFFFFFFFF), Color(0xFFF1EDE6))
                                    )
                                }
                            )
                            .border(
                                width = if (isPullingAway) 2.5.dp else if (docked) 2.dp else 1.dp,
                                color = if (isPullingAway) Color(0xFFEF4444) else if (docked) DuoColors.Canvas else DuoColors.Hairline,
                                shape = CircleShape
                            )
                            .duoInteractiveHoldable(
                                shape = CircleShape,
                                focusColor = if (docked) Color.White else DuoColors.Accent,
                                onLongClick = { actionSheetKey = node.key },
                                onClick = {
                                    actionSheetKey = null
                                    onSmartConnect(node)
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isConnecting) {
                            CircularProgressIndicator(
                                color = if (docked) Color.White else DuoColors.Accent,
                                strokeWidth = 2.4.dp,
                                modifier = Modifier.size(diameterDp * 0.44f)
                            )
                        } else {
                            Icon(
                                imageVector = iconForFormFactor(node.formFactor),
                                contentDescription = node.name,
                                tint = if (docked) {
                                    Color.White
                                } else if (node.online) {
                                    DuoColors.InkPrimary
                                } else {
                                    DuoColors.InkMuted
                                },
                                modifier = Modifier.size(diameterDp * 0.44f)
                            )
                        }
                    }

                    // Crisp unclipped status dot on EVERY secondary device (green = connected, orange = online, grey = offline)
                    val dotColor = when {
                        docked -> Color(0xFF22C55E)
                        node.online -> DuoColors.Accent
                        else -> DuoColors.InkMuted
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (-1).dp, y = (-1).dp)
                            .size(if (docked) 11.dp else 12.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                            .border(2.dp, DuoColors.Canvas, CircleShape)
                    )
                }

                Text(
                    text = node.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (node.online || docked) DuoColors.InkPrimary else DuoColors.InkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    lineHeight = 14.5.sp
                )
            }
            }
        }

        // 5. Minimal Bottom-Right Corner Controls: Display Mode/Layout icon (when connected) + Offline Devices dot
        Row(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (dockedDevices.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .shadow(elevation = 4.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) {
                            actionSheetKey = null
                            onOpenDisplayMode()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.GridView,
                        contentDescription = "Chế độ màn hình & bố trí",
                        tint = DuoColors.InkSecondary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            if (offlineDevices.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .shadow(elevation = if (showOfflineDevices) 8.dp else 4.dp, shape = CircleShape)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(
                            width = if (showOfflineDevices) 1.5.dp else 1.dp,
                            color = if (showOfflineDevices) DuoColors.Accent else DuoColors.Hairline,
                            shape = CircleShape
                        )
                        .duoInteractive(CircleShape) { showOfflineDevices = !showOfflineDevices },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(if (showOfflineDevices) 10.dp else 8.dp)
                            .clip(CircleShape)
                            .background(if (showOfflineDevices) DuoColors.Accent else DuoColors.InkMuted)
                    )
                }
            }
        }

        // 6. Minimal Floating Quick Action Sheet (shown on long-press — displays #index, IP, route, Display modes + Rename/Delete)
        if (liveSheetNode != null) {
            SuperDeviceActionSheet(
                node = liveSheetNode,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 62.dp),
                onDismiss = { actionSheetKey = null },
                onSmartConnect = {
                    actionSheetKey = null
                    onSmartConnect(liveSheetNode)
                },
                onProjectMode = { mode ->
                    actionSheetKey = null
                    onProjectMode(liveSheetNode, mode)
                },
                onSendFiles = {
                    actionSheetKey = null
                    onSendFiles(liveSheetNode)
                },
                onDisconnect = {
                    actionSheetKey = null
                    onDisconnectDevice(liveSheetNode)
                },
                onOpenRename = {
                    actionSheetKey = null
                    renameTargetNode = liveSheetNode
                },
                onDelete = {
                    actionSheetKey = null
                    onRemoveDevice(liveSheetNode)
                }
            )
        }

        if (renameTargetNode != null) {
            SuperDeviceRenameDialog(
                node = renameTargetNode!!,
                onConfirm = { newName ->
                    val target = renameTargetNode!!
                    renameTargetNode = null
                    onRenameDevice(target, newName)
                },
                onDelete = {
                    val target = renameTargetNode!!
                    renameTargetNode = null
                    onRemoveDevice(target)
                },
                onDismiss = { renameTargetNode = null }
            )
        }

        // 7. Quiet Bottom Status / Single-line Gmail or Phone Sync Pill
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                pullingAwayKey != null -> {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, Color(0xFFEF4444).copy(alpha = 0.6f), CircleShape)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.PowerSettingsNew,
                            contentDescription = null,
                            tint = Color(0xFFEF4444),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Thả ra để ngắt kết nối khỏi Host",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFEF4444)
                        )
                    }
                }
                !internetError.isNullOrBlank() -> {
                    Text(
                        text = internetError,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFFEF4444),
                        textAlign = TextAlign.Center
                    )
                }
                statusHint.isNotBlank() -> {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Accent.copy(alpha = 0.4f), CircleShape)
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            color = DuoColors.Accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = statusHint,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary
                        )
                    }
                }
                !accountSync.signedIn -> {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onOpenAccountDialog() }
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(
                            Icons.Default.VerifiedUser,
                            contentDescription = null,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Đăng nhập Gmail / SĐT để đồng bộ mọi thiết bị",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                devices.isEmpty() -> {
                    Text(
                        text = "Đang tìm thiết bị xung quanh và trong tài khoản ${accountSync.identifier}",
                        fontSize = 11.5.sp,
                        color = DuoColors.InkMuted,
                        textAlign = TextAlign.Center
                    )
                }
                allPositioned.isEmpty() && offlineDevices.isNotEmpty() -> {
                    Text(
                        text = "Chưa có thiết bị trực tuyến · Chạm chấm góc phải dưới để mở ${offlineDevices.size} máy ngoại tuyến",
                        fontSize = 11.sp,
                        color = DuoColors.InkMuted,
                        textAlign = TextAlign.Center
                    )
                }
                else -> {
                    Text(
                        text = "Chạm tâm kết nối / ngắt tất cả · Ấn giữ thiết bị để xem IP, đổi tên hoặc xóa",
                        fontSize = 11.sp,
                        color = DuoColors.InkMuted,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun SuperDeviceActionSheet(
    node: SuperDeviceNode,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
    onSmartConnect: () -> Unit,
    onProjectMode: (String) -> Unit,
    onSendFiles: () -> Unit,
    onDisconnect: () -> Unit,
    onOpenRename: () -> Unit,
    onDelete: () -> Unit
) {
    val ipLabel = node.lanIp.takeIf { it.isNotBlank() && it != "127.0.0.1" }
        ?: node.discoveredHost?.ip?.takeIf { it.isNotBlank() && it != "127.0.0.1" }
        ?: if (node.route == com.duo.remote.core.SmartRouteKind.USB) "USB 0ms" else "Internet P2P"
    val primaryActionFocus = remember { FocusRequester() }
    LaunchedEffect(node.key) {
        delay(60L)
        runCatching { primaryActionFocus.requestFocus() }
    }

    Column(
        modifier = modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .shadow(16.dp, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Accent)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = "#${node.displayIndex}",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White
                )
            }
            Text(
                text = node.name,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.InkPrimary,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = ipLabel,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkSecondary
                )
            }
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.AccentSoft)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = node.routeBadge,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.Accent
                )
            }
            Box(
                modifier = Modifier
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(DuoColors.Subtle)
                    .duoInteractive(CircleShape) { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Đóng",
                    tint = DuoColors.InkSecondary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SuperActionPill(
                label = "Điều khiển",
                icon = Icons.Default.Monitor,
                primary = true,
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(primaryActionFocus),
                onClick = onSmartConnect
            )
            if (node.os == "windows" || node.connected) {
                SuperActionPill(
                    label = "Mở rộng",
                    icon = Icons.Default.Tablet,
                    modifier = Modifier.weight(1f),
                    onClick = { onProjectMode("extend") }
                )
                SuperActionPill(
                    label = "Nhân bản",
                    icon = Icons.Default.ContentCopy,
                    modifier = Modifier.weight(1f),
                    onClick = { onProjectMode("duplicate") }
                )
            } else {
                SuperActionPill(
                    label = "Gửi tệp",
                    icon = Icons.Default.FolderOpen,
                    modifier = Modifier.weight(1f),
                    onClick = onSendFiles
                )
            }
        }

        if (node.os == "windows" || node.connected) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SuperActionPill(
                    label = "Chỉ màn phụ",
                    icon = Icons.Default.Tv,
                    modifier = Modifier.weight(1f),
                    onClick = { onProjectMode("second_only") }
                )
                SuperActionPill(
                    label = "Gửi tệp",
                    icon = Icons.Default.FolderOpen,
                    modifier = Modifier.weight(1f),
                    onClick = onSendFiles
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SuperActionPill(
                label = "Đổi tên",
                icon = Icons.Default.Edit,
                modifier = Modifier.weight(1f),
                onClick = onOpenRename
            )
            if (node.connected) {
                SuperActionPill(
                    label = "Ngắt",
                    icon = Icons.Default.PowerSettingsNew,
                    danger = true,
                    modifier = Modifier.weight(1f),
                    onClick = onDisconnect
                )
            }
            SuperActionPill(
                label = "Xóa",
                icon = Icons.Default.DeleteOutline,
                danger = true,
                modifier = Modifier.weight(1f),
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun SuperDeviceRenameDialog(
    node: SuperDeviceNode,
    onConfirm: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var nameDraft by remember(node.key) { mutableStateOf(node.name) }
    var editingName by remember { mutableStateOf(false) }
    val nameFieldFocus = remember { FocusRequester() }
    val saveBtnFocus = remember { FocusRequester() }
    val deleteBtnFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { nameFieldFocus.requestFocus() }
    }
    val ipLabel = node.lanIp.takeIf { it.isNotBlank() && it != "127.0.0.1" }
        ?: if (node.route == com.duo.remote.core.SmartRouteKind.USB) "USB 0ms" else "Internet P2P"

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.88f)
                .widthIn(max = 380.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Accent)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text("#${node.displayIndex}", fontSize = 10.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                }
                Text(
                    text = "Đổi tên / Xóa thiết bị",
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = ipLabel,
                    fontSize = 10.5.sp,
                    color = DuoColors.InkSecondary
                )
            }

            DuoDpadOutlinedTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it },
                modifier = Modifier.fillMaxWidth(),
                focusRequester = nameFieldFocus,
                down = saveBtnFocus,
                editing = editingName,
                onEditingChange = { editingName = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(
                    onDone = {
                        editingName = false
                        val clean = nameDraft.trim()
                        if (clean.isNotEmpty()) onConfirm(clean)
                    }
                ),
                onEnterWhileEditing = {
                    editingName = false
                    val clean = nameDraft.trim()
                    if (clean.isNotEmpty()) onConfirm(clean)
                },
                placeholder = { Text("Nhập tên thiết bị...", fontSize = 12.5.sp) },
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DuoColors.Accent,
                    unfocusedBorderColor = DuoColors.Hairline,
                    focusedTextColor = DuoColors.InkPrimary,
                    unfocusedTextColor = DuoColors.InkPrimary
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SuperActionPill(
                    label = "Lưu tên",
                    icon = Icons.Default.Check,
                    primary = true,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(saveBtnFocus)
                        .focusProperties {
                            up = nameFieldFocus
                            right = deleteBtnFocus
                        },
                    onClick = {
                        val clean = nameDraft.trim()
                        if (clean.isNotEmpty()) onConfirm(clean)
                    }
                )
                SuperActionPill(
                    label = "Xóa thiết bị",
                    icon = Icons.Default.DeleteOutline,
                    danger = true,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(deleteBtnFocus)
                        .focusProperties {
                            up = nameFieldFocus
                            left = saveBtnFocus
                        },
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
private fun SuperActionPill(
    label: String,
    icon: ImageVector,
    primary: Boolean = false,
    danger: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = when {
        primary -> DuoColors.Accent
        else -> DuoColors.Canvas
    }
    val border = when {
        primary -> DuoColors.Accent
        danger -> Color(0x66EF4444)
        else -> DuoColors.Hairline
    }
    val fg = when {
        primary -> Color.White
        danger -> Color(0xFFEF4444)
        else -> DuoColors.InkPrimary
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, border, CircleShape)
            .duoInteractive(CircleShape, focusColor = if (primary) Color.White else DuoColors.Accent) { onClick() }
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(15.dp))
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Clean Apple-style Gmail / Phone Account Sync dialog for Minimalist mode.
 */
@Composable
fun MinimalAccountSyncDialog(
    accountSync: AndroidAccountSyncSnapshot,
    onSignIn: (type: String, identifier: String, syncPassword: String) -> Pair<Boolean, String?>,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit,
    onDismiss: () -> Unit
) {
    var loginType by remember { mutableStateOf("email") }
    var identifier by remember { mutableStateOf("") }
    var syncPassword by remember { mutableStateOf("") }
    var showPass by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var editingIdentifier by remember { mutableStateOf(false) }
    var editingPassword by remember { mutableStateOf(false) }

    val closeBtnFocus = remember { FocusRequester() }
    val emailTabFocus = remember { FocusRequester() }
    val phoneTabFocus = remember { FocusRequester() }
    val identifierFieldFocus = remember { FocusRequester() }
    val passwordFieldFocus = remember { FocusRequester() }
    val togglePassFocus = remember { FocusRequester() }
    val submitBtnFocus = remember { FocusRequester() }
    val syncNowBtnFocus = remember { FocusRequester() }
    val signOutBtnFocus = remember { FocusRequester() }

    LaunchedEffect(accountSync.signedIn) {
        delay(90L)
        runCatching {
            if (accountSync.signedIn) syncNowBtnFocus.requestFocus()
            else identifierFieldFocus.requestFocus()
        }
    }

    val performSubmit: () -> Unit = {
        val (ok, msg) = onSignIn(loginType, identifier.trim(), syncPassword)
        if (!ok) {
            err = msg ?: "Không thể đăng nhập đồng bộ."
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (accountSync.signedIn) "Tài khoản DUO" else "Đăng nhập đồng bộ",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .focusRequester(closeBtnFocus)
                        .focusProperties {
                            down = if (accountSync.signedIn) syncNowBtnFocus else emailTabFocus
                        }
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(14.dp))
                }
            }

            if (accountSync.signedIn) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = accountSync.identifier,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Tự động đồng bộ thiết bị & chọn kết nối mượt nhất",
                            fontSize = 11.sp,
                            color = DuoColors.InkSecondary
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onSyncNow() },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(syncNowBtnFocus)
                            .focusProperties {
                                up = closeBtnFocus
                                right = signOutBtnFocus
                            }
                            .duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Đồng bộ", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            onSignOut()
                            onDismiss()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(signOutBtnFocus)
                            .focusProperties {
                                up = closeBtnFocus
                                left = syncNowBtnFocus
                            }
                            .duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Đăng xuất", fontSize = 12.sp, color = DuoColors.Accent)
                    }
                }
            } else {
                Text(
                    text = "Đăng nhập cùng Gmail hoặc Số điện thoại trên các thiết bị để chạm là kết nối — ở nhà hay qua 4G.",
                    fontSize = 12.sp,
                    color = DuoColors.InkSecondary,
                    lineHeight = 17.sp
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tabs = listOf(
                        Triple("email", "Gmail / Email", emailTabFocus),
                        Triple("phone", "Số điện thoại", phoneTabFocus)
                    )
                    tabs.forEach { (id, label, tabReq) ->
                        val active = loginType == id
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (active) DuoColors.Accent else Color.Transparent)
                                .focusRequester(tabReq)
                                .focusProperties {
                                    up = closeBtnFocus
                                    down = identifierFieldFocus
                                    if (id == "email") right = phoneTabFocus else left = emailTabFocus
                                }
                                .duoInteractive(
                                    shape = CircleShape,
                                    focusColor = if (active) Color.White else DuoColors.Accent
                                ) {
                                    loginType = id
                                    err = null
                                }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (active) Color.White else DuoColors.InkSecondary
                            )
                        }
                    }
                }

                DuoDpadOutlinedTextField(
                    value = identifier,
                    onValueChange = { identifier = it; err = null },
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = identifierFieldFocus,
                    up = if (loginType == "email") emailTabFocus else phoneTabFocus,
                    down = passwordFieldFocus,
                    editing = editingIdentifier,
                    onEditingChange = { editingIdentifier = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (loginType == "email") KeyboardType.Email else KeyboardType.Phone,
                        imeAction = ImeAction.Next
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = {
                            editingIdentifier = false
                            editingPassword = true
                        }
                    ),
                    onEnterWhileEditing = {
                        editingIdentifier = false
                        editingPassword = true
                    },
                    placeholder = {
                        Text(
                            if (loginType == "email") "tenban@gmail.com" else "0901 234 567",
                            fontSize = 12.5.sp
                        )
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                DuoDpadOutlinedTextField(
                    value = syncPassword,
                    onValueChange = { syncPassword = it; err = null },
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = passwordFieldFocus,
                    up = identifierFieldFocus,
                    down = submitBtnFocus,
                    right = togglePassFocus,
                    editing = editingPassword,
                    onEditingChange = { editingPassword = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            editingPassword = false
                            if (identifier.isNotBlank() && syncPassword.length >= 4) {
                                performSubmit()
                            } else {
                                runCatching { submitBtnFocus.requestFocus() }
                            }
                        }
                    ),
                    onEnterWhileEditing = {
                        editingPassword = false
                        if (identifier.isNotBlank() && syncPassword.length >= 4) {
                            performSubmit()
                        } else {
                            runCatching { submitBtnFocus.requestFocus() }
                        }
                    },
                    placeholder = { Text("Mật khẩu đồng bộ (dùng chung các máy)", fontSize = 12.5.sp) },
                    visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showPass = !showPass },
                            modifier = Modifier
                                .focusRequester(togglePassFocus)
                                .focusProperties {
                                    up = identifierFieldFocus
                                    down = submitBtnFocus
                                    left = passwordFieldFocus
                                }
                                .duoFocusRing(CircleShape)
                        ) {
                            Icon(
                                if (showPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                                tint = DuoColors.InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                if (!err.isNullOrBlank()) {
                    Text(text = err!!, fontSize = 11.5.sp, color = Color(0xFFEF4444))
                }

                Button(
                    onClick = performSubmit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .focusRequester(submitBtnFocus)
                        .focusProperties {
                            up = passwordFieldFocus
                        }
                        .duoFocusRing(CircleShape, Color.White),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuoColors.Accent,
                        contentColor = Color.White
                    )
                ) {
                    Text("Đăng nhập & Đồng bộ", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

fun currentAndroidFormFactor(widthPx: Int, heightPx: Int): SuperDeviceFormFactor {
    return SuperDeviceEngine.classifyFormFactor(
        name = Build.MODEL ?: "Android",
        os = "android",
        screenWidth = widthPx,
        screenHeight = heightPx
    )
}
