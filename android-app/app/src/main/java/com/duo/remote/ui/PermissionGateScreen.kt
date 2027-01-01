package com.duo.remote.ui

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.duo.remote.control.DuoAccessibilityService
import kotlinx.coroutines.delay

data class PermissionSnapshot(
    val runtimeGranted: Boolean,
    val accessibilityGranted: Boolean,
    val overlayGranted: Boolean,
    val batteryGranted: Boolean,
    val writeSettingsGranted: Boolean,
    val accessibilityStuckDead: Boolean = false
) {
    val allMandatoryGranted: Boolean
        get() = runtimeGranted && accessibilityGranted && overlayGranted && batteryGranted
}

fun inspectMandatoryPermissions(context: Context): PermissionSnapshot {
    val requiredRuntime = mutableListOf(
        Manifest.permission.RECORD_AUDIO,
        Manifest.permission.ACCESS_FINE_LOCATION
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        requiredRuntime.add(Manifest.permission.POST_NOTIFICATIONS)
        requiredRuntime.add(Manifest.permission.READ_MEDIA_AUDIO)
        requiredRuntime.add(Manifest.permission.NEARBY_WIFI_DEVICES)
    } else {
        requiredRuntime.add(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val runtimeOk = requiredRuntime.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    val enabledServices = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    }.getOrDefault("")
    val a11yManager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    val boundByOs = runCatching {
        a11yManager
            ?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            ?.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName } == true
    }.getOrDefault(false)
    val enabledInSettings = DuoAccessibilityService.isComponentListedInEnabledServices(
        enabledServices,
        context.packageName
    ) || enabledServices.contains(context.packageName)
    val prefs = context.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
    if (DuoAccessibilityService.instance != null || boundByOs || enabledInSettings) {
        prefs.edit().putBoolean("a11y_granted_once", true).apply()
    }
    val a11yEverGranted = prefs.getBoolean("a11y_granted_once", false)
    if (a11yEverGranted && !enabledInSettings && DuoAccessibilityService.instance == null &&
        DuoAccessibilityService.hasWriteSecureSettings(context)
    ) {
        DuoAccessibilityService.restoreAfterUpgradeIfNeeded(context, fromUpgradeOrBoot = false)
    }
    // On Huawei HarmonyOS / P60 Pro (MNA-AL00), the OS often delays or unbinds AccessibilityService on cold launch
    // even while the user ALREADY granted it in Settings — treat settings-enabled OR previously granted as authorized
    // so DUO never blocks startup with a repeating Accessibility prompt!
    val a11yOk = DuoAccessibilityService.instance != null || boundByOs || enabledInSettings || a11yEverGranted
    val a11yStuck = !(DuoAccessibilityService.instance != null || boundByOs) && enabledInSettings

    val overlayOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        Settings.canDrawOverlays(context)
    } else true

    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val batteryOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    } else true

    val writeOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        Settings.System.canWrite(context)
    } else true

    return PermissionSnapshot(
        runtimeGranted = runtimeOk,
        accessibilityGranted = a11yOk,
        overlayGranted = overlayOk,
        batteryGranted = batteryOk,
        writeSettingsGranted = writeOk,
        accessibilityStuckDead = a11yStuck
    )
}

