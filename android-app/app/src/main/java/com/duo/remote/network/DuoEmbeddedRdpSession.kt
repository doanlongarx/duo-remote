package com.duo.remote.network

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.duo.remote.core.DuoLogger
import com.freerdp.freerdpcore.services.LibFreeRDP
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class EmbeddedRdpUiState(
    val active: Boolean = false,
    val connecting: Boolean = false,
    val connected: Boolean = false,
    val reconnecting: Boolean = false,
    val deviceName: String = "",
    val endpoint: String = "",
    val modeLabel: String = "",
    val username: String = "",
    val width: Int = 1280,
    val height: Int = 720,
    val qualityPreset: String = "720p",
    val fps: Int = 0,
    val netStats: String = "",
    val needsAuthPrompt: Boolean = false,
    val authPromptHint: String = "",
    val errorMessage: String? = null,
    val h264Enabled: Boolean = false
)

/**
 * Native FreeRDP 3.34.1 Embedded Windows Remote Desktop Session Manager inside DUO Android.
 * Renders Windows GDI/DirectX/RemoteFX/H.264-AVC444 straight onto a DUO-owned Bitmap inside
 * DUO's own DisplayScreen — ZERO external Microsoft Windows App required!
 */
class DuoEmbeddedRdpSession(private val context: Context) {

    private val prefs = context.getSharedPreferences("duo_embedded_rdp_creds", Context.MODE_PRIVATE)
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val inputExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val imePollExecutor = Executors.newSingleThreadExecutor()
    private val imePollInFlight = AtomicBoolean(false)
    private val sessionGen = AtomicLong(0L)

    @Volatile private var instancePtr: Long = 0L
    @Volatile private var pendingAuthLatch: CountDownLatch? = null
    @Volatile private var pendingAuthCancelled: Boolean = false
    @Volatile private var pendingAuthUser: String = ""
    @Volatile private var pendingAuthPass: String = ""
    @Volatile private var hasSavedCredForSession: Boolean = false
    @Volatile private var rememberCurrentAuth: Boolean = true
    @Volatile private var forcePromptOnce: Boolean = false
    @Volatile private var promptedDuringConnect: Boolean = false
    @Volatile private var verifiedSavedForGen: Long = -1L
    @Volatile private var authAttemptCount: Int = 0
    @Volatile private var currentCredKey: String = ""
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = 3389
    @Volatile private var currentModeLabel: String = ""
    @Volatile private var currentDeviceName: String = ""
    @Volatile private var currentIrohPort: Int = -1
    @Volatile var onCredentialsVerified: ((SavedRdpCredential) -> Unit)? = null
    @Volatile private var lastLiveActivityMs: Long = 0L
    @Volatile private var manualDisconnect: Boolean = false
    @Volatile private var autoRecoveryAttempts: Int = 0
    @Volatile private var reconnectingDebounceTask: java.util.concurrent.ScheduledFuture<*>? = null
    @Volatile private var hasEverRenderedFrame: Boolean = false

    // 60Hz mouse-move coalescing (prevents 240Hz touch digitizer from flooding RDP input queue!)
    private val pendingMoveX = AtomicInteger(-1)
    private val pendingMoveY = AtomicInteger(-1)
    private val moveFlushScheduled = AtomicBoolean(false)
    @Volatile private var lastMoveSentNs: Long = 0L
    @Volatile private var draggingActive: Boolean = false
    @Volatile private var lastSyncedClipText: String = ""
    @Volatile private var lastRemoteCopyWallMs: Long = 0L

    // VSync frame coalescing + live FPS telemetry
    val frameDirty = AtomicBoolean(false)
    private val renderedFramesWindow = AtomicInteger(0)
    @Volatile private var statsTask: java.util.concurrent.ScheduledFuture<*>? = null

    val bitmapLock = Any()
    @Volatile var surfaceBitmap: Bitmap? = null
        private set

    // Remote Windows cursor bitmap + hotspot from FreeRDP OnPointerSet + live cursor coordinates
    val pointerLock = Any()
    @Volatile var pointerBitmap: Bitmap? = null
        private set
    @Volatile var pointerHotX: Int = 0
        private set
    @Volatile var pointerHotY: Int = 0
        private set
    @Volatile var pointerHidden: Boolean = false
        private set
    @Volatile var pointerIsIBeam: Boolean = false
        private set
    @Volatile var cursorRemoteX: Int = -1
        private set
    @Volatile var cursorRemoteY: Int = -1
        private set

    @Volatile var onFrameUpdated: (() -> Unit)? = null
    @Volatile var onSessionEnded: (() -> Unit)? = null
    private val frameListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun addFrameListener(listener: () -> Unit) {
        frameListeners.add(listener)
    }

    fun removeFrameListener(listener: () -> Unit) {
        frameListeners.remove(listener)
    }

    private fun dispatchFrameUpdated() {
        onFrameUpdated?.invoke()
        for (l in frameListeners) {
            runCatching { l.invoke() }
        }
    }

    fun markFrameDrawn() {
        renderedFramesWindow.incrementAndGet()
    }

    private val _state = MutableStateFlow(EmbeddedRdpUiState())
    val state: StateFlow<EmbeddedRdpUiState> = _state.asStateFlow()

    data class RdpRemoteImeField(
        val active: Boolean = false,
        val hasText: Boolean = false,
        val isPassword: Boolean = false,
        val explicitReadOnly: Boolean = false,
        val text: String = "",
        val selStart: Int = -1,
        val selEnd: Int = -1,
        val rectLeft: Float = -1f,
        val rectTop: Float = -1f,
        val rectRight: Float = -1f,
        val rectBottom: Float = -1f,
        val fromTap: Boolean = false,
        val allowHide: Boolean = true,
        val forceSync: Boolean = false,
        val seq: Int = 0
    )

    private val _remoteImeField = MutableStateFlow(RdpRemoteImeField())
    val remoteImeField: StateFlow<RdpRemoteImeField> = _remoteImeField.asStateFlow()
    private val imeFieldSeq = AtomicInteger(0)
    @Volatile private var hubImeBaseUrl: String = ""
    @Volatile private var hubImeToken: String = ""
    @Volatile private var lastImePollMs: Long = 0L

    fun setHubImeBaseUrl(baseUrl: String, internetToken: String = "") {
        hubImeBaseUrl = baseUrl.trim().trimEnd('/')
        hubImeToken = internetToken.trim()
        DuoLogger.info("rdp-ime", "IME hub endpoint set -> ${hubImeBaseUrl.ifBlank { "(none — I-Beam fallback)" }}")
    }

