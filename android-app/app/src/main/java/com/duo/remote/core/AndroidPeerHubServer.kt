package com.duo.remote.core

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import com.duo.remote.control.DuoAccessibilityService
import com.duo.remote.media.AndroidMultiDisplayManager
import com.duo.remote.media.AndroidMusicServer
import com.duo.remote.media.DuoCaptureService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Embedded Pure-Kotlin HTTP + RFC 6455 WebSocket Hub Server running on Android (:19840).
 * Enables direct Android <-> Android (and PC -> Android direct connect) with ZERO PC intermediary!
 * Supports:
 * - Live H.264 Screen Streaming & Touch/Scroll/Nav/Key Remote Control
 * - Windows-style Project 4 Modes (Android screen only / Duplicate / Extend / Second screen only)
 * - Bidirectional Direct File Transfer (POST /api/files/upload)
 * - Hi-Res Music Library Listing & HTTP Range Streaming (/api/music/list, /api/music/stream/<id>)
 * - Remote Wake, Remote Rotate, and Live Fleet Language Sync
 */
data class AndroidHostClient(
    val peerId: String,
    val deviceName: String,
    val platform: String,
    val ip: String,
    val mode: String,
    val displayIndex: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("peerId", peerId)
        put("deviceName", deviceName)
        put("platform", platform)
        put("ip", ip)
        put("mode", mode)
        put("displayIndex", displayIndex)
    }
}

