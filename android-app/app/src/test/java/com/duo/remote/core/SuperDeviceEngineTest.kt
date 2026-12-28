package com.duo.remote.core

import com.duo.remote.network.DirectRdpHost
import com.duo.remote.network.SyncedAccountDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperDeviceEngineTest {

    @Test
    fun deduplicatesLaptopSeenViaUsbLanAndAccountSyncAndPrefersUsb() {
        val state = DuoUiState(
            connected = true,
            hostIp = "127.0.0.1",
            hostPort = 19840,
            hostName = "Administrator",
            remoteOs = "windows",
            transport = "USB 0ms",
            rttMs = 1
        )
        val lanHost = DiscoveredHost(
            name = "Administrator",
            ip = "192.168.1.100",
            port = 19840,
            screenWidth = 1920,
            screenHeight = 1080,
            lastSeenMs = 1000L,
            online = true,
            os = "windows"
        )
        val acctDev = SyncedAccountDevice(
            deviceKey = "win-772332932",
            deviceId = "772-332-932",
            deviceName = "Administrator",
            os = "windows",
            lanIp = "192.168.1.100",
            port = 19840,
            screenWidth = 1920,
            screenHeight = 1080,
            irohAddr = "{\"id\":\"abc\"}",
            internetToken = "tok",
            rdpEnabled = true,
            online = true
        )

        val nodes = SuperDeviceEngine.buildAndroidSuperDevices(
            state = state,
            hostClients = emptyList(),
            discoveredHosts = listOf(lanHost),
            accountDevices = listOf(acctDev)
        )

        assertEquals(1, nodes.size)
        assertTrue(nodes[0].connected)
        assertEquals(SmartRouteKind.USB, nodes[0].route)
        assertEquals(SuperDeviceFormFactor.LAPTOP, nodes[0].formFactor)
        assertEquals("192.168.1.100", nodes[0].lanIp)
    }

    @Test
    fun selectsInternetRdpForRemoteWindowsAndDuoForRemoteAndroid() {
        val winRemote = SyncedAccountDevice(
            deviceKey = "win-home",
            deviceId = "772332932",
            deviceName = "Work Laptop",
            os = "windows",
            lanIp = "192.168.1.100",
            port = 19840,
            screenWidth = 1920,
            screenHeight = 1080,
            irohAddr = "{\"id\":\"abc\"}",
            internetToken = "tok",
            rdpEnabled = true,
            online = true
        )
        val androidRemote = SyncedAccountDevice(
            deviceKey = "and-tab",
            deviceId = "and-tab",
            deviceName = "HUAWEI MatePad Pro",
            os = "android",
            lanIp = "192.168.1.44",
            port = 19841,
            screenWidth = 2560,
            screenHeight = 1600,
            tunnelUrl = "https://demo.trycloudflare.com",
            internetToken = "tok2",
            rdpEnabled = false,
            online = true
        )
        val vpnWin = SyncedAccountDevice(
            deviceKey = "win-vpn",
            deviceId = "111222333",
            deviceName = "Studio PC",
            os = "windows",
            lanIp = "10.0.0.5",
            port = 19840,
            screenWidth = 2560,
            screenHeight = 1440,
            directHosts = listOf(DirectRdpHost("100.88.1.2", 3389, "vpn")),
            rdpEnabled = true,
            online = true
        )

        val nodes = SuperDeviceEngine.buildAndroidSuperDevices(
            state = DuoUiState(),
            hostClients = emptyList(),
            discoveredHosts = emptyList(),
            accountDevices = listOf(androidRemote, winRemote, vpnWin)
        )

        assertEquals(3, nodes.size)
        // Sorted by speed priority: DIRECT_VPN -> INTERNET_RDP -> INTERNET_DUO
        assertEquals("Studio PC", nodes[0].name)
        assertEquals(SmartRouteKind.DIRECT_VPN, nodes[0].route)
        assertEquals("Work Laptop", nodes[1].name)
        assertEquals(SmartRouteKind.INTERNET_RDP, nodes[1].route)
        assertEquals("HUAWEI MatePad Pro", nodes[2].name)
        assertEquals(SmartRouteKind.INTERNET_DUO, nodes[2].route)
        assertEquals(SuperDeviceFormFactor.TABLET, nodes[2].formFactor)
    }

    @Test
    fun keepsTwinSameModelDevicesSeparateWhenPeerIdOrSerialDiffersAndMergesAliasWithModel() {
        val hub1 = DiscoveredHost(
            name = "HTC 5G Hub",
            ip = "192.168.1.33",
            port = 19843,
            screenWidth = 2560,
            screenHeight = 1440,
            lastSeenMs = 1000L,
            online = true,
            os = "android",
            peerId = "and-a19e93c3"
        )
        val hub2 = DiscoveredHost(
            name = "HTC 5G Hub",
            ip = "192.168.1.32",
            port = 19843,
            screenWidth = 2560,
            screenHeight = 1440,
            lastSeenMs = 1000L,
            online = false,
            os = "android",
            peerId = "and-6398a93f"
        )
        val mipadLan = DiscoveredHost(
            name = "Mipad 5",
            ip = "192.168.1.147",
            port = 19843,
            screenWidth = 1600,
            screenHeight = 2560,
            lastSeenMs = 1000L,
            online = true,
            os = "android",
            peerId = "and-7185241b"
        )
        val mipadAcct = SyncedAccountDevice(
            deviceKey = "and-7185241b",
            deviceId = "and-7185241b",
            hardwareSerial = "64f97dd3",
            deviceName = "M2105K81AC",
            os = "android",
            lanIp = "10.0.0.15",
            port = 19843,
            screenWidth = 1600,
            screenHeight = 2560,
            online = true
        )

        val nodes = SuperDeviceEngine.buildAndroidSuperDevices(
            state = DuoUiState(),
            hostClients = emptyList(),
            discoveredHosts = listOf(hub1, hub2, mipadLan),
            accountDevices = listOf(mipadAcct)
        )

        assertEquals(3, nodes.size)
        val mipad = nodes.first { it.canonicalPeerId == "and-7185241b" }
        assertEquals("Mipad 5", mipad.name)
        assertEquals("64f97dd3", mipad.hardwareSerial)
    }
}
