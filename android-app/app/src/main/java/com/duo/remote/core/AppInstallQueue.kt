package com.duo.remote.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque

data class InstallQueueItem(
    val id: String,
    val fileName: String,
    val uri: Uri
)

data class InstalledAppResult(
    val packageName: String,
    val appLabel: String,
    val fileName: String
)

data class InstallQueueState(
    val active: Boolean = false,
    val total: Int = 0,
    val currentIndex: Int = 0, // 1-based when active
    val currentName: String = "",
    val doneCount: Int = 0,
    val failedCount: Int = 0,
    val lastMessage: String = "",
    val lastErrorDetail: String = "",
    val installedApps: List<InstalledAppResult> = emptyList()
)

/**
 * Sequential batch installer for received Android app packages (APK / APKS / XAPK / APKM).
 * Waits for each PackageInstaller.Session result callback in AppInstallReceiver before launching the next app.
 */
object AppInstallQueue {
    private val lock = Any()
    private val queue = ArrayDeque<InstallQueueItem>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentItem: InstallQueueItem? = null

    private val _state = MutableStateFlow(InstallQueueState())
    val state: StateFlow<InstallQueueState> = _state.asStateFlow()

    fun enqueueAndStart(context: Context, items: List<InstallQueueItem>): String {
        if (items.isEmpty()) {
            return "Chưa chọn ứng dụng hợp lệ nào để cài đặt."
        }
        val appCtx = context.applicationContext

        // Check "Install unknown apps" permission ONCE before starting the queue
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !appCtx.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${appCtx.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(permIntent)
            }
            val msg = "Cần cấp quyền 'Cài đặt ứng dụng không xác định' cho DUO rồi bấm Cài đặt ứng dụng lại."
            _state.value = InstallQueueState(lastMessage = msg)
            return msg
        }

        synchronized(lock) {
            queue.clear()
            items.forEach { queue.addLast(it) }
            currentItem = null
            _state.value = InstallQueueState(
                active = true,
                total = items.size,
                currentIndex = 0,
                currentName = "",
                doneCount = 0,
                failedCount = 0,
                lastMessage = "Bắt đầu cài đặt tuần tự ${items.size} ứng dụng...",
                installedApps = emptyList()
            )
        }

