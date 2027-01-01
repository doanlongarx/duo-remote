package com.duo.remote.ui

import android.content.Intent
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.view.Surface
import android.view.TextureView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.AppUpdateInfo
import com.duo.remote.core.AppUpdater
import com.duo.remote.core.BluetoothScanTarget
import com.duo.remote.core.DUO_LANG_OPTIONS
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoCustomKeyBinding
import com.duo.remote.core.DuoLogEntry
import com.duo.remote.core.DuoLogExporter
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.IdentifyOverlayState
import com.duo.remote.core.InstallerPushOffer
import com.duo.remote.core.InstallerPushProgress
import com.duo.remote.core.InstallerSendState
import com.duo.remote.core.KvmButtonBindingData
import com.duo.remote.core.KvmCursorOverlayState
import com.duo.remote.core.KvmMouseSettingsState
import com.duo.remote.core.ModeLoadingOverlayState
import com.duo.remote.core.UsbConnectPromptState
import com.duo.remote.media.SpatialAudioEngine
import com.duo.remote.network.HotspotSyncState
import kotlinx.coroutines.launch

/**
 * Bundles Activity-level callbacks & display preferences for DuoAndroidApp so the root
 * Composable stays well below Android ART's 256-register limit (avoiding VerifyError).
 */
data class DuoHostUiActions(
    val themeModePref: String,
    val onChangeThemeMode: (String) -> Unit,
    val uiModePref: String = "minimal",
    val onChangeUiMode: (String) -> Unit = {},
    val autoStartBoot: Boolean,
    val onToggleAutoStartBoot: (Boolean) -> Unit,
    val spatialCardTransparencyPct: Int,
    val onChangeSpatialCardTransparency: (Int) -> Unit,
    val kvmMouseSettings: KvmMouseSettingsState = KvmMouseSettingsState(),
    val onChangeKvmMouseSettings: (KvmMouseSettingsState) -> Unit = {},
    val onResetKvmMouseSettings: () -> Unit = {},
    val learningKvmButton: Boolean = false,
    val kvmLearnStatusText: String = "",
    val onToggleLearnKvmButton: () -> Unit = {},
    val onOpenAccessibility: () -> Unit,
    val onRequestRuntimePermissions: () -> Unit,
    val onPickFiles: (((List<Uri>) -> Unit)?) -> Unit,
    val onPickStorageFolder: () -> Unit,
    val onPickFolderToScanPackages: ((Uri) -> Unit) -> Unit = {},
    val onLaunchPackageInstallerForUris: (List<Uri>) -> Unit = {},
    val onRunInBackground: () -> Unit,
    val screenOffMode: Boolean = false,
    val onToggleScreenOffMode: (Boolean) -> Unit = {},
    val onOpenSpeedTest: () -> Unit = {},
    val onOpenSendInstaller: () -> Unit = {},
    val onSetRecentsLock: (Boolean) -> Unit
)

