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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.CheckCircle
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
import com.duo.remote.core.AppUpdater
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoSelfUpdateTracker
import com.duo.remote.core.InspectedPackageInfo
import com.duo.remote.core.InstallQueueItem
import com.duo.remote.core.InstalledAppResult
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

    companion object {
        const val EXTRA_AUTO_INSTALL = "duo_auto_install"
        const val EXTRA_SELF_UPDATE_COMPLETED = "duo_self_update_completed"
        const val EXTRA_TARGET_VERSION = "duo_target_version"
    }

    private var incomingUrisState = mutableStateOf<List<Uri>>(emptyList())
    private var unknownSourcesAllowedState = mutableStateOf(true)
    private var autoInstallState = mutableStateOf(false)
    private var selfUpdateCompletedState = mutableStateOf(false)
    private var targetVersionState = mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyIncomingIntent(intent)
        refreshInstallPermission()

        setContent {
            val uris by incomingUrisState
            val canInstall by unknownSourcesAllowedState
            val autoInstall by autoInstallState
            val selfUpdateDone by selfUpdateCompletedState
            val targetVer by targetVersionState
            DuoTheme(themeMode = "dark") {
                PackageInstallerScreen(
                    uris = uris,
                    canInstallUnknownApps = canInstall,
                    autoInstall = autoInstall,
                    selfUpdateCompleted = selfUpdateDone,
                    targetVersion = targetVer,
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
                    onOpenInstalledApp = { pkgName ->
                        DuoSelfUpdateTracker.cancelUpdateDoneNotification(this@PackageInstallerActivity)
                        if (pkgName == packageName) {
                            launchDuoMainActivity()
                        } else {
                            AppPackageManager.launchInstalledApp(this@PackageInstallerActivity, pkgName)
                        }
                        AppInstallQueue.clearCompleted()
                        finish()
                    },
                    onOpenDuoNow = {
                        DuoSelfUpdateTracker.cancelUpdateDoneNotification(this@PackageInstallerActivity)
                        launchDuoMainActivity()
                        finish()
                    },
                    onCancelQueue = { AppInstallQueue.cancel() },
                    onClose = {
                        DuoSelfUpdateTracker.cancelUpdateDoneNotification(this@PackageInstallerActivity)
                        if (!AppInstallQueue.state.value.active) {
                            AppInstallQueue.clearCompleted()
                        }
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    private fun applyIncomingIntent(intent: Intent?) {
        val isSelfUpdateDone = intent?.getBooleanExtra(EXTRA_SELF_UPDATE_COMPLETED, false) == true
        selfUpdateCompletedState.value = isSelfUpdateDone
        targetVersionState.value = intent?.getStringExtra(EXTRA_TARGET_VERSION)?.trim().orEmpty()
        autoInstallState.value = intent?.getBooleanExtra(EXTRA_AUTO_INSTALL, false) == true
        if (isSelfUpdateDone) {
            incomingUrisState.value = emptyList()
            DuoSelfUpdateTracker.cancelUpdateDoneNotification(this)
            return
        }
        val extra = extractUrisFromIntent(intent)
        if (extra.isNotEmpty()) {
            if (!AppInstallQueue.state.value.active) {
                AppInstallQueue.clearCompleted()
            }
            incomingUrisState.value = extra
        }
    }

    private fun launchDuoMainActivity() {
        runCatching {
            val openMain = Intent(this, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            startActivity(openMain)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PackageInstallerScreen(
    uris: List<Uri>,
    canInstallUnknownApps: Boolean,
    autoInstall: Boolean,
    selfUpdateCompleted: Boolean,
    targetVersion: String,
    onOpenUnknownSourcesSettings: () -> Unit,
    onStartInstall: (List<InspectedPackageInfo>) -> Unit,
    onOpenInstalledApp: (String) -> Unit,
    onOpenDuoNow: () -> Unit,
    onCancelQueue: () -> Unit,
    onClose: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val queueState by AppInstallQueue.state.collectAsState()
    var inspecting by remember(uris, selfUpdateCompleted) { mutableStateOf(!selfUpdateCompleted && uris.isNotEmpty()) }
    var inspected by remember(uris, selfUpdateCompleted) { mutableStateOf<List<InspectedPackageInfo>>(emptyList()) }
    var autoTriggered by remember(uris, autoInstall) { mutableStateOf(false) }

    LaunchedEffect(uris, selfUpdateCompleted) {
        if (selfUpdateCompleted || uris.isEmpty()) {
            inspecting = false
            inspected = emptyList()
            return@LaunchedEffect
        }
        inspecting = true
        inspected = withContext(Dispatchers.IO) {
            uris.map { uri -> AppPackageManager.inspectPackageUri(ctx, uri) }
        }
        inspecting = false
    }

    LaunchedEffect(inspecting, canInstallUnknownApps, autoInstall, inspected) {
        if (autoInstall && !autoTriggered && !inspecting && canInstallUnknownApps && !selfUpdateCompleted) {
            val valid = inspected.filter { it.valid }
            if (valid.isNotEmpty() && !queueState.active) {
                autoTriggered = true
                onStartInstall(valid)
            }
        }
    }

    val validCount = inspected.count { it.valid }
    val installedApps = queueState.installedApps
    val hasInstalledToOpen = !queueState.active && installedApps.isNotEmpty()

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

            if (selfUpdateCompleted) {
                SelfUpdateCompletedBody(
                    version = targetVersion.ifBlank { AppUpdater.CURRENT_VERSION }
                )
            } else if (!canInstallUnknownApps) {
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

            if (!selfUpdateCompleted && inspecting) {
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
            } else if (!selfUpdateCompleted && inspected.isEmpty()) {
                Text(
                    text = "Không nhận được tệp bộ cài nào.",
                    fontSize = 12.5.sp,
                    color = Color(0xFFFCA5A5)
                )
            } else if (!selfUpdateCompleted) {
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
                    if (hasInstalledToOpen && installedApps.size > 1) {
                        InstalledAppsLaunchChips(
                            apps = installedApps,
                            onOpenApp = onOpenInstalledApp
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
                if (selfUpdateCompleted) {
                    Button(
                        onClick = onOpenDuoNow,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.weight(1.35f)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Mở ngay", fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (hasInstalledToOpen) {
                    val primaryApp = installedApps.last()
                    Button(
                        onClick = { onOpenInstalledApp(primaryApp.packageName) },
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.weight(1.35f)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (installedApps.size == 1) "Mở ngay" else "Mở ${primaryApp.appLabel}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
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
}

@Composable
private fun SelfUpdateCompletedBody(version: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF13261A))
            .border(1.dp, Color(0xFF22C55E).copy(alpha = 0.6f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = Color(0xFF4ADE80),
            modifier = Modifier.size(28.dp)
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = "Cập nhật DUO v$version hoàn tất!",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = "Ứng dụng đã được cài đặt xong. Bấm Mở ngay để tiếp tục sử dụng DUO.",
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = Color(0xFFB8E6C8)
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledAppsLaunchChips(
    apps: List<InstalledAppResult>,
    onOpenApp: (String) -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        apps.forEach { app ->
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xFF1E2922))
                    .border(1.dp, Color(0xFF4ADE80).copy(alpha = 0.55f), CircleShape)
                    .duoInteractive(CircleShape) { onOpenApp(app.packageName) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = Color(0xFF4ADE80),
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "Mở ${app.appLabel}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
