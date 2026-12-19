package com.duo.remote.core

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TelegramLogSessionState(
    val loggedIn: Boolean = false,
    val hasBotToken: Boolean = false,
    val botUsername: String = "",
    val chatId: String = "",
    val userName: String = "",
    val firstName: String = ""
)

data class TelegramLoginStartResult(
    val ok: Boolean,
    val botUsername: String = "",
    val deepLink: String = "",
    val nonce: String = "",
    val offset: Long = 0L,
    val error: String = ""
)

data class TelegramLoginPollResult(
    val ok: Boolean,
    val loggedIn: Boolean,
    val nextOffset: Long,
    val error: String = ""
)

data class LogExportResult(
    val ok: Boolean,
    val needsLogin: Boolean = false,
    val message: String = "",
    val error: String = ""
)

class DuoLogExporter(private val context: Context) {
    val phoneClient = DuoTelegramPhoneClient(context)
    private val prefs = context.getSharedPreferences("duo_log_integrations", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    private val _telegramState = MutableStateFlow(loadState())
    val telegramState: StateFlow<TelegramLogSessionState> = _telegramState.asStateFlow()

    private fun loadState(): TelegramLogSessionState {
        val token = prefs.getString("tg_bot_token", "") ?: ""
        val botUser = prefs.getString("tg_bot_username", "") ?: ""
        val chatId = prefs.getString("tg_chat_id", "") ?: ""
        val userName = prefs.getString("tg_username", "") ?: ""
        val firstName = prefs.getString("tg_first_name", "") ?: ""
        return TelegramLogSessionState(
            loggedIn = token.isNotBlank() && chatId.isNotBlank(),
            hasBotToken = token.isNotBlank(),
            botUsername = botUser,
            chatId = chatId,
            userName = userName,
            firstName = firstName
        )
    }

    private fun refreshState() {
        _telegramState.value = loadState()
    }

    private fun currentDeviceLabel(): String {
        val brand = Build.BRAND?.replaceFirstChar { it.uppercase() } ?: "Android"
        val model = Build.MODEL ?: "Device"
        return if (model.startsWith(brand, ignoreCase = true)) model else "$brand $model"
    }

    fun formatLogsToTxt(entries: List<DuoLogEntry>): Triple<String, Int, Int> {
        val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
        val errors = entries.count { it.level == "error" }
        val warns = entries.count { it.level == "warn" }
        val dev = currentDeviceLabel()

        val sb = StringBuilder()
        sb.appendLine("============================================================")
        sb.appendLine("DUO REMOTE DIAGNOSTIC LOGS · v${AppUpdater.CURRENT_VERSION}")
        sb.appendLine("Device: $dev (Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine("Exported: ${isoFmt.format(Date())}")
        sb.appendLine("Summary: ${entries.size} entries | $errors errors | $warns warnings")
        sb.appendLine("============================================================")
        sb.appendLine()
        for (e in entries) {
            val detail = if (e.detail.isNotBlank()) " | ${e.detail}" else ""
            sb.appendLine("[${timeFmt.format(Date(e.ts))}] [${e.level.uppercase()}] [${e.category}] ${e.message}$detail")
        }
        return Triple(sb.toString(), errors, warns)
    }

    private fun buildFileName(): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeDev = currentDeviceLabel().replace(Regex("[^a-zA-Z0-9._-]+"), "_").take(28).ifBlank { "Android" }
        return "DUO-Logs-$safeDev-$stamp.txt"
    }

    /**
     * Send Android logs directly to Antigravity via the connected/discovered Windows DUO Hub.
     */
    suspend fun sendToAntigravity(
        entries: List<DuoLogEntry>,
        windowsHostIp: String?,
        windowsPort: Int = DuoProtocol.HUB_PORT,
        includeFleet: Boolean = true
    ): LogExportResult = withContext(Dispatchers.IO) {
        val (logText, errors, warns) = formatLogsToTxt(entries)
        val targetHost = windowsHostIp?.takeIf { it.isNotBlank() }

        if (targetHost == null) {
            withContext(Dispatchers.Main) {
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("DUO Antigravity Logs", logText))
                }
            }
            return@withContext LogExportResult(
                ok = false,
                error = "Chưa kết nối Windows PC chạy Antigravity (đã sao chép log vào clipboard)."
            )
        }