@Composable
fun DuoHotspotSyncModal(
    client: DuoClient,
    hotspotState: HotspotSyncState,
    onRequestRuntimePermissions: () -> Unit,
    onDismiss: () -> Unit
) {
    val activityCtx = LocalContext.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 500.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF161619))
                .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Không có mạng — Bật HotspotSync?",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF282830))
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(14.dp))
                }
            }
            Text(
                text = "DUO phát hiện máy hiện không có Internet, Wi-Fi, 4G/5G hay mạng dây. Bật HotspotSync để thiết bị Host này tự tạo Wi-Fi cục bộ cho các thiết bị khác kết nối và dùng đầy đủ mọi tính năng (điều khiển, chiếu màn hình, gửi tệp, gửi App, Truyền âm thanh...).",
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = Color(0xFFD4D4DC)
            )
            if (hotspotState.active) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF101014))
                        .border(1.dp, DuoColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text("HotspotSync đang phát", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                    Text("SSID: ${hotspotState.ssid}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text("Mật khẩu: ${hotspotState.password}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text("IP Host: ${hotspotState.hostIp}:19843", fontSize = 11.5.sp, color = Color(0xFFB4B4BE))
                }
            } else if (!hotspotState.error.isNullOrBlank()) {
                Text(
                    text = hotspotState.error!!,
                    fontSize = 11.5.sp,
                    color = Color(0xFFFCA5A5)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hotspotState.active) {
                    Button(
                        onClick = { client.stopHotspotSync() },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).duoFocusRing(CircleShape)
                    ) {
                        Text("Tắt Hotspot", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.weight(1f).duoFocusRing(CircleShape, Color.White)
                    ) {
                        Text("Dùng DUO ngay", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                } else {
                    Button(
                        onClick = onDismiss,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                        shape = CircleShape,
                        modifier = Modifier.weight(0.85f).duoFocusRing(CircleShape)
                    ) {
                        Text("Để sau", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { client.startHotspotSync() },
                        enabled = !hotspotState.starting,
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.weight(1.25f).duoFocusRing(CircleShape, Color.White)
                    ) {
                        Text(
                            if (hotspotState.starting) "Đang tạo..." else "Bật HotspotSync",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            if (!hotspotState.active && !hotspotState.error.isNullOrBlank()) {
                if (hotspotState.error!!.contains("GPS", ignoreCase = true)) {
                    Button(
                        onClick = { client.openSystemLocationSettings(activityCtx) },
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape, Color.White)
                    ) {
                        Text("Mở Cài đặt Vị trí (GPS)", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (hotspotState.error!!.contains("quyền", ignoreCase = true) ||
                    hotspotState.error!!.contains("Permission", ignoreCase = true)
                ) {
                    Button(
                        onClick = {
                            onRequestRuntimePermissions()
                            client.startHotspotSync()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape, Color.White)
                    ) {
                        Text("Cấp quyền Vị trí / Wi-Fi & Thử lại", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Button(
                    onClick = { client.openSystemHotspotSettings(activityCtx) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                    shape = CircleShape,
                    modifier = Modifier.fillMaxWidth().duoFocusRing(CircleShape)
                ) {
                    Text("Mở Cài đặt Điểm phát sóng hệ thống", fontSize = 11.5.sp)
                }
            }
        }
    }
}

@Composable
fun DuoSettingsModal(
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    discovered: List<DiscoveredHost>,
    logEntries: List<DuoLogEntry>,
    langPref: String,
    effectiveLangCode: String,
    syncAllDevicesLang: Boolean,
    onChangeSyncAllDevicesLang: (Boolean) -> Unit,
    settingsTab: Int,
    onChangeSettingsTab: (Int) -> Unit,
    updateInfo: AppUpdateInfo?,
    onUpdateInfo: (AppUpdateInfo) -> Unit,
    updateStatusText: String,
    onUpdateStatusText: (String) -> Unit,
    downloadingUpdate: Boolean,
    onDownloadingUpdate: (Boolean) -> Unit,
    hostActions: DuoHostUiActions,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        val ctx = LocalContext.current
        val logExporter = remember { DuoLogExporter(ctx.applicationContext) }
        val resolvedWinHost = remember(state.connected, state.hostIp, state.remoteOs, discovered) {
            when {
                state.connected && state.remoteOs == "windows" && state.hostIp.isNotBlank() ->
                    state.hostIp to state.hostPort
                else -> {
                    val winHost = discovered.firstOrNull { it.os == "windows" && it.ip.isNotBlank() }
                    if (winHost != null) winHost.ip to winHost.port else null
                }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 780.dp)
                .fillMaxHeight(0.86f)
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Canvas)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    Icon(Icons.Default.Settings, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Cài đặt",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0xFF0B0B0D))
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                onDismiss()
                                client.prefsStore.reopenOnboarding()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = strings.guideKicker,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Hướng dẫn",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.Accent
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    4 to "Giao diện",
                    0 to "Quyền",
                    5 to "Cài đặt chuột KVM",
                    1 to "Cập nhật",
                    2 to "Nhật ký",
                    3 to "Ngôn ngữ"
                ).forEach { (idx, label) ->
                    val selected = settingsTab == idx
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) DuoColors.ActivePillBg else DuoColors.Surface)
                            .border(
                                1.dp,
                                if (selected) DuoColors.Accent else DuoColors.Hairline,
                                CircleShape
                            )
                            .duoInteractive(CircleShape) { onChangeSettingsTab(idx) }
                            .padding(horizontal = 13.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (selected) DuoColors.OnActivePill else DuoColors.InkPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when (settingsTab) {
                    0 -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            PermissionsPanelContent(
                                onRequestRuntimePermissions = hostActions.onRequestRuntimePermissions,
                                autoCompleteOnAllGranted = false
                            )
                        }
                    }
                    1 -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                val updaterPct by client.appUpdater.downloadProgressPct.collectAsState()
                                val updaterBusy by client.appUpdater.isDownloading.collectAsState()
                                val isDownloadingNow = downloadingUpdate || updaterBusy
                                Text(
                                    text = "PHIÊN BẢN HIỆN TẠI: v${AppUpdater.CURRENT_VERSION}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DuoColors.Accent,
                                    letterSpacing = 1.sp
                                )
                                Text(
                                    text = if (updateInfo?.updateAvailable == true) {
                                        "Có bản cập nhật mới v${updateInfo.latestVersion} sẵn sàng tải về"
                                    } else {
                                        updateStatusText.ifBlank { "Ứng dụng đang ở phiên bản mới nhất." }
                                    },
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DuoColors.InkPrimary
                                )
                                if (isDownloadingNow || (updateInfo?.updateAvailable == true && updateStatusText.isNotBlank())) {
                                    Text(
                                        text = updateStatusText.ifBlank { "Đang tải... ${updaterPct.coerceIn(0, 100)}%" },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DuoColors.Accent
                                    )
                                }
                                if (isDownloadingNow) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(CircleShape)
                                            .background(DuoColors.Canvas)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth((updaterPct / 100f).coerceIn(0f, 1f))
                                                .height(5.dp)
                                                .clip(CircleShape)
                                                .background(DuoColors.Accent)
                                        )
                                    }
                                }
                                if (!updateInfo?.releaseNotes.isNullOrBlank()) {
                                    Text(
                                        text = updateInfo?.releaseNotes.orEmpty(),
                                        fontSize = 12.sp,
                                        color = DuoColors.InkSecondary
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Button(
                                        onClick = {
                                            if (isDownloadingNow) return@Button
                                            scope.launch {
                                                onUpdateStatusText("Đang kiểm tra bản mới...")
                                                val info = client.appUpdater.checkForUpdate()
                                                onUpdateInfo(info)
                                                onUpdateStatusText(
                                                    if (info.updateAvailable) "Tìm thấy bản mới v${info.latestVersion}!"
                                                    else "Đã ở bản mới nhất (v${info.currentVersion})"
                                                )
                                            }
                                        },
                                        modifier = Modifier.weight(1f).height(42.dp).duoFocusRing(CircleShape),
                                        shape = CircleShape,
                                        border = BorderStroke(1.dp, DuoColors.Accent),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = Color(0xFF000000),
                                            contentColor = DuoColors.Accent
                                        )
                                    ) {
                                        Text("Kiểm tra bản mới", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                                    }
                                    if (updateInfo?.updateAvailable == true && !updateInfo.apkDownloadUrl.isBlank()) {
                                        var savedUpdatePct by remember(updateInfo.apkDownloadUrl) { mutableStateOf(0) }
                                        LaunchedEffect(updateInfo.apkDownloadUrl, isDownloadingNow) {
                                            savedUpdatePct = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                client.appUpdater.getResumableProgressPct(updateInfo.apkDownloadUrl)
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                val url = updateInfo.apkDownloadUrl
                                                val ver = updateInfo.latestVersion
                                                if (isDownloadingNow || url.isBlank()) return@Button
                                                scope.launch {
                                                    onDownloadingUpdate(true)
                                                    onUpdateStatusText(
                                                        if (savedUpdatePct > 0) "Đang tải tiếp v$ver từ $savedUpdatePct%..."
                                                        else "Đang tải v$ver · 0%"
                                                    )
                                                    val res = client.appUpdater.downloadAndInstallApk(
                                                        apkUrl = url,
                                                        onProgress = { pct ->
                                                            onUpdateStatusText("Đang tải v$ver · $pct%")
                                                        },
                                                        onStatus = { msg ->
                                                            onUpdateStatusText(msg)
                                                        },
                                                        targetVersion = ver
                                                    )
                                                    onDownloadingUpdate(false)
                                                    onUpdateStatusText(
                                                        if (res.isSuccess) "Đã tải xong v$ver — đang mở trình cài đặt DUO"
                                                        else (res.exceptionOrNull()?.message ?: "Lỗi tải cập nhật")
                                                    )
                                                }
                                            },
                                            modifier = Modifier.weight(1f).height(42.dp).duoFocusRing(CircleShape, Color.White),
                                            shape = CircleShape,
                                            colors = ButtonDefaults.buttonColors(
                                                containerColor = DuoColors.Accent,
                                                contentColor = DuoColors.OnAccent
                                            )
                                        ) {
                                            val livePct = if (updaterPct > 0) updaterPct else savedUpdatePct
                                            Text(
                                                text = when {
                                                    isDownloadingNow -> "Đang tải... ${livePct.coerceIn(0, 100)}%"
                                                    savedUpdatePct > 0 -> "Tiếp tục v${updateInfo.latestVersion} ($savedUpdatePct%)"
                                                    else -> "Tải & Cài v${updateInfo.latestVersion}"
                                                },
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = DuoColors.OnAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    2 -> {
                        LogsScreen(
                            strings = strings,
                            entries = logEntries,
                            logExporter = logExporter,
                            windowsHostIp = resolvedWinHost?.first,
                            windowsPort = resolvedWinHost?.second ?: DuoProtocol.HUB_PORT
                        )
                    }
                    3 -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${strings.languageTitle} ($effectiveLangCode)",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.InkPrimary
                            )
                            DUO_LANG_OPTIONS.forEach { opt ->
                                val selected = langPref == opt.code
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) DuoColors.ActivePillBg else DuoColors.Surface)
                                        .border(
                                            1.dp,
                                            if (selected) DuoColors.Accent else DuoColors.Hairline,
                                            RoundedCornerShape(12.dp)
                                        )
                                        .duoInteractive(RoundedCornerShape(12.dp)) {
                                            client.setLanguage(opt.code, syncAllDevices = syncAllDevicesLang)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = opt.nativeLabel,
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) DuoColors.OnActivePill else DuoColors.InkPrimary
                                    )
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = opt.shortLabel,
                                            fontSize = 11.sp,
                                            color = if (selected) {
                                                if (DuoColors.isDark) Color(0xFF4A4843) else Color(0xFFBDBAB4)
                                            } else DuoColors.InkMuted
                                        )
                                        if (selected) {
                                            Icon(
                                                Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = DuoColors.Accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .duoInteractive(RoundedCornerShape(12.dp)) { onChangeSyncAllDevicesLang(!syncAllDevicesLang) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = syncAllDevicesLang,
                                    onCheckedChange = onChangeSyncAllDevicesLang,
                                    colors = CheckboxDefaults.colors(checkedColor = DuoColors.Accent)
                                )
                                Text(
                                    text = strings.syncAllDevices,
                                    fontSize = 12.sp,
                                    color = DuoColors.InkSecondary
                                )
                            }
                        }
                    }
                    4 -> {
                        DuoAppearanceSettingsTab(
                            hostActions = hostActions,
                            onDismissSettings = onDismiss
                        )
                    }
                    5 -> {
                        DuoKvmMouseSettingsTab(hostActions = hostActions)
                    }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun DuoAppearanceSettingsTab(
    hostActions: DuoHostUiActions,
    onDismissSettings: () -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Minimalist Super Device vs Advanced Full UI Switcher
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "PHONG CÁCH GIAO DIỆN (TINH GIẢN / NÂNG CAO)",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = DuoColors.Accent
            )
            listOf(
                Triple(
                    "minimal",
                    "Tinh giản (Mặc định · Super Device)",
                    "Tối giản triệt để — chạm hoặc kéo thiết bị vào tâm để tự chọn đường truyền nhanh & mượt nhất (USB → LAN → RDP/DUO)."
                ),
                Triple(
                    "advanced",
                    "Nâng cao (Đầy đủ)",
                    "Mở toàn bộ giao diện chi tiết cũ (Mã 9 số, IP thủ công, Bố trí màn hình, KVM, HotspotSync, Đo sóng âm...)."
                )
            ).forEach { (mode, title, desc) ->
                val selected = hostActions.uiModePref == mode
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) DuoColors.AccentSoft else DuoColors.Canvas)
                        .border(
                            if (selected) 1.6.dp else 1.dp,
                            if (selected) DuoColors.Accent else DuoColors.Hairline,
                            RoundedCornerShape(14.dp)
                        )
                        .duoInteractive(RoundedCornerShape(14.dp)) { hostActions.onChangeUiMode(mode) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = title,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (selected) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = DuoColors.Accent,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    Text(
                        text = desc,
                        fontSize = 11.sp,
                        color = DuoColors.InkSecondary,
                        lineHeight = 15.sp
                    )
                }
            }

            // Quick utility shortcuts moved cleanly into Settings when in Minimal mode
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(
                    "Gửi bộ cài DUO" to {
                        onDismissSettings()
                        hostActions.onOpenSendInstaller()
                    },
                    "Đo tốc độ mạng" to {
                        onDismissSettings()
                        hostActions.onOpenSpeedTest()
                    },
                    (if (hostActions.screenOffMode) "Bật màn hình" else "Tắt màn nghe nhạc") to {
                        onDismissSettings()
                        hostActions.onToggleScreenOffMode(!hostActions.screenOffMode)
                    }
                ).forEach { (label, act) ->
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { act() }
                            .padding(horizontal = 11.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "CHẾ ĐỘ GIAO DIỆN (DARK MODE)",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = DuoColors.Accent
            )
            listOf(
                "light" to "Sáng (Light) — Nền kem ấm",
                "dark" to "Tối (Dark) — Nền than tối dịu mắt",
                "system" to "Theo hệ thống — Tự động theo Android"
            ).forEach { (mode, title) ->
                val selected = hostActions.themeModePref == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) DuoColors.ActivePillBg else DuoColors.Canvas)
                        .border(
                            1.dp,
                            if (selected) DuoColors.Accent else DuoColors.Hairline,
                            RoundedCornerShape(12.dp)
                        )
                        .duoInteractive(RoundedCornerShape(12.dp)) { hostActions.onChangeThemeMode(mode) }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        fontSize = 12.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) DuoColors.OnActivePill else DuoColors.InkPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (selected) {
                        Icon(
                            Icons.Rounded.Check,
                            contentDescription = null,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "BỐ TRÍ LOA 2D · ĐỘ TRONG SUỐT THẺ THIẾT BỊ",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = DuoColors.Accent,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { hostActions.onChangeSpatialCardTransparency(50) }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text("50%", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                }
            }
            Text(
                text = "Độ trong suốt nền thẻ thiết bị xung quanh: ${hostActions.spatialCardTransparencyPct}% (vị trí tai nghe 0,0 giữ màu đen đặc).",
                fontSize = 11.sp,
                color = DuoColors.InkSecondary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("0%", fontSize = 10.sp, color = DuoColors.InkMuted)
                Slider(
                    value = hostActions.spatialCardTransparencyPct.toFloat(),
                    onValueChange = { v ->
                        val snapped = ((v / 5f).toInt() * 5).coerceIn(0, 100)
                        hostActions.onChangeSpatialCardTransparency(snapped)
                    },
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f).height(26.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = DuoColors.Accent,
                        activeTrackColor = DuoColors.Accent,
                        inactiveTrackColor = DuoColors.Hairline
                    )
                )
                Text("100%", fontSize = 10.sp, color = DuoColors.InkMuted)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(DuoColors.Canvas2DGrey)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0B0B0B))
                        .border(1.8.dp, DuoColors.Accent, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("0,0", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF151517).copy(alpha = (100 - hostActions.spatialCardTransparencyPct) / 100f))
                        .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        "Loa · Trong suốt ${hostActions.spatialCardTransparencyPct}%",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                .duoInteractive(RoundedCornerShape(16.dp)) { hostActions.onToggleAutoStartBoot(!hostActions.autoStartBoot) }
                .padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Khởi động cùng Android",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = "Tự chạy nền & chờ kết nối ngay khi mở máy.",
                    fontSize = 11.sp,
                    color = DuoColors.InkSecondary
                )
            }
            Spacer(Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (hostActions.autoStartBoot) DuoColors.Accent else DuoColors.Subtle)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (hostActions.autoStartBoot) "BẬT" else "TẮT",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (hostActions.autoStartBoot) DuoColors.OnAccent else DuoColors.InkSecondary
                )
            }
        }
    }
}

