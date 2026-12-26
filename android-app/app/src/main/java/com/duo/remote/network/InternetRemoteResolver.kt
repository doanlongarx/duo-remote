package com.duo.remote.network

import android.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class SavedInternetPeer(
    val deviceId: String,
    val password: String,
    val deviceName: String = "",
    val savedAt: Long = System.currentTimeMillis()
)

sealed class InternetResolveResult {
    data class Success(
        val url: String,
        val token: String,
        val deviceName: String,
        val os: String,
        val screenWidth: Int,
        val screenHeight: Int,
        val rdpEnabled: Boolean = false,
        val rdpPort: Int = 3389,
        val rdpUser: String = "",
        val directHosts: List<DirectRdpHost> = emptyList(),
        val irohAddr: String = ""
    ) : InternetResolveResult()

    data class Failure(
        val errorCode: String,
        val message: String
    ) : InternetResolveResult()
}

/**
 * Pure-Kotlin Zero-Config Internet / 4G Peer Resolver (100% wire-compatible with Windows `internetRemote.ts`):
 * - Uses redundant public MQTT-over-WSS rendezvous brokers (`broker.emqx.io` + `broker.hivemq.com`)
 *   with ZERO external Gradle dependencies.
 * - Topics are SHA-256 hashed (`duo/r/v1/<hash>/info` & `/req`).
 * - Payloads are AES-256-GCM encrypted using `SHA-256("duo-inet-key-v1:" + clean9DigitId + ":" + password)`.
 * - Resolves the remote Host's live Cloudflare Quick Tunnel URL + rotating `accessToken` directly over 4G/5G!
 */
object InternetRemoteResolver {
    private val MQTT_BROKERS = listOf(
        "wss://broker.emqx.io:8084/mqtt",
        "wss://broker.hivemq.com:8884/mqtt"
    )

    private val random = SecureRandom()

    fun normalizeDeviceIdDigits(raw: String): String = raw.replace(Regex("[^0-9]"), "")

    fun formatDeviceIdSpaced(raw: String): String {
        val d = normalizeDeviceIdDigits(raw)
        return if (d.length == 9) "${d.substring(0, 3)} ${d.substring(3, 6)} ${d.substring(6, 9)}" else raw.trim()
    }

    fun computeTopicHash(deviceId: String): String {
        val clean = normalizeDeviceIdDigits(deviceId)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("duo-inet-topic-v1:$clean".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun deriveEncryptionKey(deviceId: String, password: String): ByteArray {
        val clean = normalizeDeviceIdDigits(deviceId)
        return MessageDigest.getInstance("SHA-256")
            .digest("duo-inet-key-v1:$clean:${password.trim()}".toByteArray(Charsets.UTF_8))
    }

    fun decryptBeaconPayload(deviceId: String, password: String, envelopeText: String): Pair<JSONObject?, String> {
        val env = try {
            JSONObject(envelopeText)
        } catch (_: Throwable) {
            return null to "invalid"
        }
        val ver = runCatching { env.optInt("v", 0) }.getOrDefault(0)
        val ivB64 = runCatching { env.optString("iv", "") }.getOrDefault("")
        val ctB64 = runCatching { env.optString("ct", "") }.getOrDefault("")
        val tagB64 = runCatching { env.optString("tag", "") }.getOrDefault("")
        if (ver != 1 || ivB64.isEmpty() || ctB64.isEmpty() || tagB64.isEmpty()) {
            return null to "invalid"
        }
        return try {
            val keyBytes = deriveEncryptionKey(deviceId, password)
            val iv = Base64.decode(ivB64, Base64.DEFAULT)
            val ct = Base64.decode(ctB64, Base64.DEFAULT)
            val tag = Base64.decode(tagB64, Base64.DEFAULT)
            // Java/Android AES/GCM expects ciphertext || authTag concatenated
            val combined = ByteArray(ct.size + tag.size)
            System.arraycopy(ct, 0, combined, 0, ct.size)
            System.arraycopy(tag, 0, combined, ct.size, tag.size)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(combined)
            JSONObject(String(plain, Charsets.UTF_8)) to "ok"
        } catch (_: Throwable) {
            null to "wrong_password"
        }
    }

    // ===== Minimal MQTT 3.1.1 Binary Codec =====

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

    private fun buildConnect(clientId: String, keepAliveSec: Int = 30): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(encodeUtf8("MQTT"))
        body.write(0x04) // MQTT 3.1.1
        body.write(0x02) // CleanSession
        body.write((keepAliveSec shr 8) and 0xFF)
        body.write(keepAliveSec and 0xFF)
        body.write(encodeUtf8(clientId))
        val bodyBytes = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(0x10)
        pkt.write(encodeRemainingLength(bodyBytes.size))
        pkt.write(bodyBytes)
        return pkt.toByteArray()
    }

    private fun buildSubscribe(packetId: Int, topic: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write((packetId shr 8) and 0xFF)
        body.write(packetId and 0xFF)
        body.write(encodeUtf8(topic))
        body.write(0x00) // QoS 0
        val bodyBytes = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(0x82)
        pkt.write(encodeRemainingLength(bodyBytes.size))
        pkt.write(bodyBytes)
        return pkt.toByteArray()
    }

    private fun buildPublish(topic: String, payload: String): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(encodeUtf8(topic))
        body.write(payload.toByteArray(Charsets.UTF_8))
        val bodyBytes = body.toByteArray()
        val pkt = ByteArrayOutputStream()
        pkt.write(0x30)
        pkt.write(encodeRemainingLength(bodyBytes.size))
        pkt.write(bodyBytes)
        return pkt.toByteArray()
    }

