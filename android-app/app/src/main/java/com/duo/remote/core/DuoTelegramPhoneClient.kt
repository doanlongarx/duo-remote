package com.duo.remote.core

import android.content.Context
import android.os.Build
import com.duo.remote.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

enum class DuoTgPhoneStage {
    IDLE,
    WAIT_PHONE,
    WAIT_CODE,
    WAIT_PASSWORD,
    READY,
    ERROR
}

data class DuoTgPhoneState(
    val stage: DuoTgPhoneStage = DuoTgPhoneStage.IDLE,
    val phone: String = "",
    val passwordHint: String = "",
    val displayName: String = "",
    val username: String = "",
    val myUserId: Long = 0L,
    val error: String = ""
)

/**
 * Native TDLib Telegram Phone Login client ported from Hires-DACV2.
 * Uses the exact same api_id / api_hash from local.properties and sends log .txt files
 * straight to the user's "Saved Messages" chat (self user id).
 */
class DuoTelegramPhoneClient(context: Context) {
    private val appContext = context.applicationContext
    private val coordinator = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DuoTdlibCoordinator").apply { isDaemon = true }
    }

    private val _state = MutableStateFlow(DuoTgPhoneState())
    val state: StateFlow<DuoTgPhoneState> = _state.asStateFlow()

    @Volatile
    private var client: Client? = null

    fun normalizePhoneE164(raw: String): String {
        val digits = raw.replace(Regex("[^\\d+]"), "").trim()
        if (digits.isEmpty()) return ""
        return when {
            digits.startsWith("+") -> digits
            digits.startsWith("00") -> "+${digits.substring(2)}"
            digits.startsWith("0") -> "+84${digits.substring(1)}"
            digits.startsWith("84") -> "+$digits"
            else -> "+$digits"
        }
    }

    fun startIfNeeded() {
        coordinator.execute {
            if (client != null) return@execute
            if (BuildConfig.TELEGRAM_API_ID <= 0 || BuildConfig.TELEGRAM_API_HASH.isBlank()) {
                _state.value = _state.value.copy(
                    stage = DuoTgPhoneStage.ERROR,
                    error = "Thiếu Telegram API ID/Hash trong local.properties"
                )
                return@execute
            }
            runCatching { Client.execute(TdApi.SetLogVerbosityLevel(1)) }
            client = Client.create(
                { obj -> coordinator.execute { handleUpdate(obj) } },
                { ex -> DuoLogger.warn("network", "TDLib update error: ${ex.javaClass.simpleName}") },
                { ex -> DuoLogger.warn("network", "TDLib handler error: ${ex.javaClass.simpleName}") }
            )
        }
    }

    private fun handleUpdate(obj: TdApi.Object?) {
        when (obj) {
            is TdApi.UpdateAuthorizationState -> handleAuthState(obj.authorizationState)
        }
    }

    private fun handleAuthState(auth: TdApi.AuthorizationState?) {
        val active = client ?: return
        when (auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                val dbDir = File(appContext.filesDir, "duo_tdlib").apply { mkdirs() }
                val filesDir = File(appContext.cacheDir, "duo_tdlib_files").apply { mkdirs() }
                val params = TdApi.SetTdlibParameters().apply {
                    useTestDc = false
                    databaseDirectory = dbDir.absolutePath
                    filesDirectory = filesDir.absolutePath
                    databaseEncryptionKey = ByteArray(0)
                    useFileDatabase = true
                    useChatInfoDatabase = false
                    useMessageDatabase = false
                    useSecretChats = false
                    apiId = BuildConfig.TELEGRAM_API_ID
                    apiHash = BuildConfig.TELEGRAM_API_HASH
                    systemLanguageCode = Locale.getDefault().language.ifBlank { "vi" }
                    deviceModel = Build.MODEL ?: "DUO Android"
                    systemVersion = "Android ${Build.VERSION.RELEASE}"
                    applicationVersion = AppUpdater.CURRENT_VERSION
                }
                active.send(params) { res ->
                    if (res is TdApi.Error) {
                        _state.value = _state.value.copy(stage = DuoTgPhoneStage.ERROR, error = res.message)
                    }
                }
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> {
                _state.value = _state.value.copy(stage = DuoTgPhoneStage.WAIT_PHONE, error = "")
            }
            is TdApi.AuthorizationStateWaitCode -> {
                _state.value = _state.value.copy(stage = DuoTgPhoneStage.WAIT_CODE, error = "")
            }
            is TdApi.AuthorizationStateWaitPassword -> {
                _state.value = _state.value.copy(
                    stage = DuoTgPhoneStage.WAIT_PASSWORD,
                    passwordHint = auth.passwordHint ?: "",
                    error = ""
                )
            }
            is TdApi.AuthorizationStateReady -> {
                active.send(TdApi.GetMe()) { res ->
                    if (res is TdApi.User) {
                        val name = listOfNotNull(res.firstName, res.lastName).joinToString(" ").trim().ifBlank { "Telegram User" }
                        val uname = res.usernames?.editableUsername ?: ""
                        _state.value = _state.value.copy(
                            stage = DuoTgPhoneStage.READY,
                            myUserId = res.id,
                            displayName = name,
                            username = uname,
                            error = ""
                        )
                        DuoLogger.info("network", "TDLib Telegram ready: ${if (uname.isNotBlank()) "@$uname" else name}")
                    } else {
                        _state.value = _state.value.copy(stage = DuoTgPhoneStage.READY, error = "")
                    }
                }
            }
            is TdApi.AuthorizationStateClosed -> {
                client = null
                _state.value = DuoTgPhoneState(stage = DuoTgPhoneStage.IDLE)
            }
        }
    }

    suspend fun sendPhoneNumber(rawPhone: String): Pair<Boolean, String> {
        val phone = normalizePhoneE164(rawPhone)
        if (phone.length < 9) return false to "Số điện thoại không hợp lệ (VD: 0912345678 hoặc +84912345678)."
        startIfNeeded()
        // Wait briefly for TDLib to reach WAIT_PHONE
        val waitStart = System.currentTimeMillis()
        while (_state.value.stage != DuoTgPhoneStage.WAIT_PHONE &&
            _state.value.stage != DuoTgPhoneStage.READY &&
            System.currentTimeMillis() - waitStart < 8000L
        ) {
            kotlinx.coroutines.delay(150L)
        }
        if (_state.value.stage == DuoTgPhoneStage.READY) return true to "Đã đăng nhập sẵn."
        val active = client ?: return false to "TDLib chưa sẵn sàng."
        val res = sendAwait(active, TdApi.SetAuthenticationPhoneNumber(phone, null), 12_000L)
        return if (res is TdApi.Ok) {
            _state.value = _state.value.copy(phone = phone, error = "")
            true to "Đã gửi mã OTP Telegram tới $phone."
        } else {
            val err = (res as? TdApi.Error)?.message ?: "Không gửi được mã OTP."
            false to err
        }
    }

    suspend fun submitCode(rawCode: String): Pair<Boolean, String> {
        val code = rawCode.replace(Regex("\\s+"), "").trim()
        if (code.isEmpty()) return false to "Vui lòng nhập mã OTP."
        val active = client ?: return false to "Phiên TDLib chưa sẵn sàng."
        val res = sendAwait(active, TdApi.CheckAuthenticationCode(code), 12_000L)
        return if (res is TdApi.Ok) {
            true to "Đang hoàn tất đăng nhập..."
        } else {
            val err = (res as? TdApi.Error)?.message ?: "Mã OTP không đúng."
            false to err
        }
    }

    suspend fun submitPassword(password: String): Pair<Boolean, String> {
        if (password.isEmpty()) return false to "Vui lòng nhập mật khẩu 2FA."
        val active = client ?: return false to "Phiên TDLib chưa sẵn sàng."
        val res = sendAwait(active, TdApi.CheckAuthenticationPassword(password), 12_000L)
        return if (res is TdApi.Ok) {
            true to "Đang xác thực 2FA..."
        } else {
            val err = (res as? TdApi.Error)?.message ?: "Mật khẩu 2FA không đúng."
            false to err
        }
    }

    suspend fun sendLogFileToSavedMessages(file: File, caption: String): Pair<Boolean, String> {
        val active = client ?: run {
            startIfNeeded()
            kotlinx.coroutines.delay(1500L)
            client
        } ?: return false to "Chưa đăng nhập Telegram."
        if (_state.value.stage != DuoTgPhoneStage.READY || _state.value.myUserId == 0L) {
            return false to "Tài khoản Telegram chưa đăng nhập xong."
        }
        val chatRes = sendAwait(active, TdApi.CreatePrivateChat(_state.value.myUserId, false), 8_000L)
        val chatId = (chatRes as? TdApi.Chat)?.id ?: _state.value.myUserId
        val content = TdApi.InputMessageDocument(
            TdApi.InputFileLocal(file.absolutePath),
            null,
            true,
            TdApi.FormattedText(caption.take(1000), emptyArray())
        )
        val msgRes = sendAwait(active, TdApi.SendMessage(chatId, null, null, null, null, content), 20_000L)
        return if (msgRes is TdApi.Message) {
            true to "Đã gửi ${file.name} vào Saved Messages Telegram!"
        } else {
            val err = (msgRes as? TdApi.Error)?.message ?: "Không gửi được file qua TDLib."
            false to err
        }
    }

    suspend fun logout() {
        val active = client ?: return
        sendAwait(active, TdApi.LogOut(), 8_000L)
        _state.value = DuoTgPhoneState(stage = DuoTgPhoneStage.IDLE)
    }

    private suspend fun sendAwait(active: Client, fn: TdApi.Function<*>, timeoutMs: Long): TdApi.Object? {
        val d = CompletableDeferred<TdApi.Object>()
        active.send(fn) { obj -> d.complete(obj) }
        return withTimeoutOrNull(timeoutMs) { d.await() }
    }
}
