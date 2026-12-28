package com.duo.remote.ui

import com.duo.remote.bonding.AdaptiveBondingCard
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.duo.remote.network.InternetRemoteResolver
import com.duo.remote.network.SavedInternetPeer
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.LaunchedEffect
import com.duo.remote.core.AndroidAuthSession
import com.duo.remote.core.AndroidHostClient
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DisplayNode
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.DuoUiState
import com.duo.remote.network.WifiDirectState

@Composable
fun ConnectScreen(
    strings: DuoAndroidStrings,
    state: DuoUiState,
    wifiDirectState: WifiDirectState,
    authSession: AndroidAuthSession?,
    savedRelayUrl: String,
    savedRemoteId: String,
    savedInternetPeers: List<SavedInternetPeer> = emptyList(),
    internetResolving: Boolean = false,
    internetError: String? = null,
    rdpStatusMessage: String? = null,
    rdpNeedsViewer: com.duo.remote.network.AndroidRdpLaunchResult.NeedsViewerApp? = null,
    accountSync: com.duo.remote.network.AndroidAccountSyncSnapshot = com.duo.remote.network.AndroidAccountSyncSnapshot(),
    onSignInAccount: (type: String, identifier: String, syncPassword: String) -> Pair<Boolean, String?> = { _, _, _ -> false to null },
    onSignOutAccount: () -> Unit = {},
    onSyncAccountNow: () -> Unit = {},
    onConnectAccountDeviceRdp: (com.duo.remote.network.SyncedAccountDevice) -> Unit = {},
    onConnectAccountDeviceDuo: (com.duo.remote.network.SyncedAccountDevice) -> Unit = {},
    onConnectAccountDeviceLan: (com.duo.remote.network.SyncedAccountDevice) -> Unit = {},
    discoveredHosts: List<DiscoveredHost>,
    displayNodes: List<DisplayNode> = emptyList(),
    hostClients: List<AndroidHostClient> = emptyList(),
    localPeerId: String = "",
    accessibilityEnabled: Boolean,
    onConnect: (ip: String, port: Int) -> Unit,
    onConnectInternetRdp: (deviceId: String, password: String, remember: Boolean) -> Unit = { _, _, _ -> },
    onConnectInternetRemote: (deviceId: String, password: String, remember: Boolean) -> Unit = { _, _, _ -> },
    onRemoveSavedInternetPeer: (deviceId: String) -> Unit = {},
    onClearInternetError: () -> Unit = {},
    onOpenRdpStoreInstall: () -> Unit = {},
    onConnectGlobalRelay: (relayUrl: String, remoteDeviceId: String) -> Unit,
    onStartWifiDirectGroup: () -> Unit,
    onScanWifiDirect: () -> Unit,
    onStopWifiDirect: () -> Unit,
    onToggleNetMesh: (Boolean) -> Unit,
    onDisconnect: () -> Unit,
    onSignOut: () -> Unit,
    onRefreshDiscovery: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onGoToDisplayControlWin: () -> Unit,
    onShareAndroidToWin: () -> Unit,
    onOpenProjectDialog: () -> Unit = {},
    onWakeHost: (DiscoveredHost) -> Unit = {},
    onRemoveHost: (String) -> Unit = {},
    onClaimHostOver: (targetIp: String, targetPort: Int) -> Unit = { _, _ -> },
    onYieldHostToClient: (peerId: String) -> Unit = {},
    onHostClientMode: (peerId: String, mode: String) -> Unit = { _, _ -> },
    onControlHostClient: (peerId: String) -> Unit = {},
    onOpenHostKvmStage: () -> Unit = {},
    onRunInBackground: () -> Unit = {},
    contentEntryFocus: FocusRequester = remember { FocusRequester() }
) {
    var showMoreOptions by remember { mutableStateOf(false) }
    var moreTab by remember { mutableStateOf("lan") } // "lan" | "p2p" | "global"
    var manualIp by remember(state.hostIp) { mutableStateOf(state.hostIp.ifBlank { "192.168.1.42" }) }
    var manualWakeOs by remember { mutableStateOf("windows") }
    var relayUrl by remember(savedRelayUrl) { mutableStateOf(savedRelayUrl) }
    var remoteDeviceId by remember(savedRemoteId) { mutableStateOf(savedRemoteId) }
    var inetTargetId by remember { mutableStateOf(savedInternetPeers.firstOrNull()?.deviceId ?: "") }
    var inetTargetPass by remember { mutableStateOf(savedInternetPeers.firstOrNull()?.password ?: "") }
    var inetShowPass by remember { mutableStateOf(false) }
    var inetRemember by remember { mutableStateOf(true) }
    var wakingHostIp by remember { mutableStateOf("") }
    var deleteRevealedIp by remember { mutableStateOf<String?>(null) }
    var revealedDisconnectedKey by remember { mutableStateOf<String?>(null) }
    var selectedActionHost by remember { mutableStateOf<DiscoveredHost?>(null) }
    val actionDialogFirstFocus = remember { FocusRequester() }
    val firstDiscoveredFocus = remember { FocusRequester() }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val metrics = computeLayoutMetrics(maxWidth, maxHeight)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.horizontalPad, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Minimal Editorial Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    EditorialKicker(strings.yourDevicesTitle)
                    Text(
                        text = if (state.connected) state.hostName else strings.yourDevicesTitle,
                        fontSize = if (metrics.isWide) 24.sp else 21.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (authSession != null) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .focusProperties { down = contentEntryFocus }
                                .duoInteractive(CircleShape) { onSignOut() }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                            Text(authSession.channel.uppercase(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, tint = DuoColors.InkMuted, modifier = Modifier.size(12.dp))
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .focusProperties { down = contentEntryFocus }
                            .duoInteractive(CircleShape) { onRefreshDiscovery() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = "Scan", tint = DuoColors.InkPrimary, modifier = Modifier.size(17.dp))
                    }
                }
            }

            // 1. ACTIVE CONNECTED CARD — Big 1-Tap Action Buttons (Zero guesswork!)
            if (state.connected) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.HeroCard)
                        .border(1.dp, if (DuoColors.isDark) DuoColors.Hairline else Color.Transparent, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    val connectedHeaderInfo: @Composable (Modifier) -> Unit = { mod ->
                        Row(
                            modifier = mod,
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF25252B)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    if (state.remoteOs == "android") Icons.Default.Smartphone else Icons.Default.Computer,
                                    contentDescription = null,
                                    tint = DuoColors.Accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = state.hostName,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFF4F2ED),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${if (state.remoteOs == "android") "Android ↔ Android" else "#${state.displaySlot} · PC"} · ${state.transport}${if (state.rttMs > 0) " · ${state.rttMs}ms" else ""}",
                                    fontSize = 11.5.sp,
                                    color = Color(0xFFB4AFA6),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val wakeAndDisconnectRow: @Composable (Boolean) -> Unit = { fullWidth ->
                        Row(
                            modifier = if (fullWidth) Modifier.fillMaxWidth() else Modifier,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 1-Tap Wake Screen
                            Box(
                                modifier = (if (fullWidth) Modifier.weight(1f) else Modifier)
                                    .clip(CircleShape)
                                    .background(Color(0xFF25252B))
                                    .border(1.dp, Color(0xFF3F3F48), CircleShape)
                                    .duoInteractive(CircleShape) {
                                        val match = discoveredHosts.firstOrNull { it.ip == state.hostIp }
                                            ?: DiscoveredHost(state.hostName, state.hostIp, state.hostPort, state.hostWidth, state.hostHeight, System.currentTimeMillis())
                                        onWakeHost(match)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.Bolt, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                                    Text(
                                        strings.wakePcBtn,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFF4F2ED),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            // Disconnect
                            Box(
                                modifier = (if (fullWidth) Modifier.weight(1f) else Modifier)
                                    .clip(CircleShape)
                                    .background(Color(0xFF1F1F24))
                                    .border(1.dp, Color(0xFF3F3F48), CircleShape)
                                    .duoInteractive(CircleShape) { onDisconnect() }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    strings.disconnect,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = Color(0xFFD4D0C8),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }

                    if (metrics.isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            connectedHeaderInfo(Modifier.weight(1f))
                            wakeAndDisconnectRow(false)
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            connectedHeaderInfo(Modifier.fillMaxWidth())
                            wakeAndDisconnectRow(true)
                        }
                    }

                    // 3 Huge Unmistakable 1-Tap Buttons!
                    if (metrics.isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Button(
                                onClick = onGoToDisplayControlWin,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .then(if (state.connected) Modifier.focusRequester(contentEntryFocus) else Modifier)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0A0A))
                            ) {
                                Text(
                                    if (state.remoteOs == "android") "Android" else strings.controlPc,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(5.dp))
                                Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(15.dp))
                            }

                            Button(
                                onClick = onOpenProjectDialog,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(46.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                            ) {
                                Icon(Icons.Rounded.Monitor, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(15.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("${strings.projectBtn} (Win+P)", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent, maxLines = 1)
                            }

                            OutlinedButton(
                                onClick = onShareAndroidToWin,
                                modifier = Modifier
                                    .weight(0.9f)
                                    .height(46.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape
                            ) {
                                Text(strings.shareAndroidToPc, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    } else {
                        Button(
                            onClick = onGoToDisplayControlWin,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .then(if (state.connected) Modifier.focusRequester(contentEntryFocus) else Modifier)
                                .duoFocusRing(CircleShape),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF0A0A0A))
                        ) {
                            Text(
                                if (state.remoteOs == "android") "Điều khiển Android" else strings.controlPc,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(15.dp))
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = onOpenProjectDialog,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                            ) {
                                Icon(Icons.Rounded.Monitor, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.projectBtn, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent, maxLines = 1)
                            }

                            OutlinedButton(
                                onClick = onShareAndroidToWin,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .duoFocusRing(CircleShape),
                                shape = CircleShape
                            ) {
                                Text(strings.shareAndroidToPc, fontSize = 11.5.sp, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent.copy(alpha = 0.22f))
                                .border(1.dp, DuoColors.Accent, CircleShape)
                                .duoInteractive(CircleShape) { onClaimHostOver(state.hostIp, state.hostPort) }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Tôi là Host (Đảo vai trò)",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(Color(0xFF1E1D1B))
                                .border(1.dp, Color(0xFF33302B), CircleShape)
                                .duoInteractive(CircleShape) { onRunInBackground() }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Chạy ẩn nền (KVM)",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFE7E2D8)
                            )
                        }
                    }
                }
            }

            // 1.2 ANDROID HOST MODE — Connected Windows / Android Secondary Clients!
            if (hostClients.isNotEmpty() || state.isActingAsHost) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.HeroCard)
                        .border(1.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "CHẾ ĐỘ HOST · MÁY NÀY LÀ MÀN #1",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.Accent
                            )
                            Text(
                                text = if (hostClients.isEmpty()) "Đang chờ thiết bị phụ kết nối..." else "${hostClients.size} thiết bị phụ đang kết nối",
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }

                    if (hostClients.size > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            listOf(
                                "duplicate" to "Dup Tất cả",
                                "extend" to "Extend All",
                                "second_only" to "Màn phụ",
                                "kvm" to "KVM All",
                                "source_only" to "Tắt"
                            ).forEach { (m, label) ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(Color(0xFF1F1F1F))
                                        .border(1.dp, Color(0xFF3A3A3A), CircleShape)
                                        .duoInteractive(CircleShape) { onHostClientMode("all", m) }
                                        .padding(vertical = 7.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(label, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                }
                            }
                        }
                    }

                    if (hostClients.any { it.mode == "kvm" }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) { onOpenHostKvmStage() }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "Mở Bàn di KVM (Chuột · Phím · D-Pad đa màn hình)",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.OnAccent
                            )
                        }
                    }

                    // Quick 1-tap invite additional online Android / Windows secondary displays!
                    val alreadyConnectedIps = hostClients.map { it.ip }.toSet()
                    val inviteCandidates = discoveredHosts.filter { it.online && it.ip !in alreadyConnectedIps }
                    if (inviteCandidates.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "+ Thêm màn hình phụ (Android & Windows):",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFFA7A39D)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                inviteCandidates.take(3).forEach { cand ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(CircleShape)
                                            .background(Color(0xFF1E1E22))
                                            .border(1.dp, Color(0xFF3A3A44), CircleShape)
                                            .duoInteractive(CircleShape) { onClaimHostOver(cand.ip, cand.port) }
                                            .padding(horizontal = 8.dp, vertical = 7.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "+ ${cand.name.take(12)}",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    hostClients.forEach { hc ->
                        key(hc.peerId) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF191919))
                                    .border(1.dp, Color(0xFF2D2D2D), RoundedCornerShape(14.dp))
                                    .padding(11.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(
                                            if (hc.platform == "windows") Icons.Default.Computer else Icons.Default.Smartphone,
                                            contentDescription = null,
                                            tint = DuoColors.Accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Column {
                                            Text(hc.deviceName, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                            Text("#${hc.displayIndex} · ${if (hc.platform == "windows") "Windows" else "Android"} · ${hc.ip}", fontSize = 10.5.sp, color = Color(0xFFA7A39D))
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(DuoColors.Accent.copy(alpha = 0.22f))
                                                .border(1.dp, DuoColors.Accent, CircleShape)
                                                .duoInteractive(CircleShape) { onYieldHostToClient(hc.peerId) }
                                                .padding(horizontal = 9.dp, vertical = 5.dp)
                                        ) {
                                            Text("Đảo Host", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Color.White)
                                                .duoInteractive(CircleShape) { onControlHostClient(hc.peerId) }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text("Điều khiển", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0A0A0A))
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    listOf(
                                        "duplicate" to "Duplicate",
                                        "extend" to "Extend",
                                        "second_only" to "Màn phụ",
                                        "kvm" to "KVM",
                                        "source_only" to "Tắt"
                                    ).forEach { (m, label) ->
                                        val active = hc.mode == m
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(CircleShape)
                                                .background(if (active) DuoColors.Accent else Color(0xFF262626))
                                                .duoInteractive(CircleShape) { onHostClientMode(hc.peerId, m) }
                                                .padding(vertical = 6.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(label, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = if (active) DuoColors.OnAccent else Color.White)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 1.5 ALL CONNECTED DEVICES STATUS LIST (Shows every #1..#N device & mode on MNA-AL00 / Pad 5 Pro / HTC!)
            if (state.connected || displayNodes.size > 1) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Thiết bị trong mạng DUO (${displayNodes.size})",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary
                        )
                        Text(
                            text = if (state.connected) "Đang đồng bộ" else "Chờ kết nối",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.Accent
                        )
                    }

                    if (displayNodes.isEmpty()) {
                        Text(
                            text = "Đã kết nối với ${state.hostName} · Đang tải danh sách thiết bị khác...",
                            fontSize = 12.sp,
                            color = DuoColors.InkSecondary
                        )
                    } else {
                        displayNodes.forEachIndexed { nodeIdx, node ->
                            key(node.deviceId) {
                            val isMe = localPeerId.isNotBlank() && node.deviceId == localPeerId
                            val modeBadge = when {
                                node.isPrimary -> "MÀN CHÍNH #1"
                                node.mode == "extend" -> "EXTEND #${node.displayIndex}"
                                node.mode == "kvm" -> "KVM (CHUỘT)"
                                node.mode == "duplicate" -> "DUPLICATE"
                                node.mode == "second_only" -> "CHỈ MÀN PHỤ"
                                else -> "ĐANG CHỜ"
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(DuoColors.Canvas)
                                    .border(
                                        1.dp,
                                        if (isMe) DuoColors.Accent else DuoColors.Hairline,
                                        RoundedCornerShape(14.dp)
                                    )
                                    .then(
                                        if (nodeIdx == displayNodes.lastIndex && discoveredHosts.isNotEmpty()) {
                                            Modifier.focusProperties { down = firstDiscoveredFocus }
                                        } else Modifier
                                    )
                                    .duoInteractive(RoundedCornerShape(14.dp)) {
                                        if (!isMe) {
                                            if (node.isPrimary) {
                                                onGoToDisplayControlWin()
                                            } else {
                                                onOpenProjectDialog()
                                            }
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (node.connected) Color(0xFF2FA85B) else Color(0xFFB5B0A6))
                                    )
                                    Icon(
                                        if (node.platform == "windows") Icons.Default.Computer else Icons.Default.Smartphone,
                                        contentDescription = null,
                                        tint = if (node.connected) DuoColors.InkPrimary else DuoColors.InkMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Column {
                                        Text(
                                            text = "#${node.displayIndex} · ${node.customName}" + if (isMe) " (Máy này)" else "",
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.InkPrimary
                                        )
                                        Text(
                                            text = "${if (node.connected) "Trực tuyến" else "Ngoại tuyến"} · ${node.width}×${node.height} · ${node.refreshRate}Hz",
                                            fontSize = 10.5.sp,
                                            color = if (node.connected) DuoColors.InkSecondary else DuoColors.InkMuted
                                        )
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (node.mode == "source_only" && !node.isPrimary) DuoColors.Surface else DuoColors.InkPrimary)
                                        .padding(horizontal = 9.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = modeBadge,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (node.mode == "source_only" && !node.isPrimary) DuoColors.InkSecondary else DuoColors.Surface
                                    )
                                }
                            }
                            }
                        }
                    }
                }
            }

            // 2. AUTO-DISCOVERED & SAVED DEVICES — Connected First, Disconnected After (Stable Smooth Order + Frosted Blur Veil!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                    .animateContentSize(animationSpec = tween(320))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (discoveredHosts.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Wifi, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(20.dp))
                        }
                        Text(
                            text = strings.searchingDevices,
                            fontSize = 13.sp,
                            color = DuoColors.InkSecondary
                        )
                    }
                } else {
                    val normalizeName: (String) -> String = { raw ->
                        raw.trim()
                            .replace(Regex("\\s*[·•-]\\s*USB(?:-C)?(?:\\s*0ms)?$", RegexOption.IGNORE_CASE), "")
                            .lowercase()
                            .replace(Regex("[^a-z0-9]"), "")
                    }
                    val formatHostTransport: (DiscoveredHost) -> String = { h ->
                        val ip = h.ip.trim()
                        val isUsb = h.transport.equals("usb", ignoreCase = true) ||
                            ip == "127.0.0.1" || ip == "localhost" || ip.startsWith("192.168.42.")
                        val isHotspot = h.transport.equals("hotspot", ignoreCase = true) ||
                            ip.startsWith("192.168.137.") || ip.startsWith("192.168.43.") || ip.startsWith("192.168.49.")
                        when {
                            isUsb -> "USB / Type-C · 0ms"
                            isHotspot -> if (ip.isNotBlank()) "Hotspot · $ip" else "Hotspot"
                            ip.isNotBlank() -> "Wi-Fi · $ip"
                            else -> "Chưa có IP"
                        }
                    }
                    val isHostCurrentlyConnected: (DiscoveredHost) -> Boolean = { h ->
                        val hNorm = normalizeName(h.name)
                        val matchActiveHost = state.connected && (
                            (h.ip.isNotBlank() && h.ip == state.hostIp && (h.ip != "127.0.0.1" || h.port == state.hostPort)) ||
                                (hNorm.isNotBlank() && hNorm == normalizeName(state.hostName))
                            )
                        val matchClient = hostClients.any { hc ->
                            (h.peerId.isNotBlank() && hc.peerId == h.peerId) ||
                                (h.ip.isNotBlank() && h.ip != "127.0.0.1" && hc.ip == h.ip) ||
                                (hNorm.isNotBlank() && hNorm == normalizeName(hc.deviceName))
                        }
                        matchActiveHost || matchClient
                    }
                    // Strictly stable sort: Connected FIRST, Disconnected AFTER, preserving firstSeenMs (no random jumping!)
                    val orderedHosts = remember(discoveredHosts, state.connected, state.hostIp, state.hostName, hostClients) {
                        discoveredHosts.sortedWith(
                            compareByDescending<DiscoveredHost> { isHostCurrentlyConnected(it) }
                                .thenBy { it.firstSeenMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
                                .thenBy { it.peerId.ifBlank { it.name.lowercase() } }
                        )
                    }

                    orderedHosts.forEachIndexed { idx, host ->
                        val hostKey = host.peerId.ifBlank { "${host.os}:${normalizeName(host.name).ifBlank { host.ip }}" }
                        key(hostKey) {
                            val isConnectedCard = isHostCurrentlyConnected(host)
                            val isWaking = wakingHostIp == hostKey
                            val isDeleteShown = deleteRevealedIp == hostKey
                            val hoverInteraction = remember { MutableInteractionSource() }
                            val isHovered by hoverInteraction.collectIsHoveredAsState()
                            var isFocused by remember { mutableStateOf(false) }
                            val isRevealed = isConnectedCard || isHovered || isFocused || revealedDisconnectedKey == hostKey || isDeleteShown || isWaking
                            val blurDp by animateDpAsState(
                                targetValue = if (isRevealed) 0.dp else 4.5.dp,
                                animationSpec = tween(260),
                                label = "hostCardBlur"
                            )
                            val veilAlpha by animateFloatAsState(
                                targetValue = if (isRevealed) 0f else 1f,
                                animationSpec = tween(260),
                                label = "hostCardVeil"
                            )
                            val transportText = formatHostTransport(host)

                            val hostCardInnerModifier = Modifier
                                .fillMaxWidth()
                                .background(DuoColors.Canvas)
                                .padding(horizontal = 13.dp, vertical = 11.dp)

                            val hostInfoBlock: @Composable (Modifier) -> Unit = { infoMod ->
                                Row(
                                    modifier = infoMod,
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(if (isConnectedCard || host.online) DuoColors.InkPrimary else DuoColors.Subtle),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            if (host.os == "android") Icons.Default.Smartphone else Icons.Default.Computer,
                                            contentDescription = null,
                                            tint = if (isConnectedCard || host.online) DuoColors.OnInkPrimary else DuoColors.InkMuted,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = host.name,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            if (isConnectedCard) {
                                                val connIcon = when {
                                                    host.transport.equals("usb", ignoreCase = true) ||
                                                        host.ip == "127.0.0.1" || host.ip == "localhost" || host.ip.startsWith("192.168.42.") ->
                                                        Icons.Default.Usb
                                                    host.transport.equals("hotspot", ignoreCase = true) ||
                                                        host.ip.startsWith("192.168.137.") || host.ip.startsWith("192.168.43.") || host.ip.startsWith("192.168.49.") ->
                                                        Icons.Default.WifiTethering
                                                    else -> Icons.Default.Wifi
                                                }
                                                Icon(
                                                    imageVector = connIcon,
                                                    contentDescription = transportText,
                                                    tint = DuoColors.Accent,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            }
                                            Text(
                                                text = "${if (host.os == "android") "Android" else "Windows PC"} · ${
                                                    when {
                                                        isConnectedCard -> "Đã kết nối"
                                                        host.online -> strings.pcOnline
                                                        else -> strings.pcSleeping
                                                    }
                                                } · $transportText",
                                                fontSize = 11.sp,
                                                color = if (isConnectedCard || host.online) DuoColors.Accent else DuoColors.InkMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }

                            val hostActionButtons: @Composable () -> Unit = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, CircleShape)
                                            .focusProperties { canFocus = false }
                                            .duoInteractive(CircleShape) {
                                                wakingHostIp = hostKey
                                                onWakeHost(host)
                                            }
                                            .padding(horizontal = 10.dp, vertical = 7.dp)
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Icon(Icons.Default.Bolt, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                                            Text(
                                                text = if (isWaking) "..." else strings.wakePcBtn,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = DuoColors.InkPrimary,
                                                maxLines = 1
                                            )
                                        }
                                    }

                                    if (!isConnectedCard && !isDeleteShown) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(Color(0xFF6B6965))
                                                .focusProperties { canFocus = false }
                                                .duoInteractive(CircleShape) { onConnect(host.ip, host.port) }
                                                .padding(horizontal = 10.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = "Làm màn hình #2",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }

                                    if ((host.online || isConnectedCard) && !isDeleteShown) {
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (isConnectedCard) DuoColors.Accent else DuoColors.InkPrimary)
                                                .focusProperties { canFocus = false }
                                                .duoInteractive(CircleShape) { onConnect(host.ip, host.port) }
                                                .padding(horizontal = 12.dp, vertical = 7.dp)
                                        ) {
                                            Text(
                                                text = if (isConnectedCard) "Đã kết nối" else strings.tapToConnect,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isConnectedCard) DuoColors.OnAccent else DuoColors.OnInkPrimary,
                                                maxLines = 1
                                            )
                                        }
                                    }

                                    if (isDeleteShown) {
                                        Box(
                                            modifier = Modifier
                                                .size(32.dp)
                                                .clip(CircleShape)
                                                .background(DuoColors.Accent)
                                                .border(1.dp, DuoColors.InkPrimary, CircleShape)
                                                .focusProperties { canFocus = false }
                                                .duoInteractive(CircleShape) {
                                                    deleteRevealedIp = null
                                                    onRemoveHost(host.peerId.ifBlank { host.ip })
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = "Xóa thiết bị",
                                                tint = DuoColors.OnAccent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(if (idx == 0) Modifier.focusRequester(firstDiscoveredFocus) else Modifier)
                                    .then(if (idx == 0 && !state.connected) Modifier.focusRequester(contentEntryFocus) else Modifier)
                                    .clip(RoundedCornerShape(16.dp))
                                    .border(
                                        if (isDeleteShown || isConnectedCard) 1.5.dp else 1.dp,
                                        when {
                                            isDeleteShown || isConnectedCard -> DuoColors.Accent
                                            host.online -> DuoColors.Hairline
                                            else -> DuoColors.Hairline.copy(alpha = 0.7f)
                                        },
                                        RoundedCornerShape(16.dp)
                                    )
                                    .hoverable(hoverInteraction)
                                    .onFocusChanged { fs ->
                                        isFocused = fs.isFocused || fs.hasFocus
                                        if (isFocused && !isConnectedCard) {
                                            revealedDisconnectedKey = hostKey
                                        }
                                    }
                                    .duoInteractiveHoldable(
                                        shape = RoundedCornerShape(16.dp),
                                        onLongClick = {
                                            revealedDisconnectedKey = hostKey
                                            deleteRevealedIp = if (isDeleteShown) null else hostKey
                                        }
                                    ) {
                                        if (isDeleteShown) {
                                            deleteRevealedIp = null
                                        } else if (!isConnectedCard && revealedDisconnectedKey != hostKey) {
                                            // First tap smoothly clears the frosted disconnect blur to reveal full sharp controls!
                                            revealedDisconnectedKey = hostKey
                                        } else {
                                            selectedActionHost = host
                                        }
                                    }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(if (blurDp > 0.1.dp) Modifier.blur(blurDp) else Modifier)
                                        .alpha(if (isRevealed) 1f else 0.78f)
                                ) {
                                    if (metrics.isWide) {
                                        Row(
                                            modifier = hostCardInnerModifier,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            hostInfoBlock(Modifier.weight(1f).padding(end = 10.dp))
                                            hostActionButtons()
                                        }
                                    } else {
                                        Column(
                                            modifier = hostCardInnerModifier,
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            hostInfoBlock(Modifier.fillMaxWidth())
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {
                                                hostActionButtons()
                                            }
                                        }
                                    }
                                }

                                // Soft Frosted Disconnect Blur Veil with compact orange Lightning Bolt + crisp white device name
                                if (!isConnectedCard && veilAlpha > 0.02f) {
                                    Box(
                                        modifier = Modifier
                                            .matchParentSize()
                                            .background(
                                                Color(0xFF0E1015).copy(
                                                    alpha = (if (DuoColors.isDark) 0.52f else 0.36f) * veilAlpha
                                                )
                                            )
                                            .duoInteractive(RoundedCornerShape(18.dp)) {
                                                revealedDisconnectedKey = hostKey
                                            }
                                            .padding(horizontal = 14.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bolt,
                                                contentDescription = "Chạm để hiện thiết bị / Đánh thức",
                                                tint = DuoColors.Accent.copy(alpha = veilAlpha),
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Text(
                                                text = host.name,
                                                fontSize = 12.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White.copy(alpha = veilAlpha),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Text(
                        text = "Chạm hoặc đưa chuột / D-Pad vào thẻ mờ để hiện rõ · Nhấn giữ để xóa",
                        fontSize = 10.5.sp,
                        color = DuoColors.InkMuted
                    )
                }

                if (state.errorMsg != null) {
                    Text(state.errorMsg, fontSize = 11.5.sp, color = Color(0xFFB73A2B))
                }

                // 1-Tap USB 0ms Direct Button right inside the clean card
                Button(
                    onClick = { onConnect("127.0.0.1", DuoProtocol.HUB_PORT) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .duoFocusRing(CircleShape),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                ) {
                    Icon(Icons.Default.Usb, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(strings.usbDirectConnect, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                }
            }

            // 3. COMPACT STATUS ROW: Network Bonding + Remote Touch (Only highlights if action needed!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val tel = state.netTelemetry
                val isCloudWan = state.transport == "Global WAN"
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                        .duoInteractive(RoundedCornerShape(16.dp), enabled = !isCloudWan) {
                            onToggleNetMesh(!state.netMeshActive)
                        }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.Hub,
                            contentDescription = null,
                            tint = if (state.netMeshActive) DuoColors.Accent else DuoColors.InkMuted,
                            modifier = Modifier.size(17.dp)
                        )
                        Column {
                            Text(
                                text = if (isCloudWan) strings.netMeshWanPaused
                                else if (state.netMeshActive) "${strings.netMeshActive} · ${tel?.estimatedMbps ?: 0}M"
                                else strings.netMeshOff,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.InkPrimary
                            )
                        }
                    }
                    Text(
                        text = if (isCloudWan) "WAN" else if (state.netMeshActive) "ON" else "OFF",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (state.netMeshActive) DuoColors.Accent else DuoColors.InkMuted
                    )
                }

                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (accessibilityEnabled) DuoColors.Surface else DuoColors.AccentSoft)
                        .border(
                            1.dp,
                            if (accessibilityEnabled) DuoColors.Hairline else DuoColors.Accent,
                            RoundedCornerShape(16.dp)
                        )
                        .duoInteractive(RoundedCornerShape(16.dp)) { onOpenAccessibilitySettings() }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Default.AccessibilityNew,
                            contentDescription = null,
                            tint = if (accessibilityEnabled) DuoColors.Accent else DuoColors.InkPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = if (accessibilityEnabled) strings.remoteTouchEnabled else strings.enableRemoteTouch,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary
                        )
                    }
                    Text(
                        text = if (accessibilityEnabled) "ON" else "→",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent
                    )
                }
            }

            val onlineWinHost = discoveredHosts.firstOrNull { it.os == "windows" && it.online }
            val preferredWinHost = onlineWinHost
                ?: discoveredHosts.firstOrNull { it.os == "windows" }
                ?: discoveredHosts.firstOrNull()
            val bondingHostIp = onlineWinHost?.ip?.takeIf { it.isNotBlank() }
                ?: state.hostIp.ifBlank { preferredWinHost?.ip ?: "" }
            val bondingHostName = onlineWinHost?.name?.takeIf { it.isNotBlank() }
                ?: state.hostName.ifBlank { preferredWinHost?.name ?: "Host" }
            val bondingHostPort = onlineWinHost?.port?.takeIf { it > 0 }
                ?: (if (state.hostPort > 0) state.hostPort else (preferredWinHost?.port?.takeIf { it > 0 } ?: 19840))
            AdaptiveBondingCard(
                suggestedHostIp = bondingHostIp,
                suggestedHostName = bondingHostName,
                suggestedHostPort = bondingHostPort,
                localPeerId = localPeerId
            )

            // 3.4 OPTIONAL ACCOUNT SYNC (Gmail / Phone) — Local LAN / Hotspot / USB ALWAYS work without login!
            AccountSyncSectionCard(
                accountSync = accountSync,
                onSignIn = onSignInAccount,
                onSignOut = onSignOutAccount,
                onSyncNow = onSyncAccountNow,
                onConnectRdp = onConnectAccountDeviceRdp,
                onConnectDuo = onConnectAccountDeviceDuo,
                onConnectLan = onConnectAccountDeviceLan
            )

            // 3.5 ZERO-CONFIG INTERNET / 4G REMOTE CONTROL (9-digit Device ID + Password, zero VPS!)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            Icons.Default.Public,
                            contentDescription = null,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Windows Remote Desktop (RDP) · 4G / Internet",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary
                        )
                    }
                }

                OutlinedTextField(
                    value = inetTargetId,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(9)
                        inetTargetId = when {
                            digits.length <= 3 -> digits
                            digits.length <= 6 -> "${digits.substring(0, 3)} ${digits.substring(3)}"
                            else -> "${digits.substring(0, 3)} ${digits.substring(3, 6)} ${digits.substring(6)}"
                        }
                        if (internetError != null) onClearInternetError()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Mã máy (9 số)", fontSize = 12.sp) },
                    placeholder = { Text("Ví dụ: 699 480 923", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                OutlinedTextField(
                    value = inetTargetPass,
                    onValueChange = {
                        inetTargetPass = it
                        if (internetError != null) onClearInternetError()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Mật khẩu", fontSize = 12.sp) },
                    placeholder = { Text("Nhập mật khẩu hiện trên PC ở nhà", fontSize = 12.sp) },
                    visualTransformation = if (inetShowPass) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { inetShowPass = !inetShowPass },
                            modifier = Modifier.duoFocusRing(CircleShape)
                        ) {
                            Icon(
                                if (inetShowPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                                tint = DuoColors.InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .duoInteractive(RoundedCornerShape(8.dp)) { inetRemember = !inetRemember }
                            .padding(end = 8.dp)
                    ) {
                        Checkbox(
                            checked = inetRemember,
                            onCheckedChange = { inetRemember = it },
                            colors = CheckboxDefaults.colors(
                                checkedColor = DuoColors.Accent,
                                checkmarkColor = DuoColors.OnAccent
                            )
                        )
                        Text(
                            text = "Nhớ mật khẩu",
                            fontSize = 12.5.sp,
                            color = DuoColors.InkPrimary
                        )
                    }
                }

                val canConnectInet = !internetResolving &&
                    InternetRemoteResolver.normalizeDeviceIdDigits(inetTargetId).length >= 6 &&
                    inetTargetPass.isNotBlank()

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onConnectInternetRdp(inetTargetId, inetTargetPass, inetRemember)
                        },
                        enabled = canConnectInet,
                        modifier = Modifier.weight(1.4f).height(44.dp).duoFocusRing(CircleShape),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = DuoColors.Accent,
                            contentColor = DuoColors.OnAccent
                        )
                    ) {
                        if (internetResolving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = DuoColors.OnAccent
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Đang kết nối...", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                        } else {
                            Icon(Icons.Default.Computer, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Remote Desktop", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            onConnectInternetRemote(inetTargetId, inetTargetPass, inetRemember)
                        },
                        enabled = canConnectInet,
                        modifier = Modifier.weight(0.95f).height(44.dp).duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Text("DUO H.264", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                }

                if (!rdpStatusMessage.isNullOrBlank()) {
                    Text(
                        text = rdpStatusMessage,
                        fontSize = 12.sp,
                        color = Color(0xFF22C55E),
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (rdpNeedsViewer != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Accent, RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Máy chưa cài trình xem Microsoft Remote Desktop (Windows App). Cầu nối RDP (${rdpNeedsViewer.mode}) đã mở sẵn tại ${rdpNeedsViewer.endpoint}.",
                            fontSize = 11.5.sp,
                            color = DuoColors.InkPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onOpenRdpStoreInstall,
                                modifier = Modifier.weight(1f).height(36.dp).duoFocusRing(CircleShape, Color.White),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = DuoColors.Accent,
                                    contentColor = DuoColors.OnAccent
                                )
                            ) {
                                Text("Cài Windows App", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                            }
                            OutlinedButton(
                                onClick = { onConnectInternetRemote(inetTargetId, inetTargetPass, inetRemember) },
                                modifier = Modifier.weight(1f).height(36.dp).duoFocusRing(CircleShape),
                                shape = CircleShape
                            ) {
                                Text("Dùng DUO ngay", fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                            }
                        }
                    }
                }

                if (!internetError.isNullOrBlank()) {
                    Text(
                        text = internetError,
                        fontSize = 12.sp,
                        color = Color(0xFFEF4444),
                        fontWeight = FontWeight.Medium
                    )
                }

                Text(
                    text = "Nhập Mã máy & Mật khẩu trên PC ở nhà. Tự chọn Direct TCP+UDP (LAN/VPN) hoặc cầu nối bảo mật qua 4G/5G.",
                    fontSize = 11.5.sp,
                    color = DuoColors.InkSecondary
                )

                if (savedInternetPeers.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Máy đã lưu:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                        savedInternetPeers.take(4).forEach { sp ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(DuoColors.Canvas)
                                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                                    .duoInteractive(RoundedCornerShape(12.dp)) {
                                        inetTargetId = sp.deviceId
                                        inetTargetPass = sp.password
                                        onConnectInternetRdp(sp.deviceId, sp.password, true)
                                    }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = sp.deviceName.ifBlank { sp.deviceId },
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DuoColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = sp.deviceId,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = DuoColors.Accent
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveSavedInternetPeer(sp.deviceId) },
                                    modifier = Modifier.size(28.dp).duoFocusRing(CircleShape)
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Xóa",
                                        tint = DuoColors.InkSecondary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. COLLAPSIBLE ADVANCED CONNECTIONS (Manual IP / Wi-Fi Direct P2P / Global 9-Digit WAN ID)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .duoInteractive(RoundedCornerShape(10.dp)) { showMoreOptions = !showMoreOptions }
                        .padding(vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (showMoreOptions) strings.hideOptions else strings.moreConnectOptions,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkSecondary
                    )
                    Icon(
                        if (showMoreOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = DuoColors.InkSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                if (showMoreOptions) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("lan" to "IP", "p2p" to "Direct P2P", "global" to "Global ID").forEach { (id, label) ->
                            val active = moreTab == id
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) DuoColors.InkPrimary else Color.Transparent)
                                    .duoInteractive(CircleShape) { moreTab = id }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (active) DuoColors.Surface else DuoColors.InkSecondary
                                )
                            }
                        }
                    }

                    when (moreTab) {
                        "lan" -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = manualIp,
                                    onValueChange = { manualIp = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    placeholder = { Text("192.168.1.42", fontSize = 12.sp) },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = DuoColors.InkPrimary,
                                        unfocusedBorderColor = DuoColors.Hairline
                                    )
                                )
                                Button(
                                    onClick = { onConnect(manualIp, DuoProtocol.HUB_PORT) },
                                    modifier = Modifier.height(50.dp).duoFocusRing(RoundedCornerShape(12.dp)),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary)
                                ) {
                                    Text(if (state.connecting) "..." else "Go", fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf("windows" to "Windows", "android" to "Android").forEach { (id, label) ->
                                    val act = manualWakeOs == id
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(if (act) DuoColors.InkPrimary else DuoColors.Canvas)
                                            .border(1.dp, if (act) DuoColors.InkPrimary else DuoColors.Hairline, CircleShape)
                                            .duoInteractive(CircleShape) { manualWakeOs = id }
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(label, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = if (act) DuoColors.Surface else DuoColors.InkSecondary)
                                    }
                                }
                                Button(
                                    onClick = {
                                        val ip = manualIp.trim()
                                        if (ip.isNotBlank()) {
                                            wakingHostIp = ip
                                            onWakeHost(
                                                DiscoveredHost(
                                                    name = ip,
                                                    ip = ip,
                                                    port = if (manualWakeOs == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT,
                                                    screenWidth = if (manualWakeOs == "android") 1080 else 1920,
                                                    screenHeight = if (manualWakeOs == "android") 2400 else 1080,
                                                    lastSeenMs = System.currentTimeMillis(),
                                                    os = manualWakeOs,
                                                    duoInstalled = false
                                                )
                                            )
                                        }
                                    },
                                    modifier = Modifier.weight(1f).height(36.dp).duoFocusRing(CircleShape, Color.White),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                                ) {
                                    Icon(Icons.Default.Bolt, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Đánh thức & gửi bộ cài", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                                }
                            }
                        }

                        "p2p" -> {
                            Text(wifiDirectState.statusText, fontSize = 11.5.sp, color = DuoColors.InkSecondary)
                            if (wifiDirectState.groupActive && wifiDirectState.ssid.isNotBlank()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(DuoColors.Canvas)
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text("SSID: ${wifiDirectState.ssid}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                                    Text("Pass: ${wifiDirectState.passphrase}", fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = DuoColors.Accent)
                                    Text("IP: ${wifiDirectState.groupOwnerIp}", fontSize = 11.sp, color = DuoColors.InkSecondary)
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { if (wifiDirectState.groupActive) onStopWifiDirect() else onStartWifiDirectGroup() },
                                    modifier = Modifier.weight(1f).height(40.dp).duoFocusRing(CircleShape),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = if (wifiDirectState.groupActive) DuoColors.InkPrimary else DuoColors.Accent,
                                        contentColor = if (wifiDirectState.groupActive) DuoColors.OnInkPrimary else DuoColors.OnAccent
                                    )
                                ) {
                                    Icon(
                                        Icons.Default.WifiTethering,
                                        contentDescription = null,
                                        tint = if (wifiDirectState.groupActive) DuoColors.OnInkPrimary else DuoColors.OnAccent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (wifiDirectState.groupActive) "Stop P2P" else "Direct P2P",
                                        fontSize = 11.5.sp,
                                        color = if (wifiDirectState.groupActive) DuoColors.OnInkPrimary else DuoColors.OnAccent
                                    )
                                }
                                OutlinedButton(
                                    onClick = onScanWifiDirect,
                                    modifier = Modifier.height(40.dp).duoFocusRing(CircleShape),
                                    shape = CircleShape
                                ) {
                                    Text("Scan", fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                                }
                            }
                        }

                        else -> {
                            OutlinedTextField(
                                value = relayUrl,
                                onValueChange = { relayUrl = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                label = { Text("Cloud Relay URL", fontSize = 11.5.sp) },
                                shape = RoundedCornerShape(12.dp)
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = remoteDeviceId,
                                    onValueChange = { remoteDeviceId = it },
                                    modifier = Modifier.weight(1f),
                                    singleLine = true,
                                    label = { Text("9-Digit PC ID", fontSize = 11.5.sp) },
                                    shape = RoundedCornerShape(12.dp)
                                )
                                Button(
                                    onClick = { onConnectGlobalRelay(relayUrl, remoteDeviceId) },
                                    modifier = Modifier.height(50.dp).duoFocusRing(CircleShape),
                                    shape = CircleShape,
                                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                                ) {
                                    Icon(Icons.Default.Public, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Go", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(6.dp))
        }

        val targetHost = selectedActionHost
        if (targetHost != null) {
            LaunchedEffect(targetHost.ip) {
                runCatching { actionDialogFirstFocus.requestFocus() }
            }
            Dialog(onDismissRequest = { selectedActionHost = null }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(DuoColors.InkPrimary),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                if (targetHost.os == "android") Icons.Default.Smartphone else Icons.Default.Computer,
                                contentDescription = null,
                                tint = DuoColors.Accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column {
                            Text(targetHost.name, fontSize = 15.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                            Text(
                                "${if (targetHost.os == "android") "Android" else "Windows PC"} · ${targetHost.ip}",
                                fontSize = 11.5.sp,
                                color = DuoColors.InkSecondary
                            )
                        }
                    }

                    // 1. Kết nối (or primary if online)
                    Button(
                        onClick = {
                            selectedActionHost = null
                            onConnect(targetHost.ip, targetHost.port)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .focusRequester(actionDialogFirstFocus)
                            .duoFocusRing(CircleShape),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary)
                    ) {
                        Text(strings.tapToConnect, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoColors.Surface)
                    }

                    // 2. Tôi là Host (Đảo vai trò: thiết bị kia trở thành màn hình phụ!)
                    Button(
                        onClick = {
                            selectedActionHost = null
                            onClaimHostOver(targetHost.ip, targetHost.port)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .duoFocusRing(CircleShape),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F1F1F))
                    ) {
                        Text("Tôi là Host (${targetHost.name} làm màn phụ)", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                    }

                    // 3. Đánh thức
                    Button(
                        onClick = {
                            selectedActionHost = null
                            wakingHostIp = targetHost.ip
                            onWakeHost(targetHost)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .duoFocusRing(CircleShape),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                    ) {
                        Icon(Icons.Default.Bolt, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(strings.wakePcBtn, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }

                    // 3. Xóa thiết bị & Đóng
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                selectedActionHost = null
                                onRemoveHost(targetHost.ip)
                            },
                            modifier = Modifier.weight(1f).height(40.dp).duoFocusRing(CircleShape),
                            shape = CircleShape
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp), tint = DuoColors.Accent)
                            Spacer(Modifier.width(4.dp))
                            Text("Xóa", fontSize = 12.sp, color = DuoColors.InkPrimary)
                        }
                        OutlinedButton(
                            onClick = { selectedActionHost = null },
                            modifier = Modifier.weight(1f).height(40.dp).duoFocusRing(CircleShape),
                            shape = CircleShape
                        ) {
                            Text("Đóng", fontSize = 12.sp, color = DuoColors.InkSecondary)
                        }
                    }
                }
            }
        }
    }
}
