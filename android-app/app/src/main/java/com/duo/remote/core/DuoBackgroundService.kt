package com.duo.remote.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Persistent Foreground Service keeping KVM Mouse/Keyboard/D-Pad, Background File Transfers,
 * and Synchronized Music Streaming alive across ALL Android apps when DUO is minimized to background.
 */
class DuoBackgroundService : Service() {

    companion object {
        const val CHANNEL_ID = "duo_bg_runtime_v1"
        const val NOTIF_ID = 1985
        private const val ACTION_DISCONNECT = "com.duo.remote.ACTION_BG_DISCONNECT"
        private const val EXTRA_SUMMARY = "summary"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun syncState(context: Context, active: Boolean, summary: String) {
            val appCtx = context.applicationContext
            if (active) {
                val intent = Intent(appCtx, DuoBackgroundService::class.java).apply {
                    putExtra(EXTRA_SUMMARY, summary)
                }
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
            } else if (isRunning) {
                runCatching { appCtx.stopService(Intent(appCtx, DuoBackgroundService::class.java)) }
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        createNotificationChannel()
        acquireLocks()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            runCatching { DuoClientHolder.get(applicationContext).disconnect() }
            stopSelf()
            return START_NOT_STICKY
        }

        val summary = intent?.getStringExtra(EXTRA_SUMMARY)
            ?.takeIf { it.isNotBlank() }
            ?: "Đang chạy nền · KVM, Truyền file & Nhạc"

        val notif = buildNotification(summary)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DUO:BackgroundLink")?.apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "DUO:BackgroundWifi")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
        wifiLock = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "DUO Chạy nền (KVM · Tệp tin · Âm nhạc)",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(summary: String): Notification {
        val openIntent = runCatching {
            packageManager.getLaunchIntentForPackage(packageName)?.apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }.getOrNull()
        val piOpen = if (openIntent != null) {
            PendingIntent.getActivity(
                this,
                1,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else null

        val stopIntent = Intent(this, DuoBackgroundService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val piStop = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        builder
            .setContentTitle("DUO đang chạy ẩn")
            .setContentText(summary)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Ngắt kết nối", piStop).build()
            )
        if (piOpen != null) builder.setContentIntent(piOpen)
        return builder.build()
    }
}
