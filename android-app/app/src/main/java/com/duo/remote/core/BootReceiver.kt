package com.duo.remote.core

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Automatically starts DuoBackgroundService after OS boot or app update
 * so the device is immediately discoverable and ready for KVM, Display & Files.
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
        val prefs = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        val autoStart = prefs.getBoolean("auto_start_on_boot", true)
        if (!autoStart) return

        try {
            val svc = Intent(context, DuoBackgroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc)
            } else {
                context.startService(svc)
            }
            com.duo.remote.control.DuoAccessibilityService.restoreAfterUpgradeIfNeeded(context)
            DuoLogger.info("system", "BootReceiver started DuoBackgroundService ($action)")
        } catch (t: Throwable) {
            DuoLogger.warn("system", "BootReceiver failed to start service: ${t.message}")
        }
    }
}
