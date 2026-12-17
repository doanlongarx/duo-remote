package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.AndroidAuthSession
import com.duo.remote.core.DiscoveredHost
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
    discoveredHosts: List<DiscoveredHost>,
    accessibilityEnabled: Boolean,
    onConnect: (ip: String, port: Int) -> Unit,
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
    onShareAndroidToWin: () -> Unit
) {
    var connectMode by remember { mutableStateOf("lan") } // "lan" | "p2p" | "global"
    var manualIp by remember(state.hostIp) { mutableStateOf(state.hostIp.ifBlank { "192.168.1.42" }) }
    var relayUrl by remember(savedRelayUrl) { mutableStateOf(savedRelayUrl) }
    var remoteDeviceId by remember(savedRemoteId) { mutableStateOf(savedRemoteId) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val metrics = computeLayoutMetrics(maxWidth, maxHeight)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.horizontalPad, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Editorial Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorialKicker("Windows & Android Bridge")
                    DualWeightHeadline(
                        if (metrics.isWide) {
                            listOf("Seamless " to false, "Control " to true, "Across Every " to false, "Device" to true)
                        } else {
                            listOf("Seamless " to false, "Control\n" to true, "Across " to false, "Devices" to true)
                        },
                        fontSizeSp = metrics.headlineSizeSp
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorialIndexRule("01", "04")
                    if (authSession != null) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { onSignOut() }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Default.VerifiedUser, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                            Text(authSession.channel.uppercase(), fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = "Sign out", tint = DuoColors.InkMuted, modifier = Modifier.size(12.dp))
                        }
                    }
                }
            }

            val circlesBlock: @Composable () -> Unit = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    OverlappingDeviceCircles(
                        state = state,
                        circleSize = metrics.circleDiameter,
                        onGoToDisplayControlWin = onGoToDisplayControlWin,
                        onShareAndroidToWin = onShareAndroidToWin
                    )
                    if (state.connected) {
                        ConnectedActionsRow(strings, onGoToDisplayControlWin, onDisconnect)
                    }
                }
            }

            val controlsBlock: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    QuickConnectCard(
                        strings = strings,
                        connectMode = connectMode,
                        onChangeMode = { connectMode = it },
                        state = state,
                        wifiDirectState = wifiDirectState,
                        discoveredHosts = discoveredHosts,
                        manualIp = manualIp,
                        onManualIpChange = { manualIp = it },
                        relayUrl = relayUrl,
                        onRelayUrlChange = { relayUrl = it },
                        remoteDeviceId = remoteDeviceId,
                        onRemoteDeviceIdChange = { remoteDeviceId = it },
                        onConnect = onConnect,
                        onConnectGlobalRelay = onConnectGlobalRelay,
                        onStartWifiDirectGroup = onStartWifiDirectGroup,
                        onScanWifiDirect = onScanWifiDirect,
                        onStopWifiDirect = onStopWifiDirect,
                        onRefreshDiscovery = onRefreshDiscovery
                    )
                    NetMeshStatusCard(strings = strings, state = state, onToggleNetMesh = onToggleNetMesh)
                    AccessibilityCard(strings, accessibilityEnabled, onOpenAccessibilitySettings)
                }
            }

            if (metrics.isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1.05f), contentAlignment = Alignment.Center) { circlesBlock() }
                    Box(modifier = Modifier.weight(1f)) { controlsBlock() }
                }
            } else {
                circlesBlock()
                controlsBlock()
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun OverlappingDeviceCircles(
    state: DuoUiState,
    circleSize: Dp,
    onGoToDisplayControlWin: () -> Unit,
    onShareAndroidToWin: () -> Unit
) {
    Box(
        modifier = Modifier
            .width(circleSize * 1.84f)
            .height(circleSize * 1.46f),
        contentAlignment = Alignment.Center
    ) {
        // Left-Upper Obsidian Black Circle: Windows Host (Exact 1:1 Aspect Ratio)
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .size(circleSize)
                .aspectRatio(1f)
                .shadow(16.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
                .clip(CircleShape)
                .background(Color(0xFF080808))
                .duoInteractive(CircleShape, enabled = state.connected) { onGoToDisplayControlWin() }
                .padding(start = 22.dp, end = 42.dp, top = 20.dp, bottom = 22.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Text(
                    text = if (state.connected) "HOST · ONLINE" else "HOST · PC",
                    fontSize = 9.5.sp,
                    letterSpacing = 1.4.sp,
                    color = if (state.connected) DuoColors.Accent else Color(0xFF8C8983)
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (state.connected) state.hostName else "Windows",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = if (state.connected) {
                        "${state.hostWidth}×${state.hostHeight} · ${state.rttMs}ms\nTap to control PC"
                    } else {
                        "Connect on LAN, USB 0ms, or Worldwide Relay."
                    },
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = Color(0xFFA29F99)
                )
            }
        }

        // Right-Lower Pearlescent White Circle: Android Peer (Exact 1:1 Aspect Ratio)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .offset(x = (-3).dp, y = (-3).dp)
                .size(circleSize)
                .aspectRatio(1f)
                .shadow(14.dp, CircleShape, ambientColor = Color(0x33000000))
                .clip(CircleShape)
                .background(pearlescentLightCircleBrush())
                .border(1.dp, Color.White, CircleShape)
                .duoInteractive(CircleShape, enabled = state.connected) { onShareAndroidToWin() }
                .padding(start = 28.dp, end = 20.dp, top = 20.dp, bottom = 20.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                Text(
                    text = if (state.connected) "MONITOR #${state.displaySlot} · ${state.transport.uppercase()}" else "PEER · READY",
                    fontSize = 9.5.sp,
                    letterSpacing = 1.4.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.Accent
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Android",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = if (state.connected) {
                        "Tap to share this Android screen to Windows."
                    } else {
                        "Touch, Mouse, D-Pad, File Bridge & 48kHz Audio."
                    },
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = DuoColors.InkSecondary
                )
            }
        }
    }
}

