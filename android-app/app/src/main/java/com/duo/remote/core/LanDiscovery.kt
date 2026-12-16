package com.duo.remote.core

import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

class LanDiscovery(private val scope: CoroutineScope) {
    private val _hosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHost>> = _hosts.asStateFlow()

    private var listenJob: Job? = null
    private var probeJob: Job? = null
    private var socket: DatagramSocket? = null

    fun start() {
        stop()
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
                val map = LinkedHashMap<String, DiscoveredHost>()

                while (isActive) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        sock.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val json = JSONObject(text)
                        if (json.optString("magic") == "DUO_DISCOVER_V1") {
                            val ip = json.optString("primaryIp").ifBlank { packet.address.hostAddress ?: "" }
                            if (ip.isNotBlank()) {
                                val host = DiscoveredHost(
                                    name = json.optString("name", "Windows PC"),
                                    ip = ip,
                                    port = json.optInt("port", DuoProtocol.HUB_PORT),
                                    screenWidth = json.optInt("screenWidth", 1920),
                                    screenHeight = json.optInt("screenHeight", 1080),
                                    lastSeenMs = System.currentTimeMillis()
                                )
                                map[ip] = host
                            }
                        }
                    } catch (_: Exception) {
                        // timeout or malformed packet
                    }

                    // Expire stale entries (> 8s)
                    val now = System.currentTimeMillis()
                    val iter = map.entries.iterator()
                    while (iter.hasNext()) {
                        if (now - iter.next().value.lastSeenMs > 8000) iter.remove()
                    }
                    _hosts.value = map.values.toList()
                }
            } catch (_: Exception) {
                // ignore socket bind errors
            }
        }

        probeJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                sendProbe()
                delay(2500)
            }
        }
    }

    fun sendProbe() {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val payload = JSONObject().apply {
                    put("magic", "DUO_HELLO_V1")
                    put("name", Build.MODEL ?: "Android")
                    put("os", "android")
                    put("httpPort", DuoProtocol.ANDROID_MEDIA_PORT)
                }.toString().toByteArray(Charsets.UTF_8)

                DatagramSocket().use { ds ->
                    ds.broadcast = true
                    val bcast = InetAddress.getByName("255.255.255.255")
                    ds.send(DatagramPacket(payload, payload.size, bcast, DuoProtocol.DISCOVERY_PORT))
                }
            }
        }
    }

    fun stop() {
        listenJob?.cancel()
        probeJob?.cancel()
        runCatching { socket?.close() }
        socket = null
    }
}