@Composable
fun PermissionGateScreen(
    onRequestRuntimePermissions: () -> Unit,
    onCompleted: () -> Unit
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(DuoColors.Canvas)
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DuoLogoMark()
            Text("DUO · THIẾT LẬP QUYỀN LẦN ĐẦU", fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp, color = DuoColors.Accent)
        }

        Text(
            text = "Cấp đầy đủ quyền trước khi sử dụng",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = DuoColors.InkPrimary
        )
        Text(
            text = "Cấp xong các quyền bắt buộc bên dưới để chuột KVM chạy mượt trên mọi app, điều khiển cảm ứng từ xa, truyền file & stream nhạc chạy nền không bị tắt.",
            fontSize = 13.sp,
            color = DuoColors.InkSecondary
        )

        val snap = PermissionsPanelContent(
            onRequestRuntimePermissions = onRequestRuntimePermissions,
            autoCompleteOnAllGranted = true,
            onCompleted = onCompleted
        )

        Spacer(Modifier.height(4.dp))

        Button(
            onClick = {
                val cur = inspectMandatoryPermissions(context)
                if (cur.allMandatoryGranted) onCompleted()
            },
            enabled = snap.allMandatoryGranted,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .duoFocusRing(CircleShape),
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = if (snap.allMandatoryGranted) DuoColors.Accent else DuoColors.InkSecondary,
                contentColor = Color.White
            )
        ) {
            Text(
                text = if (snap.allMandatoryGranted) "✓ Hoàn tất & Bắt đầu dùng DUO" else "Vui lòng cấp đủ 4 quyền bắt buộc ở trên",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun PermissionsPanelContent(
    onRequestRuntimePermissions: () -> Unit,
    autoCompleteOnAllGranted: Boolean = false,
    onCompleted: () -> Unit = {}
): PermissionSnapshot {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var snap by remember { mutableStateOf(inspectMandatoryPermissions(context)) }

    LaunchedEffect(autoCompleteOnAllGranted) {
        while (true) {
            val next = inspectMandatoryPermissions(context)
            snap = next
            if (autoCompleteOnAllGranted && next.allMandatoryGranted) {
                onCompleted()
                break
            }
            delay(650L)
        }
    }

    DisposableEffect(lifecycleOwner, autoCompleteOnAllGranted) {
        val obs = LifecycleEventObserver { _, ev ->
            if (ev == Lifecycle.Event.ON_RESUME) {
                val next = inspectMandatoryPermissions(context)
                snap = next
                if (autoCompleteOnAllGranted && next.allMandatoryGranted) onCompleted()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Explicit DUO Palette Legend: Orange = Granted, Gray/Black = Not Granted
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(DuoColors.Accent))
                Text("Màu cam: Đã cấp quyền", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(DuoColors.InkPrimary))
                Text("Ghi / Đen: Chưa cấp", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
            }
        }

        PermissionRowCard(
            icon = Icons.Rounded.Security,
            title = "1. Quyền hệ thống (Micro, Thông báo, Tệp & Wi-Fi)",
            subtitle = "Cho phép gửi nhận tệp, phát nhạc Hi-Res & tìm thiết bị LAN/P2P.",
            granted = snap.runtimeGranted,
            mandatory = true,
            onClick = onRequestRuntimePermissions
        )

        PermissionRowCard(
            icon = Icons.Rounded.AccessibilityNew,
            title = "2. Điều khiển cảm ứng & KVM (Trợ năng / Accessibility)",
            subtitle = if (snap.accessibilityStuckDead) {
                "Dịch vụ đang bị hệ thống treo (CR DEAD) — Nhấn để TẮT rồi BẬT lại 'DUO Remote Touch Control' (hoặc khởi động lại máy)."
            } else {
                "Bật dịch vụ 'DUO Remote Touch Control' để di chuột +, vuốt, gõ phím & bấm nút hệ thống."
            },
            granted = snap.accessibilityGranted,
            mandatory = true,
            onClick = {
                runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            }
        )

        PermissionRowCard(
            icon = Icons.Rounded.Layers,
            title = "3. Hiển thị trên ứng dụng khác (Overlay)",
            subtitle = "Hiển thị con trỏ chuột KVM khi chạy nền trên tất cả các app.",
            granted = snap.overlayGranted,
            mandatory = true,
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )

        PermissionRowCard(
            icon = Icons.Rounded.BatteryChargingFull,
            title = "4. Chạy nền không giới hạn pin",
            subtitle = "Ngăn hệ điều hành tự đóng kết nối KVM, Nhạc & Tệp khi chạy ẩn.",
            granted = snap.batteryGranted,
            mandatory = true,
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )

        PermissionRowCard(
            icon = Icons.Rounded.ScreenRotation,
            title = "5. Xoay màn hình hệ thống (Tùy chọn)",
            subtitle = "Cho phép máy điều khiển xoay ngang/dọc màn hình máy này từ xa.",
            granted = snap.writeSettingsGranted,
            mandatory = false,
            onClick = {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:${context.packageName}")
                        )
                    )
                }
            }
        )
    }

    return snap
}

@Composable
private fun PermissionRowCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    granted: Boolean,
    mandatory: Boolean,
    onClick: () -> Unit
) {
    val ungrantedDark = Color(0xFF2B2926)
    val ungrantedGray = Color(0xFF8C877E)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (granted) DuoColors.Surface else Color(0xFFF3F0EB))
            .border(
                if (granted) 1.5.dp else 1.dp,
                if (granted) DuoColors.Accent else Color(0xFFC9C4BC),
                RoundedCornerShape(18.dp)
            )
            .duoInteractive(RoundedCornerShape(18.dp)) { onClick() }
            .padding(horizontal = 14.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .background(if (granted) DuoColors.AccentSoft else Color(0xFFE3DFD7)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (granted) Icons.Rounded.Check else icon,
                contentDescription = null,
                tint = if (granted) DuoColors.Accent else ungrantedDark,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (granted) DuoColors.InkPrimary else ungrantedDark
            )
            Text(
                subtitle,
                fontSize = 11.5.sp,
                color = if (granted) DuoColors.InkSecondary else ungrantedGray
            )
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (granted) DuoColors.Accent else if (mandatory) DuoColors.InkPrimary else Color(0xFF6B6760))
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) {
            Text(
                text = if (granted) "Đã cấp" else "Chưa cấp",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
        }
    }
}
