package com.duo.remote.bonding

import bonding.Bonding

/**
 * Milestone 1 bridge & feature flag for DUO Adaptive Bonding on Android.
 * Strictly OFF by default (`DUO_ADAPTIVE_BONDING_ENABLED = false`); contains NO VpnService,
 * NO routing changes, and NO interaction with legacy NetMeshEngine.
 */
object BondingFeatureFlag {
    const val FLAG_NAME: String = "DUO_ADAPTIVE_BONDING_ENABLED"
    const val DUO_ADAPTIVE_BONDING_ENABLED: Boolean = false
}

data class AdaptiveBondingStubInfo(
    val flagName: String,
    val enabled: Boolean,
    val coreVersion: String,
    val defaultEnabledInCore: Boolean,
    val statusJson: String
)

object AdaptiveBondingBridge {
    fun isEnabled(): Boolean = BondingFeatureFlag.DUO_ADAPTIVE_BONDING_ENABLED

    /**
     * Safe read-only probe verifying that duo_bonding.aar (gomobile) links and runs cleanly.
     */
    fun probeStub(): AdaptiveBondingStubInfo {
        return AdaptiveBondingStubInfo(
            flagName = BondingFeatureFlag.FLAG_NAME,
            enabled = isEnabled(),
            coreVersion = Bonding.getVersion(),
            defaultEnabledInCore = Bonding.isEnabledDefault(),
            statusJson = Bonding.getStatusJson()
        )
    }

    fun initTrustStore(filePath: String): String = Bonding.initTrustStore(filePath)

    fun parseQrUri(uri: String): String = Bonding.parseQRURI(uri)

    fun createQrFallback(hostIp: String, port: Int, hostId: String, hostName: String, ttlSec: Int = 180): String =
        Bonding.createQRFallback(hostIp, port.toLong(), hostId, hostName, ttlSec.toLong())

    fun startWorkerTunnel(
        hostAddr: String,
        workerId: String,
        deviceName: String,
        secretHex: String
    ): String = Bonding.startWorkerTunnel(hostAddr, workerId, deviceName, "android", secretHex, isEnabled())

    fun stopWorkerTunnel() = Bonding.stopWorkerTunnel()

    fun emergencyOffNoop(): Int = Bonding.emergencyOff().toInt()
}
