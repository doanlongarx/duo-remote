package com.duo.remote.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast

/**
 * Receives PackageInstaller.Session commit callbacks for single APK and split APKS/XAPK/APKM installs.
 */
class AppInstallReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_INSTALL_RESULT = "com.duo.remote.action.APP_INSTALL_RESULT"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val pkgName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) ?: ""

        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirmIntent != null) {
                    confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirmIntent) }.onFailure { err ->
                        DuoLogger.warn("files", "Failed to launch system package installer prompt: ${err.message}")
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val label = AppPackageManager.resolveAppLabel(
                    context = context,
                    packageName = pkgName,
                    fallback = pkgName.ifBlank { "ứng dụng" }
                )
                DuoLogger.info("files", "Đã cài đặt thành công: $label ($pkgName)")
                Toast.makeText(context, "DUO: Đã cài đặt thành công $label", Toast.LENGTH_SHORT).show()
                AppInstallQueue.onInstallResult(
                    context = context,
                    success = true,
                    aborted = false,
                    detail = label,
                    packageName = pkgName
                )
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                if (pkgName.isBlank() || pkgName == context.packageName) {
                    DuoSelfUpdateTracker.clearPendingSelfUpdate(context)
                }
                DuoLogger.info("files", "Người dùng đã hủy cài đặt ($pkgName)")
                AppInstallQueue.onInstallResult(
                    context = context,
                    success = false,
                    aborted = true,
                    detail = "Đã hủy",
                    packageName = pkgName
                )
            }
            else -> {
                if (pkgName.isBlank() || pkgName == context.packageName) {
                    DuoSelfUpdateTracker.clearPendingSelfUpdate(context)
                }
                DuoLogger.warn("files", "Cài đặt thất bại (status=$status, pkg=$pkgName): $message")
                val friendly = formatInstallErrorMessage(status, message)
                Toast.makeText(context, friendly, Toast.LENGTH_LONG).show()
                AppInstallQueue.onInstallResult(
                    context = context,
                    success = false,
                    aborted = false,
                    detail = friendly,
                    packageName = pkgName
                )
            }
        }
    }

    private fun formatInstallErrorMessage(status: Int, rawMessage: String): String {
        val m = rawMessage.trim()
        val olderSdkMatch = Regex("Requires newer sdk version #(\\d+)", RegexOption.IGNORE_CASE).find(m)
        return when {
            m.contains("INSTALL_FAILED_OLDER_SDK", ignoreCase = true) || olderSdkMatch != null -> {
                val reqSdk = olderSdkMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                val reqAndroid = reqSdk?.let { sdkToAndroidVersionLabel(it) } ?: "mới hơn"
                "Không tương thích phiên bản Android: Gói yêu cầu $reqAndroid${if (reqSdk != null) " (SDK $reqSdk)" else ""}, nhưng máy hiện tại là Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}). Hãy tải phiên bản ứng dụng hỗ trợ Android ${Build.VERSION.RELEASE}."
            }
            m.contains("INSTALL_FAILED_NO_MATCHING_ABIS", ignoreCase = true) ->
                "Không tương thích CPU (ABI): Gói này không hỗ trợ kiến trúc CPU ${Build.SUPPORTED_ABIS.firstOrNull() ?: "của máy"}."
            m.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE", ignoreCase = true) ->
                "Xung đột chữ ký với ứng dụng đang cài sẵn trên máy — hãy gỡ bản cũ trước rồi cài lại."
            m.contains("INSTALL_FAILED_VERSION_DOWNGRADE", ignoreCase = true) ->
                "Máy đang cài phiên bản mới hơn gói này — hãy gỡ bản hiện tại trước nếu muốn hạ phiên bản."
            m.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE", ignoreCase = true) ->
                "Không đủ dung lượng bộ nhớ trống trên điện thoại để cài ứng dụng."
            m.contains("INSTALL_PARSE_FAILED_NO_CERTIFICATES", ignoreCase = true) ->
                "Tệp gói chưa được ký số hợp lệ (chưa ký APK)."
            m.isNotBlank() -> "Cài đặt thất bại: $m"
            else -> "Cài đặt thất bại (mã lỗi $status)"
        }
    }

    private fun sdkToAndroidVersionLabel(sdk: Int): String = when (sdk) {
        26 -> "Android 8.0"
        27 -> "Android 8.1"
        28 -> "Android 9"
        29 -> "Android 10"
        30 -> "Android 11"
        31 -> "Android 12"
        32 -> "Android 12L"
        33 -> "Android 13"
        34 -> "Android 14"
        35 -> "Android 15"
        36 -> "Android 16"
        else -> "Android SDK $sdk"
    }
}
