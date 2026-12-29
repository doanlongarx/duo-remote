package com.duo.remote.network

import android.content.Context
import com.duo.remote.core.DuoLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class SyncedAccountDevice(
    val deviceKey: String,
    val deviceId: String,
    val hardwareSerial: String = "",
    val deviceName: String,
    val os: String, // "windows" | "android"
    val lanIp: String,
    val port: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val tunnelUrl: String = "",
    val irohAddr: String = "",
    val internetToken: String = "",
    val internetPassword: String = "",
    val rdpEnabled: Boolean = false,
    val rdpPort: Int = 3389,
    val rdpUser: String = "",
    val directHosts: List<DirectRdpHost> = emptyList(),
    val updatedAt: Long = 0L,
    val online: Boolean = false,
    val isSelf: Boolean = false
)

data class SyncedRdpCred(
    val credKey: String,
    val deviceName: String = "",
    val username: String,
    val password: String = "",
    val updatedAt: Long = 0L
)

data class SyncedAccountSettings(
    val themeMode: String? = null, // "light" | "dark"
    val uiMode: String? = null, // "minimal" | "advanced"
    val language: String? = null,
    val showBatteryOverlay: Boolean? = null,
    val spatialCardOpacity: Int? = null,
    val kvmPointerSpeed: Float? = null,
    val kvmScrollSpeed: Float? = null,
    val savedInternetPeers: List<SavedInternetPeer>? = null,
    val savedRdpCreds: List<SyncedRdpCred>? = null,
    val updatedAt: Long = 0L,
    val updatedBy: String = ""
)

data class AndroidAccountSyncSnapshot(
    val signedIn: Boolean = false,
    val accountType: String = "email", // "email" | "phone"
    val identifier: String = "",
    val canonicalId: String = "",
    val brokersConnected: Int = 0,
    val syncing: Boolean = false,
    val lastSyncedAt: Long = 0L,
    val statusMessage: String = "Chưa đăng nhập · Đang dùng chế độ mạng nội bộ (LAN / Hotspot / USB)",
    val lastError: String? = null,
    val devices: List<SyncedAccountDevice> = emptyList(),
    val settings: SyncedAccountSettings? = null
)

data class LocalAccountPresence(
    val deviceKey: String,
    val deviceId: String,
    val hardwareSerial: String = "",
    val deviceName: String,
    val lanIp: String,
    val port: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val irohAddr: String = "",
    val internetToken: String = ""
)

/**
 * Zero-VPS End-to-End Encrypted Account Sync Crypto & Normalization Helpers.
 * 100% wire-compatible with Windows `windows-app/electron/accountSync.ts`.
 */
object AccountSyncCrypto {
    private val random = SecureRandom()
    private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
    private val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val B64_DECODE = IntArray(256) { -1 }.apply {
        for (i in B64_ALPHABET.indices) this[B64_ALPHABET[i].code] = i
    }

    sealed class NormalizeResult {
        data class Ok(val canonical: String, val display: String) : NormalizeResult()
        data class Error(val message: String) : NormalizeResult()
    }

