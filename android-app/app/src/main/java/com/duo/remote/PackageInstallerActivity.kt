package com.duo.remote

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.AppInstallQueue
import com.duo.remote.core.AppPackageManager
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.InspectedPackageInfo
import com.duo.remote.core.InstallQueueItem
import com.duo.remote.ui.DuoColors
import com.duo.remote.ui.DuoTheme
import com.duo.remote.ui.duoInteractive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * System-wide Package Installer Activity for DUO.
 * Registered for ACTION_VIEW, ACTION_INSTALL_PACKAGE, ACTION_SEND, ACTION_SEND_MULTIPLE
 * so users can tap or share ANY APK / APKS / XAPK / APKM / AAB file from any folder,
 * file manager, browser, Telegram, Zalo, or SD card and install directly via DUO.
 */
class PackageInstallerActivity : ComponentActivity() {

    private var incomingUrisState = mutableStateOf<List<Uri>>(emptyList())
    private var unknownSourcesAllowedState = mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        incomingUrisState.value = extractUrisFromIntent(intent)
        refreshInstallPermission()

        setContent {
            val uris by incomingUrisState
            val canInstall by unknownSourcesAllowedState
            DuoTheme(themeMode = "dark") {
                PackageInstallerScreen(
                    uris = uris,
                    canInstallUnknownApps = canInstall,
                    onOpenUnknownSourcesSettings = { openUnknownSourcesSettings() },
                    onStartInstall = { inspectedList ->
                        val valid = inspectedList.filter { it.valid }
                        if (valid.isNotEmpty()) {
                            val items = valid.mapIndexed { idx, pkg ->
                                InstallQueueItem(
                                    id = "pkg-act-${System.currentTimeMillis()}-$idx",
                                    fileName = pkg.displayName,
                                    uri = pkg.uri
                                )
                            }
                            AppInstallQueue.enqueueAndStart(this@PackageInstallerActivity, items)
                        }
                    },
                    onCancelQueue = { AppInstallQueue.cancel() },
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val extra = extractUrisFromIntent(intent)
        if (extra.isNotEmpty()) {
            incomingUrisState.value = extra
        }
    }

    override fun onResume() {
        super.onResume()
        refreshInstallPermission()
    }

    private fun refreshInstallPermission() {
        unknownSourcesAllowedState.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    private fun openUnknownSourcesSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            }
        }
    }

    private fun extractUrisFromIntent(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val out = LinkedHashSet<Uri>()

        intent.data?.let { out.add(it) }

        val clip = intent.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { out.add(it) }
            }
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (u != null) out.add(u)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                }
                list?.forEach { out.add(it) }
            }
        }

        DuoLogger.info("files", "DUO Package Installer opened with ${out.size} URI(s)", "action=${intent.action} type=${intent.type}")
        return out.toList()
    }
}

private fun formatPkgBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    if (bytes < 1024L) return "$bytes B"
    if (bytes < 1024L * 1024L) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
