package com.duo.remote.bonding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.duo.remote.ui.DuoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Compact Adaptive Bonding (gVisor + Dual-NIC Self-Test + Thermal Guard + Data Cap + Emergency Off)
 * card integrated directly inside DUO Android's ConnectScreen.
 * Strictly OFF by default (`DUO_ADAPTIVE_BONDING_ENABLED = false`).
 */
@Composable
fun AdaptiveBondingCard(
    onRequestModeSwitch: ((Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val capStore = remember { CellularDataCapStore(context) }
    val thermalGuard = remember { ThermalGuard(context) }
    val dualNic = remember { DualInterfaceManager(context) }

    var expanded by remember { mutableStateOf(false) }
    var bondingEnabled by remember { mutableStateOf(AdaptiveBondingBridge.isEnabled()) }
    var capMb by remember { mutableStateOf(capStore.capMb) }
    var thermalText by remember { mutableStateOf("") }
    var selfTestSummary by remember { mutableStateOf<String?>(null) }
    var runningTest by remember { mutableStateOf(false) }
    var statusNote by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(expanded) {
        if (expanded) {
            val snap = thermalGuard.sample()
            thermalText = "${String.format("%.1f", snap.batteryTempC)}°C · Cap ${(snap.capPct * 100).toInt()}%"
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
                    text = if (bondingEnabled) "Đang bật · Cap 90% · Chạm để xem Telemetry" else "Đang tắt (Flag OFF) · Chạm để kiểm tra Self-Test & Data Cap",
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
                                onRequestModeSwitch?.invoke(false)
                                bondingEnabled = false
                                statusNote = "Đã tắt — trở về Direct Mode"
                            } else {
                                BondingWorkerUiDialogs.showCellularCostWarningIfNeeded(
                                    context = context,
                                    capStore = capStore,
                                    onAccepted = {
                                        onRequestModeSwitch?.invoke(true)
                                        bondingEnabled = true
                                        statusNote = "Đã xác nhận cảnh báo cước 4G/5G"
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
                        color = if (bondingEnabled) Color.White else DuoColors.InkPrimary
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFD92D20))
                        .clickable {
                            BondingModeSwitcher.emergencyOff(context)
                            onRequestModeSwitch?.invoke(false)
                            bondingEnabled = false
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
                Text(text = it, fontSize = 10.sp, color = DuoColors.Accent)
            }
        }
    }
}
