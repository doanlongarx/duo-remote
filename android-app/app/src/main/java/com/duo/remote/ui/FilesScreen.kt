package com.duo.remote.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.core.AppPackageManager
import com.duo.remote.core.ScannedStoragePackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.AppInstallQueue
import com.duo.remote.core.AppPackageClassifier
import com.duo.remote.core.AppPackageFormat
import com.duo.remote.core.BluetoothScanTarget
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.DuoUiState
import com.duo.remote.core.InstalledAppItem
import com.duo.remote.core.TransferRecord
import kotlinx.coroutines.launch

private data class DuoFileTarget(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val os: String
)

private fun getFileExtType(name: String): String {
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1) name.substring(dot + 1).lowercase() else ""
}

private fun formatFileBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0)
    if (bytes < 1024L * 1024L * 1024L) return String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilesScreen(
    strings: DuoAndroidStrings,
    state: DuoUiState,
    transfers: List<TransferRecord>,
    discoveredHosts: List<DiscoveredHost> = emptyList(),
    btTargets: List<BluetoothScanTarget> = emptyList(),
    downloadLocationLabel: String = "Download/DUO",
    hasCustomDownloadFolder: Boolean = false,
    contentEntryFocus: FocusRequester = remember { FocusRequester() },
    onPickFilesToSend: () -> Unit,
    onSendFilesToDuoTargets: (List<Pair<String, Int>>) -> Unit = {},
    onSendAppsToDuoTargets: (
        apps: List<InstalledAppItem>,
        format: AppPackageFormat,
        targets: List<Pair<String, Int>>,
        onStatus: (String) -> Unit,
        onDone: () -> Unit
    ) -> Unit = { _, _, _, _, done -> done() },
    onScanBluetooth: () -> Unit = {},
    onPickFilesBluetooth: (btMac: String, preferQuickShare: Boolean) -> Unit = { _, _ -> },
    onOpenSendInstaller: () -> Unit = {},
    onPickStorageFolder: () -> Unit = {},
    onResetStorageFolder: () -> Unit = {},
    onOpenTransfer: (TransferRecord) -> String = { "" },
    onInstallAppsBatch: (List<TransferRecord>) -> String = { "" },
    onPickPackagesFromStorage: () -> Unit = {},
    onScanFolderForPackages: ((Uri) -> Unit) -> Unit = {},
    onInstallPackageUrisBatch: (List<Uri>) -> String = { "" },
    onShareTransfer: (TransferRecord) -> String = { "" },
    onResumeTransfer: (String) -> Unit = {},
    onDeleteTransfers: (List<String>) -> Unit = {},
    onClearAllTransfers: () -> Unit = {}
) {
    var selectedTransferId by remember { mutableStateOf<String?>(null) }
    var selectionNote by remember { mutableStateOf("") }
    var selectionMode by remember { mutableStateOf(false) }
    var slideSelectArmed by remember { mutableStateOf(false) }
    var slideAnchorIdx by remember { mutableIntStateOf(-1) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var checkedInstallOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    val checkedInstallIds = remember(checkedInstallOrder) { checkedInstallOrder.toSet() }
    val installQueueState by AppInstallQueue.state.collectAsState()
    var selectedTargetIps by remember { mutableStateOf<Set<String>>(emptySet()) }
    var showSendAppDialog by remember { mutableStateOf(false) }
    var showFolderPackagesDialog by remember { mutableStateOf(false) }
    var scanningFolder by remember { mutableStateOf(false) }
    var scannedFolderLabel by remember { mutableStateOf("") }
    var scannedPackages by remember { mutableStateOf<List<ScannedStoragePackage>>(emptyList()) }
    var checkedScannedOrder by remember { mutableStateOf<List<String>>(emptyList()) }
    val ctx = LocalContext.current
    var sortBy by remember { mutableStateOf("date") } // name | date | type | size
    var sortAsc by remember { mutableStateOf(false) }

    val sortedTransfers = remember(transfers, sortBy, sortAsc) {
        val cmp = when (sortBy) {
            "name" -> compareBy<TransferRecord> { it.name.lowercase() }
            "type" -> compareBy<TransferRecord>({ getFileExtType(it.name) }, { it.name.lowercase() })
            "size" -> compareBy<TransferRecord>({ it.size }, { it.name.lowercase() })
            else -> compareBy<TransferRecord>({ it.modifiedAt }, { it.name.lowercase() })
        }
        if (sortAsc) transfers.sortedWith(cmp) else transfers.sortedWith(cmp.reversed())
    }

    val installableApps = remember(sortedTransfers) {
        sortedTransfers.filter { rec ->
            val fmt = AppPackageClassifier.detectFormatByFileName(rec.name)
            rec.status == "done" && fmt != null
        }
    }
    LaunchedEffect(installableApps) {
        val validIds = installableApps.map { it.id }.toSet()
        checkedInstallOrder = checkedInstallOrder.filter { it in validIds }
    }

    val duoTargets = remember(state.connected, state.hostIp, state.hostPort, state.hostName, state.remoteOs, discoveredHosts) {
        val map = LinkedHashMap<String, DuoFileTarget>()
        if (state.connected && state.hostIp.isNotBlank()) {
            map[state.hostIp] = DuoFileTarget(
                id = state.remoteDeviceId.ifBlank { state.hostIp },
                name = state.hostName,
                ip = state.hostIp,
                port = state.hostPort,
                os = state.remoteOs
            )
        }
        discoveredHosts.filter { it.online && it.duoInstalled && it.ip.isNotBlank() }.forEach { h ->
            if (!map.containsKey(h.ip)) {
                val p = if (h.port > 0) h.port else if (h.os == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT
                map[h.ip] = DuoFileTarget(h.peerId.ifBlank { h.ip }, h.name, h.ip, p, h.os)
            }
        }
        map.values.toList()
    }

    val firstTransferFocus = remember { FocusRequester() }
    val toolbarFocus = remember { FocusRequester() }
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val uiScope = rememberCoroutineScope()

    val exitSelectionMode = {
        selectionMode = false
        slideSelectArmed = false
        slideAnchorIdx = -1
        selectedIds = emptySet()
    }

    val applySweepSelection = { targetIdx: Int ->
        val anchor = slideAnchorIdx.coerceIn(0, sortedTransfers.lastIndex.coerceAtLeast(0))
        val lo = minOf(anchor, targetIdx)
        val hi = maxOf(anchor, targetIdx)
        val rangeIds = (lo..hi).mapNotNull { sortedTransfers.getOrNull(it)?.id }
        selectedIds = selectedIds + rangeIds
        selectionNote = "Đã quét chọn ${selectedIds.size} tệp (↑/↓ để trượt thêm · OK chốt)"
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val metrics = computeLayoutMetrics(maxWidth, maxHeight)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = metrics.horizontalPad, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorialKicker("Bidirectional File Bridge")
                    DualWeightHeadline(
                        if (metrics.isWide) {
                            listOf("Instant " to false, "Transfer " to true, "No " to false, "Limits" to true)
                        } else {
                            listOf("Instant " to false, "Transfer\n" to true, "No " to false, "Limits" to true)
                        },
                        fontSizeSp = metrics.headlineSizeSp
                    )
                }
                EditorialIndexRule("03", "04")
            }

            val handleSendFilesClick = {
                val checked = duoTargets.filter { selectedTargetIps.contains(it.ip) }
                if (checked.isNotEmpty()) {
                    onSendFilesToDuoTargets(checked.map { it.ip to it.port })
                } else if (duoTargets.isNotEmpty()) {
                    onSendFilesToDuoTargets(listOf(duoTargets.first().ip to duoTargets.first().port))
                } else {
                    selectionNote = "Chưa có thiết bị DUO — dùng Bluetooth/Quick Share hoặc kết nối mục 01"
                }
            }

            val sendCard: @Composable (Modifier) -> Unit = { mod ->
                    val sendCardScroll = if (metrics.isWide) Modifier.verticalScroll(rememberScrollState()) else Modifier
                    Column(
                    modifier = mod
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(if (metrics.isWide) 16.dp else 14.dp)
                        .then(sendCardScroll),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Focusable Upload Logo for D-Pad -> pressing OK opens device folder/file picker!
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .focusRequester(contentEntryFocus)
                            .clip(CircleShape)
                            .background(if (state.connected) DuoColors.InkPrimary else DuoColors.Subtle)
                            .focusProperties {
                                if (transfers.isNotEmpty()) {
                                    if (metrics.isWide) right = firstTransferFocus
                                }
                            }
                            .duoInteractive(CircleShape) { handleSendFilesClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.UploadFile,
                            contentDescription = strings.selectFilesToSend,
                            tint = if (state.connected) DuoColors.OnInkPrimary else DuoColors.InkPrimary,
                            modifier = Modifier.size(25.dp)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(strings.sendFilesToWin, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    Text(
                        text = "Chọn logo hoặc nút dưới để duyệt thư mục & gửi tệp.",
                        fontSize = 11.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Spacer(Modifier.height(4.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = handleSendFilesClick,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (state.connected) DuoColors.InkPrimary else Color(0xFF3A3A40),
                                contentColor = if (state.connected) DuoColors.OnInkPrimary else Color.White
                            ),
                            modifier = Modifier
                                .height(40.dp)
                                .focusProperties {
                                    if (transfers.isNotEmpty()) {
                                        if (metrics.isWide) right = firstTransferFocus
                                    }
                                }
                                .duoFocusRing(CircleShape)
                        ) {
                            Text(
                                text = if (selectedTargetIps.isNotEmpty()) "Gửi tới ${selectedTargetIps.size} máy DUO" else strings.selectFilesToSend,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (state.connected) DuoColors.OnInkPrimary else Color.White
                            )
                        }
                        Button(
                            onClick = {
                                if (duoTargets.isEmpty()) {
                                    selectionNote = "Chưa có thiết bị DUO — kết nối ở mục 01 trước khi gửi App"
                                } else {
                                    showSendAppDialog = true
                                }
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = DuoColors.Accent,
                                contentColor = DuoColors.OnAccent
                            ),
                            modifier = Modifier
                                .height(40.dp)
                                .duoFocusRing(CircleShape)
                        ) {
                            Icon(Icons.Rounded.Android, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "Gửi App",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.OnAccent
                            )
                        }
                    }
                    // System Package Installer entry points: install APK / APKS / XAPK / APKM / AAB directly from any phone folder/storage
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF1F1F26))
                                .border(1.dp, DuoColors.Accent, CircleShape)
                                .duoInteractive(CircleShape) { onPickPackagesFromStorage() }
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.InstallMobile, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Cài gói APK · APKS · XAPK · AAB",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.InkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF1F1F26))
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) {
                                    onScanFolderForPackages { treeUri ->
                                        val seg = treeUri.lastPathSegment?.substringAfter(':', treeUri.lastPathSegment ?: "")?.trim().orEmpty()
                                        scannedFolderLabel = seg.ifBlank { "Thư mục đã chọn" }
                                        scannedPackages = emptyList()
                                        checkedScannedOrder = emptyList()
                                        scanningFolder = true
                                        showFolderPackagesDialog = true
                                        uiScope.launch {
                                            val found = withContext(Dispatchers.IO) {
                                                AppPackageManager.scanDirectoryTreeForPackages(ctx, treeUri)
                                            }
                                            scannedPackages = found
                                            scanningFolder = false
                                        }
                                    }
                                }
                                .padding(horizontal = 11.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Quét thư mục cài App",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.InkPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .focusProperties {
                                    if (transfers.isNotEmpty()) {
                                        if (metrics.isWide) right = firstTransferFocus
                                        else down = firstTransferFocus
                                    }
                                }
                                .duoInteractive(CircleShape) { onPickStorageFolder() }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                            Text(
                                text = "Lưu vào: $downloadLocationLabel (Đổi)",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = DuoColors.InkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (hasCustomDownloadFolder) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { onResetStorageFolder() }
                                    .padding(horizontal = 9.dp, vertical = 7.dp)
                            ) {
                                Text("Mặc định", fontSize = 10.5.sp, color = DuoColors.InkSecondary)
                            }
                        }
                    }

                    // Device list with DUO (single or batch multi-send) + Bluetooth / Non-DUO options
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(DuoColors.Canvas)
                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Thiết bị có DUO (${duoTargets.size})",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = DuoColors.InkSecondary
                            )
                            if (duoTargets.size > 1) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(DuoColors.Surface)
                                        .border(1.dp, DuoColors.Hairline, CircleShape)
                                        .duoInteractive(CircleShape) {
                                            selectedTargetIps = if (selectedTargetIps.size >= duoTargets.size) emptySet()
                                            else duoTargets.map { it.ip }.toSet()
                                        }
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        if (selectedTargetIps.size >= duoTargets.size) "Bỏ chọn hết" else "Chọn tất cả",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DuoColors.InkPrimary
                                    )
                                }
                            }
                        }

                        duoTargets.forEach { target ->
                            val checked = selectedTargetIps.contains(target.ip)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (checked) (if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF4EE)) else DuoColors.Surface)
                                    .border(
                                        1.dp,
                                        if (checked) DuoColors.Accent else DuoColors.Hairline,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .duoInteractive(RoundedCornerShape(10.dp)) {
                                        selectedTargetIps = if (checked) selectedTargetIps - target.ip else selectedTargetIps + target.ip
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (checked) DuoColors.Accent else DuoColors.Canvas)
                                            .border(1.dp, if (checked) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(4.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(11.dp))
                                    }
                                    Icon(
                                        if (target.os == "windows") Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                        contentDescription = null,
                                        tint = if (target.os == "windows") DuoColors.InkPrimary else DuoColors.Accent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Column {
                                        Text(target.name, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(target.ip, fontSize = 9.5.sp, color = DuoColors.InkMuted)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(DuoColors.InkPrimary)
                                        .duoInteractive(CircleShape) {
                                            onSendFilesToDuoTargets(listOf(target.ip to target.port))
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text("Gửi", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnInkPrimary)
                                }
                            }
                        }

                        // Non-DUO / Bluetooth fallback row
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { onPickFilesBluetooth("", false) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Bluetooth, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(12.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Bluetooth", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary, maxLines = 1, softWrap = false)
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(DuoColors.Accent)
                                    .duoInteractive(CircleShape) { onOpenSendInstaller() }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(11.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Gửi cài DUO", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent, maxLines = 1, softWrap = false)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { onScanBluetooth() }
                                    .padding(horizontal = 7.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Quét Bluetooth", tint = DuoColors.InkPrimary, modifier = Modifier.size(13.dp))
                            }
                        }

                        if (btTargets.isNotEmpty()) {
                            val readyBtFiles = btTargets.filter { it.ready }
                            val waitingBtFiles = btTargets.filter { !it.ready }
                            var showWaitingBtFiles by remember { mutableStateOf(false) }

                            readyBtFiles.take(4).forEach { bt ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF5EF))
                                        .border(1.25.dp, DuoColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("${bt.name} · Sẵn sàng", fontSize = 10.5.sp, color = DuoColors.Accent, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(DuoColors.Accent)
                                            .duoInteractive(CircleShape) { onPickFilesBluetooth(bt.address, false) }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text("BT Tệp", fontSize = 10.sp, color = DuoColors.OnAccent, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            if (waitingBtFiles.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (DuoColors.isDark) Color(0xFF232329) else Color(0xFFF2F1EE))
                                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(10.dp))
                                        .duoInteractive(RoundedCornerShape(10.dp)) { showWaitingBtFiles = !showWaitingBtFiles }
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Danh sách chờ BT (${waitingBtFiles.size})", fontSize = 10.sp, color = DuoColors.InkSecondary, fontWeight = FontWeight.SemiBold)
                                    Text(if (showWaitingBtFiles) "Thu gọn" else "Mở xem", fontSize = 9.5.sp, color = DuoColors.InkMuted)
                                }
                                if (showWaitingBtFiles) {
                                    waitingBtFiles.take(6).forEach { bt ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (DuoColors.isDark) Color(0xFF28282E) else Color(0xFFECEAE5))
                                                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(10.dp))
                                                .padding(horizontal = 8.dp, vertical = 5.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("${bt.name} (${bt.address})", fontSize = 10.sp, color = DuoColors.InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                            Spacer(Modifier.width(6.dp))
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF8E8A82))
                                                    .duoInteractive(CircleShape) { onPickFilesBluetooth(bt.address, false) }
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            ) {
                                                Text("BT Tệp", fontSize = 10.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val listCard: @Composable (Modifier) -> Unit = { mod ->
                Column(
                    modifier = mod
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
                        Column(modifier = Modifier.weight(1f)) {
                            Text(strings.transferActivity, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            val subtitle = selectionNote.ifBlank {
                                if (transfers.isNotEmpty()) "OK: Mở tệp · Giữ OK: Hiện ✕ & trượt ↑/↓ chọn xóa nhiều tệp" else ""
                            }
                            if (subtitle.isNotBlank()) {
                                Text(
                                    text = subtitle,
                                    fontSize = 10.5.sp,
                                    color = if (selectionMode || selectionNote.isNotBlank()) DuoColors.Accent else DuoColors.InkMuted,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Text("${transfers.size}", fontSize = 11.5.sp, color = DuoColors.InkMuted)
                    }

                    // Sort pills: Name, Date modified, Type, Size
                    if (transfers.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                "name" to "Name",
                                "date" to "Date modified",
                                "type" to "Type",
                                "size" to "Size"
                            ).forEach { (key, label) ->
                                val active = sortBy == key
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(if (active) DuoColors.Accent else DuoColors.Canvas)
                                        .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                        .duoInteractive(CircleShape) {
                                            if (sortBy == key) {
                                                sortAsc = !sortAsc
                                            } else {
                                                sortBy = key
                                                sortAsc = (key == "name" || key == "type")
                                            }
                                        }
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(
                                        label,
                                        fontSize = 10.5.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                        color = if (active) DuoColors.OnAccent else DuoColors.InkSecondary
                                    )
                                    if (active) {
                                        Icon(
                                            if (sortAsc) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                            contentDescription = null,
                                            tint = DuoColors.OnAccent,
                                            modifier = Modifier.size(10.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Batch App Install Toolbar (shown when installable APK/APKS/XAPK/APKM files exist in history, queue is active, or apps just finished installing)
                    val completedApps = installQueueState.installedApps
                    if (!selectionMode && (installableApps.isNotEmpty() || installQueueState.active || completedApps.isNotEmpty())) {
                        val ctxForLaunch = LocalContext.current
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF4EE))
                                .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!installQueueState.active && completedApps.isNotEmpty()) {
                                FilesInstalledAppsCompleteRow(
                                    completedApps = completedApps,
                                    onOpenApp = { pkg ->
                                        AppPackageManager.launchInstalledApp(ctxForLaunch, pkg)
                                    },
                                    onDismiss = { AppInstallQueue.clearCompleted() }
                                )
                            }
                            if (installQueueState.active || installableApps.isNotEmpty()) {
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    if (installQueueState.active) {
                                        Text(
                                            text = installQueueState.lastMessage.ifBlank {
                                                "Đang cài ${installQueueState.currentIndex}/${installQueueState.total}: ${installQueueState.currentName}"
                                            },
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = DuoColors.Accent,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(DuoColors.Surface)
                                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                                .duoInteractive(CircleShape) { AppInstallQueue.cancel() }
                                                .padding(horizontal = 10.dp, vertical = 5.dp)
                                        ) {
                                            Text("Hủy hàng chờ", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                                        }
                                    } else {
                                        val allAppsChecked = installableApps.isNotEmpty() && checkedInstallIds.size == installableApps.size
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(DuoColors.Surface)
                                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                                .duoInteractive(CircleShape) {
                                                    checkedInstallOrder = if (allAppsChecked) emptyList()
                                                    else installableApps.map { it.id }
                                                }
                                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                if (allAppsChecked) "Bỏ chọn app" else "Chọn tất cả app (${installableApps.size})",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = DuoColors.InkPrimary
                                            )
                                        }
                                        Row(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (checkedInstallIds.isNotEmpty()) DuoColors.Accent else DuoColors.Hairline)
                                                .duoInteractive(CircleShape, enabled = checkedInstallIds.isNotEmpty()) {
                                                    val byId = sortedTransfers.associateBy { it.id }
                                                    val ordered = checkedInstallOrder.mapNotNull { byId[it] }
                                                    if (ordered.isNotEmpty()) {
                                                        selectionNote = onInstallAppsBatch(ordered)
                                                        checkedInstallOrder = emptyList()
                                                    }
                                                }
                                                .padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(
                                                Icons.Rounded.InstallMobile,
                                                contentDescription = null,
                                                tint = if (checkedInstallIds.isNotEmpty()) DuoColors.OnAccent else DuoColors.InkMuted,
                                                modifier = Modifier.size(13.dp)
                                            )
                                            Text(
                                                text = if (checkedInstallIds.isNotEmpty()) "Cài đặt ứng dụng (${checkedInstallIds.size})" else "Cài đặt ứng dụng",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (checkedInstallIds.isNotEmpty()) DuoColors.OnAccent else DuoColors.InkMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Multi-Select / Delete Toolbar (shown on Hold-OK or when files exist & selectionMode active)
                    if (selectionMode && transfers.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF4EE))
                                .border(1.dp, DuoColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val allSelected = selectedIds.size >= transfers.size
                            Box(
                                modifier = Modifier
                                    .focusRequester(toolbarFocus)
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        slideSelectArmed = false
                                        selectedIds = if (allSelected) emptySet() else transfers.map { it.id }.toSet()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(if (allSelected) "Bỏ chọn hết" else "Chọn tất cả", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selectedIds.isNotEmpty()) DuoColors.Accent else DuoColors.Hairline)
                                    .duoInteractive(CircleShape, enabled = selectedIds.isNotEmpty()) {
                                        val toDel = selectedIds.toList()
                                        exitSelectionMode()
                                        onDeleteTransfers(toDel)
                                        selectionNote = "Đã xóa ${toDel.size} tệp"
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "Xóa đã chọn (${selectedIds.size})",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selectedIds.isNotEmpty()) DuoColors.OnAccent else DuoColors.InkMuted
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.InkPrimary)
                                    .duoInteractive(CircleShape) {
                                        exitSelectionMode()
                                        onClearAllTransfers()
                                        selectionNote = "Đã xóa toàn bộ tệp"
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = DuoColors.OnInkPrimary, modifier = Modifier.size(13.dp))
                                    Text("Xóa toàn bộ", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnInkPrimary)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { exitSelectionMode() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text("Hủy", fontSize = 11.sp, color = DuoColors.InkSecondary)
                            }
                        }
                    }

                    if (transfers.isEmpty()) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(strings.noTransfersYet, fontSize = 13.sp, color = DuoColors.InkMuted)
                        }
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(sortedTransfers, key = { _, item -> item.id }) { idx, item ->
                                val frac = if (item.size > 0L) (item.transferred.toFloat() / item.size.toFloat()).coerceIn(0f, 1f) else 0f
                                val rowFr = rowFocusRequesters.getOrPut(item.id) { FocusRequester() }
                                val isChecked = item.id in selectedIds
                                val rowPkgFmt = AppPackageClassifier.detectFormatByFileName(item.name)
                                val isInstallableAppRow = item.status == "done" && rowPkgFmt != null && rowPkgFmt != AppPackageFormat.AAB
                                val isInstallChecked = item.id in checkedInstallIds
                                val isHighlighted = isChecked || isInstallChecked || selectedTransferId == item.id
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .focusRequester(rowFr)
                                        .then(if (idx == 0) Modifier.focusRequester(firstTransferFocus) else Modifier)
                                        .onPreviewKeyEvent { ev ->
                                            if (!selectionMode || ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                            when (ev.key) {
                                                Key.Escape, Key.Insert -> {
                                                    exitSelectionMode()
                                                    true
                                                }
                                                Key.DirectionDown -> {
                                                    val next = (idx + 1).coerceAtMost(sortedTransfers.lastIndex)
                                                    if (next != idx) {
                                                        if (slideSelectArmed) applySweepSelection(next)
                                                        uiScope.launch {
                                                            runCatching { rowFocusRequesters[sortedTransfers[next].id]?.requestFocus() }
                                                        }
                                                        true
                                                    } else false
                                                }
                                                Key.DirectionUp -> {
                                                    if (idx > 0) {
                                                        val prev = idx - 1
                                                        if (slideSelectArmed) applySweepSelection(prev)
                                                        uiScope.launch {
                                                            runCatching { rowFocusRequesters[sortedTransfers[prev].id]?.requestFocus() }
                                                        }
                                                        true
                                                    } else {
                                                        slideSelectArmed = false
                                                        runCatching { toolbarFocus.requestFocus() }
                                                        true
                                                    }
                                                }
                                                else -> false
                                            }
                                        }
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (isHighlighted) (if (DuoColors.isDark) Color(0xFF2C2420) else Color(0xFFFFF7F3)) else DuoColors.Canvas)
                                        .border(
                                            if (isHighlighted) 1.5.dp else 1.dp,
                                            if (isHighlighted) DuoColors.Accent else DuoColors.Hairline,
                                            RoundedCornerShape(14.dp)
                                        )
                                        .duoInteractiveHoldable(
                                            shape = RoundedCornerShape(14.dp),
                                            onLongClick = {
                                                selectionMode = true
                                                slideSelectArmed = true
                                                slideAnchorIdx = idx
                                                selectedIds = selectedIds + item.id
                                                selectionNote = "Giữ/trượt ↑/↓ để chọn nhiều tệp · hiện ✕ xóa"
                                            }
                                        ) {
                                            if (selectionMode) {
                                                if (slideSelectArmed) {
                                                    slideSelectArmed = false
                                                    selectionNote = "Đã chốt chọn ${selectedIds.size} tệp"
                                                } else {
                                                    selectedIds = if (isChecked) selectedIds - item.id else selectedIds + item.id
                                                }
                                            } else if (isInstallableAppRow && checkedInstallIds.isNotEmpty()) {
                                                checkedInstallOrder = if (isInstallChecked) checkedInstallOrder - item.id else checkedInstallOrder + item.id
                                            } else {
                                                selectedTransferId = item.id
                                                val msg = onOpenTransfer(item)
                                                selectionNote = msg.ifBlank { "Đã chọn: ${item.name}" }
                                            }
                                        }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            if (selectionMode) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .clip(CircleShape)
                                                        .background(if (isChecked) DuoColors.Accent else DuoColors.Surface)
                                                        .border(1.5.dp, if (isChecked) DuoColors.Accent else DuoColors.Hairline, CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (isChecked) {
                                                        Icon(Icons.Default.Check, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                                                    }
                                                }
                                            } else if (isInstallableAppRow) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(if (isInstallChecked) DuoColors.Accent else DuoColors.Surface)
                                                        .border(1.5.dp, if (isInstallChecked) DuoColors.Accent else DuoColors.Hairline, RoundedCornerShape(6.dp))
                                                        .duoInteractive(RoundedCornerShape(6.dp)) {
                                                            checkedInstallOrder = if (isInstallChecked) checkedInstallOrder - item.id else checkedInstallOrder + item.id
                                                        },
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    if (isInstallChecked) {
                                                        Icon(Icons.Default.Check, contentDescription = "Chọn cài đặt", tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                                                    }
                                                }
                                            } else {
                                                Box(
                                                    modifier = Modifier
                                                        .size(28.dp)
                                                        .clip(CircleShape)
                                                        .background(if (item.direction == "outgoing") DuoColors.InkPrimary else Color.White)
                                                        .border(1.dp, DuoColors.Hairline, CircleShape),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        if (item.direction == "outgoing") Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
                                                        contentDescription = null,
                                                        tint = if (item.direction == "outgoing") DuoColors.OnInkPrimary else Color(0xFF0A0A0A),
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                            Column {
                                                Text(
                                                    item.name,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = DuoColors.InkPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = buildString {
                                                        append(if (item.direction == "outgoing") "Android → PC" else "PC → Android")
                                                        append(" · ")
                                                        append(formatFileBytes(item.transferred))
                                                        append(" / ")
                                                        append(formatFileBytes(item.size))
                                                        if (item.speedBps > 0) append(" · ${formatFileBytes(item.speedBps)}/s")
                                                    },
                                                    fontSize = 11.sp,
                                                    color = DuoColors.InkSecondary
                                                )
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        if (selectionMode) {
                                            Box(
                                                modifier = Modifier
                                                    .size(28.dp)
                                                    .clip(CircleShape)
                                                    .background(DuoColors.Accent)
                                                    .border(1.dp, DuoColors.InkPrimary, CircleShape)
                                                    .duoInteractive(CircleShape) {
                                                        selectedIds = selectedIds - item.id
                                                        onDeleteTransfers(listOf(item.id))
                                                        if (transfers.size <= 1) exitSelectionMode()
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(Icons.Default.Close, contentDescription = "Xóa tệp", tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                                            }
                                        } else {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                val pkgFmt = AppPackageClassifier.detectFormatByFileName(item.name)
                                                if (item.status == "done" && pkgFmt != null) {
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(DuoColors.Accent)
                                                            .duoInteractive(CircleShape) {
                                                                selectionNote = onOpenTransfer(item)
                                                            }
                                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.InstallMobile, contentDescription = "Cài đặt", tint = DuoColors.OnAccent, modifier = Modifier.size(12.dp))
                                                        Text(
                                                            if (pkgFmt == AppPackageFormat.AAB) "Xem AAB" else "Cài ${pkgFmt.label}",
                                                            fontSize = 10.sp,
                                                            fontWeight = FontWeight.Bold,
                                                            color = DuoColors.OnAccent
                                                        )
                                                    }
                                                }
                                                if (item.status == "done" && item.localUri.isNotBlank()) {
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(DuoColors.Surface)
                                                            .border(1.dp, DuoColors.Hairline, CircleShape)
                                                            .duoInteractive(CircleShape) {
                                                                selectionNote = onShareTransfer(item)
                                                            }
                                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                    ) {
                                                        Icon(Icons.Default.Share, contentDescription = "Chia sẻ", tint = DuoColors.Accent, modifier = Modifier.size(12.dp))
                                                        Text("Chia sẻ", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                                                    }
                                                }
                                                if (item.status == "paused" || item.status == "error") {
                                                    Row(
                                                        modifier = Modifier
                                                            .clip(CircleShape)
                                                            .background(DuoColors.Accent)
                                                            .duoInteractive(CircleShape, focusColor = Color.White) {
                                                                onResumeTransfer(item.id)
                                                                selectionNote = "Đang tiếp tục gửi/tải ${item.name}..."
                                                            }
                                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                    ) {
                                                        Icon(Icons.Rounded.Refresh, contentDescription = "Tiếp tục", tint = DuoColors.OnAccent, modifier = Modifier.size(12.dp))
                                                        Text("Tiếp tục", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                                                    }
                                                }
                                                Text(
                                                    text = when (item.status) {
                                                        "done" -> "Done"
                                                        "paused" -> "Chờ mạng ${(frac * 100).toInt()}%"
                                                        "error" -> "Error"
                                                        else -> "${(frac * 100).toInt()}%"
                                                    },
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = if (item.status == "done" || item.status == "paused") DuoColors.Accent else DuoColors.InkPrimary
                                                )
                                            }
                                        }
                                    }

                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .clip(CircleShape)
                                            .background(Color(0xFFE1DDD5))
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(if (item.status == "done") 1f else frac)
                                                .height(3.dp)
                                                .background(DuoColors.Accent)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (metrics.isWide) {
                Row(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    sendCard(Modifier.weight(0.85f).fillMaxHeight())
                    listCard(Modifier.weight(1.25f).fillMaxHeight())
                }
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    sendCard(Modifier.fillMaxWidth())
                    listCard(Modifier.fillMaxWidth().height(if (transfers.isEmpty()) 180.dp else 360.dp))
                }
            }
        }
    }

    if (showFolderPackagesDialog) {
        val checkedSet = checkedScannedOrder.toSet()
        Dialog(
            onDismissRequest = { showFolderPackagesDialog = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.94f)
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xFF16161A))
                    .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Gói cài đặt trong thư mục",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "$scannedFolderLabel · Hỗ trợ APK / APKS / XAPK / APKM / AAB",
                            fontSize = 11.sp,
                            color = Color(0xFFA8A8B4),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF282832))
                            .duoInteractive(CircleShape) { showFolderPackagesDialog = false },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(14.dp))
                    }
                }

                if (scanningFolder) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 22.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(color = DuoColors.Accent, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Đang quét gói cài đặt trong thư mục...", fontSize = 12.5.sp, color = Color.White)
                    }
                } else if (scannedPackages.isEmpty()) {
                    Text(
                        text = "Không tìm thấy tệp APK / APKS / XAPK / APKM / AAB nào trong thư mục này.",
                        fontSize = 12.5.sp,
                        color = Color(0xFFB8B8C4)
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Tìm thấy ${scannedPackages.size} gói · Đã chọn ${checkedScannedOrder.size}",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFD4D4DC)
                        )
                        val allChecked = checkedScannedOrder.size == scannedPackages.size
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF282832))
                                .duoInteractive(CircleShape) {
                                    checkedScannedOrder = if (allChecked) emptyList() else scannedPackages.map { it.id }
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (allChecked) "Bỏ chọn hết" else "Chọn tất cả",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(scannedPackages, key = { _, it -> it.id }) { _, pkg ->
                            val isChecked = pkg.id in checkedSet
                            val orderNum = if (isChecked) checkedScannedOrder.indexOf(pkg.id) + 1 else 0
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isChecked) Color(0xFF261E18) else Color(0xFF1F1F26))
                                    .border(
                                        1.dp,
                                        if (isChecked) DuoColors.Accent else Color(0xFF32323D),
                                        RoundedCornerShape(14.dp)
                                    )
                                    .duoInteractive(RoundedCornerShape(14.dp)) {
                                        checkedScannedOrder = if (isChecked) {
                                            checkedScannedOrder.filterNot { it == pkg.id }
                                        } else {
                                            checkedScannedOrder + pkg.id
                                        }
                                    }
                                    .padding(11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (isChecked) DuoColors.Accent else Color(0xFF141418))
                                        .border(1.5.dp, if (isChecked) DuoColors.Accent else Color(0xFF555564), RoundedCornerShape(6.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (isChecked) {
                                        Text("$orderNum", fontSize = 10.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = pkg.name,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${pkg.folderPath} · ${formatFileBytes(pkg.sizeBytes)}",
                                        fontSize = 10.5.sp,
                                        color = Color(0xFFA8A8B4),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(DuoColors.Accent)
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        text = pkg.format.label,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DuoColors.OnAccent
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { showFolderPackagesDialog = false },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282832), contentColor = Color.White),
                        shape = CircleShape,
                        modifier = Modifier.weight(0.85f).duoFocusRing(CircleShape)
                    ) {
                        Text("Đóng", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = {
                            val byId = scannedPackages.associateBy { it.id }
                            val orderedUris = checkedScannedOrder.mapNotNull { byId[it]?.uri }
                            if (orderedUris.isNotEmpty()) {
                                selectionNote = onInstallPackageUrisBatch(orderedUris)
                                showFolderPackagesDialog = false
                            }
                        },
                        enabled = !scanningFolder && checkedScannedOrder.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                        shape = CircleShape,
                        modifier = Modifier.weight(1.35f).duoFocusRing(CircleShape, Color.White)
                    ) {
                        Text(
                            text = if (checkedScannedOrder.size > 1) "Cài lần lượt ${checkedScannedOrder.size} gói" else "Cài đặt ứng dụng",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    if (showSendAppDialog) {
        val checkedTargets = duoTargets.filter { selectedTargetIps.contains(it.ip) }
        val resolvedTargets = if (checkedTargets.isNotEmpty()) checkedTargets else duoTargets.take(1)
        val label = if (resolvedTargets.size > 1) "${resolvedTargets.size} thiết bị DUO"
        else resolvedTargets.firstOrNull()?.name ?: "Thiết bị DUO"
        SendAppDialog(
            targetCountLabel = label,
            onDismiss = { showSendAppDialog = false },
            onExtractAndSend = { apps, fmt, onStatus, onDone ->
                onSendAppsToDuoTargets(
                    apps,
                    fmt,
                    resolvedTargets.map { it.ip to it.port },
                    onStatus,
                    onDone
                )
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilesInstalledAppsCompleteRow(
    completedApps: List<com.duo.remote.core.InstalledAppResult>,
    onOpenApp: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val primary = completedApps.last()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (DuoColors.isDark) Color(0xFF15291C) else Color(0xFFECFDF3))
            .border(1.dp, Color(0xFF22C55E).copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = Color(0xFF22C55E),
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = if (completedApps.size == 1) {
                    "Đã cài xong: ${primary.appLabel}"
                } else {
                    "Đã cài xong ${completedApps.size} ứng dụng"
                },
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (DuoColors.isDark) Color(0xFF86EFAC) else Color(0xFF166534),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Accent)
                    .duoInteractive(CircleShape) { onOpenApp(primary.packageName) }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.OpenInNew,
                    contentDescription = null,
                    tint = DuoColors.OnAccent,
                    modifier = Modifier.size(12.dp)
                )
                Text(
                    text = "Mở ngay",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.OnAccent
                )
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(DuoColors.Surface.copy(alpha = 0.7f))
                    .duoInteractive(CircleShape) { onDismiss() },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Close, contentDescription = "Ẩn", tint = DuoColors.InkSecondary, modifier = Modifier.size(12.dp))
            }
        }
        if (completedApps.size > 1) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                completedApps.forEach { app ->
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, Color(0xFF22C55E).copy(alpha = 0.5f), CircleShape)
                            .duoInteractive(CircleShape) { onOpenApp(app.packageName) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = Color(0xFF22C55E),
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = "Mở ${app.appLabel}",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
