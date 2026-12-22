package com.duo.remote.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHotspotManagerTest {

    @Test
    fun ignoresHiddenVolteImsCellularWhenMobileDataIsOff() {
        // Huawei EMUI/HarmonyOS (MNA-AL00) & Xiaomi keep an IMS/VoLTE TRANSPORT_CELLULAR network
        // with a carrier IPv4 even when Wi-Fi and Mobile Data are both OFF, but WITHOUT NET_CAPABILITY_INTERNET.
        assertFalse(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = false,
                hasCellular = true,
                hasEthernet = false,
                hasInternet = false,
                isNotRestricted = true,
                isNotVpn = true,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
    }

    @Test
    fun ignoresRestrictedOrSuspendedOrVpnOnlyNetworks() {
        assertFalse(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = false,
                hasCellular = true,
                hasEthernet = false,
                hasInternet = true,
                isNotRestricted = false,
                isNotVpn = true,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
        assertFalse(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = true,
                hasCellular = false,
                hasEthernet = false,
                hasInternet = true,
                isNotRestricted = true,
                isNotVpn = false,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
        assertFalse(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = false,
                hasCellular = true,
                hasEthernet = false,
                hasInternet = true,
                isNotRestricted = true,
                isNotVpn = true,
                isNotSuspended = false,
                hasUsableIpv4 = true
            )
        )
    }

    @Test
    fun detectsRealWifiCellularAndEthernetNetworks() {
        assertTrue(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = true,
                hasCellular = false,
                hasEthernet = false,
                hasInternet = true,
                isNotRestricted = true,
                isNotVpn = true,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
        assertTrue(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = false,
                hasCellular = true,
                hasEthernet = false,
                hasInternet = true,
                isNotRestricted = true,
                isNotVpn = true,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
        assertTrue(
            LocalHotspotManager.isExternalInternetNetwork(
                hasWifi = false,
                hasCellular = false,
                hasEthernet = true,
                hasInternet = true,
                isNotRestricted = true,
                isNotVpn = true,
                isNotSuspended = true,
                hasUsableIpv4 = true
            )
        )
    }
}
