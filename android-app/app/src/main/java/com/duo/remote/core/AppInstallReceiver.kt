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
                val label = pkgName.ifBlank { "ứng dụng" }
                DuoLogger.info("files", "Đã cài đặt thành công: $label")
                Toast.makeText(context, "DUO: Đã cài đặt thành công $label", Toast.LENGTH_SHORT).show()
                AppInstallQueue.onInstallResult(context, success = true, aborted = false, detail = label)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                DuoLogger.info("files", "Người dùng đã hủy cài đặt ($pkgName)")
                AppInstallQueue.onInstallResult(context, success = false, aborted = true, detail = "Đã hủy")
            }
            else -> {
                DuoLogger.warn("files", "Cài đặt thất bại (status=$status, pkg=$pkgName): $message")
                val shortMsg = message.ifBlank { "Mã lỗi $status" }
                Toast.makeText(context, "Cài đặt thất bại: $shortMsg", Toast.LENGTH_LONG).show()
                AppInstallQueue.onInstallResult(context, success = false, aborted = false, detail = shortMsg)
            }
        }
    }
}
