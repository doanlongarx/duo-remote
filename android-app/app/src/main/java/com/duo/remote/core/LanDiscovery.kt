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
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val ip = o.optString("ip")
                if (ip.isBlank() || dismissedIps.contains(ip)) continue
                val savedLast = o.optLong("lastSeenMs", 0L)
                val savedFirst = o.optLong("firstSeenMs", if (savedLast > 0L) savedLast else System.currentTimeMillis() + i)
                knownMap[ip] = DiscoveredHost(
                    name = o.optString("name", "Windows PC"),
                    ip = ip,
                    port = o.optInt("port", DuoProtocol.HUB_PORT),
                    screenWidth = o.optInt("screenWidth", 1920),
                    screenHeight = o.optInt("screenHeight", 1080),
                    lastSeenMs = savedLast,
                    mac = o.optString("mac", ""),
                    online = false,
                    os = o.optString("os", "windows"),
                    peerId = o.optString("peerId", ""),
                    version = o.optString("version", ""),
                    duoInstalled = o.optBoolean("duoInstalled", true),
                    firstSeenMs = savedFirst
                )
            }
            emitHosts()
        }
    }

    private fun saveHosts() {
        runCatching {
            val arr = JSONArray()
            synchronized(knownMap) {
                knownMap.values.take(12).forEach { h ->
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

    fun removeHost(ip: String) {
        val clean = ip.trim()
        if (clean.isBlank()) return
        dismissedIps.add(clean)
        synchronized(knownMap) {
            knownMap.remove(clean)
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
        val usbKey = "127.0.0.1"
        val nowTs = System.currentTimeMillis()
        synchronized(knownMap) {
            val prev = knownMap[usbKey]
            val cleanName = name.trim().ifBlank { prev?.name ?: "Windows PC" }
            val label = if (cleanName.contains("USB", ignoreCase = true)) cleanName else "$cleanName · USB 0ms"
            knownMap[usbKey] = DiscoveredHost(
                name = label,
                ip = usbKey,
                port = port,
                screenWidth = screenWidth.coerceAtLeast(320),
                screenHeight = screenHeight.coerceAtLeast(240),
                lastSeenMs = nowTs,
                mac = prev?.mac ?: "",
                online = true,
                os = "windows",
                peerId = deviceId.ifBlank { prev?.peerId ?: "" },
                version = version.ifBlank { prev?.version ?: "" },
                duoInstalled = true,
                firstSeenMs = prev?.firstSeenMs?.takeIf { it > 0L } ?: 1L
            )
        }
        emitHosts()
    }

    fun removeUsbHostIfOffline() {
        var removed = false
        synchronized(knownMap) {
            if (knownMap.remove("127.0.0.1") != null) removed = true
        }
        if (removed) emitHosts()
    }

    /**
     * Publishes an active direct Android <-> Android USB-C AOA peer (`127.0.0.1:19853`) into the
     * discovered list so two Android devices plugged together by USB-C cable see each other immediately!
     */
    fun upsertUsbAndroidPeer(
        name: String,
        port: Int = DuoProtocol.USB_PEER_HUB_PORT,
        screenWidth: Int = 1080,
        screenHeight: Int = 1920,
        peerId: String = "",
        version: String = ""
    ) {
        val usbKey = "127.0.0.1:$port"
        val nowTs = System.currentTimeMillis()
        synchronized(knownMap) {
            val prev = knownMap[usbKey]
            val cleanName = name.trim().ifBlank { prev?.name ?: "Android" }
            val label = if (cleanName.contains("USB", ignoreCase = true)) cleanName else "$cleanName · USB-C 0ms"
            knownMap[usbKey] = DiscoveredHost(
                name = label,
                ip = "127.0.0.1",
                port = port,
                screenWidth = screenWidth.coerceAtLeast(320),
                screenHeight = screenHeight.coerceAtLeast(240),
                lastSeenMs = nowTs,
                mac = prev?.mac ?: "",
                online = true,
                os = "android",
                peerId = peerId.ifBlank { prev?.peerId ?: "" },
                version = version.ifBlank { prev?.version ?: "" },
                duoInstalled = true,
                firstSeenMs = prev?.firstSeenMs?.takeIf { it > 0L } ?: 2L
            )
        }
        emitHosts()
    }

    fun removeUsbAndroidPeerIfOffline() {
        val usbKey = "127.0.0.1:${DuoProtocol.USB_PEER_HUB_PORT}"
        var removed = false
        synchronized(knownMap) {
            if (knownMap.remove(usbKey) != null) removed = true
        }
        if (removed) emitHosts()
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
                compareByDescending<DiscoveredHost> { it.online }
                    .thenBy { it.firstSeenMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
                    .thenBy { it.ip }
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
                                if (ip.isNotBlank() && !dismissedIps.contains(ip)) {
                                    var changed = false
                                    synchronized(knownMap) {
                                        val prev = knownMap[ip]
                                        val incName = json.optString("name", "").trim()
                                        val fixedName = if (prev != null && !isGenericName(prev.name, ip) && isGenericName(incName, ip)) {
                                            prev.name
                                        } else {
                                            incName.ifBlank { prev?.name ?: "Windows PC" }
                                        }
                                        val incVer = json.optString("version", "").ifBlank { prev?.version ?: "" }
                                        val nowTs = System.currentTimeMillis()
                                        val next = DiscoveredHost(
                                            name = fixedName,
                                            ip = ip,
                                            port = json.optInt("port", DuoProtocol.HUB_PORT),
                                            screenWidth = json.optInt("screenWidth", 1920),
                                            screenHeight = json.optInt("screenHeight", 1080),
                                            lastSeenMs = nowTs,
                                            mac = json.optString("mac", prev?.mac ?: ""),
                                            online = true,
                                            os = "windows",
                                            peerId = json.optString("deviceId", prev?.peerId ?: ""),
                                            version = incVer,
                                            duoInstalled = true,
                                            firstSeenMs = prev?.firstSeenMs?.takeIf { it > 0L } ?: nowTs
                                        )
                                        changed = prev == null || prev.name != next.name || prev.mac != next.mac ||
                                            prev.os != next.os || prev.version != next.version || !prev.online
                                        knownMap[ip] = next
                                    }
                                    if (changed) saveHosts()
                                }
                            }

                            // Android-to-Android Direct Auto-Discovery (no PC needed!)
                            "DUO_ANDROID_V1" -> {
                                val remotePid = json.optString("peerId")
                                val myPid = peerIdProvider()
                                val ip = packet.address.hostAddress ?: ""
                                if (ip.isNotBlank() && remotePid.isNotBlank() && remotePid != myPid && !dismissedIps.contains(ip)) {
                                    var changed = false
                                    synchronized(knownMap) {
                                        val prev = knownMap[ip]
                                        val incName = json.optString("name", "").trim()
                                        val fixedName = if (prev != null && !isGenericName(prev.name, ip) && isGenericName(incName, ip)) {
                                            prev.name
                                        } else {
                                            incName.ifBlank { prev?.name ?: "Android" }
                                        }
                                        val incVer = json.optString("version", "").ifBlank { prev?.version ?: "" }
                                        val nowTs = System.currentTimeMillis()
                                        val next = DiscoveredHost(
                                            name = fixedName,
                                            ip = ip,
                                            port = json.optInt("port", DuoProtocol.ANDROID_HUB_PORT),
                                            screenWidth = json.optInt("screenWidth", 1080),
                                            screenHeight = json.optInt("screenHeight", 1920),
                                            lastSeenMs = nowTs,
                                            mac = prev?.mac ?: "",
                                            online = true,
                                            os = "android",
                                            peerId = remotePid,
                                            version = incVer,
                                            duoInstalled = true,
                                            firstSeenMs = prev?.firstSeenMs?.takeIf { it > 0L } ?: nowTs
                                        )
                                        changed = prev == null || prev.name != next.name || prev.os != "android" ||
                                            prev.version != next.version || !prev.online
                                        knownMap[ip] = next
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
                            val label = if (rawName.contains("USB", ignoreCase = true)) rawName else "$rawName · USB"
                            synchronized(knownMap) {
                                val prev = knownMap[targetIp]
                                knownMap[targetIp] = DiscoveredHost(
                                    name = label,
                                    ip = targetIp,
                                    port = json.optInt("port", DuoProtocol.ANDROID_HUB_PORT),
                                    screenWidth = json.optInt("screenWidth", 1080),
                                    screenHeight = json.optInt("screenHeight", 1920),
                                    lastSeenMs = nowTs,
                                    mac = prev?.mac ?: "",
                                    online = true,
                                    os = "android",
                                    peerId = remotePid,
                                    version = json.optString("version", ""),
                                    duoInstalled = true,
                                    firstSeenMs = prev?.firstSeenMs?.takeIf { it > 0L } ?: 3L
                                )
                            }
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
