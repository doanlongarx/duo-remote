package com.duo.remote.ui

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.AndroidHostClient
import com.duo.remote.core.AppUpdateInfo
import com.duo.remote.core.AppUpdater
import com.duo.remote.core.BluetoothShareHelper
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoLogEntry
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.InstallerSendState
import com.duo.remote.core.PendingAndroidStreamReq
import com.duo.remote.core.SuperDeviceEngine
import com.duo.remote.network.AndroidAccountSyncSnapshot
import com.duo.remote.network.HotspotSyncState
import com.duo.remote.network.NetworkSpeedDialog
import com.duo.remote.network.NetworkSpeedMonitor
import com.duo.remote.network.NetworkSpeedSnapshot
import com.duo.remote.network.speedColorForScore
import kotlinx.coroutines.launch

/**
 * Extracted minimalist & advanced chrome Composables so MainActivityKt.DuoAndroidApp stays
 * far below Android ART's 256-register verifier limit on Huawei EMUI / HarmonyOS & Android 12+.
 */
@Composable
fun DuoMinimalTopBar(
    isHost: Boolean,
    accountSync: AndroidAccountSyncSnapshot,
    updateAvailable: Boolean,
    hasBattery: Boolean = false,
    batteryPct: Int = 100,
    batteryCharging: Boolean = false,
    onLogoSpeedTest: () -> Unit = {},
    onOpenAccount: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var clockText by remember {
        mutableStateOf(
            java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        )
    }
    LaunchedEffect(Unit) {
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        while (true) {
            clockText = fmt.format(java.util.Date())
            kotlinx.coroutines.delay(15_000L)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onLogoSpeedTest() }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                DuoLogoMark(isHost = isHost)
                Text(
                    text = "DUO",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.4.sp,
                    color = DuoColors.InkPrimary
                )
            }
            // Subtle muted light-grey version + tiny vertically stacked clock & battery % right next to it
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(start = 1.dp)
            ) {
                Text(
                    text = "v${AppUpdater.CURRENT_VERSION}",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = DuoColors.InkMuted,
                    maxLines = 1,
                    softWrap = false
                )
                Column(
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = clockText,
                        fontSize = 8.sp,
                        lineHeight = 9.sp,
                        fontWeight = FontWeight.Medium,
                        color = DuoColors.InkMuted,
                        maxLines = 1,
                        softWrap = false
                    )
                    if (hasBattery) {
                        Text(
                            text = if (batteryCharging) "⚡$batteryPct%" else "$batteryPct%",
                            fontSize = 8.sp,
                            lineHeight = 9.sp,
                            fontWeight = FontWeight.Medium,
                            color = DuoColors.InkMuted,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(
                        1.dp,
                        if (accountSync.signedIn) DuoColors.Accent.copy(alpha = 0.4f) else DuoColors.Hairline,
                        CircleShape
                    )
                    .duoInteractive(CircleShape) { onOpenAccount() }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (accountSync.signedIn) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                    )
                    Text(
                        text = accountSync.identifier,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 135.dp)
                    )
                } else {
                    Icon(
                        Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = DuoColors.Accent,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "Đăng nhập",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (updateAvailable) DuoColors.Accent else DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .duoInteractive(
                        shape = CircleShape,
                        focusColor = if (updateAvailable) Color.White else DuoColors.Accent
                    ) { onOpenSettings() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Cài đặt",
                    tint = if (updateAvailable) DuoColors.OnAccent else DuoColors.InkPrimary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
fun DuoLogoSpeedToastCard(
    visible: Boolean,
    testing: Boolean,
    snapshot: NetworkSpeedSnapshot,
    modifier: Modifier = Modifier
) {
    if (!visible) return
    val accent = speedColorForScore(snapshot.score)
    val signalText = snapshot.rssiDbm?.let { dbm ->
        val pct = ((dbm + 100) * 2).coerceIn(0, 100)
        val strength = when {
            dbm >= -55 -> "Rất mạnh"
            dbm >= -67 -> "Mạnh"
            dbm >= -78 -> "Khá"
            else -> "Yếu"
        }
        "${snapshot.linkType} · ${dbm}dBm ($pct% · $strength)"
    } ?: snapshot.linkType

    Row(
        modifier = modifier
            .padding(top = 52.dp, start = 14.dp, end = 14.dp)
            .widthIn(max = 460.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
            .background(DuoColors.Surface)
            .border(1.2.dp, if (testing) DuoColors.Accent else accent, androidx.compose.foundation.shape.RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (testing) {
            androidx.compose.material3.CircularProgressIndicator(
                color = DuoColors.Accent,
                strokeWidth = 2.2.dp,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "Đang đo tốc độ & cường độ mạng...",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = DuoColors.InkPrimary
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(accent)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = snapshot.ratingLabel,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White
                        )
                    }
                    Text(
                        text = "↓ ${String.format(java.util.Locale.US, "%.1f", snapshot.downloadMbps)} Mbps · ↑ ${String.format(java.util.Locale.US, "%.1f", snapshot.uploadMbps)} Mbps · ${snapshot.pingMs}ms",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = signalText,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = DuoColors.InkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
fun DuoStatusBanners(
    installerStatusBanner: String?,
    updateStatusText: String,
    screenBlanked: Boolean,
    projectSecondOnlyLabel: String,
    onDismissInstallerBanner: () -> Unit,
    onDismissUpdateStatus: () -> Unit,
    onRestoreBlankedScreen: () -> Unit
) {
    if (!installerStatusBanner.isNullOrBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DuoColors.Accent)
                .padding(horizontal = 18.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = installerStatusBanner,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = DuoColors.OnAccent,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "✕",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.OnAccent,
                modifier = Modifier
                    .duoInteractive(CircleShape) { onDismissInstallerBanner() }
                    .padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }

    if (updateStatusText.isNotBlank()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(DuoColors.InkPrimary)
                .padding(horizontal = 18.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(updateStatusText, fontSize = 11.sp, color = DuoColors.OnInkPrimary)
            Text(
                "Dismiss",
                fontSize = 11.sp,
                color = DuoColors.Accent,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.duoInteractive(CircleShape) { onDismissUpdateStatus() }
            )
        }
    }

    if (screenBlanked) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0A0A0A))
                .duoInteractive(androidx.compose.foundation.shape.RoundedCornerShape(0.dp)) {
                    onRestoreBlankedScreen()
                }
                .padding(horizontal = 18.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "$projectSecondOnlyLabel (Dimmed)",
                fontSize = 11.sp,
                color = Color(0xFF9C9993)
            )
            Text(
                "Tap to Restore",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.Accent
            )
        }
    }
}

@Composable
fun DuoMinimalBottomBar(
    tab: Int,
    streamActive: Boolean,
    onSelectTab: (Int) -> Unit
) {
    val minimalTabs = listOf(
        0 to "Thiết bị",
        3 to "Âm thanh",
        2 to "Tệp tin"
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(DuoColors.Canvas)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(CircleShape)
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, CircleShape)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            minimalTabs.forEach { (idx, label) ->
                val active = tab == idx
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (active) DuoColors.ActivePillBg else Color.Transparent)
                        .duoInteractive(CircleShape) { onSelectTab(idx) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        color = if (active) DuoColors.OnActivePill else DuoColors.InkSecondary
                    )
                }
            }
        }
    }
}