private fun PackageInstallerScreen(
    uris: List<Uri>,
    canInstallUnknownApps: Boolean,
    onOpenUnknownSourcesSettings: () -> Unit,
    onStartInstall: (List<InspectedPackageInfo>) -> Unit,
    onCancelQueue: () -> Unit,
    onClose: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val queueState by AppInstallQueue.state.collectAsState()
    var inspecting by remember(uris) { mutableStateOf(true) }
    var inspected by remember(uris) { mutableStateOf<List<InspectedPackageInfo>>(emptyList()) }

    LaunchedEffect(uris) {
        inspecting = true
        inspected = withContext(Dispatchers.IO) {
            uris.map { uri -> AppPackageManager.inspectPackageUri(ctx, uri) }
        }
        inspecting = false
    }

    val validCount = inspected.count { it.valid }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD90A0A0D))
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(Color(0xFF16161A))
                .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(24.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(DuoColors.Accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.InstallMobile,
                            contentDescription = null,
                            tint = DuoColors.OnAccent,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Trình cài đặt gói DUO",
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Hỗ trợ trọn bộ APK · APKS · XAPK · APKM · AAB",
                            fontSize = 11.sp,
                            color = Color(0xFFA8A8B4)
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF282832))
                        .duoInteractive(CircleShape) { onClose() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(15.dp))
                }
            }

            if (!canInstallUnknownApps) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF2A1910))
                        .border(1.dp, DuoColors.Accent, RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "DUO chưa có quyền 'Cài đặt ứng dụng không xác định'. Hãy cấp quyền 1 lần để DUO cài mọi gói ứng dụng trực tiếp.",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = Color.White
                    )
                    Button(
                        onClick = onOpenUnknownSourcesSettings,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cấp quyền cài đặt cho DUO", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            if (inspecting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(color = DuoColors.Accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Đang kiểm tra gói cài đặt...", fontSize = 12.5.sp, color = Color.White)
                }
            } else if (inspected.isEmpty()) {
                Text(
                    text = "Không nhận được tệp bộ cài nào.",
                    fontSize = 12.5.sp,
                    color = Color(0xFFFCA5A5)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 270.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(inspected) { idx, pkg ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF1F1F26))
                                .border(
                                    1.dp,
                                    if (pkg.valid) Color(0xFF34343F) else Color(0xFF7F1D1D),
                                    RoundedCornerShape(14.dp)
                                )
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.Android,
                                        contentDescription = null,
                                        tint = if (pkg.valid) DuoColors.Accent else Color(0xFFF87171),
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = "${if (inspected.size > 1) "${idx + 1}. " else ""}${pkg.displayName}",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (pkg.valid) DuoColors.Accent else Color(0xFF451A1A))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = pkg.format?.label ?: "KHÔNG HỖ TRỢ",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (pkg.valid) DuoColors.OnAccent else Color(0xFFFCA5A5)
                                    )
                                }
                            }
                            Text(
                                text = "${formatPkgBytes(pkg.sizeBytes)} · ${pkg.summary}",
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = Color(0xFFB8B8C4)
                            )
                            if (pkg.warningText.isNotBlank()) {
                                Text(
                                    text = pkg.warningText,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFFFCA5A5)
                                )
                            }
                        }
                    }
                }
            }

            // Live install progress / status (RED when failed, ORANGE when active, GREEN when succeeded)
            if (queueState.active || queueState.lastMessage.isNotBlank()) {
                val hasFailure = !queueState.active && queueState.failedCount > 0
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (hasFailure) Color(0xFF2A1215) else Color(0xFF101014))
                        .border(
                            1.dp,
                            if (hasFailure) Color(0xFFEF4444) else DuoColors.Accent.copy(alpha = 0.55f),
                            RoundedCornerShape(12.dp)
                        )
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (queueState.active) {
                        LinearProgressIndicator(
                            color = DuoColors.Accent,
                            trackColor = Color(0xFF282832),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(CircleShape)
                        )
                    }
                    Text(
                        text = queueState.lastMessage.ifBlank { "Đang xử lý..." },
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = when {
                            queueState.active -> DuoColors.Accent
                            hasFailure -> Color(0xFFFCA5A5)
                            else -> Color(0xFF4ADE80)
                        }
                    )
                    if (hasFailure && queueState.lastErrorDetail.isNotBlank() && queueState.lastErrorDetail != queueState.lastMessage) {
                        Text(
                            text = queueState.lastErrorDetail,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = Color(0xFFFECACA)
                        )
                    }
                }
            }

            // Action Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        if (queueState.active) onCancelQueue() else onClose()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282832), contentColor = Color.White),
                    shape = CircleShape,
                    modifier = Modifier.weight(0.85f)
                ) {
                    Text(if (queueState.active) "Hủy hàng chờ" else "Đóng", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = { onStartInstall(inspected) },
                    enabled = !inspecting && !queueState.active && validCount > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                    shape = CircleShape,
                    modifier = Modifier.weight(1.35f)
                ) {
                    Text(
                        text = when {
                            queueState.active -> "Đang cài đặt..."
                            validCount > 1 -> "Cài lần lượt $validCount gói"
                            else -> "Cài đặt ngay"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
