package com.duo.remote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.BluetoothScanTarget
import com.duo.remote.core.BluetoothShareHelper
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DuoClient
import com.duo.remote.core.InstallerSendState

@Composable
fun SendInstallerDialog(
    client: DuoClient,
    discoveredHosts: List<DiscoveredHost>,
    btTargets: List<BluetoothScanTarget>,
    sendState: InstallerSendState,
    onRequestBtPermission: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var qrOsHint by remember { mutableStateOf("auto") }
    var copied by remember { mutableStateOf(false) }

    val wifiDirect by client.wifiDirect.state.collectAsState()
    val wifiDirectQrUrl = remember(wifiDirect.groupActive, wifiDirect.ssid, wifiDirect.passphrase) {
        if (wifiDirect.groupActive && wifiDirect.ssid.isNotBlank() && wifiDirect.passphrase.isNotBlank()) {
            "WIFI:T:WPA;S:${wifiDirect.ssid};P:${wifiDirect.passphrase};;"
        } else {
            ""
        }
    }
    val wifiDirectQrBmp = remember(wifiDirectQrUrl) {
        if (wifiDirectQrUrl.isNotBlank()) BluetoothShareHelper.generateQrBitmap(wifiDirectQrUrl, 300) else null
    }
    val p2pWebQrUrl = remember(wifiDirect.groupActive, wifiDirect.groupOwnerIp, qrOsHint) {
        val hint = if (qrOsHint == "android" || qrOsHint == "windows") "?os=$qrOsHint" else ""
        "http://${wifiDirect.groupOwnerIp.ifBlank { "192.168.49.1" }}:19843/dl$hint"
    }
    val p2pWebQrBmp = remember(p2pWebQrUrl, wifiDirect.groupActive) {
        if (wifiDirect.groupActive) BluetoothShareHelper.generateQrBitmap(p2pWebQrUrl, 300) else null
    }

    val qrUrl = remember(qrOsHint) { client.getInstallerDownloadUrl(qrOsHint) }
    val qrBitmap = remember(qrUrl) { BluetoothShareHelper.generateQrBitmap(qrUrl, 380) }

    LaunchedEffect(Unit) {
        if (BluetoothShareHelper.hasBluetoothPermissions(context)) {
            client.scanBluetoothTargets()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 680.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                .padding(18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CHIA SẺ BỘ CÀI DUO",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "Gửi ứng dụng DUO qua Quick Share · Bluetooth · LAN/QR",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = "Android→Android: Quick Share · Chéo HĐH: Bluetooth mồi (install.html < 1KB) + LAN HTTP (User-Agent tự chọn .apk/.exe) hoặc Quét QR.",
                        fontSize = 11.sp,
                        color = DuoColors.InkSecondary
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(16.dp))
                }
            }

            // Live Method Banner + Progress Bar
            if (sendState.message.isNotBlank() || sendState.active) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (DuoColors.isDark) Color(0xFF2B1F19) else Color(0xFFFFF4EE))
                        .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = sendState.message.ifBlank { "Đang gửi ${sendState.fileName} (${sendState.method})..." },
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (sendState.percent > 0) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "${sendState.percent}%",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.Accent
                            )
                        }
                    }
                    if (sendState.active || sendState.completed) {
                        LinearProgressIndicator(
                            progress = { (sendState.percent / 100f).coerceIn(0.05f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                            color = DuoColors.Accent,
                            trackColor = Color(0xFFE5DFD5)
                        )
                    }
                }
            }

            // Quick Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(DuoColors.InkPrimary)
                        .duoInteractive(CircleShape) {
                            client.sendInstallerSmart(
                                targetOs = "android",
                                method = "quickshare",
                                targetName = "Android lân cận"
                            )
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, tint = DuoColors.OnInkPrimary, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Quick Share (And→And)", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.OnInkPrimary, maxLines = 1)
                }

                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) {
                            if (!BluetoothShareHelper.hasBluetoothPermissions(context)) {
                                onRequestBtPermission()
                            } else {
                                client.scanBluetoothTargets()
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                    Text("Quét BT", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                }
            }

            // Discovered LAN Targets
            val onlineLan = discoveredHosts.filter { it.online }
            if (onlineLan.isNotEmpty()) {
                Text("THIẾT BỊ LAN (${onlineLan.size})", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkSecondary)
                onlineLan.forEach { host ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (host.os == "windows") Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                contentDescription = null,
                                tint = if (host.os == "windows") DuoColors.InkPrimary else DuoColors.Accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Column {
                                Text(host.name, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${host.os} · ${host.ip}", fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.InkPrimary)
                                .duoInteractive(CircleShape) {
                                    client.sendInstallerSmart(
                                        targetOs = host.os,
                                        method = "duo_lan",
                                        targetIp = host.ip,
                                        targetPort = host.port,
                                        targetName = host.name
                                    )
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Wifi, contentDescription = null, tint = DuoColors.OnInkPrimary, modifier = Modifier.size(12.dp))
                            Text("Gửi LAN", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.OnInkPrimary)
                        }
                    }
                }
            }

            // Scanned Bluetooth Targets: Ready (Orange) on top + Unavailable collapsed in Gray waiting list
            val readyBt = btTargets.filter { it.ready }
            val waitingBt = btTargets.filter { !it.ready }
            var showWaitingBt by remember { mutableStateOf(false) }

            Text(
                "BLUETOOTH SẴN SÀNG KẾT NỐI (${readyBt.size})",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = DuoColors.Accent
            )
            if (readyBt.isEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (BluetoothShareHelper.hasBluetoothPermissions(context)) "Chưa thấy Bluetooth đang bật & sẵn sàng ngay — xem danh sách chờ hoặc QR dưới." else "Cần quyền Bluetooth để quét máy xung quanh.",
                        fontSize = 11.5.sp,
                        color = DuoColors.InkSecondary,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape) {
                                client.sendInstallerSmart(
                                    targetOs = "auto",
                                    method = "bluetooth_bait",
                                    targetName = "Bluetooth xung quanh"
                                )
                            }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text("Mồi BT", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            } else {
                readyBt.forEach { bt ->
                    val isWin = bt.deviceType == "windows"
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (DuoColors.isDark) Color(0xFF2B1F19) else Color(0xFFFFF5EF))
                            .border(1.5.dp, DuoColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                if (isWin) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                contentDescription = null,
                                tint = DuoColors.Accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Column {
                                Text(bt.name, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = DuoColors.InkPrimary)
                                Text(
                                    "Sẵn sàng · ${if (isWin) "Windows/Laptop" else if (bt.deviceType == "android") "Phone/Android" else "Bluetooth"} · ${bt.address}",
                                    fontSize = 10.sp,
                                    color = DuoColors.Accent
                                )
                            }
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) {
                                    client.sendInstallerSmart(
                                        targetOs = if (isWin) "windows" else "auto",
                                        method = "bluetooth_bait",
                                        targetName = bt.name,
                                        btAddress = bt.address
                                    )
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(12.dp))
                            Text("Gửi", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                        }
                    }
                }
            }

            if (waitingBt.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (DuoColors.isDark) DuoColors.Canvas else Color(0xFFF2F1EE))
                        .border(1.dp, if (DuoColors.isDark) DuoColors.Hairline else Color(0xFFDFDDD6), RoundedCornerShape(12.dp))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .duoInteractive(RoundedCornerShape(12.dp)) { showWaitingBt = !showWaitingBt }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Danh sách chờ · Không sẵn sàng (${waitingBt.size})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (DuoColors.isDark) DuoColors.InkSecondary else Color(0xFF7A766E)
                        )
                        Text(
                            if (showWaitingBt) "Thu gọn" else "Mở xem",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (DuoColors.isDark) DuoColors.InkSecondary else Color(0xFF8E8A82)
                        )
                    }
                    if (showWaitingBt) {
                        Column(
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            waitingBt.forEach { bt ->
                                val isWin = bt.deviceType == "windows"
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (DuoColors.isDark) DuoColors.Subtle else Color(0xFFECEAE5))
                                        .border(1.dp, if (DuoColors.isDark) DuoColors.Hairline else Color(0xFFDCD9D2), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(
                                            if (isWin) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                            contentDescription = null,
                                            tint = if (DuoColors.isDark) DuoColors.InkSecondary else Color(0xFF7A766E),
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Column {
                                            Text(bt.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (DuoColors.isDark) DuoColors.InkPrimary else Color(0xFF5A5751))
                                            Text(
                                                "Không sẵn sàng · ${if (isWin) "Windows/Laptop" else if (bt.deviceType == "android") "Phone/Android" else "Bluetooth"} · ${bt.address}",
                                                fontSize = 9.5.sp,
                                                color = if (DuoColors.isDark) DuoColors.InkSecondary else Color(0xFF8E8A82)
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(Color(0xFF8E8A82))
                                            .duoInteractive(CircleShape) {
                                                client.sendInstallerSmart(
                                                    targetOs = if (isWin) "windows" else "auto",
                                                    method = "bluetooth_bait",
                                                    targetName = bt.name,
                                                    btAddress = bt.address
                                                )
                                            }
                                            .padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(11.dp))
                                        Text("Gửi", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Instant QR Fallback Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Rounded.QrCode2, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(16.dp))
                    Text("Quét QR tải trực tiếp qua LAN (Nhanh & Ổn định nhất)", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("auto" to "Tự động", "android" to ".APK", "windows" to ".EXE").forEach { (k, label) ->
                        val active = qrOsHint == k
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) DuoColors.InkPrimary else DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { qrOsHint = k }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(label, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = if (active) DuoColors.OnInkPrimary else DuoColors.InkPrimary)
                        }
                    }
                }

                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(8.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap,
                            contentDescription = "QR Tải DUO",
                            modifier = Modifier.size(152.dp)
                        )
                    }
                }

                Text(qrUrl, fontSize = 10.5.sp, color = DuoColors.InkSecondary)

                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) {
                            clipboard.setText(AnnotatedString(qrUrl))
                            copied = true
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                    Text(if (copied) "Đã chép link!" else "Sao chép link LAN", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                }

                // Direct Wi-Fi SoftAP (No Router / No Internet) 2-QR Card on Android
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (wifiDirect.groupActive) DuoColors.Accent else DuoColors.InkPrimary)
                        .duoInteractive(CircleShape) {
                            if (wifiDirect.groupActive) client.wifiDirect.stopGroup()
                            else client.wifiDirect.startDirectGroup()
                        }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null, tint = if (wifiDirect.groupActive) Color.White else DuoColors.OnInkPrimary, modifier = Modifier.size(13.dp))
                    Text(
                        if (wifiDirect.groupActive) "Đang phát Wi-Fi ${wifiDirect.ssid} (Bấm tắt)"
                        else "Phát Wi-Fi Trực Tiếp (Không Router/Internet)",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (wifiDirect.groupActive) Color.White else DuoColors.OnInkPrimary
                    )
                }

                if (wifiDirect.groupActive && wifiDirectQrBmp != null && p2pWebQrBmp != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White)
                            .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("1. Bắt Wi-Fi", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFF0A0A0A))
                            Image(bitmap = wifiDirectQrBmp, contentDescription = "WiFi QR", modifier = Modifier.size(110.dp))
                            Text("${wifiDirect.ssid} / ${wifiDirect.passphrase}", fontSize = 9.5.sp, color = Color(0xFF4A4843))
                        }
                        Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("2. Tải / Kết nối", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                            Image(bitmap = p2pWebQrBmp, contentDescription = "Direct Link QR", modifier = Modifier.size(110.dp))
                            Text(p2pWebQrUrl, fontSize = 9.5.sp, color = DuoColors.Accent)
                        }
                    }
                }
            }
        }
    }
}
