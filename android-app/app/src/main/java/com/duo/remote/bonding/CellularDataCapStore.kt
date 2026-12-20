package com.duo.remote.bonding

import android.content.Context
import android.content.SharedPreferences

/**
 * Persists Cellular Data Cap configuration, live usage counters, first-time 4G/5G cost warning consent,
 * and last Dual-NIC Self-Test diagnostics for Android Bonding Workers.
 */
class CellularDataCapStore(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Cellular Data Cap in MB (default 1024 MB; 0 = unlimited). */
    var capMb: Long
        get() = prefs.getLong(KEY_CAP_MB, DEFAULT_CAP_MB)
        set(value) {
            prefs.edit().putLong(KEY_CAP_MB, value.coerceAtLeast(0L)).apply()
        }

    var usedBytes: Long
        get() = prefs.getLong(KEY_USED_BYTES, 0L)
        private set(value) {
            prefs.edit().putLong(KEY_USED_BYTES, value.coerceAtLeast(0L)).apply()
        }

    var carrierCostWarningAccepted: Boolean
        get() = prefs.getBoolean(KEY_WARNING_ACCEPTED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WARNING_ACCEPTED, value).apply()
        }

    var lastSelfTestJson: String?
        get() = prefs.getString(KEY_LAST_SELFTEST, null)
        set(value) {
            prefs.edit().putString(KEY_LAST_SELFTEST, value).apply()
        }

    @Synchronized
    fun addTransferredBytes(deltaBytes: Long): Boolean {
        if (deltaBytes > 0) {
            usedBytes += deltaBytes
        }
        return isCapReached()
    }

    @Synchronized
    fun resetUsage() {
        usedBytes = 0L
    }

    fun isCapReached(): Boolean {
        val limitMb = capMb
        if (limitMb <= 0L) return false
        return usedBytes >= limitMb * 1024L * 1024L
    }

    fun usedMb(): Double = usedBytes.toDouble() / (1024.0 * 1024.0)

    fun remainingMb(): Double {
        val limitMb = capMb
        if (limitMb <= 0L) return Double.POSITIVE_INFINITY
        return (limitMb - usedMb()).coerceAtLeast(0.0)
    }

    companion object {
        private const val PREFS_NAME = "duo_bonding_worker_prefs"
        private const val KEY_CAP_MB = "cellular_cap_mb"
        private const val KEY_USED_BYTES = "cellular_used_bytes"
        private const val KEY_WARNING_ACCEPTED = "carrier_cost_warning_accepted"
        private const val KEY_LAST_SELFTEST = "last_dual_nic_selftest_json"
        const val DEFAULT_CAP_MB = 1024L // 1 GB default safety cap
    }
}