        DuoLogger.info("files", "Starting sequential app install queue (${items.size} items)", items.joinToString(", ") { it.fileName })
        startNext(appCtx)
        return "Đang cài đặt tuần tự ${items.size} ứng dụng..."
    }

    fun onInstallResult(
        context: Context,
        success: Boolean,
        aborted: Boolean,
        detail: String,
        packageName: String = ""
    ) {
        val appCtx = context.applicationContext
        val finishedItem: InstallQueueItem?
        val hasMore: Boolean
        val snapshot: InstallQueueState
        synchronized(lock) {
            if (!_state.value.active) {
                // Handle standalone PackageInstaller.Session completions outside an active batch queue
                if (success && packageName.isNotBlank()) {
                    val label = detail.ifBlank { packageName }
                    val added = InstalledAppResult(packageName = packageName, appLabel = label, fileName = label)
                    _state.value = InstallQueueState(
                        active = false,
                        total = 1,
                        doneCount = 1,
                        lastMessage = "Đã cài đặt xong: $label",
                        installedApps = listOf(added)
                    )
                }
                return
            }
            finishedItem = currentItem
            currentItem = null
            val prev = _state.value
            val nextDone = if (success) prev.doneCount + 1 else prev.doneCount
            val nextFail = if (!success) prev.failedCount + 1 else prev.failedCount
            val label = detail.takeIf { success && it.isNotBlank() }
                ?: finishedItem?.fileName
                ?: "ứng dụng"
            val note = when {
                success -> "Đã cài xong: $label"
                aborted -> "Đã bỏ qua: ${finishedItem?.fileName ?: "ứng dụng"}"
                else -> detail.ifBlank { "Lỗi cài ${finishedItem?.fileName ?: "ứng dụng"}" }
            }
            val errDetail = if (!success && !aborted) detail.ifBlank { "Lỗi cài $label" } else prev.lastErrorDetail
            val nextInstalled = if (success && packageName.isNotBlank()) {
                prev.installedApps.filterNot { it.packageName == packageName } + InstalledAppResult(
                    packageName = packageName,
                    appLabel = label,
                    fileName = finishedItem?.fileName ?: label
                )
            } else {
                prev.installedApps
            }
            hasMore = queue.isNotEmpty()
            snapshot = prev.copy(
                active = hasMore,
                doneCount = nextDone,
                failedCount = nextFail,
                lastMessage = note,
                lastErrorDetail = errDetail,
                installedApps = nextInstalled
            )
            _state.value = snapshot
        }

        if (hasMore) {
            // Give the OS PackageInstaller activity a short beat to close before launching the next prompt
            mainHandler.postDelayed({ startNext(appCtx) }, 450L)
        } else {
            val summary = when {
                snapshot.failedCount > 0 && snapshot.doneCount == 0 && snapshot.lastErrorDetail.isNotBlank() ->
                    snapshot.lastErrorDetail
                snapshot.doneCount == 1 && snapshot.total == 1 && snapshot.installedApps.size == 1 ->
                    "Đã cài đặt xong: ${snapshot.installedApps.first().appLabel}"
                else ->
                    "DUO: Hoàn tất cài đặt ${snapshot.doneCount}/${snapshot.total} ứng dụng" +
                        if (snapshot.failedCount > 0) " (${snapshot.failedCount} bỏ qua/lỗi)" else ""
            }
            DuoLogger.info("files", summary)
            _state.value = snapshot.copy(active = false, currentName = "", lastMessage = summary)
            mainHandler.post {
                Toast.makeText(appCtx, summary, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun clearCompleted() {
        synchronized(lock) {
            if (_state.value.active) return
            _state.value = InstallQueueState()
        }
    }

    fun cancel() {
        synchronized(lock) {
            queue.clear()
            currentItem = null
            val prev = _state.value
            _state.value = prev.copy(
                active = false,
                currentName = "",
                lastMessage = "Đã hủy hàng chờ cài đặt (${prev.doneCount}/${prev.total} hoàn tất)."
            )
        }
    }

    private fun startNext(appCtx: Context) {
        val next: InstallQueueItem
        val idx: Int
        val total: Int
        synchronized(lock) {
            val polled = queue.pollFirst()
            if (polled == null) {
                currentItem = null
                val prev = _state.value
                _state.value = prev.copy(active = false, currentName = "")
                return
            }
            next = polled
            currentItem = polled
            total = _state.value.total
            idx = (_state.value.doneCount + _state.value.failedCount) + 1
            _state.value = _state.value.copy(
                active = true,
                currentIndex = idx,
                currentName = polled.fileName,
                lastMessage = "Đang chuẩn bị cài ($idx/$total): ${polled.fileName}..."
            )
        }

        Thread({
            if (next.fileName.contains("duo", ignoreCase = true)) {
                DuoSelfUpdateTracker.markPendingSelfUpdate(appCtx)
            }
            val (committed, msg) = runCatching {
                AppPackageManager.installPackageUriForQueue(appCtx, next.uri, next.fileName) { progressText ->
                    synchronized(lock) {
                        if (currentItem?.id == next.id && _state.value.active) {
                            _state.value = _state.value.copy(lastMessage = "[$idx/$total] $progressText")
                        }
                    }
                }
            }.getOrElse { err ->
                false to "Lỗi mở gói ${next.fileName}: ${err.message ?: "Không xác định"}"
            }
            synchronized(lock) {
                if (currentItem?.id == next.id && _state.value.active) {
                    _state.value = _state.value.copy(lastMessage = "[$idx/$total] $msg")
                }
            }
            if (!committed) {
                onInstallResult(appCtx, success = false, aborted = false, detail = msg)
            }
        }, "DUO-InstallQueue-$idx").apply {
            isDaemon = true
            start()
        }
    }
}