class AndroidPeerHubServer(
    private val context: Context,
    private val peerIdProvider: () -> String,
    private val resolutionProvider: () -> Pair<Int, Int>,
    private val musicServer: AndroidMusicServer,
    private val multiDisplayManager: AndroidMultiDisplayManager,
    private val tracksProvider: () -> List<TrackInfo>,
    private val onPeerStatusChanged: (connected: Boolean, peerName: String) -> Unit,
    private val onStartScreenShareRequested: (req: PendingAndroidStreamReq, sendPacket: (ByteArray) -> Unit, sendAudio: (ByteArray) -> Unit) -> Unit,
    private val onStopScreenShareRequested: () -> Unit,
    private val onIncomingVideoPacket: (DuoProtocol.VideoPacket) -> Unit,
    private val onIncomingAudioPacket: (DuoProtocol.AudioPacket) -> Unit,
    private val onIncomingFileReceived: (TransferRecord) -> Unit,
    private val onRotateRequested: (String) -> Unit,
    private val onWakeRequested: () -> Unit,
    private val onLanguageSync: (String) -> Unit,
    private val onScreenBlankChanged: (Boolean) -> Unit,
    private val onSourceVolumeRequested: (action: String, level: Int, muted: Boolean) -> Pair<Int, Boolean> = { _, l, m -> l to m },
    private val onIncomingInstallerOffer: (InstallerPushOffer) -> Unit = {},
    private val onInstallerDecisionReceived: (deviceName: String, accepted: Boolean, status: String, error: String) -> Unit = { _, _, _, _ -> },
    private val onIdentifyHostDisplay: (IdentifyOverlayState) -> Unit = {},
    private val onAcousticRangingMessage: (JSONObject) -> Unit = {},
    private val onHostLayoutChanged: (List<DisplayNode>) -> Unit = {},
    private val openDownloadStreamProvider: ((String) -> Pair<OutputStream, String>)? = null,
    private val onInstallerServeProgress: (active: Boolean, percent: Int, fileName: String, targetIp: String) -> Unit = { _, _, _, _ -> },
    private val cachedWindowsHostProvider: () -> String? = { null },
    private val onClientsChanged: (List<AndroidHostClient>) -> Unit = {},
    private val onClaimHostRequested: (targetIp: String, targetPort: Int) -> Unit = { _, _ -> },
    private val onBecomeClientForHost: (hostIp: String, hostPort: Int, hostName: String, hostOs: String) -> Unit = { _, _, _, _ -> },
    private val onSecondOnlyConfirmNeeded: (clientName: String) -> Unit = {},
    private val onHostDisconnectExitRequested: () -> Unit = {},
    private val onRemoteClipboardReceived: (payload: JSONObject, fromIp: String) -> Unit = { _, _ -> },
    private val onRemoteCursorState: (isIBeam: Boolean) -> Unit = {}
) {
    companion object {
        private const val TAG = "DuoAndroidHub"
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    }

    private class WsClient(
        val socket: Socket,
        val out: OutputStream,
        val channel: String,
        var peerId: String,
        var peerName: String = "Android Peer",
        var platform: String = "android",
        var remoteIp: String = ""
    ) {
        private val writeLock = Any()
        // Dedicated non-blocking async video queue so a slow Wi-Fi peer NEVER stalls the encoder drain thread or other peers!
        private val videoQueue: ArrayBlockingQueue<ByteArray>? =
            if (channel == "video") ArrayBlockingQueue(8) else null
        private val queuedVideoBytes = AtomicInteger(0)
        @Volatile
        private var dropVideoUntilKey = false
        @Volatile
        private var closed = false
        private var videoWriterThread: Thread? = null

        init {
            if (channel == "video") {
                runCatching {
                    socket.tcpNoDelay = true
                    socket.sendBufferSize = 192 * 1024
                }
                videoWriterThread = Thread({
                    val q = videoQueue ?: return@Thread
                    while (!closed && !socket.isClosed) {
                        val pkt = try {
                            q.take()
                        } catch (_: InterruptedException) {
                            break
                        }
                        queuedVideoBytes.addAndGet(-pkt.size)
                        if (closed || socket.isClosed) break
                        sendFrame(0x2, pkt)
                    }
                }, "duo-hub-vid-tx-$peerId").apply {
                    isDaemon = true
                    priority = Thread.MAX_PRIORITY
                    start()
                }
            }
        }

        fun sendText(text: String) {
            sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
        }

        fun sendBinary(bytes: ByteArray) {
            val q = videoQueue
            if (q != null) {
                if (closed || socket.isClosed) return
                val isCritical = bytes.size > 5 && ((bytes[4].toInt() and 0x03) != 0)
                if (isCritical) {
                    // Keyframe/SPS+PPS arrived: clear stale queued delta frames so viewer jumps straight to live!
                    dropVideoUntilKey = false
                    while (q.size >= 4) {
                        val dropped = q.poll() ?: break
                        queuedVideoBytes.addAndGet(-dropped.size)
                    }
                } else {
                    if (dropVideoUntilKey) return
                    if (q.size >= 4 || queuedVideoBytes.get() > 262_144) {
                        dropVideoUntilKey = true
                        DuoCaptureService.instance?.requestKeyframe()
                        return
                    }
                }
                if (q.offer(bytes)) {
                    queuedVideoBytes.addAndGet(bytes.size)
                } else if (!isCritical) {
                    dropVideoUntilKey = true
                    DuoCaptureService.instance?.requestKeyframe()
                }
                return
            }
            sendFrame(0x2, bytes)
        }

        fun sendPong(payload: ByteArray) {
            sendFrame(0xA, payload)
        }

        private fun sendFrame(opcode: Int, payload: ByteArray) {
            synchronized(writeLock) {
                runCatching {
                    val len = payload.size
                    val headerLen = when {
                        len <= 125 -> 2
                        len <= 65535 -> 4
                        else -> 10
                    }
                    val frame = ByteArray(headerLen + len)
                    frame[0] = (0x80 or (opcode and 0x0F)).toByte()
                    when {
                        len <= 125 -> frame[1] = len.toByte()
                        len <= 65535 -> {
                            frame[1] = 126.toByte()
                            frame[2] = ((len shr 8) and 0xFF).toByte()
                            frame[3] = (len and 0xFF).toByte()
                        }
                        else -> {
                            frame[1] = 127.toByte()
                            val l = len.toLong()
                            for (i in 0 until 8) {
                                frame[2 + i] = ((l shr (56 - i * 8)) and 0xFF).toByte()
                            }
                        }
                    }
                    System.arraycopy(payload, 0, frame, headerLen, len)
                    out.write(frame)
                    out.flush()
                }
            }
        }

        fun close() {
            closed = true
            videoWriterThread?.interrupt()
            videoQueue?.clear()
            queuedVideoBytes.set(0)
            runCatching { socket.close() }
        }
    }

    private val executor = Executors.newCachedThreadPool()
    private val controlClients = CopyOnWriteArrayList<WsClient>()
    private val videoClients = CopyOnWriteArrayList<WsClient>()
    private val audioClients = CopyOnWriteArrayList<WsClient>()
    private val clipboardHostedFiles = ConcurrentHashMap<String, Triple<File, String, String>>()
    @Volatile
    private var lastUnboundA11yNotifyMs = 0L
    @Volatile
    private var remoteCursorNx = 0.5f
    @Volatile
    private var remoteCursorNy = 0.5f

    fun registerClipboardFile(file: File, name: String, mime: String): String {
        val token = UUID.randomUUID().toString().replace("-", "").take(16)
        if (clipboardHostedFiles.size > 40) {
            clipboardHostedFiles.keys.firstOrNull()?.let { clipboardHostedFiles.remove(it) }
        }
        clipboardHostedFiles[token] = Triple(file, name, mime)
        return "/api/clipboard/file/$token"
    }

    private fun resolveAccessibilityForInput(client: WsClient): DuoAccessibilityService? {
        val svc = DuoAccessibilityService.instance
        if (svc != null) return svc
        val rebinding = DuoAccessibilityService.attemptSelfHealRebind(context)
        val now = System.currentTimeMillis()
        if (now - lastUnboundA11yNotifyMs > 8_000L) {
            lastUnboundA11yNotifyMs = now
            val settingsOn = DuoAccessibilityService.isEnabledInOsSettings(context)
            client.sendText(
                JSONObject()
                    .put("type", "accessibility_status")
                    .put("enabled", false)
                    .put("settingsEnabled", settingsOn)
                    .put("rebinding", rebinding)
                    .put("deviceName", Build.MODEL ?: "Android")
                    .toString()
            )
            if (!rebinding) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching {
                        val msg = if (settingsOn) {
                            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                                "Trợ năng Android 9 đang bị treo sau cập nhật — khởi động lại thiết bị để điều khiển cảm ứng"
                            } else {
                                "Trợ năng DUO đang bị treo trên Android — hãy tắt rồi bật lại Trợ năng DUO để điều khiển"
                            }
                        } else {
                            "Hãy bật Trợ năng DUO để cho phép điều khiển cảm ứng từ xa"
                        }
                        android.widget.Toast.makeText(context.applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        return null
    }

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (running) return
        running = true
        runCatching { com.duo.remote.bonding.AndroidInterfaceMonitor.start(context) }
        executor.execute {
            try {
                val ss = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", DuoProtocol.ANDROID_HUB_PORT))
                }
                serverSocket = ss
                Log.i(TAG, "AndroidPeerHubServer listening on :${DuoProtocol.ANDROID_HUB_PORT}")
                DuoLogger.info("network", "Android Peer Hub listening on :${DuoProtocol.ANDROID_HUB_PORT}")
                while (running) {
                    val client = ss.accept()
                    executor.execute { handleConnection(client) }
                }
            } catch (e: Exception) {
                if (running) Log.w(TAG, "AndroidPeerHubServer stopped: ${e.message}")
            }
        }
    }

    fun stop() {
        running = false
        mirrorViewingPeerIds.clear()
        DuoAccessibilityService.onEditableFocusChanged = null
        DuoAccessibilityService.instance?.setSuppressLocalIme(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        controlClients.forEach { it.close() }
        videoClients.forEach { it.close() }
        audioClients.forEach { it.close() }
        controlClients.clear()
        videoClients.clear()
        audioClients.clear()
    }

    fun broadcastControl(json: JSONObject) {
        val text = json.toString()
        controlClients.forEach { it.sendText(text) }
    }

    fun disconnectClientGracefully(peerId: String, exitSecondaryApp: Boolean = true): Boolean {
        val ctrls = controlClients.filter { it.peerId == peerId }
        val vids = videoClients.filter { it.peerId == peerId }
        val auds = audioClients.filter { it.peerId == peerId }
        if (ctrls.isEmpty() && vids.isEmpty() && auds.isEmpty()) return false
        mirrorViewingPeerIds.remove(peerId)
        val stopPayload = JSONObject()
            .put("type", "stream_stop")
            .put("exitSecondaryApp", exitSecondaryApp)
            .put("userDisconnected", true)
            .toString()
        val hideCursorPayload = JSONObject()
            .put("type", "kvm_cursor")
            .put("visible", false)
            .toString()
        ctrls.forEach {
            runCatching { it.sendText(stopPayload) }
            runCatching { it.sendText(hideCursorPayload) }
        }
        controlClients.removeAll(ctrls.toSet())
        videoClients.removeAll(vids.toSet())
        audioClients.removeAll(auds.toSet())
        multiDisplayManager.releaseClient(peerId)
        updateRemoteControlImeSuppression()
        broadcastDisplayLayout()
        emitClientsChanged()
        if (controlClients.isEmpty()) {
            onStopScreenShareRequested()
            onScreenBlankChanged(false)
            onPeerStatusChanged(false, "")
        } else if (!hasActiveMirrorViewers()) {
            onScreenBlankChanged(false)
        }
        Thread {
            runCatching { Thread.sleep(80L) }
            ctrls.forEach { runCatching { it.close() } }
            vids.forEach { runCatching { it.close() } }
            auds.forEach { runCatching { it.close() } }
        }.start()
        return true
    }

    fun disconnectAllClientsGracefully(exitSecondaryApp: Boolean = true) {
        mirrorViewingPeerIds.clear()
        DuoAccessibilityService.onEditableFocusChanged = null
        DuoAccessibilityService.instance?.setSuppressLocalIme(false)
        val ctrls = controlClients.toList()
        val vids = videoClients.toList()
        val auds = audioClients.toList()
        val stopPayload = JSONObject()
            .put("type", "stream_stop")
            .put("exitSecondaryApp", exitSecondaryApp)
            .put("userDisconnected", true)
            .toString()
        val hideCursorPayload = JSONObject()
            .put("type", "kvm_cursor")
            .put("visible", false)
            .toString()
        ctrls.forEach {
            runCatching { it.sendText(stopPayload) }
            runCatching { it.sendText(hideCursorPayload) }
        }
        controlClients.clear()
        videoClients.clear()
        audioClients.clear()
        onClientsChanged(emptyList())
        Thread {
            runCatching { Thread.sleep(80L) }
            ctrls.forEach { runCatching { it.close() } }
            vids.forEach { runCatching { it.close() } }
            auds.forEach { runCatching { it.close() } }
        }.start()
    }

    fun disconnectAllClientsForRoleSwap() {
        mirrorViewingPeerIds.clear()
        DuoAccessibilityService.onEditableFocusChanged = null
        DuoAccessibilityService.instance?.setSuppressLocalIme(false)
        val ctrls = controlClients.toList()
        val vids = videoClients.toList()
        val auds = audioClients.toList()
        controlClients.clear()
        videoClients.clear()
        audioClients.clear()
        ctrls.forEach { it.close() }
        vids.forEach { it.close() }
        auds.forEach { it.close() }
        onClientsChanged(emptyList())
    }

    @Volatile
    private var lastMirrorConfigPacket: ByteArray? = null

    @Volatile
    private var lastMirrorKeyPacket: ByteArray? = null

    @Volatile
    private var lastMirrorStreamKey: String = ""

    @Volatile
    private var lastMirrorStreamReq: PendingAndroidStreamReq? = null

    private val mirrorViewingPeerIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val imeStateSeq = java.util.concurrent.atomic.AtomicInteger(0)

    fun hasActiveMirrorViewers(): Boolean {
        return controlClients.any {
            val m = multiDisplayManager.getSession(it.peerId)?.mode
            mirrorViewingPeerIds.contains(it.peerId) || m == "duplicate" || m == "second_only"
        }
    }

    fun restartMirrorStreamIfNeeded(): Boolean {
        if (!hasActiveMirrorViewers()) return false
        val req = lastMirrorStreamReq ?: run {
            val (sw, sh) = resolutionProvider()
            val (defW, defH) = resolveMirrorDimensions("auto", sw, sh, 0, 0)
            PendingAndroidStreamReq(defW, defH, 60, 10f, true)
        }
        startStreamingToPeers(req)
        return true
    }

    private fun updateRemoteControlImeSuppression() {
        val active = mirrorViewingPeerIds.isNotEmpty() || controlClients.any {
            val m = multiDisplayManager.getSession(it.peerId)?.mode
            m == "duplicate" || m == "second_only"
        }
        DuoAccessibilityService.instance?.setSuppressLocalIme(active)
        if (active) {
            DuoAccessibilityService.onEditableFocusChanged = { focused, retrigger ->
                val seq = imeStateSeq.incrementAndGet()
                val msg = JSONObject()
                    .put("type", "remote_ime_state")
                    .put("active", focused)
                    .put("retrigger", retrigger)
                    .put("seq", seq)
                    .toString()
                controlClients.forEach { c ->
                    if (mirrorViewingPeerIds.contains(c.peerId) ||
                        multiDisplayManager.getSession(c.peerId)?.mode in listOf("duplicate", "second_only")
                    ) {
                        c.sendText(msg)
                    }
                }
            }
            DuoAccessibilityService.onClipboardCaptured = { clipText ->
                broadcastClipboardToClients(clipText)
            }
        } else {
            DuoAccessibilityService.onEditableFocusChanged = null
        }
    }

    fun broadcastClipboardPayload(payload: JSONObject, excludePeerId: String? = null) {
        if (controlClients.isEmpty()) return
        val copy = JSONObject(payload.toString())
        copy.put("type", "clipboard_sync")
        if (!copy.has("origin") || copy.optString("origin").isBlank()) {
            copy.put("origin", peerIdProvider())
        }
        if (!copy.has("ts")) copy.put("ts", System.currentTimeMillis())
        val raw = copy.toString()
        controlClients.forEach { c ->
            if (excludePeerId == null || c.peerId != excludePeerId) {
                c.sendText(raw)
            }
        }
    }

    fun broadcastClipboardToClients(text: String, excludePeerId: String? = null) {
        if (text.isEmpty() || controlClients.isEmpty()) return
        val clipped = if (text.length > 524288) text.substring(0, 524288) else text
        val payload = JSONObject()
            .put("type", "clipboard_sync")
            .put("kind", "text")
            .put("text", clipped)
            .put("origin", peerIdProvider())
            .put("ts", System.currentTimeMillis())
        broadcastClipboardPayload(payload, excludePeerId)
    }

    private fun resolveMirrorDimensions(mode: String, sw: Int, sh: Int, reqW: Int, reqH: Int): Pair<Int, Int> {
        val safeW = sw.coerceAtLeast(320)
        val safeH = sh.coerceAtLeast(240)
        if (mode == "custom" && reqW >= 320 && reqH >= 240) {
            return com.duo.remote.media.H264CodecSupport.alignTo(reqW, 16, 320, 3840) to
                com.duo.remote.media.H264CodecSupport.alignTo(reqH, 16, 240, 3840)
        }
        val maxLong = when (mode.lowercase()) {
            "high", "native" -> maxOf(safeW, safeH).coerceAtMost(2560)
            "4k", "2160p" -> maxOf(safeW, safeH).coerceAtMost(3840)
            "2k", "1440p" -> maxOf(safeW, safeH).coerceAtMost(2560)
            "1080p" -> maxOf(safeW, safeH).coerceAtMost(1920)
            "medium", "720p" -> maxOf(safeW, safeH).coerceAtMost(1280)
            "low", "480p" -> maxOf(safeW, safeH).coerceAtMost(854)
            "360p" -> maxOf(safeW, safeH).coerceAtMost(640)
            else -> maxOf(safeW, safeH).coerceAtMost(1280) // auto
        }
        return com.duo.remote.media.H264CodecSupport.fitAspectAligned(safeW, safeH, maxLong, alignment = 16)
    }

    fun sendWakeToPeer(peerId: String) {
        val target = controlClients.firstOrNull { it.peerId == peerId } ?: return
        target.sendText(JSONObject().put("type", "wake_device").toString())
    }

    fun broadcastVideoPacket(bytes: ByteArray) {
        if (bytes.size > 5) {
            val flags = bytes[4].toInt() and 0xFF
            if ((flags and DuoProtocol.VIDEO_FLAG_CONFIG) != 0) {
                lastMirrorConfigPacket = bytes.copyOf()
            }
            if ((flags and DuoProtocol.VIDEO_FLAG_KEYFRAME) != 0) {
                lastMirrorKeyPacket = bytes.copyOf()
            }
        }
        // Mirror / Duplicate / Second-Only / Active Remote-Control Viewers all receive live H264 stream!
        // Only skip peers exclusively receiving an independent Extend VirtualDisplay stream.
        videoClients.forEach { vc ->
            val sess = multiDisplayManager.getSession(vc.peerId)
            val isViewing = mirrorViewingPeerIds.contains(vc.peerId)
            val shouldSend = when {
                sess == null -> true
                sess.mode == "extend" -> false
                isViewing -> true
                sess.mode == "duplicate" || sess.mode == "second_only" -> true
                else -> false
            }
            if (shouldSend) {
                vc.sendBinary(bytes)
            }
        }
    }

    fun sendVideoToPeer(peerId: String, bytes: ByteArray) {
        videoClients.forEach { vc ->
            if (vc.peerId == peerId) {
                vc.sendBinary(bytes)
            }
        }
    }

    fun broadcastAudioPacket(bytes: ByteArray) {
        audioClients.forEach { it.sendBinary(bytes) }
    }

    fun getConnectedClients(): List<AndroidHostClient> {
        return controlClients.map { c ->
            val sess = multiDisplayManager.getSession(c.peerId)
            AndroidHostClient(
                peerId = c.peerId,
                deviceName = c.peerName,
                platform = c.platform,
                ip = c.remoteIp,
                mode = sess?.mode ?: "source_only",
                displayIndex = sess?.displayIndex ?: 2
            )
        }
    }

    private fun emitClientsChanged() {
        runCatching { onClientsChanged(getConnectedClients()) }
    }

    fun sendControlToPeer(peerId: String, json: JSONObject): Boolean {
        val text = json.toString()
        val targets = controlClients.filter { it.peerId == peerId }
        targets.forEach { it.sendText(text) }
        return targets.isNotEmpty()
    }

    fun sendProjectModeToPeer(peerId: String, mode: String): Boolean {
        val target = controlClients.firstOrNull { it.peerId == peerId } ?: return false
        val req = JSONObject()
            .put("type", "project_mode_request")
            .put("mode", mode)
            .put("direction", "win_to_android")
        dispatchWsMessage(target, 0x1, req.toString().toByteArray(Charsets.UTF_8))
        return true
    }

    fun sendProjectModeToAll(mode: String): Int {
        var count = 0
        controlClients.forEach { c ->
            val req = JSONObject()
                .put("type", "project_mode_request")
                .put("mode", mode)
                .put("direction", "win_to_android")
            dispatchWsMessage(c, 0x1, req.toString().toByteArray(Charsets.UTF_8))
            count++
        }
        return count
    }

    fun sendKvmCursor(peerId: String, visible: Boolean, nx: Float, ny: Float, scale: Float = 1f) {
        val c = controlClients.firstOrNull { it.peerId == peerId } ?: return
        // Hide cursor on all OTHER clients so zero ghost cursors ever remain!
        if (visible) {
            val hideJson = JSONObject()
                .put("type", "kvm_cursor")
                .put("visible", false)
                .put("nx", 0.5)
                .put("ny", 0.5)
                .toString()
            controlClients.forEach { other ->
                if (other.peerId != peerId) other.sendText(hideJson)
            }
        }
        if (c.platform == "windows") {
            if (visible) {
                c.sendText(
                    JSONObject()
                        .put("type", "kvm_input")
                        .put("kind", "mouse_move")
                        .put("x", nx.toDouble())
                        .put("y", ny.toDouble())
                        .toString()
                )
            }
        } else {
            c.sendText(
                JSONObject()
                    .put("type", "kvm_cursor")
                    .put("visible", visible)
                    .put("nx", nx.toDouble())
                    .put("ny", ny.toDouble())
                    .put("scale", scale.toDouble())
                    .put("shape", "crosshair")
                    .toString()
            )
        }
    }

    fun clearAllKvmCursors() {
        val hideJson = JSONObject()
            .put("type", "kvm_cursor")
            .put("visible", false)
            .put("nx", 0.5)
            .put("ny", 0.5)
            .toString()
        controlClients.forEach { it.sendText(hideJson) }
    }

    fun sendKvmInputToPeer(peerId: String, input: JSONObject): Boolean {
        val c = controlClients.firstOrNull { it.peerId == peerId } ?: return false
        val kind = input.optString("kind", "")
        if (c.platform == "windows") {
            val msg = JSONObject(input.toString()).put("type", "kvm_input")
            c.sendText(msg.toString())
            return true
        }
        // Target is an Android secondary client: route directly to Accessibility + KvmPointerView!
        when (kind) {
            "mouse_move" -> {
                val nx = input.optDouble("x", 0.5).coerceIn(0.0, 1.0)
                val ny = input.optDouble("y", 0.5).coerceIn(0.0, 1.0)
                sendKvmCursor(peerId, true, nx.toFloat(), ny.toFloat())
                if (input.optBoolean("dragging", false)) {
                    c.sendText(JSONObject().put("type", "touch").put("action", "move").put("x", nx).put("y", ny).toString())
                }
            }
            "mouse_button" -> {
                val btn = input.optString("button", "left")
                val act = input.optString("action", "click")
                val nx = input.optDouble("x", 0.5).coerceIn(0.0, 1.0)
                val ny = input.optDouble("y", 0.5).coerceIn(0.0, 1.0)
                sendKvmCursor(peerId, true, nx.toFloat(), ny.toFloat())
                if (btn == "right") {
                    if (act == "click" || act == "up") {
                        c.sendText(JSONObject().put("type", "android_action").put("action", "back").toString())
                    }
                } else {
                    when (act) {
                        "down" -> c.sendText(JSONObject().put("type", "touch").put("action", "down").put("x", nx).put("y", ny).toString())
                        "up" -> c.sendText(JSONObject().put("type", "touch").put("action", "up").put("x", nx).put("y", ny).toString())
                        "click", "dblclick" -> {
                            c.sendText(JSONObject().put("type", "touch").put("action", "down").put("x", nx).put("y", ny).toString())
                            c.sendText(JSONObject().put("type", "touch").put("action", "up").put("x", nx).put("y", ny).toString())
                        }
                    }
                }
            }
            "mouse_scroll" -> {
                c.sendText(
                    JSONObject()
                        .put("type", "mouse_scroll")
                        .put("dx", input.optDouble("dx", 0.0))
                        .put("dy", input.optDouble("dy", 0.0))
                        .put("x", input.optDouble("x", 0.5))
                        .put("y", input.optDouble("y", 0.5))
                        .toString()
                )
            }
            "key" -> {
                c.sendText(JSONObject().put("type", "key").put("key", input.optString("key", "")).put("code", input.optString("code", "")).toString())
            }
            "text" -> {
                c.sendText(JSONObject().put("type", "text").put("text", input.optString("text", "")).toString())
            }
            "android_action" -> {
                c.sendText(JSONObject().put("type", "android_action").put("action", input.optString("action", "")).toString())
            }
            else -> {
                c.sendText(JSONObject(input.toString()).put("type", "kvm_input").toString())
            }
        }
        return true
    }

    fun requestRemoteClientStream(peerId: String, width: Int = 1280, height: Int = 720, fps: Int = 60, bitrateMbps: Int = 10): Boolean {
        val target = controlClients.firstOrNull { it.peerId == peerId } ?: return false
        val dir = if (target.platform == "android") "android_to_win" else "win_to_android"
        return sendControlToPeer(
            peerId,
            JSONObject()
                .put("type", "stream_start")
                .put("direction", dir)
                .put("width", width)
                .put("height", height)
                .put("fps", fps)
                .put("bitrateMbps", bitrateMbps)
                .put("includeAudio", true)
        )
    }

    fun stopRemoteClientStream(peerId: String, exitSecondaryApp: Boolean = false): Boolean {
        return sendControlToPeer(
            peerId,
            JSONObject()
                .put("type", "stream_stop")
                .put("exitSecondaryApp", exitSecondaryApp)
        )
    }

    fun broadcastDisplayLayout(): List<DisplayNode> {
        val nodes = multiDisplayManager.buildDisplayLayout()
        onHostLayoutChanged(nodes)
        emitClientsChanged()
        val arr = JSONArray()
        nodes.forEach { arr.put(it.toJson()) }
        broadcastControl(JSONObject().put("type", "display_layout_state").put("displays", arr))
        return nodes
    }

    fun triggerIdentifyDisplays(durationMs: Long = 3000L): List<DisplayNode> {
        val clamped = durationMs.coerceIn(1000L, 10000L)
        val nodes = multiDisplayManager.buildDisplayLayout()
        multiDisplayManager.showIdentifyOnPresentations(clamped)
        nodes.firstOrNull { it.isPrimary }?.let { primary ->
            onIdentifyHostDisplay(
                IdentifyOverlayState(
                    displayIndex = primary.displayIndex,
                    customName = primary.customName,
                    deviceName = primary.deviceName,
                    width = primary.width,
                    height = primary.height,
                    refreshRate = primary.refreshRate,
                    expiresAtMs = System.currentTimeMillis() + clamped
                )
            )
        }
        controlClients.forEach { client ->
            val node = nodes.firstOrNull { it.deviceId == client.peerId }
            val idx = node?.displayIndex ?: (multiDisplayManager.getSession(client.peerId)?.displayIndex ?: 2)
            client.sendText(
                JSONObject().apply {
                    put("type", "identify_display")
                    put("displayIndex", idx)
                    put("deviceId", client.peerId)
                    put("customName", node?.customName ?: client.peerName)
                    put("deviceName", node?.deviceName ?: client.peerName)
                    put("width", node?.width ?: 1920)
                    put("height", node?.height ?: 1080)
                    put("refreshRate", node?.refreshRate ?: 60)
                    put("durationMs", clamped)
                }.toString()
            )
        }
        DuoLogger.info("project", "Identify triggered across ${nodes.size} Android Host displays")
        return nodes
    }

    private fun parseQueryParam(fullTarget: String, key: String): String {
        val qs = fullTarget.substringAfter("?", "")
        if (qs.isBlank()) return ""
        for (pair in qs.split("&")) {
            val k = pair.substringBefore("=")
            if (k == key) {
                return runCatching { URLDecoder.decode(pair.substringAfter("=", ""), "UTF-8") }.getOrDefault("")
            }
        }
        return ""
    }

    private fun handleConnection(socket: Socket) {
        runCatching {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            runCatching {
                socket.receiveBufferSize = 1024 * 1024
                socket.sendBufferSize = 1024 * 1024
            }
            val bis = BufferedInputStream(socket.getInputStream(), 512 * 1024)
            val out = socket.getOutputStream()

            val headerBytes = readHttpHeaders(bis) ?: run {
                socket.close()
                return
            }
            val headerText = String(headerBytes, Charsets.ISO_8859_1)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) {
                socket.close()
                return
            }
            val reqParts = lines[0].split(" ")
            if (reqParts.size < 2) {
                socket.close()
                return
            }
            val method = reqParts[0].uppercase()
            val fullTarget = reqParts[1]
            val pathOnly = fullTarget.substringBefore("?")
            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
                }
            }

            val upgrade = headers["upgrade"]?.lowercase()
            val wsKey = headers["sec-websocket-key"]
            if (upgrade == "websocket" && !wsKey.isNullOrBlank()) {
                handleWebSocket(socket, bis, out, fullTarget, pathOnly, wsKey)
                return
            }

            handleHttp(socket, bis, out, method, pathOnly, headers, fullTarget)
        }.onFailure {
            runCatching { socket.close() }
        }
    }

    private fun readHttpHeaders(input: BufferedInputStream): ByteArray? {
        val baos = ByteArrayOutputStream(1024)
        var state = 0
        while (baos.size() < 16384) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return baos.toByteArray() else 0
                else -> 0
            }
        }
        return null
    }

    private fun handleWebSocket(
        socket: Socket,
        input: BufferedInputStream,
        out: OutputStream,
        fullTarget: String,
        path: String,
        wsKey: String
    ) {
        val acceptHash = MessageDigest.getInstance("SHA-1").digest((wsKey + WS_GUID).toByteArray(Charsets.ISO_8859_1))
        val accept = Base64.encodeToString(acceptHash, Base64.NO_WRAP)
        val handshake = "HTTP/1.1 101 Switching Protocols\r\n" +
            "Upgrade: websocket\r\n" +
            "Connection: Upgrade\r\n" +
            "Sec-WebSocket-Accept: $accept\r\n\r\n"
        out.write(handshake.toByteArray(Charsets.ISO_8859_1))
        out.flush()

        val channel = when {
            path.startsWith("/ws/video") -> "video"
            path.startsWith("/ws/audio") -> "audio"
            else -> "control"
        }
        val queryPeerId = parseQueryParam(fullTarget, "peerId").trim()
        val queryOs = parseQueryParam(fullTarget, "os").trim().lowercase()
        val remoteIp = socket.inetAddress?.hostAddress.orEmpty().removePrefix("::ffff:")
        val matchedControlPeerId = if (queryPeerId.isBlank() && channel != "control" && remoteIp.isNotBlank()) {
            controlClients.lastOrNull { it.remoteIp == remoteIp }?.peerId.orEmpty()
        } else ""
        val initialPeerId = queryPeerId.ifBlank {
            matchedControlPeerId.ifBlank { "peer-${remoteIp.ifBlank { "net" }}-${socket.port}" }
        }
        val client = WsClient(
            socket = socket,
            out = out,
            channel = channel,
            peerId = initialPeerId,
            platform = if (queryOs == "windows") "windows" else "android",
            remoteIp = remoteIp
        )

        when (channel) {
            "control" -> {
                controlClients.add(client)
                val sess = multiDisplayManager.registerClient(client.peerId, client.peerName, client.platform, 1920, 1080)
                sendHelloToPeer(client, sess.displayIndex)
                syncMusicListToPeer(client)
                broadcastDisplayLayout()
                onPeerStatusChanged(true, client.peerName)
            }
            "video" -> {
                videoClients.add(client)
                if (DuoCaptureService.instance?.isVideoStreaming() == true) {
                    lastMirrorConfigPacket?.let { client.sendBinary(it) }
                    lastMirrorKeyPacket?.let { client.sendBinary(it) }
                    DuoCaptureService.instance?.requestKeyframe()
                }
            }
            "audio" -> audioClients.add(client)
        }

        try {
            readWebSocketLoop(input, client)
        } finally {
            controlClients.remove(client)
            videoClients.remove(client)
            audioClients.remove(client)
            client.close()
            if (channel == "control") {
                mirrorViewingPeerIds.remove(client.peerId)
                updateRemoteControlImeSuppression()
                // Release ONLY this disconnected client's independent VirtualDisplay & encoder!
                multiDisplayManager.releaseClient(client.peerId)
                broadcastDisplayLayout()
                val anyMirrorClientLeft = controlClients.any {
                    val m = multiDisplayManager.getSession(it.peerId)?.mode
                    m == "duplicate" || m == "second_only" || mirrorViewingPeerIds.contains(it.peerId)
                }
                if (controlClients.isEmpty()) {
                    onStopScreenShareRequested()
                    onScreenBlankChanged(false)
                    onPeerStatusChanged(false, "")
                } else {
                    if (!anyMirrorClientLeft) {
                        onScreenBlankChanged(false)
                    }
                    onPeerStatusChanged(true, controlClients.first().peerName)
                }
            }
        }
    }

    private fun readWebSocketLoop(input: BufferedInputStream, client: WsClient) {
        val fragBuffer = ByteArrayOutputStream()
        var fragOpcode = 0

        while (running && !client.socket.isClosed) {
            val b0 = input.read()
            if (b0 == -1) break
            val b1 = input.read()
            if (b1 == -1) break

            val fin = (b0 and 0x80) != 0
            val opcode = b0 and 0x0F
            val masked = (b1 and 0x80) != 0
            var payloadLen = (b1 and 0x7F).toLong()

            if (payloadLen == 126L) {
                val hi = input.read()
                val lo = input.read()
                if (hi == -1 || lo == -1) break
                payloadLen = ((hi shl 8) or lo).toLong()
            } else if (payloadLen == 127L) {
                payloadLen = 0L
                for (i in 0 until 8) {
                    val b = input.read()
                    if (b == -1) return
                    payloadLen = (payloadLen shl 8) or (b.toLong() and 0xFF)
                }
            }

            if (payloadLen > 16L * 1024L * 1024L) break // safety limit 16MB

            val maskKey = if (masked) {
                val mk = ByteArray(4)
                if (!readFully(input, mk)) break
                mk
            } else null

            val payload = ByteArray(payloadLen.toInt())
            if (payload.isNotEmpty() && !readFully(input, payload)) break
            if (maskKey != null) {
                for (i in payload.indices) {
                    payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                }
            }

            when (opcode) {
                0x8 -> break // Close
                0x9 -> client.sendPong(payload) // Ping -> Pong
                0xA -> { /* Pong */ }
                0x0 -> { // Continuation
                    fragBuffer.write(payload)
                    if (fin) {
                        val full = fragBuffer.toByteArray()
                        fragBuffer.reset()
                        dispatchWsMessage(client, fragOpcode, full)
                    }
                }
                0x1, 0x2 -> {
                    if (fin) {
                        dispatchWsMessage(client, opcode, payload)
                    } else {
                        fragOpcode = opcode
                        fragBuffer.reset()
                        fragBuffer.write(payload)
                    }
                }
            }
        }
    }

    private fun readFully(input: InputStream, dest: ByteArray): Boolean {
        var off = 0
        while (off < dest.size) {
            val n = input.read(dest, off, dest.size - off)
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun dispatchWsMessage(client: WsClient, opcode: Int, payload: ByteArray) {
        try {
            dispatchWsMessageInternal(client, opcode, payload)
        } catch (t: Throwable) {
            DuoLogger.error("network", "AndroidPeerHubServer dispatch error: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun dispatchWsMessageInternal(client: WsClient, opcode: Int, payload: ByteArray) {
        if (opcode == 0x2) {
            when (client.channel) {
                "video" -> {
                    val pkt = DuoProtocol.unpackVideoFrame(payload) ?: return
                    onIncomingVideoPacket(pkt)
                }
                "audio" -> {
                    val pkt = DuoProtocol.unpackAudioFrame(payload) ?: return
                    onIncomingAudioPacket(pkt)
                }
            }
            return
        }

        if (opcode != 0x1 || client.channel != "control") return
        val json = runCatching { JSONObject(String(payload, Charsets.UTF_8)) }.getOrNull() ?: return
        val type = json.optString("type")

        when (type) {
            "ping" -> client.sendText(JSONObject().put("type", "pong").put("t", json.optLong("t")).put("serverNow", System.currentTimeMillis()).toString())
            "clock_sync_req" -> {
                val res = JSONObject()
                    .put("type", "clock_sync_res")
                    .put("t0", json.optLong("t0"))
                    .put("serverNow", System.currentTimeMillis())
                    .put("hostMonoUs", System.nanoTime() / 1000L)
                if (json.has("t1Us")) res.put("t1Us", json.optLong("t1Us"))
                client.sendText(res.toString())
            }
            "music_all_sync_request", "ptp_burst_sync" -> {
                broadcastControl(JSONObject().put("type", "ptp_burst_sync").put("broadcast", true))
            }
            "acoustic_ranging_ready", "acoustic_ranging_pingpong_res",
            "acoustic_ranging_tdma_ready", "acoustic_ranging_tdma_res" -> {
                if (!json.has("deviceId") || json.optString("deviceId").isBlank()) {
                    json.put("deviceId", client.peerId)
                }
                onAcousticRangingMessage(json)
            }
            "hello" -> {
                val remotePid = json.optString("peerId", "").trim()
                if (remotePid.isNotBlank() && remotePid == peerIdProvider()) {
                    DuoLogger.warn("network", "Closed self-loopback connection on AndroidPeerHubServer")
                    client.close()
                    return
                }
                if (remotePid.isNotBlank() && remotePid != client.peerId) {
                    val oldId = client.peerId
                    multiDisplayManager.releaseClient(oldId)
                    if (mirrorViewingPeerIds.remove(oldId)) {
                        mirrorViewingPeerIds.add(remotePid)
                    }
                    client.peerId = remotePid
                    videoClients.filter {
                        it.peerId == oldId || (it.peerId.startsWith("peer-") && it.remoteIp == client.remoteIp)
                    }.forEach { it.peerId = remotePid }
                    audioClients.filter {
                        it.peerId == oldId || (it.peerId.startsWith("peer-") && it.remoteIp == client.remoteIp)
                    }.forEach { it.peerId = remotePid }
                }
                client.peerName = json.optString("deviceName", "Remote Device").ifBlank { "Remote Device" }
                client.platform = json.optString("os", "android").ifBlank { "android" }
                val rw = json.optInt("screenWidth", 1920).coerceAtLeast(320)
                val rh = json.optInt("screenHeight", 1080).coerceAtLeast(240)
                val sess = multiDisplayManager.registerClient(client.peerId, client.peerName, client.platform, rw, rh)
                if (DuoAccessibilityService.instance == null) {
                    DuoAccessibilityService.attemptSelfHealRebind(context)
                }
                sendHelloToPeer(client, sess.displayIndex)
                broadcastDisplayLayout()
                onPeerStatusChanged(true, client.peerName)
            }
            "wake_host", "wake_device" -> {
                onWakeRequested()
                DuoBackgroundService.triggerWakeScreenNotification(context)
                client.sendText(JSONObject().put("type", "host_awake").put("ok", true).toString())
            }
            "rotate_screen" -> onRotateRequested(json.optString("rotation", "next"))
            "set_language" -> {
                val lang = json.optString("lang", "auto")
                if (lang.isNotBlank()) onLanguageSync(lang)
            }
            "source_volume" -> {
                val act = json.optString("action", "set")
                val lvl = json.optInt("level", 80)
                val muted = json.optBoolean("muted", false)
                val (applied, isMuted) = onSourceVolumeRequested(act, lvl, muted)
                broadcastControl(
                    JSONObject()
                        .put("type", "source_volume_state")
                        .put("source", "android")
                        .put("level", applied)
                        .put("muted", isMuted)
                        .put("deviceName", Build.MODEL ?: "Android")
                )
            }
            "touch" -> {
                val act = json.optString("action", "up")
                val nx = json.optDouble("x", 0.5).toFloat()
                val ny = json.optDouble("y", 0.5).toFloat()
                if (!multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, act, nx, ny)) {
                    resolveAccessibilityForInput(client)?.handleTouch(act, nx, ny)
                }
            }
            "touch_multi" -> {
                val act = json.optString("action", "up")
                val x0 = json.optDouble("x0", 0.4).toFloat()
                val y0 = json.optDouble("y0", 0.5).toFloat()
                val x1 = json.optDouble("x1", 0.6).toFloat()
                val y1 = json.optDouble("y1", 0.5).toFloat()
                resolveAccessibilityForInput(client)?.handleMultiTouch(act, x0, y0, x1, y1)
            }
            "query_ime_state" -> {
                DuoAccessibilityService.instance?.queryEditableFocusNow()
            }
            "mouse_button" -> {
                val btn = json.optString("button", "left")
                val act = json.optString("action", "click")
                val hasCoords = json.has("x") && json.has("y")
                val nx = if (hasCoords) json.optDouble("x", 0.5).toFloat() else remoteCursorNx
                val ny = if (hasCoords) json.optDouble("y", 0.5).toFloat() else remoteCursorNy
                val isExt = multiDisplayManager.getSession(client.peerId)?.mode == "extend"
                if (isExt) {
                    when (act) {
                        "down" -> multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, "down", nx, ny)
                        "up" -> multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, "up", nx, ny)
                        "click", "dblclick" -> {
                            multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, "down", nx, ny)
                            multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, "up", nx, ny)
                        }
                    }
                } else if (btn == "right") {
                    if (act == "click" || act == "up") {
                        resolveAccessibilityForInput(client)?.handleSystemAction("back")
                    }
                } else {
                    val svc = resolveAccessibilityForInput(client)
                    when (act) {
                        "down" -> svc?.handleTouch("down", nx, ny)
                        "up" -> svc?.handleTouch("up", nx, ny)
                        "click", "dblclick" -> {
                            svc?.handleTouch("down", nx, ny)
                            svc?.handleTouch("up", nx, ny)
                        }
                    }
                }
            }
            "mouse_move" -> {
                if (json.optBoolean("relative", false)) {
                    val (sw, sh) = resolutionProvider()
                    val dx = json.optDouble("dx", 0.0).toFloat()
                    val dy = json.optDouble("dy", 0.0).toFloat()
                    remoteCursorNx = (remoteCursorNx + dx / sw.coerceAtLeast(320)).coerceIn(0f, 1f)
                    remoteCursorNy = (remoteCursorNy + dy / sh.coerceAtLeast(240)).coerceIn(0f, 1f)
                    resolveAccessibilityForInput(client)?.updateKvmCursor(true, remoteCursorNx, remoteCursorNy, 1f, "crosshair")
                } else {
                    val nx = json.optDouble("x", 0.5).toFloat()
                    val ny = json.optDouble("y", 0.5).toFloat()
                    remoteCursorNx = nx.coerceIn(0f, 1f)
                    remoteCursorNy = ny.coerceIn(0f, 1f)
                    if (!multiDisplayManager.dispatchPointerToExtendedClient(client.peerId, "move", nx, ny)) {
                        resolveAccessibilityForInput(client)?.handleTouch("move", nx, ny)
                    }
                }
            }
            "mouse_scroll" -> {
                resolveAccessibilityForInput(client)?.handleScroll(
                    json.optDouble("dx", 0.0).toFloat(),
                    json.optDouble("dy", 0.0).toFloat(),
                    json.optDouble("x", 0.5).toFloat(),
                    json.optDouble("y", 0.5).toFloat()
                )
            }
            "android_action" -> resolveAccessibilityForInput(client)?.handleSystemAction(json.optString("action"))
            "clipboard_sync" -> {
                onRemoteClipboardReceived(json, client.remoteIp)
                broadcastClipboardPayload(json, excludePeerId = client.peerId)
            }
            "cursor_state" -> {
                onRemoteCursorState(json.optBoolean("isIBeam", false))
            }
            "key" -> resolveAccessibilityForInput(client)?.handleSpecialKey(
                json.optString("key"),
                json.optString("text", "").takeIf { it.isNotEmpty() }
            )
            "text" -> {
                val txt = json.optString("text")
                if (!multiDisplayManager.dispatchTextToExtendedClient(client.peerId, txt)) {
                    resolveAccessibilityForInput(client)?.handleTextInput(txt)
                }
            }
            "text_delta" -> {
                val del = json.optInt("deleteBefore", 0)
                val txt = json.optString("text", "")
                if (del == 0 && multiDisplayManager.dispatchTextToExtendedClient(client.peerId, txt)) {
                    // handled on extended VirtualDisplay
                } else {
                    resolveAccessibilityForInput(client)?.handleTextDelta(del, txt)
                }
            }
            "request_keyframe" -> {
                multiDisplayManager.requestKeyframe(client.peerId)
                DuoCaptureService.instance?.requestKeyframe()
            }
            "get_display_layout" -> {
                val arr = JSONArray()
                multiDisplayManager.buildDisplayLayout().forEach { arr.put(it.toJson()) }
                client.sendText(JSONObject().put("type", "display_layout_state").put("displays", arr).toString())
            }
            "apply_display_layout" -> {
                val arr = json.optJSONArray("displays")
                val list = mutableListOf<JSONObject>()
                if (arr != null) {
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list.add(it) }
                }
                multiDisplayManager.applyDisplayLayout(list)
                broadcastDisplayLayout()
            }
            "set_display_alias" -> {
                val did = json.optString("deviceId", "")
                val name = json.optString("customName", "")
                if (did.isNotBlank()) {
                    multiDisplayManager.setCustomAlias(did, name)
                    broadcastDisplayLayout()
                }
            }
            "identify_displays" -> {
                triggerIdentifyDisplays(json.optLong("durationMs", 3000L))
            }

            "stream_start", "stream_config" -> {
                mirrorViewingPeerIds.add(client.peerId)
                updateRemoteControlImeSuppression()
                // Re-bind any un-tagged video socket from the same IP so frames route immediately!
                videoClients.filter { it.peerId.startsWith("peer-") && it.remoteIp == client.remoteIp }
                    .forEach { it.peerId = client.peerId }
                val (sw, sh) = resolutionProvider()
                val reqMode = json.optString("mode", "auto")
                val reqW = json.optInt("width", 0)
                val reqH = json.optInt("height", 0)
                val (defW, defH) = resolveMirrorDimensions(reqMode, sw, sh, reqW, reqH)
                val defaultFps = if (reqMode.lowercase() in setOf("low", "360p", "480p")) 30 else 60
                val defaultMbps = when (reqMode.lowercase()) {
                    "high", "native", "4k", "2160p" -> 20.0
                    "2k", "1440p" -> 14.0
                    "1080p" -> 10.0
                    "medium", "720p" -> 6.0
                    "low", "480p" -> 3.0
                    "360p" -> 1.8
                    else -> 10.0
                }
                val fps = json.optInt("fps", defaultFps).coerceIn(15, 120)
                val mbps = json.optDouble("bitrateMbps", defaultMbps).toFloat().coerceIn(2f, 30f)
                val incAudio = json.optBoolean("includeAudio", true)
                val specKey = "${defW}x${defH}@${fps}@${mbps}"
                val isConfigChange = type == "stream_config" || specKey != lastMirrorStreamKey
                if (DuoCaptureService.instance?.isVideoStreaming() == true && !isConfigChange) {
                    lastMirrorConfigPacket?.let { sendVideoToPeer(client.peerId, it) }
                    lastMirrorKeyPacket?.let { sendVideoToPeer(client.peerId, it) }
                    DuoCaptureService.instance?.requestKeyframe()
                    client.sendText(
                        JSONObject().apply {
                            put("type", "stream_status")
                            put("active", true)
                            put("direction", "win_to_android")
                            put("width", defW)
                            put("height", defH)
                            put("fps", fps)
                            put("bitrateMbps", mbps)
                        }.toString()
                    )
                } else {
                    lastMirrorStreamKey = specKey
                    startStreamingToPeers(PendingAndroidStreamReq(defW, defH, fps, mbps, incAudio))
                }
            }

            "stream_stop" -> {
                val shouldExit = json.optBoolean("exitSecondaryApp", false)
                mirrorViewingPeerIds.remove(client.peerId)
                updateRemoteControlImeSuppression()
                val anyMirrorLeft = controlClients.any {
                    val m = multiDisplayManager.getSession(it.peerId)?.mode
                    m == "duplicate" || m == "second_only" || mirrorViewingPeerIds.contains(it.peerId)
                }
                if (!anyMirrorLeft || shouldExit) {
                    lastMirrorConfigPacket = null
                    lastMirrorKeyPacket = null
                    lastMirrorStreamKey = ""
                    onStopScreenShareRequested()
                    onScreenBlankChanged(false)
                }
                if (shouldExit) {
                    onHostDisconnectExitRequested()
                }
            }

            "role_swap_ack" -> {
                DuoLogger.info("network", "Role swap acknowledged by ${json.optString("clientName", client.peerName)} (${json.optString("clientOs", "windows")})")
            }
            "role_swap_to_client" -> {
                val isUsb = json.optBoolean("isUsb", false) ||
                    client.remoteIp == "127.0.0.1" ||
                    client.remoteIp == "localhost"
                val rawHostIp = json.optString("hostIp", "").trim()
                val hostOs = json.optString("hostOs", client.platform).ifBlank { "android" }
                val hostIp = if (isUsb) {
                    "127.0.0.1"
                } else {
                    rawHostIp.ifBlank { client.remoteIp }
                }
                val defaultPort = when {
                    isUsb && hostOs == "android" -> DuoProtocol.USB_PEER_HUB_PORT
                    hostOs == "android" -> DuoProtocol.ANDROID_HUB_PORT
                    else -> DuoProtocol.HUB_PORT
                }
                val hostPort = json.optInt("hostPort", defaultPort)
                val hostName = json.optString("hostName", client.peerName).ifBlank { "Host" }
                if (hostIp.isNotBlank()) {
                    DuoLogger.info("network", "WS role_swap_to_client from $hostName ($hostOs @ $hostIp:$hostPort, usb=$isUsb) -> connecting as Secondary Client")
                    onBecomeClientForHost(hostIp, hostPort, hostName, hostOs)
                }
            }
            "project_mode_request" -> {
                val mode = json.optString("mode", "duplicate")
                val dir = json.optString("direction", "win_to_android")
                val sess = multiDisplayManager.getSession(client.peerId)
                    ?: multiDisplayManager.registerClient(client.peerId, client.peerName, client.platform, 1920, 1080)
                when (mode) {
                    "source_only" -> {
                        multiDisplayManager.stopExtendSession(client.peerId)
                        sess.mode = "source_only"
                        client.sendText(
                            JSONObject()
                                .put("type", "project_mode_state")
                                .put("mode", "source_only")
                                .put("direction", dir)
                                .put("displaySlot", sess.displayIndex)
                                .toString()
                        )
                        val anyMirrorLeft = controlClients.any {
                            val m = multiDisplayManager.getSession(it.peerId)?.mode
                            m == "duplicate" || m == "second_only" || mirrorViewingPeerIds.contains(it.peerId)
                        }
                        if (!anyMirrorLeft) {
                            onScreenBlankChanged(false)
                            onStopScreenShareRequested()
                        }
                        broadcastDisplayLayout()
                    }
                    "kvm" -> {
                        // KVM mode: Keep every device's own screen untouched, share mouse/keyboard/D-pad seamlessly!
                        multiDisplayManager.stopExtendSession(client.peerId)
                        sess.mode = "kvm"
                        onScreenBlankChanged(false)
                        val anyMirrorLeft = controlClients.any {
                            val m = multiDisplayManager.getSession(it.peerId)?.mode
                            m == "duplicate" || m == "second_only" || mirrorViewingPeerIds.contains(it.peerId)
                        }
                        if (!anyMirrorLeft) {
                            onStopScreenShareRequested()
                        }
                        client.sendText(
                            JSONObject()
                                .put("type", "project_mode_state")
                                .put("mode", "kvm")
                                .put("direction", dir)
                                .put("displaySlot", sess.displayIndex)
                                .toString()
                        )
                        client.sendText(
                            JSONObject()
                                .put("type", "stream_status")
                                .put("active", false)
                                .put("direction", "win_to_android")
                                .put("displayMode", "kvm")
                                .put("displaySlot", sess.displayIndex)
                                .toString()
                        )
                        broadcastDisplayLayout()
                    }
                    "extend" -> {
                        // STRICTLY INDEPENDENT VirtualDisplay + Presentation + SurfaceH264Encoder per client!
                        onScreenBlankChanged(false)
                        val reqW = json.optInt("width", sess.width).coerceIn(640, 1920)
                        val reqH = json.optInt("height", sess.height).coerceIn(480, 1920)
                        val extSess = multiDisplayManager.startExtendSession(
                            peerId = client.peerId,
                            reqWidth = reqW,
                            reqHeight = reqH,
                            fps = 60,
                            bitrateMbps = 8f
                        ) { videoPkt ->
                            sendVideoToPeer(client.peerId, videoPkt)
                        }
                        val slot = extSess?.displayIndex ?: sess.displayIndex
                        client.sendText(
                            JSONObject()
                                .put("type", "project_mode_state")
                                .put("mode", "extend")
                                .put("direction", dir)
                                .put("displaySlot", slot)
                                .toString()
                        )
                        client.sendText(
                            JSONObject().apply {
                                put("type", "stream_status")
                                put("active", true)
                                put("direction", "win_to_android")
                                put("displayMode", "extend")
                                put("displaySlot", slot)
                                put("width", extSess?.width ?: reqW)
                                put("height", extSess?.height ?: reqH)
                                put("fps", 60)
                                put("bitrateMbps", 8)
                            }.toString()
                        )
                        broadcastDisplayLayout()
                    }
                    "duplicate", "second_only" -> {
                        multiDisplayManager.stopExtendSession(client.peerId)
                        sess.mode = mode
                        // For second_only: NEVER blindly dim Host before confirming secondary screen displays!
                        if (mode == "duplicate") {
                            onScreenBlankChanged(false)
                        } else {
                            onSecondOnlyConfirmNeeded(client.peerName)
                        }
                        client.sendText(
                            JSONObject()
                                .put("type", "project_mode_state")
                                .put("mode", mode)
                                .put("direction", dir)
                                .put("displaySlot", sess.displayIndex)
                                .toString()
                        )
                        val (sw, sh) = resolutionProvider()
                        val aspect = sw.toFloat() / sh.coerceAtLeast(1).toFloat()
                        val maxLong = 1280
                        val (fitW, fitH) = if (sw >= sh) {
                            val w = sw.coerceAtMost(maxLong)
                            DuoProtocol.alignEven(w, 320, 1920) to DuoProtocol.alignEven((w / aspect).toInt(), 240, 1920)
                        } else {
                            val h = sh.coerceAtMost(maxLong)
                            DuoProtocol.alignEven((h * aspect).toInt(), 320, 1920) to DuoProtocol.alignEven(h, 240, 1920)
                        }
                        val alreadyStreaming = DuoCaptureService.instance?.isVideoStreaming() == true
                        if (alreadyStreaming) {
                            // Reuse live MediaProjection encoder for 2nd/3rd client without interrupting Client #1!
                            lastMirrorConfigPacket?.let { cfg -> sendVideoToPeer(client.peerId, cfg) }
                            DuoCaptureService.instance?.requestKeyframe()
                            client.sendText(
                                JSONObject().apply {
                                    put("type", "stream_status")
                                    put("active", true)
                                    put("direction", "win_to_android")
                                    put("displayMode", mode)
                                    put("displaySlot", sess.displayIndex)
                                    put("width", fitW)
                                    put("height", fitH)
                                    put("fps", 60)
                                    put("bitrateMbps", 8)
                                }.toString()
                            )
                        } else {
                            startStreamingToPeers(
                                PendingAndroidStreamReq(
                                    width = fitW,
                                    height = fitH,
                                    fps = 60,
                                    bitrateMbps = 8f,
                                    includeAudio = true
                                )
                            )
                        }
                        broadcastDisplayLayout()
                    }
                }
            }
        }
    }

    private fun startStreamingToPeers(req: PendingAndroidStreamReq) {
        // Wake sleeping/locked screen BEFORE MediaProjection captures so SurfaceFlinger never emits black frames!
        runCatching { onWakeRequested() }
        lastMirrorStreamReq = req
        lastMirrorConfigPacket = null
        lastMirrorKeyPacket = null
        onStartScreenShareRequested(
            req,
            { videoPkt -> broadcastVideoPacket(videoPkt) },
            { audioPkt -> broadcastAudioPacket(audioPkt) }
        )
        broadcastControl(
            JSONObject().apply {
                put("type", "stream_status")
                put("active", true)
                put("direction", "win_to_android")
                put("width", req.width)
                put("height", req.height)
                put("fps", req.fps)
                put("bitrateMbps", req.bitrateMbps)
            }
        )
    }

    private fun sendHelloToPeer(client: WsClient, displaySlot: Int = 2) {
        val (sw, sh) = resolutionProvider()
        val lanIp = DuoInstallerPush.getLocalIpv4()
        client.sendText(
            JSONObject().apply {
                put("type", "hello")
                put("peerId", peerIdProvider())
                put("deviceName", Build.MODEL ?: "Android")
                put("os", "android")
                put("localIp", lanIp)
                put("screenWidth", sw)
                put("screenHeight", sh)
                put("port", DuoProtocol.ANDROID_HUB_PORT)
                put("displaySlot", displaySlot)
                put("serverNow", System.currentTimeMillis())
                put("version", AppUpdater.CURRENT_VERSION)
                put("usbHostLocked", true)
                put("usbHostRole", "android_host")
                put("usbHostName", Build.MODEL ?: "Android")
            }.toString()
        )
    }

    private fun syncMusicListToPeer(client: WsClient) {
        val arr = JSONArray()
        for (t in tracksProvider()) {
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("artist", t.artist)
                put("album", t.album)
                put("ext", t.ext)
                put("size", t.size)
                put("durationMs", t.durationMs)
                put("source", "windows") // lets client play via HTTP streamPath seamlessly!
                put("streamPath", "/api/music/stream/${t.id}")
                put("formatBadge", t.formatBadge.ifBlank { t.ext.removePrefix(".").uppercase() })
            })
        }
        client.sendText(JSONObject().put("type", "music_library_sync").put("source", "windows").put("tracks", arr).toString())
    }

    private fun handleHttp(
        socket: Socket,
        input: BufferedInputStream,
        out: OutputStream,
        method: String,
        path: String,
        headers: Map<String, String>,
        fullTarget: String = path
    ) {
        try {
            if (method == "OPTIONS") {
                out.write("HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, POST, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\nConnection: close\r\n\r\n".toByteArray())
                out.flush()
                return
            }

            if (method == "POST" && path == "/api/wake") {
                onWakeRequested()
                DuoBackgroundService.triggerWakeScreenNotification(context)
                val body = JSONObject().put("ok", true).put("woke", true).toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "GET" && path == "/api/info") {
                val (sw, sh) = resolutionProvider()
                val body = JSONObject().apply {
                    put("deviceName", Build.MODEL ?: "Android")
                    put("peerId", peerIdProvider())
                    put("os", "android")
                    put("lanIp", DuoInstallerPush.getLocalIpv4())
                    put("port", DuoProtocol.ANDROID_HUB_PORT)
                    put("screenWidth", sw)
                    put("screenHeight", sh)
                    put("clientCount", controlClients.size)
                    put("version", AppUpdater.CURRENT_VERSION)
                }.toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "GET" && path == "/api/host/clients") {
                val arr = JSONArray()
                getConnectedClients().forEach { arr.put(it.toJson()) }
                val body = JSONObject().put("ok", true).put("clients", arr).toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "POST" && path == "/api/host/mode") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val mode = json?.optString("mode", "duplicate") ?: "duplicate"
                val peerId = json?.optString("peerId", "").orEmpty()
                val affected = if (peerId.isBlank() || peerId == "all") {
                    sendProjectModeToAll(mode)
                } else {
                    if (sendProjectModeToPeer(peerId, mode)) 1 else 0
                }
                writeJsonResponse(
                    out,
                    200,
                    JSONObject().put("ok", affected > 0).put("mode", mode).put("affected", affected).toString().toByteArray(Charsets.UTF_8)
                )
                return
            }

            if (method == "POST" && path == "/api/host/control") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val peerId = json?.optString("peerId", "").orEmpty().ifBlank { controlClients.firstOrNull()?.peerId.orEmpty() }
                val start = json?.optBoolean("start", true) ?: true
                val ok = if (start) requestRemoteClientStream(peerId) else stopRemoteClientStream(peerId)
                writeJsonResponse(
                    out,
                    200,
                    JSONObject().put("ok", ok).put("peerId", peerId).put("start", start).toString().toByteArray(Charsets.UTF_8)
                )
                return
            }

            if (method == "POST" && path == "/api/role/swap") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val reqIp = socket.inetAddress?.hostAddress.orEmpty().removePrefix("::ffff:")
                val suppliedIp = json?.optString("hostIp", "").orEmpty().removePrefix("::ffff:")
                val hostIp = suppliedIp.ifBlank { reqIp }
                val hostOs = json?.optString("hostOs", "android").orEmpty().ifBlank { "android" }
                val defaultPort = if (hostOs == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT
                val hostPort = json?.optInt("hostPort", defaultPort) ?: defaultPort
                val hostName = json?.optString("hostName", "Remote Host").orEmpty().ifBlank { "Remote Host" }
                if (hostIp.isBlank()) {
                    writeJsonResponse(out, 400, """{"ok":false,"error":"Missing hostIp"}""".toByteArray(Charsets.UTF_8))
                } else {
                    DuoLogger.info("network", "HTTP /api/role/swap accepted: $hostName ($hostOs @ $hostIp:$hostPort) is HOST -> this Android becoming Client")
                    onBecomeClientForHost(hostIp, hostPort, hostName, hostOs)
                    writeJsonResponse(
                        out,
                        200,
                        JSONObject()
                            .put("ok", true)
                            .put("hostIp", hostIp)
                            .put("hostPort", hostPort)
                            .put("clientName", Build.MODEL ?: "Android")
                            .put("clientOs", "android")
                            .toString()
                            .toByteArray(Charsets.UTF_8)
                    )
                }
                return
            }

            if (method == "POST" && path == "/api/host/kvm") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val peerId = json?.optString("peerId", "").orEmpty().ifBlank { controlClients.firstOrNull()?.peerId.orEmpty() }
                val ok = if (json != null && peerId.isNotBlank()) sendKvmInputToPeer(peerId, json) else false
                writeJsonResponse(
                    out,
                    200,
                    JSONObject().put("ok", ok).put("peerId", peerId).toString().toByteArray(Charsets.UTF_8)
                )
                return
            }

            if (method == "POST" && path == "/api/host/claim") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val targetIp = json?.optString("targetIp", "").orEmpty()
                val targetPort = json?.optInt("targetPort", DuoProtocol.HUB_PORT) ?: DuoProtocol.HUB_PORT
                if (targetIp.isBlank()) {
                    writeJsonResponse(out, 400, """{"ok":false,"error":"Missing targetIp"}""".toByteArray(Charsets.UTF_8))
                } else {
                    onClaimHostRequested(targetIp, targetPort)
                    writeJsonResponse(
                        out,
                        200,
                        JSONObject().put("ok", true).put("targetIp", targetIp).put("targetPort", targetPort).toString().toByteArray(Charsets.UTF_8)
                    )
                }
                return
            }

            if (method == "GET" && path.startsWith("/api/clipboard/file/")) {
                val token = URLDecoder.decode(path.removePrefix("/api/clipboard/file/"), "UTF-8")
                val entry = clipboardHostedFiles[token]
                if (entry == null || !entry.first.exists()) {
                    writeJsonResponse(out, 404, """{"ok":false,"error":"Clipboard file not found"}""".toByteArray(Charsets.UTF_8))
                    return
                }
                val (file, name, mime) = entry
                val len = file.length()
                val header = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: $mime\r\n" +
                    "Content-Length: $len\r\n" +
                    "Content-Disposition: attachment; filename=\"${name.replace("\"", "_")}\"\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.ISO_8859_1))
                file.inputStream().use { fis ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = fis.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.flush()
                return
            }

            if (method == "GET" && path == "/api/logs") {
                val body = JSONObject().apply {
                    put("device", Build.MODEL ?: "Android")
                    put("peerId", peerIdProvider())
                    put("os", "android")
                    put("version", AppUpdater.CURRENT_VERSION)
                    put("logs", DuoLogger.toJsonArray("all", "all", 0L, 300))
                }.toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "POST" && path == "/api/logs/clear") {
                DuoLogger.clear()
                writeJsonResponse(out, 200, """{"ok":true}""".toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/api/bonding/telemetry") {
                com.duo.remote.bonding.AndroidInterfaceMonitor.start(context)
                com.duo.remote.bonding.AndroidInterfaceMonitor.syncNow(context)
                val stub = com.duo.remote.bonding.AdaptiveBondingBridge.probeStub()
                val thermal = com.duo.remote.bonding.ThermalGuard(context).sample()
                val capStore = com.duo.remote.bonding.CellularDataCapStore(context)
                val body = JSONObject().apply {
                    put("ok", true)
                    put("model", Build.MODEL ?: "")
                    put("manufacturer", Build.MANUFACTURER ?: "")
                    put("sdkInt", Build.VERSION.SDK_INT)
                    put("flagEnabled", stub.enabled)
                    put("coreVersion", stub.coreVersion)
                    put("batteryOptimizationIgnored", com.duo.remote.bonding.BondingWorkerService.isIgnoringBatteryOptimizations(context))
                    put("thermalStatus", thermal.thermalStatus)
                    put("batteryTempC", thermal.batteryTempC.toDouble())
                    put("thermalCapPct", thermal.capPct)
                    put("thermalReason", thermal.reason)
                    put("cellularDataCapMb", capStore.capMb)
                    put("cellularUsedBytes", capStore.usedBytes)
                    put("localPaths", JSONArray(com.duo.remote.bonding.AdaptiveBondingBridge.listHostLocalPathsJson()))
                    put("lastSelfTest", capStore.lastSelfTestJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
                }.toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "GET" && path == "/api/bonding/selftest") {
                val dual = com.duo.remote.bonding.DualInterfaceManager(context)
                val res = dual.runDualInterfaceSelfTest(4000L)
                dual.releaseDualNetworks()
                com.duo.remote.bonding.CellularDataCapStore(context).lastSelfTestJson = res.toJson().toString()
                writeJsonResponse(out, 200, res.toJson().toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/api/displays/layout") {
                val arr = JSONArray()
                multiDisplayManager.buildDisplayLayout().forEach { arr.put(it.toJson()) }
                val body = JSONObject().put("ok", true).put("displays", arr).toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "POST" && path == "/api/displays/layout") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val arrIn = json?.optJSONArray("displays")
                val list = mutableListOf<JSONObject>()
                if (arrIn != null) {
                    for (i in 0 until arrIn.length()) arrIn.optJSONObject(i)?.let { list.add(it) }
                }
                multiDisplayManager.applyDisplayLayout(list)
                val nodes = broadcastDisplayLayout()
                val arrOut = JSONArray()
                nodes.forEach { arrOut.put(it.toJson()) }
                writeJsonResponse(out, 200, JSONObject().put("ok", true).put("displays", arrOut).toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "POST" && path == "/api/displays/alias") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val did = json?.optString("deviceId", "").orEmpty()
                val name = json?.optString("customName", "").orEmpty()
                if (did.isNotBlank()) multiDisplayManager.setCustomAlias(did, name)
                val nodes = broadcastDisplayLayout()
                val arrOut = JSONArray()
                nodes.forEach { arrOut.put(it.toJson()) }
                writeJsonResponse(out, 200, JSONObject().put("ok", true).put("displays", arrOut).toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "POST" && path == "/api/displays/identify") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val dur = json?.optLong("durationMs", 3000L) ?: 3000L
                val nodes = triggerIdentifyDisplays(dur)
                val arrOut = JSONArray()
                nodes.forEach { arrOut.put(it.toJson()) }
                writeJsonResponse(out, 200, JSONObject().put("ok", true).put("displays", arrOut).toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/api/music/list") {
                val arr = JSONArray()
                for (t in tracksProvider()) {
                    arr.put(JSONObject().apply {
                        put("id", t.id)
                        put("title", t.title)
                        put("artist", t.artist)
                        put("album", t.album)
                        put("ext", t.ext)
                        put("size", t.size)
                        put("durationMs", t.durationMs)
                        put("streamPath", "/api/music/stream/${t.id}")
                    })
                }
                val body = JSONObject().put("tracks", arr).toString().toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 200, body)
                return
            }

            if (method == "GET" && (path.startsWith("/api/music/stream/") || path.startsWith("/api/android-music/stream/"))) {
                val rawId = path.substringAfterLast('/')
                val id = URLDecoder.decode(rawId, "UTF-8")
                val uri = musicServer.getUriForTrack(id)
                if (uri == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                streamTrackUri(out, uri, headers["range"])
                return
            }

            if (method == "POST" && path == "/api/installer/offer") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val remoteIp = socket.inetAddress?.hostAddress.orEmpty()
                val offer = json?.let { DuoInstallerPush.parseOffer(it, remoteIp) }
                if (offer == null) {
                    writeJsonResponse(out, 400, """{"ok":false,"error":"Invalid offer"}""".toByteArray(Charsets.UTF_8))
                } else {
                    DuoLogger.info("system", "Received installer push offer ${offer.fileName} from ${offer.fromDeviceName}")
                    onIncomingInstallerOffer(offer)
                    val resp = JSONObject().put("ok", true).put("offerId", offer.offerId).put("status", "prompting_user")
                        .toString().toByteArray(Charsets.UTF_8)
                    writeJsonResponse(out, 200, resp)
                }
                return
            }

            if (method == "POST" && path == "/api/installer/decision") {
                val bodyStr = readBodyUtf8(input, headers["content-length"]?.toIntOrNull() ?: 0)
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                val devName = json?.optString("deviceName", socket.inetAddress?.hostAddress ?: "Device") ?: "Device"
                val accepted = json?.optBoolean("accepted", false) ?: false
                val status = json?.optString("status", if (accepted) "accepted" else "declined") ?: "declined"
                val err = json?.optString("error", "") ?: ""
                onInstallerDecisionReceived(devName, accepted, status, err)
                writeJsonResponse(out, 200, """{"ok":true}""".toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && (path.startsWith("/dl") || path == "/setup.apk" || path == "/setup.exe" || path.startsWith("/install"))) {
                val basePath = path.substringBefore('?')
                val query = path.substringAfter('?', "")
                val qOs = Regex("(?:^|&)os=(android|windows)").find(query)?.groupValues?.get(1)
                val ua = headers["user-agent"].orEmpty()
                val resolvedOs = when {
                    basePath == "/setup.apk" || qOs == "android" -> "android"
                    basePath == "/setup.exe" || qOs == "windows" -> "windows"
                    basePath == "/dl" && ua.contains("android", ignoreCase = true) -> "android"
                    basePath == "/dl" && ua.contains("windows nt", ignoreCase = true) -> "windows"
                    else -> null
                }
                if (resolvedOs == "android") {
                    serveOwnApk(socket, out)
                    return
                }
                if (resolvedOs == "windows") {
                    val winIp = cachedWindowsHostProvider()?.takeIf { it.isNotBlank() }
                    val target = if (winIp != null) "http://$winIp:${DuoProtocol.HUB_PORT}/api/installer/download/windows"
                    else "https://github.com/${AppUpdater.GITHUB_REPO}/releases/latest/download/DUO-Setup-${AppUpdater.CURRENT_VERSION}.exe"
                    out.write("HTTP/1.1 302 Found\r\nLocation: $target\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                // Landing HTML for QR / browser selection
                val myIp = DuoInstallerPush.getLocalIpv4().ifBlank { "127.0.0.1" }
                val apkLenMb = DuoInstallerPush.getOwnApkFile(context)?.let { String.format(java.util.Locale.US, "%.1f MB", it.length() / 1048576.0) } ?: "APK"
                val winIp = cachedWindowsHostProvider()?.takeIf { it.isNotBlank() }
                val winUrl = if (winIp != null) "http://$winIp:${DuoProtocol.HUB_PORT}/api/installer/download/windows" else "/setup.exe"
                val html = """<!doctype html><html lang="vi"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>DUO · Cài đặt thiết bị</title>
<style>body{margin:0;background:#F6F4F0;color:#0B0B0B;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;display:flex;min-height:100vh;align-items:center;justify-content:center;padding:20px;box-sizing:border-box}
.card{max-width:440px;width:100%;background:#fff;border:1px solid #E2DDD5;border-radius:24px;padding:24px;box-shadow:0 20px 50px rgba(0,0,0,.08)}
.kicker{font-size:11px;letter-spacing:.12em;text-transform:uppercase;color:#D95D24;font-weight:700;margin-bottom:8px}
.btn{display:block;width:100%;text-align:center;text-decoration:none;padding:13px 16px;border-radius:999px;font-weight:700;font-size:14px;margin-bottom:10px;box-sizing:border-box}
.btn-accent{background:#D95D24;color:#fff}.btn-dark{background:#0B0B0B;color:#fff}</style></head><body>
<div class="card"><div class="kicker">◀ DUO REMOTE · CÀI ĐẶT NHANH ▶</div>
<h2>${Build.MODEL ?: "Android"} gửi ứng dụng DUO</h2>
<p style="color:#5E5A52;font-size:13.5px">Chọn đúng hệ điều hành bên dưới để tải file cài đặt qua LAN HTTP (${myIp}):</p>
<a class="btn btn-accent" href="/api/installer/download/android">✓ Tải cho Android (DUO-v${AppUpdater.CURRENT_VERSION}.apk · $apkLenMb)</a>
<a class="btn btn-dark" href="$winUrl">✓ Tải cho Windows (DUO-Setup-${AppUpdater.CURRENT_VERSION}.exe)</a>
</div></body></html>""".toByteArray(Charsets.UTF_8)
                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\nConnection: close\r\n\r\n".toByteArray())
                out.write(html)
                out.flush()
                return
            }

            if (method == "GET" && path == "/api/installer/download/android") {
                serveOwnApk(socket, out)
                return
            }

            if (method == "GET" && path == "/api/apps") {
                val incRaw = parseQueryParam(fullTarget, "includeSystem")
                val includeSys = incRaw == "1" || incRaw.equals("true", ignoreCase = true)
                val list = AppPackageManager.listInstalledApps(context, includeSystem = includeSys)
                val arr = JSONArray()
                list.forEach { arr.put(it.toJson()) }
                val resp = JSONObject()
                    .put("ok", true)
                    .put("device", Build.MODEL ?: "Android")
                    .put("count", list.size)
                    .put("apps", arr)
                writeJsonResponse(out, 200, resp.toString().toByteArray(Charsets.UTF_8))
                return
            }

            if (method == "GET" && path == "/api/apps/icon") {
                val pkg = parseQueryParam(fullTarget, "pkg")
                val pngBytes = if (pkg.isNotBlank()) AppPackageManager.getAppIconPngBytes(context, pkg, 72) else null
                if (pngBytes == null || pngBytes.isEmpty()) {
                    out.write("HTTP/1.1 404 Not Found\r\nAccess-Control-Allow-Origin: *\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }
                val hdr = "HTTP/1.1 200 OK\r\n" +
                    "Content-Type: image/png\r\n" +
                    "Cache-Control: public, max-age=3600\r\n" +
                    "Access-Control-Allow-Origin: *\r\n" +
                    "Content-Length: ${pngBytes.size}\r\n" +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.ISO_8859_1))
                out.write(pngBytes)
                out.flush()
                return
            }

            if (method == "GET" && path == "/api/apps/extract") {
                val pkg = parseQueryParam(fullTarget, "pkg")
                val fmtRaw = parseQueryParam(fullTarget, "format")
                val fmt = AppPackageFormat.fromExt(fmtRaw) ?: AppPackageFormat.AUTO
                val app = if (pkg.isNotBlank()) AppPackageManager.findInstalledApp(context, pkg) else null
                if (app == null) {
                    writeJsonResponse(out, 404, JSONObject().put("ok", false).put("error", "App not found: $pkg").toString().toByteArray(Charsets.UTF_8))
                    return
                }
                val bundleResult = runCatching { AppPackageManager.extractInstalledApp(context, app, fmt) }
                val bundle = bundleResult.getOrNull()
                if (bundle == null || !bundle.file.exists()) {
                    val errMsg = bundleResult.exceptionOrNull()?.message ?: "Extract failed"
                    DuoLogger.warn("files", "HTTP /api/apps/extract failed for $pkg", errMsg)
                    writeJsonResponse(out, 500, JSONObject().put("ok", false).put("error", errMsg).toString().toByteArray(Charsets.UTF_8))
                    return
                }
                serveFileDownload(out, bundle.file, bundle.file.name, bundle.format.label)
                return
            }

            if (method == "GET" && (path == "/api/files/upload/status" || path.startsWith("/api/files/upload/status?"))) {
                handleUploadStatusQuery(out, path)
                return
            }

            if (method == "POST" && path == "/api/files/upload") {
                handleFileUpload(input, out, headers)
                return
            }

            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun serveFileDownload(out: OutputStream, file: File, fileName: String, appFormat: String? = null) {
        val safeName = fileName.replace("\"", "_")
        val fmtHeader = if (!appFormat.isNullOrBlank()) "X-App-Format: $appFormat\r\n" else ""
        val header = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/octet-stream\r\n" +
            "Content-Disposition: attachment; filename=\"$safeName\"\r\n" +
            "X-File-Name: ${java.net.URLEncoder.encode(fileName, "UTF-8")}\r\n" +
            fmtHeader +
            "Content-Length: ${file.length()}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        file.inputStream().use { ins ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
        out.flush()
    }

    private fun serveOwnApk(socket: Socket, out: OutputStream) {
        val apk = DuoInstallerPush.getOwnApkFile(context)
        if (apk == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return
        }
        val fileName = "DUO-v${AppUpdater.CURRENT_VERSION}.apk"
        val total = apk.length().coerceAtLeast(1L)
        val clientIp = socket.inetAddress?.hostAddress.orEmpty()
        val hdr = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: application/vnd.android.package-archive\r\n" +
            "Content-Length: $total\r\n" +
            "Content-Disposition: attachment; filename=\"$fileName\"\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Connection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.ISO_8859_1))
        val bos = BufferedOutputStream(out, 512 * 1024)
        var sent = 0L
        var lastEmit = 0L
        onInstallerServeProgress(true, 1, fileName, clientIp)
        try {
            apk.inputStream().use { ins ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    sent += n
                    val now = System.currentTimeMillis()
                    if (now - lastEmit >= 120L) {
                        lastEmit = now
                        val pct = ((sent * 100L) / total).toInt().coerceIn(1, 99)
                        onInstallerServeProgress(true, pct, fileName, clientIp)
                    }
                }
            }
            bos.flush()
            onInstallerServeProgress(false, 100, fileName, clientIp)
            DuoLogger.info("files", "Served own APK $fileName (100%) to $clientIp")
        } catch (t: Throwable) {
            onInstallerServeProgress(false, 0, fileName, clientIp)
            throw t
        }
    }

    private fun readBodyUtf8(input: BufferedInputStream, contentLength: Int): String {
        if (contentLength <= 0 || contentLength > 2 * 1024 * 1024) return ""
        val buf = ByteArray(contentLength)
        var off = 0
        while (off < contentLength) {
            val n = input.read(buf, off, contentLength - off)
            if (n <= 0) break
            off += n
        }
        return String(buf, 0, off, Charsets.UTF_8)
    }

    private fun writeJsonResponse(out: OutputStream, status: Int, body: ByteArray) {
        val statusText = if (status == 200) "OK" else "Error"
        val hdr = "HTTP/1.1 $status $statusText\r\n" +
            "Content-Type: application/json\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun streamTrackUri(out: OutputStream, uri: android.net.Uri, rangeHeader: String?) {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return
        pfd.use { fd ->
            val total = fd.statSize
            var start = 0L
            var end = total - 1
            var isPartial = false
            if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=").split("-")
                start = spec.getOrNull(0)?.toLongOrNull() ?: 0L
                end = spec.getOrNull(1)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
                isPartial = true
            }
            val contentLen = (end - start + 1).coerceAtLeast(0L)
            val hdr = buildString {
                append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: audio/mpeg\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: $contentLen\r\n")
                if (isPartial) append("Content-Range: bytes $start-$end/$total\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(hdr.toByteArray(Charsets.ISO_8859_1))
            context.contentResolver.openInputStream(uri)?.use { ins ->
                if (start > 0) ins.skip(start)
                val bos = BufferedOutputStream(out, 256 * 1024)
                val buf = ByteArray(256 * 1024)
                var rem = contentLen
                while (rem > 0) {
                    val n = ins.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                    if (n <= 0) break
                    bos.write(buf, 0, n)
                    rem -= n
                }
                bos.flush()
            }
        }
    }

    private fun handleUploadStatusQuery(out: OutputStream, fullPath: String) {
        val q = fullPath.substringAfter('?', "")
        val params = mutableMapOf<String, String>()
        q.split('&').forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault(pair.substring(0, idx))
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault(pair.substring(idx + 1))
                params[k] = v
            }
        }
        val id = params["id"].orEmpty()
        val reqSize = params["size"]?.toLongOrNull() ?: 0L
        val reqFp = params["fp"].orEmpty()
        var offset = 0L
        if (id.isNotBlank()) {
            val part = ResumableFileHelper.partFile(context, "duo_upload_parts", id)
            val meta = ResumableFileHelper.readMeta(ResumableFileHelper.metaFile(context, "duo_upload_parts", id))
            val metaSize = meta?.optLong("size", 0L) ?: 0L
            val metaFp = meta?.optString("fp", "").orEmpty()
            val fpOk = reqFp.isBlank() || metaFp.isBlank() || metaFp == reqFp
            val sizeOk = reqSize <= 0L || metaSize <= 0L || metaSize == reqSize
            if (part.exists() && fpOk && sizeOk && (reqSize <= 0L || part.length() <= reqSize)) {
                offset = part.length()
            }
        }
        val resp = JSONObject()
            .put("ok", true)
            .put("id", id)
            .put("offset", offset)
            .put("complete", false)
            .toString()
            .toByteArray(Charsets.UTF_8)
        writeJsonResponse(out, 200, resp)
    }

    private fun handleFileUpload(input: BufferedInputStream, out: OutputStream, headers: Map<String, String>) {
        val rawName = headers["x-file-name"] ?: "duo_${System.currentTimeMillis()}"
        val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
        val safeName = decodedName.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "duo_${System.currentTimeMillis()}" }
        val chunkContentLen = headers["content-length"]?.toLongOrNull() ?: 0L
        val totalFileSize = headers["x-file-size"]?.toLongOrNull()?.takeIf { it > 0L } ?: chunkContentLen
        val resumeOffset = (headers["x-file-offset"]?.toLongOrNull() ?: 0L).coerceAtLeast(0L)
        val fingerprint = headers["x-file-fingerprint"].orEmpty()
        val transferId = headers["x-transfer-id"] ?: UUID.randomUUID().toString().take(12)
        val startTs = System.currentTimeMillis()

        val partFile = ResumableFileHelper.partFile(context, "duo_upload_parts", transferId)
        val metaFile = ResumableFileHelper.metaFile(context, "duo_upload_parts", transferId)

        if (resumeOffset > 0L) {
            val meta = ResumableFileHelper.readMeta(metaFile)
            val metaSize = meta?.optLong("size", 0L) ?: 0L
            val metaFp = meta?.optString("fp", "").orEmpty()
            val validResume = partFile.exists() &&
                partFile.length() == resumeOffset &&
                (totalFileSize <= 0L || metaSize <= 0L || metaSize == totalFileSize) &&
                (fingerprint.isBlank() || metaFp.isBlank() || metaFp == fingerprint)
            if (!validResume) {
                val conflict = JSONObject()
                    .put("ok", false)
                    .put("error", "Resume offset mismatch")
                    .put("resumeOffset", 0)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                writeJsonResponse(out, 409, conflict)
                return
            }
        } else {
            runCatching { partFile.delete() }
        }

        ResumableFileHelper.writeMeta(
            metaFile,
            JSONObject()
                .put("id", transferId)
                .put("name", safeName)
                .put("size", totalFileSize)
                .put("fp", fingerprint)
        )

        var received = resumeOffset
        var streamInterrupted = false
        var lastEmitMs = 0L

        try {
            BufferedOutputStream(FileOutputStream(partFile, resumeOffset > 0L), 512 * 1024).use { fos ->
                val buf = ByteArray(512 * 1024)
                if (chunkContentLen > 0L) {
                    var rem = chunkContentLen
                    while (rem > 0L) {
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                        if (n <= 0) {
                            streamInterrupted = true
                            break
                        }
                        fos.write(buf, 0, n)
                        received += n
                        rem -= n
                        val now = System.currentTimeMillis()
                        if (now - lastEmitMs >= 160L) {
                            lastEmitMs = now
                            val elapsed = ((now - startTs).coerceAtLeast(20L)) / 1000.0
                            val spd = ((received - resumeOffset).coerceAtLeast(0L) / elapsed).toLong()
                            onIncomingFileReceived(
                                TransferRecord(
                                    id = transferId,
                                    name = safeName,
                                    size = totalFileSize.coerceAtLeast(received),
                                    transferred = received,
                                    direction = "incoming",
                                    status = "transferring",
                                    speedBps = spd
                                )
                            )
                        }
                    }
                } else {
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        received += n
                    }
                }
                fos.flush()
            }
        } catch (t: Throwable) {
            streamInterrupted = true
            DuoLogger.warn("files", "Upload stream interrupted for $safeName at $received/$totalFileSize B: ${t.message}")
        }

        val isComplete = !streamInterrupted && (totalFileSize <= 0L || received >= totalFileSize)
        if (!isComplete) {
            // Keep .duo.part & .meta intact on disk so sender resumes smoothly from `received`!
            onIncomingFileReceived(
                TransferRecord(
                    id = transferId,
                    name = safeName,
                    size = totalFileSize.coerceAtLeast(received),
                    transferred = received,
                    direction = "incoming",
                    status = "paused",
                    speedBps = 0L,
                    error = "Mất mạng — chờ tiếp tục"
                )
            )
            return
        }

        // Only move into final Downloads/DUO once 100% byte-complete (zero corrupt partial files!)
        val (fileOut, destRef) = if (openDownloadStreamProvider != null) {
            openDownloadStreamProvider.invoke(safeName)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DUO")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create Downloads/DUO entry")
            val os = context.contentResolver.openOutputStream(uri) ?: throw IllegalStateException("Cannot open output stream")
            os to uri.toString()
        } else {
            val pubDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DUO")
            val dir = if (pubDir.exists() || pubDir.mkdirs()) pubDir
            else File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "DUO").apply { mkdirs() }
            val outFile = File(dir, safeName)
            FileOutputStream(outFile) to outFile.absolutePath
        }

        BufferedOutputStream(fileOut, 512 * 1024).use { destOut ->
            ResumableFileHelper.copyFileToStream(partFile, destOut)
        }
        ResumableFileHelper.cleanupPart(context, "duo_upload_parts", transferId)

        val elapsed = ((System.currentTimeMillis() - startTs).coerceAtLeast(10L)) / 1000.0
        val speedBps = ((received - resumeOffset).coerceAtLeast(received) / elapsed).toLong()
        DuoLogger.info(
            "files",
            "Received $safeName (${String.format(java.util.Locale.US, "%.2f", received / 1048576.0)} MB @ ${String.format(java.util.Locale.US, "%.1f", speedBps / 1048576.0)} MB/s)"
        )
        onIncomingFileReceived(
            TransferRecord(
                id = transferId,
                name = safeName,
                size = totalFileSize.coerceAtLeast(received),
                transferred = received,
                direction = "incoming",
                status = "done",
                speedBps = speedBps,
                localUri = destRef
            )
        )
        val resp = JSONObject().put("ok", true).put("id", transferId).put("savedAs", safeName).put("bytes", received)
            .toString().toByteArray(Charsets.UTF_8)
        writeJsonResponse(out, 200, resp)
    }
}
