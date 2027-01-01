package com.duo.remote.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.duo.remote.control.DuoAccessibilityService
import com.duo.remote.control.KvmPointerView

/**
 * Persistent Foreground Service keeping KVM Mouse/Keyboard/D-Pad, Background File Transfers,
 * and Synchronized Music Streaming alive across ALL Android apps when DUO is minimized to background.
 * Also hosts a TYPE_APPLICATION_OVERLAY KVM cursor fallback so devices whose AccessibilityService
 * is temporarily unbound (e.g. MIUI background suspension) STILL display the KVM pointer!
 */
class DuoBackgroundService : Service() {

    companion object {
        const val CHANNEL_ID = "duo_bg_runtime_v1"
        const val WAKE_CHANNEL_ID = "duo_wake_screen_v1"
        const val NOTIF_ID = 1985
        const val WAKE_NOTIF_ID = 1986
        private const val ACTION_DISCONNECT = "com.duo.remote.ACTION_BG_DISCONNECT"
        private const val EXTRA_SUMMARY = "summary"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var instance: DuoBackgroundService? = null
            private set

        @Volatile
        private var lastSyncedSummary: String = ""

        @Volatile
        private var lastStartRequestMs: Long = 0L

        fun syncState(context: Context, active: Boolean, summary: String) {
            val appCtx = context.applicationContext
            if (active) {
                val inst = instance
                if (isRunning && inst != null) {
                    // Zero Binder IPC & zero startForegroundService storm when summary hasn't changed!
                    if (summary == lastSyncedSummary) return
                    lastSyncedSummary = summary
                    inst.updateSummaryThrottled(summary)
                    return
                }
                val now = System.currentTimeMillis()
                if (summary == lastSyncedSummary && now - lastStartRequestMs < 1500L) return
                lastSyncedSummary = summary
                lastStartRequestMs = now
                val intent = Intent(appCtx, DuoBackgroundService::class.java).apply {
                    putExtra(EXTRA_SUMMARY, summary)
                }
                runCatching { ContextCompat.startForegroundService(appCtx, intent) }
            } else {
                lastSyncedSummary = ""
                instance?.updateFallbackCursor(false, 0.5f, 0.5f, 1f, "crosshair")
                if (isRunning) {
                    runCatching { appCtx.stopService(Intent(appCtx, DuoBackgroundService::class.java)) }
                }
            }
        }

        fun updateFallbackCursor(
            visible: Boolean,
            nx: Float,
            ny: Float,
            scale: Float,
            shape: String,
            pressed: Boolean = false,
            clickPulse: String = ""
        ) {
            instance?.updateFallbackCursor(visible, nx, ny, scale, shape, pressed, clickPulse)
        }

        /**
         * Launches MainActivity with wake_screen=true + high-priority FullScreenIntent so Android TV
         * (e.g. MiTV-MOEU0 in Dreaming/screensaver) or locked phones reliably wake up without requiring ADB!
         */
        @Suppress("DEPRECATION")
        fun triggerWakeScreenNotification(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val wl = pm?.newWakeLock(
                    PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "DUO:WakeInterrupt"
                )
                wl?.acquire(6000L)
            }
            val openIntent = runCatching {
                Intent(appCtx, Class.forName("com.duo.remote.MainActivity")).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                    putExtra("wake_screen", true)
                }
            }.getOrNull() ?: return

            runCatching { appCtx.startActivity(openIntent) }

            runCatching {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return@runCatching
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val ch = NotificationChannel(
                        WAKE_CHANNEL_ID,
                        "DUO Đánh thức màn hình",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        setSound(null, null)
                        enableVibration(false)
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    }
                    nm.createNotificationChannel(ch)
                }
                val pi = PendingIntent.getActivity(
                    appCtx,
                    1986,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val nb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(appCtx, WAKE_CHANNEL_ID)
                } else {
                    @Suppress("DEPRECATION")
                    Notification.Builder(appCtx)
                }
                nb.setContentTitle("DUO đang đánh thức thiết bị")
                    .setContentText("Chạm để điều khiển từ xa")
                    .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setFullScreenIntent(pi, true)
                    .setContentIntent(pi)
                nm.notify(WAKE_NOTIF_ID, nb.build())
                Handler(Looper.getMainLooper()).postDelayed({
                    runCatching { nm.cancel(WAKE_NOTIF_ID) }
                }, 2500L)
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile
    private var lastSummary = "Đang chạy nền (Đã khóa chống tắt nhầm · KVM, Tệp & Nhạc)"
    @Volatile
    private var lastNotifPostedSummary = ""
    @Volatile
    private var lastNotifPostMs = 0L
    private var pendingNotifRunnable: Runnable? = null
    private var fallbackCursorView: KvmPointerView? = null
    private val hideFallbackRunnable = Runnable { removeFallbackCursor() }

