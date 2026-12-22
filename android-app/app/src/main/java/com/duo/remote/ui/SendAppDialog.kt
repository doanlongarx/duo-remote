package com.duo.remote.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.AppPackageFormat
import com.duo.remote.core.AppPackageManager
import com.duo.remote.core.InstalledAppItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun formatAppSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    if (bytes < 1024L * 1024L) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SendAppDialog(
    targetCountLabel: String,
    onDismiss: () -> Unit,
    onExtractAndSend: (apps: List<InstalledAppItem>, format: AppPackageFormat, onStatus: (String) -> Unit, onDone: () -> Unit) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var includeSystem by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var apps by remember { mutableStateOf<List<InstalledAppItem>>(emptyList()) }
    var search by remember { mutableStateOf("") }
    var selectedPkgs by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedFormat by remember { mutableStateOf(AppPackageFormat.AUTO) }
    var sending by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var showFormatGuide by remember { mutableStateOf(false) }

    LaunchedEffect(includeSystem) {
        loading = true
        apps = withContext(Dispatchers.IO) {
            AppPackageManager.listInstalledApps(ctx, includeSystem = includeSystem)
        }
        loading = false
    }

    val filtered = remember(apps, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) apps
        else apps.filter { it.appName.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
    }

    Dialog(
        onDismissRequest = { if (!sending) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Android, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(20.dp))
                    Column {
                        Text("GỬI ỨNG DỤNG (APP)", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        Text(
                            "Tự trích xuất APK / APKS / XAPK / APKM · Đích: $targetCountLabel",
                            fontSize = 10.5.sp,
                            color = DuoColors.InkSecondary
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape, enabled = !sending) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(16.dp))
                }
            }

            // Format selector + info guide toggle
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Định dạng trích xuất:", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                    Text(
                        if (showFormatGuide) "Ẩn giải thích" else "Xem 5 định dạng (?)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.Accent,
                        modifier = Modifier
                            .clip(CircleShape)
                            .duoInteractive(CircleShape) { showFormatGuide = !showFormatGuide }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        AppPackageFormat.AUTO,
                        AppPackageFormat.APK,
                        AppPackageFormat.APKS,
                        AppPackageFormat.XAPK,
                        AppPackageFormat.APKM
                    ).forEach { fmt ->
                        val active = selectedFormat == fmt
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) DuoColors.Accent else DuoColors.Surface)
                                .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape, enabled = !sending) { selectedFormat = fmt }
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                fmt.label,
                                fontSize = 10.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                color = if (active) DuoColors.OnAccent else DuoColors.InkSecondary
                            )
                        }
                    }
                }
                if (showFormatGuide) {
                    Text(
                        "• APK: Gói đơn lẻ cài trực tiếp.\n" +
                            "• APKS / APKM: Gói chia nhỏ (base + split CPU/DPI/ngôn ngữ) — DUO cài đồng bộ qua PackageInstaller.\n" +
                            "• XAPK: Gồm APK/Split + dữ liệu OBB cho game nặng.\n" +
                            "• AAB: Gói nhà phát triển nộp Play Store (chưa ký, không cài trực tiếp — DUO sẽ kiểm tra & hướng dẫn).",
                        fontSize = 10.sp,
                        lineHeight = 14.sp,
                        color = DuoColors.InkSecondary
                    )
                }
            }

            // Search bar + system app toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Search, contentDescription = null, tint = DuoColors.InkMuted, modifier = Modifier.size(15.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (search.isEmpty()) {
                            Text("Tìm ứng dụng (${apps.size})...", fontSize = 11.5.sp, color = DuoColors.InkMuted)
                        }
                        BasicTextField(
                            value = search,
                            onValueChange = { search = it },
                            singleLine = true,
                            textStyle = TextStyle(color = DuoColors.InkPrimary, fontSize = 11.5.sp),
                            cursorBrush = SolidColor(DuoColors.Accent),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (includeSystem) DuoColors.InkPrimary else DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape, enabled = !sending) { includeSystem = !includeSystem }
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        if (includeSystem) "Cả hệ thống" else "App người dùng",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (includeSystem) DuoColors.Surface else DuoColors.InkSecondary
                    )
                }
            }

            // App list
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (loading) {
                    Box(modifier = Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = DuoColors.Accent, modifier = Modifier.size(28.dp))
                    }
                } else if (filtered.isEmpty()) {
                    Box(modifier = Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                        Text("Không tìm thấy ứng dụng phù hợp.", fontSize = 12.sp, color = DuoColors.InkMuted)
                    }
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.packageName }) { app ->
                            val checked = app.packageName in selectedPkgs
                            val effectiveFmt = if (selectedFormat == AppPackageFormat.AUTO) app.recommendedFormat else selectedFormat
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (checked) (if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF4EE)) else DuoColors.Canvas)
                                    .border(
                                        1.dp,
                                        if (checked) DuoColors.Accent else DuoColors.Hairline,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .duoInteractive(RoundedCornerShape(12.dp), enabled = !sending) {
                                        selectedPkgs = if (checked) selectedPkgs - app.packageName else selectedPkgs + app.packageName
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(if (checked) DuoColors.Accent else DuoColors.Surface)
                                            .border(1.dp, if (checked) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(5.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (checked) Icon(Icons.Rounded.Check, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(12.dp))
                                    }
                                    var appIcon by remember(app.packageName) { mutableStateOf<ImageBitmap?>(null) }
                                    LaunchedEffect(app.packageName) {
                                        appIcon = withContext(Dispatchers.IO) {
                                            AppPackageManager.getAppIconBitmap(ctx, app.packageName, 72)?.asImageBitmap()
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(7.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        val bmp = appIcon
                                        if (bmp != null) {
                                            Image(
                                                bitmap = bmp,
                                                contentDescription = app.appName,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp))
                                            )
                                        } else {
                                            Icon(
                                                Icons.Rounded.Android,
                                                contentDescription = null,
                                                tint = DuoColors.Accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            app.appName,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = DuoColors.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            buildString {
                                                append("v${app.versionName} · ${formatAppSize(app.totalSizeBytes)}")
                                                if (app.splitApkPaths.isNotEmpty()) append(" · ${app.splitApkPaths.size + 1} APK")
                                                if (app.obbPaths.isNotEmpty()) append(" · ${app.obbPaths.size} OBB")
                                            },
                                            fontSize = 10.sp,
                                            color = DuoColors.InkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Spacer(Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(
                                            when (effectiveFmt) {
                                                AppPackageFormat.XAPK -> DuoColors.Accent.copy(alpha = 0.18f)
                                                AppPackageFormat.APKS, AppPackageFormat.APKM -> Color(0xFF1F2937).copy(alpha = 0.12f)
                                                else -> DuoColors.Surface
                                            }
                                        )
                                        .border(1.dp, DuoColors.Hairline, CircleShape)
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        effectiveFmt.label,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (effectiveFmt == AppPackageFormat.XAPK) DuoColors.Accent else DuoColors.InkPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (statusText.isNotBlank()) {
                Text(statusText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.Accent)
            }

            // Footer actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Đã chọn ${selectedPkgs.size} ứng dụng",
                    fontSize = 11.sp,
                    color = DuoColors.InkSecondary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape, enabled = !sending) { onDismiss() }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text("Đóng", fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selectedPkgs.isNotEmpty() && !sending) DuoColors.Accent else DuoColors.Hairline)
                            .duoInteractive(CircleShape, enabled = selectedPkgs.isNotEmpty() && !sending) {
                                val chosen = apps.filter { it.packageName in selectedPkgs }
                                if (chosen.isNotEmpty()) {
                                    sending = true
                                    statusText = "Đang trích xuất ${chosen.size} ứng dụng..."
                                    scope.launch {
                                        onExtractAndSend(
                                            chosen,
                                            selectedFormat,
                                            { msg -> statusText = msg },
                                            {
                                                sending = false
                                                onDismiss()
                                            }
                                        )
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            if (sending) "Đang trích xuất..." else "Trích xuất & Gửi (${selectedPkgs.size})",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selectedPkgs.isNotEmpty() && !sending) DuoColors.OnAccent else DuoColors.InkMuted
                        )
                    }
                }
            }
        }
    }
}
