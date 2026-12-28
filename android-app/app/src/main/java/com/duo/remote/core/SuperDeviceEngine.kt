package com.duo.remote.core

import com.duo.remote.network.SyncedAccountDevice

enum class SuperDeviceFormFactor {
    LAPTOP, PHONE, TABLET, TV, SPEAKER
}

/**
 * Optimal transport route automatically selected by DUO (fastest & smoothest first):
 * 1. USB          — Direct USB / Type-C cable (0ms latency)
 * 2. LAN          — Direct Wi-Fi / Hotspot LAN (<5ms latency)
 * 3. DIRECT_VPN   — Direct Tailscale / WireGuard / ZeroTier TCP+UDP
 * 4. INTERNET_RDP — Embedded FreeRDP 3.34.1 over Iroh 1.7.0 P2P QUIC (best for remote Windows!)
 * 5. INTERNET_DUO — DUO H.264 over Iroh P2P QUIC / Encrypted Tunnel (remote Android / non-RDP Windows)
 * 6. OFFLINE      — Known device sleeping/unreachable (1-tap Wake)
 */
enum class SmartRouteKind {
    USB, LAN, DIRECT_VPN, INTERNET_RDP, INTERNET_DUO, OFFLINE
}

data class SuperDeviceNode(
    val key: String,
    val name: String,
    val os: String, // "windows" | "android"
    val formFactor: SuperDeviceFormFactor,
    val connected: Boolean,
    val online: Boolean,
    val route: SmartRouteKind,
    val routeBadge: String,
    val rttMs: Int = 0,
    val isActiveHostConnection: Boolean = false,
    val hostClient: AndroidHostClient? = null,
    val discoveredHost: DiscoveredHost? = null,
    val accountDevice: SyncedAccountDevice? = null,
    val lanIp: String = "",
    val lanPort: Int = DuoProtocol.HUB_PORT
)

object SuperDeviceEngine {

    fun classifyFormFactor(
        name: String,
        os: String,
        screenWidth: Int = 0,
        screenHeight: Int = 0
    ): SuperDeviceFormFactor {
        if (os.equals("windows", ignoreCase = true)) return SuperDeviceFormFactor.LAPTOP
        val n = name.lowercase()
        if (n.contains("tv") || n.contains("mitv") || n.contains("vision") ||
            n.contains("mibox") || n.contains("shield") || n.contains("bravia") ||
            n.contains("chromecast") || n.contains("firetv")
        ) {
            return SuperDeviceFormFactor.TV
        }
        if (n.contains("pad") || n.contains("tab") || n.contains("m2105k81") ||
            n.contains("matepad") || n.contains("ipad") || n.contains("surface")
        ) {
            return SuperDeviceFormFactor.TABLET
        }
        if (n.contains("speaker") || n.contains("audio") || n.contains("buds") || n.contains("pods")) {
            return SuperDeviceFormFactor.SPEAKER
        }
        if (screenWidth > 0 && screenHeight > 0) {
            val longSide = maxOf(screenWidth, screenHeight)
            val shortSide = minOf(screenWidth, screenHeight)
            val ratio = longSide.toFloat() / shortSide.coerceAtLeast(1).toFloat()
            if (shortSide >= 1200 && ratio <= 1.68f) return SuperDeviceFormFactor.TABLET
        }
        return SuperDeviceFormFactor.PHONE
    }