    /**
     * Queries the DUO Windows Hub `/api/ime-focus` endpoint (Direct LAN, Iroh P2P Hub proxy, or
     * Cloudflare Tunnel) to read the live text, caret position, and exact screen bounding rect of
     * the focused Windows input box. Falls back cleanly to native RDP I-Beam cursor detection
     * (`pointerIsIBeam`) if HTTP is temporarily unavailable or Windows is on Winlogon!
     */
    fun queryWindowsImeFocusNow(
        forceSync: Boolean = false,
        tapNx: Float = -1f,
        tapNy: Float = -1f,
        fromTap: Boolean = false,
        allowHide: Boolean = true
    ) {
        if (!_state.value.active) return
        val now = System.currentTimeMillis()
        if (!forceSync && !fromTap && now - lastImePollMs < 260L) return
        lastImePollMs = now

        val targetBase = hubImeBaseUrl.ifBlank {
            val h = currentHost.trim()
            if (h.isNotBlank() && h != "127.0.0.1" && h != "localhost") "http://$h:19840" else ""
        }
        val tokenSnapshot = hubImeToken

        fun emitPointerFallback(reason: String) {
            if (!fromTap) return
            val ibeam = pointerIsIBeam
            val prev = _remoteImeField.value
            if (ibeam || prev.active) {
                DuoLogger.info("rdp-ime", "Pointer fallback ($reason) -> ibeam=$ibeam")
                _remoteImeField.value = RdpRemoteImeField(
                    active = ibeam,
                    hasText = false,
                    isPassword = false,
                    text = "",
                    selStart = -1,
                    selEnd = -1,
                    rectLeft = -1f,
                    rectTop = -1f,
                    rectRight = -1f,
                    rectBottom = -1f,
                    fromTap = true,
                    allowHide = allowHide,
                    forceSync = true,
                    seq = imeFieldSeq.incrementAndGet()
                )
            }
        }

        if (targetBase.isBlank()) {
            emitPointerFallback("no-hub-url")
            return
        }
        if (!fromTap && !imePollInFlight.compareAndSet(false, true)) return
        if (fromTap) imePollInFlight.set(true)

        imePollExecutor.execute {
            try {
                var handledByHttp = false
                runCatching {
                    val qs = if (fromTap && tapNx in 0f..1f && tapNy in 0f..1f) {
                        "?nx=${"%.4f".format(java.util.Locale.US, tapNx)}&ny=${"%.4f".format(java.util.Locale.US, tapNy)}"
                    } else ""
                    val url = java.net.URL("$targetBase/api/ime-focus$qs")
                    val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 900
                        readTimeout = 1000
                        requestMethod = "GET"
                        setRequestProperty("Accept", "application/json")
                        if (tokenSnapshot.isNotEmpty()) {
                            setRequestProperty("X-Duo-Internet-Token", tokenSnapshot)
                        }
                    }
                    try {
                        if (conn.responseCode != 200) return@runCatching
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        val j = org.json.JSONObject(body)
                        if (!j.optBoolean("ok", false)) return@runCatching
                        handledByHttp = true
                        val apiActive = j.optBoolean("active", false)
                        val explicitRo = j.optBoolean("explicitReadOnly", false)
                        val effectiveActive = apiActive || (fromTap && pointerIsIBeam && !explicitRo)
                        val hasText = j.optBoolean("hasText", false)
                        val isPassword = j.optBoolean("isPassword", false)
                        val txt = if (isPassword) "" else j.optString("text", "")
                        val sStart = j.optInt("selStart", txt.length)
                        val sEnd = j.optInt("selEnd", sStart)
                        val rL = j.optDouble("rectLeft", -1.0).toFloat()
                        val rT = j.optDouble("rectTop", -1.0).toFloat()
                        val rR = j.optDouble("rectRight", -1.0).toFloat()
                        val rB = j.optDouble("rectBottom", -1.0).toFloat()
                        val prev = _remoteImeField.value
                        val changed = forceSync || fromTap ||
                            prev.active != effectiveActive ||
                            prev.hasText != hasText ||
                            prev.isPassword != isPassword ||
                            prev.text != txt ||
                            prev.selStart != sStart ||
                            prev.selEnd != sEnd ||
                            kotlin.math.abs(prev.rectTop - rT) > 0.008f ||
                            kotlin.math.abs(prev.rectBottom - rB) > 0.008f
                        if (changed) {
                            if (fromTap) {
                                DuoLogger.info("rdp-ime", "IME probe active=$effectiveActive (api=$apiActive ibeam=$pointerIsIBeam ro=$explicitRo) textLen=${txt.length}")
                            }
                            _remoteImeField.value = RdpRemoteImeField(
                                active = effectiveActive,
                                hasText = hasText,
                                isPassword = isPassword,
                                explicitReadOnly = explicitRo,
                                text = txt,
                                selStart = sStart,
                                selEnd = sEnd,
                                rectLeft = rL,
                                rectTop = rT,
                                rectRight = rR,
                                rectBottom = rB,
                                fromTap = fromTap,
                                allowHide = allowHide,
                                forceSync = forceSync || fromTap,
                                seq = imeFieldSeq.incrementAndGet()
                            )
                        }
                    } finally {
                        conn.disconnect()
                    }
                }
                if (!handledByHttp) {
                    emitPointerFallback("http-unreachable")
                }
            } finally {
                imePollInFlight.set(false)
            }
        }
    }

    private val listenerRegistered = AtomicBoolean(false)

    private fun ensureGlobalListener() {
        if (!listenerRegistered.compareAndSet(false, true)) return
        LibFreeRDP.setEventListener(object : LibFreeRDP.EventListener {
            override fun OnPreConnect(instance: Long) {
                if (instance != instancePtr) return
                DuoLogger.info("rdp-embed", "FreeRDP OnPreConnect inst=$instance")
            }

            override fun OnConnectionSuccess(instance: Long) {
                if (instance != instancePtr) return
                DuoLogger.info("rdp-embed", "FreeRDP OnConnectionSuccess inst=$instance")
                markSessionAlive()
                autoRecoveryAttempts = 0
                reconnectingDebounceTask?.cancel(false)
                reconnectingDebounceTask = null
                _state.value = _state.value.copy(
                    connecting = false,
                    connected = true,
                    reconnecting = false,
                    needsAuthPrompt = false,
                    errorMessage = null
                )
            }

            override fun OnConnectionFailure(instance: Long) {
                if (instance != instancePtr) return
                val err = LibFreeRDP.getLastErrorString(instance).ifBlank {
                    "Không thể kết nối Windows Remote Desktop. Kiểm tra tài khoản/mật khẩu Windows hoặc dịch vụ RDP."
                }
                DuoLogger.warn("rdp-embed", "FreeRDP OnConnectionFailure: $err")
                // If blank-password first attempt failed due to Windows requiring a password, pop in-DUO password dialog automatically!
                val isAuthErr = err.contains("LOGON", ignoreCase = true) ||
                    err.contains("AUTH", ignoreCase = true) ||
                    err.contains("CRED", ignoreCase = true) ||
                    err.contains("PASSWORD", ignoreCase = true)
                if (isAuthErr && pendingAuthPass.isEmpty() && authAttemptCount <= 1) {
                    _state.value = _state.value.copy(
                        connecting = false,
                        connected = false,
                        reconnecting = false,
                        needsAuthPrompt = true,
                        authPromptHint = "Windows yêu cầu mật khẩu đăng nhập tài khoản ${_state.value.username}. Nhập mật khẩu Windows rồi bấm Đăng nhập.",
                        errorMessage = null
                    )
                    return
                }
                _state.value = _state.value.copy(
                    connecting = false,
                    connected = false,
                    reconnecting = false,
                    needsAuthPrompt = false,
                    errorMessage = err
                )
            }

            override fun OnDisconnecting(instance: Long) {
                if (instance != instancePtr) return
                DuoLogger.info("rdp-embed", "FreeRDP OnDisconnecting")
            }

            override fun OnDisconnected(instance: Long) {
                if (instance != instancePtr) return
                DuoLogger.info("rdp-embed", "FreeRDP OnDisconnected (manual=$manualDisconnect, attempts=$autoRecoveryAttempts)")
                reconnectingDebounceTask?.cancel(false)
                reconnectingDebounceTask = null
                val wasConnected = _state.value.connected
                val curErr = _state.value.errorMessage
                if (!manualDisconnect && wasConnected && curErr == null && currentHost.isNotBlank() && autoRecoveryAttempts < 3) {
                    autoRecoveryAttempts++
                    val expectedGen = sessionGen.get()
                    DuoLogger.info("rdp-embed", "Seamless RDP auto-recovery attempt #$autoRecoveryAttempts after unexpected disconnect")
                    _state.value = _state.value.copy(
                        connecting = false,
                        connected = false,
                        reconnecting = true,
                        needsAuthPrompt = false,
                        errorMessage = null
                    )
                    inputExecutor.schedule({
                        if (sessionGen.get() == expectedGen && !manualDisconnect && _state.value.active) {
                            retryConnect(silentKeepFrame = true)
                        }
                    }, 350L, TimeUnit.MILLISECONDS)
                    return
                }
                _state.value = _state.value.copy(
                    connecting = false,
                    connected = false,
                    reconnecting = false,
                    needsAuthPrompt = false,
                    errorMessage = curErr ?: if (wasConnected) "Phiên Windows Remote Desktop đã kết thúc." else null
                )
            }
        })
    }

    fun isAvailable(): Boolean = LibFreeRDP.isNativeAvailable()

    data class SavedRdpCredential(
        val credKey: String,
        val deviceName: String,
        val username: String,
        val password: String,
        val updatedAt: Long = 0L
    )

    private fun loadCredEntries(): MutableList<SavedRdpCredential> {
        val raw = prefs.getString("rdp_cred_entries_v2", null) ?: return mutableListOf()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val list = mutableListOf<SavedRdpCredential>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("username", "").trim()
                val k = o.optString("credKey", "").trim()
                val d = o.optString("deviceName", "").trim()
                if (u.isNotEmpty() && (k.isNotEmpty() || d.isNotEmpty())) {
                    list.add(
                        SavedRdpCredential(
                            credKey = k,
                            deviceName = d,
                            username = u,
                            password = o.optString("password", ""),
                            updatedAt = o.optLong("updatedAt", 0L)
                        )
                    )
                }
            }
            list
        }.getOrDefault(mutableListOf())
    }

    private fun saveCredEntries(entries: List<SavedRdpCredential>) {
        val arr = org.json.JSONArray()
        entries.sortedByDescending { it.updatedAt }.take(20).forEach { e ->
            arr.put(
                org.json.JSONObject()
                    .put("credKey", e.credKey)
                    .put("deviceName", e.deviceName)
                    .put("username", e.username)
                    .put("password", e.password)
                    .put("updatedAt", e.updatedAt)
            )
        }
        prefs.edit().putString("rdp_cred_entries_v2", arr.toString()).apply()
    }

    fun exportSavedCredentials(): List<SavedRdpCredential> = loadCredEntries()

    fun importSyncedCredentials(incoming: List<SavedRdpCredential>) {
        if (incoming.isEmpty()) return
        val existing = loadCredEntries()
        var changed = false
        for (item in incoming) {
            if (item.username.isBlank()) continue
            val canon = canonicalCredKey(item.credKey.ifBlank { item.deviceName })
            if (canon.isEmpty()) continue
            val idx = existing.indexOfFirst {
                canonicalCredKey(it.credKey.ifBlank { it.deviceName }) == canon ||
                    (item.deviceName.isNotBlank() && canonicalCredKey(it.deviceName) == canonicalCredKey(item.deviceName))
            }
            if (idx < 0 || item.updatedAt > existing[idx].updatedAt) {
                if (idx >= 0) existing[idx] = item else existing.add(item)
                saveAliasesToLegacyPrefs(
                    buildCredAliasKeys(item.credKey, item.deviceName, ""),
                    item.username,
                    item.password
                )
                changed = true
            }
        }
        if (changed) {
            saveCredEntries(existing)
            DuoLogger.info("rdp-embed", "Imported ${incoming.size} synced RDP credential(s) for auto sign-in")
        }
    }

    private fun saveAliasesToLegacyPrefs(aliases: List<String>, username: String, password: String) {
        val ed = prefs.edit()
        for (alias in aliases) {
            ed.putString("user_$alias", username)
            ed.putString("pw_$alias", password)
            ed.putBoolean("saved_$alias", true)
        }
        ed.apply()
    }

    fun findSavedCredential(credKey: String, deviceName: String = "", host: String = ""): SavedRdpCredential? {
        val aliases = buildCredAliasKeys(credKey, deviceName, host)
        if (aliases.isEmpty()) return null

        // 1. Check structured v2 entries first (preserves exact username & blank password flag!)
        val entries = loadCredEntries()
        val aliasSet = aliases.map { canonicalCredKey(it) }.filter { it.isNotEmpty() }.toSet()
        val matchV2 = entries
            .filter { e ->
                val ck = canonicalCredKey(e.credKey)
                val dn = canonicalCredKey(e.deviceName)
                (ck.isNotEmpty() && ck in aliasSet) || (dn.isNotEmpty() && dn in aliasSet)
            }
            .maxByOrNull { it.updatedAt }
        if (matchV2 != null) return matchV2

        // 2. Backwards-compatible lookup across legacy SharedPreferences keys
        for (alias in aliases) {
            val hasExplicit = prefs.getBoolean("saved_$alias", false) ||
                prefs.contains("user_$alias") ||
                prefs.contains("pw_$alias")
            if (hasExplicit) {
                val u = prefs.getString("user_$alias", null)?.trim().orEmpty()
                val p = prefs.getString("pw_$alias", "") ?: ""
                if (u.isNotEmpty() || p.isNotEmpty() || prefs.getBoolean("saved_$alias", false)) {
                    return SavedRdpCredential(
                        credKey = credKey.ifBlank { alias },
                        deviceName = deviceName,
                        username = u,
                        password = p,
                        updatedAt = 0L
                    )
                }
            }
        }
        return null
    }

    fun getSavedPassword(credKey: String): String {
        if (credKey.isBlank()) return ""
        return findSavedCredential(credKey)?.password ?: (prefs.getString("pw_$credKey", "") ?: "")
    }

    fun savePassword(
        credKey: String,
        username: String,
        password: String,
        deviceName: String = currentDeviceName,
        host: String = currentHost,
        notifySync: Boolean = true
    ) {
        val cleanUser = username.trim().ifBlank { "ADMIN" }
        val aliases = buildCredAliasKeys(credKey, deviceName, host)
        if (aliases.isEmpty()) return
        saveAliasesToLegacyPrefs(aliases, cleanUser, password)

        val now = System.currentTimeMillis()
        val entry = SavedRdpCredential(
            credKey = credKey.ifBlank { deviceName },
            deviceName = deviceName.ifBlank { credKey },
            username = cleanUser,
            password = password,
            updatedAt = now
        )
        val entries = loadCredEntries()
        val canon = canonicalCredKey(entry.credKey)
        val canonDev = canonicalCredKey(entry.deviceName)
        entries.removeAll { e ->
            (canon.isNotEmpty() && canonicalCredKey(e.credKey) == canon) ||
                (canonDev.isNotEmpty() && canonicalCredKey(e.deviceName) == canonDev)
        }
        entries.add(entry)
        saveCredEntries(entries)
        if (notifySync) {
            onCredentialsVerified?.invoke(entry)
        }
    }

    private fun persistVerifiedCredentialIfNeeded(gen: Long) {
        if (!rememberCurrentAuth || verifiedSavedForGen == gen) return
        if (pendingAuthUser.isBlank()) return
        verifiedSavedForGen = gen
        val existing = findSavedCredential(currentCredKey, currentDeviceName, currentHost)
        val alreadySame = existing != null &&
            existing.username == pendingAuthUser &&
            existing.password == pendingAuthPass
        savePassword(
            credKey = currentCredKey,
            username = pendingAuthUser,
            password = pendingAuthPass,
            deviceName = currentDeviceName,
            host = currentHost,
            notifySync = !alreadySame
        )
    }

    fun connect(
        host: String,
        port: Int,
        username: String,
        deviceName: String,
        modeLabel: String,
        targetWidth: Int,
        targetHeight: Int,
        credKey: String = deviceName,
        explicitPassword: String? = null,
        irohProxyPort: Int = -1,
        silentKeepFrame: Boolean = false
    ) {
        if (!LibFreeRDP.isNativeAvailable()) {
            _state.value = EmbeddedRdpUiState(
                active = true,
                deviceName = deviceName,
                endpoint = "$host:$port",
                modeLabel = modeLabel,
                errorMessage = "Thư viện FreeRDP chưa khả dụng trên kiến trúc CPU này (${LibFreeRDP.getNativeLoadError() ?: "ABI"})."
            )
            return
        }

        disconnect(keepActiveUi = true, isManual = false)
        manualDisconnect = false
        if (!silentKeepFrame) {
            autoRecoveryAttempts = 0
            hasEverRenderedFrame = false
        }
        val gen = sessionGen.incrementAndGet()
        ensureGlobalListener()

        val savedCred = findSavedCredential(credKey, deviceName, host)
        // CRITICAL: User's explicitly saved username for this PC MUST take priority over default OS username!
        val resolvedUser = when {
            savedCred != null && savedCred.username.isNotBlank() -> savedCred.username
            username.trim().isNotBlank() -> username.trim()
            else -> "ADMIN"
        }
        val resolvedPass = explicitPassword ?: (savedCred?.password ?: "")
        val hasSaved = explicitPassword != null || savedCred != null
        val w = (targetWidth.coerceIn(720, 2560) and 0xFFFC)
        val h = (targetHeight.coerceIn(480, 2560) and 0xFFFC)
        val preset = when {
            maxOf(w, h) <= 1360 -> "720p"
            maxOf(w, h) <= 1680 -> "900p"
            else -> "1080p"
        }

        currentCredKey = credKey
        currentHost = host
        currentPort = port
        currentModeLabel = modeLabel
        currentDeviceName = deviceName
        currentIrohPort = irohProxyPort
        authAttemptCount = 0
        pendingAuthUser = resolvedUser
        pendingAuthPass = resolvedPass
        hasSavedCredForSession = hasSaved
        rememberCurrentAuth = true
        promptedDuringConnect = false
        verifiedSavedForGen = -1L
        renderedFramesWindow.set(0)

        _state.value = EmbeddedRdpUiState(
            active = true,
            connecting = !silentKeepFrame,
            connected = false,
            reconnecting = silentKeepFrame,
            deviceName = deviceName,
            endpoint = "$host:$port",
            modeLabel = modeLabel,
            username = resolvedUser,
            width = w,
            height = h,
            qualityPreset = preset,
            fps = 0,
            netStats = if (irohProxyPort > 0) "P2P" else "LAN",
            h264Enabled = LibFreeRDP.hasH264Support()
        )

        // Lightweight 1-second FPS & Iroh P2P/Relay RTT telemetry ticker
        statsTask?.cancel(false)
        statsTask = inputExecutor.scheduleAtFixedRate({
            if (sessionGen.get() != gen) return@scheduleAtFixedRate
            val cur = _state.value
            if (!cur.connected) return@scheduleAtFixedRate
            val fpsVal = renderedFramesWindow.getAndSet(0)
            val stats = if (currentIrohPort > 0) {
                DuoIrohBridge.getProxyStats(currentIrohPort).ifBlank { "P2P" }
            } else {
                "Direct"
            }
            if (fpsVal != cur.fps || stats != cur.netStats) {
                _state.value = cur.copy(fps = fpsVal, netStats = stats)
            }
        }, 1000L, 1000L, TimeUnit.MILLISECONDS)

        ioExecutor.execute {
            if (sessionGen.get() != gen) return@execute
            val inst = LibFreeRDP.newInstance(context.applicationContext)
            if (inst == 0L) {
                _state.value = _state.value.copy(
                    connecting = false,
                    errorMessage = "Không thể khởi tạo phiên FreeRDP nội bộ."
                )
                return@execute
            }
            instancePtr = inst

            LibFreeRDP.setUIEventListener(inst, object : LibFreeRDP.UIEventListener {
                override fun OnSettingsChanged(width: Int, height: Int, bpp: Int) {
                    if (sessionGen.get() != gen || width <= 0 || height <= 0) return
                    allocateBitmap(width, height)
                    markSessionAlive()
                    persistVerifiedCredentialIfNeeded(gen)
                    _state.value = _state.value.copy(
                        width = width,
                        height = height,
                        connecting = false,
                        connected = true,
                        reconnecting = false,
                        errorMessage = null
                    )
                    frameDirty.set(true)
                    dispatchFrameUpdated()
                }

                override fun OnReconnecting() {
                    if (sessionGen.get() != gen) return
                    val signalAtMs = System.currentTimeMillis()
                    reconnectingDebounceTask?.cancel(false)
                    // Only surface a reconnect indicator if the live session is genuinely stalled for >= 1.8s
                    // (switching apps in multitasking often fires a transient OnReconnecting even while RDP is alive & controllable!).
                    reconnectingDebounceTask = inputExecutor.schedule({
                        if (sessionGen.get() != gen || manualDisconnect) return@schedule
                        if (lastLiveActivityMs >= signalAtMs) {
                            clearReconnectingIfLive()
                            return@schedule
                        }
                        val instNow = instancePtr
                        if (instNow != 0L) {
                            val probeX = cursorRemoteX.coerceAtLeast(0)
                            val probeY = cursorRemoteY.coerceAtLeast(0)
                            val probeOk = runCatching {
                                LibFreeRDP.sendCursorEvent(instNow, probeX, probeY, LibFreeRDP.PTRFLAGS_MOVE)
                            }.getOrDefault(false)
                            if (probeOk && (System.currentTimeMillis() - lastLiveActivityMs < 2500L)) {
                                markSessionAlive()
                                return@schedule
                            }
                        }
                        if (!_state.value.reconnecting && _state.value.active) {
                            _state.value = _state.value.copy(reconnecting = true)
                        }
                    }, 1800L, TimeUnit.MILLISECONDS)
                }

                override fun OnAuthenticate(
                    u: StringBuilder,
                    d: StringBuilder,
                    p: StringBuilder
                ): Boolean {
                    if (sessionGen.get() != gen) return false
                    authAttemptCount++
                    val shouldAutoFill = shouldAutoFillRdpAuth(
                        attemptCount = authAttemptCount,
                        hasSavedCred = hasSavedCredForSession,
                        pendingUser = pendingAuthUser,
                        pendingPass = pendingAuthPass,
                        forcePrompt = forcePromptOnce
                    )
                    if (shouldAutoFill) {
                        u.setLength(0); u.append(pendingAuthUser)
                        d.setLength(0)
                        p.setLength(0); p.append(pendingAuthPass)
                        DuoLogger.info("rdp-embed", "Auto sign-in attempt #$authAttemptCount for user=$pendingAuthUser (saved=$hasSavedCredForSession, passEmpty=${pendingAuthPass.isEmpty()})")
                        return true
                    }
                    forcePromptOnce = false
                    promptedDuringConnect = true
                    // Otherwise prompt cleanly INSIDE DUO's own UI (never opens external app!)
                    val latch = CountDownLatch(1)
                    pendingAuthCancelled = false
                    pendingAuthLatch = latch
                    _state.value = _state.value.copy(
                        needsAuthPrompt = true,
                        username = pendingAuthUser.ifBlank { u.toString() },
                        authPromptHint = if (authAttemptCount > 1) {
                            "Windows yêu cầu mật khẩu tài khoản ${pendingAuthUser} (nhập 1 lần để tự động đăng nhập từ lần sau)"
                        } else {
                            "Nhập tài khoản & mật khẩu Windows (tự động đăng nhập từ lần sau)"
                        }
                    )
                    latch.await(180, TimeUnit.SECONDS)
                    pendingAuthLatch = null
                    if (pendingAuthCancelled || sessionGen.get() != gen) return false
                    u.setLength(0); u.append(pendingAuthUser)
                    d.setLength(0)
                    p.setLength(0); p.append(pendingAuthPass)
                    return true
                }

                override fun OnGatewayAuthenticate(
                    u: StringBuilder,
                    d: StringBuilder,
                    p: StringBuilder
                ): Boolean = false

                override fun OnVerifiyCertificateEx(
                    host: String, port: Long, commonName: String,
                    subject: String, issuer: String, fingerprint: String, flags: Long
                ): Int = 1 // Trusted over DUO AES-256-GCM + TLS tunnel

                override fun OnVerifyChangedCertificateEx(
                    host: String, port: Long, commonName: String,
                    subject: String, issuer: String, fingerprint: String,
                    oldSubject: String, oldIssuer: String, oldFingerprint: String, flags: Long
                ): Int = 1

                override fun OnExperimentalFeature(feature: Int): Boolean = false

                override fun OnGraphicsUpdate(x: Int, y: Int, width: Int, height: Int) {
                    if (sessionGen.get() != gen) return
                    val curInst = instancePtr
                    if (curInst == 0L) return
                    synchronized(bitmapLock) {
                        val bmp = surfaceBitmap ?: return
                        if (bmp.isRecycled) return
                        LibFreeRDP.updateGraphics(curInst, bmp, x, y, width, height)
                    }
                    hasEverRenderedFrame = true
                    markSessionAlive()
                    // Coalesce multiple dirty-rect updates per frame into a single VSync SurfaceView blit!
                    if (frameDirty.compareAndSet(false, true)) {
                        dispatchFrameUpdated()
                    }
                }

                override fun OnGraphicsResize(width: Int, height: Int, bpp: Int) {
                    if (sessionGen.get() != gen || width <= 0 || height <= 0) return
                    allocateBitmap(width, height)
                    markSessionAlive()
                    _state.value = _state.value.copy(
                        width = width,
                        height = height,
                        connecting = false,
                        connected = true,
                        reconnecting = false,
                        errorMessage = null
                    )
                    frameDirty.set(true)
                    dispatchFrameUpdated()
                }

                override fun OnRemoteClipboardChanged(data: String?) {
                    if (data.isNullOrEmpty()) return
                    lastSyncedClipText = data
                    runCatching {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText("DUO RDP", data))
                    }
                }

                override fun OnRemoteClipboardImageChanged(data: ByteArray?) = Unit
                override fun OnPointerSet(pixels: IntArray?, width: Int, height: Int, hotX: Int, hotY: Int) {
                    if (sessionGen.get() != gen) return
                    markSessionAlive()
                    if (pixels == null || width <= 0 || height <= 0 || pixels.size < width * height) {
                        synchronized(pointerLock) {
                            pointerBitmap = null
                            pointerHidden = false
                            pointerIsIBeam = false
                        }
                        dispatchFrameUpdated()
                        return
                    }
                    runCatching {
                        val ibeam = classifyPointerIsIBeam(pixels, width, height, hotX, hotY)
                        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                        synchronized(pointerLock) {
                            pointerBitmap = bmp
                            pointerHotX = hotX.coerceIn(0, width - 1)
                            pointerHotY = hotY.coerceIn(0, height - 1)
                            pointerHidden = false
                            pointerIsIBeam = ibeam
                        }
                        dispatchFrameUpdated()
                    }
                }
                override fun OnPointerSetNull() {
                    if (sessionGen.get() != gen) return
                    synchronized(pointerLock) {
                        pointerHidden = true
                        pointerIsIBeam = false
                    }
                    dispatchFrameUpdated()
                }
                override fun OnPointerSetDefault() {
                    if (sessionGen.get() != gen) return
                    synchronized(pointerLock) {
                        pointerBitmap = null
                        pointerHotX = 0
                        pointerHotY = 0
                        pointerHidden = false
                        pointerIsIBeam = false
                    }
                    dispatchFrameUpdated()
                }
                override fun OnRailWindowUpdate(windowId: Long, width: Int, height: Int, pixels: IntArray?) = Unit
                override fun OnRailWindowMove(windowId: Long, x: Int, y: Int, w: Int, h: Int) = Unit
                override fun OnRailWindowHide(windowId: Long) = Unit
                override fun OnRailWindowDestroy(windowId: Long) = Unit
                override fun OnRailSessionEnd() = Unit
                override fun OnRailMonitoredDesktop(windowIds: LongArray?, activeWindowId: Long) = Unit
            })

            val isLoopbackTunnel = host == "127.0.0.1" || host == "localhost"
            val args = ArrayList<String>().apply {
                add("DUO-RDP")
                add("/gdi:sw")
                add("/client-hostname:${(Build.MODEL ?: "DUO-Android").replace(" ", "-")}")
                add("/v:$host")
                add("/port:$port")
                if (resolvedUser.isNotBlank()) add("/u:$resolvedUser")
                // OpenSSL 3 in FreeRDP 3.x requires seclevel:0 for Windows 11 self-signed RDP TLS certs.
                // Omit /sec: so FreeRDP 3.34.1 natively auto-negotiates NLA, TLS, and RDP!
                add("/tls:seclevel:0")
                add("/cert:ignore")
                if (resolvedPass.isNotEmpty()) {
                    add("/p:$resolvedPass")
                }
                add("/size:${w}x${h}")
                add("/bpp:32")
                // Use broadband-high so Windows RDP doesn't throttle FPS down to 10-15fps over loopback proxies
                add("/network:broadband-high")
                add("/rfx")
                // Single-stream H.264 AVC420 cuts mobile CPU decode & 4G bandwidth in HALF vs dual-stream AVC444!
                if (LibFreeRDP.hasH264Support()) {
                    add("/gfx:AVC420")
                } else {
                    add("/gfx")
                }
                add("+compression")
                // Disable heavy Windows DWM acrylic blur / wallpaper / menu animations for instant responsiveness
                add("-wallpaper")
                add("-aero")
                add("-window-drag")
                add("-menu-anims")
                add("+themes")
                add("+fonts")
                add("+clipboard")
                add("/disp")
                add("/audio-mode:0")
                add("/sound")
                add("/kbd:unicode:on")
                add("/auto-reconnect")
                add("/auto-reconnect-max-retries:20")
                add("+async-channels")
                add("+async-update")
                add("/log-level:WARN")
            }

            DuoLogger.info("rdp-embed", "Connecting embedded FreeRDP -> $host:$port (${w}x${h}, user=$resolvedUser, passEmpty=${resolvedPass.isEmpty()}, tunnel=$isLoopbackTunnel, h264=${LibFreeRDP.hasH264Support()})")
            val parsed = LibFreeRDP.parseArguments(inst, args.toTypedArray())
            if (!parsed) {
                DuoLogger.error("rdp-embed", "FreeRDP parseArguments failed")
                LibFreeRDP.freeInstance(inst)
                if (instancePtr == inst) instancePtr = 0L
                _state.value = _state.value.copy(
                    connecting = false,
                    errorMessage = "Không thể cấu hình tham số RDP nội bộ."
                )
                return@execute
            }

            val ok = LibFreeRDP.connect(inst)
            DuoLogger.info("rdp-embed", "FreeRDP connect() loop finished ok=$ok")
            if (!ok && !manualDisconnect && sessionGen.get() == gen && _state.value.errorMessage == null && !_state.value.reconnecting) {
                val err = LibFreeRDP.getLastErrorString(inst).ifBlank {
                    "Kết nối Windows Remote Desktop bị ngắt hoặc sai mật khẩu Windows."
                }
                if (!promptedDuringConnect && isRdpAuthFailureError(err)) {
                    _state.value = _state.value.copy(
                        connecting = false,
                        connected = false,
                        reconnecting = false,
                        needsAuthPrompt = true,
                        username = pendingAuthUser.ifBlank { "ADMIN" },
                        authPromptHint = "Windows yêu cầu xác nhận mật khẩu tài khoản ${pendingAuthUser.ifBlank { "ADMIN" }} (nhập 1 lần để tự động đăng nhập từ lần sau)",
                        errorMessage = null
                    )
                } else {
                    _state.value = _state.value.copy(
                        connecting = false,
                        connected = false,
                        reconnecting = false,
                        needsAuthPrompt = false,
                        errorMessage = err
                    )
                }
            }
        }
    }

    fun submitAuthCredentials(username: String, password: String, remember: Boolean) {
        pendingAuthUser = username.trim().ifBlank { "ADMIN" }
        pendingAuthPass = password
        rememberCurrentAuth = remember
        hasSavedCredForSession = true
        forcePromptOnce = false
        if (remember && (currentCredKey.isNotBlank() || currentDeviceName.isNotBlank())) {
            savePassword(currentCredKey, pendingAuthUser, password, currentDeviceName, currentHost)
        }
        _state.value = _state.value.copy(
            needsAuthPrompt = false,
            username = pendingAuthUser,
            connecting = true,
            errorMessage = null
        )
        val latch = pendingAuthLatch
        if (latch != null) {
            latch.countDown()
        } else if (currentHost.isNotBlank()) {
            // Reconnect with newly supplied password if previous session already terminated
            connect(
                host = currentHost,
                port = currentPort,
                username = pendingAuthUser,
                deviceName = currentDeviceName,
                modeLabel = currentModeLabel,
                targetWidth = _state.value.width,
                targetHeight = _state.value.height,
                credKey = currentCredKey,
                explicitPassword = password,
                irohProxyPort = currentIrohPort
            )
        }
    }

    fun cancelAuthPrompt() {
        pendingAuthCancelled = true
        pendingAuthLatch?.countDown()
        disconnect(keepActiveUi = false)
    }

    fun retryConnect(silentKeepFrame: Boolean = false) {
        if (currentHost.isBlank()) return
        connect(
            host = currentHost,
            port = currentPort,
            username = _state.value.username,
            deviceName = currentDeviceName,
            modeLabel = currentModeLabel,
            targetWidth = _state.value.width,
            targetHeight = _state.value.height,
            credKey = currentCredKey,
            irohProxyPort = currentIrohPort,
            silentKeepFrame = silentKeepFrame
        )
    }

    fun hasRenderedDesktop(): Boolean = hasEverRenderedFrame && surfaceBitmap?.let { !it.isRecycled } == true

    private fun markSessionAlive() {
        lastLiveActivityMs = System.currentTimeMillis()
        clearReconnectingIfLive()
    }

    private fun clearReconnectingIfLive() {
        reconnectingDebounceTask?.cancel(false)
        reconnectingDebounceTask = null
        val cur = _state.value
        if (cur.reconnecting || cur.connecting || !cur.connected || cur.errorMessage != null) {
            _state.value = cur.copy(
                connecting = false,
                connected = true,
                reconnecting = false,
                errorMessage = null
            )
        }
    }

    /**
     * Called when DUO switches between background/foreground during Android multitasking.
     * Keeps the active RDP session seamless so returning to DUO lets the user control immediately
     * without flashing a stale "Đang tự động kết nối lại RDP..." modal or kicking them out!
     */
    fun onAppForegroundChanged(inForeground: Boolean) {
        val st = _state.value
        if (!st.active) return
        val inst = instancePtr
        if (inst != 0L) {
            inputExecutor.execute {
                runCatching { LibFreeRDP.setForeground(inst, inForeground) }
                if (inForeground) {
                    // Refresh surface & immediately clear any stale reconnecting badge if transport is alive!
                    frameDirty.set(true)
                    onFrameUpdated?.invoke()
                    val probeX = cursorRemoteX.coerceAtLeast(0)
                    val probeY = cursorRemoteY.coerceAtLeast(0)
                    val ok = runCatching {
                        LibFreeRDP.sendCursorEvent(inst, probeX, probeY, LibFreeRDP.PTRFLAGS_MOVE)
                    }.getOrDefault(false)
                    if (ok) {
                        markSessionAlive()
                    }
                }
            }
        } else if (inForeground && !manualDisconnect && !st.connecting && !st.needsAuthPrompt && currentHost.isNotBlank()) {
            // If Android froze/dropped the background socket while away, transparently recover on return
            retryConnect(silentKeepFrame = hasRenderedDesktop())
        }
    }

    fun setResolutionPreset(presetId: String, isPortrait: Boolean) {
        val clean = presetId.lowercase()
        val (longSide, shortSide, label) = when (clean) {
            "360p" -> Triple(640, 360, "360p")
            "480p" -> Triple(854, 480, "480p")
            "720p" -> Triple(1280, 720, "720p")
            "900p" -> Triple(1600, 900, "900p")
            "1080p" -> Triple(1920, 1080, "1080p")
            "2k", "1440p" -> Triple(2560, 1440, "2K")
            "4k", "2160p" -> Triple(3840, 2160, "4K")
            else -> Triple(1280, 720, "Tự động")
        }
        val targetW = if (isPortrait) shortSide else longSide
        val targetH = if (isPortrait) longSide else shortSide
        _state.value = _state.value.copy(qualityPreset = label)
        requestMonitorResize(targetW, targetH)
    }

    fun cycleResolutionPreset(isPortrait: Boolean) {
        val next = when (_state.value.qualityPreset.lowercase()) {
            "720p" -> "1080p"
            "1080p" -> "2k"
            else -> "720p"
        }
        setResolutionPreset(next, isPortrait)
    }

    fun sendMouseMoveRelative(dx: Float, dy: Float) {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val curX = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val curY = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        val nx = (curX + dx.toInt()).coerceIn(0, w - 1)
        val ny = (curY + dy.toInt()).coerceIn(0, h - 1)
        sendMouseMove(nx, ny)
    }

    fun sendMouseClickAtCurrentCursor(rightButton: Boolean = false) {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val x = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val y = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        sendMouseClick(x, y, rightButton)
    }

    fun sendMouseMiddleClickAtCurrentCursor() {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val x = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val y = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        sendMouseButton(x, y, LibFreeRDP.PTRFLAGS_MBUTTON, down = true)
        sendMouseButton(x, y, LibFreeRDP.PTRFLAGS_MBUTTON, down = false)
    }

    fun sendMouseButtonAtCurrentCursor(buttonFlag: Int, down: Boolean) {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val x = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val y = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        sendMouseButton(x, y, buttonFlag, down)
    }

    fun sendMouseWheelAtCurrentCursor(delta: Int, hDelta: Int = 0) {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val x = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val y = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        if (delta != 0) sendMouseWheel(x, y, delta)
        if (hDelta != 0) sendMouseHWheel(x, y, hDelta)
    }

    fun promptPasswordChange() {
        forcePromptOnce = true
        _state.value = _state.value.copy(
            needsAuthPrompt = true,
            authPromptHint = "Nhập tài khoản & mật khẩu đăng nhập Windows trên ${currentDeviceName}"
        )
    }

    private fun allocateBitmap(width: Int, height: Int) {
        synchronized(bitmapLock) {
            val prev = surfaceBitmap
            if (prev != null && !prev.isRecycled && prev.width == width && prev.height == height) {
                return
            }
            surfaceBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        }
    }

    fun sendMouseMove(x: Int, y: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        pendingMoveX.set(x)
        pendingMoveY.set(y)
        val intervalNs = if (draggingActive) 8_000_000L else 12_000_000L
        val nowNs = System.nanoTime()
        val elapsedNs = nowNs - lastMoveSentNs
        if (elapsedNs >= intervalNs) {
            if (moveFlushScheduled.compareAndSet(false, true)) {
                inputExecutor.execute { flushPendingMouseMove() }
            }
        } else if (moveFlushScheduled.compareAndSet(false, true)) {
            val delayMs = ((intervalNs - elapsedNs) / 1_000_000L).coerceIn(1L, 12L)
            inputExecutor.schedule({ flushPendingMouseMove() }, delayMs, TimeUnit.MILLISECONDS)
        }
    }

    private fun flushPendingMouseMove() {
        moveFlushScheduled.set(false)
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        val x = pendingMoveX.getAndSet(-1)
        val y = pendingMoveY.getAndSet(-1)
        if (x >= 0 && y >= 0) {
            lastMoveSentNs = System.nanoTime()
            val ok = runCatching { LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE) }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    /**
     * Atomically starts a left-button mouse drag (for finger text selection / window dragging):
     * 1) Moves cursor to exact start anchor (startX, startY)
     * 2) Presses Left Mouse Button down at (startX, startY)
     * 3) Immediately drags to (curX, curY) with zero 16ms throttle stall!
     */
    fun beginMouseDrag(startX: Int, startY: Int, curX: Int, curY: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        draggingActive = true
        cursorRemoteX = curX
        cursorRemoteY = curY
        dispatchFrameUpdated()
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        val downFlags = LibFreeRDP.PTRFLAGS_LBUTTON or LibFreeRDP.PTRFLAGS_DOWN
        inputExecutor.execute {
            val ok = runCatching {
                val m1 = LibFreeRDP.sendCursorEvent(inst, startX, startY, LibFreeRDP.PTRFLAGS_MOVE)
                val d = LibFreeRDP.sendCursorEvent(inst, startX, startY, downFlags)
                val m2 = if (curX != startX || curY != startY) {
                    LibFreeRDP.sendCursorEvent(inst, curX, curY, LibFreeRDP.PTRFLAGS_MOVE)
                } else false
                lastMoveSentNs = System.nanoTime()
                m1 || d || m2
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    /**
     * Native Android-style long-press word selection on Windows:
     * Sends Double-Click-and-Hold (`MOVE -> DOWN -> UP -> DOWN`) at (x, y) so Windows
     * IMMEDIATELY highlights the word under the finger while keeping Left Mouse Button held
     * down so continuing to drag smoothly expands the selection across words and lines!
     */
    fun beginWordSelectionDrag(x: Int, y: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        draggingActive = true
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        val downFlags = LibFreeRDP.PTRFLAGS_LBUTTON or LibFreeRDP.PTRFLAGS_DOWN
        val upFlags = LibFreeRDP.PTRFLAGS_LBUTTON
        inputExecutor.execute {
            val ok = runCatching {
                LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE)
                LibFreeRDP.sendCursorEvent(inst, x, y, downFlags)
                LibFreeRDP.sendCursorEvent(inst, x, y, upFlags)
                val d2 = LibFreeRDP.sendCursorEvent(inst, x, y, downFlags)
                lastMoveSentNs = System.nanoTime()
                d2
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    /**
     * Extends an active Windows text selection using Shift + Left Mouse Drag (used by the
     * Android-style right teardrop handle right after a word long-press so Windows preserves
     * the exact word-start boundary automatically!).
     */
    fun beginShiftSelectionDrag(x: Int, y: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        draggingActive = true
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        val downFlags = LibFreeRDP.PTRFLAGS_LBUTTON or LibFreeRDP.PTRFLAGS_DOWN
        inputExecutor.execute {
            val ok = runCatching {
                LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, true)
                LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE)
                val d = LibFreeRDP.sendCursorEvent(inst, x, y, downFlags)
                lastMoveSentNs = System.nanoTime()
                d
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun endShiftSelectionDrag(x: Int, y: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        draggingActive = false
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        inputExecutor.execute {
            val ok = runCatching {
                val m = LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE)
                val u = LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_LBUTTON)
                LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, false)
                lastMoveSentNs = System.nanoTime()
                m || u
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendMouseButton(x: Int, y: Int, buttonFlag: Int, down: Boolean) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        if (buttonFlag == LibFreeRDP.PTRFLAGS_LBUTTON) draggingActive = down
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        val flags = buttonFlag or (if (down) LibFreeRDP.PTRFLAGS_DOWN else 0)
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        inputExecutor.execute {
            val ok = runCatching {
                val m = LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE)
                val b = LibFreeRDP.sendCursorEvent(inst, x, y, flags)
                lastMoveSentNs = System.nanoTime()
                m || b
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendMouseLeft(x: Int, y: Int, down: Boolean) {
        sendMouseButton(x, y, LibFreeRDP.PTRFLAGS_LBUTTON, down)
    }

    fun sendMouseClick(x: Int, y: Int, rightButton: Boolean = false) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        draggingActive = false
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        val btn = if (rightButton) LibFreeRDP.PTRFLAGS_RBUTTON else LibFreeRDP.PTRFLAGS_LBUTTON
        inputExecutor.execute {
            val ok = runCatching {
                LibFreeRDP.sendCursorEvent(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE)
                val a = LibFreeRDP.sendCursorEvent(inst, x, y, btn or LibFreeRDP.PTRFLAGS_DOWN)
                val b = LibFreeRDP.sendCursorEvent(inst, x, y, btn)
                a || b
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendMouseDoubleClick(x: Int, y: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        cursorRemoteX = x
        cursorRemoteY = y
        dispatchFrameUpdated()
        val down = LibFreeRDP.PTRFLAGS_LBUTTON or LibFreeRDP.PTRFLAGS_DOWN
        val up = LibFreeRDP.PTRFLAGS_LBUTTON
        inputExecutor.execute {
            runCatching {
                LibFreeRDP.sendCursorEvent(inst, x, y, down)
                LibFreeRDP.sendCursorEvent(inst, x, y, up)
                LibFreeRDP.sendCursorEvent(inst, x, y, down)
                LibFreeRDP.sendCursorEvent(inst, x, y, up)
            }
        }
    }

    fun sendMouseWheel(x: Int, y: Int, deltaUnits: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting) || deltaUnits == 0) return
        val clamped = deltaUnits.coerceIn(-240, 240)
        val flags = if (clamped < 0) {
            LibFreeRDP.PTRFLAGS_WHEEL or LibFreeRDP.PTRFLAGS_WHEEL_NEGATIVE or ((-clamped) and 0xFF)
        } else {
            LibFreeRDP.PTRFLAGS_WHEEL or (clamped and 0xFF)
        }
        inputExecutor.execute {
            runCatching { LibFreeRDP.sendCursorEvent(inst, x, y, flags) }
        }
    }

    fun sendMouseHWheel(x: Int, y: Int, deltaUnits: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting) || deltaUnits == 0) return
        val clamped = deltaUnits.coerceIn(-240, 240)
        val flags = if (clamped < 0) {
            LibFreeRDP.PTRFLAGS_HWHEEL or LibFreeRDP.PTRFLAGS_WHEEL_NEGATIVE or ((-clamped) and 0xFF)
        } else {
            LibFreeRDP.PTRFLAGS_HWHEEL or (clamped and 0xFF)
        }
        inputExecutor.execute {
            runCatching { LibFreeRDP.sendCursorEvent(inst, x, y, flags) }
        }
    }

    fun sendCtrlWheelZoom(x: Int, y: Int, deltaUnits: Int) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting) || deltaUnits == 0) return
        val clamped = deltaUnits.coerceIn(-120, 120)
        val flags = if (clamped < 0) {
            LibFreeRDP.PTRFLAGS_WHEEL or LibFreeRDP.PTRFLAGS_WHEEL_NEGATIVE or ((-clamped) and 0xFF)
        } else {
            LibFreeRDP.PTRFLAGS_WHEEL or (clamped and 0xFF)
        }
        inputExecutor.execute {
            runCatching {
                LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, true)
                LibFreeRDP.sendCursorEvent(inst, x, y, flags)
                LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, false)
            }
        }
    }

    companion object {
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]")

        fun canonicalCredKey(raw: String): String =
            raw.trim().lowercase().replace(NON_ALNUM_REGEX, "")

        fun buildCredAliasKeys(credKey: String, deviceName: String = "", host: String = ""): List<String> {
            val out = LinkedHashSet<String>()
            fun addBoth(s: String) {
                val t = s.trim()
                if (t.isEmpty()) return
                val c = canonicalCredKey(t)
                if (c.isNotEmpty()) out.add(c)
                out.add(t)
            }
            addBoth(credKey)
            addBoth(deviceName)
            val cleanHost = host.trim().lowercase()
            if (cleanHost.isNotEmpty() && cleanHost != "127.0.0.1" && cleanHost != "localhost") {
                addBoth(cleanHost)
            }
            return out.toList()
        }

        /**
         * Decides whether FreeRDP's OnAuthenticate callback should auto-fill credentials silently
         * without interrupting the user with EmbeddedRdpAuthDialog:
         * - Attempt #1: ALWAYS auto-fills when we have a username (handles blank password & saved creds).
         * - Attempt #2: ALSO auto-fills when credentials were saved OR password is blank so FreeRDP 3.x's
         *   NLA -> TLS fallback negotiation never triggers a spurious password dialog!
         * - Attempt #3+ or explicit forcePrompt: prompts once inside DUO.
         */
        fun shouldAutoFillRdpAuth(
            attemptCount: Int,
            hasSavedCred: Boolean,
            pendingUser: String,
            pendingPass: String,
            forcePrompt: Boolean
        ): Boolean {
            if (forcePrompt || pendingUser.isBlank()) return false
            if (attemptCount <= 1) return true
            if (attemptCount == 2 && (hasSavedCred || pendingPass.isEmpty())) return true
            return false
        }

        fun isRdpAuthFailureError(errorText: String): Boolean {
            val upper = errorText.uppercase()
            return upper.contains("LOGON_FAILURE") ||
                upper.contains("AUTHENTICATION_FAILED") ||
                upper.contains("WRONG_PASSWORD") ||
                upper.contains("PASSWORD_EXPIRED") ||
                upper.contains("ACCOUNT_RESTRICTION") ||
                upper.contains("ACCOUNT_LOCKED") ||
                upper.contains("CREDSSP") ||
                upper.contains("0X00020009") ||
                upper.contains("0X00020014") ||
                upper.contains("0X00020015") ||
                upper.contains("SAI MẬT KHẨU")
        }

        // Windows Virtual-Key (VK_*) codes expected by libfreerdp-android.so's
        // Java_com_freerdp_freerdpcore_services_LibFreeRDP_freerdp_send_key_event ->
        // GetVirtualScanCodeFromVirtualKeyCode(vkCode, KBD_TYPE_IBM_ENHANCED=4)!
        const val VK_BACK = 0x08
        const val VK_TAB = 0x09
        const val VK_RETURN = 0x0D
        const val VK_ESCAPE = 0x1B
        const val VK_SPACE = 0x20
        const val VK_PRIOR = 0x21
        const val VK_NEXT = 0x22
        const val VK_END = 0x23
        const val VK_HOME = 0x24
        const val VK_LEFT = 0x25
        const val VK_UP = 0x26
        const val VK_RIGHT = 0x27
        const val VK_DOWN = 0x28
        const val VK_DELETE = 0x2E
        const val VK_A = 0x41
        const val VK_C = 0x43
        const val VK_V = 0x56
        const val VK_X = 0x58
        const val VK_Y = 0x59
        const val VK_Z = 0x5A
        const val VK_LWIN = 0x5B
        const val VK_F4 = 0x73
        const val VK_LSHIFT = 0xA0
        const val VK_LCONTROL = 0xA2
        const val VK_LMENU = 0xA4

        fun resolveWindowsVk(key: String): Int = when (key) {
            "Enter" -> VK_RETURN
            "Backspace" -> VK_BACK
            "Tab" -> VK_TAB
            "Escape" -> VK_ESCAPE
            "Space" -> VK_SPACE
            "PageUp" -> VK_PRIOR
            "PageDown" -> VK_NEXT
            "ArrowLeft" -> VK_LEFT
            "ArrowUp" -> VK_UP
            "ArrowRight" -> VK_RIGHT
            "ArrowDown" -> VK_DOWN
            "Delete" -> VK_DELETE
            "Home" -> VK_HOME
            "End" -> VK_END
            "Insert" -> 0x2D
            "PrintScreen" -> 0x2C
            "Win" -> VK_LWIN
            else -> 0
        }

        /**
         * Pure geometric classifier that distinguishes Windows' I-Beam text cursor (`IDC_IBEAM`)
         * from Arrow (`IDC_ARROW`), Hand (`IDC_HAND`), Crosshair, and Resize (`IDC_SIZENS`) cursors
         * directly from the RDP `OnPointerSet` ARGB bitmap + hotspot — zero network latency!
         */
        fun classifyPointerIsIBeam(
            pixels: IntArray,
            width: Int,
            height: Int,
            hotX: Int,
            hotY: Int
        ): Boolean {
            if (width < 8 || height < 12 || pixels.size < width * height) return false
            var minX = width
            var maxX = -1
            var minY = height
            var maxY = -1
            for (y in 0 until height) {
                val rowOff = y * width
                for (x in 0 until width) {
                    val alpha = (pixels[rowOff + x] ushr 24) and 0xFF
                    if (alpha >= 64) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) return false
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            // I-beam is tall & narrow (e.g. 7x16, 9x19, 13x28 across 100%-200% DPI)
            if (bh < 11 || bw < 4 || bh < bw * 1.45f) return false

            // 1. Hotspot MUST lie near the center of the cursor (rules out Arrow top-left & Hand top!)
            val relHotX = (hotX - minX).toFloat() / bw.toFloat()
            val relHotY = (hotY - minY).toFloat() / bh.toFloat()
            if (relHotX !in 0.22f..0.78f || relHotY !in 0.22f..0.78f) return false

            fun rowSpan(y: Int): Int {
                val rowOff = y * width
                var l = width
                var r = -1
                for (x in minX..maxX) {
                    if (((pixels[rowOff + x] ushr 24) and 0xFF) >= 64) {
                        if (x < l) l = x
                        if (x > r) r = x
                    }
                }
                return if (r >= l) (r - l + 1) else 0
            }

            fun rowCenter(y: Int): Float {
                val rowOff = y * width
                var l = width
                var r = -1
                for (x in minX..maxX) {
                    if (((pixels[rowOff + x] ushr 24) and 0xFF) >= 64) {
                        if (x < l) l = x
                        if (x > r) r = x
                    }
                }
                return if (r >= l) (l + r) / 2f else -1f
            }

            // 2. Middle 40% must be a consistently thin, centered vertical stem
            val midStart = minY + (bh * 0.30f).toInt()
            val midEnd = minY + (bh * 0.70f).toInt()
            var midSum = 0
            var midCount = 0
            var midMax = 0
            val boxCenterX = (minX + maxX) / 2f
            for (y in midStart..midEnd.coerceAtMost(maxY)) {
                val sp = rowSpan(y)
                if (sp <= 0) return false
                midSum += sp
                if (sp > midMax) midMax = sp
                midCount++
                val rc = rowCenter(y)
                if (kotlin.math.abs(rc - boxCenterX) > maxOf(2.2f, bw * 0.22f)) return false
            }
            if (midCount == 0) return false
            val midAvg = midSum.toFloat() / midCount.toFloat()
            if (midMax > maxOf(5, (bw * 0.52f).toInt())) return false

            // 3. Very top 2 rows & very bottom 2 rows have wider horizontal serifs than the middle stem
            //    (Rules out IDC_SIZENS vertical resize arrow whose row 0 and row bh-1 are pointed 1-3px tips!)
            val topEdgeSpan = maxOf(rowSpan(minY), rowSpan((minY + 1).coerceAtMost(maxY)))
            val botEdgeSpan = maxOf(rowSpan(maxY), rowSpan((maxY - 1).coerceAtLeast(minY)))
            if (topEdgeSpan < midAvg + 1.5f || botEdgeSpan < midAvg + 1.5f) return false
            if (topEdgeSpan < bw * 0.65f || botEdgeSpan < bw * 0.65f) return false

            return true
        }
    }

    private fun readLocalAndroidClipboardText(): String = runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    }.getOrDefault("")

    private fun syncAndroidClipboardIfChangedLocked(inst: Long, clip: String) {
        val recentRemoteCopy = (System.currentTimeMillis() - lastRemoteCopyWallMs) < 1200L
        if (clip.isNotEmpty() && clip != lastSyncedClipText && !recentRemoteCopy) {
            runCatching { LibFreeRDP.sendClipboardData(inst, clip) }
            lastSyncedClipText = clip
        }
    }

    /**
     * Sends a raw Windows Virtual-Key press/release directly to FreeRDP (for physical USB/BT keyboards
     * so Alt+Tab hold, Ctrl+Shift+*, Win+*, F1..F12, and all Windows shortcuts work 1:1!).
     */
    fun sendWindowsVkEvent(vk: Int, down: Boolean, syncClipboardBeforePaste: Boolean = false) {
        val inst = instancePtr
        if (inst == 0L || vk == 0 || (!_state.value.connected && !_state.value.reconnecting)) return
        val clip = if (down && syncClipboardBeforePaste) readLocalAndroidClipboardText() else ""
        inputExecutor.execute {
            val ok = runCatching {
                if (clip.isNotEmpty()) {
                    syncAndroidClipboardIfChangedLocked(inst, clip)
                }
                LibFreeRDP.sendKeyEvent(inst, vk, down)
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    /**
     * Sends a complete Windows shortcut combo (e.g., Ctrl+S, Ctrl+Shift+Esc, Win+E, Alt+F4, Ctrl+/)
     * from either the touch shortcut bar or sticky modifiers on Android!
     */
    fun sendWindowsShortcutCombo(
        vk: Int,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false
    ) {
        val inst = instancePtr
        if (inst == 0L || vk == 0 || (!_state.value.connected && !_state.value.reconnecting)) return
        if (ctrl && !alt && !meta && (vk == VK_C || vk == VK_X)) {
            lastRemoteCopyWallMs = System.currentTimeMillis()
        }
        val clip = if (ctrl && !alt && !meta && vk == VK_V) readLocalAndroidClipboardText() else ""
        inputExecutor.execute {
            val ok = runCatching {
                if (clip.isNotEmpty()) {
                    syncAndroidClipboardIfChangedLocked(inst, clip)
                }
                if (ctrl) LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, true)
                if (alt) LibFreeRDP.sendKeyEvent(inst, VK_LMENU, true)
                if (shift) LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, true)
                if (meta) LibFreeRDP.sendKeyEvent(inst, VK_LWIN, true)
                val d = LibFreeRDP.sendKeyEvent(inst, vk, true)
                val u = LibFreeRDP.sendKeyEvent(inst, vk, false)
                if (meta) LibFreeRDP.sendKeyEvent(inst, VK_LWIN, false)
                if (shift) LibFreeRDP.sendKeyEvent(inst, VK_LSHIFT, false)
                if (alt) LibFreeRDP.sendKeyEvent(inst, VK_LMENU, false)
                if (ctrl) LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, false)
                d || u
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendTextDelta(deleteBefore: Int, text: String) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        inputExecutor.execute {
            val ok = runCatching {
                var anyOk = false
                repeat(deleteBefore.coerceIn(0, 256)) {
                    val d = LibFreeRDP.sendKeyEvent(inst, VK_BACK, true)
                    val u = LibFreeRDP.sendKeyEvent(inst, VK_BACK, false)
                    if (d || u) anyOk = true
                }
                for (ch in text) {
                    if (ch == '\r') continue
                    if (ch == '\n') {
                        val d = LibFreeRDP.sendKeyEvent(inst, VK_RETURN, true)
                        val u = LibFreeRDP.sendKeyEvent(inst, VK_RETURN, false)
                        if (d || u) anyOk = true
                    } else {
                        val cp = ch.code
                        val d = LibFreeRDP.sendUnicodeKeyEvent(inst, cp, true)
                        val u = LibFreeRDP.sendUnicodeKeyEvent(inst, cp, false)
                        if (d || u) anyOk = true
                    }
                }
                anyOk
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendSpecialKey(key: String) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        inputExecutor.execute {
            val ok = runCatching {
                fun tap(vk: Int): Boolean {
                    val a = LibFreeRDP.sendKeyEvent(inst, vk, true)
                    val b = LibFreeRDP.sendKeyEvent(inst, vk, false)
                    return a || b
                }
                fun ctrlTap(vk: Int): Boolean {
                    LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, true)
                    val r = tap(vk)
                    LibFreeRDP.sendKeyEvent(inst, VK_LCONTROL, false)
                    return r
                }
                when (key) {
                    "Ctrl+C", "Copy" -> {
                        lastRemoteCopyWallMs = System.currentTimeMillis()
                        ctrlTap(VK_C)
                    }
                    "Ctrl+V", "Paste" -> {
                        val clip = readLocalAndroidClipboardText()
                        if (clip.isNotEmpty()) {
                            syncAndroidClipboardIfChangedLocked(inst, clip)
                        }
                        ctrlTap(VK_V)
                    }
                    "Ctrl+X", "Cut" -> {
                        lastRemoteCopyWallMs = System.currentTimeMillis()
                        ctrlTap(VK_X)
                    }
                    "Ctrl+A", "SelectAll" -> ctrlTap(VK_A)
                    "Ctrl+Z", "Undo" -> ctrlTap(VK_Z)
                    "Ctrl+Y", "Redo" -> ctrlTap(VK_Y)
                    "ClearAll" -> {
                        ctrlTap(VK_A)
                        tap(VK_BACK)
                    }
                    "Alt+Tab" -> {
                        LibFreeRDP.sendKeyEvent(inst, VK_LMENU, true)
                        val r = tap(VK_TAB)
                        LibFreeRDP.sendKeyEvent(inst, VK_LMENU, false)
                        r
                    }
                    "Alt+F4" -> {
                        LibFreeRDP.sendKeyEvent(inst, VK_LMENU, true)
                        val r = tap(VK_F4)
                        LibFreeRDP.sendKeyEvent(inst, VK_LMENU, false)
                        r
                    }
                    else -> {
                        val vk = resolveWindowsVk(key)
                        if (vk != 0) tap(vk) else false
                    }
                }
            }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun syncClipboardToRemote(text: String) {
        val inst = instancePtr
        if (inst == 0L || !_state.value.connected || text.isEmpty()) return
        inputExecutor.execute {
            runCatching { LibFreeRDP.sendClipboardData(inst, text) }
        }
    }

    fun requestMonitorResize(width: Int, height: Int) {
        val inst = instancePtr
        if (inst == 0L || !_state.value.connected) return
        val w = (width.coerceIn(720, 2560) and 0xFFFC)
        val h = (height.coerceIn(480, 2560) and 0xFFFC)
        inputExecutor.execute {
            runCatching { LibFreeRDP.sendMonitorLayout(inst, w, h) }
        }
    }

    fun disconnect(keepActiveUi: Boolean = false, isManual: Boolean = true) {
        if (isManual) manualDisconnect = true
        sessionGen.incrementAndGet()
        reconnectingDebounceTask?.cancel(false)
        reconnectingDebounceTask = null
        statsTask?.cancel(false)
        statsTask = null
        frameDirty.set(false)
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        moveFlushScheduled.set(false)
        pendingAuthCancelled = true
        pendingAuthLatch?.countDown()
        val oldInst = instancePtr
        instancePtr = 0L
        if (oldInst != 0L) {
            ioExecutor.execute {
                runCatching { LibFreeRDP.disconnect(oldInst) }
                runCatching { LibFreeRDP.freeInstance(oldInst) }
            }
        }
        if (!keepActiveUi) {
            hasEverRenderedFrame = false
            _state.value = EmbeddedRdpUiState(active = false)
            onSessionEnded?.invoke()
        }
    }
}
