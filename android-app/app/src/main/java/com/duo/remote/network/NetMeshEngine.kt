package com.duo.remote.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class AndroidNetTelemetry(
    val interfaces: List<String>,
    val estimatedMbps: Int,
    val proxyPort: Int,
    val sharingActive: Boolean,
    val bytesAssisted: Long
)

/**
 * Android Multi-Hardware Network Sharing & Mesh Proxy Engine (:19843).
 *
 * - Mobilizes ALL active hardware links simultaneously (5G/LTE cellular + Wi-Fi + Ethernet)
 *   using ConnectivityManager multi-network binding so 5G/LTE hardware boosts LAN/USB peers!
 * - Zero-overread raw byte HTTP header parser (never drops pipelined TLS ClientHello or POST body).
 * - Automatically stopped & disabled in Online Cloud-Auth WAN mode per policy.
 */
class NetMeshEngine(private val context: Context) {
    companion object {
        const val PROXY_PORT = 19843
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val SOCKET_IDLE_TIMEOUT_MS = 60_000
    }

    private val executor = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null
    private val bytesAssisted = AtomicLong(0)
    private val uplinkCursor = AtomicInteger(0)

    @Volatile
    private var cellularNetwork: Network? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var sharingEnabled: Boolean = true
        private set

    @Volatile
    private var running = false