    fun normalizeAccountIdentifier(type: String, raw: String): NormalizeResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return NormalizeResult.Error(
                if (type == "email") "Vui lòng nhập địa chỉ Gmail / Email."
                else "Vui lòng nhập số điện thoại."
            )
        }
        if (type == "email") {
            val lower = trimmed.lowercase()
            if (!EMAIL_REGEX.matches(lower)) {
                return NormalizeResult.Error("Địa chỉ Gmail / Email không hợp lệ.")
            }
            return NormalizeResult.Ok(canonical = "email:$lower", display = lower)
        }
        // Normalize Vietnamese & international phone numbers identically to Windows:
        // "0901 234 567" == "+84 901 234 567" == "84901234567" -> "phone:84901234567"
        var digits = trimmed.replace(Regex("[^0-9]"), "")
        if (digits.startsWith("00")) digits = digits.substring(2)
        if (digits.startsWith("0") && digits.length in 9..11) {
            digits = "84" + digits.substring(1)
        }
        if (digits.length !in 8..15) {
            return NormalizeResult.Error("Số điện thoại không hợp lệ (8–15 chữ số).")
        }
        return NormalizeResult.Ok(canonical = "phone:$digits", display = trimmed)
    }

    fun computeAccountTopicHash(canonicalId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("duo-acct-topic-v1:$canonicalId".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun deriveAccountKey(canonicalId: String, syncPassword: String): ByteArray {
        return MessageDigest.getInstance("SHA-256")
            .digest("duo-acct-key-v1:$canonicalId:${syncPassword.trim()}".toByteArray(Charsets.UTF_8))
    }

    fun encodeBase64(data: ByteArray): String {
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_ALPHABET[(triple shr 18) and 0x3F])
            sb.append(B64_ALPHABET[(triple shr 12) and 0x3F])
            sb.append(if (i + 1 < data.size) B64_ALPHABET[(triple shr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < data.size) B64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun decodeBase64(str: String): ByteArray {
        val clean = str.trim()
        val out = ByteArrayOutputStream((clean.length * 3) / 4)
        var buf = 0
        var bits = 0
        for (ch in clean) {
            if (ch == '=') break
            val c = ch.code
            if (c >= 256) continue
            val v = B64_DECODE[c]
            if (v < 0) continue
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private val JSON_STR_FIELD = Regex("\"([a-zA-Z0-9_]+)\"\\s*:\\s*\"([^\"]*)\"")
    private val JSON_VER_FIELD = Regex("\"v\"\\s*:\\s*(\\d+)")

    fun encryptEnvelopeRaw(canonicalId: String, syncPassword: String, plainJson: String): String {
        val key = deriveAccountKey(canonicalId, syncPassword)
        val iv = ByteArray(12)
        random.nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val combined = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val tagLen = 16
        val ctLen = (combined.size - tagLen).coerceAtLeast(0)
        val ct = combined.copyOfRange(0, ctLen)
        val tag = combined.copyOfRange(ctLen, combined.size)
        return "{\"v\":1,\"iv\":\"${encodeBase64(iv)}\",\"ct\":\"${encodeBase64(ct)}\",\"tag\":\"${encodeBase64(tag)}\",\"ts\":${System.currentTimeMillis()}}"
    }

    fun decryptEnvelopeRaw(canonicalId: String, syncPassword: String, text: String): Pair<String?, String> {
        val trimmed = text.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return null to "invalid"
        }
        val ver = JSON_VER_FIELD.find(trimmed)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val fields = HashMap<String, String>()
        JSON_STR_FIELD.findAll(trimmed).forEach { m ->
            fields[m.groupValues[1]] = m.groupValues[2]
        }
        val ivB64 = fields["iv"].orEmpty()
        val ctB64 = fields["ct"].orEmpty()
        val tagB64 = fields["tag"].orEmpty()
        if (ver != 1 || ivB64.isEmpty() || ctB64.isEmpty() || tagB64.isEmpty()) {
            return null to "invalid"
        }
        return try {
            val key = deriveAccountKey(canonicalId, syncPassword)
            val iv = decodeBase64(ivB64)
            val ct = decodeBase64(ctB64)
            val tag = decodeBase64(tagB64)
            val combined = ByteArray(ct.size + tag.size)
            System.arraycopy(ct, 0, combined, 0, ct.size)
            System.arraycopy(tag, 0, combined, ct.size, tag.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(combined)
            String(plain, Charsets.UTF_8) to "ok"
        } catch (_: Throwable) {
            null to "wrong_password"
        }
    }

    fun encryptEnvelope(canonicalId: String, syncPassword: String, payload: JSONObject): String =
        encryptEnvelopeRaw(canonicalId, syncPassword, payload.toString())

    fun decryptEnvelope(canonicalId: String, syncPassword: String, text: String): Pair<JSONObject?, String> {
        val (plain, reason) = decryptEnvelopeRaw(canonicalId, syncPassword, text)
        if (plain == null) return null to reason
        return try {
            JSONObject(plain) to "ok"
        } catch (_: Throwable) {
            null to "invalid"
        }
    }
}

/**
 * Optional Gmail / Phone Account Sync Manager for Android DUO.
 * - When NOT signed in: stays completely idle so LAN, Hotspot & USB Type-C work with zero friction.
 * - When signed in: connects over redundant MQTT-over-WSS brokers with AES-256-GCM E2EE to sync:
 *   1. All signed-in Windows & Android devices (for 1-tap RDP, DUO 4G, and LAN connect).
 *   2. App settings (theme, language, battery overlay, spatial card opacity, KVM mouse, saved peers).
 */
class AndroidAccountSyncManager(
    context: Context,
    baseOkHttp: OkHttpClient,
    private val presenceProvider: () -> LocalAccountPresence
) {
    private val prefs = context.getSharedPreferences("duo_account_sync_v1", Context.MODE_PRIVATE)
    private val wsClient = baseOkHttp.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var onRemoteWakeReceived: (() -> Unit)? = null
    private val mqttBrokers = listOf(
        "wss://broker.emqx.io:8084/mqtt",
        "wss://broker.hivemq.com:8884/mqtt"
    )
    private val deviceOnlineWindowMs = 10 * 60_000L

    private data class SavedProfile(
        val type: String,
        val identifier: String,
        val canonicalId: String,
        val syncPassword: String,
        val signedInAt: Long
    )

    private class BrokerConn(val url: String) {
        @Volatile var ws: WebSocket? = null
        @Volatile var ready: Boolean = false
        var recvBuf = ByteArray(0)
        var reconnectJob: Job? = null
        var pingJob: Job? = null
    }

    private val brokers = ConcurrentHashMap<String, BrokerConn>()
    private val remoteDevices = ConcurrentHashMap<String, SyncedAccountDevice>()

    @Volatile private var profile: SavedProfile? = null
    @Volatile private var syncedSettings: SyncedAccountSettings? = null
    @Volatile private var lastSyncedAt: Long = 0L
    @Volatile private var lastError: String? = null
    @Volatile private var started: Boolean = false
    private var heartbeatJob: Job? = null
    private var packetIdCounter = 10

    var onRemoteSettingsReceived: ((SyncedAccountSettings) -> Unit)? = null

    private val _snapshot = MutableStateFlow(AndroidAccountSyncSnapshot())
    val snapshot: StateFlow<AndroidAccountSyncSnapshot> = _snapshot.asStateFlow()

    init {
        loadFromPrefs()
        emitSnapshot()
    }

    fun start() {
        started = true
        if (profile != null) {
            connectAllBrokers()
            startHeartbeat()
        }
        emitSnapshot()
    }

    fun stop() {
        started = false
        disconnectAllBrokers()
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    fun signIn(type: String, rawIdentifier: String, rawPassword: String): Pair<Boolean, String?> {
        val norm = AccountSyncCrypto.normalizeAccountIdentifier(type, rawIdentifier)
        if (norm is AccountSyncCrypto.NormalizeResult.Error) {
            lastError = norm.message
            emitSnapshot()
            return false to norm.message
        }
        val okNorm = norm as AccountSyncCrypto.NormalizeResult.Ok
        val pw = rawPassword.trim()
        if (pw.length < 4) {
            val err = "Mật khẩu đồng bộ phải có ít nhất 4 ký tự (dùng cùng mật khẩu trên mọi thiết bị)."
            lastError = err
            emitSnapshot()
            return false to err
        }

        disconnectAllBrokers()
        remoteDevices.clear()
        lastError = null
        profile = SavedProfile(
            type = type,
            identifier = okNorm.display,
            canonicalId = okNorm.canonical,
            syncPassword = pw,
            signedInAt = System.currentTimeMillis()
        )
        saveToPrefs()
        if (started) {
            connectAllBrokers()
            startHeartbeat()
        }
        emitSnapshot()
        DuoLogger.info("account-sync", "Signed in (${okNorm.canonical})")
        return true to null
    }

    fun signOut() {
        val p = profile
        val self = presenceProvider()
        if (p != null) {
            val hash = AccountSyncCrypto.computeAccountTopicHash(p.canonicalId)
            val topic = "duo/acct/v1/$hash/dev/${self.deviceKey}"
            // Clear retained presence on brokers
            publishToBrokers(topic, ByteArray(0), retain = true)
        }
        disconnectAllBrokers()
        heartbeatJob?.cancel()
        heartbeatJob = null
        profile = null
        remoteDevices.clear()
        lastError = null
        lastSyncedAt = 0L
        saveToPrefs()
        emitSnapshot()
        DuoLogger.info("account-sync", "Signed out -> local LAN/Hotspot/USB mode")
    }

    fun pushLocalSettings(partial: SyncedAccountSettings) {
        val p = profile ?: return
        val self = presenceProvider()
        val now = System.currentTimeMillis()
        val prev = syncedSettings
        val merged = SyncedAccountSettings(
            themeMode = partial.themeMode ?: prev?.themeMode,
            uiMode = partial.uiMode ?: prev?.uiMode,
            language = partial.language ?: prev?.language,
            showBatteryOverlay = partial.showBatteryOverlay ?: prev?.showBatteryOverlay,
            spatialCardOpacity = partial.spatialCardOpacity ?: prev?.spatialCardOpacity,
            kvmPointerSpeed = partial.kvmPointerSpeed ?: prev?.kvmPointerSpeed,
            kvmScrollSpeed = partial.kvmScrollSpeed ?: prev?.kvmScrollSpeed,
            savedInternetPeers = partial.savedInternetPeers ?: prev?.savedInternetPeers,
            savedRdpCreds = partial.savedRdpCreds ?: prev?.savedRdpCreds,
            updatedAt = now,
            updatedBy = self.deviceKey
        )
        syncedSettings = merged
        saveToPrefs()
        publishSettings(p, merged)
        lastSyncedAt = now
        emitSnapshot()
    }

    fun publishPresenceNow() {
        val p = profile ?: return
        publishSelfPresence(p)
        emitSnapshot()
    }

    fun triggerSyncNow() {
        val p = profile ?: return
        if (countConnectedBrokers() == 0) {
            connectAllBrokers()
        }
        publishSelfPresence(p)
        syncedSettings?.let { publishSettings(p, it) }
        val hash = AccountSyncCrypto.computeAccountTopicHash(p.canonicalId)
        val pingJson = JSONObject()
            .put("from", presenceProvider().deviceKey)
            .put("ts", System.currentTimeMillis())
            .toString()
        publishToBrokers("duo/acct/v1/$hash/ping", pingJson.toByteArray(Charsets.UTF_8), retain = false)
        lastSyncedAt = System.currentTimeMillis()
        emitSnapshot()
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(45_000L)
                val p = profile ?: break
                publishSelfPresence(p)
                emitSnapshot()
            }
        }
    }

    private fun connectAllBrokers() {
        val p = profile ?: return
        for (url in mqttBrokers) {
            val conn = brokers.getOrPut(url) { BrokerConn(url) }
            connectBroker(conn, p)
        }
    }

    private fun disconnectAllBrokers() {
        for (conn in brokers.values) {
            conn.reconnectJob?.cancel()
            conn.reconnectJob = null
            conn.pingJob?.cancel()
            conn.pingJob = null
            conn.ready = false
            runCatching { conn.ws?.close(1000, "signout") }
            conn.ws = null
        }
        brokers.clear()
    }

    private fun connectBroker(conn: BrokerConn, activeProfile: SavedProfile) {
        if (!started || profile?.canonicalId != activeProfile.canonicalId) return
        conn.reconnectJob?.cancel()
        conn.pingJob?.cancel()
        runCatching { conn.ws?.cancel() }
        conn.ready = false
        conn.recvBuf = ByteArray(0)

        val hash = AccountSyncCrypto.computeAccountTopicHash(activeProfile.canonicalId)
        val devWildcard = "duo/acct/v1/$hash/dev/+"
        val settingsTopic = "duo/acct/v1/$hash/settings"
        val pingTopic = "duo/acct/v1/$hash/ping"
        val clientId = "duo-and-acct-${(System.currentTimeMillis() and 0xFFFFFF).toString(16)}-${(1000..9999).random()}"

        val req = Request.Builder()
            .url(conn.url)
            .header("Sec-WebSocket-Protocol", "mqtt")
            .build()

        conn.ws = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (profile?.canonicalId != activeProfile.canonicalId) {
                    webSocket.close(1000, "stale")
                    return
                }
                webSocket.send(buildMqttConnect(clientId, 45).toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (profile?.canonicalId != activeProfile.canonicalId) return
                val incoming = bytes.toByteArray()
                val merged = ByteArray(conn.recvBuf.size + incoming.size)
                System.arraycopy(conn.recvBuf, 0, merged, 0, conn.recvBuf.size)
                System.arraycopy(incoming, 0, merged, conn.recvBuf.size, incoming.size)
                val (packets, rest) = parseMqttPackets(merged)
                conn.recvBuf = rest

                for (pkt in packets) {
                    if (pkt.type == 2) { // CONNACK
                        conn.ready = true
                        val pktId = (++packetIdCounter) and 0x7FFF
                        val wakeTopic = "duo/acct/v1/$hash/wake/${presenceProvider().deviceKey}"
                        webSocket.send(
                            buildMqttSubscribe(pktId, listOf(devWildcard, settingsTopic, pingTopic, wakeTopic)).toByteString()
                        )
                        conn.pingJob?.cancel()
                        conn.pingJob = scope.launch {
                            while (isActive && conn.ready) {
                                delay(30_000L)
                                runCatching { conn.ws?.send(byteArrayOf(0xC0.toByte(), 0x00).toByteString()) }
                            }
                        }
                        publishSelfPresence(activeProfile)
                        syncedSettings?.let { publishSettings(activeProfile, it) }
                        val pingJson = JSONObject()
                            .put("from", presenceProvider().deviceKey)
                            .put("ts", System.currentTimeMillis())
                            .toString()
                        webSocket.send(
                            buildMqttPublish(pingTopic, pingJson.toByteArray(Charsets.UTF_8), false).toByteString()
                        )
                        emitSnapshot()
                    } else if (pkt.type == 3 && pkt.topic != null && pkt.payload != null) {
                        handleIncomingTopic(activeProfile, hash, pkt.topic, pkt.payload)
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                conn.ready = false
                conn.pingJob?.cancel()
                emitSnapshot()
                scheduleReconnect(conn, activeProfile)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                conn.ready = false
                conn.pingJob?.cancel()
                emitSnapshot()
                scheduleReconnect(conn, activeProfile)
            }
        })
    }

    private fun scheduleReconnect(conn: BrokerConn, activeProfile: SavedProfile) {
        if (!started || profile?.canonicalId != activeProfile.canonicalId) return
        conn.reconnectJob?.cancel()
        conn.reconnectJob = scope.launch {
            delay(6_000L)
            if (started && profile?.canonicalId == activeProfile.canonicalId) {
                connectBroker(conn, activeProfile)
            }
        }
    }

    private fun handleIncomingTopic(
        activeProfile: SavedProfile,
        hash: String,
        topic: String,
        payload: ByteArray
    ) {
        val devPrefix = "duo/acct/v1/$hash/dev/"
        val settingsTopic = "duo/acct/v1/$hash/settings"
        val pingTopic = "duo/acct/v1/$hash/ping"
        val selfKey = presenceProvider().deviceKey
        val wakeTopic = "duo/acct/v1/$hash/wake/$selfKey"

        if (topic == wakeTopic && payload.isNotEmpty()) {
            val (wakeObj, _) = AccountSyncCrypto.decryptEnvelope(
                activeProfile.canonicalId,
                activeProfile.syncPassword,
                String(payload, Charsets.UTF_8)
            )
            if (wakeObj != null && wakeObj.optString("from") != selfKey) {
                DuoLogger.info("network", "AccountSync remote wake received from ${wakeObj.optString("from")}")
                onRemoteWakeReceived?.invoke()
                publishSelfPresence(activeProfile)
            }
            return
        }

        if (topic == pingTopic) {
            val from = runCatching { JSONObject(String(payload, Charsets.UTF_8)).optString("from", "") }.getOrDefault("")
            if (from.isNotEmpty() && from != selfKey) {
                publishSelfPresence(activeProfile)
            }
            return
        }

        if (topic.startsWith(devPrefix)) {
            val devKey = topic.removePrefix(devPrefix)
            if (payload.isEmpty()) {
                remoteDevices.remove(devKey)
                emitSnapshot()
                return
            }
            val text = String(payload, Charsets.UTF_8)
            val (obj, reason) = AccountSyncCrypto.decryptEnvelope(
                activeProfile.canonicalId,
                activeProfile.syncPassword,
                text
            )
            if (obj == null) {
                if (reason == "wrong_password") {
                    lastError = "Sai mật khẩu đồng bộ — hãy nhập cùng mật khẩu đồng bộ với các thiết bị khác."
                    emitSnapshot()
                }
                return
            }
            lastError = null
            val directList = mutableListOf<DirectRdpHost>()
            val dArr = obj.optJSONArray("directHosts")
            if (dArr != null) {
                for (i in 0 until dArr.length()) {
                    val d = dArr.optJSONObject(i) ?: continue
                    val h = d.optString("host", "").trim()
                    val prt = d.optInt("port", 3389)
                    if (h.isNotEmpty()) {
                        directList.add(
                            DirectRdpHost(
                                host = h,
                                port = prt,
                                kind = d.optString("kind", "lan")
                            )
                        )
                    }
                }
            }
            val updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
            val dev = SyncedAccountDevice(
                deviceKey = obj.optString("deviceKey", devKey).ifBlank { devKey },
                deviceId = obj.optString("deviceId", ""),
                hardwareSerial = obj.optString("hardwareSerial", ""),
                deviceName = obj.optString("deviceName", devKey),
                os = obj.optString("os", "windows"),
                lanIp = obj.optString("lanIp", ""),
                port = obj.optInt("port", 19840),
                screenWidth = obj.optInt("screenWidth", 1920),
                screenHeight = obj.optInt("screenHeight", 1080),
                tunnelUrl = obj.optString("tunnelUrl", ""),
                irohAddr = obj.optString("irohAddr", ""),
                internetToken = obj.optString("internetToken", ""),
                internetPassword = obj.optString("internetPassword", ""),
                rdpEnabled = obj.optBoolean("rdpEnabled", false),
                rdpPort = obj.optInt("rdpPort", 3389),
                rdpUser = obj.optString("rdpUser", ""),
                directHosts = directList,
                updatedAt = updatedAt,
                online = (System.currentTimeMillis() - updatedAt) < deviceOnlineWindowMs,
                isSelf = (devKey == selfKey)
            )
            remoteDevices[dev.deviceKey] = dev
            lastSyncedAt = System.currentTimeMillis()
            emitSnapshot()
            return
        }

        if (topic == settingsTopic && payload.isNotEmpty()) {
            val text = String(payload, Charsets.UTF_8)
            val (obj, reason) = AccountSyncCrypto.decryptEnvelope(
                activeProfile.canonicalId,
                activeProfile.syncPassword,
                text
            )
            if (obj == null) {
                if (reason == "wrong_password") {
                    lastError = "Sai mật khẩu đồng bộ — không thể giải mã cài đặt từ thiết bị khác."
                    emitSnapshot()
                }
                return
            }
            lastError = null
            val incoming = parseSyncedSettings(obj)
            val curTs = syncedSettings?.updatedAt ?: 0L
            if (incoming.updatedAt > curTs) {
                syncedSettings = incoming
                saveToPrefs()
                lastSyncedAt = System.currentTimeMillis()
                if (incoming.updatedBy != selfKey) {
                    onRemoteSettingsReceived?.invoke(incoming)
                }
                emitSnapshot()
            }
        }
    }

    fun sendWakeCommand(targetDeviceKey: String) {
        val p = profile ?: return
        val target = targetDeviceKey.trim()
        if (target.isBlank()) return
        val selfKey = presenceProvider().deviceKey
        val hash = AccountSyncCrypto.computeAccountTopicHash(p.canonicalId)
        val payload = JSONObject()
            .put("type", "wake")
            .put("from", selfKey)
            .put("ts", System.currentTimeMillis())
        val env = AccountSyncCrypto.encryptEnvelope(p.canonicalId, p.syncPassword, payload)
        publishToBrokers("duo/acct/v1/$hash/wake/$target", env.toByteArray(Charsets.UTF_8), retain = false)
    }

    private fun publishSelfPresence(activeProfile: SavedProfile) {
        val self = presenceProvider()
        val now = System.currentTimeMillis()
        val obj = JSONObject()
            .put("deviceKey", self.deviceKey)
            .put("deviceId", self.deviceId)
            .apply { if (self.hardwareSerial.isNotBlank()) put("hardwareSerial", self.hardwareSerial) }
            .put("deviceName", self.deviceName)
            .put("os", "android")
            .put("lanIp", self.lanIp)
            .put("port", self.port)
            .put("screenWidth", self.screenWidth)
            .put("screenHeight", self.screenHeight)
            .apply {
                if (self.irohAddr.isNotBlank()) put("irohAddr", self.irohAddr)
                if (self.internetToken.isNotBlank()) put("internetToken", self.internetToken)
            }
            .put("rdpEnabled", false)
            .put("updatedAt", now)
        val env = AccountSyncCrypto.encryptEnvelope(activeProfile.canonicalId, activeProfile.syncPassword, obj)
        val hash = AccountSyncCrypto.computeAccountTopicHash(activeProfile.canonicalId)
        publishToBrokers("duo/acct/v1/$hash/dev/${self.deviceKey}", env.toByteArray(Charsets.UTF_8), retain = true)

        remoteDevices[self.deviceKey] = SyncedAccountDevice(
            deviceKey = self.deviceKey,
            deviceId = self.deviceId,
            hardwareSerial = self.hardwareSerial,
            deviceName = self.deviceName,
            os = "android",
            lanIp = self.lanIp,
            port = self.port,
            screenWidth = self.screenWidth,
            screenHeight = self.screenHeight,
            irohAddr = self.irohAddr,
            internetToken = self.internetToken,
            updatedAt = now,
            online = true,
            isSelf = true
        )
    }

    private fun publishSettings(activeProfile: SavedProfile, settings: SyncedAccountSettings) {
        val obj = serializeSyncedSettings(settings)
        val env = AccountSyncCrypto.encryptEnvelope(activeProfile.canonicalId, activeProfile.syncPassword, obj)
        val hash = AccountSyncCrypto.computeAccountTopicHash(activeProfile.canonicalId)
        publishToBrokers("duo/acct/v1/$hash/settings", env.toByteArray(Charsets.UTF_8), retain = true)
    }

    private fun publishToBrokers(topic: String, payload: ByteArray, retain: Boolean) {
        val pkt = buildMqttPublish(topic, payload, retain).toByteString()
        for (conn in brokers.values) {
            if (conn.ready) {
                runCatching { conn.ws?.send(pkt) }
            }
        }
    }

    private fun countConnectedBrokers(): Int = brokers.values.count { it.ready }

    private fun emitSnapshot() {
        val p = profile
        if (p == null) {
            _snapshot.value = AndroidAccountSyncSnapshot(
                signedIn = false,
                statusMessage = "Chưa đăng nhập · Đang dùng chế độ mạng nội bộ (LAN / Hotspot / USB)",
                lastError = lastError,
                devices = emptyList(),
                settings = syncedSettings
            )
            return
        }
        val selfKey = presenceProvider().deviceKey
        val now = System.currentTimeMillis()
        val connected = countConnectedBrokers()
        val devices = remoteDevices.values
            .map { d ->
                d.copy(
                    isSelf = (d.deviceKey == selfKey),
                    online = (d.deviceKey == selfKey) || (now - d.updatedAt) < deviceOnlineWindowMs
                )
            }
            .sortedWith(
                compareByDescending<SyncedAccountDevice> { !it.isSelf }
                    .thenByDescending { it.online }
                    .thenByDescending { it.updatedAt }
            )
        val otherCount = devices.count { !it.isSelf }
        val statusMsg = when {
            lastError != null -> lastError!!
            connected > 0 ->
                if (otherCount > 0) "Đã đồng bộ ($otherCount thiết bị khác trong tài khoản)"
                else "Đã kết nối đồng bộ · Đăng nhập cùng tài khoản trên PC/Android khác để tự thấy nhau"
            else -> "Đang kết nối đồng bộ tài khoản..."
        }
        _snapshot.value = AndroidAccountSyncSnapshot(
            signedIn = true,
            accountType = p.type,
            identifier = p.identifier,
            canonicalId = p.canonicalId,
            brokersConnected = connected,
            syncing = connected == 0 && lastError == null,
            lastSyncedAt = lastSyncedAt,
            statusMessage = statusMsg,
            lastError = lastError,
            devices = devices,
            settings = syncedSettings
        )
    }

    private fun serializeSyncedSettings(s: SyncedAccountSettings): JSONObject {
        val obj = JSONObject()
        s.themeMode?.let { obj.put("themeMode", it) }
        s.uiMode?.let { obj.put("uiMode", it) }
        s.language?.let { obj.put("language", it) }
        s.showBatteryOverlay?.let { obj.put("showBatteryOverlay", it) }
        s.spatialCardOpacity?.let { obj.put("spatialCardOpacity", it) }
        if (s.kvmPointerSpeed != null || s.kvmScrollSpeed != null) {
            val kvm = JSONObject()
            s.kvmPointerSpeed?.let { kvm.put("pointerSpeed", it.toDouble()) }
            s.kvmScrollSpeed?.let { kvm.put("scrollSpeed", it.toDouble()) }
            obj.put("kvmMouseSettings", kvm)
        }
        if (s.savedInternetPeers != null) {
            val arr = JSONArray()
            for (peer in s.savedInternetPeers.take(12)) {
                arr.put(
                    JSONObject()
                        .put("deviceId", peer.deviceId)
                        .put("password", peer.password)
                        .put("deviceName", peer.deviceName)
                        .put("savedAt", peer.savedAt)
                )
            }
            obj.put("savedInternetPeers", arr)
        }
        if (s.savedRdpCreds != null) {
            val arr = JSONArray()
            for (cred in s.savedRdpCreds.take(16)) {
                arr.put(
                    JSONObject()
                        .put("credKey", cred.credKey)
                        .put("deviceName", cred.deviceName)
                        .put("username", cred.username)
                        .put("password", cred.password)
                        .put("updatedAt", cred.updatedAt)
                )
            }
            obj.put("savedRdpCreds", arr)
        }
        obj.put("updatedAt", s.updatedAt)
        obj.put("updatedBy", s.updatedBy)
        return obj
    }

    private fun parseSyncedSettings(obj: JSONObject): SyncedAccountSettings {
        val theme = obj.optString("themeMode", "").takeIf { it == "dark" || it == "light" }
        val uiMode = obj.optString("uiMode", "").takeIf { it == "minimal" || it == "advanced" }
        val lang = obj.optString("language", "").takeIf { it.isNotBlank() }
        val showBatt = if (obj.has("showBatteryOverlay")) obj.optBoolean("showBatteryOverlay") else null
        val opacity = if (obj.has("spatialCardOpacity")) obj.optInt("spatialCardOpacity").coerceIn(0, 100) else null
        val kvmObj = obj.optJSONObject("kvmMouseSettings")
        val ptrSpeed = if (kvmObj != null && kvmObj.has("pointerSpeed")) kvmObj.optDouble("pointerSpeed", 1.0).toFloat() else null
        val scrSpeed = if (kvmObj != null && kvmObj.has("scrollSpeed")) kvmObj.optDouble("scrollSpeed", 1.0).toFloat() else null
        val peersArr = obj.optJSONArray("savedInternetPeers")
        val peers = if (peersArr != null) {
            val list = mutableListOf<SavedInternetPeer>()
            for (i in 0 until peersArr.length()) {
                val p = peersArr.optJSONObject(i) ?: continue
                val id = p.optString("deviceId", "").trim()
                val pw = p.optString("password", "").trim()
                if (id.isNotEmpty() && pw.isNotEmpty()) {
                    list.add(
                        SavedInternetPeer(
                            deviceId = id,
                            password = pw,
                            deviceName = p.optString("deviceName", id),
                            savedAt = p.optLong("savedAt", 0L)
                        )
                    )
                }
            }
            list
        } else null
        val rdpCredsArr = obj.optJSONArray("savedRdpCreds")
        val rdpCreds = if (rdpCredsArr != null) {
            val list = mutableListOf<SyncedRdpCred>()
            for (i in 0 until rdpCredsArr.length()) {
                val c = rdpCredsArr.optJSONObject(i) ?: continue
                val u = c.optString("username", "").trim()
                val k = c.optString("credKey", "").trim()
                val dn = c.optString("deviceName", "").trim()
                if (u.isNotEmpty() && (k.isNotEmpty() || dn.isNotEmpty())) {
                    list.add(
                        SyncedRdpCred(
                            credKey = k,
                            deviceName = dn,
                            username = u,
                            password = c.optString("password", ""),
                            updatedAt = c.optLong("updatedAt", 0L)
                        )
                    )
                }
            }
            list
        } else null
        return SyncedAccountSettings(
            themeMode = theme,
            uiMode = uiMode,
            language = lang,
            showBatteryOverlay = showBatt,
            spatialCardOpacity = opacity,
            kvmPointerSpeed = ptrSpeed,
            kvmScrollSpeed = scrSpeed,
            savedInternetPeers = peers,
            savedRdpCreds = rdpCreds,
            updatedAt = obj.optLong("updatedAt", 0L),
            updatedBy = obj.optString("updatedBy", "")
        )
    }

    private fun loadFromPrefs() {
        runCatching {
            val pRaw = prefs.getString("profile_json", null)
            if (!pRaw.isNullOrBlank()) {
                val o = JSONObject(pRaw)
                val canonical = o.optString("canonicalId", "")
                val pw = o.optString("syncPassword", "")
                if (canonical.isNotEmpty() && pw.isNotEmpty()) {
                    profile = SavedProfile(
                        type = o.optString("type", "email"),
                        identifier = o.optString("identifier", ""),
                        canonicalId = canonical,
                        syncPassword = pw,
                        signedInAt = o.optLong("signedInAt", 0L)
                    )
                }
            }
            val sRaw = prefs.getString("settings_json", null)
            if (!sRaw.isNullOrBlank()) {
                syncedSettings = parseSyncedSettings(JSONObject(sRaw))
            }
        }
    }

    private fun saveToPrefs() {
        runCatching {
            val ed = prefs.edit()
            val p = profile
            if (p != null) {
                ed.putString(
                    "profile_json",
                    JSONObject()
                        .put("type", p.type)
                        .put("identifier", p.identifier)
                        .put("canonicalId", p.canonicalId)
                        .put("syncPassword", p.syncPassword)
                        .put("signedInAt", p.signedInAt)
                        .toString()
                )
            } else {
                ed.remove("profile_json")
            }
            val s = syncedSettings
            if (s != null) {
                ed.putString("settings_json", serializeSyncedSettings(s).toString())
            }
            ed.apply()
        }
    }

    // ===== Minimal MQTT 3.1.1 Codec =====

    private fun encodeRemainingLength(len: Int): ByteArray {
        val out = ByteArrayOutputStream(4)
        var x = len
        do {
            var digit = x % 128
            x /= 128
            if (x > 0) digit = digit or 0x80
            out.write(digit)
        } while (x > 0)
        return out.toByteArray()
    }

    private fun encodeUtf8(str: String): ByteArray {
        val bytes = str.toByteArray(Charsets.UTF_8)
        val out = ByteArray(2 + bytes.size)
        out[0] = ((bytes.size shr 8) and 0xFF).toByte()
        out[1] = (bytes.size and 0xFF).toByte()
        System.arraycopy(bytes, 0, out, 2, bytes.size)
        return out
    }

    private fun buildMqttConnect(clientId: String, keepAliveSec: Int): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(encodeUtf8("MQTT"))
        body.write(0x04)
        body.write(0x02)
        body.write((keepAliveSec shr 8) and 0xFF)
        body.write(keepAliveSec and 0xFF)
        body.write(encodeUtf8(clientId))
        val b = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(0x10)
        pkt.write(encodeRemainingLength(b.size))
        pkt.write(b)
        return pkt.toByteArray()
    }

    private fun buildMqttSubscribe(packetId: Int, topics: List<String>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        for (t in topics) {
            body.write(encodeUtf8(t))
            body.write(0x00)
        }
        val b = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(0x82)
        pkt.write(encodeRemainingLength(b.size))
        pkt.write(b)
        return pkt.toByteArray()
    }

    private fun buildMqttPublish(topic: String, payload: ByteArray, retain: Boolean): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(encodeUtf8(topic))
        body.write(payload)
        val b = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(if (retain) 0x31 else 0x30)
        pkt.write(encodeRemainingLength(b.size))
        pkt.write(b)
        return pkt.toByteArray()
    }

    private data class MqttPacket(val type: Int, val topic: String? = null, val payload: ByteArray? = null)

    private fun parseMqttPackets(buf: ByteArray): Pair<List<MqttPacket>, ByteArray> {
        val list = mutableListOf<MqttPacket>()
        var off = 0
        while (off + 2 <= buf.size) {
            val header = buf[off].toInt() and 0xFF
            val type = (header shr 4) and 0x0F
            var mul = 1
            var remLen = 0
            var pos = off + 1
            var complete = false
            while (pos < buf.size && pos < off + 5) {
                val b = buf[pos++].toInt() and 0xFF
                remLen += (b and 0x7F) * mul
                if ((b and 0x80) == 0) {
                    complete = true
                    break
                }
                mul *= 128
            }
            if (!complete) break
            val total = pos - off + remLen
            if (off + total > buf.size) break

            if (type == 3) {
                val qos = (header shr 1) and 0x03
                if (pos + 2 <= off + total) {
                    val tLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                    val tStart = pos + 2
                    val tEnd = tStart + tLen
                    if (tEnd <= off + total) {
                        val topic = String(buf, tStart, tLen, Charsets.UTF_8)
                        var pStart = tEnd
                        if (qos > 0) pStart += 2
                        val pLen = (off + total - pStart).coerceAtLeast(0)
                        val payload = buf.copyOfRange(pStart, pStart + pLen)
                        list.add(MqttPacket(type, topic, payload))
                    }
                }
            } else {
                list.add(MqttPacket(type))
            }
            off += total
        }
        return list to buf.copyOfRange(off, buf.size)
    }
}