@Composable
fun DuoAdvancedBottomBar(
    tab: Int,
    strings: DuoAndroidStrings,
    onSelectTab: (Int) -> Unit,
    onFocusUpToContent: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline)
    ) {
        val narrowPortrait = maxWidth < 560.dp
        val ultraCompact = maxWidth < 380.dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (narrowPortrait) 6.dp else 12.dp,
                    vertical = if (narrowPortrait) 6.dp else 8.dp
                ),
            horizontalArrangement = if (narrowPortrait) Arrangement.spacedBy(4.dp) else Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf(
                0 to ("01" to strings.navConnect),
                1 to ("02" to strings.navDisplay),
                2 to ("03" to strings.navFiles),
                3 to ("04" to if (narrowPortrait && strings.navMusic.length > 10) "Âm thanh" else strings.navMusic)
            ).forEach { (idx, pair) ->
                val active = tab == idx
                Row(
                    modifier = (if (narrowPortrait) Modifier.weight(1f) else Modifier)
                        .clip(CircleShape)
                        .background(if (active) DuoColors.ActivePillBg else Color.Transparent)
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp && (tab == 0 || tab == 2)) {
                                onFocusUpToContent()
                                true
                            } else false
                        }
                        .duoInteractive(CircleShape) { onSelectTab(idx) }
                        .padding(
                            horizontal = if (ultraCompact) 4.dp else if (narrowPortrait) 4.dp else 14.dp,
                            vertical = 8.dp
                        ),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (!narrowPortrait) {
                        Text(
                            text = pair.first,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            color = if (active) DuoColors.Accent else DuoColors.InkMuted
                        )
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        text = pair.second,
                        fontSize = if (ultraCompact) 10.sp else if (narrowPortrait) 11.sp else 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        color = if (active) DuoColors.OnActivePill else DuoColors.InkSecondary
                    )
                }
            }
        }
    }
}

