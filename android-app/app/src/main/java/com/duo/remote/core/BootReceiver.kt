package com.duo.remote.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Automatically restores AccessibilityService (on HarmonyOS/EMUI/Android upgrades & reboots)
 * and starts DuoBackgroundService so the device is immediately discoverable and ready.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != "android.intent.action.QUICKBOOT_POWERON" &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val appCtx = context.applicationContext

        // ALWAYS restore AccessibilityService unconditionally (independent of auto_start_on_boot
        // and isolated from Android 12+ ForegroundServiceStartNotAllowedException!)
        val pendingResult = goAsync()
        com.duo.remote.control.DuoAccessibilityService.restoreAfterUpgradeIfNeeded(
            context = appCtx,
            fromUpgradeOrBoot = true,
            onFinished = { runCatching { pendingResult.finish() } }
        )

        val prefs = appCtx.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        val autoStart = prefs.getBoolean("auto_start_on_boot", true)
        if (!autoStart) return

        try {
            val svc = Intent(appCtx, DuoBackgroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appCtx.startForegroundService(svc)
            } else {
                appCtx.startService(svc)
            }
            DuoLogger.info("system", "BootReceiver started DuoBackgroundService ($action)")
        } catch (t: Throwable) {
            DuoLogger.warn("system", "BootReceiver failed to start service: ${t.message}")
        }
    }
}
