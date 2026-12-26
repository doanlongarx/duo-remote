package com.duo.remote.network

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.duo.remote.core.DuoLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class DirectRdpHost(
    val host: String,
    val port: Int,
    val kind: String // "vpn" | "lan"
)

sealed class AndroidRdpLaunchResult {
    data class Launched(
        val mode: String, // "direct_vpn" | "direct_lan" | "tunnel_tls"
        val endpoint: String,
        val rdpUser: String,
        val deviceName: String
    ) : AndroidRdpLaunchResult()

    data class NeedsViewerApp(
        val mode: String,
        val endpoint: String,
        val rdpUser: String,
        val deviceName: String
    ) : AndroidRdpLaunchResult()

    data class Failed(val error: String) : AndroidRdpLaunchResult()
}

/**
 * Pure-Kotlin Android Direct-First + Encrypted 4G/Internet Windows RDP Bridge:
 * - Races Direct VPN (Tailscale/WireGuard/ZeroTier) and LAN TCP+UDP (:3389) first.
 * - If unreachable (4G/5G / different Wi-Fi), binds a local `127.0.0.1:<port>` TCP ServerSocket
 *   and pipes raw RDP packets full-duplex over DUO's token-protected `wss://<tunnel>/ws/rdp`.
 * - Launches standard `rdp://` URI so Microsoft Remote Desktop (Windows App) or aFreeRDP
 *   opens native OS-level GDI/DirectX/AVC444 Remote Desktop with ZERO manual IP/port config!
 */
class AndroidRdpTunnelProxy(private val baseHttpClient: OkHttpClient) {
    private val executor = Executors.newCachedThreadPool()
    private val active = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val openSockets = CopyOnWriteArrayList<Socket>()
    private val openWebSockets = CopyOnWriteArrayList<WebSocket>()

    @Volatile
    var activeLocalPort: Int = 0
        private set

    fun buildRdpUri(hostPort: String, username: String): String {
        // Microsoft Remote Desktop Android (MS-RDPURI) REQUIRES literal `s:` type prefix
        // and literal `:` between host and port (percent-encoding `:` to `%3A` triggers Error 0x104!).
        val cleanHostPort = hostPort.trim().replace(" ", "")
        val sb = StringBuilder("rdp://full%20address=s:").append(cleanHostPort)
        val cleanUser = username.trim()
        if (cleanUser.isNotEmpty()) {
            // Preserve `s:` prefix literally and keep backslash/domain chars readable; encode only spaces & query delimiters
            val safeUser = cleanUser
                .replace("%", "%25")
                .replace(" ", "%20")
                .replace("&", "%26")
                .replace("=", "%3D")
                .replace("#", "%23")
            sb.append("&username=s:").append(safeUser)
        }
        sb.append("&audiomode=i:0&redirectclipboard=i:1")
        return sb.toString()
    }

    suspend fun probeDirectCandidate(candidates: List<DirectRdpHost>): DirectRdpHost? =
        withContext(Dispatchers.IO) {
            if (candidates.isEmpty()) return@withContext null
            // Race ALL VPN & LAN candidates in parallel with tight 450ms timeout so startup never stalls!
            val hits = coroutineScope {
                candidates.map { cand ->
                    async {
                        val ok = runCatching {
                            Socket().use { s ->
                                s.connect(InetSocketAddress(cand.host, cand.port), 450)
                                true
                            }
                        }.getOrDefault(false)
                        if (ok) cand else null
                    }
                }.awaitAll().filterNotNull()
            }
            // Prefer VPN direct (Tailscale/WireGuard/ZeroTier) over LAN, else first reachable LAN IP
            hits.firstOrNull { it.kind == "vpn" } ?: hits.firstOrNull()
        }

    fun startLoopbackBridge(tunnelUrl: String, token: String): Int {
        stop()
        val wsBase = tunnelUrl.trim().trimEnd('/')
            .replace(Regex("^https://", RegexOption.IGNORE_CASE), "wss://")
            .replace(Regex("^http://", RegexOption.IGNORE_CASE), "ws://")
        val targetWsUrl = "$wsBase/ws/rdp?itoken=${URLEncoder.encode(token, "UTF-8")}"

        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).apply {
            reuseAddress = true
        }
        serverSocket = ss
        activeLocalPort = ss.localPort
        active.set(true)

        val wsClient = baseHttpClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        DuoLogger.info("network", "Android local RDP bridge listening on 127.0.0.1:$activeLocalPort -> $wsBase/ws/rdp")

        executor.execute {
            try {
                while (active.get() && !ss.isClosed) {
                    val clientSock = ss.accept()
                    runCatching {
                        clientSock.tcpNoDelay = true
                        clientSock.keepAlive = true
                    }
                    openSockets.add(clientSock)
                    handleBridgeClient(wsClient, targetWsUrl, token, clientSock)
                }
            } catch (_: Exception) {
                // normal teardown
            }
        }
        return activeLocalPort
    }

    private fun handleBridgeClient(
        wsClient: OkHttpClient,
        wsUrl: String,
        token: String,
        tcpSock: Socket
    ) {
        val pendingTx = mutableListOf<ByteArray>()
        val txLock = Any()
        var wsReady = false
        var closed = false
        var activeWs: WebSocket? = null

        fun cleanup() {
            if (closed) return
            closed = true
            openSockets.remove(tcpSock)
            activeWs?.let {
                openWebSockets.remove(it)
                runCatching { it.close(1000, "closed") }
            }
            runCatching { tcpSock.close() }
        }

        val req = Request.Builder()
            .url(wsUrl)
            .header("X-Duo-Internet-Token", token)
            .build()

        val ws = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                DuoLogger.info("network", "Android RDP tunnel WS connected (${response.code})")
                synchronized(txLock) {
                    wsReady = true
                    for (chunk in pendingTx) {
                        webSocket.send(chunk.toByteString())
                    }
                    pendingTx.clear()
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (closed) return
                runCatching {
                    val os = tcpSock.getOutputStream()
                    os.write(bytes.toByteArray())
                    os.flush()
                }.onFailure { cleanup() }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                DuoLogger.warn("network", "Android RDP tunnel WS failed: ${t.message} (code=${response?.code})")
                cleanup()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                cleanup()
            }
        })
        activeWs = ws
        openWebSockets.add(ws)

        executor.execute {
            val buf = ByteArray(32 * 1024)
            try {
                val ins: InputStream = tcpSock.getInputStream()
                while (!closed && active.get()) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    val copy = buf.copyOfRange(0, n)
                    synchronized(txLock) {
                        if (!wsReady) {
                            pendingTx.add(copy)
                        } else {
                            ws.send(copy.toByteString())
                        }
                    }
                }
            } catch (_: Exception) {
                // closed
            } finally {
                cleanup()
            }
        }
    }

    fun launchSystemRdpViewer(context: Context, hostPort: String, username: String): Boolean {
        val uriStr = buildRdpUri(hostPort, username)
        DuoLogger.info("network", "Launching system RDP viewer: $uriStr")
        val uri = Uri.parse(uriStr)
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val canHandle = intent.resolveActivity(context.packageManager) != null
        if (!canHandle) return false
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun stop() {
        active.set(false)
        activeLocalPort = 0
        runCatching { serverSocket?.close() }
        serverSocket = null
        openWebSockets.forEach { runCatching { it.close(1000, "stop") } }
        openWebSockets.clear()
        openSockets.forEach { runCatching { it.close() } }
        openSockets.clear()
    }
}