@Composable
fun DuoAdvancedTopBar(
    isPortrait: Boolean,
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    hostClients: List<AndroidHostClient>,
    hotspotState: HotspotSyncState,
    hasExternalNetwork: Boolean,
    tab: Int,
    connectEntryFocus: FocusRequester,
    filesEntryFocus: FocusRequester,
    speedSnapshot: NetworkSpeedSnapshot,
    screenOffMode: Boolean,
    updateInfo: AppUpdateInfo?,
    logEntries: List<DuoLogEntry>,
    installerSendState: InstallerSendState,
    signedInAuth: Boolean,
    hasBattery: Boolean,
    batteryPct: Int,
    batteryCharging: Boolean,
    onOpenProject: () -> Unit,
    onOpenSpeed: () -> Unit,
    onLogoSpeedTest: () -> Unit = onOpenSpeed,
    onToggleScreenOff: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSendInstaller: () -> Unit,
    onToggleAuthScreen: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(50.dp)
            .padding(horizontal = if (isPortrait) 10.dp else 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 5.dp else 8.dp)
        ) {
            val isLocalMusicHost = state.musicPlaying &&
                state.currentTrack?.source == "android" &&
                (!state.connected || state.currentTrack?.streamPath?.contains(client.stablePeerId) == true)
            val isDeviceHost = state.isActingAsHost ||
                state.actingAsAudioSyncHost ||
                hostClients.isNotEmpty() ||
                isLocalMusicHost
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onLogoSpeedTest() }
                    .padding(horizontal = 3.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 5.dp else 7.dp)
            ) {
                DuoLogoMark(isHost = isDeviceHost)
                Text(
                    text = "DUO",
                    fontSize = if (isPortrait) 13.sp else 14.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = if (isPortrait) 1.6.sp else 2.6.sp,
                    maxLines = 1,
                    softWrap = false,
                    color = DuoColors.InkPrimary
                )
            }
            val isHotspotIp: (String) -> Boolean = { ip ->
                val clean = ip.trim()
                clean.startsWith("192.168.137.") ||
                    clean.startsWith("192.168.43.") ||
                    clean.startsWith("192.168.49.")
            }
            var usbCount = 0
            var wifiCount = 0
            var hotspotCount = 0
            if (state.connected) {
                when {
                    state.transport.contains("USB", ignoreCase = true) ||
                        state.hostIp == "127.0.0.1" ||
                        state.hostIp == "localhost" ||
                        state.hostIp.startsWith("192.168.42.") -> usbCount++
                    state.transport.contains("Hotspot", ignoreCase = true) ||
                        state.transport.contains("Wi-Fi Direct", ignoreCase = true) ||
                        isHotspotIp(state.hostIp) ||
                        hotspotState.active ||
                        !hasExternalNetwork -> hotspotCount++
                    else -> wifiCount++
                }
            }
            hostClients.forEach { hc ->
                val hip = hc.ip.trim()
                when {
                    hip == "127.0.0.1" || hip == "localhost" || hip.startsWith("192.168.42.") -> usbCount++
                    isHotspotIp(hip) || hotspotState.active || !hasExternalNetwork -> hotspotCount++
                    else -> wifiCount++
                }
            }
            if (isPortrait) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(1.dp),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = "v${AppUpdater.CURRENT_VERSION}",
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        maxLines = 1,
                        softWrap = false,
                        color = DuoColors.InkMuted
                    )
                    DuoChromeTransportStatusIcons(
                        isHost = isDeviceHost,
                        isConnected = state.connected || hostClients.isNotEmpty(),
                        usbCount = usbCount,
                        wifiCount = wifiCount,
                        hotspotCount = hotspotCount,
                        compact = true
                    )
                }
            } else {
                Text(
                    text = "v${AppUpdater.CURRENT_VERSION}",
                    fontSize = 10.sp,
                    maxLines = 1,
                    softWrap = false,
                    color = DuoColors.InkMuted
                )
                DuoChromeTransportStatusIcons(
                    isHost = isDeviceHost,
                    isConnected = state.connected || hostClients.isNotEmpty(),
                    usbCount = usbCount,
                    wifiCount = wifiCount,
                    hotspotCount = hotspotCount,
                    compact = false
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 5.dp else 6.dp)
        ) {
            val topBarDownModifier = Modifier.focusProperties {
                when (tab) {
                    0 -> down = connectEntryFocus
                    2 -> down = filesEntryFocus
                }
            }
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (state.projectMode != "source_only") DuoColors.ActivePillBg else DuoColors.Surface)
                    .border(
                        1.dp,
                        if (state.projectMode != "source_only") DuoColors.Accent else DuoColors.Hairline,
                        CircleShape
                    )
                    .then(topBarDownModifier)
                    .duoInteractive(CircleShape) { onOpenProject() }
                    .padding(horizontal = if (isPortrait) 7.dp else 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.Rounded.Monitor,
                    contentDescription = strings.projectTitle,
                    tint = if (state.projectMode != "source_only") DuoColors.OnActivePill else DuoColors.Accent,
                    modifier = Modifier.size(14.dp)
                )
                if (!isPortrait) {
                    Text(
                        text = strings.projectBtn,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.projectMode != "source_only") DuoColors.OnActivePill else DuoColors.InkPrimary
                    )
                }
            }

            val gaugeColor = speedColorForScore(speedSnapshot.score)
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(1.2.dp, gaugeColor, CircleShape)
                    .then(topBarDownModifier)
                    .duoInteractive(CircleShape) { onOpenSpeed() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Speed,
                    contentDescription = "Kiểm tra tốc độ mạng",
                    tint = gaugeColor,
                    modifier = Modifier.size(15.dp)
                )
            }

            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(if (screenOffMode) Color(0xFF000000) else DuoColors.Surface)
                    .border(1.dp, if (screenOffMode) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                    .then(topBarDownModifier)
                    .duoInteractive(CircleShape) { onToggleScreenOff() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Rounded.Bedtime,
                    contentDescription = "Chế độ tắt màn hình",
                    tint = if (screenOffMode) DuoColors.Accent else DuoColors.InkPrimary,
                    modifier = Modifier.size(15.dp)
                )
            }

            val hasUpdateOrError = (updateInfo?.updateAvailable == true) || logEntries.any { it.level == "ERROR" }
            val portraitGearColor = when {
                updateInfo?.updateAvailable == true -> DuoColors.Accent
                isPortrait && state.connected -> DuoColors.Accent
                isPortrait && !state.connected -> Color(0xFF8E8A82)
                else -> DuoColors.Surface
            }
            val portraitGearIconColor = when {
                updateInfo?.updateAvailable == true || (isPortrait && state.connected) -> DuoColors.OnAccent
                isPortrait && !state.connected -> Color.White
                else -> DuoColors.InkPrimary
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(portraitGearColor)
                    .border(1.dp, if (isPortrait) portraitGearColor else DuoColors.Hairline, CircleShape)
                    .then(topBarDownModifier)
                    .duoInteractive(CircleShape) { onOpenSettings() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = "Cài đặt",
                    tint = portraitGearIconColor,
                    modifier = Modifier.size(15.dp)
                )
                if (hasUpdateOrError && updateInfo?.updateAvailable != true) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = (-3).dp, y = 3.dp)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                    )
                }
            }

            val sendingPct = when {
                installerSendState.active || (installerSendState.percent in 1..99) -> installerSendState.percent
                installerSendState.completed -> 100
                else -> null
            }
            Box(
                modifier = Modifier
                    .size(width = if (sendingPct != null) 42.dp else 28.dp, height = 28.dp)
                    .clip(CircleShape)
                    .background(if (sendingPct != null) Color(0xFFFFF4EE) else DuoColors.Surface)
                    .border(1.dp, if (sendingPct != null) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                    .then(topBarDownModifier)
                    .duoInteractive(CircleShape) { onOpenSendInstaller() },
                contentAlignment = Alignment.Center
            ) {
                if (sendingPct != null) {
                    Text(
                        text = "$sendingPct%",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent
                    )
                } else {
                    Icon(
                        Icons.AutoMirrored.Rounded.Send,
                        contentDescription = "Gửi cài đặt DUO",
                        tint = DuoColors.InkPrimary,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            if (!isPortrait) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { if (!signedInAuth) onToggleAuthScreen() }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (state.connected) DuoColors.Accent else Color(0xFFC5C0B7))
                    )
                    Text(
                        text = if (state.connected) {
                            "#${state.displaySlot} · ${state.transport}${if (state.rttMs > 0) " · ${state.rttMs}ms" else ""}"
                        } else strings.standby,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = DuoColors.InkSecondary,
                        maxLines = 1
                    )
                }
            }

            if (hasBattery) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        if (batteryCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                        contentDescription = "Pin",
                        tint = if (batteryCharging || batteryPct <= 20) DuoColors.Accent else DuoColors.InkPrimary,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = "$batteryPct%",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (batteryPct <= 20 && !batteryCharging) DuoColors.Accent else DuoColors.InkPrimary,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
private fun DuoChromeTransportStatusIcons(
    isHost: Boolean,
    isConnected: Boolean,
    usbCount: Int,
    wifiCount: Int,
    hotspotCount: Int,
    compact: Boolean
) {
    val total = usbCount + wifiCount + hotspotCount
    val iconSize = if (compact) 9.5.dp else 12.dp
    val fontSize = if (compact) 9.sp else 10.sp
    val lineHeight = if (compact) 10.sp else 11.sp
    val activeOrange = DuoColors.Accent
    val disconnectedGray = Color(0xFF8E8A82)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
    ) {
        if (!isHost) {
            if (isConnected) {
                val peerIcon = when {
                    usbCount > 0 -> Icons.Rounded.Usb
                    hotspotCount > 0 -> Icons.Rounded.WifiTethering
                    else -> Icons.Rounded.Wifi
                }
                Icon(peerIcon, contentDescription = "Connected", tint = activeOrange, modifier = Modifier.size(iconSize))
            } else {
                Icon(Icons.Rounded.LinkOff, contentDescription = "Disconnected", tint = disconnectedGray, modifier = Modifier.size(iconSize))
            }
        } else if (total == 0) {
            Icon(Icons.Rounded.LinkOff, contentDescription = "Disconnected", tint = disconnectedGray, modifier = Modifier.size(iconSize))
        } else {
            if (usbCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Icon(Icons.Rounded.Usb, contentDescription = "USB", tint = activeOrange, modifier = Modifier.size(iconSize))
                    Text("$usbCount", fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold, color = activeOrange)
                }
            }
            if (wifiCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Icon(Icons.Rounded.Wifi, contentDescription = "Wi-Fi", tint = activeOrange, modifier = Modifier.size(iconSize))
                    Text("$wifiCount", fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold, color = activeOrange)
                }
            }
            if (hotspotCount > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(1.5.dp)) {
                    Icon(Icons.Rounded.WifiTethering, contentDescription = "Hotspot", tint = activeOrange, modifier = Modifier.size(iconSize))
                    Text("$hotspotCount", fontSize = fontSize, lineHeight = lineHeight, fontWeight = FontWeight.Bold, color = activeOrange)
                }
            }
        }
    }
}

