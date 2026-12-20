package com.duo.remote.bonding

import bonding.Bonding
import bonding.HostSocketProtector
import bonding.SocketBinder

/**
 * Milestone 1 & 2 bridge & feature flag for DUO Adaptive Bonding on Android.
 * Strictly OFF by default (`DUO_ADAPTIVE_BONDING_ENABLED = false`); contains NO VpnService,
 * NO routing changes, and NO interaction with legacy NetMeshEngine.
 */
object BondingFeatureFlag {
    const val FLAG_NAME: String = "DUO_ADAPTIVE_BONDING_ENABLED"
    const val DUO_ADAPTIVE_BONDING_ENABLED: Boolean = false

    const val VPS_FLAG_NAME: String = "DUO_TRUE_BONDING_VPS_ENABLED"
    const val DUO_TRUE_BONDING_VPS_ENABLED: Boolean = false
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

    fun isVPSTrueBondingEnabled(): Boolean = BondingFeatureFlag.DUO_TRUE_BONDING_VPS_ENABLED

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

    fun setSocketBinder(binder: SocketBinder?) = Bonding.setAndroidSocketBinder(binder)

    fun setAndroidHostSocketProtector(protector: HostSocketProtector?) =
        Bonding.setAndroidHostSocketProtector(protector)

    fun startAndroidHostTun(tunFd: Int, mtu: Int = 1380): String =
        Bonding.startAndroidHostTun(tunFd.toLong(), mtu.toLong(), isEnabled())

    fun stopAndroidHostTun() = Bonding.stopAndroidHostTun()

    fun getPacketEngineStatsJson(): String = Bonding.getPacketEngineStatsJson()

    fun isVPSEnabledDefault(): Boolean = Bonding.isVPSEnabledDefault()

    fun startVPSTrueBondingJson(optsJson: String, runtimeEnabled: Boolean = isVPSTrueBondingEnabled()): String =
        Bonding.startVPSTrueBondingJson(optsJson, runtimeEnabled)

    fun stopVPSTrueBonding(): String = Bonding.stopVPSTrueBonding()

    fun getVPSStatusJson(): String = Bonding.getVPSStatusJson()

    fun startWorkerVPSForwarderJson(optsJson: String, runtimeEnabled: Boolean = isVPSTrueBondingEnabled()): String =
        Bonding.startWorkerVPSForwarderJson(optsJson, runtimeEnabled)

    fun stopWorkerVPSForwarder() = Bonding.stopWorkerVPSForwarder()

    fun startWorkerTunnelWithOptionsJson(optsJson: String, runtimeEnabled: Boolean = isEnabled()): String =
        Bonding.startWorkerTunnelWithOptionsJson(optsJson, runtimeEnabled)

    fun listHostLocalPathsJson(): String = Bonding.listHostLocalPathsJson()

    fun updateAndroidLocalInterfacesJson(ifacesJson: String): String =
        Bonding.updateAndroidLocalInterfacesJson(ifacesJson)

    fun getSchedulerSnapshotJson(): String = Bonding.getSchedulerSnapshotJson()

    fun setSchedulerConfig(goodputCapPct: Double = 0.90, bloatThresholdMs: Double = 18.0) =
        Bonding.setSchedulerConfig(goodputCapPct, bloatThresholdMs)

    fun evaluateWorkerDedupJson(hostJson: String, workerJson: String): String =
        Bonding.evaluateWorkerDedupJson(hostJson, workerJson)

    fun updateWorkerThermalAndCap(workerId: String, thermalCapPct: Double, dataCapReached: Boolean) =
        Bonding.updateWorkerThermalAndCap(workerId, thermalCapPct, dataCapReached)

    fun emergencyOffNoop(): Int = Bonding.emergencyOff().toInt()
}
