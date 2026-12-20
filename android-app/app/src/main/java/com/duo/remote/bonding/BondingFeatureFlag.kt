package com.duo.remote.bonding

import bonding.Bonding

/**
 * Milestone 0 skeleton bridge & feature flag for DUO Adaptive Bonding on Android.
 * Strictly OFF by default; contains NO VpnService, NO routing changes, and NO
 * interaction with legacy NetMeshEngine.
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

    fun emergencyOffNoop(): Int = Bonding.emergencyOff().toInt()
}