    fun updateSummaryThrottled(summary: String) {
        if (summary.isBlank() || summary == lastSummary) return
        lastSummary = summary
        mainHandler.post {
            pendingNotifRunnable?.let { mainHandler.removeCallbacks(it) }
            val now = System.currentTimeMillis()
            val elapsed = now - lastNotifPostMs
            val postNow = Runnable {
                pendingNotifRunnable = null
                val s = lastSummary
                if (!isRunning || s == lastNotifPostedSummary) return@Runnable
                lastNotifPostedSummary = s
                lastNotifPostMs = System.currentTimeMillis()
                runCatching {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(NOTIF_ID, buildNotification(s))
                }
            }
            if (elapsed >= 1500L) {
                postNow.run()
            } else {
                pendingNotifRunnable = postNow
                mainHandler.postDelayed(postNow, 1500L - elapsed)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        instance = this
        createNotificationChannel()
        acquireLocks()
        DuoAccessibilityService.restoreAfterUpgradeIfNeeded(applicationContext, fromUpgradeOrBoot = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            removeFallbackCursor()
            runCatching { DuoClientHolder.get(applicationContext).disconnect() }
            stopSelf()
            return START_NOT_STICKY
        }

        // Re-ensure WakeLock + WifiLock stay held whenever service receives a start command.
        if (wakeLock?.isHeld != true || wifiLock?.isHeld != true) {
            acquireLocks()
        }

        val summary = intent?.getStringExtra(EXTRA_SUMMARY)
            ?.takeIf { it.isNotBlank() }
            ?: lastSummary
        lastSummary = summary
        lastSyncedSummary = summary
        lastNotifPostedSummary = summary
        lastNotifPostMs = System.currentTimeMillis()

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

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep persistent connection, KVM, File Transfers & Music alive if user clears Recents card!
        runCatching {
            val client = DuoClientHolder.get(applicationContext)
            val st = client.state.value
            if (st.connected || st.projectMode == "kvm" || st.musicPlaying) {
                val restart = Intent(applicationContext, DuoBackgroundService::class.java).apply {
                    putExtra(EXTRA_SUMMARY, lastSummary)
                }
                ContextCompat.startForegroundService(applicationContext, restart)
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        mainHandler.removeCallbacksAndMessages(null)
        removeFallbackCursor()
        releaseLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateFallbackCursor(
        visible: Boolean,
        nx: Float,
        ny: Float,
        scale: Float,
        shape: String,
        pressed: Boolean = false,
        clickPulse: String = ""
    ) {
        mainHandler.post {
            mainHandler.removeCallbacks(hideFallbackRunnable)
            val a11yHandlesIt = DuoAccessibilityService.instance != null && DuoAccessibilityService.isOverlayAttached
            val appInForeground = DuoAccessibilityService.suppressOverlayWhileAppForeground
            if (!visible || appInForeground || a11yHandlesIt) {
                removeFallbackCursor()
                return@post
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
                return@post
            }
            val wm = applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val (w, h) = screenSize(wm)
            val px = nx.coerceIn(0f, 1f) * (w - 1f)
            val py = ny.coerceIn(0f, 1f) * (h - 1f)
            if (fallbackCursorView == null) {
                runCatching {
                    val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    }
                    val lp = WindowManager.LayoutParams(
                        w.toInt().coerceAtLeast(1),
                        h.toInt().coerceAtLeast(1),
                        overlayType,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = 0
                        y = 0
                    }
                    val v = KvmPointerView(applicationContext)
                    v.setPointer(true, px, py, scale, shape, pressed, clickPulse)
                    wm.addView(v, lp)
                    fallbackCursorView = v
                    v.invalidate()
                }
            } else {
                fallbackCursorView?.let { v ->
                    if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                    v.setPointer(true, px, py, scale, shape, pressed, clickPulse)
                    v.invalidate()
                }
            }
            mainHandler.postDelayed(hideFallbackRunnable, 120_000L)
        }
    }

    private fun removeFallbackCursor() {
        val v = fallbackCursorView ?: return
        fallbackCursorView = null
        v.setPointer(false, -1000f, -1000f)
        runCatching {
            val wm = applicationContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeViewImmediate(v)
        }
    }

    private fun screenSize(wm: WindowManager): Pair<Float, Float> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
    }

    private fun acquireLocks() {
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            // Hold PARTIAL_WAKE_LOCK with no expiration while DUO service is running so CPU stays awake
            // even after the user turns off the screen. Released cleanly in onDestroy().
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DUO:BackgroundLink")?.apply {
                setReferenceCounted(false)
                acquire()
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
            .setContentTitle("DUO đang chạy ẩn · Đã khóa nền đa nhiệm")
            .setContentText(summary)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(
                Notification.Action.Builder(null, "Ngắt kết nối", piStop).build()
            )
        if (piOpen != null) builder.setContentIntent(piOpen)
        return builder.build()
    }
}