    fun inspectHardwareLinks(): AndroidNetTelemetry {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ifaces = mutableListOf<String>()
        var totalMbps = 0

        @Suppress("DEPRECATION")
        val allNetworks = cm.allNetworks
        for (net in allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            val downMbps = (caps.linkDownstreamBandwidthKbps / 1000).coerceAtLeast(0)
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                    val est = downMbps.coerceAtLeast(150)
                    ifaces.add("5G/LTE (${est}M)")
                    totalMbps += est
                }
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                    @Suppress("DEPRECATION")
                    val linkSpeed = wm?.connectionInfo?.linkSpeed?.takeIf { it > 0 } ?: downMbps.coerceAtLeast(300)
                    ifaces.add("Wi-Fi (${linkSpeed}M)")
                    totalMbps += linkSpeed
                }
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                    val est = downMbps.coerceAtLeast(1000)
                    ifaces.add("Ethernet (${est}M)")
                    totalMbps += est
                }
            }
        }
        if (ifaces.isEmpty()) {
            ifaces.add("Wi-Fi LAN")
            totalMbps = 300
        }
        return AndroidNetTelemetry(
            interfaces = ifaces.distinct(),
            estimatedMbps = totalMbps.coerceAtLeast(50),
            proxyPort = PROXY_PORT,
            sharingActive = running && sharingEnabled,
            bytesAssisted = bytesAssisted.get()
        )
    }

    fun startProxy() {
        if (running) return
        sharingEnabled = true
        running = true
        requestCellularHardwareLink()
        executor.execute {
            try {
                val ss = ServerSocket(PROXY_PORT).apply { reuseAddress = true }
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    executor.execute { handleProxyClient(client) }
                }
            } catch (_: Exception) {
                // stopped
            }
        }
    }

    fun stopProxy() {
        running = false
        sharingEnabled = false
        releaseCellularHardwareLink()
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    fun release() {
        stopProxy()
    }

    private fun requestCellularHardwareLink() {
        if (cellularCallback != null) return
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    cellularNetwork = network
                }

                override fun onLost(network: Network) {
                    if (cellularNetwork == network) cellularNetwork = null
                }
            }
            cm.requestNetwork(req, cb)
            cellularCallback = cb
        }
    }

    private fun releaseCellularHardwareLink() {
        val cb = cellularCallback ?: return
        cellularCallback = null
        cellularNetwork = null
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        }
    }

    /**
     * Opens an outbound TCP socket using multi-NIC hardware alternation:
     * When 5G/LTE cellular is simultaneously available alongside Wi-Fi, alternates sockets
     * across cellular & default Wi-Fi/Ethernet links with instant failover!
     */
    private fun openUpstreamSocket(host: String, port: Int): Socket {
        val cell = cellularNetwork
        if (cell != null && (uplinkCursor.getAndIncrement() % 2 == 0)) {
            val cellSock = runCatching {
                cell.socketFactory.createSocket().apply {
                    tcpNoDelay = true
                    soTimeout = SOCKET_IDLE_TIMEOUT_MS
                    connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                }
            }.getOrNull()
            if (cellSock != null) return cellSock
        }
        return Socket().apply {
            tcpNoDelay = true
            soTimeout = SOCKET_IDLE_TIMEOUT_MS
            connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        }
    }

    /**
     * Exact byte-by-byte HTTP header reader stopping immediately after `\r\n\r\n`
     * so ZERO pipelined TLS or HTTP body bytes are ever lost into a BufferedReader buffer.
     */
    private fun readHttpHeadersRaw(ins: InputStream): String? {
        val out = ByteArrayOutputStream(512)
        var state = 0 // 0->\r(1)->\n(2)->\r(3)->\n(4)
        var count = 0
        while (count < 32 * 1024) {
            val b = ins.read()
            if (b < 0) return if (out.size() > 0) out.toString("ISO-8859-1") else null
            out.write(b)
            count++
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 4
            }
            if (state == 4) break
        }
        return out.toString("ISO-8859-1")
    }

    private fun handleProxyClient(client: Socket) {
        client.use { cSock ->
            runCatching {
                cSock.tcpNoDelay = true
                cSock.soTimeout = SOCKET_IDLE_TIMEOUT_MS
                val clientIn = cSock.getInputStream()
                val headerBlock = readHttpHeadersRaw(clientIn) ?: return
                val lines = headerBlock.split("\r\n").filter { it.isNotEmpty() }
                if (lines.isEmpty()) return

                val parts = lines[0].split(" ")
                if (parts.size < 2) return
                val method = parts[0]
                val target = parts[1]
                val headerLines = lines.drop(1)

                if (method.equals("CONNECT", ignoreCase = true)) {
                    val hp = target.split(":")
                    val host = hp[0]
                    val port = hp.getOrNull(1)?.toIntOrNull() ?: 443
                    openUpstreamSocket(host, port).use { upstream ->
                        cSock.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                        cSock.getOutputStream().flush()

                        val t1 = executor.submit {
                            pipeStreams(clientIn, upstream.getOutputStream())
                            runCatching { upstream.shutdownOutput() }
                        }
                        pipeStreams(upstream.getInputStream(), cSock.getOutputStream())
                        runCatching { cSock.shutdownOutput() }
                        runCatching { t1.cancel(true) }
                    }
                } else if (target.startsWith("http://")) {
                    val uri = URI(target)
                    val host = uri.host ?: return
                    val port = if (uri.port > 0) uri.port else 80
                    val path = (uri.rawPath ?: "/").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                    val contentLength = headerLines
                        .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L

                    openUpstreamSocket(host, port).use { upstream ->
                        val out = upstream.getOutputStream()
                        out.write("$method $path HTTP/1.1\r\n".toByteArray())
                        for (h in headerLines) {
                            if (!h.startsWith("Proxy-", ignoreCase = true)) {
                                out.write("$h\r\n".toByteArray())
                            }
                        }
                        out.write("Connection: close\r\n\r\n".toByteArray())
                        if (contentLength > 0L) {
                            copyFixedBytes(clientIn, out, contentLength)
                        }
                        out.flush()
                        pipeStreams(upstream.getInputStream(), cSock.getOutputStream())
                    }
                }
            }
        }
    }

    private fun copyFixedBytes(ins: InputStream, out: java.io.OutputStream, length: Long) {
        val buf = ByteArray(16 * 1024)
        var rem = length
        while (rem > 0L) {
            val n = ins.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
            if (n <= 0) break
            out.write(buf, 0, n)
            rem -= n
            bytesAssisted.addAndGet(n.toLong())
        }
    }

    private fun pipeStreams(ins: InputStream, out: java.io.OutputStream) {
        runCatching {
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                out.flush()
                bytesAssisted.addAndGet(n.toLong())
            }
        }
    }
}
