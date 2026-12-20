package com.duo.remote.bonding

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import com.duo.remote.core.DuoLogger

data class ThermalSnapshot(
    val thermalStatus: Int,
    val batteryTempC: Float,
    val capPct: Double, // 1.0 normal, 0.60 moderate, 0.50 severe+
    val throttled: Boolean,
    val reason: String
)

/**
 * Android Worker Thermal Guard:
 * Combines PowerManager.getCurrentThermalStatus() (API 29+) with battery temperature
 * to automatically lower Worker bandwidth contribution ceiling to 50-60% when overheating.
 */
class ThermalGuard(context: Context) {
    private val appContext = context.applicationContext
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun sample(): ThermalSnapshot {
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        } else {
            0
        }

        val batteryIntent = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val tempTenths = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 300) ?: 300
        val tempC = tempTenths / 10.0f

        // Cross-check batteryTempC with ThermalHAL status so OEM HAL quirks (e.g. Xiaomi M2105K81AC
        // reporting CPU thermal status=3 while battery is cool at ~27.8°C) do not falsely throttle idle devices.
        val isSevere = tempC >= 43.0f ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && status >= PowerManager.THERMAL_STATUS_SEVERE && tempC >= 36.0f)
        val isModerate = !isSevere && (
            tempC >= 40.0f ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && status == PowerManager.THERMAL_STATUS_MODERATE && tempC >= 36.0f)
            )

        val snap = when {
            isSevere -> ThermalSnapshot(
                thermalStatus = status,
                batteryTempC = tempC,
                capPct = 0.50,
                throttled = true,
                reason = "Quá nhiệt mức cao (${String.format("%.1f", tempC)}°C, status=$status) -> hạ trần đóng góp xuống 50%"
            )
            isModerate -> ThermalSnapshot(
                thermalStatus = status,
                batteryTempC = tempC,
                capPct = 0.60,
                throttled = true,
                reason = "Nhiệt độ tăng (${String.format("%.1f", tempC)}°C, status=$status) -> hạ trần đóng góp xuống 60%"
            )
            else -> ThermalSnapshot(
                thermalStatus = status,
                batteryTempC = tempC,
                capPct = 1.0,
                throttled = false,
                reason = "Nhiệt độ bình thường (${String.format("%.1f", tempC)}°C)"
            )
        }

        if (snap.throttled) {
            DuoLogger.log("warn", "system", "Bonding ThermalGuard active", snap.reason)
        }
        return snap
    }
}
