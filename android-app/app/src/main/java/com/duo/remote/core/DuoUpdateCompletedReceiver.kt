package com.duo.remote.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.duo.remote.MainActivity
import com.duo.remote.PackageInstallerActivity

/**
 * Tracks in-flight DUO self-updates across the process restart caused by Android's
 * MY_PACKAGE_REPLACED upgrade lifecycle so the newly installed DUO version immediately
 * displays an "Mở ngay" completion prompt.
 */
object DuoSelfUpdateTracker {
    private const val PREFS_NAME = "duo_update_prefs"
    private const val KEY_PENDING_TS = "pending_self_update_ts"
    private const val KEY_TARGET_VER = "pending_self_update_ver"
    private const val MAX_WINDOW_MS = 10 * 60 * 1000L // 10 minutes
    const val UPDATE_DONE_CHANNEL_ID = "duo_update_completed_v1"
    const val UPDATE_DONE_NOTIF_ID = 19850

    fun markPendingSelfUpdate(context: Context, targetVersion: String = "") {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_PENDING_TS, System.currentTimeMillis())
                .putString(KEY_TARGET_VER, targetVersion.trim())
                .apply()
        }
    }

    fun clearPendingSelfUpdate(context: Context) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PENDING_TS)
                .remove(KEY_TARGET_VER)
                .apply()
        }
    }

    fun consumePendingSelfUpdate(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ts = prefs.getLong(KEY_PENDING_TS, 0L)
        if (ts <= 0L) return false
        prefs.edit().remove(KEY_PENDING_TS).remove(KEY_TARGET_VER).apply()
        val age = nowMs - ts
        return age in 0L..MAX_WINDOW_MS
    }

    fun cancelUpdateDoneNotification(context: Context) {
        runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(UPDATE_DONE_NOTIF_ID)
        }
    }
}

/**
 * Triggered by Android immediately after DUO finishes upgrading itself (MY_PACKAGE_REPLACED).
 * Opens the DUO Installer completion card with an immediate "Mở ngay" button (plus a high-priority
 * heads-up notification with an "Mở ngay" action as fallback for strict Android 12+ background rules).
 */
class DuoUpdateCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appCtx = context.applicationContext
        if (!DuoSelfUpdateTracker.consumePendingSelfUpdate(appCtx)) return

        DuoLogger.info("updater", "DUO self-update completed -> v${AppUpdater.CURRENT_VERSION}; presenting 'Mở ngay' prompt")

        val doneInstallerIntent = Intent(appCtx, PackageInstallerActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(PackageInstallerActivity.EXTRA_SELF_UPDATE_COMPLETED, true)
            putExtra(PackageInstallerActivity.EXTRA_TARGET_VERSION, AppUpdater.CURRENT_VERSION)
        }

        // Direct launch works immediately when overlay/foreground privileges are present
        runCatching { appCtx.startActivity(doneInstallerIntent) }

        // Also post a high-priority notification with an explicit "Mở ngay" button
        // so strict Android 12+/14+ ROMs without background activity launch still present "Mở ngay".
        postUpdateCompletedNotification(appCtx, doneInstallerIntent)
    }

    private fun postUpdateCompletedNotification(context: Context, doneInstallerIntent: Intent) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    DuoSelfUpdateTracker.UPDATE_DONE_CHANNEL_ID,
                    "Hoàn tất cập nhật DUO",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Hiển thị nút Mở ngay khi DUO vừa cập nhật xong"
                }
                nm.createNotificationChannel(ch)
            }
            val openMainIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            val openMainPi = PendingIntent.getActivity(
                context,
                DuoSelfUpdateTracker.UPDATE_DONE_NOTIF_ID,
                openMainIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val fullScreenPi = PendingIntent.getActivity(
                context,
                DuoSelfUpdateTracker.UPDATE_DONE_NOTIF_ID + 1,
                doneInstallerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notif = NotificationCompat.Builder(context, DuoSelfUpdateTracker.UPDATE_DONE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Đã cập nhật DUO v${AppUpdater.CURRENT_VERSION}")
                .setContentText("Cài đặt hoàn tất — chạm để mở DUO ngay.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setContentIntent(openMainPi)
                .setFullScreenIntent(fullScreenPi, true)
                .addAction(0, "Mở ngay", openMainPi)
                .build()
            nm.notify(DuoSelfUpdateTracker.UPDATE_DONE_NOTIF_ID, notif)
        }
    }
}