    fun normalizeMatchKey(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw.trim().lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    fun formatRouteBadge(route: SmartRouteKind, connected: Boolean): String = when (route) {
        SmartRouteKind.USB -> "USB"
        SmartRouteKind.LAN -> if (connected) "Wi-Fi" else "LAN"
        SmartRouteKind.DIRECT_VPN -> "VPN"
        SmartRouteKind.INTERNET_RDP -> "RDP"
        SmartRouteKind.INTERNET_DUO -> "4G"
        SmartRouteKind.OFFLINE -> "Ngủ"
    }

    fun pickBestRoute(
        hasUsb: Boolean,
        hasLan: Boolean,
        hasDirectVpn: Boolean,
        os: String,
        rdpEnabled: Boolean,
        hasInternetChannel: Boolean,
        online: Boolean
    ): SmartRouteKind {
        if (hasUsb) return SmartRouteKind.USB
        if (hasLan) return SmartRouteKind.LAN
        if (hasDirectVpn) return SmartRouteKind.DIRECT_VPN
        if (online && hasInternetChannel) {
            return if (os.equals("windows", ignoreCase = true) && rdpEnabled) {
                SmartRouteKind.INTERNET_RDP
            } else {
                SmartRouteKind.INTERNET_DUO
            }
        }
        return SmartRouteKind.OFFLINE
    }

    /**
     * Unifies and deduplicates ALL devices visible to Android DUO:
     * active Host connection, connected Host Clients, LAN/USB/Hotspot discovered hosts,
     * and Gmail/Phone Account-Synced devices.
     */
    fun buildAndroidSuperDevices(
        state: DuoUiState,
        hostClients: List<AndroidHostClient>,
        discoveredHosts: List<DiscoveredHost>,
        accountDevices: List<SyncedAccountDevice>,
        localPeerId: String = "",
        localDeviceName: String = ""
    ): List<SuperDeviceNode> {
        val selfPeerNorm = normalizeMatchKey(localPeerId)
        val selfNameNorm = normalizeMatchKey(localDeviceName)
        val list = mutableListOf<SuperDeviceNode>()

        fun findExisting(
            peerId: String? = null,
            deviceId: String? = null,
            ip: String? = null,
            name: String? = null,
            os: String? = null
        ): Int {
            val pid = normalizeMatchKey(peerId)
            val did = normalizeMatchKey(deviceId)
            val cleanIp = ip?.trim().orEmpty()
            val nNorm = normalizeMatchKey(name)
            return list.indexOfFirst { cur ->
                if (pid.isNotEmpty() && (
                        normalizeMatchKey(cur.hostClient?.peerId) == pid ||
                        normalizeMatchKey(cur.discoveredHost?.peerId) == pid ||
                        normalizeMatchKey(cur.accountDevice?.deviceKey) == pid
                    )
                ) return@indexOfFirst true

                if (did.isNotEmpty() && (
                        normalizeMatchKey(cur.accountDevice?.deviceId) == did ||
                        normalizeMatchKey(cur.accountDevice?.deviceKey) == did ||
                        (cur.isActiveHostConnection && normalizeMatchKey(state.remoteDeviceId) == did)
                    )
                ) return@indexOfFirst true

                if (cleanIp.isNotEmpty() && cleanIp != "127.0.0.1" && cleanIp != "localhost" && (
                        cur.lanIp == cleanIp ||
                        cur.hostClient?.ip == cleanIp ||
                        cur.discoveredHost?.ip == cleanIp ||
                        cur.accountDevice?.lanIp == cleanIp
                    )
                ) return@indexOfFirst true

                if (nNorm.length >= 3 && normalizeMatchKey(cur.name) == nNorm &&
                    (os.isNullOrBlank() || cur.os.equals(os, ignoreCase = true))
                ) return@indexOfFirst true

                false
            }
        }

        // 1. Currently connected Host (when Android is client of a Windows PC or another Android)
        if (state.connected && state.hostName.isNotBlank()) {
            val isUsb = state.transport.contains("USB", ignoreCase = true) ||
                state.hostIp == "127.0.0.1" || state.hostIp == "localhost"
            val isRemote = state.transport.contains("Internet", ignoreCase = true) ||
                state.transport.contains("4G", ignoreCase = true) ||
                state.transport.contains("Cloud", ignoreCase = true) ||
                state.httpBaseUrl.startsWith("https://")
            val route = when {
                isUsb -> SmartRouteKind.USB
                isRemote -> SmartRouteKind.INTERNET_DUO
                else -> SmartRouteKind.LAN
            }
            list.add(
                SuperDeviceNode(
                    key = "active:${state.remoteDeviceId.ifBlank { state.hostIp.ifBlank { state.hostName } }}",
                    name = state.hostName,
                    os = state.remoteOs.ifBlank { "windows" },
                    formFactor = classifyFormFactor(state.hostName, state.remoteOs, state.hostWidth, state.hostHeight),
                    connected = true,
                    online = true,
                    route = route,
                    routeBadge = formatRouteBadge(route, true),
                    rttMs = state.rttMs,
                    isActiveHostConnection = true,
                    lanIp = if (state.hostIp == "127.0.0.1") "" else state.hostIp,
                    lanPort = state.hostPort
                )
            )
        }

        // 2. Connected clients when THIS Android device is acting as Host
        for (hc in hostClients) {
            val idx = findExisting(peerId = hc.peerId, ip = hc.ip, name = hc.deviceName, os = hc.platform)
            val isUsb = hc.ip == "127.0.0.1" || hc.ip == "localhost"
            val route = if (isUsb) SmartRouteKind.USB else SmartRouteKind.LAN
            if (idx >= 0) {
                val cur = list[idx]
                list[idx] = cur.copy(
                    connected = true,
                    online = true,
                    hostClient = hc,
                    route = if (isUsb) SmartRouteKind.USB else cur.route,
                    routeBadge = formatRouteBadge(if (isUsb) SmartRouteKind.USB else cur.route, true)
                )
            } else {
                list.add(
                    SuperDeviceNode(
                        key = "client:${hc.peerId}",
                        name = hc.deviceName,
                        os = hc.platform.ifBlank { "android" },
                        formFactor = classifyFormFactor(hc.deviceName, hc.platform),
                        connected = true,
                        online = true,
                        route = route,
                        routeBadge = formatRouteBadge(route, true),
                        hostClient = hc,
                        lanIp = if (isUsb) "" else hc.ip,
                        lanPort = if (hc.platform == "windows") DuoProtocol.HUB_PORT else DuoProtocol.ANDROID_HUB_PORT
                    )
                )
            }
        }

        // 3. Discovered LAN / USB / Hotspot devices
        for (dh in discoveredHosts) {
            if (selfPeerNorm.isNotEmpty() && normalizeMatchKey(dh.peerId) == selfPeerNorm) continue
            val isUsb = dh.transport.equals("usb", ignoreCase = true) ||
                dh.ip == "127.0.0.1" || dh.ip == "localhost"
            val idx = findExisting(peerId = dh.peerId, ip = dh.ip, name = dh.name, os = dh.os)
            if (idx >= 0) {
                val cur = list[idx]
                val nextRoute = when {
                    isUsb || cur.route == SmartRouteKind.USB -> SmartRouteKind.USB
                    dh.online -> SmartRouteKind.LAN
                    else -> cur.route
                }
                list[idx] = cur.copy(
                    discoveredHost = dh,
                    online = cur.online || dh.online,
                    route = nextRoute,
                    routeBadge = formatRouteBadge(nextRoute, cur.connected),
                    lanIp = cur.lanIp.ifBlank { if (dh.ip == "127.0.0.1") "" else dh.ip },
                    lanPort = if (dh.port > 0) dh.port else cur.lanPort
                )
            } else {
                val route = when {
                    isUsb -> SmartRouteKind.USB
                    dh.online -> SmartRouteKind.LAN
                    else -> SmartRouteKind.OFFLINE
                }
                list.add(
                    SuperDeviceNode(
                        key = "lan:${dh.peerId.ifBlank { dh.ip.ifBlank { dh.name } }}",
                        name = dh.name.ifBlank { dh.ip },
                        os = dh.os.ifBlank { "windows" },
                        formFactor = classifyFormFactor(dh.name, dh.os, dh.screenWidth, dh.screenHeight),
                        connected = false,
                        online = dh.online || isUsb,
                        route = route,
                        routeBadge = formatRouteBadge(route, false),
                        discoveredHost = dh,
                        lanIp = dh.ip,
                        lanPort = dh.port.takeIf { it > 0 } ?: DuoProtocol.HUB_PORT
                    )
                )
            }
        }

        // 4. Account-Synced devices (Gmail / Phone — brings remote 4G/Internet devices onto the exact same radar!)
        for (dev in accountDevices) {
            if (dev.isSelf) continue
            if (selfPeerNorm.isNotEmpty() && normalizeMatchKey(dev.deviceKey) == selfPeerNorm) continue
            if (selfNameNorm.isNotEmpty() && normalizeMatchKey(dev.deviceName) == selfNameNorm && dev.os == "android") {
                continue
            }
            val hasDirectVpn = dev.directHosts.any { it.kind == "vpn" }
            val hasInternet = dev.irohAddr.isNotBlank() || dev.tunnelUrl.isNotBlank() ||
                (dev.deviceId.isNotBlank() && dev.internetPassword.isNotBlank())
            val idx = findExisting(
                peerId = dev.deviceKey,
                deviceId = dev.deviceId,
                ip = dev.lanIp,
                name = dev.deviceName,
                os = dev.os
            )
            if (idx >= 0) {
                val cur = list[idx]
                val nextRoute = if (cur.route == SmartRouteKind.OFFLINE && dev.online) {
                    pickBestRoute(
                        hasUsb = false,
                        hasLan = false,
                        hasDirectVpn = hasDirectVpn,
                        os = dev.os,
                        rdpEnabled = dev.rdpEnabled,
                        hasInternetChannel = hasInternet,
                        online = dev.online
                    )
                } else {
                    cur.route
                }
                list[idx] = cur.copy(
                    accountDevice = dev,
                    online = cur.online || dev.online,
                    route = nextRoute,
                    routeBadge = formatRouteBadge(nextRoute, cur.connected),
                    lanIp = cur.lanIp.ifBlank { dev.lanIp },
                    lanPort = if (cur.lanPort > 0) cur.lanPort else dev.port
                )
            } else {
                val route = pickBestRoute(
                    hasUsb = false,
                    hasLan = false,
                    hasDirectVpn = hasDirectVpn,
                    os = dev.os,
                    rdpEnabled = dev.rdpEnabled,
                    hasInternetChannel = hasInternet,
                    online = dev.online
                )
                list.add(
                    SuperDeviceNode(
                        key = "acct:${dev.deviceKey.ifBlank { dev.deviceId.ifBlank { dev.deviceName } }}",
                        name = dev.deviceName.ifBlank { dev.deviceId },
                        os = dev.os.ifBlank { "windows" },
                        formFactor = classifyFormFactor(dev.deviceName, dev.os, dev.screenWidth, dev.screenHeight),
                        connected = false,
                        online = dev.online,
                        route = route,
                        routeBadge = formatRouteBadge(route, false),
                        accountDevice = dev,
                        lanIp = dev.lanIp,
                        lanPort = dev.port.takeIf { it > 0 } ?: DuoProtocol.HUB_PORT
                    )
                )
            }
        }

        val rank = mapOf(
            SmartRouteKind.USB to 0,
            SmartRouteKind.LAN to 1,
            SmartRouteKind.DIRECT_VPN to 2,
            SmartRouteKind.INTERNET_RDP to 3,
            SmartRouteKind.INTERNET_DUO to 4,
            SmartRouteKind.OFFLINE to 5
        )
        val sorted = list.sortedWith(
            compareBy<SuperDeviceNode>(
                { !it.connected },
                { !it.online },
                { rank[it.route] ?: 9 },
                { it.name.lowercase() }
            )
        )
        val seenKeys = HashSet<String>(sorted.size)
        return sorted.mapIndexed { idx, node ->
            val baseKey = node.key.ifBlank { "node_$idx" }
            if (seenKeys.add(baseKey)) {
                if (baseKey == node.key) node else node.copy(key = baseKey)
            } else {
                val unique = "${baseKey}_$idx"
                seenKeys.add(unique)
                node.copy(key = unique)
            }
        }
    }
}
