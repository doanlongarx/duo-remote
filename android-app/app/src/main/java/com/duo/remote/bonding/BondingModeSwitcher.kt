package com.duo.remote.bonding

import android.content.Context
import android.content.Intent
import com.duo.remote.core.DuoLogger
import com.duo.remote.network.NetMeshEngine
import java.net.ServerSocket

/**
 * Clean switcher between legacy NetMeshEngine (:19843) and DUO Adaptive Bonding (Milestone 3).
 *
 * - When DUO_ADAPTIVE_BONDING_ENABLED = false: keeps legacy NetMeshEngine intact.
 * - When DUO_ADAPTIVE_BONDING_ENABLED = true: stops NetMeshEngine and verifies port :19843 is
 *   completely released BEFORE starting Adaptive Bonding Host/Worker engines.
 * - Emergency Off operates independently of Scheduler to restore Direct Mode immediately.
 */
object BondingModeSwitcher {
    @Synchronized
    fun applyMode(context: Context, adaptiveBondingEnabled: Boolean, legacyNetMesh: NetMeshEngine?): Boolean {
        return if (adaptiveBondingEnabled) {
            // Stop legacy NetMeshEngine first so port :19843 is freed cleanly.
            legacyNetMesh?.stopProxy()
            val portFreed = waitUntilPortFree(NetMeshEngine.PROXY_PORT, timeoutMs = 1500L)
            DuoLogger.log(
                if (portFreed) "info" else "warn",
                "network",
                "BondingModeSwitcher -> Adaptive Bonding ON (legacy NetMesh stopped)",
                "port19843Freed=$portFreed"
            )
            portFreed
        } else {
            // Tear down Adaptive Bonding first, then restore legacy NetMeshEngine.
            emergencyOff(context)
            legacyNetMesh?.startProxy()
            DuoLogger.log("info", "network", "BondingModeSwitcher -> Direct/Legacy NetMesh restored")
            true
        }
    }

    /**
     * Independent Emergency Off: tears down TUN, tunnels, and foreground services immediately.
     */
    fun emergencyOff(context: Context) {
        AdaptiveBondingBridge.emergencyOffNoop()
        runCatching {
            context.startService(
                Intent(context, DuoBondingVpnService::class.java).apply {
                    action = DuoBondingVpnService.ACTION_EMERGENCY_OFF
                }
            )
        }
        runCatching {
            context.startService(
                Intent(context, BondingWorkerService::class.java).apply {
                    action = BondingWorkerService.ACTION_STOP
                }
            )
        }
    }

    fun isPortFree(port: Int): Boolean {
        return try {
            ServerSocket(port).use { true }
        } catch (_: Throwable) {
            false
        }
    }

    private fun waitUntilPortFree(port: Int, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isPortFree(port)) return true
            try {
                Thread.sleep(40L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return isPortFree(port)
    }
}