    private data class MqttPacket(val type: Int, val topic: String? = null, val payload: ByteArray? = null)

    private fun parsePackets(buf: ByteArray): Pair<List<MqttPacket>, ByteArray> {
        val packets = mutableListOf<MqttPacket>()
        var off = 0
        while (off + 2 <= buf.size) {
            val header = buf[off].toInt() and 0xFF
            val type = (header shr 4) and 0x0F
            var mul = 1
            var remLen = 0
            var pos = off + 1
            var completeLen = false
            while (pos < buf.size && pos < off + 5) {
                val b = buf[pos++].toInt() and 0xFF
                remLen += (b and 0x7F) * mul
                if ((b and 0x80) == 0) {
                    completeLen = true
                    break
                }
                mul *= 128
            }
            if (!completeLen) break
            val total = (pos - off) + remLen
            if (off + total > buf.size) break

            if (type == 3) {
                val qos = (header shr 1) and 0x03
                if (pos + 2 <= off + total) {
                    val tLen = ((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)
                    val tStart = pos + 2
                    val tEnd = tStart + tLen
                    if (tEnd <= off + total) {
                        val topic = String(buf, tStart, tLen, Charsets.UTF_8)
                        val pStart = if (qos > 0) tEnd + 2 else tEnd
                        val payload = if (pStart <= off + total) buf.copyOfRange(pStart, off + total) else ByteArray(0)
                        packets.add(MqttPacket(type, topic, payload))
                    }
                }
            } else {
                packets.add(MqttPacket(type))
            }
            off += total
        }
        val rest = if (off > 0) buf.copyOfRange(off, buf.size) else buf
        return packets to rest
    }

    suspend fun resolve(
        baseClient: OkHttpClient,
        rawDeviceId: String,
        rawPassword: String,
        timeoutMs: Long = 8000L
    ): InternetResolveResult {
        val cleanId = normalizeDeviceIdDigits(rawDeviceId)
        val password = rawPassword.trim()
        if (cleanId.length < 6 || password.isEmpty()) {
            return InternetResolveResult.Failure(
                "invalid_input",
                "Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu."
            )
        }

        val hash = computeTopicHash(cleanId)
        val infoTopic = "duo/r/v1/$hash/info"
        val reqTopic = "duo/r/v1/$hash/req"

        val client = baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()

        val result = CompletableDeferred<InternetResolveResult>()
        val anyOpened = AtomicBoolean(false)
        val sawWrongPassword = AtomicBoolean(false)
        val sockets = mutableListOf<WebSocket>()

        fun closeAll() {
            synchronized(sockets) {
                sockets.forEach { runCatching { it.close(1000, "done") } }
                sockets.clear()
            }
        }

        for (brokerUrl in MQTT_BROKERS) {
            val req = Request.Builder()
                .url(brokerUrl)
                .header("Sec-WebSocket-Protocol", "mqtt")
                .build()
            val ws = client.newWebSocket(req, object : WebSocketListener() {
                private var rxBuf = ByteArray(0)

                override fun onOpen(webSocket: WebSocket, response: Response) {
                    anyOpened.set(true)
                    val randHex = ByteArray(6).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
                    webSocket.send(buildConnect("duo-a-$randHex").toByteString())
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (result.isCompleted) return
                    val chunk = bytes.toByteArray()
                    val merged = ByteArray(rxBuf.size + chunk.size)
                    System.arraycopy(rxBuf, 0, merged, 0, rxBuf.size)
                    System.arraycopy(chunk, 0, merged, rxBuf.size, chunk.size)
                    val (packets, rest) = parsePackets(merged)
                    rxBuf = rest

                    for (pkt in packets) {
                        if (pkt.type == 2) {
                            webSocket.send(buildSubscribe(1, infoTopic).toByteString())
                            webSocket.send(buildPublish(reqTopic, "{\"t\":${System.currentTimeMillis()}}").toByteString())
                        } else if (pkt.type == 3 && pkt.topic == infoTopic && pkt.payload != null && pkt.payload.isNotEmpty()) {
                            val text = String(pkt.payload, Charsets.UTF_8)
                            val (data, reason) = decryptBeaconPayload(cleanId, password, text)
                            if (data != null) {
                                val url = data.optString("url", "").trim()
                                val irohAddr = data.optString("irohAddr", "").trim()
                                val token = data.optString("token", "").trim()
                                val ts = data.optLong("ts", 0L)
                                if ((url.startsWith("https://") || irohAddr.length > 20) && token.length >= 16 && (ts == 0L || System.currentTimeMillis() - ts < 24 * 3600_000L)) {
                                    val directList = mutableListOf<DirectRdpHost>()
                                    val arr = data.optJSONArray("directHosts")
                                    if (arr != null) {
                                        for (i in 0 until arr.length()) {
                                            val item = arr.optJSONObject(i) ?: continue
                                            val h = item.optString("host", "").trim()
                                            val p = item.optInt("port", 3389)
                                            val k = item.optString("kind", "lan")
                                            if (h.isNotEmpty() && p > 0) {
                                                directList.add(DirectRdpHost(h, p, if (k == "vpn") "vpn" else "lan"))
                                            }
                                        }
                                    }
                                    result.complete(
                                        InternetResolveResult.Success(
                                            url = url,
                                            token = token,
                                            deviceName = data.optString("deviceName", "Windows PC"),
                                            os = data.optString("os", "windows"),
                                            screenWidth = data.optInt("screenWidth", 1920),
                                            screenHeight = data.optInt("screenHeight", 1080),
                                            rdpEnabled = data.optBoolean("rdpEnabled", false),
                                            rdpPort = data.optInt("rdpPort", 3389),
                                            rdpUser = data.optString("rdpUser", ""),
                                            directHosts = directList,
                                            irohAddr = irohAddr
                                        )
                                    )
                                    return
                                }
                            } else if (reason == "wrong_password") {
                                sawWrongPassword.set(true)
                            }
                        }
                    }
                }
            })
            synchronized(sockets) { sockets.add(ws) }
        }

        val resolved = withTimeoutOrNull(timeoutMs) { result.await() }
        closeAll()
        if (resolved != null) return resolved
        return when {
            sawWrongPassword.get() -> InternetResolveResult.Failure(
                "wrong_password",
                "Sai mật khẩu máy đích. Vui lòng kiểm tra lại mật khẩu!"
            )
            !anyOpened.get() -> InternetResolveResult.Failure(
                "network",
                "Không thể kết nối mạng Internet. Vui lòng kiểm tra 4G/Wi-Fi."
            )
            else -> InternetResolveResult.Failure(
                "offline",
                "Máy đích chưa bật \"Cho phép điều khiển máy này\" hoặc đang ngoại tuyến."
            )
        }
    }
}
