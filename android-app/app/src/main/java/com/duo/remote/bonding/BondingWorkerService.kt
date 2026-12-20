package com.duo.remote.bonding

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.duo.remote.core.DuoLogger
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Android 14+ compliant Foreground Service (`foregroundServiceType="dataSync"`)
 * for DUO Adaptive Bonding Worker operation.
 *
 * Manages:
 * - Dual-interface Wi-Fi + Cellular acquisition & Self-Test logging per device model (MNA-AL00, M2105K81AC)
 * - ThermalGuard (50-60% automatic throttle on overheat)
 * - CellularDataCapStore enforcement
 * - Battery Optimization exemption helper
 *
 * Strictly dormant for active tunneling while DUO_ADAPTIVE_BONDING_ENABLED = false.
 */
class BondingWorkerService : Service() {
    private lateinit var dualNic: DualInterfaceManager
    private lateinit var thermalGuard: ThermalGuard
    private lateinit var capStore: CellularDataCapStore
    private var monitorPool: ScheduledExecutorService? = null
    private var activeWorkerId: String = ""

    override fun onCreate() {
        super.onCreate()
        dualNic = DualInterfaceManager(this)
        thermalGuard = ThermalGuard(this)
        capStore = CellularDataCapStore(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopWorkerSession()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RUN_SELFTEST -> {
                promoteForeground("Đang chạy Self-Test Wi-Fi + 4G/5G...")
                Executors.newSingleThreadExecutor().execute {
                    val res = dualNic.runDualInterfaceSelfTest()
                    capStore.lastSelfTestJson = res.toJson().toString()
                    updateNotification(res.reason)
                }
                return START_NOT_STICKY
            }
        }

        if (!AdaptiveBondingBridge.isEnabled()) {
            DuoLogger.log(
                "info",
                "network",
                "BondingWorkerService ignored start because DUO_ADAPTIVE_BONDING_ENABLED=false",
                "model=${Build.MODEL}"
            )
            stopSelf()
            return START_NOT_STICKY
        }

        promoteForeground("DUO Bonding Worker đang chạy nền (4G/5G)")
        val hostAddr = intent?.getStringExtra(EXTRA_HOST_ADDR).orEmpty()
        val workerId = intent?.getStringExtra(EXTRA_WORKER_ID).orEmpty()
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME) ?: Build.MODEL
        val secretHex = intent?.getStringExtra(EXTRA_SECRET_HEX).orEmpty()
        activeWorkerId = workerId

        Executors.newSingleThreadExecutor().execute {
            startWorkerSession(hostAddr, workerId, deviceName, secretHex)
        }
        return START_STICKY
    }

    private fun startWorkerSession(hostAddr: String, workerId: String, deviceName: String, secretHex: String) {
        val selfTest = dualNic.runDualInterfaceSelfTest()
        capStore.lastSelfTestJson = selfTest.toJson().toString()
        if (!selfTest.ok) {
            updateNotification("Self-Test thất bại: ${selfTest.reason}")
            return
        }

        AdaptiveBondingBridge.setSocketBinder(dualNic)
        val thermal = thermalGuard.sample()
        val opts = JSONObject().apply {
            put("hostAddr", hostAddr)
            put("workerId", workerId)
            put("deviceName", deviceName)
            put("deviceModel", Build.MODEL ?: "")
            put("osName", "android")
            put("secretHex", secretHex)
            put("wanTransport", "cellular")
            put("selfTestOk", selfTest.ok)
            put("selfTestReason", selfTest.reason)
            put("thermalCapPct", thermal.capPct)
            put("dataCapReached", capStore.isCapReached())
        }
        val res = AdaptiveBondingBridge.startWorkerTunnelWithOptionsJson(opts.toString())
        DuoLogger.log("info", "network", "BondingWorkerService tunnel start result", res)
        startHealthLoop()
    }

    private fun startHealthLoop() {
        monitorPool?.shutdownNow()
        monitorPool = Executors.newSingleThreadScheduledExecutor().also { exec ->
            exec.scheduleAtFixedRate({
                try {
                    val thermal = thermalGuard.sample()
                    val capReached = capStore.isCapReached()
                    if (activeWorkerId.isNotBlank()) {
                        AdaptiveBondingBridge.updateWorkerThermalAndCap(activeWorkerId, thermal.capPct, capReached)
                    }
                    val statusText = when {
                        capReached -> "Đã chạm trần data di động (${capStore.capMb} MB) — tạm dừng đóng góp"
                        thermal.throttled -> "Thermal Guard ${(thermal.capPct * 100).toInt()}% (${String.format("%.1f", thermal.batteryTempC)}°C)"
                        else -> "Đang gom 4G/5G · Đã dùng ${String.format("%.1f", capStore.usedMb())} MB"
                    }
                    updateNotification(statusText)
                } catch (_: Throwable) {
                }
            }, 5, 10, TimeUnit.SECONDS)
        }
    }

    private fun stopWorkerSession() {
        monitorPool?.shutdownNow()
        monitorPool = null
        AdaptiveBondingBridge.stopWorkerTunnel()
        AdaptiveBondingBridge.setSocketBinder(null)
        dualNic.releaseDualNetworks()
    }

    override fun onDestroy() {
        stopWorkerSession()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "DUO Adaptive Bonding Worker",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Duy trì kết nối Wi-Fi + 4G/5G và bảo vệ nhiệt độ cho DUO Bonding"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("DUO Adaptive Bonding")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun promoteForeground(text: String) {
        val notif = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(text))
    }

    companion object {
        const val CHANNEL_ID = "duo_adaptive_bonding_worker"
        const val NOTIF_ID = 19846
        const val ACTION_START = "com.duo.remote.bonding.ACTION_START"
        const val ACTION_STOP = "com.duo.remote.bonding.ACTION_STOP"
        const val ACTION_RUN_SELFTEST = "com.duo.remote.bonding.ACTION_RUN_SELFTEST"

        const val EXTRA_HOST_ADDR = "host_addr"
        const val EXTRA_WORKER_ID = "worker_id"
        const val EXTRA_DEVICE_NAME = "device_name"
        const val EXTRA_SECRET_HEX = "secret_hex"

        fun isIgnoringBatteryOptimizations(context: Context): Boolean {
            val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                pm.isIgnoringBatteryOptimizations(context.packageName)
            } else {
                true
            }
        }

        fun buildIgnoreBatteryOptimizationIntent(context: Context): Intent {
            return Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }

        fun requestIgnoreBatteryOptimizationsIfNeeded(context: Context): Boolean {
            if (isIgnoringBatteryOptimizations(context)) {
                DuoLogger.log(
                    "info",
                    "system",
                    "Battery Optimization already ignored for DUO Worker",
                    "model=${Build.MODEL}"
                )
                return true
            }
            val hint = DualInterfaceManager.buildOemDualNicHint(Build.MODEL ?: "", Build.MANUFACTURER ?: "")
            DuoLogger.log("warn", "system", "Requesting Battery Optimization exemption", hint)
            return runCatching {
                context.startActivity(buildIgnoreBatteryOptimizationIntent(context))
                true
            }.getOrDefault(false)
        }
    }
}
