package com.duo.remote.bonding

import android.content.Context
import android.net.Network
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class PairedHostRecord(
    val hostId: String,
    val hostName: String,
    val hostIp: String,
    val bondingPort: Int,
    val secretHex: String,
    val pairedAtMs: Long
)

data class PairingActionResult(
    val ok: Boolean,
    val record: PairedHostRecord? = null,
    val error: String? = null
)

/**
 * Persists Adaptive Bonding `pairingSecret` records on Android and supports:
 * 1) 1-Tap Pairing Consent on discovered Host (`POST /api/bonding/pair/request`)
 * 2) Fallback QR Pairing (`duo-pair://v1?...` -> `Bonding.parseQRURI` -> `POST /api/bonding/pair/redeem-qr`)
 *
 * Reuses Host IP discovered via existing DUO LanDiscovery (:19842) and never touches NetMeshEngine.
 */
class BondingPairingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("duo_bonding_trust_v1", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(50, TimeUnit.SECONDS) // allow up to 45s for Host 1-tap consent click
        .build()

    fun getPairedHost(hostKey: String): PairedHostRecord? {
        val raw = prefs.getString("host_$hostKey", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            PairedHostRecord(
                hostId = o.optString("hostId"),
                hostName = o.optString("hostName"),
                hostIp = o.optString("hostIp"),
                bondingPort = o.optInt("bondingPort", 19846),
                secretHex = o.optString("secretHex"),
                pairedAtMs = o.optLong("pairedAtMs", 0L)
            )
        }.getOrNull()?.takeIf { it.secretHex.length == 64 }
    }

    fun savePairedHost(rec: PairedHostRecord) {
        val json = JSONObject()
            .put("hostId", rec.hostId)
            .put("hostName", rec.hostName)
            .put("hostIp", rec.hostIp)
            .put("bondingPort", rec.bondingPort)
            .put("secretHex", rec.secretHex)
            .put("pairedAtMs", rec.pairedAtMs)
            .toString()
        prefs.edit()
            .putString("host_${rec.hostId.ifBlank { rec.hostIp }}", json)
            .putString("host_${rec.hostIp}", json)
            .apply()
    }

    fun clearPairedHost(hostKey: String) {
        prefs.edit().remove("host_$hostKey").apply()
    }

    /**
     * Worker requests 1-tap "Cho phép ghép mạng" consent on the discovered Host.
     * When wifiNetwork is provided, binds the OkHttp request strictly onto TRANSPORT_WIFI so
     * LAN Host IPs (192.168.x.x / 10.x.x.x) never leak out over 4G/5G CGNAT.
     */
    suspend fun requestOneTapPairing(
        hostIp: String,
        hubPort: Int,
        workerPeerId: String,
        hostNameHint: String = "Host",
        wifiNetwork: Network? = null
    ): PairingActionResult = withContext(Dispatchers.IO) {
        val client = if (wifiNetwork != null) {
            http.newBuilder().socketFactory(wifiNetwork.socketFactory).build()
        } else {
            http
        }
        runCatching {
            val body = JSONObject()
                .put("peerId", workerPeerId)
                .put("deviceName", Build.MODEL ?: "Android")
                .put("os", "android")
                .toString()
            val req = Request.Builder()
                .url("http://$hostIp:$hubPort/api/bonding/pair/request")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: "{}"
                val obj = JSONObject(text)
                if (!resp.isSuccessful || !obj.optBoolean("approved", false)) {
                    return@withContext PairingActionResult(
                        ok = false,
                        error = obj.optString("error", "Host chưa cho phép ghép mạng")
                    )
                }
                val sec = obj.optString("secretHex")
                if (sec.length != 64) {
                    return@withContext PairingActionResult(ok = false, error = "Invalid pairingSecret")
                }
                val rec = PairedHostRecord(
                    hostId = obj.optString("hostId", hostIp),
                    hostName = obj.optString("hostName", hostNameHint),
                    hostIp = hostIp,
                    bondingPort = obj.optInt("bondingPort", 19846),
                    secretHex = sec,
                    pairedAtMs = System.currentTimeMillis()
                )
                savePairedHost(rec)
                PairingActionResult(ok = true, record = rec)
            }
        }.getOrElse { err ->
            PairingActionResult(ok = false, error = err.message ?: "Pairing request failed")
        }
    }

    /**
     * Fallback QR flow: parses `duo-pair://v1?...` using Go core and redeems the single-use token on Host.
     */
    suspend fun pairFromQrUri(
        rawUri: String,
        hubPort: Int,
        workerPeerId: String
    ): PairingActionResult = withContext(Dispatchers.IO) {
        runCatching {
            val parsedWrap = JSONObject(AdaptiveBondingBridge.parseQrUri(rawUri))
            if (!parsedWrap.optBoolean("ok", false)) {
                return@withContext PairingActionResult(ok = false, error = parsedWrap.optString("error", "QR không hợp lệ"))
            }
            val data = parsedWrap.getJSONObject("data")
            val hostIp = data.optString("hostIp")
            val tokenId = data.optString("tokenId")
            val secretHex = data.optString("secretHex")
            val bondingPort = data.optInt("bondingPort", 19846)
            val hostId = data.optString("hostId", hostIp)
            val hostName = data.optString("hostName", "Host")

            val body = JSONObject()
                .put("tokenId", tokenId)
                .put("peerId", workerPeerId)
                .put("deviceName", Build.MODEL ?: "Android")
                .put("os", "android")
                .toString()
            val req = Request.Builder()
                .url("http://$hostIp:$hubPort/api/bonding/pair/redeem-qr")
                .post(body.toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val text = resp.body?.string() ?: "{}"
                val obj = JSONObject(text)
                if (!resp.isSuccessful || !obj.optBoolean("ok", false)) {
                    return@withContext PairingActionResult(ok = false, error = obj.optString("error", "Redeem QR failed"))
                }
                val rec = PairedHostRecord(
                    hostId = hostId,
                    hostName = hostName,
                    hostIp = hostIp,
                    bondingPort = bondingPort,
                    secretHex = obj.optString("secretHex", secretHex),
                    pairedAtMs = System.currentTimeMillis()
                )
                savePairedHost(rec)
                PairingActionResult(ok = true, record = rec)
            }
        }.getOrElse { err ->
            PairingActionResult(ok = false, error = err.message ?: "QR pairing failed")
        }
    }
}
