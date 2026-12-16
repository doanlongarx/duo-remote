package com.duo.remote.core

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AndroidAuthSession(
    val userId: String,
    val channel: String, // email | phone | telegram | zalo
    val target: String,
    val token: String,
    val deviceId: String,
    val authServerUrl: String,
    val verifiedAt: Long
)

data class OtpRequestResult(
    val ok: Boolean,
    val challengeId: String = "",
    val deliveryMode: String = "",
    val message: String = "",
    val sandboxCode: String = "",
    val error: String? = null
)

data class OtpVerifyResult(
    val ok: Boolean,
    val session: AndroidAuthSession? = null,
    val error: String? = null
)

class AuthManager(context: Context) {
    private val prefs = context.getSharedPreferences("duo_auth_v1", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val _session = MutableStateFlow<AndroidAuthSession?>(loadSavedSession())
    val session: StateFlow<AndroidAuthSession?> = _session.asStateFlow()

    private val _savedRelayUrl = MutableStateFlow(prefs.getString("relay_url", "") ?: "")
    val savedRelayUrl: StateFlow<String> = _savedRelayUrl.asStateFlow()

    private val _savedDeviceId = MutableStateFlow(prefs.getString("last_remote_id", "") ?: "")
    val savedDeviceId: StateFlow<String> = _savedDeviceId.asStateFlow()

    private fun loadSavedSession(): AndroidAuthSession? {
        val token = prefs.getString("token", null) ?: return null
        val userId = prefs.getString("user_id", null) ?: return null
        return AndroidAuthSession(
            userId = userId,
            channel = prefs.getString("channel", "email") ?: "email",
            target = prefs.getString("target", "") ?: "",
            token = token,
            deviceId = prefs.getString("device_id", "") ?: "",
            authServerUrl = prefs.getString("auth_server_url", "") ?: "",
            verifiedAt = prefs.getLong("verified_at", 0L)
        )
    }

    fun saveRelayConfig(relayUrl: String, remoteDeviceId: String) {
        val cleanUrl = relayUrl.trim().trimEnd('/')
        val cleanId = remoteDeviceId.trim()
        prefs.edit()
            .putString("relay_url", cleanUrl)
            .putString("last_remote_id", cleanId)
            .apply()
        _savedRelayUrl.value = cleanUrl
        _savedDeviceId.value = cleanId
    }

    fun signOut() {
        prefs.edit()
            .remove("token")
            .remove("user_id")
            .remove("channel")
            .remove("target")
            .remove("device_id")
            .remove("verified_at")
            .apply()
        _session.value = null
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
        else "http://$trimmed"
    }

    suspend fun requestOtp(serverUrl: String, channel: String, target: String): OtpRequestResult =
        withContext(Dispatchers.IO) {
            try {
                val base = normalizeBaseUrl(serverUrl)
                val bodyJson = JSONObject().apply {
                    put("channel", channel)
                    put("target", target.trim())
                    put("deviceName", Build.MODEL ?: "Android")
                }
                val req = Request.Builder()
                    .url("$base/api/auth/request-otp")
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string() ?: "{}"
                    val json = JSONObject(text)
                    if (!resp.isSuccessful || !json.optBoolean("ok", false)) {
                        return@withContext OtpRequestResult(
                            ok = false,
                            error = json.optString("error", "Request failed (HTTP ${resp.code})")
                        )
                    }
                    OtpRequestResult(
                        ok = true,
                        challengeId = json.optString("challengeId"),
                        deliveryMode = json.optString("deliveryMode"),
                        message = json.optString("message", "OTP sent"),
                        sandboxCode = json.optString("sandboxCode", "")
                    )
                }
            } catch (e: Exception) {
                OtpRequestResult(ok = false, error = e.message ?: "Unable to reach auth server")
            }
        }

    suspend fun verifyOtp(serverUrl: String, challengeId: String, code: String): OtpVerifyResult =
        withContext(Dispatchers.IO) {
            try {
                val base = normalizeBaseUrl(serverUrl)
                val bodyJson = JSONObject().apply {
                    put("challengeId", challengeId)
                    put("code", code.trim())
                    put("deviceName", Build.MODEL ?: "Android")
                    put("os", "android")
                }
                val req = Request.Builder()
                    .url("$base/api/auth/verify-otp")
                    .post(bodyJson.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                http.newCall(req).execute().use { resp ->
                    val text = resp.body?.string() ?: "{}"
                    val json = JSONObject(text)
                    if (!resp.isSuccessful || !json.optBoolean("ok", false)) {
                        return@withContext OtpVerifyResult(
                            ok = false,
                            error = json.optString("error", "Verification failed")
                        )
                    }
                    val token = json.optString("token")
                    val sessObj = json.optJSONObject("session") ?: JSONObject()
                    val session = AndroidAuthSession(
                        userId = sessObj.optString("userId", "user"),
                        channel = sessObj.optString("channel", "email"),
                        target = sessObj.optString("target", ""),
                        token = token,
                        deviceId = sessObj.optString("deviceId", ""),
                        authServerUrl = base,
                        verifiedAt = sessObj.optLong("verifiedAt", System.currentTimeMillis())
                    )
                    prefs.edit()
                        .putString("token", session.token)
                        .putString("user_id", session.userId)
                        .putString("channel", session.channel)
                        .putString("target", session.target)
                        .putString("device_id", session.deviceId)
                        .putString("auth_server_url", session.authServerUrl)
                        .putLong("verified_at", session.verifiedAt)
                        .apply()
                    _session.value = session
                    OtpVerifyResult(ok = true, session = session)
                }
            } catch (e: Exception) {
                OtpVerifyResult(ok = false, error = e.message ?: "Verification error")
            }
        }
}