@Composable
private fun ConnectedActionsRow(
    strings: DuoAndroidStrings,
    onGoToDisplayControlWin: () -> Unit,
    onDisconnect: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Button(
            onClick = onGoToDisplayControlWin,
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .duoFocusRing(CircleShape),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary)
        ) {
            Text(strings.controlPc, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(15.dp))
        }
        OutlinedButton(
            onClick = onDisconnect,
            modifier = Modifier
                .height(42.dp)
                .duoFocusRing(CircleShape),
            shape = CircleShape
        ) {
            Text(strings.disconnect, fontSize = 13.sp, color = DuoColors.InkPrimary)
        }
    }
}

@Composable
private fun QuickConnectCard(
    strings: DuoAndroidStrings,
    connectMode: String,
    onChangeMode: (String) -> Unit,
    state: DuoUiState,
    wifiDirectState: WifiDirectState,
    discoveredHosts: List<DiscoveredHost>,
    manualIp: String,
    onManualIpChange: (String) -> Unit,
    relayUrl: String,
    onRelayUrlChange: (String) -> Unit,
    remoteDeviceId: String,
    onRemoteDeviceIdChange: (String) -> Unit,
    onConnect: (String, Int) -> Unit,
    onConnectGlobalRelay: (String, String) -> Unit,
    onStartWifiDirectGroup: () -> Unit,
    onScanWifiDirect: () -> Unit,
    onStopWifiDirect: () -> Unit,
    onRefreshDiscovery: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, CircleShape)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                listOf("lan" to "LAN/USB", "p2p" to "Direct P2P", "global" to "WAN").forEach { (id, label) ->
                    val active = connectMode == id
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (active) DuoColors.InkPrimary else Color.Transparent)
                            .duoInteractive(CircleShape) { onChangeMode(id) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (active) Color.White else DuoColors.InkSecondary
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .duoInteractive(CircleShape) { onRefreshDiscovery() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh", modifier = Modifier.size(16.dp))
            }
        }

        if (connectMode == "p2p") {
            // Direct Device-to-Device Wi-Fi Direct (NO Router / NO LAN required!)
            Text(
                text = wifiDirectState.statusText,
                fontSize = 11.5.sp,
                color = DuoColors.InkSecondary
            )
            if (wifiDirectState.groupActive && wifiDirectState.ssid.isNotBlank()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("Direct Wi-Fi SSID: ${wifiDirectState.ssid}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = FontFamily.Monospace)
                    Text("Passphrase: ${wifiDirectState.passphrase}", fontSize = 11.5.sp, fontFamily = FontFamily.Monospace, color = DuoColors.Accent)
                    Text("Direct IP: ${wifiDirectState.groupOwnerIp}", fontSize = 11.sp, color = DuoColors.InkSecondary)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { if (wifiDirectState.groupActive) onStopWifiDirect() else onStartWifiDirectGroup() },
                    modifier = Modifier.weight(1f).height(40.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = if (wifiDirectState.groupActive) DuoColors.InkPrimary else DuoColors.Accent)
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (wifiDirectState.groupActive) "Stop P2P" else "Create Direct P2P", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onScanWifiDirect,
                    modifier = Modifier.height(40.dp),
                    shape = CircleShape
                ) {
                    Text("Scan", fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                }
            }
            if (wifiDirectState.peers.isNotEmpty()) {
                wifiDirectState.peers.forEach { p ->
                    Text("• $p", fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                }
            }
        } else if (connectMode == "lan") {
            Button(
                onClick = { onConnect("127.0.0.1", DuoProtocol.HUB_PORT) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .duoFocusRing(CircleShape),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent)
            ) {
                Icon(Icons.Default.Usb, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(strings.usbDirectConnect, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }

            if (discoveredHosts.isNotEmpty()) {
                discoveredHosts.forEach { host ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                            .duoInteractive(RoundedCornerShape(14.dp)) { onConnect(host.ip, host.port) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Icon(Icons.Default.Wifi, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(17.dp))
                            Column {
                                Text(host.name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                                Text(
                                    "${host.ip}:${host.port} · ${host.screenWidth}×${host.screenHeight}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = DuoColors.InkSecondary
                                )
                            }
                        }
                        Text("Pair →", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                }
            } else {
                Text("Searching Wi-Fi for Windows DUO host...", fontSize = 12.sp, color = DuoColors.InkMuted)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = manualIp,
                    onValueChange = onManualIpChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = { Text("IP or https://tunnel-url", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.InkPrimary,
                        unfocusedBorderColor = DuoColors.Hairline
                    )
                )
                Button(
                    onClick = { onConnect(manualIp, DuoProtocol.HUB_PORT) },
                    modifier = Modifier.height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary)
                ) {
                    Text(if (state.connecting) "..." else "Go", fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            // Global Remote Anywhere in the World via Cloud Relay + 9-Digit Device ID
            Text(
                text = "Control your Windows PC from anywhere on Earth over 4G/5G/Wi-Fi using its 9-digit Global ID.",
                fontSize = 11.5.sp,
                color = DuoColors.InkSecondary
            )
            OutlinedTextField(
                value = relayUrl,
                onValueChange = onRelayUrlChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("DUO Cloud Relay URL", fontSize = 11.5.sp) },
                placeholder = { Text("https://duo-relay.onrender.com", fontSize = 12.sp) },
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DuoColors.InkPrimary,
                    unfocusedBorderColor = DuoColors.Hairline
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = remoteDeviceId,
                    onValueChange = onRemoteDeviceIdChange,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("9-Digit PC ID", fontSize = 11.5.sp) },
                    placeholder = { Text("482-915-730", fontSize = 12.sp) },
                    shape = RoundedCornerShape(12.dp)
                )
                Button(
                    onClick = { onConnectGlobalRelay(relayUrl, remoteDeviceId) },
                    modifier = Modifier.height(50.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent)
                ) {
                    Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(if (state.connecting) "..." else "Connect", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (state.errorMsg != null) {
            Text(state.errorMsg, fontSize = 11.5.sp, color = Color(0xFFB73A2B))
        }
    }
}

@Composable
private fun NetMeshStatusCard(
    strings: DuoAndroidStrings,
    state: DuoUiState,
    onToggleNetMesh: (Boolean) -> Unit
) {
    val tel = state.netTelemetry
    val isCloudWan = state.transport == "Global WAN"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
            .duoInteractive(RoundedCornerShape(18.dp), enabled = !isCloudWan) {
                onToggleNetMesh(!state.netMeshActive)
            }
            .padding(14.dp),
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
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (state.netMeshActive) DuoColors.AccentSoft else DuoColors.Subtle),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.Hub,
                    contentDescription = null,
                    tint = if (state.netMeshActive) DuoColors.Accent else DuoColors.InkSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column {
                Text(
                    text = if (isCloudWan) strings.netMeshWanPaused
                    else if (state.netMeshActive) "${strings.netMeshActive} · ${tel?.estimatedMbps ?: 0} Mbps"
                    else strings.netMeshOff,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = tel?.interfaces?.joinToString(" + ") ?: "Sharing 5G / Wi-Fi / Ethernet to Primary",
                    fontSize = 11.sp,
                    color = DuoColors.InkSecondary
                )
            }
        }
        Text(
            text = if (isCloudWan) "WAN" else if (state.netMeshActive) "ON" else "OFF",
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            color = if (state.netMeshActive) DuoColors.Accent else DuoColors.InkMuted
        )
    }
}

@Composable
private fun AccessibilityCard(
    strings: DuoAndroidStrings,
    accessibilityEnabled: Boolean,
    onOpenAccessibilitySettings: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
            .duoInteractive(RoundedCornerShape(18.dp)) { onOpenAccessibilitySettings() }
            .padding(14.dp),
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
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (accessibilityEnabled) DuoColors.AccentSoft else DuoColors.Subtle),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AccessibilityNew,
                    contentDescription = null,
                    tint = if (accessibilityEnabled) DuoColors.Accent else DuoColors.InkSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column {
                Text(
                    text = if (accessibilityEnabled) strings.remoteTouchEnabled else strings.enableRemoteTouch,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = if (accessibilityEnabled) "Windows PC can control this Android screen."
                    else "Allow DUO Accessibility so PC can click & type on Android.",
                    fontSize = 11.sp,
                    color = DuoColors.InkSecondary
                )
            }
        }
        Text(
            text = if (accessibilityEnabled) "Active" else "Setup →",
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (accessibilityEnabled) DuoColors.Accent else DuoColors.InkPrimary
        )
    }
}