        try {
            val payload = JSONObject().apply {
                put("deviceName", currentDeviceLabel())
                put("os", "android")
                put("version", AppUpdater.CURRENT_VERSION)
                put("logText", logText)
                put("errorCount", errors)
                put("warnCount", warns)
                put("includeConnectedPeers", includeFleet)
            }
            val req = Request.Builder()
                .url("http://$targetHost:$windowsPort/api/logs/send-antigravity")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                val json = runCatching { JSONObject(bodyStr) }.getOrNull()
                if (resp.isSuccessful && json?.optBoolean("ok", false) == true) {
                    val msg = json.optString("message", "Đã gửi thẳng tới Antigravity!")
                    DuoLogger.info("system", "Sent Android logs to Antigravity via $targetHost")
                    LogExportResult(ok = true, message = msg)
                } else {
                    val err = json?.optString("error")?.ifBlank { "HTTP ${resp.code}" } ?: "HTTP ${resp.code}"
                    LogExportResult(ok = false, error = "Windows Hub phản hồi lỗi: $err")
                }
            }
        } catch (e: Exception) {
            DuoLogger.warn("network", "Send to Antigravity failed: ${e.message}")
            LogExportResult(ok = false, error = "Không gọi được Windows Hub ($targetHost:$windowsPort): ${e.message}")
        }
    }

    /**
     * Step 1 of Telegram Login: Validate Bot Token and build 1-click Telegram deep link.
     */
    suspend fun startTelegramLogin(rawBotToken: String): TelegramLoginStartResult = withContext(Dispatchers.IO) {
        val token = rawBotToken.trim().ifBlank { prefs.getString("tg_bot_token", "") ?: "" }
        if (token.isBlank() || !token.contains(":")) {
            return@withContext TelegramLoginStartResult(
                ok = false,
                error = "Vui lòng nhập Telegram Bot Token hợp lệ (tạo tại @BotFather)."
            )
        }

        try {
            val meReq = Request.Builder().url("https://api.telegram.org/bot$token/getMe").build()
            val botUser = http.newCall(meReq).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                if (!json.optBoolean("ok", false)) {
                    return@withContext TelegramLoginStartResult(
                        ok = false,
                        error = json.optString("description", "Bot Token không hợp lệ.")
                    )
                }
                json.optJSONObject("result")?.optString("username", "").orEmpty()
            }
            if (botUser.isBlank()) {
                return@withContext TelegramLoginStartResult(ok = false, error = "Không đọc được username của Bot.")
            }

            prefs.edit()
                .putString("tg_bot_token", token)
                .putString("tg_bot_username", botUser)
                .apply()
            refreshState()

            var nextOffset = 0L
            runCatching {
                val uReq = Request.Builder().url("https://api.telegram.org/bot$token/getUpdates?limit=1&offset=-1").build()
                http.newCall(uReq).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val arr = json.optJSONArray("result")
                    if (json.optBoolean("ok", false) && arr != null && arr.length() > 0) {
                        nextOffset = arr.getJSONObject(arr.length() - 1).optLong("update_id", 0L) + 1L
                    }
                }
            }

            val bytes = ByteArray(4).also { SecureRandom().nextBytes(it) }
            val nonce = "duo_" + bytes.joinToString("") { "%02x".format(it) }
            val deepLink = "https://t.me/$botUser?start=$nonce"
            DuoLogger.info("network", "Telegram login started via @$botUser")
            TelegramLoginStartResult(
                ok = true,
                botUsername = botUser,
                deepLink = deepLink,
                nonce = nonce,
                offset = nextOffset
            )
        } catch (e: Exception) {
            TelegramLoginStartResult(ok = false, error = "Lỗi kết nối Telegram: ${e.message}")
        }
    }

    /**
     * Step 2 of Telegram Login: Poll getUpdates for /start <nonce>.
     */
    suspend fun pollTelegramLogin(nonce: String, offset: Long): TelegramLoginPollResult = withContext(Dispatchers.IO) {
        val token = prefs.getString("tg_bot_token", "") ?: ""
        if (token.isBlank()) {
            return@withContext TelegramLoginPollResult(ok = false, loggedIn = false, nextOffset = offset, error = "No bot token")
        }
        try {
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$token/getUpdates?timeout=1&offset=$offset")
                .build()
            http.newCall(req).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                if (!json.optBoolean("ok", false)) {
                    return@withContext TelegramLoginPollResult(
                        ok = false,
                        loggedIn = false,
                        nextOffset = offset,
                        error = json.optString("description", "getUpdates failed")
                    )
                }
                var nextOff = offset
                val arr = json.optJSONArray("result")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val upd = arr.getJSONObject(i)
                        val uid = upd.optLong("update_id", 0L)
                        if (uid >= nextOff) nextOff = uid + 1L
                        val msg = upd.optJSONObject("message") ?: continue
                        val chat = msg.optJSONObject("chat") ?: continue
                        val chatId = chat.optString("id", "").ifBlank { chat.optLong("id", 0L).toString() }
                        if (chatId == "0" || chatId.isBlank()) continue
                        val text = msg.optString("text", "")
                        if (text.contains(nonce) || (offset > 0L && text.startsWith("/start"))) {
                            val from = msg.optJSONObject("from")
                            val userName = from?.optString("username", "")?.ifBlank { chat.optString("username", "") }
                                ?: chat.optString("username", "")
                            val firstName = from?.optString("first_name", "")?.ifBlank { chat.optString("first_name", "Telegram User") }
                                ?: chat.optString("first_name", "Telegram User")
                            prefs.edit()
                                .putString("tg_chat_id", chatId)
                                .putString("tg_username", userName)
                                .putString("tg_first_name", firstName)
                                .putLong("tg_logged_in_at", System.currentTimeMillis())
                                .apply()
                            refreshState()

                            // Send confirmation message back to user's Telegram chat
                            runCatching {
                                val confirm = JSONObject().apply {
                                    put("chat_id", chatId)
                                    put(
                                        "text",
                                        "✅ Đăng nhập DUO Remote Logs thành công!\n• Thiết bị: ${currentDeviceLabel()} (Android)\n• Từ giờ bạn có thể gửi file nhật ký (.txt) thẳng vào chat này."
                                    )
                                }
                                val cReq = Request.Builder()
                                    .url("https://api.telegram.org/bot$token/sendMessage")
                                    .post(confirm.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                                    .build()
                                http.newCall(cReq).execute().close()
                            }

                            DuoLogger.info("network", "Telegram logged in (${if (userName.isNotBlank()) "@$userName" else firstName})")
                            return@withContext TelegramLoginPollResult(ok = true, loggedIn = true, nextOffset = nextOff)
                        }
                    }
                }
                TelegramLoginPollResult(ok = true, loggedIn = false, nextOffset = nextOff)
            }
        } catch (e: Exception) {
            TelegramLoginPollResult(ok = false, loggedIn = false, nextOffset = offset, error = e.message ?: "Network error")
        }
    }

    suspend fun saveManualTelegramLogin(rawBotToken: String, rawChatId: String): LogExportResult = withContext(Dispatchers.IO) {
        val token = rawBotToken.trim().ifBlank { prefs.getString("tg_bot_token", "") ?: "" }
        val chatId = rawChatId.trim()
        if (token.isBlank() || !token.contains(":")) {
            return@withContext LogExportResult(ok = false, error = "Bot Token không hợp lệ.")
        }
        if (chatId.isBlank()) {
            return@withContext LogExportResult(ok = false, error = "Vui lòng nhập Chat ID.")
        }

        try {
            val meReq = Request.Builder().url("https://api.telegram.org/bot$token/getMe").build()
            val botUser = http.newCall(meReq).execute().use { resp ->
                val json = JSONObject(resp.body?.string().orEmpty())
                if (!json.optBoolean("ok", false)) {
                    return@withContext LogExportResult(ok = false, error = json.optString("description", "Bot Token không hợp lệ."))
                }
                json.optJSONObject("result")?.optString("username", "").orEmpty()
            }

            var userName = ""
            var firstName = "Chat $chatId"
            runCatching {
                val cReq = Request.Builder()
                    .url("https://api.telegram.org/bot$token/getChat?chat_id=${URLEncoder.encode(chatId, "UTF-8")}")
                    .build()
                http.newCall(cReq).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    val r = json.optJSONObject("result")
                    if (json.optBoolean("ok", false) && r != null) {
                        userName = r.optString("username", "")
                        firstName = r.optString("first_name", "").ifBlank { r.optString("title", firstName) }
                    }
                }
            }

            prefs.edit()
                .putString("tg_bot_token", token)
                .putString("tg_bot_username", botUser)
                .putString("tg_chat_id", chatId)
                .putString("tg_username", userName)
                .putString("tg_first_name", firstName)
                .putLong("tg_logged_in_at", System.currentTimeMillis())
                .apply()
            refreshState()
            DuoLogger.info("network", "Saved Telegram login manually ($chatId)")
            LogExportResult(ok = true, message = "Đã đăng nhập Telegram thành công!")
        } catch (e: Exception) {
            LogExportResult(ok = false, error = "Lỗi kết nối Telegram: ${e.message}")
        }
    }

    fun logoutTelegram() {
        prefs.edit()
            .remove("tg_chat_id")
            .remove("tg_username")
            .remove("tg_first_name")
            .remove("tg_logged_in_at")
            .apply()
        refreshState()
        DuoLogger.info("network", "Logged out of Telegram log exporter")
    }

    /**
     * Send Android logs as a real .txt file via Telegram Bot API sendDocument
     * (directly from Android if logged in locally, or via Windows Hub's Telegram session if connected).
     */
    suspend fun sendLogsTxtToTelegram(
        entries: List<DuoLogEntry>,
        windowsHostIp: String?,
        windowsPort: Int = DuoProtocol.HUB_PORT
    ): LogExportResult = withContext(Dispatchers.IO) {
        val (logText, errors, warns) = formatLogsToTxt(entries)
        val fileName = buildFileName()
        val caption = "📋 DUO v${AppUpdater.CURRENT_VERSION} Logs\n" +
            "• Thiết bị: ${currentDeviceLabel()} (Android)\n" +
            "• Thống kê: ${entries.size} dòng | $errors lỗi | $warns cảnh báo"

        // 0. Preferred mode: Native TDLib phone-login session (Saved Messages)
        if (phoneClient.state.value.stage == DuoTgPhoneStage.READY) {
            return@withContext try {
                val outFile = java.io.File(context.cacheDir, fileName).apply { writeText(logText, Charsets.UTF_8) }
                val (ok, msg) = phoneClient.sendLogFileToSavedMessages(outFile, caption)
                if (ok) LogExportResult(ok = true, message = msg)
                else LogExportResult(ok = false, error = msg)
            } catch (e: Exception) {
                LogExportResult(ok = false, error = "TDLib gửi lỗi: ${e.message}")
            }
        }

        val token = prefs.getString("tg_bot_token", "") ?: ""
        val chatId = prefs.getString("tg_chat_id", "") ?: ""

        // 1. Standalone direct upload from Android if logged in locally via Bot Token
        if (token.isNotBlank() && chatId.isNotBlank()) {
            return@withContext try {

                val body = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("chat_id", chatId)
                    .addFormDataPart("caption", caption)
                    .addFormDataPart(
                        "document",
                        fileName,
                        logText.toRequestBody("text/plain; charset=utf-8".toMediaType())
                    )
                    .build()

                val req = Request.Builder()
                    .url("https://api.telegram.org/bot$token/sendDocument")
                    .post(body)
                    .build()

                http.newCall(req).execute().use { resp ->
                    val json = JSONObject(resp.body?.string().orEmpty())
                    if (json.optBoolean("ok", false)) {
                        val st = _telegramState.value
                        val dest = if (st.userName.isNotBlank()) "@${st.userName}" else st.firstName.ifBlank { chatId }
                        DuoLogger.info("network", "Sent $fileName to Telegram ($dest)")
                        LogExportResult(ok = true, message = "Đã gửi file $fileName tới Telegram ($dest)!")
                    } else {
                        val err = json.optString("description", "Telegram HTTP ${resp.code}")
                        DuoLogger.error("network", "Telegram sendDocument failed: $err")
                        LogExportResult(ok = false, error = err)
                    }
                }
            } catch (e: Exception) {
                DuoLogger.error("network", "Telegram sendDocument error: ${e.message}")
                LogExportResult(ok = false, error = "Gửi Telegram thất bại: ${e.message}")
            }
        }

        // 2. Fallback: If connected to Windows PC that already logged into Telegram, relay via Windows Hub!
        if (!windowsHostIp.isNullOrBlank()) {
            try {
                val payload = JSONObject().apply {
                    put("deviceName", currentDeviceLabel())
                    put("os", "android")
                    put("version", AppUpdater.CURRENT_VERSION)
                    put("logText", logText)
                    put("errorCount", errors)
                    put("warnCount", warns)
                }
                val req = Request.Builder()
                    .url("http://$windowsHostIp:$windowsPort/api/logs/send-telegram")
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp ->
                    val json = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrNull()
                    if (resp.isSuccessful && json?.optBoolean("ok", false) == true) {
                        val fn = json.optString("fileName", "logs.txt")
                        val sentTo = json.optString("sentTo", "Telegram")
                        return@withContext LogExportResult(ok = true, message = "Đã gửi file $fn tới Telegram ($sentTo) qua Windows!")
                    }
                }
            } catch (_: Exception) {
                // fall through to local login modal
            }
        }

        LogExportResult(
            ok = false,
            needsLogin = true,
            error = "Vui lòng đăng nhập Telegram trước khi gửi file nhật ký (.txt)."
        )
    }
}