private val KVM_ANDROID_ACTION_OPTIONS = listOf(
    "default" to "Mặc định theo hệ thống",
    "back" to "Quay lại (Back)",
    "home" to "Màn hình chính (Home)",
    "recents" to "Đa nhiệm (Recents)",
    "return_host" to "Đưa chuột về Host ngay",
    "next_screen" to "Chuyển sang màn hình kế tiếp",
    "volume_up" to "Tăng âm lượng",
    "volume_down" to "Giảm âm lượng",
    "volume_mute" to "Tắt / Bật tiếng",
    "media_play_pause" to "Phát / Tạm dừng nhạc",
    "media_next" to "Chuyển bài tiếp theo",
    "media_prev" to "Lùi bài trước",
    "screenshot" to "Chụp màn hình",
    "notifications" to "Mở thanh thông báo",
    "quick_settings" to "Mở Cài đặt nhanh",
    "copy" to "Sao chép (Ctrl + C)",
    "paste" to "Dán (Ctrl + V)",
    "cut" to "Cắt (Ctrl + X)",
    "undo" to "Hoàn tác (Ctrl + Z)",
    "enter" to "Enter / OK",
    "none" to "Tắt (Không thực hiện)"
)

@Composable
private fun DuoKvmMouseSettingsTab(hostActions: DuoHostUiActions) {
    val cfg = hostActions.kvmMouseSettings
    var pickingActionFor by remember { mutableStateOf<KvmButtonBindingData?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Unified Header + Reset to Windows Defaults
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(DuoColors.Surface)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "CÀI ĐẶT CHUỘT KVM",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 0.8.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "Mặc định 1.0× chuẩn Windows · Hỗ trợ chuột nhiều nút & thiết bị ngoại vi.",
                        fontSize = 11.sp,
                        color = DuoColors.InkSecondary
                    )
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { hostActions.onResetKvmMouseSettings() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("Mặc định", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                }
            }

            // 1. Pointer Speed
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("1. Tốc độ con trỏ chuột KVM", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        Text("Mặc định 1.0× giống tốc độ điều khiển trên Windows.", fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = String.format(java.util.Locale.US, "%.1f×", cfg.pointerSpeed),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoColors.Accent
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) {
                                    hostActions.onChangeKvmMouseSettings(cfg.copy(pointerSpeed = 1.0f))
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text("1.0×", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        }
                    }
                }
                Slider(
                    value = cfg.pointerSpeed.coerceIn(0.3f, 3.0f),
                    onValueChange = { hostActions.onChangeKvmMouseSettings(cfg.copy(pointerSpeed = it)) },
                    valueRange = 0.3f..3.0f,
                    steps = 26,
                    colors = SliderDefaults.colors(
                        thumbColor = DuoColors.Accent,
                        activeTrackColor = DuoColors.Accent,
                        inactiveTrackColor = DuoColors.Hairline
                    )
                )
            }

            // 2. Scroll Wheel Speed
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("2. Tốc độ con lăn chuột KVM", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        Text("Mặc định 1.0× giống tốc độ cuộn con lăn chuẩn trên Windows.", fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = String.format(java.util.Locale.US, "%.1f×", cfg.scrollSpeed),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = DuoColors.Accent
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) {
                                    hostActions.onChangeKvmMouseSettings(cfg.copy(scrollSpeed = 1.0f))
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text("1.0×", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        }
                    }
                }
                Slider(
                    value = cfg.scrollSpeed.coerceIn(0.3f, 3.0f),
                    onValueChange = { hostActions.onChangeKvmMouseSettings(cfg.copy(scrollSpeed = it)) },
                    valueRange = 0.3f..3.0f,
                    steps = 26,
                    colors = SliderDefaults.colors(
                        thumbColor = DuoColors.Accent,
                        activeTrackColor = DuoColors.Accent,
                        inactiveTrackColor = DuoColors.Hairline
                    )
                )
            }

            // 3. Multi-button Mouse & Peripheral Bindings
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(11.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "3. Gán phím chức năng (chuột nhiều nút & thiết bị ngoại vi)",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CircleShape)
                        .background(if (hostActions.learningKvmButton) Color(0xFF1F1F24) else DuoColors.Accent)
                        .border(1.dp, DuoColors.Accent, CircleShape)
                        .duoInteractive(CircleShape) { hostActions.onToggleLearnKvmButton() }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (hostActions.learningKvmButton) "Đang chờ nhấn nút chuột / ngoại vi... (Chạm để hủy)" else "+ Thêm / Học nút chuột & thiết bị ngoại vi",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (hostActions.learningKvmButton) DuoColors.Accent else DuoColors.OnAccent
                    )
                }
                if (hostActions.kvmLearnStatusText.isNotBlank()) {
                    Text(
                        text = hostActions.kvmLearnStatusText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.Accent
                    )
                }
                cfg.bindings.forEach { b ->
                    val actionLabel = KVM_ANDROID_ACTION_OPTIONS.firstOrNull { it.first == b.action }?.second ?: b.action
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(10.dp))
                            .duoInteractive(RoundedCornerShape(10.dp)) { pickingActionFor = b }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(b.label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                            Text(actionLabel, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.Accent)
                        }
                        if (!b.builtin) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Canvas)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        hostActions.onChangeKvmMouseSettings(
                                            cfg.copy(bindings = cfg.bindings.filterNot { it.buttonId == b.buttonId })
                                        )
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("Xóa", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                            }
                        }
                    }
                }
            }
        }
    }

    val targetBinding = pickingActionFor
    if (targetBinding != null) {
        Dialog(onDismissRequest = { pickingActionFor = null }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(DuoColors.Canvas)
                    .border(1.dp, DuoColors.Accent, RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Chọn chức năng: ${targetBinding.label}",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    KVM_ANDROID_ACTION_OPTIONS.forEach { (actVal, actLabel) ->
                        val sel = targetBinding.action == actVal
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (sel) DuoColors.ActivePillBg else DuoColors.Surface)
                                .border(1.dp, if (sel) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(10.dp))
                                .duoInteractive(RoundedCornerShape(10.dp)) {
                                    val updated = cfg.bindings.map {
                                        if (it.buttonId == targetBinding.buttonId) it.copy(action = actVal) else it
                                    }
                                    hostActions.onChangeKvmMouseSettings(cfg.copy(bindings = updated))
                                    pickingActionFor = null
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = actLabel,
                                fontSize = 12.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                color = if (sel) DuoColors.OnActivePill else DuoColors.InkPrimary
                            )
                            if (sel) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun BoxScope.DuoSpeakerAndIdentifyOverlays(
    state: DuoUiState,
    fileReceivedToast: String?,
    identifyOverlay: IdentifyOverlayState?,
    modeLoadingOverlay: ModeLoadingOverlayState? = null,
    screenOffMode: Boolean,
    onToggleScreenOffMode: (Boolean) -> Unit,
    kvmCursor: KvmCursorOverlayState?,
    showKeymapGuide3s: Boolean,
    onboardingDone: Boolean,
    onDismissKeymapGuide: () -> Unit
) {
    if (!fileReceivedToast.isNullOrBlank()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 14.dp, start = 16.dp, end = 16.dp)
                .clip(CircleShape)
                .background(Color(0xEB3C3C44))
                .border(1.dp, Color(0xFF5A5A64), CircleShape)
                .padding(horizontal = 16.dp, vertical = 9.dp)
        ) {
            Text(
                text = fileReceivedToast,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    if (identifyOverlay != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xE6000000)),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF000000))
                    .border(2.5.dp, DuoColors.Accent, RoundedCornerShape(28.dp))
                    .padding(horizontal = 48.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "${identifyOverlay.displayIndex}",
                    fontSize = 96.sp,
                    fontWeight = FontWeight.Black,
                    color = DuoColors.Accent
                )
                Text(
                    text = identifyOverlay.customName,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "${identifyOverlay.width} × ${identifyOverlay.height} · ${identifyOverlay.refreshRate} Hz",
                    fontSize = 14.sp,
                    color = Color(0xFFCBC6BE)
                )
            }
        }
    }

    val isSecondarySpeakerPlaying = state.connected &&
        !state.isActingAsHost &&
        !state.streamActive &&
        (state.musicPlaying || state.liveAudioDirection == "win_to_android")
    var speakerHudDismissed by remember { mutableStateOf(false) }
    LaunchedEffect(isSecondarySpeakerPlaying) {
        if (isSecondarySpeakerPlaying) speakerHudDismissed = false
    }
    val resolvedSpeakerRole = remember(state.speakerPositionRole, state.displaySlot) {
        if (state.speakerPositionRole.isNotBlank()) {
            state.speakerPositionRole
        } else {
            val idx = (state.displaySlot - 2).coerceAtLeast(0)
            val (dx, dy) = SpatialAudioEngine.defaultSpeakerPosition(false, idx)
            SpatialAudioEngine.classifySpeakerPositionRole(dx, dy)
        }
    }

    if (isSecondarySpeakerPlaying && !speakerHudDismissed && !screenOffMode && identifyOverlay == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000))
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) { speakerHudDismissed = true },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF000000))
                    .border(2.5.dp, DuoColors.Accent, RoundedCornerShape(28.dp))
                    .padding(horizontal = 44.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${state.displaySlot}",
                    fontSize = 92.sp,
                    fontWeight = FontWeight.Black,
                    color = Color.White
                )
                Text(
                    text = resolvedSpeakerRole,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DuoColors.Accent
                )
                Text(
                    text = Build.MODEL ?: "Loa phụ DUO",
                    fontSize = 13.sp,
                    color = Color(0xFFB4B4BE)
                )
                Spacer(Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF141418))
                        .border(1.dp, Color(0xFF33333D), CircleShape)
                        .duoInteractive(CircleShape) { onToggleScreenOffMode(true) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                        Text("Tắt màn hình", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }
        }
    }

    if (screenOffMode && identifyOverlay == null) {
        val wakeFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(80L)
            runCatching { wakeFocus.requestFocus() }
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF000000))
                .focusRequester(wakeFocus)
                .duoInteractive(RoundedCornerShape(0.dp), focusColor = Color.Transparent) {
                    onToggleScreenOffMode(false)
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Text(
                text = "Chế độ tắt màn hình · Đang phát nhạc nền · Chạm hoặc nhấn OK để bật lại",
                fontSize = 10.5.sp,
                color = Color(0xFF44444C),
                modifier = Modifier.padding(bottom = 26.dp)
            )
        }
    }

    if (modeLoadingOverlay != null && identifyOverlay == null) {
        DuoSecondaryIntroOverlay(overlay = modeLoadingOverlay)
    }

    if (kvmCursor != null && kvmCursor.visible) {
        val dm = LocalContext.current.resources.displayMetrics
        Canvas(modifier = Modifier.fillMaxSize()) {
            // Map normalized coordinates into the exact aspect-fitted video rect when rendering Windows Extend cursor!
            val fitW: Float
            val fitH: Float
            val px: Float
            val py: Float
            if (kvmCursor.extendOverlay &&
                state.streamActive &&
                state.streamDirection == "win_to_android" &&
                state.streamWidth > 0 &&
                state.streamHeight > 0
            ) {
                val srcAspect = state.streamWidth.toFloat() / state.streamHeight.toFloat().coerceAtLeast(1f)
                val dstAspect = size.width / size.height.coerceAtLeast(1f)
                if (srcAspect > dstAspect) {
                    fitW = size.width
                    fitH = size.width / srcAspect
                } else {
                    fitH = size.height
                    fitW = size.height * srcAspect
                }
                val offX = (size.width - fitW) / 2f
                val offY = (size.height - fitH) / 2f
                px = offX + kvmCursor.nx * fitW
                py = offY + kvmCursor.ny * fitH
            } else {
                fitW = size.width
                fitH = size.height
                px = kvmCursor.nx * size.width
                py = kvmCursor.ny * size.height
            }
            if (kvmCursor.shape == "arrow") {
                // Match native Windows arrow cursor proportion (~1.75% of desktop short axis, 9.5dp..15dp)
                // instead of scaling up by diagIn/8.5 which made Extend cursors 2.5x-3x oversized!
                val refDim = minOf(fitW, fitH)
                val s = (refDim * 0.0175f * kvmCursor.scale.coerceIn(0.6f, 1.4f))
                    .coerceIn(9.5.dp.toPx(), 15.dp.toPx())
                val outlineW = (s * 0.062f).coerceIn(1.0.dp.toPx(), 1.6.dp.toPx())
                val p = Path().apply {
                    moveTo(px, py)
                    lineTo(px, py + s)
                    lineTo(px + s * 0.28f, py + s * 0.74f)
                    lineTo(px + s * 0.48f, py + s * 1.08f)
                    lineTo(px + s * 0.62f, py + s * 1.01f)
                    lineTo(px + s * 0.43f, py + s * 0.68f)
                    lineTo(px + s * 0.74f, py + s * 0.68f)
                    close()
                }
                drawPath(p, color = Color.White)
                drawPath(p, color = Color(0xEB000000), style = Stroke(width = outlineW, join = StrokeJoin.Round))
            } else {
                val diagIn = kotlin.math.hypot(
                    (size.width / dm.xdpi.coerceAtLeast(72f)).toDouble(),
                    (size.height / dm.ydpi.coerceAtLeast(72f)).toDouble()
                ).toFloat().coerceIn(3.5f, 16f)
                val physRatio = (diagIn / 8.5f).coerceIn(0.65f, 1.45f)
                val s = (24.dp.toPx() * physRatio * kvmCursor.scale.coerceIn(0.55f, 1.85f))
                    .coerceIn(18.dp.toPx(), 52.dp.toPx())
                if (kvmCursor.pressed) {
                    drawCircle(
                        color = Color(0x47D95D24),
                        radius = 12.dp.toPx(),
                        center = androidx.compose.ui.geometry.Offset(px, py)
                    )
                    drawCircle(
                        color = DuoColors.Accent,
                        radius = 12.dp.toPx(),
                        center = androidx.compose.ui.geometry.Offset(px, py),
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                val arm = s * 0.56f
                val gap = 3.2.dp.toPx()
                listOf(
                    Color(0xE0000000) to 3.2.dp.toPx(),
                    Color.White to 1.7.dp.toPx()
                ).forEach { (col, sw) ->
                    drawLine(col, androidx.compose.ui.geometry.Offset(px - arm, py), androidx.compose.ui.geometry.Offset(px - gap, py), strokeWidth = sw)
                    drawLine(col, androidx.compose.ui.geometry.Offset(px + gap, py), androidx.compose.ui.geometry.Offset(px + arm, py), strokeWidth = sw)
                    drawLine(col, androidx.compose.ui.geometry.Offset(px, py - arm), androidx.compose.ui.geometry.Offset(px, py - gap), strokeWidth = sw)
                    drawLine(col, androidx.compose.ui.geometry.Offset(px, py + gap), androidx.compose.ui.geometry.Offset(px, py + arm), strokeWidth = sw)
                }
                drawCircle(
                    color = DuoColors.Accent,
                    radius = 2.2.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(px, py),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
        }
    }

    if (showKeymapGuide3s && onboardingDone) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(18.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 620.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xF00B0B0B))
                    .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(20.dp))
                    .duoInteractive(RoundedCornerShape(20.dp)) { onDismissKeymapGuide() }
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PHÍM BÀN PHÍM & D-PAD TRÊN MÀN PHỤ (TỰ TẮT SAU 3S)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "Xem lại ở Cài đặt",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(0xFFBDBAB4)
                    )
                }
                Text(
                    text = "↑↓←→ D-Pad · Enter OK · Backspace Xóa ký tự · Insert Lùi (Back) · Esc Home/Tắt app · Tab/Alt+Tab Đa nhiệm · PrtSc Chụp ảnh · Home/End Media · PgUp/PgDn Chuyển/Tua · Cuộn trong Bản đồ = Zoom · Ctrl+C/X/V/Z/S/N/O/P · Win+E/I · Alt+F4 · F1–F7 Hệ thống · F8–F12 Tự học D-Pad",
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun DuoSecondaryModals(
    client: DuoClient,
    state: DuoUiState,
    strings: DuoAndroidStrings,
    discovered: List<DiscoveredHost>,
    bluetoothTargets: List<BluetoothScanTarget>,
    incomingInstallerOffer: InstallerPushOffer?,
    installerProgress: InstallerPushProgress?,
    installerSendState: InstallerSendState,
    showProjectDialog: Boolean,
    projectDirectionDraft: String,
    onChangeProjectDirection: (String) -> Unit,
    onSelectProjectTabDisplay: () -> Unit,
    onShowAndroidSecondOnlyConfirm: () -> Unit,
    onDismissProjectDialog: () -> Unit,
    showAndroidSecondOnlyConfirm: Boolean,
    onDismissAndroidSecondOnlyConfirm: () -> Unit,
    pendingHostSecondOnly: String?,
    pendingAndroidWakePrompt: Pair<DiscoveredHost, Pair<Boolean, String>>?,
    onDismissPendingAndroidWakePrompt: () -> Unit,
    usbConnectPrompt: UsbConnectPromptState?,
    showSendInstallerDialog: Boolean,
    onDismissSendInstallerDialog: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onboardingDone: Boolean,
    langPref: String,
    customKeyBindings: Map<String, DuoCustomKeyBinding>,
    learningDpadSlot: String?,
    showLangDialog: Boolean,
    onOpenLangDialog: () -> Unit,
    onDismissLangDialog: () -> Unit,
    syncAllDevicesLang: Boolean,
    onChangeSyncAllDevicesLang: (Boolean) -> Unit
) {
    incomingInstallerOffer?.let { offer ->
        val prog = installerProgress
        val busy = prog?.status == "downloading" || prog?.status == "launching"
        Dialog(onDismissRequest = { if (!busy) client.respondToInstallerOffer(false) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(24.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "YÊU CẦU NHẬN BỘ CÀI ĐẶT DUO",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = DuoColors.Accent
                )
                Text(
                    text = "${offer.fromDeviceName} muốn gửi file cài đặt",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                val sizeTxt = if (offer.sizeBytes > 0L) {
                    " (${String.format(java.util.Locale.US, "%.1f", offer.sizeBytes / 1048576.0)} MB)"
                } else ""
                Text(
                    text = "Thiết bị ${offer.fromDeviceName} (${offer.fromIp}) vừa đánh thức máy bạn và muốn gửi ${offer.fileName}$sizeTxt. Nếu bạn đồng ý, file sẽ được tải trực tiếp và mở trình cài đặt.",
                    fontSize = 12.5.sp,
                    color = DuoColors.InkSecondary
                )

                if (prog != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val label = when (prog.status) {
                            "downloading" -> "Đang tải xuống... ${prog.percent}% (${String.format(java.util.Locale.US, "%.1f", prog.speedMBps)} MB/s)"
                            "launching" -> "Đã tải xong — đang mở trình cài đặt..."
                            "done" -> "✓ Đã mở trình cài đặt!"
                            else -> "Lỗi: ${prog.error}"
                        }
                        Text(text = label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(7.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth((prog.percent / 100f).coerceIn(0f, 1f))
                                    .height(7.dp)
                                    .clip(CircleShape)
                                    .background(if (prog.status == "error") DuoColors.Accent else DuoColors.InkPrimary)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape, enabled = !busy) { client.respondToInstallerOffer(false) }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Từ chối", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape, enabled = !busy) { client.respondToInstallerOffer(true) }
                            .padding(vertical = 11.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val acceptBtnText = when (prog?.status) {
                            "downloading" -> "Đang tải... ${prog.percent.coerceIn(0, 100)}%"
                            "launching" -> "Đang cài đặt..."
                            "done" -> "Mở trình cài đặt"
                            else -> "✓ Đồng ý & Cài đặt"
                        }
                        Text(acceptBtnText, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            }
        }
    }

    if (showProjectDialog) {
        ProjectDialog(
            strings = strings,
            direction = projectDirectionDraft,
            activeMode = state.projectMode,
            connected = state.connected,
            onChangeDirection = onChangeProjectDirection,
            onSelectMode = { mode ->
                client.requestProjectMode(mode, projectDirectionDraft)
                if (projectDirectionDraft == "android_to_win" && mode == "second_only") {
                    onShowAndroidSecondOnlyConfirm()
                } else if (mode !in listOf("source_only", "kvm") && projectDirectionDraft == "win_to_android") {
                    onSelectProjectTabDisplay()
                }
            },
            onDismiss = onDismissProjectDialog
        )
    }

    if (showAndroidSecondOnlyConfirm) {
        Dialog(onDismissRequest = {
            onDismissAndroidSecondOnlyConfirm()
            client.requestProjectMode("duplicate", "android_to_win")
        }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "XÁC NHẬN CHỈ MÀN HÌNH PHỤ",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = DuoColors.Accent
                )
                Text(
                    text = "Màn hình phụ đã hiển thị chưa?",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = "Để tránh tắt màn hình chính khi bên kia chưa lên hình, hãy kiểm tra xem màn hình phụ đã hiện nội dung hay chưa.",
                    fontSize = 12.5.sp,
                    color = DuoColors.InkSecondary
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                onDismissAndroidSecondOnlyConfirm()
                                client.confirmSecondOnlyBlankAndroid(false)
                                client.requestProjectMode("duplicate", "android_to_win")
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Chưa hiện", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape) {
                                onDismissAndroidSecondOnlyConfirm()
                                client.confirmSecondOnlyBlankAndroid(true)
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Đã hiện · Tắt chính", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            }
        }
    }

    pendingHostSecondOnly?.let { clientLabel ->
        Dialog(onDismissRequest = { client.confirmHostSecondOnlyBlank(false) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "CHỈ MÀN HÌNH PHỤ (ANDROID HOST)",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = DuoColors.Accent
                )
                Text(
                    text = "Màn hình phụ $clientLabel đã hiển thị chưa?",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = "Màn hình chính sẽ chỉ tắt tối sau khi bạn xác nhận $clientLabel đã hiện hình ổn định. Chạm bất kỳ để bật sáng lại.",
                    fontSize = 12.5.sp,
                    color = DuoColors.InkSecondary
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { client.confirmHostSecondOnlyBlank(false) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Chưa hiện", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape) { client.confirmHostSecondOnlyBlank(true) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Đã hiện · Tắt chính", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            }
        }
    }

    pendingAndroidWakePrompt?.let { (hostTarget, probed) ->
        val installed = probed.first
        val remoteVer = probed.second
        val label = hostTarget.name.ifBlank { hostTarget.ip }
        Dialog(onDismissRequest = onDismissPendingAndroidWakePrompt) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = if (!installed) "THIẾT BỊ CHƯA CÀI DUO" else "CẬP NHẬT PHIÊN BẢN MỚI",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                    color = DuoColors.Accent
                )
                Text(
                    text = if (!installed) "Gửi file cài đặt DUO tới $label?" else "Gửi bản v${AppUpdater.CURRENT_VERSION} tới $label?",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
                Text(
                    text = if (!installed) {
                        "Thiết bị $label (${hostTarget.ip}) chưa cài DUO. Bạn có muốn gửi file cài đặt (.apk / .exe) sang máy đó không?"
                    } else {
                        "Thiết bị $label đang dùng bản ${if (remoteVer.isNotBlank()) "v$remoteVer" else "cũ"} (bản mới là v${AppUpdater.CURRENT_VERSION}). Gửi file cập nhật mới hơn?"
                    },
                    fontSize = 12.5.sp,
                    color = DuoColors.InkSecondary
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { onDismissPendingAndroidWakePrompt() }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Không gửi", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape) {
                                onDismissPendingAndroidWakePrompt()
                                client.wakeWindowsHost(hostTarget, pushInstaller = true)
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("✓ Gửi file cài đặt", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            }
        }
    }

    usbConnectPrompt?.let { usbPrompt ->
        Dialog(onDismissRequest = { client.respondUsbConnectPrompt(false) }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "KẾT NỐI USB / TYPE-C",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = DuoColors.Accent
                )
                Text(
                    text = "${usbPrompt.hostName} vừa cắm kết nối qua USB / Type-C. Bạn có muốn kết nối DUO không?",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) { client.respondUsbConnectPrompt(false) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Từ chối", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .background(DuoColors.Accent)
                            .duoInteractive(CircleShape) { client.respondUsbConnectPrompt(accepted = true, claimHost = true) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("Tôi là Host", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                    }
                }
            }
        }
    }

    if (showSendInstallerDialog) {
        SendInstallerDialog(
            client = client,
            discoveredHosts = discovered,
            btTargets = bluetoothTargets,
            sendState = installerSendState,
            onRequestBtPermission = onRequestRuntimePermissions,
            onDismiss = onDismissSendInstallerDialog
        )
    }

    if (!onboardingDone) {
        OnboardingOverlay(
            strings = strings,
            langPref = langPref,
            customKeys = customKeyBindings,
            learningSlot = learningDpadSlot,
            onStartLearnDpad = { slot -> client.startLearnDpadKey(slot) },
            onAssignPreset = { slot, kind, action, label -> client.assignCustomKeyPreset(slot, kind, action, label) },
            onLearnKeyCode = { code -> client.consumeLearningDpadKey(code) },
            onOpenLanguagePicker = onOpenLangDialog,
            onDismiss = { client.prefsStore.markOnboardingDone() }
        )
    }

    if (showLangDialog) {
        Dialog(onDismissRequest = onDismissLangDialog) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(DuoColors.Surface)
                    .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = strings.languageTitle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )

                DUO_LANG_OPTIONS.forEach { opt ->
                    val selected = langPref == opt.code
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) DuoColors.InkPrimary else DuoColors.Canvas)
                            .border(1.dp, if (selected) DuoColors.InkPrimary else DuoColors.Hairline, RoundedCornerShape(12.dp))
                            .duoInteractive(RoundedCornerShape(12.dp)) {
                                client.setLanguage(opt.code, syncAllDevices = syncAllDevicesLang)
                                onDismissLangDialog()
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = opt.nativeLabel,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) DuoColors.Surface else DuoColors.InkPrimary
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = opt.shortLabel,
                                fontSize = 11.sp,
                                color = if (selected) Color(0xFFBDBAB4) else DuoColors.InkMuted
                            )
                            if (selected) {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = DuoColors.Accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .duoInteractive(RoundedCornerShape(12.dp)) { onChangeSyncAllDevicesLang(!syncAllDevicesLang) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = syncAllDevicesLang,
                        onCheckedChange = onChangeSyncAllDevicesLang,
                        colors = CheckboxDefaults.colors(checkedColor = DuoColors.Accent)
                    )
                    Text(
                        text = strings.syncAllDevices,
                        fontSize = 12.sp,
                        color = DuoColors.InkSecondary
                    )
                }
            }
        }
    }
}

/**
 * Fullscreen 5.0s DUO Cinematic Intro Overlay on secondary Android devices:
 * - 0.0s -> 3.0s: Crisp 1080p DUO smoke & logo animation at full clarity (instant pre-warmed MediaPlayer start!)
 * - 3.0s -> 5.0s: 2.0s pure GPU-composited dissolve & scale-focus reveal into the sharp main screen underneath
 *   (zero per-frame RenderEffect blur shader stalls so even the VERY FIRST playback runs at locked 60fps!).
 */
@Composable
private fun DuoSecondaryIntroOverlay(overlay: ModeLoadingOverlayState) {
    val ctx = LocalContext.current
    val overlayAlpha by animateFloatAsState(
        targetValue = if (overlay.fadingOut) 0f else 1f,
        animationSpec = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
        label = "duoIntroFadeOut"
    )
    val introScale by animateFloatAsState(
        targetValue = if (overlay.fadingOut) 1.038f else 1.0f,
        animationSpec = tween(durationMillis = 2000, easing = FastOutSlowInEasing),
        label = "duoIntroScale"
    )
    val mpHolder = remember(overlay.startedAtMs) { arrayOfNulls<MediaPlayer>(1) }

    DisposableEffect(overlay.startedAtMs) {
        onDispose {
            runCatching {
                mpHolder[0]?.stop()
                mpHolder[0]?.release()
            }
            mpHolder[0] = null
            // Quietly pre-warm the next standby MediaPlayer in background for instant future Intro playbacks
            com.duo.remote.media.IntroPreloader.warmUp(ctx, delayMs = 800L)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = overlayAlpha }
            .background(Color(0xFF050507)),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = introScale
                    scaleY = introScale
                },
            factory = { viewCtx ->
                TextureView(viewCtx).apply {
                    val tvRef = this
                    isOpaque = true
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        private var surfaceObj: Surface? = null

                        private fun applyContainMatrix(tv: TextureView, vw: Int, vh: Int, vidW: Int, vidH: Int) {
                            if (vw <= 0 || vh <= 0 || vidW <= 0 || vidH <= 0) return
                            val viewRatio = vw.toFloat() / vh.toFloat()
                            val videoRatio = vidW.toFloat() / vidH.toFloat()
                            var sx = 1f
                            var sy = 1f
                            if (videoRatio > viewRatio) {
                                sy = viewRatio / videoRatio
                            } else {
                                sx = videoRatio / viewRatio
                            }
                            val m = Matrix()
                            m.setScale(sx, sy, vw / 2f, vh / 2f)
                            tv.setTransform(m)
                        }

                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                            runCatching {
                                val s = Surface(st)
                                surfaceObj = s
                                val hot = com.duo.remote.media.IntroPreloader.takePreparedPlayer()
                                if (hot != null) {
                                    // Hot pre-warmed MediaPlayer: instant <2ms frame-1 playback with ZERO cold codec lag!
                                    hot.setSurface(s)
                                    hot.setOnVideoSizeChangedListener { _, vidW, vidH ->
                                        applyContainMatrix(tvRef, tvRef.width, tvRef.height, vidW, vidH)
                                    }
                                    applyContainMatrix(tvRef, tvRef.width, tvRef.height, hot.videoWidth, hot.videoHeight)
                                    hot.start()
                                    mpHolder[0] = hot
                                } else {
                                    // Direct zero-IPC AssetFileDescriptor fallback if triggered immediately on app launch
                                    val fallbackMp = com.duo.remote.media.IntroPreloader.createDirectAsyncPlayer(
                                        context = ctx,
                                        onVideoSize = { vidW, vidH ->
                                            applyContainMatrix(tvRef, tvRef.width, tvRef.height, vidW, vidH)
                                        },
                                        onPreparedReady = { player ->
                                            applyContainMatrix(tvRef, tvRef.width, tvRef.height, player.videoWidth, player.videoHeight)
                                            player.start()
                                        }
                                    )
                                    fallbackMp?.setSurface(s)
                                    mpHolder[0] = fallbackMp
                                }
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                            val mp = mpHolder[0]
                            if (mp != null) {
                                runCatching { applyContainMatrix(tvRef, w, h, mp.videoWidth, mp.videoHeight) }
                            }
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            runCatching {
                                mpHolder[0]?.stop()
                                mpHolder[0]?.release()
                            }
                            mpHolder[0] = null
                            runCatching { surfaceObj?.release() }
                            surfaceObj = null
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        )

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 26.dp, start = 16.dp, end = 16.dp)
                .clip(CircleShape)
                .background(Color(0xB80B0B0E))
                .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), CircleShape)
                .padding(horizontal = 14.dp, vertical = 6.dp)
        ) {
            Text(
                text = "#${overlay.displaySlot} · ${overlay.deviceName} · ${overlay.modeLabel}",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFE6E2DA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Automatically checks GitHub Releases for a newer DUO version (on network recovery, app resume,
 * and every 15 minutes while open) and immediately presents an in-app Update Notification dialog
 * the moment a new version is detected (without interrupting active remote-control streaming).
 */
@Composable
fun DuoAutoUpdatePromptHost(
    client: DuoClient,
    state: DuoUiState,
    showSettingsDialog: Boolean,
    hasIncomingInstallerOffer: Boolean,
    updateInfo: AppUpdateInfo?,
    onUpdateInfo: (AppUpdateInfo?) -> Unit,
    updateStatusText: String,
    onUpdateStatusText: (String) -> Unit,
    downloadingUpdate: Boolean,
    onDownloadingUpdate: (Boolean) -> Unit
) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val hasExternalNetwork by client.hasExternalNetwork.collectAsState()
    val updaterPct by client.appUpdater.downloadProgressPct.collectAsState()
    val updaterBusy by client.appUpdater.isDownloading.collectAsState()
    val isDownloadingNow = downloadingUpdate || updaterBusy

    var dismissedVersion by remember { mutableStateOf("") }
    var lastCheckMs by remember { mutableStateOf(0L) }

    val runQuietCheck: (Long) -> Unit = { minIntervalMs ->
        val now = System.currentTimeMillis()
        if (hasExternalNetwork && !isDownloadingNow && now - lastCheckMs >= minIntervalMs) {
            lastCheckMs = now
            scope.launch {
                val info = client.appUpdater.checkForUpdate()
                if (info.error == null || info.updateAvailable) {
                    onUpdateInfo(info)
                }
            }
        }
    }

    // Immediate check whenever external network comes online (if startup check hasn't succeeded yet)
    // + periodic 15-minute check while app stays open
    LaunchedEffect(hasExternalNetwork) {
        if (!hasExternalNetwork) return@LaunchedEffect
        kotlinx.coroutines.delay(1500L)
        if (updateInfo == null || updateInfo.error != null) {
            runQuietCheck(15_000L)
        }
        while (true) {
            kotlinx.coroutines.delay(15 * 60_000L)
            runQuietCheck(14 * 60_000L)
        }
    }

    // Re-check when returning to DUO from background (throttled to at most once every 3 minutes)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, hasExternalNetwork) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                runQuietCheck(3 * 60_000L)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val latestVer = updateInfo?.latestVersion?.trim().orEmpty()
    val shouldShowPrompt = updateInfo?.updateAvailable == true &&
        latestVer.isNotBlank() &&
        dismissedVersion != latestVer &&
        !showSettingsDialog &&
        !hasIncomingInstallerOffer &&
        !state.streamActive

    if (!shouldShowPrompt) return

    val apkUrl = updateInfo?.apkDownloadUrl.orEmpty()
    var savedUpdatePct by remember(apkUrl) { mutableStateOf(0) }
    LaunchedEffect(apkUrl, isDownloadingNow) {
        savedUpdatePct = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            client.appUpdater.getResumableProgressPct(apkUrl)
        }
    }

    Dialog(
        onDismissRequest = { dismissedVersion = latestVer },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Surface)
                .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(24.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(DuoColors.Accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.InstallMobile,
                            contentDescription = null,
                            tint = DuoColors.OnAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "CẬP NHẬT MỚI",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = DuoColors.Accent
                        )
                        Text(
                            text = "Có phiên bản mới DUO v$latestVer",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = DuoColors.InkPrimary
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { dismissedVersion = latestVer },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "Đóng",
                        tint = DuoColors.InkPrimary,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            Text(
                text = "Phiên bản hiện tại v${updateInfo?.currentVersion ?: AppUpdater.CURRENT_VERSION} → v$latestVer đã sẵn sàng cài đặt.",
                fontSize = 12.5.sp,
                color = DuoColors.InkSecondary
            )

            val notes = updateInfo?.releaseNotes?.trim().orEmpty()
            if (notes.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 120.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(10.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = notes,
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = DuoColors.InkSecondary
                    )
                }
            }

            if (isDownloadingNow || updateStatusText.isNotBlank()) {
                val livePct = if (updaterPct > 0) updaterPct else savedUpdatePct
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = updateStatusText.ifBlank { "Đang tải v$latestVer · ${livePct.coerceIn(0, 100)}%" },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.Accent
                    )
                    if (isDownloadingNow) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth((livePct / 100f).coerceIn(0f, 1f))
                                    .height(6.dp)
                                    .clip(CircleShape)
                                    .background(DuoColors.Accent)
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = { dismissedVersion = latestVer },
                    modifier = Modifier
                        .weight(0.85f)
                        .height(42.dp)
                        .duoFocusRing(CircleShape),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, DuoColors.Hairline),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuoColors.Canvas,
                        contentColor = DuoColors.InkPrimary
                    )
                ) {
                    Text(
                        text = if (isDownloadingNow) "Thu gọn" else "Để sau",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary
                    )
                }
                Button(
                    onClick = {
                        if (isDownloadingNow) return@Button
                        if (apkUrl.isBlank()) {
                            val html = updateInfo?.htmlUrl.orEmpty()
                            if (html.isNotBlank()) {
                                runCatching {
                                    ctx.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(html)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    )
                                }
                            }
                            return@Button
                        }
                        scope.launch {
                            onDownloadingUpdate(true)
                            onUpdateStatusText(
                                if (savedUpdatePct > 0) "Đang tải tiếp v$latestVer từ $savedUpdatePct%..."
                                else "Đang tải v$latestVer · 0%"
                            )
                            val res = client.appUpdater.downloadAndInstallApk(
                                apkUrl = apkUrl,
                                onProgress = { pct -> onUpdateStatusText("Đang tải v$latestVer · $pct%") },
                                onStatus = { msg -> onUpdateStatusText(msg) },
                                targetVersion = latestVer
                            )
                            onDownloadingUpdate(false)
                            if (res.isSuccess) {
                                onUpdateStatusText("Đã tải xong v$latestVer — đang mở trình cài đặt DUO")
                                dismissedVersion = latestVer
                            } else {
                                onUpdateStatusText(res.exceptionOrNull()?.message ?: "Lỗi tải cập nhật")
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1.35f)
                        .height(42.dp)
                        .duoFocusRing(CircleShape, Color.White),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuoColors.Accent,
                        contentColor = DuoColors.OnAccent
                    )
                ) {
                    val livePct = if (updaterPct > 0) updaterPct else savedUpdatePct
                    Text(
                        text = when {
                            isDownloadingNow -> "Đang tải... ${livePct.coerceIn(0, 100)}%"
                            savedUpdatePct > 0 -> "Tiếp tục ($savedUpdatePct%)"
                            else -> "Cập nhật ngay"
                        },
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.OnAccent
                    )
                }
            }
        }
    }
}