@Composable
fun DuoConnectTabHost(
    isMinimalMode: Boolean,
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    langPref: String,
    discovered: List<DiscoveredHost>,
    hostClients: List<AndroidHostClient>,
    accountSyncSnap: AndroidAccountSyncSnapshot,
    accessibilityEnabled: Boolean,
    connectEntryFocus: FocusRequester,
    onOpenAccessibility: () -> Unit,
    onRunInBackground: () -> Unit,
    onSelectTab: (tab: Int, fullscreen: Boolean) -> Unit,
    onOpenAccountDialog: () -> Unit,
    onOpenProjectDialog: (String) -> Unit,
    onPendingWakePrompt: (Pair<DiscoveredHost, Pair<Boolean, String>>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val showBatteryOverlayPref by client.prefsStore.showBatteryOverlay.collectAsState()
    LaunchedEffect(langPref, showBatteryOverlayPref, accountSyncSnap.signedIn) {
        if (accountSyncSnap.signedIn) {
            client.pushAccountSettingsFromUi(
                language = langPref,
                showBatteryOverlay = showBatteryOverlayPref
            )
        }
    }

    if (isMinimalMode) {
        val smartConnectingKey by client.smartConnectingKey.collectAsState()
        val smartBulkBusy by client.smartBulkBusy.collectAsState()
        val smartStatusHint by client.smartStatusHint.collectAsState()
        val internetErrMsg by client.internetError.collectAsState()
        val appCtx = LocalContext.current.applicationContext
        val superPrefs = remember { appCtx.getSharedPreferences("duo_super_device_ui", Context.MODE_PRIVATE) }
        var hiddenDeviceKeys by remember {
            mutableStateOf(
                superPrefs.getStringSet("hidden_keys", emptySet())?.toSet() ?: emptySet()
            )
        }
        var localAliases by remember {
            mutableStateOf(
                buildMap<String, String> {
                    superPrefs.all.forEach { (k, v) ->
                        if (k.startsWith("alias:") && v is String && v.isNotBlank()) {
                            put(k.removePrefix("alias:"), v)
                        }
                    }
                }
            )
        }
        val cfg = LocalConfiguration.current
        val density = LocalDensity.current
        val selfW = (cfg.screenWidthDp * density.density).toInt().coerceAtLeast(320)
        val selfH = (cfg.screenHeightDp * density.density).toInt().coerceAtLeast(240)
        val superDevices = remember(state, hostClients, discovered, accountSyncSnap.devices, hiddenDeviceKeys, localAliases) {
            val raw = SuperDeviceEngine.buildAndroidSuperDevices(
                state = state,
                hostClients = hostClients,
                discoveredHosts = discovered,
                accountDevices = accountSyncSnap.devices,
                localPeerId = client.stablePeerId,
                localDeviceName = Build.MODEL ?: "Android"
            )
            raw.filter { node ->
                if (node.connected) return@filter true
                val tokens = listOf(node.key, node.canonicalPeerId, node.hardwareSerial, node.lanIp)
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                tokens.none { it in hiddenDeviceKeys }
            }.map { node ->
                val alias = listOf(node.canonicalPeerId, node.key, node.lanIp)
                    .firstNotNullOfOrNull { k -> k.takeIf { it.isNotBlank() }?.let { localAliases[it] } }
                if (!alias.isNullOrBlank()) node.copy(name = alias) else node
            }
        }
        SuperDeviceScreen(
            selfName = Build.MODEL?.ifBlank { "Thiết bị này" } ?: "Thiết bị này",
            selfFormFactor = currentAndroidFormFactor(selfW, selfH),
            devices = superDevices,
            connectingKey = smartConnectingKey,
            bulkBusy = smartBulkBusy,
            statusHint = smartStatusHint,
            internetError = internetErrMsg,
            accountSync = accountSyncSnap,
            activeControlLabel = if (state.streamActive && state.streamDirection == "win_to_android") {
                "Đang điều khiển ${state.hostName}"
            } else "",
            onReturnToControl = { onSelectTab(0, true) },
            onSmartConnect = { node ->
                client.smartConnectDevice(node, action = "control") {
                    onSelectTab(0, true)
                }
            },
            onExtendScreen = { node ->
                client.smartConnectDevice(node, action = "extend") {
                    onSelectTab(0, true)
                }
            },
            onProjectMode = { node, mode ->
                when (mode) {
                    "extend" -> client.smartConnectDevice(node, action = "extend") { onSelectTab(0, true) }
                    "duplicate", "second_only", "kvm", "source_only" -> {
                        if (node.hostClient != null) {
                            client.setHostClientMode(node.hostClient.peerId, mode)
                        } else if (node.isActiveHostConnection) {
                            client.requestProjectMode(mode, "win_to_android")
                            if (mode in listOf("duplicate", "second_only")) onSelectTab(0, true)
                        } else {
                            client.smartConnectDevice(node, action = "control") { onSelectTab(0, true) }
                        }
                    }
                }
            },
            onOpenDisplayMode = { onOpenProjectDialog(state.projectDirection) },
            onSendFiles = { _ -> onSelectTab(2, false) },
            onDisconnectDevice = { node ->
                if (node.isActiveHostConnection) {
                    client.disconnect()
                } else if (node.hostClient != null) {
                    client.disconnectHostClient(node.hostClient.peerId)
                }
            },
            onRenameDevice = { node, newName ->
                val targetId = node.canonicalPeerId.ifBlank { node.key }
                client.setDisplayAlias(targetId, newName)
                val nextMap = localAliases.toMutableMap()
                nextMap[targetId] = newName
                nextMap[node.key] = newName
                localAliases = nextMap
                superPrefs.edit()
                    .putString("alias:$targetId", newName)
                    .putString("alias:${node.key}", newName)
                    .apply()
            },
            onRemoveDevice = { node ->
                if (node.isActiveHostConnection) {
                    client.disconnect()
                }
                val ipToRemove = node.discoveredHost?.ip?.ifBlank { node.lanIp } ?: node.lanIp
                if (ipToRemove.isNotBlank()) {
                    client.removeDiscoveredHost(ipToRemove)
                }
                val tokens = listOf(node.key, node.canonicalPeerId, node.hardwareSerial, node.lanIp)
                    .map { it.trim().lowercase() }
                    .filter { it.isNotEmpty() }
                val nextHidden = hiddenDeviceKeys + tokens
                hiddenDeviceKeys = nextHidden
                superPrefs.edit().putStringSet("hidden_keys", nextHidden).apply()
            },
            onToggleAllDevices = {
                client.toggleAllSuperDevices(superDevices)
            },
            onOpenAccountDialog = onOpenAccountDialog
        )
    } else {
        val wifiDirectState by client.wifiDirect.state.collectAsState()
        val authSession by client.authManager.session.collectAsState()
        val savedRelayUrl by client.authManager.savedRelayUrl.collectAsState()
        val savedRemoteId by client.authManager.savedDeviceId.collectAsState()
        val displayLayout by client.displayLayout.collectAsState()
        ConnectScreen(
            strings = strings,
            state = state,
            wifiDirectState = wifiDirectState,
            authSession = authSession,
            savedRelayUrl = savedRelayUrl,
            savedRemoteId = savedRemoteId,
            savedInternetPeers = client.savedInternetPeers.collectAsState().value,
            internetResolving = client.internetResolving.collectAsState().value,
            internetError = client.internetError.collectAsState().value,
            rdpStatusMessage = client.rdpStatusMessage.collectAsState().value,
            rdpNeedsViewer = client.rdpNeedsViewerPrompt.collectAsState().value,
            accountSync = accountSyncSnap,
            onSignInAccount = { type, id, pw -> client.signInAccount(type, id, pw) },
            onSignOutAccount = { client.signOutAccount() },
            onSyncAccountNow = { client.syncAccountNow() },
            onConnectAccountDeviceRdp = { dev -> client.connectAccountDeviceRdp(dev) },
            onConnectAccountDeviceDuo = { dev ->
                client.connectAccountDeviceDuo(dev)
                onSelectTab(1, false)
            },
            onConnectAccountDeviceLan = { dev -> client.connectAccountDeviceLan(dev) },
            discoveredHosts = discovered,
            displayNodes = displayLayout,
            hostClients = hostClients,
            localPeerId = client.stablePeerId,
            accessibilityEnabled = accessibilityEnabled,
            onConnect = { ip, port -> client.connect(ip, port) },
            onConnectInternetRdp = { devId, pass, rem -> client.connectWindowsRdpByCode(devId, pass, rem) },
            onConnectInternetRemote = { devId, pass, rem -> client.connectInternetRemote(devId, pass, rem) },
            onRemoveSavedInternetPeer = { devId -> client.removeSavedInternetPeer(devId) },
            onClearInternetError = { client.clearInternetError() },
            onOpenRdpStoreInstall = { client.openRdpViewerStore() },
            onConnectGlobalRelay = { url, devId -> client.connectViaRelay(url, devId) },
            onStartWifiDirectGroup = { client.wifiDirect.startDirectGroup() },
            onScanWifiDirect = { client.wifiDirect.discoverPeers() },
            onStopWifiDirect = { client.wifiDirect.stopGroup() },
            onToggleNetMesh = { en -> client.toggleLocalNetSharing(en) },
            onDisconnect = { client.disconnect() },
            onSignOut = {
                client.disconnect()
                client.authManager.signOut()
            },
            onRefreshDiscovery = { client.discovery.sendProbe(clearDismissed = true) },
            onRemoveHost = { ip -> client.removeDiscoveredHost(ip) },
            onOpenAccessibilitySettings = onOpenAccessibility,
            onGoToDisplayControlWin = {
                onSelectTab(1, false)
                if (!state.streamActive) client.startControlWindows()
            },
            onShareAndroidToWin = {
                onSelectTab(1, false)
                val (dw, dh) = client.getDeviceResolution()
                val aspect = dw.toFloat() / dh.coerceAtLeast(1).toFloat()
                val (tw, th) = if (dw >= dh) {
                    val w = dw.coerceAtMost(1600)
                    w to (w / aspect).toInt()
                } else {
                    val h = dh.coerceAtMost(1600)
                    (h * aspect).toInt() to h
                }
                client.startShareAndroidToWindows(
                    PendingAndroidStreamReq(
                        width = tw,
                        height = th,
                        fps = 60,
                        bitrateMbps = 10f,
                        includeAudio = true
                    )
                )
            },
            onOpenProjectDialog = { onOpenProjectDialog(state.projectDirection) },
            onWakeHost = { host ->
                client.wakeWindowsHost(host, pushInstaller = false)
                scope.launch {
                    val probed = client.probeHostVersion(host)
                    val installed = probed.first
                    val remoteVer = probed.second
                    val cmp = if (remoteVer.isNotBlank()) AppUpdater.compareSemVer(remoteVer, AppUpdater.CURRENT_VERSION) else -1
                    if (!installed || cmp < 0) {
                        onPendingWakePrompt(host to probed)
                    }
                }
            },
            onClaimHostOver = { ip, port -> client.claimHostRoleOverPeer(ip, port) },
            onYieldHostToClient = { peerId -> client.yieldHostRoleToClient(peerId) },
            onHostClientMode = { peerId, mode -> client.setHostClientMode(peerId, mode) },
            onControlHostClient = { peerId ->
                client.controlHostClient(peerId)
                onSelectTab(1, false)
            },
            onOpenHostKvmStage = { onSelectTab(1, false) },
            onRunInBackground = onRunInBackground,
            contentEntryFocus = connectEntryFocus
        )
    }
}

@Composable
fun DuoFilesTabHost(
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    discovered: List<DiscoveredHost>,
    filesEntryFocus: FocusRequester,
    hostActions: DuoHostUiActions,
    onOpenSendInstaller: () -> Unit
) {
    val appCtx = LocalContext.current.applicationContext
    val transfers by client.transfers.collectAsState()
    val bluetoothTargets by client.bluetoothTargets.collectAsState()
    val customDownloadLabel by client.prefsStore.customDownloadLabel.collectAsState()
    val customDownloadTreeUri by client.prefsStore.customDownloadTreeUri.collectAsState()
    FilesScreen(
        strings = strings,
        state = state,
        transfers = transfers,
        discoveredHosts = discovered,
        btTargets = bluetoothTargets,
        downloadLocationLabel = customDownloadLabel,
        hasCustomDownloadFolder = customDownloadTreeUri.isNotBlank(),
        contentEntryFocus = filesEntryFocus,
        onPickFilesToSend = { hostActions.onPickFiles(null) },
        onSendFilesToDuoTargets = { targets ->
            hostActions.onPickFiles { uris -> client.sendFilesToDuoTargets(uris, targets) }
        },
        onSendAppsToDuoTargets = { apps, fmt, targets, onStatus, onDone ->
            client.sendInstalledAppsToDuoTargets(apps, fmt, targets, onStatus, onDone)
        },
        onScanBluetooth = {
            if (!BluetoothShareHelper.hasBluetoothPermissions(appCtx)) {
                hostActions.onRequestRuntimePermissions()
            } else {
                client.scanBluetoothTargets()
            }
        },
        onPickFilesBluetooth = { btMac, preferQuickShare ->
            hostActions.onPickFiles { uris ->
                uris.forEach { client.sendUriViaBluetoothOrQuickShare(it, btMac, preferQuickShare) }
            }
        },
        onOpenSendInstaller = onOpenSendInstaller,
        onPickStorageFolder = hostActions.onPickStorageFolder,
        onResetStorageFolder = { client.setCustomDownloadLocation(null, "Download/DUO") },
        onOpenTransfer = { record -> client.openTransferFile(record) },
        onInstallAppsBatch = { records -> client.installTransferAppsSequentially(records) },
        onPickPackagesFromStorage = {
            hostActions.onPickFiles { uris -> hostActions.onLaunchPackageInstallerForUris(uris) }
        },
        onScanFolderForPackages = { onScannedUri ->
            hostActions.onPickFolderToScanPackages(onScannedUri)
        },
        onInstallPackageUrisBatch = { uris -> client.installPackageUrisSequentially(uris) },
        onShareTransfer = { record -> client.shareTransferWithApps(record) },
        onResumeTransfer = { id -> client.resumeTransfer(id) },
        onDeleteTransfers = { ids -> client.deleteTransferFiles(ids, deleteLocalFile = true) },
        onClearAllTransfers = { client.clearAllTransfers(deleteLocalFiles = true) }
    )
}

@Composable
fun DuoMusicTabHost(
    isMinimalMode: Boolean,
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    hasExternalNetwork: Boolean,
    hotspotState: HotspotSyncState,
    hostActions: DuoHostUiActions
) {
    val windowsTracks by client.windowsTracks.collectAsState()
    val androidTracks by client.androidTracks.collectAsState()
    if (isMinimalMode) {
        MinimalAudioScreen(
            client = client,
            state = state,
            windowsTracks = windowsTracks,
            androidTracks = androidTracks,
            onRunInBackground = hostActions.onRunInBackground
        )
    } else {
        MusicScreen(
            strings = strings,
            client = client,
            state = state,
            windowsTracks = windowsTracks,
            androidTracks = androidTracks,
            spatialCardTransparencyPct = hostActions.spatialCardTransparencyPct,
            hasExternalNetwork = hasExternalNetwork,
            hotspotState = hotspotState,
            onStartHotspotSync = { client.startHotspotSync() },
            onStopHotspotSync = { client.stopHotspotSync() },
            onOpenHotspotSettings = { ctxArg -> client.openSystemHotspotSettings(ctxArg) },
            onRunInBackground = hostActions.onRunInBackground
        )
    }
}

@Composable
fun BoxScope.DuoAppModalsHost(
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    discovered: List<DiscoveredHost>,
    hotspotState: HotspotSyncState,
    accountSyncSnap: AndroidAccountSyncSnapshot,
    isMinimalMode: Boolean,
    onboardingDone: Boolean,
    langPref: String,
    effectiveLangCode: String,
    hostActions: DuoHostUiActions,
    hotspotPromptOpen: Boolean,
    onDismissHotspotPrompt: () -> Unit,
    showMinimalAccountDialog: Boolean,
    onDismissMinimalAccountDialog: () -> Unit,
    showSettingsDialog: Boolean,
    onDismissSettingsDialog: () -> Unit,
    settingsTab: Int,
    onChangeSettingsTab: (Int) -> Unit,
    updateInfo: AppUpdateInfo?,
    onUpdateInfo: (AppUpdateInfo?) -> Unit,
    updateStatusText: String,
    onUpdateStatusText: (String) -> Unit,
    downloadingUpdate: Boolean,
    onDownloadingUpdate: (Boolean) -> Unit,
    showSpeedDialog: Boolean,
    speedSnapshot: NetworkSpeedSnapshot,
    onSpeedSnapshotChange: (NetworkSpeedSnapshot) -> Unit,
    onDismissSpeedDialog: () -> Unit,
    showProjectDialog: Boolean,
    projectDirectionDraft: String,
    onChangeProjectDirection: (String) -> Unit,
    onSelectProjectTabDisplay: () -> Unit,
    onShowAndroidSecondOnlyConfirm: () -> Unit,
    onDismissProjectDialog: () -> Unit,
    showAndroidSecondOnlyConfirm: Boolean,
    onDismissAndroidSecondOnlyConfirm: () -> Unit,
    pendingAndroidWakePrompt: Pair<DiscoveredHost, Pair<Boolean, String>>?,
    onDismissPendingAndroidWakePrompt: () -> Unit,
    showSendInstallerDialog: Boolean,
    onOpenSendInstallerDialog: () -> Unit,
    onDismissSendInstallerDialog: () -> Unit,
    onOpenSpeedDialog: () -> Unit,
    showLangDialog: Boolean,
    onOpenLangDialog: () -> Unit,
    onDismissLangDialog: () -> Unit,
    syncAllDevicesLang: Boolean,
    onChangeSyncAllDevicesLang: (Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val appCtx = LocalContext.current.applicationContext
    val logEntries by DuoLogger.entries.collectAsState()
    val bluetoothTargets by client.bluetoothTargets.collectAsState()
    val incomingInstallerOffer by client.incomingInstallerOffer.collectAsState()
    val installerProgress by client.installerProgress.collectAsState()
    val installerSendState by client.installerSendState.collectAsState()
    val identifyOverlay by client.identifyOverlay.collectAsState()
    val modeLoadingOverlay by client.modeLoadingOverlay.collectAsState()
    val fileReceivedToast by client.fileReceivedToast.collectAsState()
    val kvmCursor by client.kvmCursor.collectAsState()
    val showKeymapGuide3s by client.showKeymapGuide3s.collectAsState()
    val pendingHostSecondOnly by client.pendingSecondOnlyConfirm.collectAsState()
    val usbConnectPrompt by client.usbConnectPrompt.collectAsState()
    val usbHostLocked by client.usbHostLocked.collectAsState()
    val customKeyBindings by client.prefsStore.customKeyBindings.collectAsState()
    val learningDpadSlot by client.learningDpadSlot.collectAsState()

    if (hotspotPromptOpen) {
        DuoHotspotSyncModal(
            client = client,
            hotspotState = hotspotState,
            onRequestRuntimePermissions = hostActions.onRequestRuntimePermissions,
            onDismiss = onDismissHotspotPrompt
        )
    }

    if (showMinimalAccountDialog) {
        MinimalAccountSyncDialog(
            accountSync = accountSyncSnap,
            onSignIn = { type, id, pw -> client.signInAccount(type, id, pw) },
            onSignOut = { client.signOutAccount() },
            onSyncNow = { client.syncAccountNow() },
            onDismiss = onDismissMinimalAccountDialog
        )
    }

    if (showSettingsDialog) {
        DuoSettingsModal(
            client = client,
            state = state,
            strings = strings,
            discovered = discovered,
            logEntries = logEntries,
            langPref = langPref,
            effectiveLangCode = effectiveLangCode,
            syncAllDevicesLang = syncAllDevicesLang,
            onChangeSyncAllDevicesLang = onChangeSyncAllDevicesLang,
            settingsTab = settingsTab,
            onChangeSettingsTab = onChangeSettingsTab,
            updateInfo = updateInfo,
            onUpdateInfo = onUpdateInfo,
            updateStatusText = updateStatusText,
            onUpdateStatusText = onUpdateStatusText,
            downloadingUpdate = downloadingUpdate,
            onDownloadingUpdate = onDownloadingUpdate,
            hostActions = hostActions.copy(
                onOpenSpeedTest = onOpenSpeedDialog,
                onOpenSendInstaller = onOpenSendInstallerDialog
            ),
            onDismiss = onDismissSettingsDialog
        )
    }

    if (showSpeedDialog) {
        NetworkSpeedDialog(
            snapshot = speedSnapshot,
            onRetest = {
                if (!speedSnapshot.testing) {
                    scope.launch {
                        onSpeedSnapshotChange(speedSnapshot.copy(testing = true))
                        onSpeedSnapshotChange(NetworkSpeedMonitor.runFullTest(appCtx))
                    }
                }
            },
            onDismiss = onDismissSpeedDialog
        )
    }

    DuoAutoUpdatePromptHost(
        client = client,
        state = state,
        showSettingsDialog = showSettingsDialog,
        hasIncomingInstallerOffer = incomingInstallerOffer != null,
        updateInfo = updateInfo,
        onUpdateInfo = onUpdateInfo,
        updateStatusText = updateStatusText,
        onUpdateStatusText = onUpdateStatusText,
        downloadingUpdate = downloadingUpdate,
        onDownloadingUpdate = onDownloadingUpdate
    )

    DuoSpeakerAndIdentifyOverlays(
        state = state,
        fileReceivedToast = fileReceivedToast,
        identifyOverlay = identifyOverlay,
        modeLoadingOverlay = modeLoadingOverlay,
        screenOffMode = hostActions.screenOffMode,
        onToggleScreenOffMode = hostActions.onToggleScreenOffMode,
        kvmCursor = kvmCursor,
        showKeymapGuide3s = showKeymapGuide3s,
        onboardingDone = onboardingDone,
        onDismissKeymapGuide = { client.dismissKeymapGuide3s() }
    )

    DuoSecondaryModals(
        client = client,
        state = state,
        strings = strings,
        discovered = discovered,
        bluetoothTargets = bluetoothTargets,
        incomingInstallerOffer = incomingInstallerOffer,
        installerProgress = installerProgress,
        installerSendState = installerSendState,
        showProjectDialog = showProjectDialog,
        projectDirectionDraft = projectDirectionDraft,
        onChangeProjectDirection = onChangeProjectDirection,
        onSelectProjectTabDisplay = onSelectProjectTabDisplay,
        onShowAndroidSecondOnlyConfirm = onShowAndroidSecondOnlyConfirm,
        onDismissProjectDialog = onDismissProjectDialog,
        showAndroidSecondOnlyConfirm = showAndroidSecondOnlyConfirm,
        onDismissAndroidSecondOnlyConfirm = onDismissAndroidSecondOnlyConfirm,
        pendingHostSecondOnly = pendingHostSecondOnly,
        pendingAndroidWakePrompt = pendingAndroidWakePrompt,
        onDismissPendingAndroidWakePrompt = onDismissPendingAndroidWakePrompt,
        usbConnectPrompt = if (isMinimalMode || usbHostLocked || state.isActingAsHost) null else usbConnectPrompt,
        showSendInstallerDialog = showSendInstallerDialog,
        onDismissSendInstallerDialog = onDismissSendInstallerDialog,
        onRequestRuntimePermissions = hostActions.onRequestRuntimePermissions,
        onboardingDone = onboardingDone || isMinimalMode,
        langPref = langPref,
        customKeyBindings = customKeyBindings,
        learningDpadSlot = learningDpadSlot,
        showLangDialog = showLangDialog,
        onOpenLangDialog = onOpenLangDialog,
        onDismissLangDialog = onDismissLangDialog,
        syncAllDevicesLang = syncAllDevicesLang,
        onChangeSyncAllDevicesLang = onChangeSyncAllDevicesLang
    )
}
