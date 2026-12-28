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
    val displayIndex: Int = 2,
    val canonicalPeerId: String = "",
    val hardwareSerial: String = "",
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

    fun normalizeHardwareSerial(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isBlank() || s.equals("unknown", true) || s.equals("none", true)) return ""
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}:\\d+$").matches(s)) return ""
        return s.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    private fun extractRealCanonicalId(raw: String?): String {
        val s = raw?.trim().orEmpty()
        if (s.isBlank()) return ""
        if (Regex("^(ip-|usb:|lan:|acct:|client:|active:)", RegexOption.IGNORE_CASE).containsMatchIn(s)) return ""
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?$").matches(s)) return ""
        return normalizeMatchKey(s)
    }

    private fun isLikelyRawModelCode(name: String): Boolean {
        val clean = name.trim()
        if (clean.isBlank()) return true
        return Regex("^[A-Z]{2,5}[-_]?[A-Z0-9]{4,}$").matches(clean) && !clean.contains(' ')
    }

    private fun choosePreferredName(currentName: String, incomingName: String): String {
        val cur = currentName.trim()
        val inc = incomingName.trim()
        if (cur.isBlank()) return inc.ifBlank { "Device" }
        if (inc.isBlank()) return cur
        val curRaw = isLikelyRawModelCode(cur)
        val incRaw = isLikelyRawModelCode(inc)
        if (curRaw && !incRaw) return inc
        if (!curRaw && incRaw) return cur
        return cur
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
     * Unifies and deduplicates ALL devices visible to Android DUO using strict Hardware Serial
     * & Canonical Peer ID matching:
     *   - Same hardwareSerial OR same canonical peerId -> ALWAYS 1 device (preserves friendly alias).
     *   - Different hardwareSerial OR different canonical peerId -> ALWAYS 2 distinct devices (Twin Device Shield!).
     */
    fun buildAndroidSuperDevices(
        state: DuoUiState,
        hostClients: List<AndroidHostClient>,
        discoveredHosts: List<DiscoveredHost>,
        accountDevices: List<SyncedAccountDevice>,
        localPeerId: String = "",
        localDeviceName: String = ""
    ): List<SuperDeviceNode> {
        val selfPeerNorm = extractRealCanonicalId(localPeerId)
        val selfNameNorm = normalizeMatchKey(localDeviceName)
        val list = mutableListOf<SuperDeviceNode>()

        fun getNodeIds(cur: SuperDeviceNode): Set<String> {
            val out = LinkedHashSet<String>()
            for (raw in listOf(
                cur.canonicalPeerId,
                cur.hostClient?.peerId,
                cur.discoveredHost?.peerId,
                cur.accountDevice?.deviceKey,
                cur.accountDevice?.deviceId,
                if (cur.isActiveHostConnection) state.remoteDeviceId else null
            )) {
                val id = extractRealCanonicalId(raw)
                if (id.isNotEmpty()) out.add(id)
            }
            return out
        }

        fun getNodeSerial(cur: SuperDeviceNode): String =
            normalizeHardwareSerial(
                cur.hardwareSerial.ifBlank { cur.accountDevice?.hardwareSerial.orEmpty() }
            )

        fun findExisting(
            peerId: String? = null,
            deviceId: String? = null,
            hardwareSerial: String? = null,
            ip: String? = null,
            name: String? = null,
            os: String? = null
        ): Int {
            val candSerial = normalizeHardwareSerial(hardwareSerial)
            val candIds = LinkedHashSet<String>().apply {
                extractRealCanonicalId(peerId).takeIf { it.isNotEmpty() }?.let { add(it) }
                extractRealCanonicalId(deviceId).takeIf { it.isNotEmpty() }?.let { add(it) }
            }
            val cleanIp = ip?.trim().orEmpty().takeIf { it != "127.0.0.1" && it != "localhost" }.orEmpty()
            val nNorm = normalizeMatchKey(name)

            fun conflicts(cur: SuperDeviceNode): Boolean {
                if (!os.isNullOrBlank() && !cur.os.equals(os, ignoreCase = true)) return true
                val exSerial = getNodeSerial(cur)
                if (candSerial.isNotEmpty() && exSerial.isNotEmpty() && candSerial != exSerial) return true
                val exIds = getNodeIds(cur)
                if (candIds.isNotEmpty() && exIds.isNotEmpty() && exIds.none { it in candIds }) return true
                return false
            }

            // Pass 1: Exact hardware serial
            if (candSerial.isNotEmpty()) {
                val i = list.indexOfFirst { !conflicts(it) && getNodeSerial(it) == candSerial }
                if (i >= 0) return i
            }

            // Pass 2: Exact canonical peerId / deviceKey / deviceId
            if (candIds.isNotEmpty()) {
                val i = list.indexOfFirst { !conflicts(it) && getNodeIds(it).any { id -> id in candIds } }
                if (i >= 0) return i
            }

            // Pass 3: Exact non-loopback LAN IP (no conflicting serial/peerId)
            if (cleanIp.isNotEmpty()) {
                val i = list.indexOfFirst { cur ->
                    !conflicts(cur) && (
                        cur.lanIp == cleanIp ||
                            cur.hostClient?.ip == cleanIp ||
                            cur.discoveredHost?.ip == cleanIp ||
                            cur.accountDevice?.lanIp == cleanIp
                        )
                }
                if (i >= 0) return i
            }

            // Pass 4: Name fallback ONLY if one side lacks canonical IDs & unambiguous
            if (nNorm.length >= 3) {
                val matches = list.indices.filter { idx ->
                    val cur = list[idx]
                    if (conflicts(cur)) return@filter false
                    if (candIds.isNotEmpty() && getNodeIds(cur).isNotEmpty()) return@filter false
                    normalizeMatchKey(cur.name) == nNorm
                }
                if (matches.size == 1) return matches[0]
            }
            return -1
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
            if (selfPeerNorm.isNotEmpty() && extractRealCanonicalId(dh.peerId) == selfPeerNorm) continue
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
                    name = choosePreferredName(cur.name, dh.name),
                    canonicalPeerId = cur.canonicalPeerId.ifBlank { dh.peerId },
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
                        canonicalPeerId = dh.peerId,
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
            if (selfPeerNorm.isNotEmpty() && extractRealCanonicalId(dev.deviceKey) == selfPeerNorm) continue
            if (selfNameNorm.isNotEmpty() && normalizeMatchKey(dev.deviceName) == selfNameNorm && dev.os == "android") {
                continue
            }
            val hasDirectVpn = dev.directHosts.any { it.kind == "vpn" }
            val hasInternet = dev.irohAddr.isNotBlank() || dev.tunnelUrl.isNotBlank() ||
                (dev.deviceId.isNotBlank() && dev.internetPassword.isNotBlank())
            val idx = findExisting(
                peerId = dev.deviceKey,
                deviceId = dev.deviceId,
                hardwareSerial = dev.hardwareSerial,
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
                    name = choosePreferredName(cur.name, dev.deviceName),
                    canonicalPeerId = cur.canonicalPeerId.ifBlank { dev.deviceKey },
                    hardwareSerial = cur.hardwareSerial.ifBlank { dev.hardwareSerial },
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
                        canonicalPeerId = dev.deviceKey,
                        hardwareSerial = dev.hardwareSerial,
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
        val usedSlots = HashSet<Int>().apply { add(1) }
        val seenKeys = HashSet<String>(sorted.size)
        var nextSlot = 2
        return sorted.mapIndexed { idx, node ->
            val baseKey = node.key.ifBlank { "node_$idx" }
            val uniqueKey = if (seenKeys.add(baseKey)) baseKey else "${baseKey}_$idx".also { seenKeys.add(it) }
            val preferredSlot = when {
                (node.hostClient?.displayIndex ?: 0) >= 2 -> node.hostClient!!.displayIndex
                node.isActiveHostConnection && state.displaySlot >= 2 -> state.displaySlot
                else -> 0
            }
            val assignedSlot = if (preferredSlot >= 2 && usedSlots.add(preferredSlot)) {
                preferredSlot
            } else {
                while (usedSlots.contains(nextSlot)) nextSlot++
                usedSlots.add(nextSlot)
                nextSlot
            }
            node.copy(key = uniqueKey, displayIndex = assignedSlot)
        }
    }
}
