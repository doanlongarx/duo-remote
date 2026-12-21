package com.duo.remote.bonding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoLogger
import com.duo.remote.ui.DuoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Compact Adaptive Bonding (gVisor + 1-Tap Pairing + Dual-NIC Self-Test + Thermal Guard + Data Cap + Emergency Off)
 * card integrated directly inside DUO Android's ConnectScreen.
 * Compile-time default remains OFF (`DUO_ADAPTIVE_BONDING_ENABLED = false`).
 */
@Composable
fun AdaptiveBondingCard(
    suggestedHostIp: String = "",
    suggestedHostName: String = "Host",
    suggestedHostPort: Int = 19840,
    localPeerId: String = "",
    onRequestModeSwitch: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val capStore = remember { CellularDataCapStore(context) }
    val thermalGuard = remember { ThermalGuard(context) }
    val pairingStore = remember { BondingPairingStore(context) }
    val dualNic = remember { DualInterfaceManager(context) }

    var expanded by remember { mutableStateOf(false) }
    var bondingEnabled by remember { mutableStateOf(AdaptiveBondingBridge.isEnabled()) }
    var capMb by remember { mutableStateOf(capStore.capMb) }
    var thermalText by remember { mutableStateOf("") }
    var selfTestSummary by remember { mutableStateOf<String?>(null) }
    var runningTest by remember { mutableStateOf(false) }
    var pairingBusy by remember { mutableStateOf(false) }
    var statusNote by remember { mutableStateOf<String?>(null) }
    var targetHostIp by remember(suggestedHostIp) { mutableStateOf(suggestedHostIp.ifBlank { "" }) }

    // Phase 2: True Bonding via VPS (DUO_TRUE_BONDING_VPS_ENABLED = false by default)
    var vpsPhase2Enabled by remember { mutableStateOf(AdaptiveBondingBridge.isVPSTrueBondingEnabled()) }
    var vpsEndpoint by remember { mutableStateOf("") }
    var vpsForwarderLanAddr by remember { mutableStateOf<String?>(null) }
    var vpsForwarderNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(expanded) {
        if (expanded) {
            val snap = thermalGuard.sample()
            thermalText = "${String.format("%.1f", snap.batteryTempC)}°C · Cap ${(snap.capPct * 100).toInt()}%"
        }
    }

    fun startPairAndConnect(hostIp: String) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isBlank()) {
            statusNote = "Chưa có IP Host (hãy chọn hoặc nhập IP PC)"
            return
        }
        pairingBusy = true
        statusNote = "Đang gửi yêu cầu ghép mạng 1 chạm tới $cleanIp:$suggestedHostPort..."
        scope.launch {
            try {
                val workerId = localPeerId.ifBlank { "and-${Build.MODEL.lowercase().replace(" ", "-")}" }
                val wifiNet = dualNic.getWifiNetwork()
                val pairRes = pairingStore.requestOneTapPairing(
                    hostIp = cleanIp,
                    hubPort = suggestedHostPort,
                    workerPeerId = workerId,
                    hostNameHint = suggestedHostName,
                    wifiNetwork = wifiNet
                )
                if (!pairRes.ok || pairRes.record == null) {
                    statusNote = "Ghép mạng thất bại: ${pairRes.error ?: "Host từ chối/timeout"}"
                    DuoLogger.log("warn", "network", "Bonding pair failed", statusNote ?: "")
                    return@launch
                }
                val rec = pairRes.record
                statusNote = "Đã ghép đôi! Đang chạy Self-Test & mở kênh :${rec.bondingPort}..."

                val connectJson = withContext(Dispatchers.IO) {
                    val selfTest = dualNic.runDualInterfaceSelfTest(5000L)
                    capStore.lastSelfTestJson = selfTest.toJson().toString()
                    selfTestSummary = selfTest.reason
                    if (!selfTest.ok) {
                        return@withContext JSONObject()
                            .put("ok", false)
                            .put("error", selfTest.reason)
                            .toString()
                    }
                    AdaptiveBondingBridge.setSocketBinder(dualNic)
                    val thermal = thermalGuard.sample()
                    val opts = JSONObject().apply {
                        put("hostAddr", "${rec.hostIp}:${rec.bondingPort}")
                        put("workerId", workerId)
                        put("deviceName", Build.MODEL ?: "Android")
                        put("deviceModel", Build.MODEL ?: "")
                        put("osName", "android")
                        put("secretHex", rec.secretHex)
                        put("wanTransport", "cellular")
                        put("selfTestOk", selfTest.ok)
                        put("selfTestReason", selfTest.reason)
                        put("thermalCapPct", thermal.capPct)
                        put("dataCapReached", capStore.isCapReached())
                    }
                    AdaptiveBondingBridge.startWorkerTunnelWithOptionsJson(opts.toString(), runtimeEnabled = true)
                }

                val parsed = runCatching { JSONObject(connectJson) }.getOrNull()
                if (parsed?.optBoolean("ok", false) == true) {
                    bondingEnabled = true
                    statusNote = "ĐÃ KẾT NỐI Worker -> ${rec.hostIp}:${rec.bondingPort} (Wi-Fi tunnel + 4G/5G WAN)"
                    DuoLogger.log("info", "network", "Bonding Worker connected", statusNote ?: "")
                } else {
                    statusNote = "Lỗi mở tunnel :${rec.bondingPort}: ${parsed?.optString("error") ?: connectJson}"
                    DuoLogger.log("warn", "network", "Bonding Worker tunnel failed", statusNote ?: "")
                }
            } finally {
                pairingBusy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).clickable { expanded = !expanded }) {
                Text(
                    text = "Adaptive Bonding (gVisor · ${Build.MODEL})",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = if (bondingEnabled) "Đang kết nối Worker · Chạm để xem Telemetry" else "Đang tắt (Flag OFF) · Chạm để ghép mạng / Self-Test",
                    fontSize = 10.sp,
                    color = DuoColors.InkMuted
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (bondingEnabled) DuoColors.Accent else DuoColors.Hairline)
                        .clickable {
                            if (bondingEnabled) {
                                BondingModeSwitcher.emergencyOff(context)
                                AdaptiveBondingBridge.setSocketBinder(null)
                                dualNic.releaseDualNetworks()
                                onRequestModeSwitch?.invoke(false)
                                bondingEnabled = false
                                statusNote = "Đã tắt — trở về Direct Mode"
                            } else {
                                expanded = true
                                BondingWorkerUiDialogs.showCellularCostWarningIfNeeded(
                                    context = context,
                                    capStore = capStore,
                                    onAccepted = {
                                        onRequestModeSwitch?.invoke(true)
                                        if (targetHostIp.isNotBlank()) {
                                            startPairAndConnect(targetHostIp)
                                        } else {
                                            statusNote = "Đã xác nhận cước 4G/5G — nhập IP Host rồi bấm Ghép mạng"
                                        }
                                    }
                                )
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = if (bondingEnabled) "ON" else "OFF",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (bondingEnabled) DuoColors.OnAccent else DuoColors.InkPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFD92D20))
                        .clickable {
                            AdaptiveBondingBridge.stopWorkerVPSForwarder()
                            AdaptiveBondingBridge.stopVPSTrueBonding()
                            BondingModeSwitcher.emergencyOff(context)
                            AdaptiveBondingBridge.setSocketBinder(null)
                            dualNic.releaseDualNetworks()
                            onRequestModeSwitch?.invoke(false)
                            bondingEnabled = false
                            vpsPhase2Enabled = false
                            vpsForwarderLanAddr = null
                            statusNote = "EMERGENCY OFF: Direct Mode"
                        }
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "OFF!",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }

        if (expanded) {
            OutlinedTextField(
                value = targetHostIp,
                onValueChange = { targetHostIp = it },
                singleLine = true,
                label = { Text("IP Host (Windows PC)", fontSize = 11.sp) },
                modifier = Modifier.fillMaxWidth()
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(DuoColors.Accent)
                    .clickable(enabled = !pairingBusy) {
                        BondingWorkerUiDialogs.showCellularCostWarningIfNeeded(
                            context = context,
                            capStore = capStore,
                            onAccepted = { startPairAndConnect(targetHostIp) }
                        )
                    }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (pairingBusy) "Đang ghép mạng & kết nối..." else "Ghép mạng Host (1 chạm)",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.OnAccent
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(DuoColors.AccentSoft)
                        .clickable(enabled = !runningTest) {
                            runningTest = true
                            selfTestSummary = "Đang chạy Self-Test Wi-Fi + 4G/5G..."
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    dualNic.runDualInterfaceSelfTest()
                                }
                                capStore.lastSelfTestJson = res.toJson().toString()
                                selfTestSummary = res.reason
                                runningTest = false
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (runningTest) "Đang test..." else "Self-Test Wi-Fi+4G",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.Accent
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(10.dp))
                        .clickable {
                            BondingWorkerUiDialogs.showCellularDataCapDialog(context, capStore) { chosen ->
                                capMb = chosen
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Data Cap: ${if (capMb > 0) "${capMb}MB" else "∞"}",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary
                    )
                }
            }

            if (thermalText.isNotBlank()) {
                Text(
                    text = "Thermal Guard: $thermalText · Battery Whitelist: ${if (BondingWorkerService.isIgnoringBatteryOptimizations(context)) "OK" else "Cần cấp"}",
                    fontSize = 10.sp,
                    color = DuoColors.InkMuted
                )
            }
            selfTestSummary?.let {
                Text(text = it, fontSize = 10.5.sp, color = DuoColors.InkPrimary)
            }
            statusNote?.let {
                Text(text = it, fontSize = 10.5.sp, color = DuoColors.Accent, fontWeight = FontWeight.SemiBold)
            }

            // Phase 2: True Bonding VPS — Worker Zero-Trust Raw UDP Forwarder (OFF by default)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "True Bonding VPS (Giai đoạn 2)",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary
                        )
                        Text(
                            text = if (vpsPhase2Enabled && vpsForwarderLanAddr != null)
                                "Zero-Trust UDP Forwarder: $vpsForwarderLanAddr → $vpsEndpoint"
                            else
                                "Worker Zero-Trust Raw UDP Forwarder (Flag OFF mặc định)",
                            fontSize = 9.5.sp,
                            color = DuoColors.InkMuted
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (vpsPhase2Enabled) DuoColors.Accent else DuoColors.Hairline)
                            .clickable {
                                if (vpsPhase2Enabled) {
                                    AdaptiveBondingBridge.stopWorkerVPSForwarder()
                                    vpsPhase2Enabled = false
                                    vpsForwarderLanAddr = null
                                    vpsForwarderNote = "Đã tắt Zero-Trust UDP Forwarder."
                                } else {
                                    val cleanVps = vpsEndpoint.trim()
                                    if (cleanVps.isBlank()) {
                                        vpsForwarderNote = "Nhập VPS IP:Port (vd 1.2.3.4:19850) trước khi bật."
                                    } else {
                                        scope.launch {
                                            val raw = withContext(Dispatchers.IO) {
                                                AdaptiveBondingBridge.setSocketBinder(dualNic)
                                                val opts = JSONObject().apply {
                                                    put("vpsAddr", cleanVps)
                                                    put("allowedHostIp", targetHostIp.trim())
                                                    put("lanListenAddr", "0.0.0.0:0")
                                                }
                                                AdaptiveBondingBridge.startWorkerVPSForwarderJson(
                                                    opts.toString(),
                                                    runtimeEnabled = true
                                                )
                                            }
                                            val parsed = runCatching { JSONObject(raw) }.getOrNull()
                                            if (parsed?.optBoolean("ok", false) == true) {
                                                val lanAddr = parsed.optJSONObject("data")?.optString("lanAddr")
                                                vpsPhase2Enabled = true
                                                vpsForwarderLanAddr = lanAddr
                                                vpsForwarderNote = "Đang chuyển tiếp UDP mã hóa (Zero-Trust, không giải mã) qua 4G/5G tới $cleanVps."
                                            } else {
                                                vpsPhase2Enabled = false
                                                vpsForwarderNote = "Lỗi bật Forwarder: ${parsed?.optString("error") ?: raw}"
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (vpsPhase2Enabled) "VPS ON" else "VPS OFF",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (vpsPhase2Enabled) DuoColors.OnAccent else DuoColors.InkPrimary
                        )
                    }
                }

                OutlinedTextField(
                    value = vpsEndpoint,
                    onValueChange = { vpsEndpoint = it },
                    singleLine = true,
                    label = { Text("VPS IP:Port (vd 1.2.3.4:19850)", fontSize = 10.5.sp) },
                    modifier = Modifier.fillMaxWidth()
                )

                vpsForwarderNote?.let {
                    Text(text = it, fontSize = 10.sp, color = DuoColors.Accent)
                }
            }
        }
    }
}
