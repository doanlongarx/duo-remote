package com.duo.remote.core

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

class LanDiscovery(
    private val context: Context,
    private val scope: CoroutineScope,
    private val peerIdProvider: () -> String,
    private val resolutionProvider: () -> Pair<Int, Int>,
    private val onWakeOrInvite: (hostIp: String, port: Int, wakeOnly: Boolean, autoConnect: Boolean) -> Unit,
    private val onInstallerOfferUdp: (offerJson: JSONObject, senderIp: String) -> Unit = { _, _ -> }
) {
    private val prefs = context.applicationContext.getSharedPreferences("duo_known_hosts_v1", Context.MODE_PRIVATE)

    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    private val knownMap = LinkedHashMap<String, DiscoveredHost>()
    private val dismissedIps = ConcurrentHashMap.newKeySet<String>()
    private var listenJob: Job? = null
    private var probeJob: Job? = null
    private var socket: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    init {
        loadSavedHosts()
    }

    private fun stripTransportSuffix(raw: String): String =
        raw.trim()
            .replace(Regex("\\s*[·•-]\\s*USB(?:-C)?(?:\\s*0ms)?$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s*\\(USB(?:-C)?\\)$", RegexOption.IGNORE_CASE), "")
            .trim()

    private fun normalizeIdentityName(name: String, ip: String): String {
        val cleaned = stripTransportSuffix(name)
        if (isGenericName(cleaned, ip)) return ""
        if (cleaned.matches(Regex("^\\d{1,3}(\\.\\d{1,3}){3}$"))) return ""
        return cleaned.lowercase().replace(Regex("[^a-z0-9]"), "")
    }

    private fun normalizeMac(mac: String): String =
        mac.lowercase().replace(Regex("[^a-f0-9]"), "")

    private fun inferTransport(ip: String, explicit: String = ""): String {
        if (explicit.isNotBlank()) return explicit
        val clean = ip.trim()
        return when {
            clean.isBlank() || clean == "127.0.0.1" || clean == "localhost" || clean.startsWith("192.168.42.") -> "usb"
            clean.startsWith("192.168.137.") || clean.startsWith("192.168.43.") || clean.startsWith("192.168.49.") -> "hotspot"
            else -> "wifi"
        }
    }

    /**
     * Merges a device discovery/connection update into ONE canonical entry in `knownMap`,
     * so switching Wi-Fi subnets, Hotspot, or USB/Type-C NEVER creates duplicate cards!
     */
    private fun upsertCanonicalLocked(incoming: DiscoveredHost): Boolean {
        val incPid = incoming.peerId.trim()
        val incMac = normalizeMac(incoming.mac)
        val incNameNorm = normalizeIdentityName(incoming.name, incoming.ip)
        val incNonLoopIp = incoming.ip.trim().takeIf { it.isNotBlank() && it != "127.0.0.1" && it != "localhost" } ?: ""

        val matchedKeys = mutableListOf<String>()
        for ((k, ex) in knownMap) {
            val exPid = ex.peerId.trim()
            if (incPid.isNotBlank() && exPid.isNotBlank() && incPid != exPid) continue
            val exMac = normalizeMac(ex.mac)
            if (incMac.isNotBlank() && exMac.isNotBlank() && incMac != exMac) continue
            val exNameNorm = normalizeIdentityName(ex.name, ex.ip)
            val exNonLoopIp = ex.ip.trim().takeIf { it.isNotBlank() && it != "127.0.0.1" && it != "localhost" } ?: ""
            val distinctLanIps = incNonLoopIp.isNotBlank() && exNonLoopIp.isNotBlank() && incNonLoopIp != exNonLoopIp

            val samePid = incPid.isNotBlank() && exPid == incPid
            val sameMac = incMac.isNotBlank() && exMac == incMac
            // Never merge two distinct identical-model devices (e.g. 2x HTC 5G Hub) sitting on different LAN IPs!
            val sameOsAndName = !distinctLanIps && ex.os == incoming.os && incNameNorm.isNotBlank() && exNameNorm == incNameNorm
            val sameIp = incNonLoopIp.isNotBlank() && exNonLoopIp == incNonLoopIp
            val sameLoopbackPort = (incoming.ip == "127.0.0.1" || incoming.ip == "localhost") &&
                (ex.ip == "127.0.0.1" || ex.ip == "localhost") &&
                ex.os == incoming.os &&
                ex.port == incoming.port

            if (samePid || sameMac || sameOsAndName || sameIp || sameLoopbackPort) {
                matchedKeys.add(k)
            }
        }

        val matched = matchedKeys.mapNotNull { knownMap[it] }
        val prev = matched.firstOrNull()
        val resolvedPid = incPid.ifBlank { matched.firstOrNull { it.peerId.isNotBlank() }?.peerId ?: "" }
        val resolvedMac = incoming.mac.ifBlank { matched.firstOrNull { it.mac.isNotBlank() }?.mac ?: "" }
        val canonicalKey = when {
            resolvedPid.isNotBlank() -> "pid:$resolvedPid"
            resolvedMac.isNotBlank() -> "mac:${normalizeMac(resolvedMac)}"
            incNameNorm.isNotBlank() -> "name:${incoming.os}:$incNameNorm"
            else -> "ip:${incoming.ip}:${incoming.port}"
        }

        val bestExistingName = matched.map { stripTransportSuffix(it.name) }
            .firstOrNull { !isGenericName(it, incoming.ip) }
        val cleanIncName = stripTransportSuffix(incoming.name)
        val resolvedName = if (bestExistingName != null && isGenericName(cleanIncName, incoming.ip)) {
            bestExistingName
        } else {
            cleanIncName.ifBlank { bestExistingName ?: if (incoming.os == "android") "Android" else "Windows PC" }
        }
        val earliestFirstSeen = matched.mapNotNull { it.firstSeenMs.takeIf { ts -> ts > 0L } }
            .minOrNull()
            ?: incoming.firstSeenMs.takeIf { it > 0L }
            ?: System.currentTimeMillis()
        val resolvedVersion = incoming.version.ifBlank { matched.firstOrNull { it.version.isNotBlank() }?.version ?: "" }
        val resolvedTransport = inferTransport(incoming.ip, incoming.transport)

        val merged = DiscoveredHost(
            name = resolvedName,
            ip = incoming.ip,
            port = incoming.port,
            screenWidth = incoming.screenWidth.coerceAtLeast(320),
            screenHeight = incoming.screenHeight.coerceAtLeast(240),
            lastSeenMs = maxOf(incoming.lastSeenMs, prev?.lastSeenMs ?: 0L),
            mac = resolvedMac,
            online = incoming.online,
            os = incoming.os,
            peerId = resolvedPid,
            version = resolvedVersion,
            duoInstalled = incoming.duoInstalled,
            firstSeenMs = earliestFirstSeen,
            transport = resolvedTransport
        )

        for (k in matchedKeys) {
            if (k != canonicalKey) knownMap.remove(k)
        }
        val changed = prev == null ||
            matchedKeys.size > 1 ||
            prev.name != merged.name ||
            prev.ip != merged.ip ||
            prev.port != merged.port ||
            prev.transport != merged.transport ||
            prev.mac != merged.mac ||
            prev.os != merged.os ||
            prev.version != merged.version ||
            prev.online != merged.online
        knownMap[canonicalKey] = merged
        return changed
    }

    private fun loadSavedHosts() {
        runCatching {
            val disRaw = prefs.getString("dismissed_ips", "[]") ?: "[]"
            val disArr = JSONArray(disRaw)
            for (i in 0 until disArr.length()) {
                val dip = disArr.optString(i).trim()
                if (dip.isNotBlank()) dismissedIps.add(dip)
            }
            val raw = prefs.getString("hosts", "[]") ?: "[]"
            val arr = JSONArray(raw)
            synchronized(knownMap) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ip = o.optString("ip")
                    val pid = o.optString("peerId", "")
                    if (ip.isBlank() || dismissedIps.contains(ip) || (pid.isNotBlank() && dismissedIps.contains(pid))) continue
                    val savedLast = o.optLong("lastSeenMs", 0L)
                    val savedFirst = o.optLong("firstSeenMs", if (savedLast > 0L) savedLast else System.currentTimeMillis() + i)
                    upsertCanonicalLocked(
                        DiscoveredHost(
                            name = o.optString("name", "Windows PC"),
                            ip = ip,
                            port = o.optInt("port", DuoProtocol.HUB_PORT),
                            screenWidth = o.optInt("screenWidth", 1920),
                            screenHeight = o.optInt("screenHeight", 1080),
                            lastSeenMs = savedLast,
                            mac = o.optString("mac", ""),
                            online = false,
                            os = o.optString("os", "windows"),
                            peerId = pid,
                            version = o.optString("version", ""),
                            duoInstalled = o.optBoolean("duoInstalled", true),
                            firstSeenMs = savedFirst,
                            transport = o.optString("transport", "")
                        )
                    )
                }
            }
            saveHosts()
            emitHosts()
        }
    }

    private fun saveHosts() {
        runCatching {
            val arr = JSONArray()
            synchronized(knownMap) {
                knownMap.values.take(16).forEach { h ->
                    arr.put(JSONObject().apply {
                        put("name", h.name)
                        put("ip", h.ip)
                        put("port", h.port)
                        put("screenWidth", h.screenWidth)
                        put("screenHeight", h.screenHeight)
                        put("lastSeenMs", h.lastSeenMs)
                        put("mac", h.mac)
                        put("os", h.os)
                        put("peerId", h.peerId)
                        put("version", h.version)
                        put("duoInstalled", h.duoInstalled)
                        put("firstSeenMs", h.firstSeenMs)
                        put("transport", h.transport)
                    })
                }
            }
            prefs.edit().putString("hosts", arr.toString()).apply()
        }
    }

    private fun saveDismissedIps() {
        runCatching {
            val arr = JSONArray()
            dismissedIps.take(64).forEach { arr.put(it) }
            prefs.edit().putString("dismissed_ips", arr.toString()).apply()
        }
    }

    fun removeHost(ipOrKey: String) {
        val clean = ipOrKey.trim()
        if (clean.isBlank()) return
        dismissedIps.add(clean)
        synchronized(knownMap) {
            val toRemove = knownMap.entries.filter { (_, h) ->
                h.ip == clean || h.peerId == clean || h.name == clean
            }.map { it.key }
            toRemove.forEach { k ->
                val removed = knownMap.remove(k)
                if (removed != null) {
                    if (removed.ip.isNotBlank() && removed.ip != "127.0.0.1") dismissedIps.add(removed.ip)
                    if (removed.peerId.isNotBlank()) dismissedIps.add(removed.peerId)
                }
            }
        }
        saveHosts()
        saveDismissedIps()
        emitHosts()
    }

    fun clearDismissedIp(ip: String) {
        if (dismissedIps.remove(ip.trim())) {
            saveDismissedIps()
        }
    }

    fun clearAllDismissed() {
        if (dismissedIps.isNotEmpty()) {
            dismissedIps.clear()
            saveDismissedIps()
        }
    }

    /**
     * Publishes an active USB/Type-C Windows Host (`127.0.0.1:19840` via `adb reverse`) into
     * the discovered device list so offline USB connections appear live even with ZERO Wi-Fi/LAN!
     */
    fun upsertUsbHost(
        name: String,
        port: Int = DuoProtocol.HUB_PORT,
        screenWidth: Int = 1920,
        screenHeight: Int = 1080,
        deviceId: String = "",
        version: String = ""
    ) {
        val nowTs = System.currentTimeMillis()
        var changed = false
        synchronized(knownMap) {
            changed = upsertCanonicalLocked(
                DiscoveredHost(
                    name = name.trim().ifBlank { "Windows PC" },
                    ip = "127.0.0.1",
                    port = port,
                    screenWidth = screenWidth.coerceAtLeast(320),
                    screenHeight = screenHeight.coerceAtLeast(240),
                    lastSeenMs = nowTs,
                    mac = "",
                    online = true,
                    os = "windows",
                    peerId = deviceId,
                    version = version,
                    duoInstalled = true,
                    firstSeenMs = nowTs,
                    transport = "usb"
                )
            )
        }
        if (changed) saveHosts()
        emitHosts()
    }

    fun removeUsbHostIfOffline() {
        var changed = false
        synchronized(knownMap) {
            for ((k, h) in knownMap.entries.toList()) {
                if (h.ip == "127.0.0.1" && h.port == DuoProtocol.HUB_PORT) {
                    if (isGenericName(h.name, h.ip) && h.peerId.isBlank()) {
                        knownMap.remove(k)
                    } else {
                        knownMap[k] = h.copy(lastSeenMs = 0L, online = false)
                    }
                    changed = true
                }
            }
        }
        if (changed) emitHosts()
    }

    /**
     * Publishes an active direct Android <-> Android USB-C AOA peer (`127.0.0.1:19853`) into the
     * discovered list (merging in-place if this device already exists from Wi-Fi/Hotspot!).
     */
    fun upsertUsbAndroidPeer(
        name: String,
        port: Int = DuoProtocol.USB_PEER_HUB_PORT,
        screenWidth: Int = 1080,
        screenHeight: Int = 1920,
        peerId: String = "",
        version: String = ""
    ) {
        val nowTs = System.currentTimeMillis()
        var changed = false
        synchronized(knownMap) {
            changed = upsertCanonicalLocked(
                DiscoveredHost(
                    name = name.trim().ifBlank { "Android" },
                    ip = "127.0.0.1",
                    port = port,
                    screenWidth = screenWidth.coerceAtLeast(320),
                    screenHeight = screenHeight.coerceAtLeast(240),
                    lastSeenMs = nowTs,
                    mac = "",
                    online = true,
                    os = "android",
                    peerId = peerId,
                    version = version,
                    duoInstalled = true,
                    firstSeenMs = nowTs,
                    transport = "usb"
                )
            )
        }
        if (changed) saveHosts()
        emitHosts()
    }

    fun removeUsbAndroidPeerIfOffline() {
        var changed = false
        synchronized(knownMap) {
            for ((k, h) in knownMap.entries.toList()) {
                if (h.ip == "127.0.0.1" && h.port == DuoProtocol.USB_PEER_HUB_PORT) {
                    if (isGenericName(h.name, h.ip) && h.peerId.isBlank()) {
                        knownMap.remove(k)
                    } else {
                        knownMap[k] = h.copy(lastSeenMs = 0L, online = false)
                    }
                    changed = true
                }
            }
        }
        if (changed) emitHosts()
    }

    private fun isGenericName(name: String, ip: String): Boolean {
        val n = name.trim()
        return n.isBlank() || n == ip || n == "Android" || n == "Windows PC" ||
            n.startsWith("Android (") || n.startsWith("Windows PC (")
    }

    private fun emitHosts() {
        val now = System.currentTimeMillis()
        val list = synchronized(knownMap) {
            knownMap.values.map { h ->
                h.copy(online = now - h.lastSeenMs < 10_000L)
            }.sortedWith(
                // Strictly stable order by firstSeenMs -> cards NEVER jump when online status flickers or IP changes!
                compareBy<DiscoveredHost> { it.firstSeenMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
                    .thenBy { it.peerId.ifBlank { it.name.lowercase() } }
            )
        }
        _hosts.value = list
    }

    fun start() {
        stop()
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("duo_lan_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        listenJob = scope.launch(Dispatchers.IO) {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DuoProtocol.DISCOVERY_PORT))
                    soTimeout = 1500
                }
                socket = sock
                val buf = ByteArray(4096)

                while (isActive) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val json = JSONObject(text)
                        val magic = json.optString("magic")

                        when (magic) {
                            "DUO_DISCOVER_V1" -> {
                                val ip = json.optString("primaryIp").ifBlank { packet.address.hostAddress ?: "" }
                                val devId = json.optString("deviceId", "")
                                if (ip.isNotBlank() && !dismissedIps.contains(ip) && (devId.isBlank() || !dismissedIps.contains(devId))) {
                                    val nowTs = System.currentTimeMillis()
                                    val changed = synchronized(knownMap) {
                                        upsertCanonicalLocked(
                                            DiscoveredHost(
                                                name = json.optString("name", "").trim().ifBlank { "Windows PC" },
                                                ip = ip,
                                                port = json.optInt("port", DuoProtocol.HUB_PORT),
                                                screenWidth = json.optInt("screenWidth", 1920),
                                                screenHeight = json.optInt("screenHeight", 1080),
                                                lastSeenMs = nowTs,
                                                mac = json.optString("mac", ""),
                                                online = true,
                                                os = "windows",
                                                peerId = devId,
                                                version = json.optString("version", ""),
                                                duoInstalled = true,
                                                firstSeenMs = nowTs,
                                                transport = inferTransport(ip)
                                            )
                                        )
                                    }
                                    if (changed) saveHosts()
                                }
                            }

                            // Android-to-Android Direct Auto-Discovery (no PC needed!)
                            "DUO_ANDROID_V1" -> {
                                val remotePid = json.optString("peerId")
                                val myPid = peerIdProvider()
                                val ip = packet.address.hostAddress ?: ""
                                if (ip.isNotBlank() && remotePid.isNotBlank() && remotePid != myPid &&
                                    !dismissedIps.contains(ip) && !dismissedIps.contains(remotePid)
                                ) {
                                    val nowTs = System.currentTimeMillis()
                                    val changed = synchronized(knownMap) {
                                        upsertCanonicalLocked(
                                            DiscoveredHost(
                                                name = json.optString("name", "").trim().ifBlank { "Android" },
                                                ip = ip,
                                                port = json.optInt("port", DuoProtocol.ANDROID_HUB_PORT),
                                                screenWidth = json.optInt("screenWidth", 1080),
                                                screenHeight = json.optInt("screenHeight", 1920),
                                                lastSeenMs = nowTs,
                                                mac = "",
                                                online = true,
                                                os = "android",
                                                peerId = remotePid,
                                                version = json.optString("version", ""),
                                                duoInstalled = true,
                                                firstSeenMs = nowTs,
                                                transport = inferTransport(ip)
                                            )
                                        )
                                    }
                                    if (changed) saveHosts()
                                }
                            }

                            "DUO_WAKE_V1", "DUO_CONNECT_ME" -> {
                                val targetPid = json.optString("targetPeerId")
                                val myPid = peerIdProvider()
                                if (targetPid.isBlank() || targetPid == myPid) {
                                    val hostIp = json.optString("hostIp").ifBlank { packet.address.hostAddress ?: "" }
                                    val port = json.optInt("port", DuoProtocol.HUB_PORT)
                                    val autoConnect = json.optBoolean("autoConnect", true)
                                    if (hostIp.isNotBlank()) {
                                        onWakeOrInvite(hostIp, port, magic == "DUO_WAKE_V1", autoConnect)
                                    }
                                }
                            }

                            "DUO_INSTALL_OFFER_V1" -> {
                                val offerObj = json.optJSONObject("offer")
                                val senderIp = packet.address.hostAddress ?: ""
                                if (offerObj != null) {
                                    onInstallerOfferUdp(offerObj, senderIp)
                                }
                            }
                        }
                    } catch (_: Exception) {
                        // timeout or malformed packet
                    }

                    emitHosts()
                }
            } catch (_: Exception) {
                // ignore socket bind errors
            }
        }

        probeJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                sendProbe()
                delay(2200)
            }
        }
    }

    fun sendProbe(clearDismissed: Boolean = false) {
        if (clearDismissed) clearAllDismissed()
        scope.launch(Dispatchers.IO) {
            runCatching {
                val (sw, sh) = resolutionProvider()
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val isScreenOn = pm?.isInteractive ?: true
                val payload = JSONObject().apply {
                    put("magic", "DUO_ANDROID_V1")
                    put("peerId", peerIdProvider())
                    put("name", Build.MODEL ?: "Android")
                    put("os", "android")
                    put("screenWidth", sw)
                    put("screenHeight", sh)
                    put("screenOn", isScreenOn)
                    put("port", DuoProtocol.ANDROID_HUB_PORT)
                    put("httpPort", DuoProtocol.ANDROID_MEDIA_PORT)
                    put("version", AppUpdater.CURRENT_VERSION)
                }.toString().toByteArray(Charsets.UTF_8)

                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    val bcasts = LinkedHashSet<InetAddress>()
                    bcasts.add(InetAddress.getByName("255.255.255.255"))
                    // Also send directed subnet broadcasts on EVERY active interface (including usb0/rndis0/ncm0/wlan0/p2p0!)
                    val usbLocalIps = mutableListOf<String>()
                    runCatching {
                        val ifaces = NetworkInterface.getNetworkInterfaces()
                        while (ifaces != null && ifaces.hasMoreElements()) {
                            val nif = ifaces.nextElement()
                            if (!nif.isUp || nif.isLoopback) continue
                            val nLower = nif.name.orEmpty().lowercase()
                            val isUsbIface = nLower.startsWith("usb") || nLower.startsWith("rndis") || nLower.startsWith("ncm")
                            for (ia in nif.interfaceAddresses) {
                                val addr = ia.address
                                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                                    ia.broadcast?.let { bcasts.add(it) }
                                    if (isUsbIface || addr.hostAddress?.startsWith("192.168.42.") == true) {
                                        addr.hostAddress?.let { usbLocalIps.add(it) }
                                    }
                                }
                            }
                        }
                    }
                    for (bcast in bcasts) {
                        runCatching {
                            ds.send(DatagramPacket(payload, payload.size, bcast, DuoProtocol.DISCOVERY_PORT))
                        }
                    }
                    // If USB Tethering / RNDIS / NCM interface is active between two Android devices,
                    // also HTTP-probe common USB peer gateway IPs on :19843 in case Android drops UDP broadcast!
                    if (usbLocalIps.isNotEmpty()) {
                        probeUsbEthernetPeers(usbLocalIps)
                    }
                }
            }
        }
    }

    private fun probeUsbEthernetPeers(localUsbIps: List<String>) {
        val myPid = peerIdProvider()
        val candidates = LinkedHashSet<String>()
        for (lip in localUsbIps) {
            val parts = lip.split('.')
            if (parts.size != 4) continue
            val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
            val last = parts[3].toIntOrNull() ?: continue
            listOf(1, 2, 129, 130, 254).forEach { hostOctet ->
                if (hostOctet != last) candidates.add("$prefix.$hostOctet")
            }
        }
        for (targetIp in candidates) {
            if (dismissedIps.contains(targetIp)) continue
            runCatching {
                val conn = (URL("http://$targetIp:${DuoProtocol.ANDROID_HUB_PORT}/api/info").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 350
                    readTimeout = 450
                    requestMethod = "GET"
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val text = conn.inputStream.bufferedReader().use { it.readText() }
                        val json = JSONObject(text)
                        val remotePid = json.optString("peerId", "")
                        if (remotePid.isNotBlank() && remotePid != myPid) {
                            val nowTs = System.currentTimeMillis()
                            val rawName = json.optString("deviceName", "Android").trim().ifBlank { "Android" }
                            val changed = synchronized(knownMap) {
                                upsertCanonicalLocked(
                                    DiscoveredHost(
                                        name = rawName,
                                        ip = targetIp,
                                        port = json.optInt("port", DuoProtocol.ANDROID_HUB_PORT),
                                        screenWidth = json.optInt("screenWidth", 1080),
                                        screenHeight = json.optInt("screenHeight", 1920),
                                        lastSeenMs = nowTs,
                                        mac = "",
                                        online = true,
                                        os = "android",
                                        peerId = remotePid,
                                        version = json.optString("version", ""),
                                        duoInstalled = true,
                                        firstSeenMs = nowTs,
                                        transport = "usb"
                                    )
                                )
                            }
                            if (changed) saveHosts()
                            emitHosts()
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }
    }

    /**
     * Direct UDP Wake packet for waking another Android device (or awake Windows PC) on the LAN.
     */
    fun sendWakeUdp(targetIp: String, targetPeerId: String = "", autoConnect: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("magic", "DUO_WAKE_V1")
                    put("targetPeerId", targetPeerId)
                    put("autoConnect", autoConnect)
                    put("port", DuoProtocol.ANDROID_HUB_PORT)
                    put("hostName", Build.MODEL ?: "Android")
                }.toString().toByteArray(Charsets.UTF_8)
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    if (targetIp.isNotBlank()) {
                        ds.send(DatagramPacket(payload, payload.size, InetAddress.getByName(targetIp), DuoProtocol.DISCOVERY_PORT))
                    }
                    ds.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), DuoProtocol.DISCOVERY_PORT))
                }
            }
        }
    }

    fun sendInstallerOfferUdp(targetIp: String, offerJson: JSONObject) {
        if (targetIp.isBlank() || targetIp == "127.0.0.1") return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("magic", "DUO_INSTALL_OFFER_V1")
                    put("offer", offerJson)
                }.toString().toByteArray(Charsets.UTF_8)
                DatagramSocket().use { ds ->
                    ds.send(DatagramPacket(payload, payload.size, InetAddress.getByName(targetIp), DuoProtocol.DISCOVERY_PORT))
                }
            }
        }
    }

    /**
     * Real IEEE Wake-on-LAN Magic Packet (6x 0xFF + 16x MAC) sent to UDP port 9 & 7
     * to wake a sleeping / hibernating Windows PC on the LAN!
     */
    fun sendWakeOnLan(mac: String, targetIp: String = "") {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val clean = mac.replace(Regex("[^0-9A-Fa-f]"), "")
                if (clean.length != 12) return@runCatching
                val macBytes = ByteArray(6) { idx ->
                    clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
                val magic = ByteArray(6 + 16 * 6)
                for (i in 0 until 6) magic[i] = 0xFF.toByte()
                for (i in 0 until 16) {
                    System.arraycopy(macBytes, 0, magic, 6 + i * 6, 6)
                }

                val targets = mutableSetOf("255.255.255.255")
                if (targetIp.count { it == '.' } == 3) {
                    val parts = targetIp.split('.')
                    targets.add("${parts[0]}.${parts[1]}.${parts[2]}.255")
                    targets.add(targetIp)
                }
                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    for (t in targets) {
                        val addr = InetAddress.getByName(t)
                        ds.send(DatagramPacket(magic, magic.size, addr, 9))
                        ds.send(DatagramPacket(magic, magic.size, addr, 7))
                    }
                }
            }
        }
    }

    fun stop() {
        listenJob?.cancel()
        probeJob?.cancel()
        runCatching { socket?.close() }
        socket = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }
}
