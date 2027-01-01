package com.duo.remote.core

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowManager
import com.duo.remote.control.DuoAccessibilityService
import com.duo.remote.media.AndroidMultiDisplayManager
import com.duo.remote.media.AndroidMusicServer
import com.duo.remote.media.DuoCaptureService
import com.duo.remote.media.H264HardwareDecoder
import com.duo.remote.media.LowLatencyAudioEngine
import com.duo.remote.media.SampleAccurateAudioEngine
import com.duo.remote.media.hires.DsdHiResPlayer
import com.duo.remote.media.hires.StreamCacheManager
import com.duo.remote.network.AndroidNetTelemetry
import com.duo.remote.network.HotspotSyncState
import com.duo.remote.network.LocalHotspotManager
import com.duo.remote.network.NetMeshEngine
import com.duo.remote.network.WifiDirectManager
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class UsbConnectPromptState(
    val hostName: String,
    val hostIp: String,
    val usbSerial: String = ""
)

data class InstallerSendState(
    val active: Boolean = false,
    val completed: Boolean = false,
    val percent: Int = 0,
    val fileName: String = "",
    val method: String = "",
    val message: String = ""
)

data class PendingAndroidStreamReq(
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrateMbps: Float,
    val includeAudio: Boolean
)

data class KvmCursorOverlayState(
    val visible: Boolean,
    val nx: Float,
    val ny: Float,
    val scale: Float = 1f,
    val shape: String = "crosshair",
    val updatedAtMs: Long = System.currentTimeMillis(),
    val pressed: Boolean = false,
    val clickPulseTs: Long = 0L,
    val extendOverlay: Boolean = false
)

data class KvmButtonBindingData(
    val buttonId: String,
    val label: String,
    val action: String,
    val builtin: Boolean = false
)

data class KvmMouseSettingsState(
    val pointerSpeed: Float = 1.0f,
    val scrollSpeed: Float = 1.0f,
    val bindings: List<KvmButtonBindingData> = DEFAULT_KVM_BUTTON_BINDINGS
) {
    companion object {
        val DEFAULT_KVM_BUTTON_BINDINGS = listOf(
            KvmButtonBindingData("mouse:middle", "Nút giữa (Nhấn con lăn)", "home", true),
            KvmButtonBindingData("mouse:xbutton1", "Nút phụ 1 (Back / Hông trái)", "back", true),
            KvmButtonBindingData("mouse:xbutton2", "Nút phụ 2 (Forward / Hông phải)", "recents", true),
            KvmButtonBindingData("mouse:tilt_left", "Gạt con lăn trái (Tilt Left)", "default", true),
            KvmButtonBindingData("mouse:tilt_right", "Gạt con lăn phải (Tilt Right)", "default", true)
        )
    }
}

data class ModeLoadingOverlayState(
    val displaySlot: Int,
    val deviceName: String,
    val mode: String,
    val modeLabel: String,
    val hostName: String,
    val startedAtMs: Long = System.currentTimeMillis(),
    val fadingOut: Boolean = false
)

data class RemoteImeSignal(
    val active: Boolean = false,
    val retrigger: Boolean = false,
    val textOnly: Boolean = false,
    val hasText: Boolean = false,
    val isPassword: Boolean = false,
    val text: String = "",
    val selStart: Int = -1,
    val selEnd: Int = -1,
    val rectLeft: Float = -1f,
    val rectTop: Float = -1f,
    val rectRight: Float = -1f,
    val rectBottom: Float = -1f,
    val seq: Int = 0,
    val tsMs: Long = 0L
)

data class DuoUiState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val hostIp: String = "",
    val hostPort: Int = DuoProtocol.HUB_PORT,
    val httpBaseUrl: String = "",
    val remoteDeviceId: String = "",
    val hostName: String = "Windows PC",
    val remoteOs: String = "windows", // "windows" | "android"
    val hostWidth: Int = 1920,
    val hostHeight: Int = 1080,
    val incomingPeerConnected: Boolean = false,
    val incomingPeerName: String = "",
    val displaySlot: Int = 2,
    val transport: String = "LAN",
    val rttMs: Int = 0,
    val clockOffsetMs: Long = 0L,
    val errorMsg: String? = null,
    val streamActive: Boolean = false,
    val streamDirection: String = "win_to_android",
    val streamWidth: Int = 0,
    val streamHeight: Int = 0,
    val streamFps: Int = 0,
    val streamBitrateMbps: Float = 0f,
    val liveAudioDirection: String = "off",
    val currentTrack: TrackInfo? = null,
    val musicPlaying: Boolean = false,
    val musicPositionMs: Int = 0,
    val musicDurationMs: Int = 0,
    val musicAudioLevel: Float = 0f,
    val musicVolume: Float = 0.85f,
    val sourceVolumeLevel: Int = 80,
    val sourceVolumeMuted: Boolean = false,
    val localSystemVolumePct: Int = 80,
    val musicCacheProgress: Int = 0,
    val musicCachedMb: Float = 0f,
    val musicSyncDriftMs: Long = 0L,
    val musicSyncErrorUs: Long = 0L,
    val ptpRttUs: Long = 0L,
    val musicClockSkewPpm: Int = 0,
    val musicSyncLagSkipped: Boolean = false,
    val musicSyncLagReason: String = "",
    val actingAsAudioSyncHost: Boolean = false,
    val audioSyncHostName: String = "",
    val netMeshActive: Boolean = false,
    val netTelemetry: AndroidNetTelemetry? = null,
    val projectMode: String = "source_only",
    val projectDirection: String = "win_to_android",
    val screenBlanked: Boolean = false,
    val speakerPositionRole: String = "",
    val isActingAsHost: Boolean = false,
    val activeHostControlPeerId: String? = null
)

class DuoClient(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeInternetToken: String = ""

    private val okHttp = OkHttpClient.Builder()
        .socketFactory(TcpNoDelaySocketFactory())
        .addInterceptor { chain ->
            val tok = activeInternetToken
            val req = if (tok.isNotEmpty()) {
                chain.request().newBuilder().header("X-Duo-Internet-Token", tok).build()
            } else chain.request()
            chain.proceed(req)
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .pingInterval(0, TimeUnit.MILLISECONDS)
        .build()

    private val fileHttp = OkHttpClient.Builder()
        .socketFactory(TcpNoDelaySocketFactory())
        .addInterceptor { chain ->
            val tok = activeInternetToken
            val req = if (tok.isNotEmpty()) {
                chain.request().newBuilder().header("X-Duo-Internet-Token", tok).build()
            } else chain.request()
            chain.proceed(req)
        }
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()

    private val internetPrefs by lazy {
        context.getSharedPreferences("duo_internet_remote_prefs", Context.MODE_PRIVATE)
    }
    private val _savedInternetPeers = MutableStateFlow<List<com.duo.remote.network.SavedInternetPeer>>(emptyList())
    val savedInternetPeers: StateFlow<List<com.duo.remote.network.SavedInternetPeer>> = _savedInternetPeers.asStateFlow()
    private val _internetResolving = MutableStateFlow(false)
    val internetResolving: StateFlow<Boolean> = _internetResolving.asStateFlow()
    private val _internetError = MutableStateFlow<String?>(null)
    val internetError: StateFlow<String?> = _internetError.asStateFlow()
    private val _rdpStatusMessage = MutableStateFlow<String?>(null)
    val rdpStatusMessage: StateFlow<String?> = _rdpStatusMessage.asStateFlow()
    private val _rdpNeedsViewerPrompt = MutableStateFlow<com.duo.remote.network.AndroidRdpLaunchResult.NeedsViewerApp?>(null)
    val rdpNeedsViewerPrompt: StateFlow<com.duo.remote.network.AndroidRdpLaunchResult.NeedsViewerApp?> = _rdpNeedsViewerPrompt.asStateFlow()
    private val rdpTunnelProxy by lazy { com.duo.remote.network.AndroidRdpTunnelProxy(okHttp) }
    val embeddedRdpSession by lazy {
        com.duo.remote.network.DuoEmbeddedRdpSession(context).apply {
            onCredentialsVerified = {
                scope.launch { pushAccountSettingsFromUi() }
            }
        }
    }
    val embeddedRdpState: StateFlow<com.duo.remote.network.EmbeddedRdpUiState>
        get() = embeddedRdpSession.state
    @Volatile private var activeIrohRdpPort: Int = -1
    @Volatile private var activeIrohRdpHubPort: Int = -1
    @Volatile private var activeIrohHubPort: Int = -1
    @Volatile private var applyingRemoteAccountSettings = false

    fun disconnectEmbeddedRdp() {
        embeddedRdpSession.disconnect(keepActiveUi = false)
        rdpTunnelProxy.stop()
        val p = activeIrohRdpPort
        activeIrohRdpPort = -1
        if (p > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(p)
        val hp = activeIrohRdpHubPort
        activeIrohRdpHubPort = -1
        if (hp > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(hp)
    }

    private suspend fun tryStartIrohProxy(irohAddr: String, token: String, target: String): Int {
        if (irohAddr.isBlank() || token.isBlank() || !com.duo.remote.network.DuoIrohBridge.isAvailable()) {
            return -1
        }
        return withContext(Dispatchers.IO) {
            com.duo.remote.network.DuoIrohBridge.startProxy(irohAddr, token, target)
        }
    }

    private suspend fun launchEmbeddedOrFallbackRdp(
        endpoint: String,
        rdpUser: String,
        deviceName: String,
        modeLabel: String,
        credKey: String,
        irohProxyPort: Int = -1,
        imeHubBaseUrl: String = "",
        imeHubToken: String = "",
        irohAddrForHub: String = "",
        irohTokenForHub: String = ""
    ) {
        val lastColon = endpoint.lastIndexOf(':')
        val host = if (lastColon > 0) endpoint.substring(0, lastColon) else endpoint
        val port = if (lastColon > 0) endpoint.substring(lastColon + 1).toIntOrNull() ?: 3389 else 3389

        if (embeddedRdpSession.isAvailable()) {
            // Smart default resolution:
            // - Over 4G/Internet P2P QUIC (127.0.0.1 proxy): 1280x720 (2.25x faster H.264 decode & lower bandwidth!)
            // - Over Direct LAN/VPN: 1600x900 (crisp & smooth, 1-tap switchable up to 1080p live in HUD!)
            val isRemoteTunnel = host == "127.0.0.1" || host == "localhost"
            val targetW = if (isRemoteTunnel) 1280 else 1600
            val targetH = if (isRemoteTunnel) 720 else 900
            val hubBaseForIme = when {
                imeHubBaseUrl.startsWith("http") -> imeHubBaseUrl
                !isRemoteTunnel && host.isNotBlank() -> "http://$host:${DuoProtocol.HUB_PORT}"
                _state.value.httpBaseUrl.startsWith("http") -> _state.value.httpBaseUrl
                else -> ""
            }
            embeddedRdpSession.setHubImeBaseUrl(hubBaseForIme, imeHubToken)
            // When RDP runs over 4G/Internet Iroh P2P QUIC, open a companion Iroh "hub" proxy in
            // parallel so `/api/ime-focus` works smoothly for Input Assist & 2-way keyboard sync!
            if (isRemoteTunnel && irohAddrForHub.isNotBlank() && irohTokenForHub.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    val hubPort = tryStartIrohProxy(irohAddrForHub, irohTokenForHub, "hub")
                    if (hubPort > 0 && embeddedRdpSession.state.value.active) {
                        val oldHp = activeIrohRdpHubPort
                        activeIrohRdpHubPort = hubPort
                        if (oldHp > 0 && oldHp != hubPort) {
                            com.duo.remote.network.DuoIrohBridge.stopProxy(oldHp)
                        }
                        embeddedRdpSession.setHubImeBaseUrl("http://127.0.0.1:$hubPort", irohTokenForHub)
                    } else if (hubPort > 0) {
                        com.duo.remote.network.DuoIrohBridge.stopProxy(hubPort)
                    }
                }
            }
            embeddedRdpSession.connect(
                host = host,
                port = port,
                username = rdpUser,
                deviceName = deviceName,
                modeLabel = modeLabel,
                targetWidth = targetW,
                targetHeight = targetH,
                credKey = credKey,
                irohProxyPort = irohProxyPort
            )
            _rdpStatusMessage.value = "Đang điều khiển Windows RDP trực tiếp trong DUO ($modeLabel)"
            return
        }

        // Graceful fallback ONLY if running on an unsupported CPU ABI
        val launched = withContext(Dispatchers.Main) {
            rdpTunnelProxy.launchSystemRdpViewer(context, endpoint, rdpUser)
        }
        if (launched) {
            _rdpStatusMessage.value = "Đã mở Windows RDP tới $deviceName qua $modeLabel" +
                if (rdpUser.isNotBlank()) " · User: $rdpUser" else ""
        } else {
            _rdpNeedsViewerPrompt.value = com.duo.remote.network.AndroidRdpLaunchResult.NeedsViewerApp(
                mode = modeLabel,
                endpoint = endpoint,
                rdpUser = rdpUser,
                deviceName = deviceName
            )
            _rdpStatusMessage.value = "Cầu nối RDP ($modeLabel) đã sẵn sàng tại $endpoint"
        }
    }

    private val _syncedThemeMode = MutableStateFlow<String?>(null)
    val syncedThemeMode: StateFlow<String?> = _syncedThemeMode.asStateFlow()

    private val _syncedUiMode = MutableStateFlow<String?>(null)
    val syncedUiMode: StateFlow<String?> = _syncedUiMode.asStateFlow()

    private val _syncedSpatialOpacity = MutableStateFlow<Int?>(null)
    val syncedSpatialOpacity: StateFlow<Int?> = _syncedSpatialOpacity.asStateFlow()

    private val _smartConnectingKey = MutableStateFlow<String?>(null)
    val smartConnectingKey: StateFlow<String?> = _smartConnectingKey.asStateFlow()

    private val _smartBulkBusy = MutableStateFlow(false)
    val smartBulkBusy: StateFlow<Boolean> = _smartBulkBusy.asStateFlow()

    private val _smartStatusHint = MutableStateFlow("")
    val smartStatusHint: StateFlow<String> = _smartStatusHint.asStateFlow()

    @Volatile private var lastHubBulkAction: String? = null // "connect" | "disconnect"
    @Volatile private var pendingSmartAction: Pair<String, () -> Unit>? = null // ("control"|"extend", onOpenDisplay)
    @Volatile private var localAndroidIrohAddr: String = ""
    @Volatile private var irohHostStarting: Boolean = false
    private val androidInternetToken: String by lazy {
        val sp = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        sp.getString("duo_android_internet_token", null)?.takeIf { it.length >= 16 } ?: run {
            val fresh = UUID.randomUUID().toString().replace("-", "")
            sp.edit().putString("duo_android_internet_token", fresh).apply()
            fresh
        }
    }

    private fun ensureAndroidIrohHostStarted() {
        if (!com.duo.remote.network.DuoIrohBridge.isAvailable()) return
        if (irohHostStarting) return
        irohHostStarting = true
        scope.launch(Dispatchers.IO) {
            try {
                runCatching { peerHubServer.start() }
                val addr = com.duo.remote.network.DuoIrohBridge.startHost(
                    DuoProtocol.ANDROID_HUB_PORT,
                    androidInternetToken
                )
                if (addr.isNotBlank()) {
                    localAndroidIrohAddr = addr
                    accountSyncManager.publishPresenceNow()
                }
            } finally {
                irohHostStarting = false
            }
        }
    }

    val accountSyncManager: com.duo.remote.network.AndroidAccountSyncManager by lazy {
        com.duo.remote.network.AndroidAccountSyncManager(
            context = context,
            baseOkHttp = okHttp,
            presenceProvider = {
                val (w, h) = getDeviceResolution()
                val liveIroh = com.duo.remote.network.DuoIrohBridge.getHostAddr().ifBlank { localAndroidIrohAddr }
                if (liveIroh.isNotBlank()) localAndroidIrohAddr = liveIroh
                com.duo.remote.network.LocalAccountPresence(
                    deviceKey = stablePeerId,
                    deviceId = stablePeerId,
                    hardwareSerial = persistedHardwareSerial,
                    deviceName = Build.MODEL?.ifBlank { "Android" } ?: "Android",
                    lanIp = DuoInstallerPush.getLocalIpv4(),
                    port = DuoProtocol.ANDROID_HUB_PORT,
                    screenWidth = w,
                    screenHeight = h,
                    irohAddr = liveIroh,
                    internetToken = if (liveIroh.isNotBlank()) androidInternetToken else ""
                )
            }
        ).apply {
            onRemoteSettingsReceived = { remote ->
                applyIncomingAccountSettings(remote)
            }
            onRemoteWakeReceived = {
                wakeAndroidScreen()
                ensureAndroidIrohHostStarted()
            }
        }
    }

    val accountSyncState: StateFlow<com.duo.remote.network.AndroidAccountSyncSnapshot>
        get() = accountSyncManager.snapshot

    init {
        loadSavedInternetPeers()
        scope.launch {
            delay(400L)
            accountSyncManager.start()
            val snap = accountSyncManager.snapshot.value
            snap.settings?.savedRdpCreds?.takeIf { it.isNotEmpty() }?.let { creds ->
                embeddedRdpSession.importSyncedCredentials(
                    creds.map { c ->
                        com.duo.remote.network.DuoEmbeddedRdpSession.SavedRdpCredential(
                            credKey = c.credKey,
                            deviceName = c.deviceName,
                            username = c.username,
                            password = c.password,
                            updatedAt = c.updatedAt
                        )
                    }
                )
            }
            if (snap.signedIn) {
                ensureAndroidIrohHostStarted()
            }
        }
    }

    private fun applyIncomingAccountSettings(remote: com.duo.remote.network.SyncedAccountSettings) {
        applyingRemoteAccountSettings = true
        try {
            val duoPrefs = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
            if (remote.themeMode == "dark" || remote.themeMode == "light") {
                duoPrefs.edit().putString("theme_mode", remote.themeMode).apply()
                _syncedThemeMode.value = remote.themeMode
            }
            if (remote.uiMode == "minimal" || remote.uiMode == "advanced") {
                duoPrefs.edit().putString("ui_mode", remote.uiMode).apply()
                _syncedUiMode.value = remote.uiMode
            }
            if (!remote.language.isNullOrBlank()) {
                prefsStore.setLangPref(remote.language)
            }
            if (remote.showBatteryOverlay != null) {
                prefsStore.setShowBatteryOverlay(remote.showBatteryOverlay)
            }
            if (remote.spatialCardOpacity != null) {
                val pct = remote.spatialCardOpacity.coerceIn(0, 100)
                duoPrefs.edit().putInt("spatial_card_transparency_pct", pct).apply()
                val curSpatial = com.duo.remote.media.SpatialAudioStore.load(context)
                com.duo.remote.media.SpatialAudioStore.save(
                    context,
                    curSpatial.copy(speakerCardTransparencyPct = pct)
                )
                _syncedSpatialOpacity.value = pct
            }
            if (remote.kvmPointerSpeed != null || remote.kvmScrollSpeed != null) {
                val cur = _kvmMouseSettings.value
                val nextPtr = (remote.kvmPointerSpeed ?: cur.pointerSpeed).coerceIn(0.3f, 3.0f)
                val nextScr = (remote.kvmScrollSpeed ?: cur.scrollSpeed).coerceIn(0.3f, 3.0f)
                val updated = cur.copy(pointerSpeed = nextPtr, scrollSpeed = nextScr)
                _kvmMouseSpeed.value = nextPtr
                _kvmMouseSettings.value = updated
                duoPrefs.edit()
                    .putFloat("kvm_mouse_speed", nextPtr)
                    .putFloat("kvm_scroll_speed", nextScr)
                    .apply()
            }
            if (!remote.savedInternetPeers.isNullOrEmpty()) {
                val byId = LinkedHashMap<String, com.duo.remote.network.SavedInternetPeer>()
                for (item in (_savedInternetPeers.value + remote.savedInternetPeers)) {
                    val key = com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(item.deviceId)
                        .ifEmpty { item.deviceId }
                    val prev = byId[key]
                    if (prev == null || item.savedAt >= prev.savedAt) {
                        byId[key] = item
                    }
                }
                val merged = byId.values.sortedByDescending { it.savedAt }.take(12)
                persistSavedInternetPeers(merged, pushToAccount = false)
            }
            remote.savedRdpCreds?.takeIf { it.isNotEmpty() }?.let { creds ->
                embeddedRdpSession.importSyncedCredentials(
                    creds.map { c ->
                        com.duo.remote.network.DuoEmbeddedRdpSession.SavedRdpCredential(
                            credKey = c.credKey,
                            deviceName = c.deviceName,
                            username = c.username,
                            password = c.password,
                            updatedAt = c.updatedAt
                        )
                    }
                )
            }
            DuoLogger.info("account-sync", "Applied synced settings from ${remote.updatedBy}")
        } finally {
            scope.launch {
                delay(800L)
                applyingRemoteAccountSettings = false
            }
        }
    }

    fun signInAccount(type: String, identifier: String, syncPassword: String): Pair<Boolean, String?> {
        val res = accountSyncManager.signIn(type, identifier, syncPassword)
        if (res.first) {
            ensureAndroidIrohHostStarted()
            pushAccountSettingsFromUi()
        }
        return res
    }

    fun signOutAccount() {
        accountSyncManager.signOut()
        com.duo.remote.network.DuoIrohBridge.stopHost()
        localAndroidIrohAddr = ""
    }

    fun syncAccountNow() {
        ensureAndroidIrohHostStarted()
        pushAccountSettingsFromUi()
        accountSyncManager.triggerSyncNow()
    }

    fun pushAccountSettingsFromUi(
        themeMode: String? = null,
        uiMode: String? = null,
        language: String? = null,
        showBatteryOverlay: Boolean? = null,
        spatialCardOpacity: Int? = null
    ) {
        if (applyingRemoteAccountSettings) return
        if (!accountSyncManager.snapshot.value.signedIn) return
        val duoPrefs = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        val curTheme = themeMode ?: duoPrefs.getString("theme_mode", "light") ?: "light"
        val curUiMode = uiMode ?: duoPrefs.getString("ui_mode", "minimal") ?: "minimal"
        val curLang = language ?: prefsStore.langPref.value
        val curBatt = showBatteryOverlay ?: prefsStore.showBatteryOverlay.value
        val curOpacity = spatialCardOpacity ?: duoPrefs.getInt("spatial_card_transparency_pct", 50).coerceIn(0, 100)
        val kvm = _kvmMouseSettings.value
        val rdpCreds = embeddedRdpSession.exportSavedCredentials().map { c ->
            com.duo.remote.network.SyncedRdpCred(
                credKey = c.credKey,
                deviceName = c.deviceName,
                username = c.username,
                password = c.password,
                updatedAt = c.updatedAt
            )
        }
        accountSyncManager.pushLocalSettings(
            com.duo.remote.network.SyncedAccountSettings(
                themeMode = if (curTheme == "dark") "dark" else "light",
                uiMode = if (curUiMode == "advanced") "advanced" else "minimal",
                language = curLang,
                showBatteryOverlay = curBatt,
                spatialCardOpacity = curOpacity,
                kvmPointerSpeed = kvm.pointerSpeed,
                kvmScrollSpeed = kvm.scrollSpeed,
                savedInternetPeers = _savedInternetPeers.value,
                savedRdpCreds = rdpCreds.takeIf { it.isNotEmpty() }
            )
        )
    }

    fun connectAccountDeviceRdp(dev: com.duo.remote.network.SyncedAccountDevice) {
        if (dev.deviceId.isNotBlank() && dev.internetPassword.isNotBlank() && dev.irohAddr.isBlank() && dev.tunnelUrl.isBlank()) {
            connectWindowsRdpByCode(dev.deviceId, dev.internetPassword, remember = true)
            return
        }
        if (_internetResolving.value) return
        _internetResolving.value = true
        _internetError.value = null
        _rdpStatusMessage.value = null
        _rdpNeedsViewerPrompt.value = null
        scope.launch {
            try {
                if (!dev.rdpEnabled) {
                    if (dev.deviceId.isNotBlank() && dev.internetPassword.isNotBlank()) {
                        _internetResolving.value = false
                        connectWindowsRdpByCode(dev.deviceId, dev.internetPassword, remember = true)
                        return@launch
                    }
                    _internetError.value = "${dev.deviceName} chưa bật Windows Remote Desktop. Hãy dùng nút DUO 4G hoặc LAN."
                    return@launch
                }
                val directHit = rdpTunnelProxy.probeDirectCandidate(dev.directHosts)
                val endpoint: String
                val mode: String
                var finalRdpUser = dev.rdpUser
                var finalIrohAddr = dev.irohAddr
                var finalTunnelUrl = dev.tunnelUrl
                var finalToken = dev.internetToken
                if (directHit != null) {
                    endpoint = "${directHit.host}:${directHit.port}"
                    mode = if (directHit.kind == "vpn") "direct_vpn" else "direct_lan"
                } else {
                    var activeIrohAddr = dev.irohAddr
                    var activeTunnelUrl = dev.tunnelUrl
                    var activeToken = dev.internetToken

                    // 1. Prefer Iroh 1.7.0 P2P QUIC (UDP Hole Punching + UPnP/IGD + n0 Relay — zero zombie tunnel!)
                    var irohPort = tryStartIrohProxy(activeIrohAddr, activeToken, "rdp")
                    if (irohPort <= 0 && dev.deviceId.isNotBlank() && dev.internetPassword.isNotBlank()) {
                        // Refresh live Iroh & Tunnel endpoints via MQTT rendezvous
                        when (val fresh = com.duo.remote.network.InternetRemoteResolver.resolve(okHttp, dev.deviceId, dev.internetPassword)) {
                            is com.duo.remote.network.InternetResolveResult.Success -> {
                                activeIrohAddr = fresh.irohAddr
                                activeTunnelUrl = fresh.url
                                activeToken = fresh.token
                                if (fresh.rdpUser.isNotBlank()) finalRdpUser = fresh.rdpUser
                                if (activeIrohAddr.isNotBlank()) {
                                    irohPort = tryStartIrohProxy(activeIrohAddr, activeToken, "rdp")
                                }
                            }
                            else -> {}
                        }
                    }
                    finalIrohAddr = activeIrohAddr
                    finalTunnelUrl = activeTunnelUrl
                    finalToken = activeToken

                    if (irohPort > 0) {
                        if (activeIrohRdpPort > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(activeIrohRdpPort)
                        activeIrohRdpPort = irohPort
                        DuoBackgroundService.syncState(
                            context,
                            true,
                            "Iroh P2P QUIC Remote Desktop tới ${dev.deviceName}"
                        )
                        endpoint = "127.0.0.1:$irohPort"
                        mode = "iroh_p2p"
                    } else if (activeTunnelUrl.isNotBlank() && activeToken.isNotBlank()) {
                        DuoBackgroundService.syncState(
                            context,
                            true,
                            "Cầu nối Windows Remote Desktop (RDP) tới ${dev.deviceName}"
                        )
                        val localPort = rdpTunnelProxy.startLoopbackBridge(activeTunnelUrl, activeToken)
                        endpoint = "127.0.0.1:$localPort"
                        mode = "tunnel_tls"
                    } else {
                        _internetError.value = "${dev.deviceName} chưa có địa chỉ RDP khả dụng."
                        return@launch
                    }
                }

                val modeLabel = when (mode) {
                    "direct_vpn" -> "Direct VPN (TCP+UDP)"
                    "direct_lan" -> "Direct LAN (TCP+UDP)"
                    "iroh_p2p" -> "Iroh P2P QUIC (4G/Internet)"
                    else -> "Kênh mã hóa 4G/Internet"
                }
                launchEmbeddedOrFallbackRdp(
                    endpoint = endpoint,
                    rdpUser = finalRdpUser,
                    deviceName = dev.deviceName,
                    modeLabel = modeLabel,
                    credKey = dev.deviceId.ifBlank { dev.deviceName },
                    irohProxyPort = if (mode == "iroh_p2p") activeIrohRdpPort else -1,
                    imeHubBaseUrl = if (mode == "tunnel_tls" || mode == "iroh_p2p") finalTunnelUrl else "",
                    imeHubToken = finalToken,
                    irohAddrForHub = if (mode == "iroh_p2p") finalIrohAddr else "",
                    irohTokenForHub = if (mode == "iroh_p2p") finalToken else ""
                )
            } finally {
                _internetResolving.value = false
            }
        }
    }

    fun wakeSuperDeviceNode(node: SuperDeviceNode) {
        // Always wake the target device immediately in parallel whenever the user taps it!
        node.hostClient?.let { hc ->
            peerHubServer.sendWakeToPeer(hc.peerId)
        }
        if (node.isActiveHostConnection && _state.value.connected) {
            sendControl(JSONObject().put("type", "wake_device"))
        }
        node.accountDevice?.let { acct ->
            accountSyncManager.sendWakeCommand(acct.deviceKey)
        }
        val dh = node.discoveredHost
        if (dh != null) {
            wakeWindowsHost(dh, pushInstaller = false)
        } else if (node.lanIp.isNotBlank() && node.lanIp != "127.0.0.1") {
            wakeWindowsHost(
                DiscoveredHost(
                    name = node.name,
                    ip = node.lanIp,
                    port = node.lanPort,
                    screenWidth = 1080,
                    screenHeight = 1920,
                    lastSeenMs = System.currentTimeMillis(),
                    os = node.os,
                    peerId = node.canonicalPeerId
                ),
                pushInstaller = false
            )
        }
    }

    fun connectAccountDeviceDuo(dev: com.duo.remote.network.SyncedAccountDevice) {
        // Wake target device immediately via E2EE MQTT so sleeping Android/Windows opens its hub + Iroh listener!
        accountSyncManager.sendWakeCommand(dev.deviceKey)
        scope.launch {
            var activeDev = dev
            if (activeDev.irohAddr.isBlank() && activeDev.tunnelUrl.isBlank()) {
                // Ask peer to republish its fresh Iroh P2P address after waking up
                accountSyncManager.triggerSyncNow()
                repeat(10) {
                    delay(350L)
                    val refreshed = accountSyncManager.snapshot.value.devices.firstOrNull {
                        it.deviceKey == dev.deviceKey || (dev.deviceId.isNotBlank() && it.deviceId == dev.deviceId)
                    }
                    if (refreshed != null && (refreshed.irohAddr.isNotBlank() || refreshed.tunnelUrl.isNotBlank())) {
                        activeDev = refreshed
                        return@repeat
                    }
                }
            }

            if (activeDev.irohAddr.isNotBlank() && activeDev.internetToken.isNotBlank() && com.duo.remote.network.DuoIrohBridge.isAvailable()) {
                val irohPort = tryStartIrohProxy(activeDev.irohAddr, activeDev.internetToken, "hub")
                if (irohPort > 0) {
                    if (activeIrohHubPort > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(activeIrohHubPort)
                    activeIrohHubPort = irohPort
                    // Fire immediate HTTP /api/wake over the freshly established P2P QUIC tunnel!
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val req = Request.Builder()
                                .url("http://127.0.0.1:$irohPort/api/wake")
                                .post("{}".toRequestBody("application/json".toMediaType()))
                                .build()
                            okHttp.newBuilder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
                                .newCall(req).execute().close()
                        }
                    }
                    connectDirectUrl(
                        rawUrl = "http://127.0.0.1:$irohPort",
                        internetToken = activeDev.internetToken,
                        remoteDeviceId = activeDev.deviceId,
                        remoteHostName = activeDev.deviceName
                    )
                    return@launch
                }
            }

            if (activeDev.tunnelUrl.isNotBlank() && activeDev.internetToken.isNotBlank()) {
                connectDirectUrl(
                    rawUrl = activeDev.tunnelUrl,
                    internetToken = activeDev.internetToken,
                    remoteDeviceId = activeDev.deviceId,
                    remoteHostName = activeDev.deviceName
                )
                return@launch
            }

            if (activeDev.deviceId.isNotBlank() && activeDev.internetPassword.isNotBlank()) {
                connectInternetRemote(activeDev.deviceId, activeDev.internetPassword, remember = true)
                return@launch
            }

            // Last resort: check if target is actually reachable on LAN
            val lanPort = activeDev.port.takeIf { it > 0 }
                ?: if (activeDev.os == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT
            val lanOk = if (activeDev.lanIp.isNotBlank() && activeDev.lanIp != "127.0.0.1") {
                withContext(Dispatchers.IO) {
                    runCatching {
                        java.net.Socket().use { s ->
                            s.connect(java.net.InetSocketAddress(activeDev.lanIp, lanPort), 600)
                            true
                        }
                    }.getOrDefault(false)
                }
            } else false

            if (lanOk) {
                connect(activeDev.lanIp, lanPort)
            } else {
                pendingSmartAction = null
                _internetError.value = "${activeDev.deviceName} khác mạng và chưa mở cầu nối P2P Iroh — hãy cập nhật DUO mới nhất trên ${activeDev.deviceName}."
            }
        }
    }

    /** Switches live remote control protocol between DUO H.264 and Windows Embedded RDP in 1 tap! */
    fun switchControlProtocol(targetProtocol: String, onOpenDisplay: () -> Unit = {}) {
        val proto = targetProtocol.lowercase()
        val activeAcct = findCurrentRemoteAccountDevice()
        if (proto == "rdp") {
            if (embeddedRdpState.value.active) return
            val targetWin = activeAcct?.takeIf { it.os.equals("windows", ignoreCase = true) }
            if (targetWin != null) {
                stopAllStreams(notifyHost = false)
                connectAccountDeviceRdp(targetWin)
            } else if (_state.value.remoteOs.equals("windows", ignoreCase = true) && _state.value.hostIp.isNotBlank()) {
                val lanIp = _state.value.hostIp
                val hostName = _state.value.hostName
                val savedBase = _state.value.httpBaseUrl.ifBlank { "http://$lanIp:${DuoProtocol.HUB_PORT}" }
                stopAllStreams(notifyHost = false)
                embeddedRdpSession.setHubImeBaseUrl(savedBase, activeInternetToken)
                embeddedRdpSession.connect(
                    host = lanIp,
                    port = 3389,
                    username = "",
                    deviceName = hostName,
                    modeLabel = "Direct LAN RDP",
                    targetWidth = 1280,
                    targetHeight = 720,
                    credKey = hostName
                )
            } else {
                _internetError.value = "Chỉ thiết bị Windows hỗ trợ chuyển sang giao thức RDP."
            }
        } else {
            if (!embeddedRdpState.value.active) return
            val rdpName = embeddedRdpState.value.deviceName
            disconnectEmbeddedRdp()
            val targetWin = activeAcct ?: accountSyncManager.snapshot.value.devices.firstOrNull {
                it.deviceName.equals(rdpName, ignoreCase = true)
            }
            if (targetWin != null) {
                pendingSmartAction = "control" to onOpenDisplay
                connectAccountDeviceDuo(targetWin)
            } else if (_state.value.connected) {
                startControlWindows()
                onOpenDisplay()
            }
        }
    }

    private fun findCurrentRemoteAccountDevice(): com.duo.remote.network.SyncedAccountDevice? {
        val devs = accountSyncManager.snapshot.value.devices
        val st = _state.value
        val rdp = embeddedRdpState.value
        val matchId = st.remoteDeviceId
        val matchName = if (rdp.active) rdp.deviceName else st.hostName
        return devs.firstOrNull { d ->
            !d.isSelf && (
                (matchId.isNotBlank() && (d.deviceKey == matchId || d.deviceId == matchId)) ||
                    (st.hostIp.isNotBlank() && st.hostIp != "127.0.0.1" && d.lanIp == st.hostIp) ||
                    (matchName.isNotBlank() && d.deviceName.equals(matchName, ignoreCase = true))
                )
        }
    }

    fun connectAccountDeviceLan(dev: com.duo.remote.network.SyncedAccountDevice) {
        if (dev.lanIp.isNotBlank()) {
            connect(dev.lanIp, dev.port.takeIf { it > 0 } ?: DuoProtocol.HUB_PORT)
        }
    }

    /**
     * Zero-question 1-tap / drag-to-center Smart Auto-Connect for Android Super Device UI:
     * Automatically selects the fastest, smoothest & most stable path:
     *   USB 0ms -> LAN / Hotspot direct (<5ms) -> Direct VPN -> Embedded Windows RDP (Iroh P2P QUIC) -> DUO H.264 (Iroh / Tunnel).
     */
    fun smartConnectDevice(
        node: SuperDeviceNode,
        action: String = "control",
        onOpenDisplay: () -> Unit
    ) {
        if (_smartConnectingKey.value != null) return
        _smartConnectingKey.value = node.key
        _smartStatusHint.value = "Đang kết nối ${node.name}..."
        _internetError.value = null

        scope.launch {
            try {
                // Always wake the clicked secondary device immediately so sleeping screens turn on right away!
                wakeSuperDeviceNode(node)

                // 1. Already connected Host Client (this Android is Host)
                if (node.hostClient != null) {
                    if (action == "extend") {
                        setHostClientMode(node.hostClient.peerId, "extend")
                    } else {
                        controlHostClient(node.hostClient.peerId)
                        withContext(Dispatchers.Main) { onOpenDisplay() }
                    }
                    return@launch
                }

                // 2. Already connected to THIS exact Host (USB or LAN)
                if (node.isActiveHostConnection && _state.value.connected) {
                    if (action == "extend") {
                        requestProjectMode("extend", "win_to_android")
                    } else {
                        if (!_state.value.streamActive) startControlWindows()
                    }
                    withContext(Dispatchers.Main) { onOpenDisplay() }
                    return@launch
                }

                // 3. Local USB / LAN / Hotspot discovered device (fastest possible local path!)
                val dh = node.discoveredHost
                if (dh != null && (node.route == SmartRouteKind.USB || dh.online)) {
                    pendingSmartAction = action to onOpenDisplay
                    connect(dh.ip, dh.port.takeIf { it > 0 } ?: DuoProtocol.HUB_PORT)
                    delay(9000L)
                    if (pendingSmartAction != null) pendingSmartAction = null
                    return@launch
                }

                // 4. Account-Synced device: probe local LAN Hub first (380ms) before falling back to Internet RDP/DUO!
                val acct = node.accountDevice
                if (acct != null) {
                    val lanPort = acct.port.takeIf { it > 0 }
                        ?: if (acct.os == "windows") DuoProtocol.HUB_PORT else DuoProtocol.ANDROID_HUB_PORT
                    val lanReachable = if (acct.lanIp.isNotBlank() && acct.lanIp != "127.0.0.1") {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                java.net.Socket().use { s ->
                                    s.connect(java.net.InetSocketAddress(acct.lanIp, lanPort), 380)
                                    true
                                }
                            }.getOrDefault(false)
                        }
                    } else {
                        false
                    }

                    if (lanReachable) {
                        DuoLogger.info("network", "SmartConnect -> Local LAN fast path for ${acct.deviceName} (${acct.lanIp}:$lanPort)")
                        pendingSmartAction = action to onOpenDisplay
                        connect(acct.lanIp, lanPort)
                        delay(9000L)
                        if (pendingSmartAction != null) pendingSmartAction = null
                        return@launch
                    }

                    // Not on local LAN (4G/5G / different Wi-Fi):
                    // For Windows with RDP enabled -> Embedded FreeRDP over Iroh P2P QUIC (crispest & lowest bandwidth!)
                    if (acct.os.equals("windows", ignoreCase = true) && acct.rdpEnabled && action == "control") {
                        DuoLogger.info("network", "SmartConnect -> Remote Windows Embedded RDP (Iroh P2P QUIC) for ${acct.deviceName}")
                        connectAccountDeviceRdp(acct)
                        delay(1500L)
                        return@launch
                    }

                    // Otherwise (remote Android or non-RDP Windows) -> DUO H.264 over Iroh P2P QUIC / Tunnel
                    DuoLogger.info("network", "SmartConnect -> Remote DUO H.264 (Iroh P2P QUIC) for ${acct.deviceName}")
                    pendingSmartAction = action to onOpenDisplay
                    connectAccountDeviceDuo(acct)
                    delay(9000L)
                    if (pendingSmartAction != null) pendingSmartAction = null
                    return@launch
                }

                // 5. Offline LAN host -> silently wake & connect
                if (dh != null) {
                    wakeWindowsHost(dh, pushInstaller = false)
                    pendingSmartAction = action to onOpenDisplay
                    connect(dh.ip, dh.port.takeIf { it > 0 } ?: DuoProtocol.HUB_PORT)
                    delay(6000L)
                    if (pendingSmartAction != null) pendingSmartAction = null
                }
            } finally {
                _smartConnectingKey.value = null
                _smartStatusHint.value = ""
            }
        }
    }

    /**
     * Center Host orb 1-tap toggle on Android Super Device UI:
     * - 1st tap: connects ALL reachable secondary devices (USB/LAN/Hotspot/Wake) to THIS Host
     * - 2nd tap: cleanly disconnects ALL connected devices
     */
    fun toggleAllSuperDevices(nodes: List<SuperDeviceNode>) {
        if (_smartBulkBusy.value) return
        val connectedNodes = nodes.filter { it.connected }
        val connectableNodes = nodes.filter {
            it.connected || it.online || it.lanIp.isNotBlank() || it.discoveredHost != null
        }
        val shouldDisconnectAll = connectedNodes.isNotEmpty() &&
            (connectedNodes.size >= connectableNodes.size.coerceAtLeast(1) || lastHubBulkAction == "connect")

        _smartBulkBusy.value = true
        pendingSmartAction = null
        _smartConnectingKey.value = null
        _internetError.value = null

        scope.launch {
            try {
                if (shouldDisconnectAll) {
                    lastHubBulkAction = "disconnect"
                    _smartStatusHint.value = "Đang ngắt kết nối ${connectedNodes.size} thiết bị..."
                    if (_hostClients.value.isNotEmpty()) {
                        peerHubServer.disconnectAllClientsGracefully(exitSecondaryApp = true)
                    }
                    if (_state.value.connected) {
                        disconnect()
                    }
                    if (embeddedRdpState.value.active) {
                        disconnectEmbeddedRdp()
                    }
                    _state.value = _state.value.copy(isActingAsHost = false)
                    _smartStatusHint.value = "Đã ngắt kết nối toàn bộ thiết bị"
                    delay(2200L)
                } else {
                    lastHubBulkAction = "connect"
                    discovery.sendProbe(clearDismissed = true)
                    if (accountSyncManager.snapshot.value.signedIn) syncAccountNow()
                    val targets = nodes.filter { !it.connected }
                    if (targets.isEmpty()) {
                        _smartStatusHint.value = "Đang quét thiết bị xung quanh..."
                        delay(2000L)
                        return@launch
                    }
                    _smartStatusHint.value = "Đang kết nối toàn bộ thiết bị (${targets.size})..."
                    peerHubServer.start()
                    targets.forEach { node ->
                        val dh = node.discoveredHost
                        val targetIp = dh?.ip?.takeIf { it.isNotBlank() }
                            ?: node.lanIp.takeIf { it.isNotBlank() }
                            ?: node.accountDevice?.lanIp.orEmpty()
                        val targetPort = dh?.port?.takeIf { it > 0 }
                            ?: node.lanPort.takeIf { it > 0 }
                            ?: if (node.os == "windows") DuoProtocol.HUB_PORT else DuoProtocol.ANDROID_HUB_PORT
                        if (targetIp.isNotBlank()) {
                            if (dh != null && !node.online) {
                                wakeWindowsHost(dh, pushInstaller = false)
                            }
                            if (node.os == "android") {
                                discovery.sendWakeUdp(targetIp, dh?.peerId ?: node.accountDevice?.deviceKey.orEmpty(), autoConnect = true)
                            }
                            claimHostRoleOverPeer(targetIp, targetPort)
                        }
                    }
                    delay(3500L)
                }
            } finally {
                _smartBulkBusy.value = false
                _smartStatusHint.value = ""
            }
        }
    }

    private fun loadSavedInternetPeers() {
        runCatching {
            val raw = internetPrefs.getString("saved_peers_json", null) ?: return
            val arr = JSONArray(raw)
            val list = mutableListOf<com.duo.remote.network.SavedInternetPeer>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("deviceId", "").trim()
                val pw = o.optString("password", "").trim()
                if (id.isNotEmpty() && pw.isNotEmpty()) {
                    list.add(
                        com.duo.remote.network.SavedInternetPeer(
                            deviceId = id,
                            password = pw,
                            deviceName = o.optString("deviceName", id),
                            savedAt = o.optLong("savedAt", 0L)
                        )
                    )
                }
            }
            _savedInternetPeers.value = list.take(10)
        }
    }

    private fun persistSavedInternetPeers(
        list: List<com.duo.remote.network.SavedInternetPeer>,
        pushToAccount: Boolean = true
    ) {
        _savedInternetPeers.value = list.take(12)
        runCatching {
            val arr = JSONArray()
            for (item in _savedInternetPeers.value) {
                arr.put(
                    JSONObject()
                        .put("deviceId", item.deviceId)
                        .put("password", item.password)
                        .put("deviceName", item.deviceName)
                        .put("savedAt", item.savedAt)
                )
            }
            internetPrefs.edit().putString("saved_peers_json", arr.toString()).apply()
        }
        if (pushToAccount) {
            pushAccountSettingsFromUi()
        }
    }

    fun removeSavedInternetPeer(deviceId: String) {
        val clean = com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(deviceId)
        val next = _savedInternetPeers.value.filter {
            com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(it.deviceId) != clean
        }
        persistSavedInternetPeers(next)
    }

    fun clearInternetError() {
        _internetError.value = null
        _rdpNeedsViewerPrompt.value = null
    }

    fun dismissRdpViewerPrompt() {
        _rdpNeedsViewerPrompt.value = null
    }

    fun openRdpViewerStore() {
        runCatching {
            val intent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=com.microsoft.rdc.androidx")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    /**
     * Zero-Config 1-Tap Windows Remote Desktop (RDP — GDI/DirectX/AVC444) from Android over 4G/Internet:
     * 1. Resolves Host via AES-256-GCM MQTT rendezvous (9-digit Code + Password).
     * 2. Races Direct VPN (Tailscale/WireGuard/ZeroTier) & LAN TCP+UDP (:3389) first.
     * 3. Falls back to background loopback `127.0.0.1:<port>` <-> `wss://<tunnel>/ws/rdp` TLS bridge.
     * 4. Opens native Microsoft Windows App / Remote Desktop (`rdp://`) with zero manual setup!
     */
    fun connectWindowsRdpByCode(rawDeviceId: String, rawPassword: String, remember: Boolean = true) {
        val cleanId = com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(rawDeviceId)
        val pass = rawPassword.trim()
        if (cleanId.length < 6 || pass.isEmpty()) {
            _internetError.value = "Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu."
            return
        }
        if (_internetResolving.value) return
        _internetResolving.value = true
        _internetError.value = null
        _rdpStatusMessage.value = null
        _rdpNeedsViewerPrompt.value = null
        scope.launch {
            try {
                when (val res = com.duo.remote.network.InternetRemoteResolver.resolve(okHttp, cleanId, pass)) {
                    is com.duo.remote.network.InternetResolveResult.Success -> {
                        val formatted = com.duo.remote.network.InternetRemoteResolver.formatDeviceIdSpaced(cleanId)
                        if (remember) {
                            val existing = _savedInternetPeers.value.filter {
                                com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(it.deviceId) != cleanId
                            }
                            persistSavedInternetPeers(
                                listOf(
                                    com.duo.remote.network.SavedInternetPeer(
                                        deviceId = formatted,
                                        password = pass,
                                        deviceName = res.deviceName.ifBlank { formatted },
                                        savedAt = System.currentTimeMillis()
                                    )
                                ) + existing
                            )
                        }
                        if (!res.rdpEnabled) {
                            _internetError.value = "Máy đích chưa bật Windows Remote Desktop (hoặc đang dùng Windows Home). Hãy bật RDP trên PC hoặc bấm nút \"DUO H.264\"."
                            return@launch
                        }

                        val directHit = rdpTunnelProxy.probeDirectCandidate(res.directHosts)
                        val endpoint: String
                        val mode: String
                        if (directHit != null) {
                            endpoint = "${directHit.host}:${directHit.port}"
                            mode = if (directHit.kind == "vpn") "direct_vpn" else "direct_lan"
                            DuoLogger.info("network", "Android RDP Direct ($mode) -> $endpoint")
                        } else {
                            // Prefer Iroh 1.7.0 P2P QUIC (UDP Hole Punching + UPnP/IGD + n0 Relay) first!
                            val irohPort = tryStartIrohProxy(res.irohAddr, res.token, "rdp")
                            if (irohPort > 0) {
                                if (activeIrohRdpPort > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(activeIrohRdpPort)
                                activeIrohRdpPort = irohPort
                                DuoBackgroundService.syncState(
                                    context,
                                    true,
                                    "Iroh P2P QUIC Remote Desktop tới ${res.deviceName}"
                                )
                                endpoint = "127.0.0.1:$irohPort"
                                mode = "iroh_p2p"
                                DuoLogger.info("network", "Android RDP via Iroh P2P QUIC -> $endpoint")
                            } else if (res.url.isNotBlank()) {
                                DuoBackgroundService.syncState(
                                    context,
                                    true,
                                    "Cầu nối Windows Remote Desktop (RDP) tới ${res.deviceName}"
                                )
                                val localPort = rdpTunnelProxy.startLoopbackBridge(res.url, res.token)
                                endpoint = "127.0.0.1:$localPort"
                                mode = "tunnel_tls"
                            } else {
                                _internetError.value = "Không thể mở kênh P2P QUIC hoặc Tunnel tới ${res.deviceName}."
                                return@launch
                            }
                        }

                        val modeLabel = when (mode) {
                            "direct_vpn" -> "Direct VPN (TCP+UDP)"
                            "direct_lan" -> "Direct LAN (TCP+UDP)"
                            "iroh_p2p" -> "Iroh P2P QUIC (4G/Internet)"
                            else -> "Kênh mã hóa 4G/Internet"
                        }
                        launchEmbeddedOrFallbackRdp(
                            endpoint = endpoint,
                            rdpUser = res.rdpUser,
                            deviceName = res.deviceName.ifBlank { cleanId },
                            modeLabel = modeLabel,
                            credKey = cleanId,
                            irohProxyPort = if (mode == "iroh_p2p") activeIrohRdpPort else -1,
                            imeHubBaseUrl = if (mode == "tunnel_tls" || mode == "iroh_p2p") res.url else "",
                            imeHubToken = res.token,
                            irohAddrForHub = if (mode == "iroh_p2p") res.irohAddr else "",
                            irohTokenForHub = if (mode == "iroh_p2p") res.token else ""
                        )
                    }
                    is com.duo.remote.network.InternetResolveResult.Failure -> {
                        _internetError.value = res.message
                    }
                }
            } finally {
                _internetResolving.value = false
            }
        }
    }

    @SuppressLint("HardwareIds")
    val stablePeerId: String = run {
        val aid = runCatching { Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID) }.getOrNull()
            ?: UUID.randomUUID().toString()
        "and-${aid.takeLast(8)}"
    }

    val discovery = LanDiscovery(
        context = context,
        scope = scope,
        peerIdProvider = { stablePeerId },
        resolutionProvider = { getDeviceResolution() },
        onWakeOrInvite = { hostIp, port, _, autoConnect ->
            wakeAndroidScreen()
            if (autoConnect && !_state.value.connected && !_state.value.connecting) {
                connect(hostIp, port)
            }
        },
        onInstallerOfferUdp = { offerJson, senderIp ->
            DuoInstallerPush.parseOffer(offerJson, senderIp)?.let { handleIncomingInstallerOffer(it) }
        }
    )
    val authManager = AuthManager(context)
    private val audioArbitrationLock = Any()
    private val systemAudioManager: android.media.AudioManager? by lazy {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    }
    private var audioFocusRequest: android.media.AudioFocusRequest? = null
    @Volatile
    private var lastOwnAudioClaimMs: Long = 0L
    @Volatile
    private var holdsAudioArbitrationClaim: Boolean = false
    @Volatile
    private var usbAudioArbRegistered: Boolean = false

    private val audioFocusListener = android.media.AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            android.media.AudioManager.AUDIOFOCUS_LOSS,
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                yieldLocalAudioForOtherApp("audioserver_focus_loss", "AUDIOFOCUS_LOSS($focusChange)")
            }
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val duckVol = (_state.value.musicVolume * 0.25f).coerceIn(0.05f, 0.3f)
                sampleSyncEngine.setVolume(duckVol)
                audioEngine.setVolume(duckVol)
                runCatching { mediaPlayer?.setVolume(duckVol, duckVol) }
            }
            android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                val fullVol = _state.value.musicVolume.coerceIn(0f, 1f)
                sampleSyncEngine.setVolume(fullVol)
                audioEngine.setVolume(fullVol)
                runCatching { mediaPlayer?.setVolume(fullVol, fullVol) }
            }
        }
    }

    private val usbAudioArbReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                com.duo.remote.media.UsbAudioArbitrationProtocol.ACTION_USB_AUDIO_CLAIM -> {
                    val owner = intent.getStringExtra(com.duo.remote.media.UsbAudioArbitrationProtocol.EXTRA_OWNER_PACKAGE).orEmpty()
                    val claimTs = intent.getLongExtra(com.duo.remote.media.UsbAudioArbitrationProtocol.EXTRA_TIMESTAMP_MS, 0L)
                    val reason = intent.getStringExtra(com.duo.remote.media.UsbAudioArbitrationProtocol.EXTRA_REASON).orEmpty()
                    if (!com.duo.remote.media.UsbAudioArbitrationProtocol.shouldYieldToClaim(
                            ownPackage = context.packageName,
                            claimPackage = owner,
                            claimTimestampMs = claimTs,
                            lastOwnClaimTimestampMs = lastOwnAudioClaimMs
                        )
                    ) {
                        return
                    }
                    yieldLocalAudioForOtherApp(owner, reason.ifBlank { "other_app_claimed_usb" })
                }
                com.duo.remote.media.UsbAudioArbitrationProtocol.LEGACY_BRIDGE_ACTION_YIELD -> {
                    yieldLocalAudioForOtherApp("legacy_usb_app", "ACTION_YIELD_USB")
                }
            }
        }
    }

    private fun claimSystemAudioForDuo(reason: String) {
        val now = System.currentTimeMillis()
        synchronized(audioArbitrationLock) {
            val needBroadcast = !holdsAudioArbitrationClaim || (now - lastOwnAudioClaimMs >= 1500L)
            lastOwnAudioClaimMs = now
            holdsAudioArbitrationClaim = true
            systemAudioManager?.let { am ->
                audioFocusRequest = com.duo.remote.media.UsbAudioArbitrationProtocol.requestAudioFocus(am, audioFocusListener)
            }
            if (needBroadcast) {
                com.duo.remote.media.UsbAudioArbitrationProtocol.broadcastClaim(
                    context = context,
                    mode = com.duo.remote.media.UsbAudioArbitrationProtocol.MODE_SYSTEM_AUDIO,
                    reason = reason,
                    timestampMs = now
                )
            }
        }
    }

    private fun releaseSystemAudioIfIdle(reason: String) {
        val mpPlaying = runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
        val anyActive = _state.value.musicPlaying ||
            _state.value.liveAudioDirection == "win_to_android" ||
            sampleSyncEngine.isSessionActive() ||
            (usingDsdPlayer && dsdPlayer.isPlaying()) ||
            mpPlaying
        if (anyActive) return
        synchronized(audioArbitrationLock) {
            if (!holdsAudioArbitrationClaim) return
            holdsAudioArbitrationClaim = false
            systemAudioManager?.let { am ->
                com.duo.remote.media.UsbAudioArbitrationProtocol.abandonAudioFocus(am, audioFocusRequest, audioFocusListener)
            }
            audioFocusRequest = null
            com.duo.remote.media.UsbAudioArbitrationProtocol.broadcastRelease(context, reason)
        }
    }

    private fun yieldLocalAudioForOtherApp(owner: String, reason: String) {
        val st = _state.value
        val wasActive = holdsAudioArbitrationClaim ||
            st.musicPlaying ||
            st.liveAudioDirection == "win_to_android" ||
            sampleSyncEngine.isSessionActive() ||
            (usingDsdPlayer && dsdPlayer.isPlaying()) ||
            runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
        if (!wasActive) return

        DuoLogger.info("audio", "Auto-yielding DUO audio/audioserver to $owner ($reason)")
        synchronized(audioArbitrationLock) {
            holdsAudioArbitrationClaim = false
            systemAudioManager?.let { am ->
                com.duo.remote.media.UsbAudioArbitrationProtocol.abandonAudioFocus(am, audioFocusRequest, audioFocusListener)
            }
            audioFocusRequest = null
        }
        runCatching { sampleSyncEngine.stopAll() }
        runCatching { audioEngine.stopPlayback() }
        runCatching { if (usingDsdPlayer) dsdPlayer.pause() }
        runCatching { if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause() }
        val nextLiveDir = if (st.liveAudioDirection == "win_to_android") "off" else st.liveAudioDirection
        if (st.musicPlaying || nextLiveDir != st.liveAudioDirection) {
            _state.value = _state.value.copy(
                musicPlaying = false,
                musicAudioLevel = 0f,
                liveAudioDirection = nextLiveDir
            )
            updateSyncWifiLock(false)
        }
    }

    val audioEngine = LowLatencyAudioEngine().apply {
        onLevel = { lvl ->
            if (_state.value.liveAudioDirection != "off") {
                _state.value = _state.value.copy(musicAudioLevel = lvl)
            }
        }
        onPlaybackStarted = {
            claimSystemAudioForDuo("duo_live_audio_start")
        }
        onPlaybackStopped = {
            releaseSystemAudioIfIdle("duo_live_audio_stopped")
        }
    }
    val ptpClock = PtpClockEngine()
    private var lastSampleStatsSendMs = 0L
    val sampleSyncEngine: SampleAccurateAudioEngine by lazy {
        SampleAccurateAudioEngine(
            ptpClock = ptpClock,
            onStats = { stats ->
                val ptpStats = ptpClock.stats
                _state.value = _state.value.copy(
                    musicPositionMs = if (stats.active) stats.positionMs else _state.value.musicPositionMs,
                    musicAudioLevel = if (stats.active) stats.audioLevel else 0f,
                    musicSyncDriftMs = stats.phaseErrorUs / 1000L,
                    musicSyncErrorUs = stats.phaseErrorUs,
                    ptpRttUs = ptpStats.rttUs,
                    musicClockSkewPpm = stats.skewPpm
                )
                val nowMs = System.currentTimeMillis()
                if (stats.active && _state.value.connected && nowMs - lastSampleStatsSendMs >= 1200L) {
                    lastSampleStatsSendMs = nowMs
                    sendControl(
                        JSONObject()
                            .put("type", "music_sync_sample_stats")
                            .put("phaseErrorUs", stats.phaseErrorUs)
                            .put("skewPpm", stats.skewPpm)
                            .put("ptpRttUs", ptpStats.rttUs)
                            .put("dacLatencyMs", stats.dacLatencyMs)
                    )
                }
            },
            onTrackCompleted = {
                _state.value = _state.value.copy(musicPlaying = false)
                updateSyncWifiLock(false)
                releaseSystemAudioIfIdle("duo_sync_track_completed")
            },
            onPlaybackStarted = {
                claimSystemAudioForDuo("duo_sync_audio_start")
            },
            onPlaybackStopped = {
                releaseSystemAudioIfIdle("duo_sync_audio_stopped")
            }
        )
    }
    val androidMusicServer = AndroidMusicServer(context)
    val streamCache = StreamCacheManager(context, fileHttp, maxMb = 1024)
    val dsdPlayer = DsdHiResPlayer()
    val wifiDirect = WifiDirectManager(context)
    val hotspotManager = LocalHotspotManager(context)
    val hotspotState: StateFlow<HotspotSyncState> = hotspotManager.state
    private val _hasExternalNetwork = MutableStateFlow(LocalHotspotManager.hasExternalNetwork(context))
    val hasExternalNetwork: StateFlow<Boolean> = _hasExternalNetwork.asStateFlow()
    private val _remoteImeSignal = MutableStateFlow(RemoteImeSignal())
    val remoteImeSignal: StateFlow<RemoteImeSignal> = _remoteImeSignal.asStateFlow()
    private val _remoteCursorIsIBeam = MutableStateFlow(false)
    val remoteCursorIsIBeam: StateFlow<Boolean> = _remoteCursorIsIBeam.asStateFlow()
    private var networkMonitorJob: Job? = null
    private var externalNetCallback: android.net.ConnectivityManager.NetworkCallback? = null
    val netMesh = NetMeshEngine(context)
    val appUpdater = AppUpdater(context)
    val prefsStore = DuoPreferencesStore(context)
    val multiDisplayManager = AndroidMultiDisplayManager(
        context = context,
        hostPeerIdProvider = { stablePeerId },
        hostResolutionProvider = { getDeviceResolution() }
    )

    @Volatile
    private var projectionContendedUntilMs: Long = 0L
    @Volatile
    private var lastProjectionAutoRecoverMs: Long = 0L
    private val localEncoderLock = Any()
    @Volatile
    private var standaloneA11yEncoder: com.duo.remote.media.AccessibilityH264Encoder? = null
    private var remoteVideoStartupWatchdogJob: Job? = null

    /**
     * Atomically stops ALL active local video capture encoders (`standaloneA11yEncoder` AND
     * `DuoCaptureService` HW/A11y encoders) so two encoders can NEVER run simultaneously and
     * interleave different-aspect frames onto the same video channel (fixes MiPad 5 stretching loop!).
     */
    private fun stopAllLocalVideoEncoders(stopCaptureServiceAudio: Boolean = false) {
        synchronized(localEncoderLock) {
            runCatching { standaloneA11yEncoder?.stop() }
            standaloneA11yEncoder = null
            if (stopCaptureServiceAudio) {
                runCatching { DuoCaptureService.instance?.stopStreaming("switch_or_stop") }
            } else {
                runCatching { DuoCaptureService.instance?.stopVideoOnly("switch_encoder") }
            }
        }
    }

    val peerHubServer: AndroidPeerHubServer = AndroidPeerHubServer(
        context = context,
        peerIdProvider = { stablePeerId },
        resolutionProvider = { getDeviceResolution() },
        musicServer = androidMusicServer,
        multiDisplayManager = multiDisplayManager,
        tracksProvider = { _androidTracks.value },
        onPeerStatusChanged = { connected, peerName ->
            _state.value = _state.value.copy(
                incomingPeerConnected = connected,
                incomingPeerName = peerName
            )
        },
        onStartScreenShareRequested = { req, sendVideo, sendAudio ->
            fun startZeroConflictA11yFallback(): Boolean {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
                if (DuoAccessibilityService.instance == null) return false
                val started = synchronized(localEncoderLock) {
                    stopAllLocalVideoEncoders(stopCaptureServiceAudio = false)
                    val svc = DuoCaptureService.instance
                    if (svc != null) {
                        svc.startAccessibilityVideoStream(req.width, req.height, req.fps, req.bitrateMbps) { pkt ->
                            sendVideo(pkt)
                        }
                    } else {
                        val enc = com.duo.remote.media.AccessibilityH264Encoder { pkt -> sendVideo(pkt) }
                        val ok = enc.start(req.width, req.height, req.fps, req.bitrateMbps)
                        if (ok) standaloneA11yEncoder = enc else enc.stop()
                        ok
                    }
                }
                if (started) {
                    scope.launch {
                        delay(350L)
                        DuoCaptureService.instance?.requestKeyframe()
                        standaloneA11yEncoder?.requestKeyframe()
                    }
                }
                return started
            }

            fun launchHostCapture(allowProjectionRetry: Boolean) {
                scope.launch(Dispatchers.Default) {
                    if (!peerHubServer.hasActiveMirrorViewers()) return@launch
                    val now = System.currentTimeMillis()
                    if (now < projectionContendedUntilMs && startZeroConflictA11yFallback()) {
                        DuoLogger.info("video", "Using zero-conflict Accessibility H264 capture (MediaProjection owned by another app)")
                        return@launch
                    }
                    val svc = DuoCaptureService.instance
                    if (svc != null && svc.hasProjection()) {
                        DuoCaptureService.onProjectionRevokedCallback = {
                            val revNow = System.currentTimeMillis()
                            if (peerHubServer.hasActiveMirrorViewers() && revNow - lastProjectionAutoRecoverMs > 1800L) {
                                lastProjectionAutoRecoverMs = revNow
                                // Mark MediaProjection contended for 10 min so we seamlessly coexist with USB DAC Bridge
                                // instead of fighting it in an endless permission loop!
                                projectionContendedUntilMs = revNow + 45_000L
                                scope.launch(Dispatchers.Default) {
                                    delay(300L)
                                    if (!peerHubServer.hasActiveMirrorViewers()) return@launch
                                    if (DuoCaptureService.instance?.isVideoStreaming() == true) return@launch
                                    if (startZeroConflictA11yFallback()) {
                                        DuoLogger.info("video", "Switched seamlessly to zero-conflict Accessibility H264 capture (keeps USB DAC Bridge alive!)")
                                    } else {
                                        DuoLogger.info("video", "Auto-recovering MediaProjection for active remote viewer")
                                        peerHubServer.restartMirrorStreamIfNeeded()
                                    }
                                }
                            }
                        }
                        val videoOk = synchronized(localEncoderLock) {
                            // Always tear down any running standaloneA11yEncoder BEFORE starting HW encoder!
                            stopAllLocalVideoEncoders(stopCaptureServiceAudio = false)
                            svc.startVideoStream(req.width, req.height, req.fps, req.bitrateMbps) { pkt ->
                                sendVideo(pkt)
                            }
                        }
                        if (!videoOk) {
                            if (allowProjectionRetry) {
                                DuoLogger.warn("video", "Cached MediaProjection rejected — requesting fresh projection")
                                onRequestMediaProjection?.invoke { launchHostCapture(false) }
                            } else {
                                startZeroConflictA11yFallback()
                            }
                            return@launch
                        }
                        if (req.includeAudio) {
                            delay(120L)
                            if (svc.isVideoStreaming()) {
                                runCatching {
                                    svc.startAudioCapture(audioEngine) { audioPkt -> sendAudio(audioPkt) }
                                }
                            }
                        }
                        delay(250L)
                        DuoCaptureService.instance?.requestKeyframe()
                        delay(600L)
                        DuoCaptureService.instance?.requestKeyframe()
                    } else if (allowProjectionRetry) {
                        onRequestMediaProjection?.invoke { launchHostCapture(false) }
                    } else {
                        startZeroConflictA11yFallback()
                    }
                }
            }
            val now = System.currentTimeMillis()
            val svc = DuoCaptureService.instance
            if (now < projectionContendedUntilMs && svc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && DuoAccessibilityService.instance != null) {
                launchHostCapture(false)
            } else if (svc != null && svc.hasProjection()) {
                launchHostCapture(true)
            } else {
                onRequestMediaProjection?.invoke { launchHostCapture(false) }
            }
        },
        onStopScreenShareRequested = {
            DuoCaptureService.onProjectionRevokedCallback = null
            standaloneA11yEncoder?.stop()
            standaloneA11yEncoder = null
            DuoCaptureService.instance?.stopStreaming("peer_hub_stop")
        },
        onIncomingVideoPacket = { pkt ->
            val st = _state.value
            if (st.activeHostControlPeerId != null) {
                decoder.feedPacket(pkt)
            } else {
                val receivingPrimary = st.connected && st.streamActive && st.streamDirection == "win_to_android"
                if (!receivingPrimary) {
                    decoder.feedPacket(pkt)
                }
            }
        },
        onIncomingAudioPacket = { pkt ->
            val st = _state.value
            if (st.activeHostControlPeerId != null) {
                audioEngine.writeIncomingAudio(pkt)
            } else {
                val receivingPrimary = st.connected && st.streamActive && st.streamDirection == "win_to_android"
                if (!receivingPrimary) {
                    audioEngine.writeIncomingAudio(pkt)
                }
            }
        },
        onIncomingFileReceived = { rec ->
            upsertTransfer(rec)
            if (rec.status == "done" && rec.direction == "incoming") {
                showFileReceivedToast(rec.name)
            }
        },
        onRotateRequested = { rot -> onRotateScreenRequested?.invoke(rot) },
        onWakeRequested = { wakeAndroidScreen() },
        onLanguageSync = { lang -> prefsStore.setLangPref(lang) },
        onScreenBlankChanged = { blank ->
            _state.value = _state.value.copy(screenBlanked = blank)
            onScreenBlankChanged?.invoke(blank)
        },
        onSourceVolumeRequested = { action, level, muted ->
            handleLocalHardwareVolumeCommand(action, level, muted)
        },
        onIncomingInstallerOffer = { offer ->
            handleIncomingInstallerOffer(offer)
        },
        onInstallerDecisionReceived = { devName, accepted, status, err ->
            val msg = when (status) {
                "declined" -> "$devName đã từ chối nhận file cài đặt DUO."
                "done" -> "$devName đã tải xong & mở trình cài đặt DUO!"
                "error" -> "$devName gặp lỗi tải bộ cài: $err"
                else -> if (accepted) "$devName đã ĐỒNG Ý — đang nhận file cài đặt..." else "$devName đã phản hồi."
            }
            DuoLogger.info("system", "Installer push decision from $devName: $status")
            postInstallerStatusBanner(msg)
        },
        onIdentifyHostDisplay = { overlay ->
            showIdentifyOverlay(overlay)
        },
        onAcousticRangingMessage = { msg ->
            handleIncomingAcousticRangingMessage(msg)
        },
        onHostLayoutChanged = { nodes ->
            if (!_state.value.connected) {
                _displayLayout.value = nodes
            }
        },
        openDownloadStreamProvider = { fileName -> openDownloadOutputStream(fileName) },
        onInstallerServeProgress = { active, pct, fName, clientIp ->
            _installerSendState.value = InstallerSendState(
                active = active,
                completed = !active && pct >= 100,
                percent = pct,
                fileName = fName,
                method = "LAN HTTP",
                message = if (pct >= 100) "Đã gửi xong $fName (100%) tới $clientIp!" else "Đang truyền $fName ($pct%) qua LAN HTTP tới $clientIp..."
            )
        },
        cachedWindowsHostProvider = {
            _state.value.hostIp.takeIf { it.isNotBlank() && _state.value.remoteOs == "windows" }
                ?: discovery.hosts.value.firstOrNull { it.os == "windows" && it.online }?.ip
        },
        onClientsChanged = { list ->
            _hostClients.value = list
            val curCtrl = _state.value.activeHostControlPeerId
            val stillThere = curCtrl != null && list.any { it.peerId == curCtrl }
            if (list.isNotEmpty()) {
                _state.value = _state.value.copy(
                    isActingAsHost = true,
                    activeHostControlPeerId = if (stillThere) curCtrl else null
                )
            } else if (curCtrl != null) {
                _state.value = _state.value.copy(activeHostControlPeerId = null, streamActive = false)
            }
        },
        onClaimHostRequested = { targetIp, targetPort ->
            claimHostRoleOverPeer(targetIp, targetPort)
        },
        onBecomeClientForHost = { hostIp, hostPort, _, _ ->
            stopAllStreams(notifyHost = false)
            usbAutoConnectSuppressed = false
            usbSessionHostLocked = false
            _usbHostLocked.value = false
            peerHubServer.disconnectAllClientsForRoleSwap()
            _hostClients.value = emptyList()
            _state.value = _state.value.copy(
                isActingAsHost = false,
                activeHostControlPeerId = null
            )
            _activeHostKvmPeerId.value = null
            scope.launch {
                delay(150L)
                connect(hostIp, hostPort)
            }
        },
        onSecondOnlyConfirmNeeded = { clientName ->
            _pendingSecondOnlyConfirm.value = clientName
        },
        onHostDisconnectExitRequested = {
            performHostDisconnectExit()
        },
        onRemoteClipboardReceived = { payload, fromIp ->
            applyIncomingClipboardPayload(payload, fromIp)
        },
        onRemoteCursorState = { isIBeam ->
            _remoteCursorIsIBeam.value = isIBeam
        }
    )

    var onExitAppRequested: (() -> Unit)? = null

    fun performHostDisconnectExit() {
        DuoLogger.info("system", "Host disconnected remote control -> exiting DUO cleanly on secondary device")
        hostDisconnectedByUser = true
        usbAutoConnectSuppressed = true
        runCatching { DuoCaptureService.instance?.stopStreaming() }
        runCatching { decoder.reset() }
        runCatching { audioEngine.stopPlayback() }
        runCatching { DuoBackgroundService.syncState(context, false, "") }
        runCatching { disconnect(userInitiated = false, notifyHost = false) }
        runCatching { peerHubServer.stop() }
        val cb = onExitAppRequested
        if (cb != null) {
            cb.invoke()
        } else {
            scope.launch {
                delay(180L)
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private val _hostClients = MutableStateFlow<List<AndroidHostClient>>(emptyList())
    val hostClients: StateFlow<List<AndroidHostClient>> = _hostClients.asStateFlow()

    private val _pendingSecondOnlyConfirm = MutableStateFlow<String?>(null)
    val pendingSecondOnlyConfirm: StateFlow<String?> = _pendingSecondOnlyConfirm.asStateFlow()

    private val _activeHostKvmPeerId = MutableStateFlow<String?>(null)
    val activeHostKvmPeerId: StateFlow<String?> = _activeHostKvmPeerId.asStateFlow()

    private val _hostKvmCursor = MutableStateFlow(0.5f to 0.5f)
    val hostKvmCursor: StateFlow<Pair<Float, Float>> = _hostKvmCursor.asStateFlow()

    private val _fileReceivedToast = MutableStateFlow<String?>(null)
    val fileReceivedToast: StateFlow<String?> = _fileReceivedToast.asStateFlow()
    private var fileReceivedToastJob: Job? = null

    fun showFileReceivedToast(fileName: String) {
        val clean = fileName.ifBlank { "file" }
        _fileReceivedToast.value = "Đã nhận file \"$clean\" thành công"
        fileReceivedToastJob?.cancel()
        fileReceivedToastJob = scope.launch {
            delay(2000L)
            _fileReceivedToast.value = null
        }
    }

    private val _state = MutableStateFlow(DuoUiState())
    val state: StateFlow<DuoUiState> = _state.asStateFlow()

    private val _transfers = MutableStateFlow<List<TransferRecord>>(emptyList())
    val transfers: StateFlow<List<TransferRecord>> = _transfers.asStateFlow()
    private val pendingResumableUploads = java.util.concurrent.ConcurrentHashMap<String, ResumableFileHelper.PendingUploadJob>()
    private val pendingResumableDownloads = java.util.concurrent.ConcurrentHashMap<String, ResumableFileHelper.PendingDownloadJob>()
    private val activeTransferIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private var autoResumeTransfersJob: Job? = null

    private val _installerSendState = MutableStateFlow(InstallerSendState())
    val installerSendState: StateFlow<InstallerSendState> = _installerSendState.asStateFlow()

    private val _bluetoothTargets = MutableStateFlow<List<BluetoothScanTarget>>(emptyList())
    val bluetoothTargets: StateFlow<List<BluetoothScanTarget>> = _bluetoothTargets.asStateFlow()

    private val _windowsTracks = MutableStateFlow<List<TrackInfo>>(emptyList())
    val windowsTracks: StateFlow<List<TrackInfo>> = _windowsTracks.asStateFlow()

    private val _androidTracks = MutableStateFlow<List<TrackInfo>>(emptyList())
    val androidTracks: StateFlow<List<TrackInfo>> = _androidTracks.asStateFlow()

    private val _cachedProgressMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val cachedProgressMap: StateFlow<Map<String, Int>> = _cachedProgressMap.asStateFlow()

    private val _incomingInstallerOffer = MutableStateFlow<InstallerPushOffer?>(null)
    val incomingInstallerOffer: StateFlow<InstallerPushOffer?> = _incomingInstallerOffer.asStateFlow()

    private val _installerProgress = MutableStateFlow<InstallerPushProgress?>(null)
    val installerProgress: StateFlow<InstallerPushProgress?> = _installerProgress.asStateFlow()

    private val _installerStatusBanner = MutableStateFlow<String?>(null)
    val installerStatusBanner: StateFlow<String?> = _installerStatusBanner.asStateFlow()

    private val _displayLayout = MutableStateFlow<List<DisplayNode>>(emptyList())
    val displayLayout: StateFlow<List<DisplayNode>> = _displayLayout.asStateFlow()

    private val _identifyOverlay = MutableStateFlow<IdentifyOverlayState?>(null)
    val identifyOverlay: StateFlow<IdentifyOverlayState?> = _identifyOverlay.asStateFlow()

    private val _kvmCursor = MutableStateFlow<KvmCursorOverlayState?>(null)
    val kvmCursor: StateFlow<KvmCursorOverlayState?> = _kvmCursor.asStateFlow()

    private val _modeLoadingOverlay = MutableStateFlow<ModeLoadingOverlayState?>(null)
    val modeLoadingOverlay: StateFlow<ModeLoadingOverlayState?> = _modeLoadingOverlay.asStateFlow()
    private var modeLoadingDismissJob: Job? = null

    private val _hostLoadingDevices = MutableStateFlow<Map<String, String>>(emptyMap())
    val hostLoadingDevices: StateFlow<Map<String, String>> = _hostLoadingDevices.asStateFlow()

    private val _kvmMouseSpeed = MutableStateFlow(
        context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
            .getFloat("kvm_mouse_speed", 1.0f)
            .coerceIn(0.3f, 3.0f)
    )
    val kvmMouseSpeed: StateFlow<Float> = _kvmMouseSpeed.asStateFlow()

    private fun loadSavedKvmMouseSettings(): KvmMouseSettingsState {
        val sp = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        val ptr = sp.getFloat("kvm_mouse_speed", 1.0f).coerceIn(0.3f, 3.0f)
        val scr = sp.getFloat("kvm_scroll_speed", 1.0f).coerceIn(0.3f, 3.0f)
        val rawJson = sp.getString("kvm_button_bindings_json", null)
        val bindings = if (!rawJson.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(rawJson)
                val map = LinkedHashMap<String, KvmButtonBindingData>()
                KvmMouseSettingsState.DEFAULT_KVM_BUTTON_BINDINGS.forEach { map[it.buttonId] = it }
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val bid = o.optString("buttonId").trim().lowercase()
                    if (bid.isBlank()) continue
                    val existing = map[bid]
                    map[bid] = KvmButtonBindingData(
                        buttonId = bid,
                        label = o.optString("label").ifBlank { existing?.label ?: bid },
                        action = o.optString("action").ifBlank { existing?.action ?: "default" },
                        builtin = existing?.builtin ?: o.optBoolean("builtin", false)
                    )
                }
                map.values.toList()
            }.getOrDefault(KvmMouseSettingsState.DEFAULT_KVM_BUTTON_BINDINGS)
        } else {
            KvmMouseSettingsState.DEFAULT_KVM_BUTTON_BINDINGS
        }
        return KvmMouseSettingsState(pointerSpeed = ptr, scrollSpeed = scr, bindings = bindings)
    }

    private val _kvmMouseSettings = MutableStateFlow(loadSavedKvmMouseSettings())
    val kvmMouseSettings: StateFlow<KvmMouseSettingsState> = _kvmMouseSettings.asStateFlow()

    private val _learningKvmButton = MutableStateFlow(false)
    val learningKvmButton: StateFlow<Boolean> = _learningKvmButton.asStateFlow()

    private val _kvmLearnStatusText = MutableStateFlow("")
    val kvmLearnStatusText: StateFlow<String> = _kvmLearnStatusText.asStateFlow()

    fun setKvmMouseSpeed(speed: Float) {
        updateKvmMouseSettings(_kvmMouseSettings.value.copy(pointerSpeed = speed))
    }

    fun updateKvmMouseSettings(next: KvmMouseSettingsState) {
        val cleanPtr = (kotlin.math.round(next.pointerSpeed.coerceIn(0.3f, 3.0f) * 10f) / 10f)
        val cleanScr = (kotlin.math.round(next.scrollSpeed.coerceIn(0.3f, 3.0f) * 10f) / 10f)
        val cleanState = next.copy(pointerSpeed = cleanPtr, scrollSpeed = cleanScr)
        _kvmMouseSpeed.value = cleanPtr
        _kvmMouseSettings.value = cleanState
        val arr = JSONArray().apply {
            cleanState.bindings.forEach { b ->
                put(
                    JSONObject()
                        .put("buttonId", b.buttonId)
                        .put("label", b.label)
                        .put("action", b.action)
                        .put("builtin", b.builtin)
                )
            }
        }
        context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
            .edit()
            .putFloat("kvm_mouse_speed", cleanPtr)
            .putFloat("kvm_scroll_speed", cleanScr)
            .putString("kvm_button_bindings_json", arr.toString())
            .apply()
        syncKvmMouseSettingsToHost()
        pushAccountSettingsFromUi()
        DuoLogger.info(
            "control",
            "KVM mouse settings -> ptr=${String.format("%.1f", cleanPtr)}x scroll=${String.format("%.1f", cleanScr)}x bindings=${cleanState.bindings.size}"
        )
    }

    fun resetKvmMouseSettings() {
        updateKvmMouseSettings(KvmMouseSettingsState())
    }

    fun startLearnKvmButton() {
        _learningKvmButton.value = true
        _kvmLearnStatusText.value = "Hãy nhấn nút bất kỳ trên chuột nhiều nút hoặc thiết bị ngoại vi..."
    }

    fun stopLearnKvmButton() {
        _learningKvmButton.value = false
        _kvmLearnStatusText.value = ""
    }

    fun consumeLearningKvmButton(buttonId: String, label: String): Boolean {
        if (!_learningKvmButton.value) return false
        val cleanId = buttonId.trim().lowercase()
        if (cleanId.isBlank()) return false
        _learningKvmButton.value = false
        val cur = _kvmMouseSettings.value
        val exists = cur.bindings.any { it.buttonId == cleanId }
        val updatedBindings = if (exists) {
            cur.bindings
        } else {
            cur.bindings + KvmButtonBindingData(cleanId, label.ifBlank { cleanId }, "back", false)
        }
        updateKvmMouseSettings(cur.copy(bindings = updatedBindings))
        _kvmLearnStatusText.value = if (exists) {
            "Đã nhận diện \"$label\" — chọn chức năng bên dưới."
        } else {
            "Đã thêm nút mới \"$label\" — hãy chọn chức năng muốn gán!"
        }
        return true
    }

    private fun syncKvmMouseSettingsToHost() {
        if (!_state.value.connected) return
        val cur = _kvmMouseSettings.value
        val arr = JSONArray().apply {
            cur.bindings.forEach { b ->
                put(
                    JSONObject()
                        .put("buttonId", b.buttonId)
                        .put("label", b.label)
                        .put("action", b.action)
                        .put("builtin", b.builtin)
                )
            }
        }
        sendControl(
            JSONObject()
                .put("type", "kvm_mouse_settings")
                .put("pointerSpeed", cur.pointerSpeed.toDouble())
                .put("scrollSpeed", cur.scrollSpeed.toDouble())
                .put("bindings", arr)
        )
    }

    private fun formatModeLoadingLabel(mode: String): String = when (mode.lowercase()) {
        "extend" -> "Mở rộng (Extend)"
        "duplicate" -> "Nhân đôi (Duplicate)"
        "second_only" -> "Chỉ màn hình phụ"
        "kvm" -> "Chuột chung (KVM)"
        "control", "device_control" -> "Điều khiển thiết bị"
        else -> "Đang kết nối..."
    }

    private fun showModeLoadingOverlay(
        mode: String,
        modeLabel: String = "",
        displaySlot: Int = _state.value.displaySlot,
        deviceName: String = Build.MODEL ?: "Android",
        hostName: String = _state.value.hostName
    ) {
        val label = modeLabel.ifBlank { formatModeLoadingLabel(mode) }
        val now = System.currentTimeMillis()
        val existing = _modeLoadingOverlay.value
        // Avoid restarting the 3s Intro video if a duplicate mode_loading / project_mode_state arrives within 1.6s!
        if (existing != null && !existing.fadingOut && now - existing.startedAtMs < 1600L) {
            _modeLoadingOverlay.value = existing.copy(
                displaySlot = displaySlot,
                deviceName = deviceName.ifBlank { existing.deviceName },
                mode = mode.ifBlank { existing.mode },
                modeLabel = label,
                hostName = hostName.ifBlank { existing.hostName }
            )
            return
        }
        modeLoadingDismissJob?.cancel()
        _modeLoadingOverlay.value = ModeLoadingOverlayState(
            displaySlot = displaySlot,
            deviceName = deviceName.ifBlank { Build.MODEL ?: "Android" },
            mode = mode,
            modeLabel = label,
            hostName = hostName.ifBlank { "Host" },
            startedAtMs = now,
            fadingOut = false
        )
        // Play crisp 3.0s DUO Intro, then 2.0s progressive focus-reveal transition (5.0s total) into main screen!
        modeLoadingDismissJob = scope.launch {
            delay(3000L)
            val cur = _modeLoadingOverlay.value
            if (cur != null && cur.startedAtMs == now) {
                _modeLoadingOverlay.value = cur.copy(fadingOut = true)
                delay(2050L)
                if (_modeLoadingOverlay.value?.startedAtMs == now) {
                    _modeLoadingOverlay.value = null
                }
            }
        }
    }

    fun clearModeLoadingOverlay(immediate: Boolean = false) {
        val cur = _modeLoadingOverlay.value ?: return
        if (immediate) {
            modeLoadingDismissJob?.cancel()
            _modeLoadingOverlay.value = null
            return
        }
        if (cur.fadingOut) return
        val elapsed = (System.currentTimeMillis() - cur.startedAtMs).coerceAtLeast(0L)
        val waitBeforeFadeMs = (3000L - elapsed).coerceAtLeast(0L)
        val originTs = cur.startedAtMs
        modeLoadingDismissJob?.cancel()
        modeLoadingDismissJob = scope.launch {
            if (waitBeforeFadeMs > 0L) delay(waitBeforeFadeMs)
            val latest = _modeLoadingOverlay.value
            if (latest != null && latest.startedAtMs == originTs) {
                _modeLoadingOverlay.value = latest.copy(fadingOut = true)
                delay(2050L)
                if (_modeLoadingOverlay.value?.startedAtMs == originTs) {
                    _modeLoadingOverlay.value = null
                }
            }
        }
    }

    private val _learningDpadSlot = MutableStateFlow<String?>(null)
    val learningDpadSlot: StateFlow<String?> = _learningDpadSlot.asStateFlow()

    private val _showKeymapGuide3s = MutableStateFlow(false)
    val showKeymapGuide3s: StateFlow<Boolean> = _showKeymapGuide3s.asStateFlow()

    private val _usbConnectPrompt = MutableStateFlow<UsbConnectPromptState?>(null)
    val usbConnectPrompt: StateFlow<UsbConnectPromptState?> = _usbConnectPrompt.asStateFlow()
    private val _usbCableActive = MutableStateFlow(false)
    val usbCableActive: StateFlow<Boolean> = _usbCableActive.asStateFlow()
    private val _usbHostLocked = MutableStateFlow(false)
    val usbHostLocked: StateFlow<Boolean> = _usbHostLocked.asStateFlow()
    private val _suppressOfflineHotspotPrompt = MutableStateFlow(false)
    val suppressOfflineHotspotPrompt: StateFlow<Boolean> = _suppressOfflineHotspotPrompt.asStateFlow()
    @Volatile
    private var pendingUsbDecisionSerial: String? = null
    private var pendingUsbDecisionAccepted: Boolean = false
    private var pendingUsbDecisionRole: String = "client"
    @Volatile
    private var usbSessionHostLocked: Boolean = false
    @Volatile
    private var lastKnownUsbSerial: String = ""

    @Volatile
    private var persistedHardwareSerial: String = run {
        val prefs = context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
        prefs.getString("hardware_serial", "")?.trim().orEmpty()
    }

    private fun rememberHardwareSerial(raw: String) {
        val clean = raw.trim()
        if (clean.isBlank() || clean.equals("unknown", true) || clean.equals("usb-auto", true)) return
        if (Regex("^\\d{1,3}(\\.\\d{1,3}){3}:\\d+$").matches(clean)) return
        lastKnownUsbSerial = clean
        if (persistedHardwareSerial != clean) {
            persistedHardwareSerial = clean
            runCatching {
                context.getSharedPreferences("duo_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("hardware_serial", clean)
                    .apply()
            }
        }
    }
    @Volatile
    private var usbAutoConnectSuppressed: Boolean = false
    @Volatile
    private var hostDisconnectedByUser: Boolean = false
    private var usbAutoMonitorJob: Job? = null

    private fun lockUsbSessionAsNonHost(reason: String) {
        usbSessionHostLocked = true
        _usbHostLocked.value = true
        _usbCableActive.value = true
        _suppressOfflineHotspotPrompt.value = true
        _usbConnectPrompt.value = null
        DuoLogger.info("network", "USB/Type-C Host locked -> auto-suppressed Host & HotspotSync prompts ($reason)")
    }

    private var identifyDismissJob: Job? = null
    private var kvmCursorHideJob: Job? = null
    private var lastKvmWakeMs: Long = 0L
    private var learnDpadTimeoutJob: Job? = null
    private var keymap3sDismissJob: Job? = null
    private var lastA11yAlertMs: Long = 0L
    private var lastStuckA11yNoticeMs: Long = 0L
    private var lastRemoteA11yToastMs: Long = 0L
    @Volatile
    private var kvmAdbFallbackActiveMs: Long = 0L

    private fun isKvmAdbFallbackLive(): Boolean =
        System.currentTimeMillis() - kvmAdbFallbackActiveMs < 30_000L

    private fun ensureAccessibilityServiceOrNotify(): DuoAccessibilityService? {
        val svc = DuoAccessibilityService.instance
        if (svc != null) return svc
        val now = System.currentTimeMillis()
        val settingsEnabled = DuoAccessibilityService.isEnabledInOsSettings(context)
        if (settingsEnabled) {
            // Accessibility is ALREADY turned ON by the user in Android Settings, but OS hasn't bound it
            // (e.g., Android 9 AccessibilityManagerService CR FGSA DEAD after an app update).
            // Kick silent self-heal rebind + let Windows Host use seamless ADB KVM fallback — NEVER nag the user!
            DuoAccessibilityService.attemptSelfHealRebind(context)
            if (now - lastA11yAlertMs > 15_000L) {
                lastA11yAlertMs = now
                sendControl(
                    JSONObject()
                        .put("type", "accessibility_status")
                        .put("enabled", false)
                        .put("settingsEnabled", true)
                )
                DuoLogger.info(
                    "control",
                    "DuoAccessibilityService enabled in Settings but OS-unbound (adbFallback=${isKvmAdbFallbackLive()}) -> self-heal & silent fallback"
                )
            }
            // Only if Windows ADB fallback is NOT handling input after a short grace window, show ONE non-spamming hint (max 1x / 10 min)
            if (!isKvmAdbFallbackLive() && now - lastStuckA11yNoticeMs > 600_000L) {
                lastStuckA11yNoticeMs = now
                scope.launch {
                    delay(2500L)
                    if (DuoAccessibilityService.instance == null && !isKvmAdbFallbackLive()) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching {
                                android.widget.Toast.makeText(
                                    context.applicationContext,
                                    "Trợ năng DUO đã bật nhưng Android đang treo dịch vụ — khởi động lại máy nếu chuột không bấm được",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            }
            return null
        }

        if (isKvmAdbFallbackLive()) return null

        val everGranted = runCatching {
            context.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
                .getBoolean("a11y_granted_once", false)
        }.getOrDefault(false)

        if (now - lastA11yAlertMs > (if (everGranted) 120_000L else 15_000L)) {
            lastA11yAlertMs = now
            sendControl(
                JSONObject()
                    .put("type", "accessibility_status")
                    .put("enabled", false)
                    .put("settingsEnabled", false)
            )
            DuoLogger.warn("control", "Received input while DuoAccessibilityService is disabled in Settings (everGranted=$everGranted)")
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching {
                    android.widget.Toast.makeText(
                        context.applicationContext,
                        if (everGranted) {
                            "Hệ thống vừa tạm tắt Trợ năng DUO chạy nền — mở Cài đặt > Trợ năng để bật lại!"
                        } else {
                            "Bật Trợ năng 'DUO Remote Touch Control' để nhận chuột & phím!"
                        },
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        return null
    }

    fun showIdentifyOverlay(overlay: IdentifyOverlayState) {
        _identifyOverlay.value = overlay
        identifyDismissJob?.cancel()
        val waitMs = (overlay.expiresAtMs - System.currentTimeMillis()).coerceIn(1000L, 10000L)
        identifyDismissJob = scope.launch {
            delay(waitMs)
            if (_identifyOverlay.value?.expiresAtMs == overlay.expiresAtMs) {
                _identifyOverlay.value = null
            }
        }
    }

    fun refreshDisplayLayout() {
        if (_state.value.connected) {
            sendControl(JSONObject().put("type", "get_display_layout"))
        } else {
            _displayLayout.value = multiDisplayManager.buildDisplayLayout()
        }
    }

    fun applyDisplayLayout(nodes: List<DisplayNode>) {
        if (_state.value.connected) {
            val arr = JSONArray()
            nodes.forEach { n ->
                arr.put(
                    JSONObject()
                        .put("deviceId", n.deviceId)
                        .put("x", n.x)
                        .put("y", n.y)
                        .put("width", n.width)
                        .put("height", n.height)
                        .put("isPrimary", n.isPrimary)
                )
            }
            sendControl(JSONObject().put("type", "apply_display_layout").put("displays", arr))
        } else {
            val updates = nodes.map { it.toJson() }
            multiDisplayManager.applyDisplayLayout(updates)
            _displayLayout.value = peerHubServer.broadcastDisplayLayout()
        }
    }

    fun setDisplayAlias(deviceId: String, customName: String) {
        if (_state.value.connected) {
            sendControl(
                JSONObject()
                    .put("type", "set_display_alias")
                    .put("deviceId", deviceId)
                    .put("customName", customName)
            )
        } else {
            multiDisplayManager.setCustomAlias(deviceId, customName)
            _displayLayout.value = peerHubServer.broadcastDisplayLayout()
        }
    }

    fun triggerIdentifyDisplays(durationMs: Long = 3000L) {
        if (_state.value.connected) {
            sendControl(JSONObject().put("type", "identify_displays").put("durationMs", durationMs))
        } else {
            peerHubServer.triggerIdentifyDisplays(durationMs)
        }
    }

    private val seenOfferIds = java.util.Collections.synchronizedSet(HashSet<String>())

    fun dismissInstallerStatusBanner() {
        _installerStatusBanner.value = null
    }

    private fun postInstallerStatusBanner(msg: String) {
        _installerStatusBanner.value = msg
        scope.launch {
            delay(8500L)
            if (_installerStatusBanner.value == msg) {
                _installerStatusBanner.value = null
            }
        }
    }

    fun handleIncomingInstallerOffer(offer: InstallerPushOffer) {
        if (!seenOfferIds.add(offer.offerId)) return
        if (seenOfferIds.size > 50) seenOfferIds.clear()
        wakeAndroidScreen()
        DuoInstallerPush.showSystemNotification(context, offer)
        _installerProgress.value = null
        _incomingInstallerOffer.value = offer
        runCatching {
            val intent = Intent(context, Class.forName("com.duo.remote.MainActivity")).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            context.startActivity(intent)
        }
    }

    fun respondToInstallerOffer(accept: Boolean) {
        val offer = _incomingInstallerOffer.value ?: return
        if (!accept) {
            DuoInstallerPush.cancelSystemNotification(context)
            _incomingInstallerOffer.value = null
            _installerProgress.value = null
            DuoLogger.info("system", "Declined installer push offer ${offer.fileName} from ${offer.fromDeviceName}")
            scope.launch {
                DuoInstallerPush.reportDecisionToSender(offer, accepted = false, status = "declined")
            }
            return
        }
        scope.launch {
            val res = DuoInstallerPush.acceptAndInstallApk(context, offer) { prog ->
                _installerProgress.value = prog
            }
            if (res.isSuccess) {
                delay(2200L)
                _incomingInstallerOffer.value = null
                _installerProgress.value = null
            }
        }
    }

    private var controlWs: WebSocket? = null
    private var videoWs: WebSocket? = null
    private var audioWs: WebSocket? = null
    @Volatile private var sessionGeneration = 0L
    private var pingJob: Job? = null
    private var musicTickJob: Job? = null
    private var scheduledSyncPlayJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var usingDsdPlayer = false
    private var consecutiveDriftHits = 0
    private var consecutiveResyncs = 0
    private var filteredDriftMs = 0.0
    private var lastSyncSeekMs = 0L
    private var seekSettleUntilMs = 0L
    private var deviceSeekLeadMs = 0L
    @Volatile private var seekStallDetectedForTrack = false
    private var prepareGen = 0L
    private var preparedTrackTitle: String = ""
    private var lagSkippedLocal = false
    private var preparedTrackId: String = ""
    private var lastAudioSyncBeaconRxMs = 0L
    private var originAudioHostPeerId: String = ""
    private var originAudioHostIp: String = ""
    private var originAudioHostPort: Int = DuoProtocol.HUB_PORT
    private var currentAudioSyncHostPeerId: String = ""
    @Volatile
    private var audioSyncMembers: List<Triple<String, String, Int>> = emptyList() // (peerId, ip, slot)
    private var standbyBeaconJob: Job? = null
    private var failoverWatchdogJob: Job? = null
    private var lastStreamStartMs = 0L
    private var preMuteVolumeIdx = -1
    private var syncWifiLock: android.net.wifi.WifiManager.WifiLock? = null

    // Min-RTT NTP/PTP clock filter (Hires-DAC low-jitter multi-room clock lock: ±1-2ms on LAN!)
    private val clockOffsetSamples = ArrayDeque<Pair<Long, Long>>() // Pair(rttMs, offsetMs)

    private fun updateSyncWifiLock(active: Boolean) {
        runCatching {
            if (active) {
                if (syncWifiLock == null) {
                    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    syncWifiLock = wm?.createWifiLock(mode, "DUO:HiResMultiRoomSync")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (syncWifiLock?.isHeld == false) syncWifiLock?.acquire()
            } else {
                if (syncWifiLock?.isHeld == true) syncWifiLock?.release()
            }
        }
    }

    var onRequestMediaProjection: ((onGranted: () -> Unit) -> Unit)? = null
    var onRotateScreenRequested: ((rotation: String) -> Unit)? = null
    var onOpenAccessibilityRequested: (() -> Unit)? = null
    var onScreenBlankChanged: ((Boolean) -> Unit)? = null
    var onWakeScreenRequested: (() -> Unit)? = null
    var onKvmActiveChanged: ((Boolean) -> Unit)? = null

    val decoder = H264HardwareDecoder(
        onStats = { w, h, fps, mbps ->
            if (w > 0 && fps > 0) {
                val curLoad = _modeLoadingOverlay.value
                if (curLoad != null && curLoad.mode in setOf("extend", "duplicate", "second_only", "")) {
                    clearModeLoadingOverlay()
                }
            }
            _state.value = _state.value.copy(
                streamActive = true,
                streamDirection = "win_to_android",
                streamWidth = w,
                streamHeight = h,
                streamFps = fps,
                streamBitrateMbps = mbps
            )
            // Report real decoded FPS back to Host for per-display adaptive resolution optimization!
            if (_state.value.connected && w > 0) {
                sendControl(
                    JSONObject()
                        .put("type", "video_stats")
                        .put("width", w)
                        .put("height", h)
                        .put("fps", fps)
                        .put("bitrateMbps", mbps.toDouble())
                )
            }
            if (_state.value.projectMode == "second_only" && w > 0) {
                sendControl(
                    JSONObject()
                        .put("type", "second_screen_frame_ready")
                        .put("ready", true)
                        .put("mode", "second_only")
                )
            }
        },
        onRequestKeyframe = {
            sendControl(JSONObject().put("type", "request_keyframe"))
        }
    )

    private val usbLinkManager = com.duo.remote.network.AndroidUsbLinkManager(
        context = context,
        scope = scope,
        peerIdProvider = { stablePeerId },
        resolutionProvider = { getDeviceResolution() },
        onPeerConnected = { peer ->
            _usbCableActive.value = true
            _suppressOfflineHotspotPrompt.value = true
            _usbConnectPrompt.value = null
            peerHubServer.start()
            discovery.upsertUsbAndroidPeer(
                name = peer.deviceName,
                port = peer.localHubProxyPort,
                screenWidth = peer.screenWidth,
                screenHeight = peer.screenHeight,
                peerId = peer.peerId,
                version = peer.version
            )
            // Deterministic zero-race role pairing over direct Android <-> Android USB-C cable:
            // USB Host side acts as DUO Host #1, USB Accessory side auto-connects as Secondary Client (1-tap swappable anytime!).
            val st = _state.value
            if (peer.localUsbRole == "usb_accessory") {
                if (!st.connected && !st.connecting && _hostClients.value.isEmpty() && !usbAutoConnectSuppressed && !hostDisconnectedByUser) {
                    DuoLogger.info("network", "Direct USB-C (Accessory side) -> auto-connecting to ${peer.deviceName} via 127.0.0.1:${peer.localHubProxyPort}")
                    scope.launch {
                        delay(260L)
                        if (!_state.value.connected && !_state.value.connecting && _hostClients.value.isEmpty() && !usbAutoConnectSuppressed && !hostDisconnectedByUser) {
                            connect("127.0.0.1", peer.localHubProxyPort, userInitiated = false)
                        }
                    }
                }
            } else {
                if (!st.connected && !st.connecting) {
                    usbSessionHostLocked = true
                    _usbHostLocked.value = true
                    _state.value = st.copy(isActingAsHost = true, projectDirection = "android_to_win")
                    DuoLogger.info("network", "Direct USB-C (Host side) -> ready as DUO Host for ${peer.deviceName}")
                }
            }
        },
        onPeerDisconnected = {
            discovery.removeUsbAndroidPeerIfOffline()
            val st = _state.value
            if (st.connected && (st.hostIp == "127.0.0.1" || st.hostIp == "localhost") && st.hostPort == DuoProtocol.USB_PEER_HUB_PORT) {
                disconnect(userInitiated = false)
            }
            if (!_state.value.connected && _hostClients.value.isEmpty()) {
                _usbCableActive.value = false
                _suppressOfflineHotspotPrompt.value = false
            }
        }
    )

    fun handleUsbIntent(intent: android.content.Intent?) {
        usbLinkManager.handleUsbIntent(intent)
    }

    fun rescanDirectUsbLink() {
        usbLinkManager.scanNow()
    }

    fun isDirectUsbAndroidLinkActive(): Boolean = usbLinkManager.isLinkActive

    init {
        DuoLogger.info("system", "DUO Android v${AppUpdater.CURRENT_VERSION} initialized", "peerId=$stablePeerId")
        _state.value = _state.value.copy(localSystemVolumePct = readLocalSystemVolumePct())
        discovery.start()
        androidMusicServer.start()
        peerHubServer.start()
        usbLinkManager.start()
        _displayLayout.value = multiDisplayManager.buildDisplayLayout()
        refreshAndroidMusic()
        startMusicTicker()
        refreshNetTelemetry()
        startExternalNetworkMonitor()
        startUsbCableAutoMonitor()
        DuoAccessibilityService.startSettingsObserver(context)
        scope.launch {
            DuoAccessibilityService.isServiceEnabled.collect { enabled ->
                if (_state.value.connected) {
                    sendControl(
                        JSONObject()
                            .put("type", "accessibility_status")
                            .put("enabled", enabled)
                            .put("settingsEnabled", enabled || DuoAccessibilityService.isEnabledInOsSettings(context))
                    )
                }
            }
        }
        scope.launch {
            DuoAccessibilityService.isEnabledInSettings.collect { settingsOn ->
                if (_state.value.connected) {
                    sendControl(
                        JSONObject()
                            .put("type", "accessibility_status")
                            .put("enabled", DuoAccessibilityService.isServiceEnabled.value)
                            .put("settingsEnabled", settingsOn)
                    )
                }
            }
        }
        scope.launch {
            delay(1800L)
            DuoAccessibilityService.attemptSelfHealRebind(context)
        }
        // Pre-warm Intro MP4 page cache + hardware H.264 MediaPlayer in background so the VERY FIRST Intro has zero cold-start lag!
        com.duo.remote.media.IntroPreloader.warmUp(context, delayMs = 900L)
        runCatching {
            com.duo.remote.media.UsbAudioArbitrationProtocol.registerClaimReceiver(context.applicationContext, usbAudioArbReceiver)
            usbAudioArbRegistered = true
        }
        scope.launch {
            var lastKey = ""
            _state.collect { st ->
                val key = "${st.connected}|${st.hostName}|${st.projectMode}|${st.musicPlaying}|${st.liveAudioDirection}|${st.currentTrack?.id}|${st.localSystemVolumePct}|${st.musicPositionMs / 3000}"
                if (key != lastKey) {
                    lastKey = key
                    syncBackgroundRuntime(st, _transfers.value)
                }
            }
        }
        scope.launch {
            var lastTxActive = false
            _transfers.collect { list ->
                val activeTx = list.any { it.status == "transferring" }
                if (activeTx != lastTxActive) {
                    lastTxActive = activeTx
                    syncBackgroundRuntime(_state.value, list)
                }
            }
        }
        DuoAccessibilityService.onCustomSlotKeyPressed = { slot -> executeOrLearnCustomSlot(slot) }
        DuoAccessibilityService.onHardwareLearnKeyCaptured = { keyCode -> consumeLearningDpadKey(keyCode) }
        DuoAccessibilityService.onToggleAutoRotateFallback = { onRotateScreenRequested?.invoke("next") }
        DuoAccessibilityService.onClipboardCaptured = { clipText ->
            pushClipboardTextToPeers(clipText)
        }
        registerClipboardSyncListener()
        // Proactively revive any stuck Android 9 Accessibility binding (CR FGSA DEAD) right at startup
        DuoAccessibilityService.attemptSelfHealRebind(context)
    }

    @Volatile
    private var lastSyncedClipboardText: String = ""

    @Volatile
    private var lastSyncedClipboardKey: String = ""

    @Volatile
    private var lastRemoteClipboardAppliedMs: Long = 0L

    private fun getClipboardCacheDir(): File {
        val dir = File(context.cacheDir, "duo_clipboard")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun guessMimeFromName(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "apk" -> "application/vnd.android.package-archive"
            "pdf" -> "application/pdf"
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }

    private fun sha1Hex(bytes: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun registerClipboardSyncListener() {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
            cm.addPrimaryClipChangedListener {
                if (System.currentTimeMillis() - lastRemoteClipboardAppliedMs < 1100L) return@addPrimaryClipChangedListener
                syncHostClipboardNow(force = false)
            }
        }
    }

    fun readLocalClipboardText(): String {
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        }.getOrNull()?.take(524288).orEmpty()
    }

    fun applyIncomingClipboard(text: String) {
        if (text.isEmpty()) return
        val clipped = if (text.length > 524288) text.substring(0, 524288) else text
        val key = "text:${sha1Hex(clipped.toByteArray(Charsets.UTF_8))}"
        if (key == lastSyncedClipboardKey && System.currentTimeMillis() - lastRemoteClipboardAppliedMs < 1200L) {
            return
        }
        lastSyncedClipboardText = clipped
        lastSyncedClipboardKey = key
        lastRemoteClipboardAppliedMs = System.currentTimeMillis()
        scope.launch(Dispatchers.Main) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("duo_sync", clipped))
            }
            DuoAccessibilityService.instance?.writeClipboard(clipped)
        }
    }

    fun applyIncomingClipboardPayload(json: JSONObject, fallbackSourceIp: String = "") {
        val origin = json.optString("origin", "")
        if (origin.isNotBlank() && origin == stablePeerId) return
        val kind = json.optString(
            "kind",
            when {
                json.optString("dataBase64", "").isNotEmpty() -> "image"
                (json.optJSONArray("items")?.length() ?: 0) > 0 -> "files"
                else -> "text"
            }
        )
        val clipId = json.optString("clipId", "")
        if (clipId.isNotBlank() && clipId == lastSyncedClipboardKey && System.currentTimeMillis() - lastRemoteClipboardAppliedMs < 1500L) {
            return
        }

        if (kind == "text") {
            val text = json.optString("text", "")
            if (text.isNotEmpty()) {
                applyIncomingClipboard(text)
                if (_hostClients.value.isNotEmpty()) peerHubServer.broadcastClipboardPayload(json)
            }
            return
        }

        fun resolveDownloadUrl(downloadPath: String, sourceBase: String): String {
            if (downloadPath.startsWith("http://") || downloadPath.startsWith("https://")) return downloadPath
            val base = when {
                sourceBase.startsWith("http") -> sourceBase.trimEnd('/')
                _state.value.httpBaseUrl.startsWith("http") -> _state.value.httpBaseUrl.trimEnd('/')
                fallbackSourceIp.isNotBlank() -> "http://$fallbackSourceIp:${DuoProtocol.ANDROID_HUB_PORT}"
                else -> ""
            }
            if (base.isBlank()) return ""
            return "$base${if (downloadPath.startsWith("/")) "" else "/"}$downloadPath"
        }

        scope.launch(Dispatchers.IO) {
            if (kind == "image") {
                val b64 = json.optString("dataBase64", "")
                val rawBytes: ByteArray? = if (b64.isNotEmpty()) {
                    runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()
                } else {
                    val url = resolveDownloadUrl(json.optString("downloadPath", ""), json.optString("sourceHttpBase", ""))
                    if (url.isNotBlank()) {
                        runCatching {
                            fileHttp.newCall(Request.Builder().url(url).get().build()).execute().use { r ->
                                if (r.isSuccessful) r.body?.bytes() else null
                            }
                        }.getOrNull()
                    } else null
                }
                if (rawBytes == null || rawBytes.isEmpty()) return@launch
                val key = clipId.ifBlank { "image:${sha1Hex(rawBytes)}" }
                if (key == lastSyncedClipboardKey && System.currentTimeMillis() - lastRemoteClipboardAppliedMs < 1500L) return@launch
                lastSyncedClipboardKey = key
                lastRemoteClipboardAppliedMs = System.currentTimeMillis()

                val safeName = json.optString("fileName", "duo-clip-${System.currentTimeMillis()}.png")
                    .replace(Regex("""[<>:"/\\|?*]"""), "_")
                val outFile = File(getClipboardCacheDir(), safeName)
                outFile.writeBytes(rawBytes)
                val uri = runCatching {
                    androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                }.getOrNull() ?: return@launch
                withContext(Dispatchers.Main) {
                    runCatching {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newUri(context.contentResolver, "duo_image", uri))
                    }
                }
                if (_hostClients.value.isNotEmpty()) {
                    val hostedPath = peerHubServer.registerClipboardFile(outFile, safeName, json.optString("mime", "image/png"))
                    val relay = JSONObject(json.toString())
                    relay.put("sourceHttpBase", "http://${DuoInstallerPush.getLocalIpv4()}:${DuoProtocol.ANDROID_HUB_PORT}")
                    relay.put("downloadPath", hostedPath)
                    peerHubServer.broadcastClipboardPayload(relay)
                }
                DuoLogger.info("control", "Universal Clipboard received image (${rawBytes.size / 1024} KB)")
                return@launch
            }

            if (kind == "files") {
                val arr = json.optJSONArray("items") ?: return@launch
                val srcBase = json.optString("sourceHttpBase", "")
                val uris = mutableListOf<android.net.Uri>()
                val names = mutableListOf<String>()
                val relayItems = JSONArray()
                val stageDir = getClipboardCacheDir()
                val downloadsClipDir = File(
                    android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS),
                    "DUO/Clipboard"
                ).apply { runCatching { mkdirs() } }

                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val rawName = item.optString("name", "clip-${System.currentTimeMillis()}")
                        .replace(Regex("""[<>:"/\\|?*]"""), "_")
                    val dlPath = item.optString("downloadPath", "")
                    val url = if (dlPath.isNotBlank()) resolveDownloadUrl(dlPath, srcBase) else ""
                    if (url.isBlank()) continue
                    val outFile = File(stageDir, rawName)
                    val ok = runCatching {
                        fileHttp.newCall(Request.Builder().url(url).get().build()).execute().use { resp ->
                            if (!resp.isSuccessful) return@use false
                            resp.body?.byteStream()?.use { ins ->
                                outFile.outputStream().use { outs -> ins.copyTo(outs, 65536) }
                            } ?: return@use false
                            true
                        }
                    }.getOrDefault(false)
                    if (ok && outFile.exists()) {
                        runCatching { outFile.copyTo(File(downloadsClipDir, rawName), overwrite = true) }
                        val uri = runCatching {
                            androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                        }.getOrNull()
                        if (uri != null) {
                            uris.add(uri)
                            names.add(rawName)
                        }
                        val mime = item.optString("mime", guessMimeFromName(rawName))
                        val hostedPath = peerHubServer.registerClipboardFile(outFile, rawName, mime)
                        relayItems.put(
                            JSONObject()
                                .put("name", rawName)
                                .put("size", outFile.length())
                                .put("mime", mime)
                                .put("downloadPath", hostedPath)
                        )
                    }
                }
                if (uris.isEmpty()) return@launch
                val key = clipId.ifBlank { "files:${names.joinToString("|")}" }
                lastSyncedClipboardKey = key
                lastRemoteClipboardAppliedMs = System.currentTimeMillis()
                withContext(Dispatchers.Main) {
                    runCatching {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        val clip = android.content.ClipData.newUri(context.contentResolver, "duo_files", uris.first())
                        for (idx in 1 until uris.size) {
                            clip.addItem(android.content.ClipData.Item(uris[idx]))
                        }
                        cm?.setPrimaryClip(clip)
                    }
                    val label = if (names.size == 1) names.first() else "${names.size} tệp"
                    showFileReceivedToast("Clipboard: $label")
                }
                if (_hostClients.value.isNotEmpty() && relayItems.length() > 0) {
                    peerHubServer.broadcastClipboardPayload(
                        JSONObject()
                            .put("type", "clipboard_sync")
                            .put("kind", "files")
                            .put("mode", json.optString("mode", "copy"))
                            .put("clipId", key)
                            .put("origin", origin.ifBlank { stablePeerId })
                            .put("sourceHttpBase", "http://${DuoInstallerPush.getLocalIpv4()}:${DuoProtocol.ANDROID_HUB_PORT}")
                            .put("items", relayItems)
                            .put("ts", System.currentTimeMillis())
                    )
                }
            }
        }
    }

    private fun pushClipboardPayloadToPeers(payload: JSONObject) {
        if (_state.value.connected) {
            sendControl(payload)
        }
        peerHubServer.broadcastClipboardPayload(payload)
    }

    private fun pushClipboardTextToPeers(text: String, force: Boolean = false) {
        if (text.isEmpty()) return
        val clipped = if (text.length > 524288) text.substring(0, 524288) else text
        val key = "text:${sha1Hex(clipped.toByteArray(Charsets.UTF_8))}"
        if (!force && key == lastSyncedClipboardKey) return
        lastSyncedClipboardText = clipped
        lastSyncedClipboardKey = key
        val payload = JSONObject()
            .put("type", "clipboard_sync")
            .put("kind", "text")
            .put("clipId", key)
            .put("text", clipped)
            .put("origin", stablePeerId)
            .put("ts", System.currentTimeMillis())
        pushClipboardPayloadToPeers(payload)
    }

    fun copyInstalledAppToClipboard(packageName: String, appLabel: String) {
        scope.launch(Dispatchers.IO) {
            runCatching {
                val ai = context.packageManager.getApplicationInfo(packageName, 0)
                val srcApk = File(ai.sourceDir)
                if (!srcApk.exists()) return@launch
                val safeName = "${appLabel.ifBlank { packageName }.replace(Regex("""[<>:"/\\|?*]"""), "_")}.apk"
                val staged = File(getClipboardCacheDir(), safeName)
                srcApk.copyTo(staged, overwrite = true)
                val mime = "application/vnd.android.package-archive"
                val dlPath = peerHubServer.registerClipboardFile(staged, safeName, mime)
                val key = "files:copy:apk:$packageName:${staged.length()}"
                lastSyncedClipboardKey = key
                lastRemoteClipboardAppliedMs = System.currentTimeMillis()
                val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
                withContext(Dispatchers.Main) {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newUri(context.contentResolver, "duo_app", uri))
                    showFileReceivedToast("Đã copy ứng dụng $safeName")
                }
                val item = JSONObject()
                    .put("name", safeName)
                    .put("size", staged.length())
                    .put("mime", mime)
                    .put("isApp", true)
                    .put("packageName", packageName)
                    .put("downloadPath", dlPath)
                pushClipboardPayloadToPeers(
                    JSONObject()
                        .put("type", "clipboard_sync")
                        .put("kind", "files")
                        .put("mode", "copy")
                        .put("clipId", key)
                        .put("origin", stablePeerId)
                        .put("sourceHttpBase", "http://${DuoInstallerPush.getLocalIpv4()}:${DuoProtocol.ANDROID_HUB_PORT}")
                        .put("items", JSONArray().put(item))
                        .put("ts", System.currentTimeMillis())
                )
            }
        }
    }

    fun syncHostClipboardNow(force: Boolean = false) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val clip = runCatching { cm.primaryClip }.getOrNull() ?: return
        if (clip.itemCount <= 0) return

        // Priority 1: Copied Image / File / App URIs (content:// or file://)
        val uriList = mutableListOf<android.net.Uri>()
        for (i in 0 until clip.itemCount) {
            clip.getItemAt(i)?.uri?.let { uriList.add(it) }
        }
        if (uriList.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                val lanBase = "http://${DuoInstallerPush.getLocalIpv4()}:${DuoProtocol.ANDROID_HUB_PORT}"
                val stageDir = getClipboardCacheDir()
                val itemsArr = JSONArray()
                var singleImgFile: File? = null
                var singleImgMime = "image/png"
                var singleImgName = "duo-clip.png"
                val sigs = mutableListOf<String>()

                for (uri in uriList.take(15)) {
                    runCatching {
                        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
                        val queriedName = runCatching {
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                if (c.moveToFirst()) c.getString(0) else null
                            }
                        }.getOrNull()
                        val ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "bin"
                        val safeName = (queriedName?.takeIf { it.isNotBlank() } ?: "duo-clip-${System.currentTimeMillis()}.$ext")
                            .replace(Regex("""[<>:"/\\|?*]"""), "_")
                        val staged = File(stageDir, safeName)
                        context.contentResolver.openInputStream(uri)?.use { ins ->
                            staged.outputStream().use { outs -> ins.copyTo(outs, 65536) }
                        } ?: return@runCatching
                        if (!staged.exists() || staged.length() <= 0L) return@runCatching
                        val dlPath = peerHubServer.registerClipboardFile(staged, safeName, mime)
                        sigs.add("$safeName:${staged.length()}")
                        itemsArr.put(
                            JSONObject()
                                .put("name", safeName)
                                .put("size", staged.length())
                                .put("mime", mime)
                                .put("downloadPath", dlPath)
                        )
                        if (uriList.size == 1 && mime.startsWith("image/")) {
                            singleImgFile = staged
                            singleImgMime = mime
                            singleImgName = safeName
                        }
                    }
                }
                if (itemsArr.length() == 0) return@launch
                val imgF = singleImgFile
                if (imgF != null && imgF.length() <= 1_400_000L) {
                    val bytes = imgF.readBytes()
                    val key = "image:${sha1Hex(bytes)}"
                    if (!force && key == lastSyncedClipboardKey) return@launch
                    lastSyncedClipboardKey = key
                    val firstItem = itemsArr.getJSONObject(0)
                    pushClipboardPayloadToPeers(
                        JSONObject()
                            .put("type", "clipboard_sync")
                            .put("kind", "image")
                            .put("clipId", key)
                            .put("fileName", singleImgName)
                            .put("mime", singleImgMime)
                            .put("size", bytes.size)
                            .put("dataBase64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                            .put("sourceHttpBase", lanBase)
                            .put("downloadPath", firstItem.optString("downloadPath", ""))
                            .put("origin", stablePeerId)
                            .put("ts", System.currentTimeMillis())
                    )
                } else {
                    val key = "files:copy:${sigs.joinToString(",")}"
                    if (!force && key == lastSyncedClipboardKey) return@launch
                    lastSyncedClipboardKey = key
                    pushClipboardPayloadToPeers(
                        JSONObject()
                            .put("type", "clipboard_sync")
                            .put("kind", "files")
                            .put("mode", "copy")
                            .put("clipId", key)
                            .put("origin", stablePeerId)
                            .put("sourceHttpBase", lanBase)
                            .put("items", itemsArr)
                            .put("ts", System.currentTimeMillis())
                    )
                }
            }
            return
        }

        // Priority 2: Plain Text
        val text = readLocalClipboardText()
        if (text.isNotEmpty()) {
            pushClipboardTextToPeers(text, force = force)
        }
    }

    fun sendCopyToRemote() {
        if (_state.value.remoteOs == "android") sendKeyToWindows("Copy")
        else sendWinShortcut("copy")
    }

    fun sendCutToRemote() {
        if (_state.value.remoteOs == "android") sendKeyToWindows("Cut")
        else sendWinShortcut("cut")
    }

    fun sendSelectAllToRemote() {
        if (_state.value.remoteOs == "android") sendKeyToWindows("SelectAll")
        else sendWinShortcut("select_all")
    }

    fun sendUndoToRemote() {
        if (_state.value.remoteOs == "android") sendKeyToWindows("Undo")
        else sendWinShortcut("undo")
    }

    fun sendRedoToRemote() {
        if (_state.value.remoteOs == "android") sendKeyToWindows("Redo")
        else sendWinShortcut("redo")
    }

    fun sendPasteToRemote() {
        val clip = readLocalClipboardText()
        if (clip.isNotEmpty()) {
            pushClipboardTextToPeers(clip, force = true)
        }
        if (_state.value.remoteOs == "android") {
            sendControl(
                JSONObject()
                    .put("type", "key")
                    .put("action", "press")
                    .put("key", "Paste")
                    .put("code", "KeyV")
                    .apply { if (clip.isNotEmpty()) put("text", clip) }
            )
        } else {
            sendControl(
                JSONObject()
                    .put("type", "win_shortcut")
                    .put("shortcut", "paste")
                    .apply { if (clip.isNotEmpty()) put("text", clip) }
            )
        }
    }

    fun dismissKeymapGuide3s() {
        keymap3sDismissJob?.cancel()
        _showKeymapGuide3s.value = false
    }

    fun triggerFirstPairingKeymapGuideIfNeeded() {
        if (prefsStore.keymapGuideSeen.value) return
        prefsStore.markKeymapGuideSeen()
        _showKeymapGuide3s.value = true
        keymap3sDismissJob?.cancel()
        keymap3sDismissJob = scope.launch {
            delay(3000L)
            _showKeymapGuide3s.value = false
        }
    }

    fun startLearnDpadKey(slot: String) {
        val clean = if (slot in listOf("F8", "F9", "F10", "F11", "F12")) slot else return
        _learningDpadSlot.value = clean
        learnDpadTimeoutJob?.cancel()
        learnDpadTimeoutJob = scope.launch {
            delay(12_000L)
            if (_learningDpadSlot.value == clean) {
                _learningDpadSlot.value = null
                syncCustomKeysToHost()
            }
        }
        syncCustomKeysToHost()
        DuoAccessibilityService.instance?.showFeedbackToast("Đang chờ học $clean — Bấm 1 nút trên D-Pad Android...")
    }

    fun cancelLearnDpadKey() {
        learnDpadTimeoutJob?.cancel()
        _learningDpadSlot.value = null
        syncCustomKeysToHost()
    }

    fun consumeLearningDpadKey(keyCode: Int): Boolean {
        val slot = _learningDpadSlot.value ?: return false
        if (keyCode == android.view.KeyEvent.KEYCODE_UNKNOWN) return false
        learnDpadTimeoutJob?.cancel()
        _learningDpadSlot.value = null
        val niceName = android.view.KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
        prefsStore.setCustomKeyBinding(
            DuoCustomKeyBinding(
                slot = slot,
                kind = "android_key",
                action = keyCode.toString(),
                label = "D-Pad: $niceName"
            )
        )
        syncCustomKeysToHost()
        DuoAccessibilityService.instance?.showFeedbackToast("Đã học phím $niceName → $slot")
        return true
    }

    fun assignCustomKeyPreset(slot: String, kind: String, action: String, label: String) {
        if (slot !in listOf("F8", "F9", "F10", "F11", "F12")) return
        if (_learningDpadSlot.value == slot) {
            learnDpadTimeoutJob?.cancel()
            _learningDpadSlot.value = null
        }
        prefsStore.setCustomKeyBinding(DuoCustomKeyBinding(slot, kind, action, label))
        syncCustomKeysToHost()
        DuoAccessibilityService.instance?.showFeedbackToast("$slot → $label")
    }

    fun executeOrLearnCustomSlot(slot: String) {
        val binding = prefsStore.customKeyBindings.value[slot]
        if (binding == null || binding.kind == "unassigned" || binding.action.isBlank()) {
            startLearnDpadKey(slot)
            return
        }
        when (binding.kind) {
            "android_action" -> DuoAccessibilityService.instance?.handleSystemAction(binding.action)
            "android_key" -> binding.action.toIntOrNull()?.let { DuoAccessibilityService.instance?.dispatchAndroidKeyCode(it) }
        }
    }

    fun syncCustomKeysToHost() {
        if (!_state.value.connected) return
        val obj = JSONObject()
        prefsStore.customKeyBindings.value.forEach { (slot, b) ->
            obj.put(
                slot,
                JSONObject()
                    .put("kind", b.kind)
                    .put("action", b.action)
                    .put("label", b.label)
            )
        }
        sendControl(
            JSONObject()
                .put("type", "custom_keys_state")
                .put("bindings", obj)
                .put("learningSlot", _learningDpadSlot.value ?: "")
        )
    }

    private fun syncBackgroundRuntime(st: DuoUiState, tx: List<TransferRecord>) {
        val activeTx = tx.any { it.status == "transferring" }
        val parts = mutableListOf<String>()
        if (st.projectMode == "kvm") parts.add("KVM")
        if (st.musicPlaying) parts.add("Nhạc")
        if (activeTx) parts.add("Truyền file")
        if (parts.isEmpty() && st.connected) parts.add(st.hostName)
        val summary = if (parts.isNotEmpty()) {
            "Đang chạy nền: ${parts.joinToString(" · ")}"
        } else {
            "DUO đang chạy nền (Chống tự ngủ · hoạt động khi tắt màn hình)"
        }
        // Keep DuoBackgroundService + WakeLock + WifiLock alive while DUO is open (even when idle or screen off).
        DuoBackgroundService.syncState(context, true, summary)
        // Keep Google Maps / Lockscreen / Notification Music controls synchronized with active playback
        com.duo.remote.media.DuoMediaBrowserService.syncFromState(context, st)
    }

    fun getAllMusicTracks(): List<TrackInfo> = _windowsTracks.value + _androidTracks.value

    fun refreshAndroidMusicLibrary() {
        val list = androidMusicServer.scanLocalMusic()
        _androidTracks.value = list
        com.duo.remote.media.DuoMediaBrowserService.notifyLibraryChanged()
        if (_state.value.connected) syncAndroidMusicToHost()
    }

    fun syncLocalVolumePctFromSystem(pct: Int) {
        val clean = pct.coerceIn(0, 100)
        if (_state.value.localSystemVolumePct != clean) {
            _state.value = _state.value.copy(localSystemVolumePct = clean)
        }
    }

    fun adjustMusicVolumeStep(direction: Int) {
        val act = if (direction >= 0) "up" else "down"
        val (applied, isMuted) = handleLocalHardwareVolumeCommand(act, 0, false)
        if (_state.value.connected) {
            sendControl(
                JSONObject()
                    .put("type", "source_volume_state")
                    .put("source", "android")
                    .put("level", applied)
                    .put("muted", isMuted)
            )
        }
        com.duo.remote.media.DuoMediaBrowserService.syncFromState(context, _state.value)
    }

    fun toggleLocalMusicMute() {
        val currentlyMuted = readLocalSystemVolumePct() == 0
        val (applied, isMuted) = handleLocalHardwareVolumeCommand("mute", 0, !currentlyMuted)
        if (_state.value.connected) {
            sendControl(
                JSONObject()
                    .put("type", "source_volume_state")
                    .put("source", "android")
                    .put("level", applied)
                    .put("muted", isMuted)
            )
        }
        com.duo.remote.media.DuoMediaBrowserService.syncFromState(context, _state.value)
    }

    fun seekMusicFromControl(positionMs: Int) {
        val target = positionMs.coerceAtLeast(0)
        val st = _state.value
        if (st.connected && st.remoteOs == "windows") {
            sendControl(
                JSONObject()
                    .put("type", "music_remote_control")
                    .put("action", "seek")
                    .put("positionMs", target)
            )
            _state.value = st.copy(musicPositionMs = target)
            return
        }
        if (usingDsdPlayer) {
            // DSD player handles position via stream; update state
            _state.value = st.copy(musicPositionMs = target)
            return
        }
        runCatching {
            mediaPlayer?.let { mp ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    mp.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
                } else {
                    mp.seekTo(target)
                }
            }
        }
        _state.value = st.copy(musicPositionMs = target)
    }

    fun removeDiscoveredHost(ip: String) {
        discovery.removeHost(ip)
    }

    fun refreshNetTelemetry() {
        val tel = netMesh.inspectHardwareLinks()
        _state.value = _state.value.copy(
            netTelemetry = tel,
            netMeshActive = tel.sharingActive,
            musicCachedMb = streamCache.totalCachedBytes() / (1024f * 1024f)
        )
    }

    fun refreshAndroidMusic() {
        scope.launch {
            val list = androidMusicServer.scanLocalMusic()
            _androidTracks.value = list
            com.duo.remote.media.DuoMediaBrowserService.notifyLibraryChanged()
            if (_state.value.connected) syncAndroidMusicToHost()
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        decoder.attachSurface(surface)
    }

    private fun isUsbEthernetPeerIp(ip: String): Boolean {
        val clean = ip.trim()
        if (clean.startsWith("192.168.42.")) return true
        val parts = clean.split('.')
        if (parts.size != 4) return false
        val targetPrefix = "${parts[0]}.${parts[1]}.${parts[2]}."
        return runCatching {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val n = nif.name.orEmpty().lowercase()
                if (n.startsWith("usb") || n.startsWith("rndis") || n.startsWith("ncm")) {
                    for (ia in nif.interfaceAddresses) {
                        val ha = (ia.address as? java.net.Inet4Address)?.hostAddress ?: continue
                        if (ha.startsWith(targetPrefix)) return@runCatching true
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    fun connect(ip: String, port: Int = DuoProtocol.HUB_PORT, userInitiated: Boolean = true) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty()) return
        val isUsbTarget = cleanIp == "127.0.0.1" || cleanIp == "localhost" || isUsbEthernetPeerIp(cleanIp)
        if (userInitiated) {
            hostDisconnectedByUser = false
            usbAutoConnectSuppressed = false
        }
        if (isUsbTarget) {
            if (userInitiated) usbAutoConnectSuppressed = false
            _usbCableActive.value = true
            _suppressOfflineHotspotPrompt.value = true
        }
        discovery.clearDismissedIp(cleanIp)
        if (cleanIp.startsWith("http://") || cleanIp.startsWith("https://") || cleanIp.startsWith("ws://") || cleanIp.startsWith("wss://")) {
            connectDirectUrl(cleanIp)
            return
        }
        val transportLabel = when {
            isUsbTarget -> "USB 0ms"
            cleanIp.startsWith("192.168.49.") -> "Wi-Fi Direct"
            cleanIp.startsWith("192.168.137.") || cleanIp.startsWith("192.168.43.") -> "Hotspot"
            !_hasExternalNetwork.value || hotspotManager.state.value.active -> "Hotspot"
            else -> "LAN Wi-Fi"
        }
        val pid = URLEncoder.encode(stablePeerId, "UTF-8")
        val modeQs = if (userInitiated) "&manual=1" else "&auto=1"
        openSessionSockets(
            controlUrl = "ws://$cleanIp:$port/ws/control?role=peer&peerId=$pid$modeQs",
            videoUrl = "ws://$cleanIp:$port/ws/video?role=peer&peerId=$pid",
            audioUrl = "ws://$cleanIp:$port/ws/audio?role=peer&peerId=$pid",
            httpBase = "http://$cleanIp:$port",
            hostLabel = cleanIp,
            port = port,
            transportLabel = transportLabel,
            remoteDeviceId = "",
            allowNetMesh = true,
            userInitiated = userInitiated
        )
    }

    fun connectDirectUrl(
        rawUrl: String,
        internetToken: String = "",
        remoteDeviceId: String = "",
        remoteHostName: String = ""
    ) {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return
        activeInternetToken = internetToken.trim()
        val httpBase = when {
            trimmed.startsWith("https://") || trimmed.startsWith("http://") -> trimmed
            trimmed.startsWith("wss://") -> "https://" + trimmed.removePrefix("wss://")
            trimmed.startsWith("ws://") -> "http://" + trimmed.removePrefix("ws://")
            else -> "https://$trimmed"
        }
        val wsBase = if (httpBase.startsWith("https://")) {
            "wss://" + httpBase.removePrefix("https://")
        } else {
            "ws://" + httpBase.removePrefix("http://")
        }
        val pid = URLEncoder.encode(stablePeerId, "UTF-8")
        val tokQs = if (activeInternetToken.isNotEmpty()) {
            "&itoken=${URLEncoder.encode(activeInternetToken, "UTF-8")}"
        } else ""
        openSessionSockets(
            controlUrl = "$wsBase/ws/control?role=peer&peerId=$pid$tokQs",
            videoUrl = "$wsBase/ws/video?role=peer&peerId=$pid$tokQs",
            audioUrl = "$wsBase/ws/audio?role=peer&peerId=$pid$tokQs",
            httpBase = httpBase,
            hostLabel = remoteHostName.ifBlank { remoteDeviceId.ifBlank { httpBase } },
            port = 443,
            transportLabel = "Global WAN",
            remoteDeviceId = remoteDeviceId,
            allowNetMesh = false // Strictly excluded on online WAN mode!
        )
    }

    /**
     * Zero-Config Internet / 4G Remote Control:
     * Resolves a remote DUO Host using ONLY its 9-digit Device ID + Password over encrypted MQTT rendezvous,
     * then connects directly over TLS Cloudflare Quick Tunnel with rotating access token (0 VPS needed!).
     */
    fun connectInternetRemote(rawDeviceId: String, rawPassword: String, remember: Boolean = true) {
        val cleanId = com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(rawDeviceId)
        val pass = rawPassword.trim()
        if (cleanId.length < 6 || pass.isEmpty()) {
            _internetError.value = "Vui lòng nhập đầy đủ Mã máy (9 số) và Mật khẩu."
            return
        }
        if (_internetResolving.value) return
        _internetResolving.value = true
        _internetError.value = null
        scope.launch {
            try {
                when (val res = com.duo.remote.network.InternetRemoteResolver.resolve(okHttp, cleanId, pass)) {
                    is com.duo.remote.network.InternetResolveResult.Success -> {
                        val formatted = com.duo.remote.network.InternetRemoteResolver.formatDeviceIdSpaced(cleanId)
                        if (remember) {
                            val existing = _savedInternetPeers.value.filter {
                                com.duo.remote.network.InternetRemoteResolver.normalizeDeviceIdDigits(it.deviceId) != cleanId
                            }
                            persistSavedInternetPeers(
                                listOf(
                                    com.duo.remote.network.SavedInternetPeer(
                                        deviceId = formatted,
                                        password = pass,
                                        deviceName = res.deviceName.ifBlank { formatted },
                                        savedAt = System.currentTimeMillis()
                                    )
                                ) + existing
                            )
                        }
                        val irohPort = tryStartIrohProxy(res.irohAddr, res.token, "hub")
                        if (irohPort > 0) {
                            if (activeIrohHubPort > 0) com.duo.remote.network.DuoIrohBridge.stopProxy(activeIrohHubPort)
                            activeIrohHubPort = irohPort
                            DuoLogger.info("network", "Internet 4G resolved $formatted (${res.deviceName}) -> connecting Iroh P2P QUIC")
                            connectDirectUrl(
                                rawUrl = "http://127.0.0.1:$irohPort",
                                internetToken = res.token,
                                remoteDeviceId = formatted,
                                remoteHostName = res.deviceName.ifBlank { formatted }
                            )
                        } else {
                            DuoLogger.info("network", "Internet 4G resolved $formatted (${res.deviceName}) -> connecting TLS tunnel")
                            connectDirectUrl(
                                rawUrl = res.url,
                                internetToken = res.token,
                                remoteDeviceId = formatted,
                                remoteHostName = res.deviceName.ifBlank { formatted }
                            )
                        }
                    }
                    is com.duo.remote.network.InternetResolveResult.Failure -> {
                        _internetError.value = res.message
                        DuoLogger.warn("network", "Internet 4G resolve failed (${res.errorCode}): ${res.message}")
                    }
                }
            } finally {
                _internetResolving.value = false
            }
        }
    }

    fun connectViaRelay(relayUrl: String, remoteDeviceId: String) {
        val cleanRelay = relayUrl.trim().trimEnd('/')
        val roomKey = remoteDeviceId.replace(Regex("[^0-9A-Za-z]"), "").uppercase()
        if (cleanRelay.isEmpty() || roomKey.isEmpty()) {
            _state.value = _state.value.copy(errorMsg = "Enter both Cloud Relay URL and 9-digit Device ID.")
            return
        }
        authManager.saveRelayConfig(cleanRelay, remoteDeviceId)

        val httpRelay = when {
            cleanRelay.startsWith("https://") || cleanRelay.startsWith("http://") -> cleanRelay
            cleanRelay.startsWith("wss://") -> "https://" + cleanRelay.removePrefix("wss://")
            cleanRelay.startsWith("ws://") -> "http://" + cleanRelay.removePrefix("ws://")
            else -> "https://$cleanRelay"
        }
        val wsRelay = if (httpRelay.startsWith("https://")) {
            "wss://" + httpRelay.removePrefix("https://")
        } else {
            "ws://" + httpRelay.removePrefix("http://")
        }
        val token = authManager.session.value?.token ?: ""
        val qs = "room=${URLEncoder.encode(roomKey, "UTF-8")}&role=peer&token=${URLEncoder.encode(token, "UTF-8")}"

        openSessionSockets(
            controlUrl = "$wsRelay/relay/control?$qs",
            videoUrl = "$wsRelay/relay/video?$qs",
            audioUrl = "$wsRelay/relay/audio?$qs",
            httpBase = "$httpRelay/relay/proxy/$roomKey",
            hostLabel = remoteDeviceId.trim(),
            port = 443,
            transportLabel = "Global WAN",
            remoteDeviceId = remoteDeviceId.trim(),
            allowNetMesh = false // Strictly excluded on online cloud-auth remote mode!
        )
    }

    private fun openSessionSockets(
        controlUrl: String,
        videoUrl: String,
        audioUrl: String,
        httpBase: String,
        hostLabel: String,
        port: Int,
        transportLabel: String,
        remoteDeviceId: String,
        allowNetMesh: Boolean,
        userInitiated: Boolean = true
    ) {
        disconnect(userInitiated = false, notifyHost = false)
        val gen = ++sessionGeneration
        if (allowNetMesh) netMesh.startProxy() else netMesh.stopProxy()
        if (allowNetMesh && hostLabel != "127.0.0.1" && hostLabel != "localhost" && !hostLabel.contains("://")) {
            ptpClock.startClient(hostLabel, DuoProtocol.PTP_PORT)
        } else {
            val winLan = discovery.hosts.value.firstOrNull { it.os == "windows" && it.online && it.ip.isNotBlank() }?.ip
            if (!winLan.isNullOrBlank()) ptpClock.startClient(winLan, DuoProtocol.PTP_PORT)
        }
        val tel = netMesh.inspectHardwareLinks()

        _state.value = _state.value.copy(
            connecting = true,
            connected = false,
            hostIp = hostLabel,
            hostPort = port,
            httpBaseUrl = httpBase.trimEnd('/'),
            remoteDeviceId = remoteDeviceId,
            transport = transportLabel,
            netMeshActive = allowNetMesh && tel.sharingActive,
            netTelemetry = tel,
            errorMsg = null
        )

        controlWs = okHttp.newWebSocket(
            Request.Builder().url(controlUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket !== controlWs) return
                    val (sw, sh) = getDeviceResolution()
                    val netTel = netMesh.inspectHardwareLinks()
                    DuoLogger.info("network", "Connected to $hostLabel:$port ($transportLabel)")
                    _state.value = _state.value.copy(
                        connected = true,
                        connecting = false,
                        netTelemetry = netTel,
                        netMeshActive = allowNetMesh && netTel.sharingActive,
                        errorMsg = null
                    )
                    resumeAllPausedTransfers()
                    val hz = getDeviceRefreshRate()
                    sendControl(
                        JSONObject().apply {
                            put("type", "hello")
                            put("peerId", stablePeerId)
                            put("deviceName", Build.MODEL ?: "Android")
                            put("deviceModel", Build.MODEL ?: "Android")
                            put("os", "android")
                            put("version", AppUpdater.CURRENT_VERSION)
                            put("screenWidth", sw)
                            put("screenHeight", sh)
                            put("refreshRate", hz)
                            put("androidHttpPort", DuoProtocol.ANDROID_MEDIA_PORT)
                            put("meshProxyPort", NetMeshEngine.PROXY_PORT)
                            put("netInterfaces", JSONArray(netTel.interfaces))
                            put("estimatedMbps", netTel.estimatedMbps)
                            put("accessibilityEnabled", DuoAccessibilityService.isServiceEnabled.value)
                            put(
                                "accessibilitySettingsEnabled",
                                DuoAccessibilityService.isServiceEnabled.value ||
                                    DuoAccessibilityService.isEnabledInOsSettings(context)
                            )
                            if (persistedHardwareSerial.isNotBlank()) {
                                put("hardwareSerial", persistedHardwareSerial)
                            }
                            put("userInitiated", userInitiated)
                            put("autoReconnect", !userInitiated)
                            if (hostLabel == "127.0.0.1" || hostLabel == "localhost") {
                                put("transport", "usb")
                                if (lastKnownUsbSerial.isNotBlank()) put("usbSerial", lastKnownUsbSerial)
                            }
                        }
                    )
                    syncAndroidMusicToHost()
                    val pendingSerial = pendingUsbDecisionSerial
                    if (pendingSerial != null) {
                        pendingUsbDecisionSerial = null
                        val role = pendingUsbDecisionRole
                        pendingUsbDecisionRole = "client"
                        val lanIp = DuoInstallerPush.getLocalIpv4()
                        sendControl(
                            JSONObject()
                                .put("type", "usb_connect_decision")
                                .put("accepted", pendingUsbDecisionAccepted)
                                .put("role", role)
                                .put("hostIp", lanIp)
                                .put("hostPort", DuoProtocol.ANDROID_HUB_PORT)
                                .put("usbSerial", pendingSerial)
                        )
                    }
                    syncCustomKeysToHost()
                    val smartPending = pendingSmartAction
                    if (smartPending != null) {
                        pendingSmartAction = null
                        val (act, openDisplayCb) = smartPending
                        scope.launch {
                            delay(220L)
                            if (_state.value.connected) {
                                if (act == "extend") {
                                    requestProjectMode("extend", "win_to_android")
                                } else if (!_state.value.streamActive) {
                                    startControlWindows()
                                }
                                withContext(Dispatchers.Main) { openDisplayCb() }
                            }
                            _smartConnectingKey.value = null
                            _smartStatusHint.value = ""
                        }
                    }
                    // Report initial Android media volume so Host's multi-device volume mixer is accurate right away!
                    val (initVol, initMuted) = handleLocalHardwareVolumeCommand("get", 80, false)
                    sendControl(
                        JSONObject()
                            .put("type", "source_volume_state")
                            .put("source", "android")
                            .put("level", initVol)
                            .put("muted", initMuted)
                    )
                    startPingAndClockSyncLoop(allowNetMesh)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (webSocket !== controlWs) return
                    handleControlMessage(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    // Ignore callbacks from already-closed or superseded WebSockets (e.g. intentional disconnect / peer switch)
                    if (webSocket !== controlWs) return
                    val wasConnected = _state.value.connected
                    val detail = buildString {
                        append(t.javaClass.simpleName)
                        val msg = t.message?.takeIf { it.isNotBlank() }
                        if (msg != null) {
                            append(": ").append(msg)
                        } else if (response != null) {
                            append(" (HTTP ").append(response.code).append(' ').append(response.message).append(')')
                        }
                    }
                    audioEngine.stopPlayback()
                    decoder.reset()
                    if (wasConnected && (t is java.io.EOFException || t is java.net.SocketException)) {
                        DuoLogger.warn("network", "Host closed connection ($detail) — will auto-reconnect", hostLabel)
                    } else {
                        DuoLogger.error("network", "WebSocket connection failed: $detail", hostLabel)
                    }
                    val wasKvm = _state.value.projectMode == "kvm"
                    _state.value = _state.value.copy(
                        connected = false,
                        connecting = false,
                        streamActive = false,
                        projectMode = if (wasKvm) "source_only" else _state.value.projectMode,
                        errorMsg = if (wasConnected) null else detail
                    )
                    if (wasKvm) {
                        onKvmActiveChanged?.invoke(false)
                    }
                    if (wasConnected && !hostDisconnectedByUser && transportLabel != "Global WAN" && hostLabel.isNotBlank()) {
                        val targetIp = hostLabel
                        val targetPort = port
                        val failGen = gen
                        scope.launch {
                            delay(2200L)
                            if (
                                failGen == sessionGeneration &&
                                !hostDisconnectedByUser &&
                                !_state.value.connected &&
                                !_state.value.connecting &&
                                _state.value.hostIp == targetIp
                            ) {
                                connect(targetIp, targetPort, userInitiated = false)
                            }
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket !== controlWs) return
                    DuoLogger.info("network", "Connection closed ($code)", reason)
                    if (code == 4001 || reason == "user_disconnect") {
                        hostDisconnectedByUser = true
                        usbAutoConnectSuppressed = true
                    }
                    val wasKvm = _state.value.projectMode == "kvm"
                    _state.value = _state.value.copy(
                        connected = false,
                        connecting = false,
                        streamActive = false,
                        projectMode = if (wasKvm) "source_only" else _state.value.projectMode
                    )
                    if (wasKvm) {
                        onKvmActiveChanged?.invoke(false)
                    }
                }
            }
        )

        openVideoWebSocket(gen, videoUrl)
        openAudioWebSocket(gen, audioUrl)
    }

    private fun openVideoWebSocket(gen: Long, videoUrl: String) {
        if (gen != sessionGeneration) return
        videoWs = okHttp.newWebSocket(
            Request.Builder().url(videoUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    if (webSocket !== videoWs || gen != sessionGeneration) return
                    DuoLogger.info("video", "Video channel connected")
                    val st = _state.value
                    if (st.streamActive || st.projectMode in listOf("duplicate", "extend", "second_only")) {
                        sendControl(JSONObject().put("type", "request_keyframe"))
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (webSocket !== videoWs) return
                    val pkt = DuoProtocol.unpackVideoFrame(bytes.toByteArray()) ?: return
                    decoder.feedPacket(pkt)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket !== videoWs || gen != sessionGeneration) return
                    videoWs = null
                    DuoLogger.warn("video", "Video channel error: ${t.message ?: t.javaClass.simpleName} — reconnecting")
                    scope.launch {
                        delay(900L)
                        if (gen == sessionGeneration && controlWs != null) {
                            openVideoWebSocket(gen, videoUrl)
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket !== videoWs || gen != sessionGeneration) return
                    videoWs = null
                    if (code != 1000 && controlWs != null) {
                        scope.launch {
                            delay(900L)
                            if (gen == sessionGeneration && controlWs != null) {
                                openVideoWebSocket(gen, videoUrl)
                            }
                        }
                    }
                }
            }
        )
    }

    private fun openAudioWebSocket(gen: Long, audioUrl: String) {
        if (gen != sessionGeneration) return
        audioWs = okHttp.newWebSocket(
            Request.Builder().url(audioUrl).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    if (webSocket !== audioWs) return
                    val raw = bytes.toByteArray()
                    if (raw.size > 32 &&
                        raw[0] == 0x44.toByte() && raw[1] == 0x55.toByte() &&
                        raw[2] == 0x4F.toByte() && raw[3] == 0x53.toByte()
                    ) {
                        val syncPkt = DuoProtocol.unpackSyncAudioFrame(raw) ?: return
                        sampleSyncEngine.pushSyncPcmPacket(
                            syncPkt.trackGen,
                            syncPkt.sampleRate,
                            syncPkt.channels,
                            syncPkt.frameIndex,
                            syncPkt.pcmBytes
                        )
                        return
                    }
                    val st = _state.value
                    val expectingAudio =
                        st.liveAudioDirection == "win_to_android" ||
                            (st.streamActive && st.streamDirection == "win_to_android")
                    if (!expectingAudio) return
                    val pkt = DuoProtocol.unpackAudioFrame(raw) ?: return
                    audioEngine.writeIncomingAudio(pkt)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (webSocket !== audioWs || gen != sessionGeneration) return
                    audioWs = null
                    scope.launch {
                        delay(1200L)
                        if (gen == sessionGeneration && controlWs != null) {
                            openAudioWebSocket(gen, audioUrl)
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (webSocket !== audioWs || gen != sessionGeneration) return
                    audioWs = null
                    if (code != 1000 && controlWs != null) {
                        scope.launch {
                            delay(1200L)
                            if (gen == sessionGeneration && controlWs != null) {
                                openAudioWebSocket(gen, audioUrl)
                            }
                        }
                    }
                }
            }
        )
    }

    fun toggleLocalNetSharing(enable: Boolean) {
        if (_state.value.transport == "Global WAN") {
            netMesh.stopProxy()
            _state.value = _state.value.copy(netMeshActive = false)
            return
        }
        if (enable) netMesh.startProxy() else netMesh.stopProxy()
        val tel = netMesh.inspectHardwareLinks()
        _state.value = _state.value.copy(netMeshActive = tel.sharingActive, netTelemetry = tel)
        sendControl(
            JSONObject().apply {
                put("type", "net_telemetry")
                put("interfaces", JSONArray(tel.interfaces))
                put("estimatedMbps", tel.estimatedMbps)
                put("proxyPort", tel.proxyPort)
                put("sharingEnabled", tel.sharingActive)
            }
        )
    }

    fun notifyOrientationChanged(rotation: Int = 0) {
        if (!_state.value.connected) return
        val (sw, sh) = getDeviceResolution()
        sendControl(
            JSONObject().apply {
                put("type", "device_orientation")
                put("width", sw)
                put("height", sh)
                put("rotation", rotation)
            }
        )
        // If actively mirroring Android -> Windows, ONLY restart when orientation actually flipped or aspect changed > 5%
        // (prevents EMUI/MIUI keyboard/inset onConfigurationChanged bursts from restarting & stretching the stream!).
        val st = _state.value
        val svc = DuoCaptureService.instance
        val streamingLocally = (svc != null && svc.isVideoStreaming()) || standaloneA11yEncoder != null
        if (st.streamActive && st.streamDirection == "android_to_win" && streamingLocally) {
            val prevLandscape = st.streamWidth >= st.streamHeight
            val nextLandscape = sw >= sh
            val prevAspect = st.streamWidth.toFloat() / st.streamHeight.coerceAtLeast(1).toFloat()
            val nextAspect = sw.toFloat() / sh.coerceAtLeast(1).toFloat()
            val aspectChanged = kotlin.math.abs(prevAspect - nextAspect) / prevAspect.coerceAtLeast(0.1f) > 0.05f
            if (prevLandscape != nextLandscape || aspectChanged) {
                val maxLong = maxOf(st.streamWidth, st.streamHeight).coerceIn(720, 1920)
                val (tw, th) = com.duo.remote.media.H264CodecSupport.fitAspectAligned(sw, sh, maxLong, alignment = 16)
                startShareAndroidToWindows(
                    PendingAndroidStreamReq(
                        width = tw,
                        height = th,
                        fps = st.streamFps.coerceIn(30, 120),
                        bitrateMbps = st.streamBitrateMbps.coerceIn(4f, 30f),
                        includeAudio = true
                    )
                )
            }
        }
    }

    fun sendRotateWindows(rotation: String = "next") {
        sendControl(
            JSONObject().apply {
                put("type", "rotate_screen")
                put("target", "windows")
                put("rotation", rotation)
            }
        )
    }

    fun setLanguage(pref: String, syncAllDevices: Boolean = true) {
        prefsStore.setLangPref(pref)
        if (syncAllDevices && _state.value.connected) {
            sendControl(
                JSONObject().apply {
                    put("type", "set_language")
                    put("lang", pref)
                    put("broadcast", true)
                }
            )
        }
    }

    fun setShowBatteryOverlay(enabled: Boolean, syncAllDevices: Boolean = true) {
        prefsStore.setShowBatteryOverlay(enabled)
        if (syncAllDevices && _state.value.connected) {
            sendControl(
                JSONObject().apply {
                    put("type", "set_battery_overlay")
                    put("enabled", enabled)
                    put("broadcast", true)
                }
            )
        }
    }

    /**
     * Windows Win+P style 4-mode Project switcher:
     * "source_only" (PC/Android screen only) | "duplicate" | "extend" | "second_only"
     */
    fun requestProjectMode(mode: String, direction: String = _state.value.projectDirection, position: String = "right") {
        val cleanMode = if (mode in listOf("source_only", "duplicate", "extend", "second_only", "kvm")) mode else "duplicate"
        val cleanDir = if (direction == "android_to_win") "android_to_win" else "win_to_android"
        // Never turn off primary Android screen until user confirms secondary display is visible!
        val shouldBlank = false
        val receivingHostScreen = cleanDir == "win_to_android" && cleanMode !in listOf("source_only", "kvm")
        DuoLogger.info("project", "Project -> $cleanMode ($cleanDir)")

        if (receivingHostScreen) {
            DuoCaptureService.instance?.stopStreaming()
            decoder.reset()
            audioEngine.ensurePlaybackStarted()
        }

        _state.value = _state.value.copy(
            projectMode = cleanMode,
            projectDirection = cleanDir,
            screenBlanked = shouldBlank,
            streamActive = if (receivingHostScreen) true else if (cleanMode in listOf("source_only", "kvm")) false else _state.value.streamActive,
            streamDirection = if (receivingHostScreen) "win_to_android" else _state.value.streamDirection
        )
        onScreenBlankChanged?.invoke(shouldBlank)
        if (cleanMode == "source_only" || cleanMode == "kvm") {
            stopAllStreams(notifyHost = cleanMode == "source_only")
        }
        sendControl(
            JSONObject().apply {
                put("type", "project_mode_request")
                put("mode", cleanMode)
                put("direction", cleanDir)
                put("position", position)
            }
        )
    }

    fun restoreAndroidScreenBrightness() {
        if (_state.value.screenBlanked) {
            _state.value = _state.value.copy(screenBlanked = false)
            onScreenBlankChanged?.invoke(false)
        }
    }

    @Suppress("DEPRECATION")
    fun wakeAndroidScreen() {
        restoreAndroidScreenBrightness()
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(
                PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "duo:remote_wake"
            )
            wl?.acquire(6000L)
        }
        DuoBackgroundService.triggerWakeScreenNotification(context)
        onWakeScreenRequested?.invoke()
    }

    fun wakeWindowsHost(host: DiscoveredHost, pushInstaller: Boolean = true) {
        val targetOs = if (host.os == "android") "android" else "windows"
        if (targetOs == "android") {
            discovery.sendWakeUdp(host.ip, host.peerId, autoConnect = false)
            if (host.mac.isNotBlank()) {
                discovery.sendWakeOnLan(host.mac, host.ip)
            }
            // Direct HTTP wake + Windows ADB relay fallback (critical for deep-standby Android TVs like MiTV-MOEU0!)
            scope.launch(Dispatchers.IO) {
                var wokeDirect = false
                if (host.ip.isNotBlank()) {
                    wokeDirect = runCatching {
                        val req = Request.Builder()
                            .url("http://${host.ip}:${DuoProtocol.ANDROID_HUB_PORT}/api/wake")
                            .post("{}".toRequestBody("application/json".toMediaType()))
                            .build()
                        val qc = okHttp.newBuilder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
                        qc.newCall(req).execute().use { it.isSuccessful }
                    }.getOrDefault(false)
                }
                val relayCandidates = buildList {
                    _state.value.hostIp.takeIf { _state.value.connected && _state.value.remoteOs == "windows" && it.isNotBlank() }?.let { add(it) }
                    discovery.hosts.value
                        .filter { it.os == "windows" && it.ip.isNotBlank() && it.ip != host.ip }
                        .sortedByDescending { it.online }
                        .forEach { if (!contains(it.ip)) add(it.ip) }
                }
                for (relayWinIp in relayCandidates) {
                    val relayed = runCatching {
                        val payload = JSONObject()
                            .put("target", host.ip)
                            .put("targetOs", "android")
                            .put("pushInstaller", false)
                            .toString()
                        val req = Request.Builder()
                            .url("http://$relayWinIp:${DuoProtocol.HUB_PORT}/api/wake")
                            .post(payload.toRequestBody("application/json".toMediaType()))
                            .build()
                        val qc = okHttp.newBuilder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build()
                        qc.newCall(req).execute().use { resp ->
                            DuoLogger.info("network", "Relayed wake for ${host.name} (${host.ip}) via Windows $relayWinIp -> HTTP ${resp.code}")
                            resp.isSuccessful
                        }
                    }.getOrDefault(false)
                    if (relayed) break
                }
                if (wokeDirect) {
                    DuoLogger.info("network", "Direct HTTP wake succeeded for ${host.name} (${host.ip})")
                }
            }
            if (_state.value.connected && _state.value.hostIp == host.ip) {
                sendControl(JSONObject().put("type", "wake_host"))
            } else {
                scope.launch {
                    delay(900)
                    if (!_state.value.connected && host.ip.isNotBlank()) {
                        connect(host.ip, host.port)
                    }
                }
            }
        } else {
            if (host.mac.isNotBlank()) {
                discovery.sendWakeOnLan(host.mac, host.ip)
            }
            discovery.sendWakeUdp(host.ip, host.peerId, autoConnect = false)
            if (host.ip.isNotBlank()) {
                scope.launch(Dispatchers.IO) {
                    runCatching {
                        val req = Request.Builder()
                            .url("http://${host.ip}:${DuoProtocol.ANDROID_HUB_PORT}/api/wake")
                            .post("{}".toRequestBody("application/json".toMediaType()))
                            .build()
                        val qc = okHttp.newBuilder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
                        qc.newCall(req).execute().close()
                    }
                }
            }
            if (_state.value.connected && _state.value.hostIp == host.ip) {
                sendControl(JSONObject().put("type", "wake_host"))
            } else {
                scope.launch {
                    delay(1500)
                    if (!_state.value.connected && host.ip.isNotBlank()) {
                        connect(host.ip, host.port)
                    }
                }
            }
        }

        // Automatically send consent-based installer push offer to the newly selected / awakened device!
        val label = host.name.ifBlank { host.ip }
        if (pushInstaller && host.ip.isNotBlank()) {
            scope.launch {
                val cachedWinIp = discovery.hosts.value.firstOrNull { it.os == "windows" && it.online && it.ip != host.ip }?.ip
                val offer = DuoInstallerPush.buildOutgoingOffer(context, targetOs, cachedWinIp)
                val port = if (targetOs == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT
                val delivered = DuoInstallerPush.sendOfferHttp(host.ip, port, offer)
                if (!delivered) {
                    discovery.sendInstallerOfferUdp(host.ip, DuoInstallerPush.offerToJson(offer))
                }
                postInstallerStatusBanner(
                    if (delivered) "Đã đánh thức $label & gửi thông báo cài ${offer.fileName} — chờ đồng ý."
                    else "Đã gửi tín hiệu đánh thức & lời mời cài ${offer.fileName} tới $label."
                )
            }
        } else {
            postInstallerStatusBanner("Đã đánh thức $label.")
        }
    }

    suspend fun probeHostVersion(host: DiscoveredHost): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        if (host.duoInstalled && host.version.isNotBlank()) {
            return@withContext true to host.version
        }
        val probePorts = if (host.os == "windows") {
            listOf(DuoProtocol.HUB_PORT, DuoProtocol.ANDROID_HUB_PORT)
        } else {
            listOf(DuoProtocol.ANDROID_HUB_PORT, DuoProtocol.HUB_PORT)
        }
        for (p in probePorts) {
            val found = runCatching {
                val req = Request.Builder().url("http://${host.ip}:$p/api/info").get().build()
                val quickClient = okHttp.newBuilder().connectTimeout(1, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(1, java.util.concurrent.TimeUnit.SECONDS).build()
                quickClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) null
                    else {
                        val ver = JSONObject(resp.body?.string() ?: "{}").optString("version", "").trim()
                        if (ver.isNotBlank()) true to ver else null
                    }
                }
            }.getOrNull()
            if (found != null) return@withContext found
        }
        host.duoInstalled to host.version
    }

    fun setForegroundState(inForeground: Boolean) {
        DuoAccessibilityService.setAppForeground(inForeground)
        embeddedRdpSession.onAppForegroundChanged(inForeground)
        val cur = _kvmCursor.value
        if (!inForeground && cur != null && cur.visible) {
            DuoAccessibilityService.instance?.updateKvmCursor(true, cur.nx, cur.ny, cur.scale, cur.shape)
            DuoBackgroundService.updateFallbackCursor(true, cur.nx, cur.ny, cur.scale, cur.shape)
        } else if (inForeground) {
            DuoBackgroundService.updateFallbackCursor(false, 0.5f, 0.5f, 1f, "crosshair")
        }
    }

    fun confirmSecondOnlyBlankAndroid(blank: Boolean) {
        _state.value = _state.value.copy(screenBlanked = blank)
        onScreenBlankChanged?.invoke(blank)
    }

    /**
     * Cleanly closes the outgoing Secondary Client socket to a previous Host while
     * preserving `isActingAsHost = true` and suppressing USB auto-reconnect as a Client!
     */
    fun disconnectSecondaryKeepHost() {
        sessionGeneration++
        pingJob?.cancel()
        scheduledSyncPlayJob?.cancel()
        kvmCursorHideJob?.cancel()
        _kvmCursor.value = null
        clearModeLoadingOverlay(immediate = true)
        DuoAccessibilityService.instance?.updateKvmCursor(false, 0.5f, 0.5f)
        usbAutoConnectSuppressed = true
        usbSessionHostLocked = true
        _usbHostLocked.value = true
        ptpClock.stopClient()
        netMesh.stopProxy()
        val oldControl = controlWs
        val oldVideo = videoWs
        val oldAudio = audioWs
        controlWs = null
        videoWs = null
        audioWs = null
        runCatching { oldControl?.close(1000, "role_swap_to_host") }
        runCatching { oldVideo?.close(1000, "role_swap_to_host") }
        runCatching { oldAudio?.close(1000, "role_swap_to_host") }
        _state.value = _state.value.copy(
            connected = false,
            connecting = false,
            streamActive = false,
            projectMode = "source_only",
            screenBlanked = false,
            isActingAsHost = true,
            projectDirection = "android_to_win",
            rttMs = 0
        )
        onScreenBlankChanged?.invoke(false)
    }

    fun yieldHostRoleToClient(peerId: String) {
        val target = _hostClients.value.firstOrNull { it.peerId == peerId } ?: return
        DuoLogger.info("network", "Android Host yielding HOST role to ${target.deviceName} (${target.platform} @ ${target.ip})")
        peerHubServer.sendControlToPeer(
            peerId,
            JSONObject()
                .put("type", "promote_to_host")
                .put("hostName", Build.MODEL ?: "Android")
                .put("hostOs", "android")
                .put("peerId", stablePeerId)
        )
    }

    fun disconnectHostClient(peerId: String) {
        val clean = peerId.trim()
        if (clean.isEmpty()) return
        peerHubServer.disconnectClientGracefully(clean, exitSecondaryApp = true)
        if (_hostClients.value.none { it.peerId != clean }) {
            _state.value = _state.value.copy(isActingAsHost = false)
        }
    }

    fun disconnect(userInitiated: Boolean = true, notifyHost: Boolean = userInitiated) {
        sessionGeneration++
        pingJob?.cancel()
        scheduledSyncPlayJob?.cancel()
        kvmCursorHideJob?.cancel()
        _kvmCursor.value = null
        clearModeLoadingOverlay(immediate = true)
        DuoAccessibilityService.instance?.updateKvmCursor(false, 0.5f, 0.5f)
        DuoCaptureService.instance?.stopStreaming()
        decoder.reset()
        audioEngine.stopPlayback()
        sampleSyncEngine.stopAll()
        // Suppress automatic USB/LAN re-connect whenever the user explicitly disconnects
        // (resets automatically when the USB cable is replugged or user explicitly reconnects).
        val curState = _state.value
        val wasUsb = curState.transport == "USB 0ms" ||
            curState.hostIp == "127.0.0.1" ||
            curState.hostIp == "localhost" ||
            _usbCableActive.value
        if (userInitiated) {
            hostDisconnectedByUser = true
            if (wasUsb) {
                usbAutoConnectSuppressed = true
            }
        }
        ptpClock.stopClient()
        netMesh.stopProxy()
        val oldControl = controlWs
        val oldVideo = videoWs
        val oldAudio = audioWs
        controlWs = null
        videoWs = null
        audioWs = null
        if (notifyHost && oldControl != null) {
            runCatching {
                oldControl.send(
                    JSONObject()
                        .put("type", "user_disconnect")
                        .put("peerId", stablePeerId)
                        .apply {
                            if (lastKnownUsbSerial.isNotBlank()) put("usbSerial", lastKnownUsbSerial)
                            if (persistedHardwareSerial.isNotBlank()) put("hardwareSerial", persistedHardwareSerial)
                        }
                        .toString()
                )
            }
        }
        val closeCode = if (userInitiated) 4001 else 1000
        val closeReason = if (userInitiated) "user_disconnect" else "disconnect"
        runCatching { oldControl?.close(closeCode, closeReason) }
        runCatching { oldVideo?.close(1000, closeReason) }
        runCatching { oldAudio?.close(1000, closeReason) }
        _state.value = _state.value.copy(
            connected = false,
            connecting = false,
            streamActive = false,
            liveAudioDirection = "off",
            netMeshActive = false,
            projectMode = "source_only",
            screenBlanked = false,
            isActingAsHost = _hostClients.value.isNotEmpty(),
            rttMs = 0
        )
        onScreenBlankChanged?.invoke(false)
    }

    private val rangingReadyWaiters = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val rangingReadyCache = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()
    private val rangingResWaiters = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()
    private val rangingResCache = java.util.concurrent.ConcurrentHashMap<String, JSONObject>()

    fun handleIncomingAcousticRangingMessage(json: JSONObject) {
        val type = json.optString("type")
        val sid = json.optString("sessionId")
        if (sid.isBlank()) return
        val devId = json.optString("deviceId", "")
        val tdmaKey = if (devId.isNotBlank()) "$sid:$devId" else sid
        when (type) {
            "acoustic_ranging_ready" -> {
                val w = rangingReadyWaiters.remove(sid)
                if (w != null) w.complete(json)
                else {
                    if (rangingReadyCache.size > 32) rangingReadyCache.clear()
                    rangingReadyCache[sid] = json
                }
            }
            "acoustic_ranging_pingpong_res" -> {
                val w = rangingResWaiters.remove(sid)
                if (w != null) w.complete(json)
                else {
                    if (rangingResCache.size > 32) rangingResCache.clear()
                    rangingResCache[sid] = json
                }
            }
            "acoustic_ranging_tdma_ready" -> {
                val w = rangingReadyWaiters.remove(tdmaKey)
                if (w != null) w.complete(json)
                else {
                    if (rangingReadyCache.size > 64) rangingReadyCache.clear()
                    rangingReadyCache[tdmaKey] = json
                }
            }
            "acoustic_ranging_tdma_res" -> {
                val w = rangingResWaiters.remove(tdmaKey)
                if (w != null) w.complete(json)
                else {
                    if (rangingResCache.size > 64) rangingResCache.clear()
                    rangingResCache[tdmaKey] = json
                }
            }
        }
    }

    suspend fun awaitAcousticRangingReady(sessionId: String, timeoutMs: Long): JSONObject? {
        rangingReadyCache.remove(sessionId)?.let { return it }
        val d = CompletableDeferred<JSONObject>()
        rangingReadyWaiters[sessionId] = d
        rangingReadyCache.remove(sessionId)?.let {
            rangingReadyWaiters.remove(sessionId)
            return it
        }
        val res = withTimeoutOrNull(timeoutMs) { d.await() }
        rangingReadyWaiters.remove(sessionId)
        return res
    }

    suspend fun awaitAcousticRangingResponse(sessionId: String, timeoutMs: Long): JSONObject? {
        rangingResCache.remove(sessionId)?.let { return it }
        val d = CompletableDeferred<JSONObject>()
        rangingResWaiters[sessionId] = d
        rangingResCache.remove(sessionId)?.let {
            rangingResWaiters.remove(sessionId)
            return it
        }
        val res = withTimeoutOrNull(timeoutMs) { d.await() }
        rangingResWaiters.remove(sessionId)
        return res
    }

    fun sendControl(json: JSONObject) {
        val type = json.optString("type")
        val targetPeerId = json.optString("targetPeerId", "")
        if (targetPeerId.isNotBlank() && (
                type == "acoustic_ranging_pingpong_req" ||
                type == "acoustic_ranging_tdma_req" ||
                type == "acoustic_ranging_tdma_go" ||
                type == "spatial_calibration_sweep" ||
                type == "spatial_audio_params"
            )
        ) {
            if (peerHubServer.sendControlToPeer(targetPeerId, json)) return
        }
        if (targetPeerId.isBlank() && type == "acoustic_ranging_tdma_go") {
            peerHubServer.broadcastControl(json)
            return
        }
        val ctrlPeerId = _state.value.activeHostControlPeerId
        if (ctrlPeerId != null) {
            if (type == "mouse_move" || type == "mouse_button" || type == "mouse_scroll" ||
                type == "key" || type == "text" || type == "text_delta" ||
                type == "touch" || type == "touch_multi" || type == "query_ime_state" ||
                type == "clipboard_sync" || type == "stream_config" ||
                type == "android_action" || type == "win_shortcut" ||
                type == "request_keyframe" || type == "rotate_screen"
            ) {
                if (peerHubServer.sendControlToPeer(ctrlPeerId, json)) return
            }
        }
        controlWs?.send(json.toString())
    }

    @Volatile
    private var dropVideoUntilNextKey: Boolean = false

    fun sendVideoPacket(bytes: ByteArray) {
        val ws = videoWs ?: return
        val isCritical = bytes.size > 5 && ((bytes[4].toInt() and 0x03) != 0)
        if (isCritical) {
            dropVideoUntilNextKey = false
        } else if (dropVideoUntilNextKey) {
            // Skip remaining delta frames of a broken GOP until the freshly requested IDR arrives!
            return
        }
        if (!isCritical && ws.queueSize() > 262_144L) {
            dropVideoUntilNextKey = true
            DuoCaptureService.instance?.requestKeyframe()
            return
        }
        ws.send(bytes.toByteString())
    }

    fun sendAudioPacket(bytes: ByteArray) {
        val ws = audioWs ?: return
        if (ws.queueSize() > 192 * 1024L) {
            DuoLogger.warn("audio", "Dropped outgoing Android audio packet (WS backlog > 192KB)")
            return
        }
        ws.send(bytes.toByteString())
    }

    fun startControlWindows(
        mode: String = "auto",
        width: Int = 1920,
        height: Int = 1080,
        fps: Int = 60,
        bitrateMbps: Int = 10,
        includeAudio: Boolean = true
    ) {
        val now = System.currentTimeMillis()
        // Debounce rapid double-starts on initial connect so encoder/decoder never race & flicker!
        if (_state.value.streamActive && _state.value.streamDirection == "win_to_android" && now - lastStreamStartMs < 900L) {
            return
        }
        lastStreamStartMs = now
        DuoLogger.info("video", "Starting remote view of ${_state.value.hostName}", "mode=$mode fps=$fps mbps=$bitrateMbps")
        DuoCaptureService.instance?.stopStreaming()
        decoder.reset()
        if (includeAudio) audioEngine.ensurePlaybackStarted()
        val (sw, sh) = getDeviceResolution()
        _state.value = _state.value.copy(streamActive = true, streamDirection = "win_to_android")
        val isWan = _state.value.transport == "Global WAN"
        val effectiveFps = if (isWan && mode == "auto") fps.coerceAtMost(45) else fps
        val effectiveBitrate = if (isWan && mode == "auto") bitrateMbps.coerceAtMost(4) else bitrateMbps
        val startReqJson = JSONObject().apply {
            put("type", "stream_start")
            put("direction", "win_to_android")
            put("mode", mode)
            put("width", width)
            put("height", height)
            put("fps", effectiveFps)
            put("bitrateMbps", effectiveBitrate)
            put("includeAudio", includeAudio)
            put("viewerWidth", sw)
            put("viewerHeight", sh)
        }
        sendControl(startReqJson)

        // Zero-Frame Startup Watchdog: guarantees a dropped initial packet or late /ws/video handshake
        // NEVER leaves ANY device stuck on a black screen!
        val startedAtMs = System.currentTimeMillis()
        remoteVideoStartupWatchdogJob?.cancel()
        remoteVideoStartupWatchdogJob = scope.launch {
            delay(2200L)
            if (!_state.value.streamActive || _state.value.streamDirection != "win_to_android") return@launch
            if (decoder.lastRenderedAtMs() < startedAtMs) {
                DuoLogger.warn("video", "No video frames rendered after 2.2s — requesting keyframe")
                sendControl(JSONObject().put("type", "request_keyframe"))
            }
            delay(2500L)
            if (!_state.value.streamActive || _state.value.streamDirection != "win_to_android") return@launch
            if (decoder.lastRenderedAtMs() < startedAtMs) {
                DuoLogger.warn("video", "Still 0 frames after 4.7s — re-issuing stream_start for automatic recovery")
                sendControl(startReqJson)
                delay(400L)
                sendControl(JSONObject().put("type", "request_keyframe"))
            }
        }
    }

    fun updateWindowsStreamConfig(mode: String, width: Int, height: Int, fps: Int, bitrateMbps: Int) {
        sendControl(
            JSONObject().apply {
                put("type", "stream_config")
                put("mode", mode)
                put("width", width)
                put("height", height)
                put("fps", fps)
                put("bitrateMbps", bitrateMbps)
            }
        )
    }

    fun startShareAndroidToWindows(req: PendingAndroidStreamReq) {
        // Wake sleeping/locked Android screen BEFORE MediaProjection starts so frames are never black!
        runCatching { wakeAndroidScreen() }
        fun startClientA11yFallback(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            if (DuoAccessibilityService.instance == null) return false
            val started = synchronized(localEncoderLock) {
                stopAllLocalVideoEncoders(stopCaptureServiceAudio = false)
                val svc = DuoCaptureService.instance
                if (svc != null) {
                    svc.startAccessibilityVideoStream(req.width, req.height, req.fps, req.bitrateMbps) { pkt ->
                        sendVideoPacket(pkt)
                    }
                } else {
                    val enc = com.duo.remote.media.AccessibilityH264Encoder { pkt -> sendVideoPacket(pkt) }
                    val ok = enc.start(req.width, req.height, req.fps, req.bitrateMbps)
                    if (ok) standaloneA11yEncoder = enc else enc.stop()
                    ok
                }
            }
            if (started) {
                _state.value = _state.value.copy(
                    streamActive = true,
                    streamDirection = "android_to_win",
                    streamWidth = req.width,
                    streamHeight = req.height,
                    streamFps = req.fps,
                    streamBitrateMbps = req.bitrateMbps
                )
                clearModeLoadingOverlay()
            }
            return started
        }

        fun launchEncoder(allowRetry: Boolean) {
            scope.launch(Dispatchers.Default) {
                val now = System.currentTimeMillis()
                if (now < projectionContendedUntilMs && startClientA11yFallback()) {
                    DuoLogger.info("video", "Android->PC using zero-conflict Accessibility H264 capture")
                    return@launch
                }
                val svc = DuoCaptureService.instance
                if (svc != null && svc.hasProjection()) {
                    decoder.reset()
                    DuoCaptureService.onProjectionRevokedCallback = {
                        val revNow = System.currentTimeMillis()
                        if (_state.value.streamActive &&
                            _state.value.streamDirection == "android_to_win" &&
                            revNow - lastProjectionAutoRecoverMs > 1800L
                        ) {
                            lastProjectionAutoRecoverMs = revNow
                            projectionContendedUntilMs = revNow + 45_000L
                            scope.launch(Dispatchers.Default) {
                                delay(300L)
                                if (_state.value.streamActive &&
                                    _state.value.streamDirection == "android_to_win" &&
                                    DuoCaptureService.instance?.isVideoStreaming() != true
                                ) {
                                    if (!startClientA11yFallback()) {
                                        onRequestMediaProjection?.invoke { launchEncoder(false) }
                                    }
                                }
                            }
                        }
                    }
                    val ok = synchronized(localEncoderLock) {
                        // CRITICAL: Always stop any standaloneA11yEncoder BEFORE starting H264HardwareEncoder
                        // so two encoders NEVER interleave different-aspect frames on the same video socket!
                        stopAllLocalVideoEncoders(stopCaptureServiceAudio = false)
                        svc.startVideoStream(req.width, req.height, req.fps, req.bitrateMbps) { pkt ->
                            sendVideoPacket(pkt)
                        }
                    }
                    if (!ok) {
                        if (allowRetry) {
                            onRequestMediaProjection?.invoke { launchEncoder(false) }
                        } else {
                            startClientA11yFallback()
                        }
                        return@launch
                    }
                    if (req.includeAudio) {
                        delay(120L)
                        if (svc.isVideoStreaming()) {
                            runCatching {
                                svc.startAudioCapture(audioEngine) { audioPkt -> sendAudioPacket(audioPkt) }
                            }
                        }
                    }
                    _state.value = _state.value.copy(
                        streamActive = true,
                        streamDirection = "android_to_win",
                        streamWidth = req.width,
                        streamHeight = req.height,
                        streamFps = req.fps,
                        streamBitrateMbps = req.bitrateMbps
                    )
                    clearModeLoadingOverlay()
                } else if (allowRetry) {
                    onRequestMediaProjection?.invoke { launchEncoder(false) }
                } else {
                    startClientA11yFallback()
                }
            }
        }
        val now = System.currentTimeMillis()
        val svc = DuoCaptureService.instance
        if (now < projectionContendedUntilMs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && DuoAccessibilityService.instance != null) {
            launchEncoder(false)
        } else if (svc != null && svc.hasProjection()) {
            launchEncoder(true)
        } else {
            onRequestMediaProjection?.invoke { launchEncoder(false) }
        }
    }

    fun stopAllStreams(notifyHost: Boolean = true, exitRemote: Boolean = false) {
        remoteVideoStartupWatchdogJob?.cancel()
        remoteVideoStartupWatchdogJob = null
        val activeCtrlPeer = _state.value.activeHostControlPeerId
        if (activeCtrlPeer != null) {
            peerHubServer.stopRemoteClientStream(activeCtrlPeer, exitSecondaryApp = exitRemote)
        }
        standaloneA11yEncoder?.stop()
        standaloneA11yEncoder = null
        DuoCaptureService.instance?.stopStreaming("stop_all_streams")
        decoder.reset()
        if (_state.value.liveAudioDirection == "off") audioEngine.stopPlayback()
        _state.value = _state.value.copy(
            activeHostControlPeerId = null,
            streamActive = false,
            streamFps = 0,
            streamBitrateMbps = 0f
        )
        if (notifyHost && activeCtrlPeer == null) {
            sendControl(
                JSONObject()
                    .put("type", "stream_stop")
                    .put("exitSecondaryApp", exitRemote)
            )
        }
    }

    fun toggleLiveAudioBridge(direction: String) {
        if (direction == "off" || _state.value.liveAudioDirection == direction) {
            DuoCaptureService.instance?.stopAudioCapture()
            audioEngine.stopPlayback()
            _state.value = _state.value.copy(liveAudioDirection = "off", musicAudioLevel = 0f)
            sendControl(JSONObject().put("type", "audio_bridge_stop"))
            if (_hostClients.value.isNotEmpty()) {
                peerHubServer.broadcastControl(JSONObject().put("type", "audio_bridge_stop"))
            }
            return
        }
        // Strict mutual exclusion: pause Library playback before starting All-Apps Live Audio Bridge
        sampleSyncEngine.pauseSession(-1)
        runCatching { mediaPlayer?.pause() }
        dsdPlayer.stop()
        _state.value = _state.value.copy(musicPlaying = false)
        if (direction == "win_to_android") {
            DuoCaptureService.instance?.stopAudioCapture()
            audioEngine.ensurePlaybackStarted()
            _state.value = _state.value.copy(liveAudioDirection = "win_to_android")
            sendControl(
                JSONObject().apply {
                    put("type", "audio_bridge_start")
                    put("direction", "win_to_android")
                    put("sampleRate", 48000)
                    put("channels", 2)
                }
            )
        } else if (direction == "android_to_win") {
            audioEngine.stopPlayback()
            val startCap = {
                val svc = DuoCaptureService.instance
                if (svc != null && svc.hasProjection()) {
                    val ok = svc.startAudioCapture(audioEngine) { pkt ->
                        if (_state.value.connected) sendAudioPacket(pkt)
                        if (_hostClients.value.isNotEmpty()) peerHubServer.broadcastAudioPacket(pkt)
                    }
                    if (ok) {
                        _state.value = _state.value.copy(liveAudioDirection = "android_to_win")
                        // Keep persistent background service + Wi-Fi Low-Latency lock active so audio
                        // continues streaming seamlessly from ANY app (YouTube, Spotify, games, etc.)!
                        DuoBackgroundService.syncState(
                            context,
                            true,
                            "Đang stream âm thanh mọi ứng dụng nền (48kHz Stereo)"
                        )
                        val startMsg = JSONObject().apply {
                            put("type", "audio_bridge_start")
                            put("direction", "android_to_win")
                            put("sampleRate", 48000)
                            put("channels", 2)
                        }
                        if (_state.value.connected) sendControl(startMsg)
                        if (_hostClients.value.isNotEmpty()) {
                            peerHubServer.broadcastControl(
                                JSONObject().apply {
                                    put("type", "audio_bridge_start")
                                    put("direction", "win_to_android")
                                    put("sampleRate", 48000)
                                    put("channels", 2)
                                }
                            )
                        }
                    }
                }
            }
            if (DuoCaptureService.instance?.hasProjection() == true) startCap()
            else onRequestMediaProjection?.invoke(startCap)
        }
    }

    // Remote Input -> Windows
    fun sendMouseMoveAbsolute(nx: Float, ny: Float, probeCursor: Boolean = false) {
        sendControl(JSONObject().apply {
            put("type", "mouse_move")
            put("x", nx.toDouble())
            put("y", ny.toDouble())
            if (probeCursor) put("probeCursor", true)
        })
    }

    /**
     * Authentic Android-style Long-Press Word Selection (Windows Double-Click-and-Hold):
     * Immediately highlights the word under the cursor AND holds Left Mouse Button down so dragging extends selection.
     */
    fun beginWordSelectionDragWindows(nx: Float, ny: Float) {
        sendMouseButton("left", "word_select_down", nx, ny)
    }

    /**
     * Extends an existing Windows word/text selection via Shift + Left-Button Drag (for Android teardrop handle drag).
     */
    fun beginShiftSelectionDragWindows(nx: Float, ny: Float) {
        sendRawKeyToWindows("down", "ShiftLeft", "Shift", shift = true)
        sendMouseButton("left", "down", nx, ny)
    }

    fun endShiftSelectionDragWindows(nx: Float, ny: Float) {
        sendMouseButton("left", "up", nx, ny)
        sendRawKeyToWindows("up", "ShiftLeft", "Shift", shift = false)
    }

    fun sendMouseMoveRelative(dx: Float, dy: Float) {
        sendControl(JSONObject().put("type", "mouse_move").put("relative", true).put("dx", dx.toDouble()).put("dy", dy.toDouble()))
    }

    fun sendMouseButton(button: String, action: String, nx: Float? = null, ny: Float? = null) {
        sendControl(JSONObject().apply {
            put("type", "mouse_button")
            put("button", button)
            put("action", action)
            if (nx != null) put("x", nx.toDouble())
            if (ny != null) put("y", ny.toDouble())
        })
    }

    fun sendMouseScroll(dx: Float, dy: Float, nx: Float? = null, ny: Float? = null) {
        sendControl(JSONObject().apply {
            put("type", "mouse_scroll")
            put("dx", dx.toDouble())
            put("dy", dy.toDouble())
            if (nx != null) put("x", nx.toDouble())
            if (ny != null) put("y", ny.toDouble())
        })
    }

    fun sendTextToWindows(text: String) {
        if (text.isEmpty()) return
        sendControl(JSONObject().put("type", "text").put("text", text))
    }

    /**
     * Sends live IME composition delta (supports Vietnamese Telex/VNI, autocorrect, emoji & Backspace).
     * Falls back to plain `text` or `Backspace` key when no multi-char deletion is needed for full backwards compatibility.
     */
    fun sendTextDeltaToRemote(deleteBefore: Int, text: String) {
        val del = deleteBefore.coerceIn(0, 64)
        when {
            del == 0 && text.isEmpty() -> return
            del == 0 -> sendTextToWindows(text)
            del == 1 && text.isEmpty() -> sendKeyToWindows("Backspace")
            else -> sendControl(
                JSONObject()
                    .put("type", "text_delta")
                    .put("deleteBefore", del)
                    .put("text", text)
            )
        }
    }

    /** Active physical USB/Bluetooth keyboard interceptor registered by EmbeddedRdpScreen or DisplayScreen. */
    @Volatile
    var activeHardwareKeyHandler: ((android.view.KeyEvent) -> Boolean)? = null

    fun sendKeyToWindows(key: String, code: String = key) {
        sendControl(JSONObject().put("type", "key").put("action", "press").put("key", key).put("code", code))
    }

    /**
     * Sends a raw physical or touch shortcut key event (down/up/press + full Ctrl/Alt/Shift/Win modifiers)
     * straight to Windows so physical keyboards and touch shortcut combos behave 1:1 like Windows' own keyboard!
     */
    fun sendRawKeyToWindows(
        action: String,
        code: String,
        key: String,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false
    ) {
        val obj = JSONObject()
            .put("type", "key")
            .put("action", action)
            .put("code", code)
            .put("key", key)
            .put("ctrl", ctrl)
            .put("alt", alt)
            .put("shift", shift)
            .put("meta", meta)
        if (action != "up" && ctrl && !alt && !meta && (code == "KeyV" || key.equals("v", ignoreCase = true))) {
            val clip = readLocalClipboardText()
            if (clip.isNotEmpty()) {
                pushClipboardTextToPeers(clip, force = true)
                obj.put("text", clip)
            }
        }
        sendControl(obj)
    }

    fun sendWinShortcut(shortcut: String) {
        sendControl(JSONObject().put("type", "win_shortcut").put("shortcut", shortcut))
    }

    // Remote Input -> Android (Android-to-Android direct control!)
    fun sendTouchToRemote(action: String, nx: Float, ny: Float) {
        sendControl(
            JSONObject()
                .put("type", "touch")
                .put("action", action)
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
        )
    }

    fun sendMultiTouchToRemote(action: String, x0: Float, y0: Float, x1: Float, y1: Float) {
        sendControl(
            JSONObject()
                .put("type", "touch_multi")
                .put("action", action)
                .put("x0", x0.toDouble())
                .put("y0", y0.toDouble())
                .put("x1", x1.toDouble())
                .put("y1", y1.toDouble())
        )
    }

    fun queryRemoteImeState(textOnly: Boolean = false) {
        sendControl(
            JSONObject()
                .put("type", "query_ime_state")
                .put("textOnly", textOnly)
        )
    }

    fun sendRemoteAndroidAction(action: String) {
        sendControl(JSONObject().put("type", "android_action").put("action", action))
    }

    fun autoConnectUsbHost(hostIp: String = "127.0.0.1", usbSerial: String = "") {
        val targetIp = hostIp.ifBlank { "127.0.0.1" }
        if (usbSerial.isNotBlank()) rememberHardwareSerial(usbSerial)
        hostDisconnectedByUser = false
        usbAutoConnectSuppressed = false
        lockUsbSessionAsNonHost("usb_auto_connect")
        val st = _state.value
        if (st.connected && (st.hostIp == targetIp || st.transport == "USB 0ms")) {
            sendControl(
                JSONObject()
                    .put("type", "usb_connect_decision")
                    .put("accepted", true)
                    .put("role", "client")
                    .put("hostIp", DuoInstallerPush.getLocalIpv4())
                    .put("hostPort", DuoProtocol.ANDROID_HUB_PORT)
                    .put("usbSerial", usbSerial.ifBlank { lastKnownUsbSerial })
            )
            return
        }
        if (!st.isActingAsHost) {
            pendingUsbDecisionSerial = usbSerial.ifBlank { lastKnownUsbSerial.ifBlank { "usb-auto" } }
            pendingUsbDecisionAccepted = true
            pendingUsbDecisionRole = "client"
            DuoLogger.info("network", "USB/Type-C auto-connecting to Host $targetIp:${DuoProtocol.HUB_PORT}")
            connect(targetIp, DuoProtocol.HUB_PORT, userInitiated = true)
        }
    }

    private fun isMarkedManuallyDisconnectedByHost(info: JSONObject): Boolean {
        val myTokens = buildSet {
            stablePeerId.trim().lowercase().takeIf { it.isNotEmpty() }?.let(::add)
            lastKnownUsbSerial.trim().lowercase().takeIf { it.isNotEmpty() }?.let(::add)
            persistedHardwareSerial.trim().lowercase().takeIf { it.isNotEmpty() }?.let(::add)
        }
        if (myTokens.isEmpty()) return false
        val manualArr = info.optJSONArray("manuallyDisconnectedPeers")
        if (manualArr != null) {
            for (i in 0 until manualArr.length()) {
                if (manualArr.optString(i).trim().lowercase() in myTokens) return true
            }
        }
        val suppressedArr = info.optJSONArray("suppressedUsbSerials")
        if (suppressedArr != null) {
            for (i in 0 until suppressedArr.length()) {
                if (suppressedArr.optString(i).trim().lowercase() in myTokens) return true
            }
        }
        return false
    }

    /**
     * Zero-Network Plug-and-Play USB/Type-C Auto-Monitor:
     * Probes `http://127.0.0.1:19840/api/info` (created by Windows `adb reverse`) every 1.2s.
     * Works 100% OFFLINE with ZERO Wi-Fi, ZERO Cellular, ZERO LAN, and even when MIUI/EMUI blocks `am start`!
     * Immediately hides already-open "HotspotSync" & "Bạn có phải là Host không?" dialogs upon USB plug-in.
     */
    private fun startUsbCableAutoMonitor() {
        if (usbAutoMonitorJob?.isActive == true) return
        val usbProbeHttp = okHttp.newBuilder()
            .connectTimeout(400, TimeUnit.MILLISECONDS)
            .readTimeout(600, TimeUnit.MILLISECONDS)
            .build()
        usbAutoMonitorJob = scope.launch(Dispatchers.IO) {
            var cableSeenPreviously = false
            while (isActive) {
                delay(1200L)
                val st = _state.value
                if (st.connecting || st.isActingAsHost) {
                    continue
                }
                if (st.connected && st.transport == "USB 0ms") {
                    cableSeenPreviously = true
                    _usbCableActive.value = true
                    _suppressOfflineHotspotPrompt.value = true
                    continue
                }
                val info = runCatching {
                    val req = Request.Builder()
                        .url("http://127.0.0.1:${DuoProtocol.HUB_PORT}/api/info")
                        .get()
                        .build()
                    usbProbeHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) null
                        else resp.body?.string()?.let { JSONObject(it) }
                    }
                }.getOrNull()

                if (info != null && info.optString("os") == "windows") {
                    val pcName = info.optString("deviceName", "Windows PC")
                    val pcW = info.optInt("screenWidth", 1920)
                    val pcH = info.optInt("screenHeight", 1080)
                    val pcId = info.optString("deviceId", "")
                    val pcVer = info.optString("version", "")
                    val remoteHostRole = info.optString("usbSessionHostRole", "none")
                    val remoteHostLocked = info.optBoolean("usbHostLocked", false) ||
                        (remoteHostRole.isNotBlank() && remoteHostRole != "none")
                    val remotePeerCount = info.optJSONArray("peers")?.length() ?: 0

                    val hostMarkedDisconnected = isMarkedManuallyDisconnectedByHost(info)
                    // USB/Type-C cable is LIVE -> immediately auto-hide HotspotSync prompt even before WS connects!
                    _usbCableActive.value = true
                    _suppressOfflineHotspotPrompt.value = true
                    if (hostMarkedDisconnected) {
                        usbAutoConnectSuppressed = true
                        hostDisconnectedByUser = true
                    } else if (remoteHostLocked || remotePeerCount > 0) {
                        lockUsbSessionAsNonHost("api_info_host_locked")
                    }

                    discovery.upsertUsbHost(pcName, DuoProtocol.HUB_PORT, pcW, pcH, pcId, pcVer)
                    // Hot-upgrade existing LAN Wi-Fi connection to wired USB 0ms immediately when cable is plugged in!
                    val isWifiHotUpgrade = !hostMarkedDisconnected && st.connected && st.transport != "USB 0ms" &&
                        (st.remoteOs == "windows" || st.hostName.equals(pcName, ignoreCase = true))
                    val shouldAutoConnect = !hostMarkedDisconnected && (
                        isWifiHotUpgrade ||
                            (!st.connected && !usbAutoConnectSuppressed && !hostDisconnectedByUser &&
                                (!cableSeenPreviously || !_hasExternalNetwork.value || usbSessionHostLocked))
                    )
                    cableSeenPreviously = true
                    if (shouldAutoConnect) {
                        val prevActiveDir = if (isWifiHotUpgrade && st.streamActive) st.streamDirection else ""
                        DuoLogger.info(
                            "network",
                            if (isWifiHotUpgrade) {
                                "USB/Type-C cable detected while on ${st.transport} -> hot-upgrading to USB 0ms ($pcName)!"
                            } else {
                                "Detected live USB/Type-C PC Hub ($pcName) -> auto-connecting over USB 0ms"
                            }
                        )
                        _usbConnectPrompt.value = null
                        pendingUsbDecisionSerial = lastKnownUsbSerial.ifBlank { "usb-auto" }
                        pendingUsbDecisionAccepted = true
                        pendingUsbDecisionRole = "client"
                        connect("127.0.0.1", DuoProtocol.HUB_PORT, userInitiated = false)
                        if (prevActiveDir == "win_to_android") {
                            delay(650L)
                            if (_state.value.connected && _state.value.transport == "USB 0ms") {
                                startControlWindows(mode = "auto", fps = 60, bitrateMbps = 16)
                            }
                        }
                    }
                } else {
                    if (usbLinkManager.isLinkActive) {
                        _usbCableActive.value = true
                        _suppressOfflineHotspotPrompt.value = true
                    } else if (cableSeenPreviously || _usbCableActive.value) {
                        cableSeenPreviously = false
                        usbAutoConnectSuppressed = false
                        hostDisconnectedByUser = false
                        _usbCableActive.value = false
                        usbSessionHostLocked = false
                        _usbHostLocked.value = false
                        _suppressOfflineHotspotPrompt.value = false
                        discovery.removeUsbHostIfOffline()
                    }
                }
            }
        }
    }

    fun triggerUsbConnectPrompt(hostName: String, hostIp: String, usbSerial: String = "") {
        if (usbSerial.isNotBlank()) rememberHardwareSerial(usbSerial)
        // USB/Type-C cable just attached -> immediately auto-hide any already-open HotspotSync modal!
        _usbCableActive.value = true
        _suppressOfflineHotspotPrompt.value = true
        // Once a Host has already been selected for this USB/Type-C session (or we are already connected),
        // any newly plugged device automatically joins as a Secondary Display Client without showing the Host prompt!
        if (usbSessionHostLocked || _usbHostLocked.value || _state.value.isActingAsHost || _hostClients.value.isNotEmpty() || _state.value.connected) {
            _usbConnectPrompt.value = null
            if (!_state.value.isActingAsHost && !_state.value.connected && !usbAutoConnectSuppressed && !hostDisconnectedByUser && hostIp.isNotBlank()) {
                pendingUsbDecisionSerial = usbSerial
                pendingUsbDecisionAccepted = true
                pendingUsbDecisionRole = "client"
                connect(hostIp, DuoProtocol.HUB_PORT, userInitiated = false)
            }
            DuoLogger.info("network", "USB/Type-C auto-joined as Secondary Display (Host already locked)")
            return
        }
        _usbConnectPrompt.value = UsbConnectPromptState(
            hostName = hostName.ifBlank { "Windows PC" },
            hostIp = hostIp.ifBlank { "127.0.0.1" },
            usbSerial = usbSerial
        )
    }

    fun respondUsbConnectPrompt(accepted: Boolean, claimHost: Boolean = false) {
        val prompt = _usbConnectPrompt.value ?: return
        _usbConnectPrompt.value = null
        _suppressOfflineHotspotPrompt.value = true
        if (!accepted) {
            if (_state.value.connected) {
                sendControl(
                    JSONObject()
                        .put("type", "usb_connect_decision")
                        .put("accepted", false)
                        .put("usbSerial", prompt.usbSerial)
                )
            }
            return
        }
        val lanIp = DuoInstallerPush.getLocalIpv4()
        val role = if (claimHost) "host" else "client"
        if (claimHost) {
            usbSessionHostLocked = true
            _usbHostLocked.value = true
            peerHubServer.start()
            peerHubServer.broadcastControl(
                JSONObject()
                    .put("type", "usb_role_claimed")
                    .put("role", "host_by_android")
                    .put("hostName", Build.MODEL ?: "Android")
            )
            _state.value = _state.value.copy(isActingAsHost = true, projectDirection = "android_to_win")
            DuoLogger.info("network", "Claimed HOST role over ${prompt.hostName} (${prompt.hostIp}) — locked for session")
        }
        val st = _state.value
        if (st.connected && st.hostIp == prompt.hostIp) {
            sendControl(
                JSONObject()
                    .put("type", "usb_connect_decision")
                    .put("accepted", true)
                    .put("role", role)
                    .put("hostIp", lanIp)
                    .put("hostPort", DuoProtocol.ANDROID_HUB_PORT)
                    .put("usbSerial", prompt.usbSerial)
            )
        } else {
            pendingUsbDecisionSerial = prompt.usbSerial
            pendingUsbDecisionAccepted = true
            pendingUsbDecisionRole = role
            connect(prompt.hostIp.ifBlank { "127.0.0.1" }, DuoProtocol.HUB_PORT)
        }
    }

    /**
     * 1-tap Symmetric Role Reversal over Wi-Fi/LAN/Wi-Fi Direct/USB/Type-C:
     * Makes THIS Android device (e.g. HTC 5G Hub) the HOST and turns the target Windows PC / Android
     * (e.g. Administrator 192.168.1.212) into a Secondary Display Client!
     */
    fun claimHostRoleOverPeer(targetIp: String, targetPort: Int = DuoProtocol.HUB_PORT) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isBlank()) return
        val lanIp = DuoInstallerPush.getLocalIpv4()
        usbSessionHostLocked = true
        usbAutoConnectSuppressed = true
        _usbHostLocked.value = true
        _suppressOfflineHotspotPrompt.value = true
        _usbConnectPrompt.value = null
        peerHubServer.start()
        _state.value = _state.value.copy(isActingAsHost = true, projectDirection = "android_to_win")
        DuoLogger.info("network", "Requesting role swap: THIS Android ($lanIp:${DuoProtocol.ANDROID_HUB_PORT}) -> HOST, $cleanIp:$targetPort -> Client")

        val st = _state.value
        val isUsbConn = st.transport == "USB 0ms" || cleanIp == "127.0.0.1" || cleanIp == "localhost"
        val isDirectAndroidUsb = isUsbConn && (st.remoteOs == "android" || targetPort == DuoProtocol.USB_PEER_HUB_PORT)
        if (st.connected && (st.hostIp == cleanIp || isUsbConn)) {
            sendControl(
                JSONObject()
                    .put("type", "role_swap_to_client")
                    .put("hostIp", if (isDirectAndroidUsb) "127.0.0.1" else if (isUsbConn) "" else lanIp)
                    .put("hostPort", if (isDirectAndroidUsb) DuoProtocol.USB_PEER_HUB_PORT else DuoProtocol.ANDROID_HUB_PORT)
                    .put("isUsb", isUsbConn)
                    .put("hostName", Build.MODEL ?: "Android")
                    .put("deviceModel", Build.MODEL ?: "Android")
                    .put("hostOs", "android")
                    .apply { if (lastKnownUsbSerial.isNotBlank()) put("usbSerial", lastKnownUsbSerial) }
            )
            // Fallback detach if previous Host drops socket before ACK arrives
            scope.launch {
                delay(900L)
                if (_state.value.isActingAsHost && _state.value.connected) {
                    disconnectSecondaryKeepHost()
                }
            }
        } else {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val bodyJson = JSONObject()
                        .put("hostIp", lanIp)
                        .put("hostPort", DuoProtocol.ANDROID_HUB_PORT)
                        .put("hostName", Build.MODEL ?: "Android")
                        .put("deviceModel", Build.MODEL ?: "Android")
                        .put("hostOs", "android")
                        .put("peerId", stablePeerId)
                        .toString()
                    val req = Request.Builder()
                        .url("http://$cleanIp:$targetPort/api/role/swap")
                        .post(object : RequestBody() {
                            override fun contentType() = "application/json; charset=utf-8".toMediaType()
                            override fun writeTo(sink: BufferedSink) {
                                sink.writeUtf8(bodyJson)
                            }
                        })
                        .build()
                    fileHttp.newCall(req).execute().use { resp ->
                        DuoLogger.info("network", "HTTP role swap response from $cleanIp: HTTP ${resp.code}")
                        if (resp.isSuccessful && _state.value.connected) {
                            disconnectSecondaryKeepHost()
                        }
                    }
                }.onFailure { err ->
                    DuoLogger.warn("network", "HTTP role swap to $cleanIp failed: ${err.message}")
                }
            }
        }
    }

    fun setHostClientMode(peerId: String, mode: String) {
        val targets = if (peerId == "all") _hostClients.value else _hostClients.value.filter { it.peerId == peerId }
        val modeLabel = formatModeLoadingLabel(mode)
        if (mode != "source_only") {
            val nextMap = _hostLoadingDevices.value.toMutableMap()
            targets.forEach { hc ->
                nextMap[hc.peerId] = modeLabel
                peerHubServer.sendControlToPeer(
                    hc.peerId,
                    JSONObject()
                        .put("type", "mode_loading")
                        .put("active", true)
                        .put("mode", mode)
                        .put("modeLabel", modeLabel)
                        .put("displaySlot", hc.displayIndex)
                        .put("deviceName", hc.deviceName)
                        .put("hostName", Build.MODEL ?: "Android")
                )
            }
            _hostLoadingDevices.value = nextMap
            val targetIds = targets.map { it.peerId }
            scope.launch {
                delay(if (mode == "kvm") 900L else 2600L)
                val updated = _hostLoadingDevices.value.toMutableMap()
                targetIds.forEach { tid ->
                    updated.remove(tid)
                    if (mode == "kvm") {
                        peerHubServer.sendControlToPeer(tid, JSONObject().put("type", "mode_loading").put("active", false))
                    }
                }
                _hostLoadingDevices.value = updated
            }
        } else {
            val nextMap = _hostLoadingDevices.value.toMutableMap()
            targets.forEach { hc ->
                nextMap.remove(hc.peerId)
                peerHubServer.sendControlToPeer(hc.peerId, JSONObject().put("type", "mode_loading").put("active", false))
            }
            _hostLoadingDevices.value = nextMap
        }
        if (peerId == "all") {
            peerHubServer.sendProjectModeToAll(mode)
        } else {
            peerHubServer.sendProjectModeToPeer(peerId, mode)
        }
        if (mode == "kvm") {
            val targetId = if (peerId == "all") _hostClients.value.firstOrNull()?.peerId else peerId
            if (targetId != null) focusHostKvmClient(targetId)
        } else if (peerId == "all" || peerId == _activeHostKvmPeerId.value) {
            val nextKvm = _hostClients.value.firstOrNull { it.mode == "kvm" && it.peerId != peerId }?.peerId
            focusHostKvmClient(nextKvm)
        }
    }

    fun confirmHostSecondOnlyBlank(shouldBlankHost: Boolean) {
        _pendingSecondOnlyConfirm.value = null
        _state.value = _state.value.copy(screenBlanked = shouldBlankHost)
        onScreenBlankChanged?.invoke(shouldBlankHost)
    }

    fun focusHostKvmClient(peerId: String?) {
        val prev = _activeHostKvmPeerId.value
        if (prev != null && prev != peerId) {
            peerHubServer.sendKvmCursor(prev, false, 0.5f, 0.5f)
        }
        _activeHostKvmPeerId.value = peerId
        if (peerId == null) {
            peerHubServer.clearAllKvmCursors()
        } else {
            val (cx, cy) = _hostKvmCursor.value
            peerHubServer.sendKvmCursor(peerId, true, cx, cy)
        }
    }

    fun sendHostKvmMove(nx: Float, ny: Float, dragging: Boolean = false) {
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        if (_activeHostKvmPeerId.value != peerId) _activeHostKvmPeerId.value = peerId
        val cx = nx.coerceIn(0f, 1f)
        val cy = ny.coerceIn(0f, 1f)
        _hostKvmCursor.value = cx to cy
        peerHubServer.sendKvmInputToPeer(
            peerId,
            JSONObject()
                .put("kind", "mouse_move")
                .put("x", cx.toDouble())
                .put("y", cy.toDouble())
                .put("dragging", dragging)
        )
    }

    /**
     * Smooth relative Trackpad / D-Pad KVM pointer movement with automatic cross-screen edge switching!
     * When the cursor crosses x < 0 or x > 1, seamlessly jumps to the adjacent KVM client in display order!
     */
    fun sendHostKvmMoveRelative(dxNorm: Float, dyNorm: Float, dragging: Boolean = false) {
        val kvmList = _hostClients.value.filter { it.mode == "kvm" }.ifEmpty { _hostClients.value }
        if (kvmList.isEmpty()) return
        val speedMult = _kvmMouseSpeed.value.coerceIn(0.3f, 3.0f)
        val scaledDx = dxNorm * speedMult
        val scaledDy = dyNorm * speedMult
        var curId = _activeHostKvmPeerId.value
        if (curId == null || kvmList.none { it.peerId == curId }) {
            curId = kvmList.first().peerId
            _activeHostKvmPeerId.value = curId
        }
        val (oldX, oldY) = _hostKvmCursor.value
        var nx = oldX + scaledDx
        val ny = (oldY + scaledDy).coerceIn(0f, 1f)

        if (!dragging && kvmList.size > 1) {
            val idx = kvmList.indexOfFirst { it.peerId == curId }
            if (nx > 1.02f && idx in 0 until (kvmList.size - 1)) {
                val nextId = kvmList[idx + 1].peerId
                peerHubServer.sendKvmCursor(curId, false, 1f, ny)
                curId = nextId
                _activeHostKvmPeerId.value = curId
                nx = 0.03f
            } else if (nx < -0.02f && idx > 0) {
                val prevId = kvmList[idx - 1].peerId
                peerHubServer.sendKvmCursor(curId, false, 0f, ny)
                curId = prevId
                _activeHostKvmPeerId.value = curId
                nx = 0.97f
            }
        }
        sendHostKvmMove(nx.coerceIn(0f, 1f), ny, dragging)
    }

    fun sendHostKvmButton(button: String, action: String, nx: Float? = null, ny: Float? = null) {
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        val (cx, cy) = if (nx != null && ny != null) {
            val p = nx.coerceIn(0f, 1f) to ny.coerceIn(0f, 1f)
            _hostKvmCursor.value = p
            p
        } else _hostKvmCursor.value
        peerHubServer.sendKvmInputToPeer(
            peerId,
            JSONObject()
                .put("kind", "mouse_button")
                .put("button", button)
                .put("action", action)
                .put("x", cx.toDouble())
                .put("y", cy.toDouble())
        )
    }

    fun sendHostKvmScroll(dx: Float, dy: Float) {
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        val (cx, cy) = _hostKvmCursor.value
        val scrollMult = _kvmMouseSettings.value.scrollSpeed.coerceIn(0.3f, 3.0f)
        peerHubServer.sendKvmInputToPeer(
            peerId,
            JSONObject()
                .put("kind", "mouse_scroll")
                .put("dx", (dx * scrollMult).toDouble())
                .put("dy", (dy * scrollMult).toDouble())
                .put("scrollSpeed", scrollMult.toDouble())
                .put("x", cx.toDouble())
                .put("y", cy.toDouble())
        )
    }

    fun sendHostKvmKey(
        key: String,
        code: String = key,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
        meta: Boolean = false
    ) {
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        peerHubServer.sendKvmInputToPeer(
            peerId,
            JSONObject()
                .put("kind", "key")
                .put("action", "press")
                .put("key", key)
                .put("code", code)
                .put("ctrl", ctrl)
                .put("alt", alt)
                .put("shift", shift)
                .put("meta", meta)
        )
    }

    fun sendHostKvmText(text: String) {
        if (text.isEmpty()) return
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        peerHubServer.sendKvmInputToPeer(peerId, JSONObject().put("kind", "text").put("text", text))
    }

    fun sendHostKvmAndroidAction(action: String) {
        val peerId = _activeHostKvmPeerId.value ?: _hostClients.value.firstOrNull { it.mode == "kvm" }?.peerId ?: return
        peerHubServer.sendKvmInputToPeer(peerId, JSONObject().put("kind", "android_action").put("action", action))
    }

    fun controlHostClient(peerId: String) {
        val target = _hostClients.value.firstOrNull { it.peerId == peerId } ?: return
        _state.value = _state.value.copy(
            activeHostControlPeerId = peerId,
            hostName = target.deviceName,
            remoteOs = target.platform,
            streamActive = true,
            streamDirection = "win_to_android",
            errorMsg = null
        )
        decoder.reset()
        peerHubServer.requestRemoteClientStream(peerId, 1280, 720, 60, 10)
    }

    fun stopControlHostClient(exitRemote: Boolean = true) {
        val peerId = _state.value.activeHostControlPeerId ?: return
        peerHubServer.stopRemoteClientStream(peerId, exitSecondaryApp = exitRemote)
        _state.value = _state.value.copy(
            activeHostControlPeerId = null,
            streamActive = false
        )
    }

    // ===== HI-RES PRE-CACHED & SYNCHRONIZED MULTI-ROOM AUDIO PLAYBACK (DSD, FLAC, WAV, LOSSLESS) =====
    private fun resolveTrackHttpUrl(streamPath: String): String {
        val httpBase = _state.value.httpBaseUrl
        return when {
            streamPath.startsWith("http://") || streamPath.startsWith("https://") -> streamPath
            streamPath.startsWith("/relay/proxy/") && httpBase.contains("/relay/proxy/") ->
                httpBase.substringBefore("/relay/proxy/") + streamPath
            else -> "$httpBase$streamPath"
        }
    }

    private fun extractAndroidOwnerPeerId(streamPath: String): String {
        val prefix = "/api/android-music/stream/"
        val idx = streamPath.indexOf(prefix)
        if (idx < 0) return ""
        val rest = streamPath.substring(idx + prefix.length)
        val slash = rest.indexOf('/')
        return if (slash > 0) rest.substring(0, slash) else ""
    }

    fun precacheTrackAsync(
        trackId: String,
        streamPath: String,
        ext: String,
        cacheKey: String = trackId
    ) {
        val url = resolveTrackHttpUrl(streamPath)
        if (url.isBlank()) return
        val ownerPeerId = extractAndroidOwnerPeerId(streamPath)
        if (ownerPeerId.isNotBlank() && ownerPeerId == stablePeerId) {
            // Already stored locally on this device!
            val map = _cachedProgressMap.value.toMutableMap()
            map[trackId] = 100
            _cachedProgressMap.value = map
            sendControl(
                JSONObject().apply {
                    put("type", "music_cache_status")
                    put("trackId", trackId)
                    put("progress", 100)
                    put("cached", true)
                }
            )
            return
        }
        scope.launch(Dispatchers.IO) {
            streamCache.precacheTrack(cacheKey, url, ext) { pct ->
                val map = _cachedProgressMap.value.toMutableMap()
                map[trackId] = pct
                _cachedProgressMap.value = map
                _state.value = _state.value.copy(
                    musicCacheProgress = if (_state.value.currentTrack?.id == trackId) pct else _state.value.musicCacheProgress,
                    musicCachedMb = streamCache.totalCachedBytes() / (1024f * 1024f)
                )
                sendControl(
                    JSONObject().apply {
                        put("type", "music_cache_status")
                        put("trackId", trackId)
                        put("progress", pct)
                        put("cached", pct >= 100)
                    }
                )
            }
        }
    }

    fun playTrackSyncedFromUi(track: TrackInfo) {
        // Strict mutual exclusion: stop any live All-Apps audio bridge before starting Library track
        if (_state.value.liveAudioDirection != "off") {
            DuoCaptureService.instance?.stopAudioCapture()
            audioEngine.stopPlayback()
            _state.value = _state.value.copy(liveAudioDirection = "off", musicAudioLevel = 0f)
            sendControl(JSONObject().put("type", "audio_bridge_stop"))
            if (_hostClients.value.isNotEmpty()) {
                peerHubServer.broadcastControl(JSONObject().put("type", "audio_bridge_stop"))
            }
        }
        val st = _state.value
        if (st.connected && st.remoteOs == "windows") {
            val sp = if (track.source == "android" && !track.streamPath.startsWith("/api/android-music/stream/and-")) {
                "/api/android-music/stream/$stablePeerId/${track.id}"
            } else {
                track.streamPath
            }
            _state.value = st.copy(currentTrack = track)
            sendControl(
                JSONObject()
                    .put("type", "music_sync_play")
                    .put("trackId", track.id)
                    .put("source", track.source)
                    .put("streamPath", sp)
                    .put("positionMs", 0)
                    .put("qualityMode", "bit_perfect")
                    .put("volume", st.musicVolume.toDouble())
            )
            return
        }
        playTrackOnAndroid(track)
    }

    fun playTrackOnAndroid(
        track: TrackInfo,
        startPositionMs: Int = 0,
        scheduledStartServerMs: Long = 0L
    ) {
        scheduledSyncPlayJob?.cancel()
        scheduledSyncPlayJob = scope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(currentTrack = track)

            val ownerPeerId = if (track.source == "android") extractAndroidOwnerPeerId(track.streamPath) else ""
            val localUri = if (track.source == "android" && (ownerPeerId.isBlank() || ownerPeerId == stablePeerId)) {
                androidMusicServer.getUriForTrack(track.id)
            } else {
                null
            }
            val cacheKey = if (track.source == "android" && ownerPeerId.isNotBlank()) {
                "and_${ownerPeerId}_${track.id}"
            } else {
                track.id
            }
            val isDsd = track.isDsd || track.ext.equals(".dsf", true) || track.ext.equals(".dff", true)
            val httpUrl = resolveTrackHttpUrl(track.streamPath)

            // Step 1: Resolve local cached file or pre-cache without blocking non-DSD instant sync start!
            val localFile: File? = if (localUri != null) {
                null
            } else {
                val cached = streamCache.getCachedFile(cacheKey, track.ext)
                if (cached != null) {
                    val map = _cachedProgressMap.value.toMutableMap()
                    map[track.id] = 100
                    _cachedProgressMap.value = map
                    sendControl(
                        JSONObject().apply {
                            put("type", "music_cache_status")
                            put("trackId", track.id)
                            put("progress", 100)
                            put("cached", true)
                        }
                    )
                    cached
                } else if (isDsd || track.source == "windows") {
                    streamCache.precacheTrack(cacheKey, httpUrl, track.ext) { pct ->
                        val map = _cachedProgressMap.value.toMutableMap()
                        map[track.id] = pct
                        _cachedProgressMap.value = map
                        _state.value = _state.value.copy(
                            musicCacheProgress = pct,
                            musicCachedMb = streamCache.totalCachedBytes() / (1024f * 1024f)
                        )
                        sendControl(
                            JSONObject().apply {
                                put("type", "music_cache_status")
                                put("trackId", track.id)
                                put("progress", pct)
                                put("cached", pct >= 100)
                            }
                        )
                    }
                } else {
                    // Remote Android track not cached yet: stream via HTTP Range immediately to hit the 700ms
                    // sync barrier on ALL devices, while warming local disk cache in the background!
                    precacheTrackAsync(track.id, track.streamPath, track.ext, cacheKey)
                    null
                }
            }

            // Step 2: Route DSD (.dsf/.dff) -> Hires-DAC DsdHiResPlayer; others -> Pre-Prepared MediaPlayer
            // CRITICAL Hires-DAC Sync Improvement: ALWAYS prepare() & seekTo() BEFORE waiting on the
            // scheduledStartServerMs countdown barrier so decoder init latency (80-220ms across devices)
            // NEVER creates start-time echo between Windows, Pad 5 Pro, HTC 5G Hub & MiTV!
            updateSyncWifiLock(true)
            filteredDriftMs = 0.0
            consecutiveDriftHits = 0

            if (isDsd && localFile != null) {
                launch(Dispatchers.Main) {
                    runCatching { mediaPlayer?.stop(); mediaPlayer?.release() }
                    mediaPlayer = null
                }
                usingDsdPlayer = true
                dsdPlayer.setVolume(_state.value.musicVolume)
                var adjustedPosMs = startPositionMs
                if (scheduledStartServerMs > 0L) {
                    val localTargetMs = scheduledStartServerMs - _state.value.clockOffsetMs
                    val waitMs = localTargetMs - System.currentTimeMillis()
                    if (waitMs > 12L && waitMs < 4000L) delay(waitMs - 10L)
                    val rem = localTargetMs - System.currentTimeMillis()
                    if (rem > 1L && rem < 30L) runCatching { Thread.sleep(rem) }
                    else if (rem < -25L) adjustedPosMs = (startPositionMs + abs(rem).toInt()).coerceAtLeast(0)
                }
                claimSystemAudioForDuo("duo_dsd_play")
                val ok = dsdPlayer.startFile(localFile, adjustedPosMs) {
                    _state.value = _state.value.copy(musicPlaying = false)
                    updateSyncWifiLock(false)
                    releaseSystemAudioIfIdle("duo_dsd_completed")
                }
                if (ok) {
                    _state.value = _state.value.copy(
                        currentTrack = track,
                        musicPlaying = true,
                        musicPositionMs = adjustedPosMs,
                        musicDurationMs = dsdPlayer.durationMs()
                    )
                }
            } else {
                usingDsdPlayer = false
                dsdPlayer.stop()
                runCatching {
                    val oldMp = mediaPlayer
                    mediaPlayer = null
                    runCatching { oldMp?.stop(); oldMp?.reset(); oldMp?.release() }

                    val playMode = when {
                        localFile != null && localFile.exists() -> "cached_file"
                        localUri != null -> "local_uri"
                        else -> "http_stream"
                    }
                    val mp = MediaPlayer().apply {
                        setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        when {
                            localFile != null && localFile.exists() -> setDataSource(localFile.absolutePath)
                            localUri != null -> setDataSource(context, localUri)
                            else -> setDataSource(httpUrl)
                        }
                        setVolume(_state.value.musicVolume, _state.value.musicVolume)
                        // Synchronously pre-prepare on IO thread BEFORE countdown!
                        prepare()
                        setOnCompletionListener {
                            _state.value = _state.value.copy(musicPlaying = false)
                            updateSyncWifiLock(false)
                            releaseSystemAudioIfIdle("duo_mediaplayer_completed")
                        }
                    }

                    var targetPos = startPositionMs
                    if (scheduledStartServerMs > 0L) {
                        val localTargetMs = scheduledStartServerMs - _state.value.clockOffsetMs
                        val earlyWait = localTargetMs - System.currentTimeMillis()
                        if (earlyWait < -25L) {
                            targetPos = (startPositionMs + abs(earlyWait).toInt()).coerceAtLeast(0)
                        }
                        if (targetPos > 0) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                mp.seekTo(targetPos.toLong(), MediaPlayer.SEEK_CLOSEST)
                            } else {
                                mp.seekTo(targetPos)
                            }
                        }
                        // Coarse coroutine wait down to 14ms before exact sync timestamp
                        val waitAfterSeek = localTargetMs - System.currentTimeMillis()
                        if (waitAfterSeek > 14L && waitAfterSeek < 4500L) {
                            delay(waitAfterSeek - 12L)
                        }
                        // Fine monotonic precision barrier (±1-2ms)
                        while (true) {
                            val rem = localTargetMs - System.currentTimeMillis()
                            if (rem <= 1L) break
                            if (rem > 5L) Thread.sleep(2L) else Thread.yield()
                        }
                    } else if (targetPos > 0) {
                        mp.seekTo(targetPos)
                    }

                    mediaPlayer = mp
                    claimSystemAudioForDuo("duo_mediaplayer_start")
                    mp.start()
                    DuoLogger.info("audio", "Sync play started: ${track.title}", "mode=$playMode src=${track.source} pos=${targetPos}ms")
                    _state.value = _state.value.copy(
                        currentTrack = track,
                        musicPlaying = true,
                        musicPositionMs = targetPos,
                        musicDurationMs = mp.duration.coerceAtLeast(0)
                    )
                }.onFailure { err ->
                    DuoLogger.warn("audio", "Synced playback failed: ${track.title}", err.message ?: err.javaClass.simpleName)
                    updateSyncWifiLock(false)
                }
            }
        }
    }

    fun toggleMusicPlayPause() {
        val st = _state.value
        // If connected to Windows Host, relay toggle so ALL synced speakers pause/resume together!
        if (st.connected && st.remoteOs == "windows") {
            sendControl(
                JSONObject()
                    .put("type", "music_remote_control")
                    .put("action", "toggle")
            )
            return
        }
        if (usingDsdPlayer) {
            if (dsdPlayer.isPlaying()) {
                dsdPlayer.pause()
                _state.value = _state.value.copy(musicPlaying = false, musicAudioLevel = 0f)
                releaseSystemAudioIfIdle("duo_dsd_paused")
            } else {
                claimSystemAudioForDuo("duo_dsd_resume")
                dsdPlayer.resume()
                _state.value = _state.value.copy(musicPlaying = true)
                triggerAllSync()
            }
            com.duo.remote.media.DuoMediaBrowserService.syncFromState(context, _state.value)
            return
        }
        val mp = mediaPlayer
        if (mp == null) {
            val track = st.currentTrack ?: getAllMusicTracks().firstOrNull()
            if (track != null) playTrackSyncedFromUi(track)
            return
        }
        runCatching {
            if (mp.isPlaying) {
                mp.pause()
                _state.value = _state.value.copy(musicPlaying = false, musicAudioLevel = 0f)
                releaseSystemAudioIfIdle("duo_mediaplayer_paused")
            } else {
                claimSystemAudioForDuo("duo_mediaplayer_resume")
                mp.start()
                _state.value = _state.value.copy(musicPlaying = true)
                triggerAllSync()
            }
            com.duo.remote.media.DuoMediaBrowserService.syncFromState(context, _state.value)
        }
    }

    fun retryAudioSync() {
        lagSkippedLocal = false
        consecutiveResyncs = 0
        consecutiveDriftHits = 0
        filteredDriftMs = 0.0
        _state.value = _state.value.copy(musicSyncLagSkipped = false, musicSyncLagReason = "")
        val track = _state.value.currentTrack
        if (track != null) {
            DuoLogger.info("audio", "Retrying audio sync for ${track.title}")
            sendControl(JSONObject().put("type", "music_sync_retry").put("trackId", track.id))
        }
    }

    private fun startAudioSyncFailoverWatchdog() {
        if (failoverWatchdogJob?.isActive == true) return
        failoverWatchdogJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(1500L)
                val st = _state.value
                val track = st.currentTrack
                if (track == null || !st.musicPlaying) {
                    if (st.actingAsAudioSyncHost) stopStandbyAudioSyncHost("playback stopped")
                    continue
                }
                val now = System.currentTimeMillis()
                if (st.actingAsAudioSyncHost) {
                    // Check if Original Host came back online -> Failback seamlessly!
                    val origIp = originAudioHostIp
                    val origPort = originAudioHostPort
                    if (origIp.isNotBlank()) {
                        val origAlive = runCatching {
                            val req = Request.Builder().url("http://$origIp:$origPort/api/info").get().build()
                            val qc = okHttp.newBuilder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
                            qc.newCall(req).execute().use { it.isSuccessful }
                        }.getOrDefault(false)
                        if (origAlive) {
                            DuoLogger.info("audio", "Original Audio Sync Host $origIp:$origPort is back -> handing back sync host")
                            val curPos = currentPlaybackPosMs()
                            stopStandbyAudioSyncHost("original host returned")
                            if (!st.connected || st.hostIp != origIp) {
                                connect(origIp, origPort)
                            }
                            delay(900L)
                            sendControl(
                                JSONObject()
                                    .put("type", "audio_sync_handoff")
                                    .put("trackId", track.id)
                                    .put("source", track.source)
                                    .put("streamPath", track.streamPath)
                                    .put("positionMs", curPos)
                                    .put("playing", true)
                                    .put("volume", st.musicVolume.toDouble())
                            )
                        }
                    }
                    continue
                }

                // If host beacon stopped for >6000ms AND original host is genuinely disconnected/unreachable,
                // elect deterministic Standby Audio Sync Host! (Prevents false flap when host simply pauses beacons.)
                if (lastAudioSyncBeaconRxMs > 0L && now - lastAudioSyncBeaconRxMs > 6000L && audioSyncMembers.isNotEmpty()) {
                    val hostDisconnected = !st.connected || controlWs == null
                    val origIp = originAudioHostIp
                    val origPort = originAudioHostPort
                    val origStillAlive = if (hostDisconnected && origIp.isNotBlank()) {
                        runCatching {
                            val req = Request.Builder().url("http://$origIp:$origPort/api/info").get().build()
                            val qc = okHttp.newBuilder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
                            qc.newCall(req).execute().use { it.isSuccessful }
                        }.getOrDefault(false)
                    } else {
                        true
                    }
                    if (!hostDisconnected || origStillAlive) {
                        lastAudioSyncBeaconRxMs = now
                        continue
                    }
                    val sorted = audioSyncMembers.sortedWith(compareBy({ it.third }, { it.first }))
                    val candidate = sorted.firstOrNull()
                    if (candidate != null && candidate.first == stablePeerId) {
                        promoteToStandbyAudioSyncHost(track)
                    } else if (candidate != null && candidate.second.isNotBlank() && !st.connected) {
                        // Connect to the newly elected Standby Audio Sync Host!
                        DuoLogger.info("audio", "Audio Sync Host offline -> following Standby Host ${candidate.second}:${DuoProtocol.ANDROID_HUB_PORT}")
                        lastAudioSyncBeaconRxMs = now
                        connect(candidate.second, DuoProtocol.ANDROID_HUB_PORT)
                    }
                }
            }
        }
    }

    private fun currentPlaybackPosMs(): Int {
        return if (usingDsdPlayer) dsdPlayer.positionMs()
        else runCatching { mediaPlayer?.currentPosition ?: _state.value.musicPositionMs }.getOrDefault(_state.value.musicPositionMs)
    }

    private fun promoteToStandbyAudioSyncHost(track: TrackInfo) {
        if (_state.value.actingAsAudioSyncHost) return
        ptpClock.startStandbyServer(DuoProtocol.PTP_PORT)
        currentAudioSyncHostPeerId = stablePeerId
        _state.value = _state.value.copy(
            actingAsAudioSyncHost = true,
            audioSyncHostName = "${Build.MODEL ?: "Android"} (Standby)"
        )
        DuoLogger.info("audio", "Promoted to Standby Audio Sync Host (original host disconnected)", "track=${track.title}")
        standbyBeaconJob?.cancel()
        standbyBeaconJob = scope.launch(Dispatchers.IO) {
            while (isActive && _state.value.actingAsAudioSyncHost && _state.value.musicPlaying) {
                val curTrack = _state.value.currentTrack ?: break
                val posMs = currentPlaybackPosMs()
                val membersArr = JSONArray()
                for (m in audioSyncMembers) {
                    membersArr.put(JSONObject().put("peerId", m.first).put("ip", m.second).put("slot", m.third))
                }
                peerHubServer.broadcastControl(
                    JSONObject()
                        .put("type", "music_sync_beacon")
                        .put("trackId", curTrack.id)
                        .put("source", curTrack.source)
                        .put("playing", true)
                        .put("positionMs", posMs)
                        .put("serverNow", System.currentTimeMillis())
                        .put("syncHostPeerId", stablePeerId)
                        .put("originHostPeerId", originAudioHostPeerId)
                        .put("originHostIp", originAudioHostIp)
                        .put("originHostPort", originAudioHostPort)
                        .put("members", membersArr)
                )
                delay(750L)
            }
        }
    }

    private fun stopStandbyAudioSyncHost(reason: String) {
        ptpClock.stopStandbyServer()
        standbyBeaconJob?.cancel()
        standbyBeaconJob = null
        if (_state.value.actingAsAudioSyncHost) {
            _state.value = _state.value.copy(actingAsAudioSyncHost = false, audioSyncHostName = "")
            DuoLogger.info("audio", "Stepped down from Standby Audio Sync Host ($reason)")
        }
    }

    private fun prepareTrackForBarrier(track: TrackInfo, startPositionMs: Int) {
        val myGen = ++prepareGen
        scheduledSyncPlayJob?.cancel()
        lagSkippedLocal = false
        consecutiveResyncs = 0
        consecutiveDriftHits = 0
        filteredDriftMs = 0.0
        preparedTrackId = ""
        preparedTrackTitle = track.title
        _state.value = _state.value.copy(
            currentTrack = track,
            musicSyncLagSkipped = false,
            musicSyncLagReason = ""
        )
        scheduledSyncPlayJob = scope.launch(Dispatchers.IO) {
            if (myGen != prepareGen) return@launch
            val tStart = System.currentTimeMillis()
            val ownerPeerId = if (track.source == "android") extractAndroidOwnerPeerId(track.streamPath) else ""
            val localUri = if (track.source == "android" && (ownerPeerId.isBlank() || ownerPeerId == stablePeerId)) {
                androidMusicServer.getUriForTrack(track.id)
            } else {
                null
            }
            val cacheKey = if (track.source == "android" && ownerPeerId.isNotBlank()) {
                "and_${ownerPeerId}_${track.id}"
            } else {
                track.id
            }
            val isDsd = track.isDsd || track.ext.equals(".dsf", true) || track.ext.equals(".dff", true)
            val httpUrl = resolveTrackHttpUrl(track.streamPath)

            val localFile: File? = if (localUri != null) {
                null
            } else {
                streamCache.getCachedFile(cacheKey, track.ext) ?: run {
                    // Always warm cache during prepare barrier (non-DSD caps quickly inside host timeout)
                    if (isDsd || track.source == "windows") {
                        streamCache.precacheTrack(cacheKey, httpUrl, track.ext) { pct ->
                            val map = _cachedProgressMap.value.toMutableMap()
                            map[track.id] = pct
                            _cachedProgressMap.value = map
                            sendControl(
                                JSONObject()
                                    .put("type", "music_cache_status")
                                    .put("trackId", track.id)
                                    .put("progress", pct)
                                    .put("cached", pct >= 100)
                            )
                        }
                    } else {
                        precacheTrackAsync(track.id, track.streamPath, track.ext, cacheKey)
                        null
                    }
                }
            }

            if (isDsd && localFile != null) {
                preparedTrackId = track.id
                sendControl(
                    JSONObject()
                        .put("type", "music_sync_ready")
                        .put("trackId", track.id)
                        .put("cached", true)
                        .put("prepareMs", System.currentTimeMillis() - tStart)
                )
                return@launch
            }

            usingDsdPlayer = false
            seekStallDetectedForTrack = false
            dsdPlayer.stop()
            runCatching {
                val oldMp = mediaPlayer
                mediaPlayer = null
                runCatching { oldMp?.stop(); oldMp?.reset(); oldMp?.release() }

                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    when {
                        localFile != null && localFile.exists() -> setDataSource(localFile.absolutePath)
                        localUri != null -> setDataSource(context, localUri)
                        else -> setDataSource(httpUrl)
                    }
                    setVolume(_state.value.musicVolume, _state.value.musicVolume)
                    prepare()
                    if (startPositionMs > 0) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            seekTo(startPositionMs.toLong(), MediaPlayer.SEEK_CLOSEST)
                        } else {
                            seekTo(startPositionMs)
                        }
                    }
                    setOnSeekCompleteListener { player ->
                        if (_state.value.musicPlaying && !lagSkippedLocal && !player.isPlaying) {
                            runCatching { player.start() }
                        }
                    }
                    setOnErrorListener { _, what, extra ->
                        DuoLogger.warn("audio", "MediaPlayer error: ${track.title}", "what=$what extra=$extra")
                        false
                    }
                    setOnCompletionListener {
                        _state.value = _state.value.copy(musicPlaying = false)
                        updateSyncWifiLock(false)
                    }
                }
                if (myGen != prepareGen) {
                    runCatching { mp.release() }
                    return@launch
                }
                mediaPlayer = mp
                preparedTrackId = track.id
                preparedTrackTitle = track.title
                val prepMs = System.currentTimeMillis() - tStart
                val isCachedNow = localUri != null || (localFile != null && localFile.exists())
                DuoLogger.info("audio", "Sync pre-prepare ready: ${track.title}", "cached=$isCachedNow prepMs=$prepMs")
                sendControl(
                    JSONObject()
                        .put("type", "music_sync_ready")
                        .put("trackId", track.id)
                        .put("cached", isCachedNow)
                        .put("prepareMs", prepMs)
                )
            }.onFailure { err ->
                DuoLogger.warn("audio", "Sync pre-prepare failed: ${track.title}", err.message ?: err.javaClass.simpleName)
                lagSkippedLocal = true
                _state.value = _state.value.copy(musicSyncLagSkipped = true, musicSyncLagReason = "prepare_error")
                sendControl(
                    JSONObject()
                        .put("type", "music_sync_lag_skip")
                        .put("trackId", track.id)
                        .put("reason", err.message ?: "prepare_error")
                        .put("driftMs", 0)
                )
            }
        }
    }

    private fun releasePreparedTrackAt(trackId: String, startPositionMs: Int, startAtServerMs: Long) {
        scope.launch(Dispatchers.IO) {
            if (lagSkippedLocal) return@launch
            // If prepare is still finishing, wait up to 2s max
            val waitPrepStart = System.currentTimeMillis()
            while (preparedTrackId != trackId && System.currentTimeMillis() - waitPrepStart < 2000L) {
                delay(25L)
            }
            val mp = mediaPlayer ?: return@launch
            if (preparedTrackId != trackId) return@launch
            updateSyncWifiLock(true)
            val localTargetMs = startAtServerMs - _state.value.clockOffsetMs
            val waitMs = localTargetMs - System.currentTimeMillis()
            if (waitMs > 14L && waitMs < 4500L) {
                delay(waitMs - 12L)
            }
            while (true) {
                val rem = localTargetMs - System.currentTimeMillis()
                if (rem <= 1L) break
                if (rem > 5L) Thread.sleep(2L) else Thread.yield()
            }
            val lateMs = (System.currentTimeMillis() - localTargetMs).coerceAtLeast(0L)
            if (lateMs > 40L) {
                runCatching {
                    val adj = (startPositionMs + lateMs.toInt()).coerceAtLeast(0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) mp.seekTo(adj.toLong(), MediaPlayer.SEEK_CLOSEST)
                    else mp.seekTo(adj)
                }
            }
            runCatching {
                val targetStartPos = startPositionMs.coerceAtLeast(0)
                if (targetStartPos > 0) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) mp.seekTo(targetStartPos.toLong(), MediaPlayer.SEEK_CLOSEST)
                    else mp.seekTo(targetStartPos)
                }
                withContext(Dispatchers.Main) {
                    mp.start()
                }
                lastAudioSyncBeaconRxMs = System.currentTimeMillis()
                seekSettleUntilMs = System.currentTimeMillis() + 5800L
                val loggedTitle = preparedTrackTitle.ifBlank { _state.value.currentTrack?.title ?: trackId }
                _state.value = _state.value.copy(
                    musicPlaying = true,
                    musicPositionMs = startPositionMs,
                    musicDurationMs = mp.duration.coerceAtLeast(0)
                )
                startAudioSyncFailoverWatchdog()
                DuoLogger.info("audio", "Sync GO released: $loggedTitle", "late=${lateMs}ms pos=${startPositionMs}ms lead=${deviceSeekLeadMs}ms playing=${mp.isPlaying}")
            }
        }
    }

    fun seekMusic(positionMs: Int) {
        val cleanMs = positionMs.coerceAtLeast(0)
        val st = _state.value
        if (st.connected && st.remoteOs == "windows") {
            _state.value = st.copy(musicPositionMs = cleanMs)
            sendControl(
                JSONObject()
                    .put("type", "music_remote_control")
                    .put("action", "seek")
                    .put("positionMs", cleanMs)
            )
            return
        }
        if (usingDsdPlayer) {
            dsdPlayer.seekTo(cleanMs)
            _state.value = _state.value.copy(musicPositionMs = cleanMs)
            return
        }
        runCatching {
            val mp = mediaPlayer ?: return@runCatching
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mode = if (seekStallDetectedForTrack) MediaPlayer.SEEK_PREVIOUS_SYNC else MediaPlayer.SEEK_CLOSEST
                mp.seekTo(cleanMs.toLong(), mode)
            } else {
                mp.seekTo(cleanMs)
            }
            scope.launch(Dispatchers.Main) {
                if (_state.value.musicPlaying && !lagSkippedLocal && !mp.isPlaying) {
                    runCatching { mp.start() }
                }
            }
            seekSettleUntilMs = System.currentTimeMillis() + 3200L
            _state.value = _state.value.copy(musicPositionMs = cleanMs)
        }
    }

    fun setMusicVolume(vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        _state.value = _state.value.copy(musicVolume = v)
        dsdPlayer.setVolume(v)
        sampleSyncEngine.setVolume(v)
        runCatching { mediaPlayer?.setVolume(v, v) }
        audioEngine.setVolume(v)
    }

    // ===== HARDWARE SOURCE-DEVICE VOLUME CONTROL (Windows Master Volume <-> Android Media Volume) =====
    fun readLocalSystemVolumePct(): Int {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            ((cur * 100f) / max).toInt().coerceIn(0, 100)
        }.getOrDefault(80)
    }

    fun handleLocalHardwareVolumeCommand(action: String, level: Int, muted: Boolean): Pair<Int, Boolean> {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val targetIdx = when (action) {
                "up" -> (cur + 1).coerceAtMost(max)
                "down" -> (cur - 1).coerceAtLeast(0)
                "mute" -> {
                    if (muted) {
                        if (cur > 0) preMuteVolumeIdx = cur
                        0
                    } else {
                        if (preMuteVolumeIdx > 0) preMuteVolumeIdx.coerceAtMost(max) else maxOf(1, cur)
                    }
                }
                "get" -> cur
                else -> {
                    val idx = ((level.coerceIn(0, 100) * max) / 100f).toInt().coerceIn(0, max)
                    if (idx > 0) preMuteVolumeIdx = idx
                    idx
                }
            }
            if (action != "get") {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, 0)
            }
            val pct = ((targetIdx * 100f) / max).toInt().coerceIn(0, 100)
            val isMuted = targetIdx == 0
            _state.value = _state.value.copy(localSystemVolumePct = pct)
            DuoLogger.info("audio", "Android Media Volume -> $pct%", "action=$action")
            pct to isMuted
        }.getOrDefault(80 to false)
    }

    fun setLocalSystemVolume(pct: Int) {
        val (applied, isMuted) = handleLocalHardwareVolumeCommand("set", pct, false)
        sendControl(
            JSONObject()
                .put("type", "source_volume_state")
                .put("source", "android")
                .put("level", applied)
                .put("muted", isMuted)
        )
    }

    fun setRemoteSourceVolume(pct: Int) {
        val clamped = pct.coerceIn(0, 100)
        _state.value = _state.value.copy(sourceVolumeLevel = clamped, sourceVolumeMuted = clamped == 0)
        sendControl(
            JSONObject()
                .put("type", "source_volume")
                .put("target", _state.value.remoteOs)
                .put("action", "set")
                .put("level", clamped)
        )
    }

    fun toggleRemoteSourceMute() {
        val nextMute = !_state.value.sourceVolumeMuted
        _state.value = _state.value.copy(sourceVolumeMuted = nextMute)
        sendControl(
            JSONObject()
                .put("type", "source_volume")
                .put("target", _state.value.remoteOs)
                .put("action", "mute")
                .put("muted", nextMute)
        )
    }

    @Volatile
    private var lastAllVolumeWriteMs = 0L

    fun setAllSpeakersVolume(pct: Int) {
        val clamped = pct.coerceIn(0, 100)
        lastAllVolumeWriteMs = System.currentTimeMillis()
        setMusicVolume(clamped / 100f)
        handleLocalHardwareVolumeCommand("set", clamped, false)
        _state.value = _state.value.copy(
            localSystemVolumePct = clamped,
            sourceVolumeLevel = clamped,
            sourceVolumeMuted = clamped == 0
        )
        val cmd = JSONObject()
            .put("type", "source_volume")
            .put("target", "all")
            .put("action", "set")
            .put("level", clamped)
        if (_state.value.connected) sendControl(cmd)
        if (peerHubServer.getConnectedClients().isNotEmpty()) {
            peerHubServer.broadcastControl(cmd)
        }
    }

    fun toggleAllSpeakersMute(muted: Boolean) {
        lastAllVolumeWriteMs = System.currentTimeMillis()
        handleLocalHardwareVolumeCommand("mute", _state.value.localSystemVolumePct, muted)
        _state.value = _state.value.copy(sourceVolumeMuted = muted)
        val cmd = JSONObject()
            .put("type", "source_volume")
            .put("target", "all")
            .put("action", "mute")
            .put("muted", muted)
        if (_state.value.connected) sendControl(cmd)
        if (peerHubServer.getConnectedClients().isNotEmpty()) {
            peerHubServer.broadcastControl(cmd)
        }
    }

    fun requestRemoteSourceVolume() {
        sendControl(
            JSONObject()
                .put("type", "source_volume")
                .put("target", _state.value.remoteOs)
                .put("action", "get")
        )
    }

    fun skipTrack(delta: Int) {
        val all = _windowsTracks.value + _androidTracks.value
        if (all.isEmpty()) return
        val cur = _state.value.currentTrack
        val idx = if (cur != null) all.indexOfFirst { it.id == cur.id && it.source == cur.source } else -1
        val next = all[(idx + delta + all.size) % all.size]
        playTrackSyncedFromUi(next)
    }

    // Resumable Bidirectional File Transfer (survives Wi-Fi/4G drops & auto-resumes from exact byte offset!)
    private fun ensureAutoResumeWatcherRunning() {
        if (autoResumeTransfersJob?.isActive == true) return
        autoResumeTransfersJob = scope.launch(Dispatchers.IO) {
            while (pendingResumableUploads.isNotEmpty() || pendingResumableDownloads.isNotEmpty()) {
                delay(4000L)
                resumeAllPausedTransfers()
            }
        }
    }

    fun resumeAllPausedTransfers() {
        val upJobs = pendingResumableUploads.values.toList()
        for (job in upJobs) {
            val base = if (job.useActiveHost) _state.value.httpBaseUrl else job.baseUrl
            if (base.isNotBlank() && !activeTransferIds.contains(job.transferId)) {
                scope.launch(Dispatchers.IO) {
                    executeResumableUpload(job.copy(baseUrl = base))
                }
            }
        }
        val dlJobs = pendingResumableDownloads.values.toList()
        for (job in dlJobs) {
            if (_state.value.connected && !activeTransferIds.contains(job.id)) {
                downloadIncomingFile(job.id, job.name, job.size, job.downloadPath)
            }
        }
    }

    fun resumeTransfer(id: String) {
        val up = pendingResumableUploads[id]
        if (up != null) {
            val base = if (up.useActiveHost) _state.value.httpBaseUrl.ifBlank { up.baseUrl } else up.baseUrl
            if (base.isNotBlank()) {
                scope.launch(Dispatchers.IO) { executeResumableUpload(up.copy(baseUrl = base)) }
            }
            return
        }
        val dl = pendingResumableDownloads[id]
        if (dl != null) {
            downloadIncomingFile(dl.id, dl.name, dl.size, dl.downloadPath)
        }
    }

    private fun executeResumableUpload(job: ResumableFileHelper.PendingUploadJob, forceResetOffset: Boolean = false) {
        if (!activeTransferIds.add(job.transferId)) return
        val uriStr = job.uri.toString()
        var lastSentBytes = _transfers.value.firstOrNull { it.id == job.transferId }?.transferred ?: 0L
        try {
            val status = if (forceResetOffset) {
                ResumableFileHelper.UploadStatusResult(0L, false)
            } else {
                ResumableFileHelper.queryUploadOffset(fileHttp, job.baseUrl, job.transferId, job.fileSize, job.fingerprint)
            }
            if (status.complete && job.fileSize > 0L) {
                pendingResumableUploads.remove(job.transferId)
                upsertTransfer(TransferRecord(job.transferId, job.fileName, job.fileSize, job.fileSize, "outgoing", "done", localUri = uriStr))
                return
            }
            val resumeOffset = if (job.fileSize > 0L) status.offset.coerceIn(0L, job.fileSize) else 0L
            lastSentBytes = resumeOffset
            val remainingBytes = if (job.fileSize > 0L) (job.fileSize - resumeOffset).coerceAtLeast(0L) else -1L

            upsertTransfer(
                TransferRecord(
                    id = job.transferId,
                    name = job.fileName,
                    size = job.fileSize,
                    transferred = resumeOffset,
                    direction = "outgoing",
                    status = "transferring",
                    localUri = uriStr
                )
            )
            val startTs = System.currentTimeMillis()
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = remainingBytes
                override fun writeTo(sink: BufferedSink) {
                    context.contentResolver.openInputStream(job.uri)?.use { ins ->
                        if (resumeOffset > 0L && !ResumableFileHelper.skipExact(ins, resumeOffset)) {
                            throw java.io.IOException("Unable to seek to resume offset $resumeOffset")
                        }
                        val buf = ByteArray(512 * 1024)
                        var sentNow = 0L
                        var lastNotify = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            sink.write(buf, 0, n)
                            sentNow += n
                            lastSentBytes = resumeOffset + sentNow
                            val now = System.currentTimeMillis()
                            if (now - lastNotify > 100L) {
                                lastNotify = now
                                val elapsed = ((now - startTs).coerceAtLeast(50L)) / 1000.0
                                upsertTransfer(
                                    TransferRecord(
                                        id = job.transferId,
                                        name = job.fileName,
                                        size = job.fileSize.coerceAtLeast(lastSentBytes),
                                        transferred = lastSentBytes,
                                        direction = "outgoing",
                                        status = "transferring",
                                        speedBps = (sentNow / elapsed).toLong(),
                                        localUri = uriStr
                                    )
                                )
                            }
                        }
                    } ?: throw java.io.IOException("Không mở được tệp cục bộ để gửi")
                }
            }

            val req = Request.Builder()
                .url("${job.baseUrl}/api/files/upload")
                .addHeader("X-File-Name", URLEncoder.encode(job.fileName, "UTF-8").replace("+", "%20"))
                .addHeader("X-File-Size", job.fileSize.toString())
                .addHeader("X-File-Offset", resumeOffset.toString())
                .addHeader("X-File-Fingerprint", job.fingerprint)
                .addHeader("X-Transfer-Id", job.transferId)
                .post(body)
                .build()

            fileHttp.newCall(req).execute().use { resp ->
                if (resp.code == 409 && !forceResetOffset) {
                    // Receiver reported partial mismatch -> cleanly restart once from byte 0
                    activeTransferIds.remove(job.transferId)
                    executeResumableUpload(job, forceResetOffset = true)
                    return
                }
                val elapsed = ((System.currentTimeMillis() - startTs).coerceAtLeast(50L)) / 1000.0
                if (resp.isSuccessful) {
                    pendingResumableUploads.remove(job.transferId)
                    val total = job.fileSize.coerceAtLeast(lastSentBytes)
                    upsertTransfer(
                        TransferRecord(
                            id = job.transferId,
                            name = job.fileName,
                            size = total,
                            transferred = total,
                            direction = "outgoing",
                            status = "done",
                            speedBps = ((total - resumeOffset).coerceAtLeast(total) / elapsed).toLong(),
                            localUri = uriStr
                        )
                    )
                } else {
                    pendingResumableUploads[job.transferId] = job
                    ensureAutoResumeWatcherRunning()
                    upsertTransfer(
                        TransferRecord(
                            id = job.transferId,
                            name = job.fileName,
                            size = job.fileSize.coerceAtLeast(lastSentBytes),
                            transferred = lastSentBytes,
                            direction = "outgoing",
                            status = "paused",
                            error = "HTTP ${resp.code} — chờ tiếp tục",
                            localUri = uriStr
                        )
                    )
                }
            }
        } catch (e: Exception) {
            pendingResumableUploads[job.transferId] = job
            ensureAutoResumeWatcherRunning()
            val pct = if (job.fileSize > 0L) ((lastSentBytes * 100L) / job.fileSize).toInt().coerceIn(0, 99) else 0
            upsertTransfer(
                TransferRecord(
                    id = job.transferId,
                    name = job.fileName,
                    size = job.fileSize.coerceAtLeast(lastSentBytes),
                    transferred = lastSentBytes,
                    direction = "outgoing",
                    status = "paused",
                    error = "Mất mạng tại $pct% — tự tiếp tục khi có mạng",
                    localUri = uriStr
                )
            )
        } finally {
            activeTransferIds.remove(job.transferId)
        }
    }

    fun uploadFilesToWindows(uris: List<Uri>) {
        val httpBase = _state.value.httpBaseUrl
        if (httpBase.isBlank()) return
        for (uri in uris) {
            scope.launch(Dispatchers.IO) {
                val (fileName, fileSize) = queryUriMeta(uri)
                val fp = ResumableFileHelper.computeUriFingerprint(context, uri, fileSize)
                val transferId = ResumableFileHelper.deterministicTransferId(fileName, fileSize, fp, "active_host")
                val job = ResumableFileHelper.PendingUploadJob(
                    transferId = transferId,
                    uri = uri,
                    fileName = fileName,
                    fileSize = fileSize,
                    fingerprint = fp,
                    baseUrl = httpBase,
                    useActiveHost = true
                )
                executeResumableUpload(job)
            }
        }
    }

    private fun downloadIncomingFile(id: String, name: String, size: Long, downloadPath: String) {
        val resolvedUrl = resolveTrackHttpUrl(downloadPath)
        if (resolvedUrl.isBlank()) return
        if (!activeTransferIds.add(id)) return

        val dlJob = ResumableFileHelper.PendingDownloadJob(id, name, size, downloadPath)
        scope.launch(Dispatchers.IO) {
            val partFile = ResumableFileHelper.partFile(context, "duo_download_parts", id)
            val metaFile = ResumableFileHelper.metaFile(context, "duo_download_parts", id)
            var received = if (partFile.exists()) partFile.length() else 0L
            try {
                val meta = ResumableFileHelper.readMeta(metaFile)
                if (meta != null && (meta.optString("name") != name || (size > 0L && meta.optLong("size", 0L) != size))) {
                    ResumableFileHelper.cleanupPart(context, "duo_download_parts", id)
                    received = 0L
                }
                if (size > 0L && received > size) {
                    ResumableFileHelper.cleanupPart(context, "duo_download_parts", id)
                    received = 0L
                }

                upsertTransfer(TransferRecord(id, name, size.coerceAtLeast(received), received, "incoming", "transferring"))
                val startTs = System.currentTimeMillis()
                var expectedTotal = size
                var finished = (expectedTotal > 0L && received == expectedTotal)

                if (!finished) {
                    val reqBuilder = Request.Builder()
                        .url(resolvedUrl)
                        .addHeader("Accept-Encoding", "identity")
                        .get()
                    if (received > 0L) {
                        reqBuilder.addHeader("Range", "bytes=$received-")
                    }

                    fileHttp.newCall(reqBuilder.build()).execute().use { resp ->
                        if (resp.code == 416) {
                            val cr = ResumableFileHelper.parseContentRange(resp.header("Content-Range"))
                            if (cr != null && cr.third > 0L && received == cr.third) {
                                expectedTotal = cr.third
                                finished = true
                                return@use
                            }
                            ResumableFileHelper.cleanupPart(context, "duo_download_parts", id)
                            throw java.io.IOException("Range mismatch — retrying from 0")
                        }
                        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                        val ins = resp.body?.byteStream() ?: throw java.io.IOException("Empty body")
                        val contentLen = resp.body?.contentLength() ?: -1L

                        val append: Boolean
                        if (resp.code == 206 && received > 0L) {
                            val cr = ResumableFileHelper.parseContentRange(resp.header("Content-Range"))
                            if (cr != null && cr.first == received) {
                                append = true
                                if (cr.third > 0L) expectedTotal = cr.third
                                else if (contentLen > 0L) expectedTotal = received + contentLen
                            } else {
                                append = false
                                received = 0L
                                if (contentLen > 0L) expectedTotal = contentLen
                            }
                        } else {
                            append = false
                            received = 0L
                            if (contentLen > 0L) expectedTotal = contentLen
                        }

                        ResumableFileHelper.writeMeta(
                            metaFile,
                            JSONObject().put("id", id).put("name", name).put("size", expectedTotal)
                        )

                        val startOffset = received
                        java.io.BufferedOutputStream(FileOutputStream(partFile, append), 512 * 1024).use { out ->
                            val buf = ByteArray(512 * 1024)
                            var lastNotify = 0L
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                if (now - lastNotify > 100L) {
                                    lastNotify = now
                                    val elapsed = ((now - startTs).coerceAtLeast(50L)) / 1000.0
                                    val spd = ((received - startOffset).coerceAtLeast(0L) / elapsed).toLong()
                                    upsertTransfer(
                                        TransferRecord(
                                            id = id,
                                            name = name,
                                            size = expectedTotal.coerceAtLeast(received),
                                            transferred = received,
                                            direction = "incoming",
                                            status = "transferring",
                                            speedBps = spd
                                        )
                                    )
                                }
                            }
                            out.flush()
                        }

                        if (expectedTotal <= 0L || received == expectedTotal) {
                            finished = true
                        } else {
                            throw java.io.IOException("Mất kết nối sớm ($received/$expectedTotal B)")
                        }
                    }
                }

                if (finished) {
                    val (destStream, destRef) = openDownloadOutputStream(name)
                    java.io.BufferedOutputStream(destStream, 512 * 1024).use { finalOut ->
                        ResumableFileHelper.copyFileToStream(partFile, finalOut)
                    }
                    ResumableFileHelper.cleanupPart(context, "duo_download_parts", id)
                    pendingResumableDownloads.remove(id)
                    val elapsed = ((System.currentTimeMillis() - startTs).coerceAtLeast(50L)) / 1000.0
                    val totalFinal = expectedTotal.coerceAtLeast(received)
                    upsertTransfer(TransferRecord(id, name, totalFinal, totalFinal, "incoming", "done", (totalFinal / elapsed).toLong(), localUri = destRef))
                    showFileReceivedToast(name)
                    sendControl(JSONObject().put("type", "file_progress").put("id", id).put("transferred", totalFinal).put("total", totalFinal).put("status", "done"))
                }
            } catch (e: Exception) {
                val saved = if (partFile.exists()) partFile.length() else received
                val pct = if (size > 0L) ((saved * 100L) / size).toInt().coerceIn(0, 99) else 0
                pendingResumableDownloads[id] = dlJob
                ensureAutoResumeWatcherRunning()
                upsertTransfer(
                    TransferRecord(
                        id = id,
                        name = name,
                        size = size.coerceAtLeast(saved),
                        transferred = saved,
                        direction = "incoming",
                        status = "paused",
                        error = "Mất mạng tại $pct% — tự tải tiếp khi có mạng"
                    )
                )
                sendControl(
                    JSONObject()
                        .put("type", "file_progress")
                        .put("id", id)
                        .put("transferred", saved)
                        .put("total", size.coerceAtLeast(saved))
                        .put("status", "paused")
                )
            } finally {
                activeTransferIds.remove(id)
            }
        }
    }

    fun setCustomDownloadLocation(uri: Uri?, label: String) {
        if (uri == null) {
            prefsStore.setCustomDownloadLocation("", "Download/DUO")
            DuoLogger.info("files", "Đã đặt thư mục tải về mặc định: Download/DUO")
        } else {
            prefsStore.setCustomDownloadLocation(uri.toString(), label)
            DuoLogger.info("files", "Đã chọn thư mục lưu tệp mới: $label")
        }
    }

    fun deleteTransferFiles(ids: Collection<String>, deleteLocalFile: Boolean = true) {
        if (ids.isEmpty()) return
        val idSet = ids.toSet()
        idSet.forEach { tid ->
            pendingResumableUploads.remove(tid)
            pendingResumableDownloads.remove(tid)
            ResumableFileHelper.cleanupPart(context, "duo_download_parts", tid)
            ResumableFileHelper.cleanupPart(context, "duo_upload_parts", tid)
        }
        val removed = _transfers.value.filter { it.id in idSet }
        _transfers.value = _transfers.value.filterNot { it.id in idSet }
        if (!deleteLocalFile) return
        scope.launch(Dispatchers.IO) {
            for (rec in removed) {
                if (rec.direction != "incoming" || rec.localUri.isBlank()) continue
                runCatching {
                    if (rec.localUri.startsWith("content://")) {
                        val u = Uri.parse(rec.localUri)
                        val deletedDoc = runCatching { DocumentsContract.deleteDocument(context.contentResolver, u) }.getOrDefault(false)
                        if (!deletedDoc) {
                            context.contentResolver.delete(u, null, null)
                        }
                    } else {
                        val f = File(rec.localUri)
                        if (f.exists()) f.delete()
                    }
                }
            }
        }
    }

    fun clearAllTransfers(deleteLocalFiles: Boolean = true) {
        val allIds = _transfers.value.map { it.id }
        deleteTransferFiles(allIds, deleteLocalFiles)
    }

    private fun openDownloadOutputStream(fileName: String): Pair<java.io.OutputStream, String> {
        val customTreeStr = prefsStore.customDownloadTreeUri.value
        if (customTreeStr.isNotBlank()) {
            val treeUri = runCatching { Uri.parse(customTreeStr) }.getOrNull()
            if (treeUri != null) {
                val created = runCatching {
                    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        DocumentsContract.getTreeDocumentId(treeUri)
                    )
                    val ext = fileName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
                    val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                    val docUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mime, fileName)
                        ?: throw IllegalStateException("createDocument returned null")
                    val os = context.contentResolver.openOutputStream(docUri)
                        ?: throw IllegalStateException("Unable to open SAF output stream")
                    os to docUri.toString()
                }.getOrNull()
                if (created != null) return created
            }
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DUO")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create file in Downloads/DUO")
            val stream = context.contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Unable to open output stream")
            stream to uri.toString()
        } else {
            val publicDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DUO")
            val targetDir = if (publicDir.exists() || publicDir.mkdirs()) publicDir
            else File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "DUO").apply { mkdirs() }
            val outFile = File(targetDir, fileName)
            FileOutputStream(outFile) to outFile.absolutePath
        }
    }

    fun resolveTransferUri(record: TransferRecord): Uri? {
        val candidates = mutableListOf<Uri>()

        if (record.localUri.isNotBlank()) {
            if (record.localUri.startsWith("content://")) {
                candidates.add(Uri.parse(record.localUri))
            } else {
                val f = File(record.localUri)
                if (f.exists()) {
                    runCatching {
                        androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                    }.getOrNull()?.let { candidates.add(it) }
                }
            }
        }

        if (candidates.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                context.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Downloads._ID),
                    "${MediaStore.Downloads.DISPLAY_NAME} = ?",
                    arrayOf(record.name),
                    "${MediaStore.Downloads.DATE_MODIFIED} DESC"
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val rowId = c.getLong(0)
                        candidates.add(android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, rowId))
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            val publicFile = File(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "DUO"), record.name)
            val appFile = File(File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir, "DUO"), record.name)
            val hit = when {
                publicFile.exists() -> publicFile
                appFile.exists() -> appFile
                else -> null
            }
            if (hit != null) {
                runCatching {
                    androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", hit)
                }.getOrNull()?.let { candidates.add(it) }
            }
        }

        return candidates.firstOrNull()
    }

    fun installTransferAppsSequentially(records: List<TransferRecord>): String {
        val items = mutableListOf<InstallQueueItem>()
        var missingFile = 0
        for (rec in records) {
            AppPackageClassifier.detectFormatByFileName(rec.name) ?: continue
            val uri = resolveTransferUri(rec)
            if (uri == null) {
                missingFile++
                continue
            }
            items.add(InstallQueueItem(id = rec.id, fileName = rec.name, uri = uri))
        }
        if (items.isEmpty()) {
            return if (missingFile > 0) {
                "Không tìm thấy tệp bộ cài trên thiết bị."
            } else {
                "Chưa tích chọn ứng dụng hợp lệ nào để cài đặt."
            }
        }
        return AppInstallQueue.enqueueAndStart(context, items)
    }

    fun installPackageUrisSequentially(uris: List<Uri>): String {
        if (uris.isEmpty()) return "Chưa chọn tệp bộ cài nào."
        val items = uris.mapIndexed { idx, uri ->
            val (name, _) = AppPackageManager.queryUriDisplayInfo(context, uri)
            InstallQueueItem(
                id = "ext-${System.currentTimeMillis()}-$idx",
                fileName = name,
                uri = uri
            )
        }
        return AppInstallQueue.enqueueAndStart(context, items)
    }

    fun openTransferFile(record: TransferRecord): String {
        val ext = record.name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
        val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
        val targetUri = resolveTransferUri(record)
        if (targetUri != null) {
            // Native DUO Package Installer for APK / APKS / XAPK / APKM (and AAB) via queue so completion shows "Mở ngay"
            if (AppPackageClassifier.isAppPackageFileName(record.name)) {
                return AppInstallQueue.enqueueAndStart(
                    context,
                    listOf(InstallQueueItem(id = record.id, fileName = record.name, uri = targetUri))
                )
            }
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(targetUri, mime)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (runCatching { context.startActivity(viewIntent) }.isSuccess) {
                return "Đã chọn & mở: ${record.name}"
            }
            val anyIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(targetUri, "*/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (runCatching { context.startActivity(Intent.createChooser(anyIntent, record.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) {
                return "Đã chọn: ${record.name}"
            }
        }

        if (record.direction == "incoming") {
            val dlIntent = Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(dlIntent) }.isSuccess) {
                return "Đã mở thư mục Downloads/DUO (${record.name})"
            }
        }
        return "Đã chọn: ${record.name}"
    }

    private fun handleControlMessage(text: String) {
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (json.optString("type")) {
            "clock_sync_res" -> {
                val t0 = json.optLong("t0", 0L)
                val serverNow = json.optLong("serverNow", 0L)
                val now = System.currentTimeMillis()
                val t1Us = json.optLong("t1Us", 0L)
                val t2Us = json.optLong("t2Us", 0L)
                val t3Us = json.optLong("t3Us", 0L)
                val isUsbOrWsOnly = !ptpClock.isUdpClientRunning() ||
                    _state.value.hostIp == "127.0.0.1" ||
                    _state.value.transport.contains("USB", ignoreCase = true)
                if (t1Us > 0L && t2Us > 0L && t3Us > 0L && (isUsbOrWsOnly || !ptpClock.stats.locked)) {
                    val t4Us = ptpClock.localMonoUs()
                    val rttUs = (t4Us - t1Us) - (t3Us - t2Us)
                    val offsetUs = ((t2Us - t1Us) + (t3Us - t4Us)) / 2L
                    ptpClock.recordWsEstimate(t4Us, offsetUs, rttUs)
                }
                if (t0 > 0L && serverNow > 0L) {
                    val rtt = (now - t0).coerceAtLeast(1L)
                    val offset = serverNow - (t0 + rtt / 2L)
                    synchronized(clockOffsetSamples) {
                        val existingBest = clockOffsetSamples.minByOrNull { it.first }
                        // Reject noisy Wi-Fi RTT spikes (>120ms) once a clean LAN sample (<40ms) is already locked!
                        if (existingBest != null && existingBest.first < 40L && rtt > 120L) {
                            _state.value = _state.value.copy(rttMs = rtt.toInt())
                        } else {
                            clockOffsetSamples.addLast(rtt to offset)
                            if (clockOffsetSamples.size > 12) clockOffsetSamples.removeFirst()
                            // Min-RTT PTP/NTP filter: pick the lowest-queue-delay sample (±1-2ms LAN accuracy!)
                            val best = clockOffsetSamples.minByOrNull { it.first } ?: (rtt to offset)
                            _state.value = _state.value.copy(clockOffsetMs = best.second, rttMs = rtt.toInt())
                        }
                    }
                }
            }
            "ping" -> sendControl(JSONObject().put("type", "pong").put("t", json.optLong("t")))
            "pong" -> {
                val sent = json.optLong("t", 0L)
                if (sent > 0L) {
                    val rtt = (System.currentTimeMillis() - sent).coerceAtLeast(1L).toInt()
                    _state.value = _state.value.copy(rttMs = rtt)
                }
            }
            "relay_host_offline" -> {
                _state.value = _state.value.copy(errorMsg = "Target PC (${_state.value.remoteDeviceId}) is offline on Cloud Relay.")
            }
            "hello" -> {
                val rOs = json.optString("os", "windows")
                val remoteHostLocked = json.optBoolean("usbHostLocked", false) ||
                    json.optString("usbHostRole", "none") in setOf("self", "peer", "android_host")
                val isUsbConn = _state.value.transport == "USB 0ms" ||
                    _state.value.hostIp == "127.0.0.1" ||
                    json.optBoolean("usbTransport", false)
                _suppressOfflineHotspotPrompt.value = true
                if (isUsbConn) {
                    _usbCableActive.value = true
                }
                if (remoteHostLocked) {
                    lockUsbSessionAsNonHost("ws_hello_host_locked")
                }
                _state.value = _state.value.copy(
                    hostName = json.optString("deviceName", if (rOs == "android") "Android" else "Windows PC"),
                    remoteOs = rOs,
                    hostWidth = json.optInt("screenWidth", 1920),
                    hostHeight = json.optInt("screenHeight", 1080),
                    displaySlot = json.optInt("displaySlot", 2)
                )
                sendControl(JSONObject().put("type", "get_display_layout"))
                syncKvmMouseSettingsToHost()
            }
            "display_layout_state" -> {
                val arr = json.optJSONArray("displays") ?: json.optJSONArray("nodes")
                val nodes = DisplayNode.listFromJsonArray(arr)
                if (nodes.isNotEmpty()) {
                    _displayLayout.value = nodes
                    nodes.firstOrNull { it.deviceId == stablePeerId }?.let { me ->
                        _state.value = _state.value.copy(displaySlot = me.displayIndex)
                    }
                }
            }
            "identify_display" -> {
                val dur = json.optLong("durationMs", 3000L).coerceIn(1000L, 10000L)
                val (sw, sh) = getDeviceResolution()
                val idx = json.optInt("displayIndex", _state.value.displaySlot)
                val devName = json.optString("deviceName", Build.MODEL ?: "Android").ifBlank { Build.MODEL ?: "Android" }
                val alias = json.optString("customName", devName).ifBlank { devName }
                wakeAndroidScreen()
                showIdentifyOverlay(
                    IdentifyOverlayState(
                        displayIndex = idx,
                        customName = alias,
                        deviceName = devName,
                        width = json.optInt("width", sw),
                        height = json.optInt("height", sh),
                        refreshRate = json.optInt("refreshRate", 60),
                        expiresAtMs = System.currentTimeMillis() + dur
                    )
                )
            }
            "rotate_screen" -> {
                val rot = json.optString("rotation", "next")
                onRotateScreenRequested?.invoke(rot)
            }
            "role_swap_ack", "promote_to_host" -> {
                val cName = json.optString("clientName", json.optString("hostName", "Client"))
                DuoLogger.info("network", "Role swap accepted/promoted by $cName — starting Android Hub :${DuoProtocol.ANDROID_HUB_PORT} & detaching old client socket!")
                usbSessionHostLocked = true
                usbAutoConnectSuppressed = true
                _usbHostLocked.value = true
                _suppressOfflineHotspotPrompt.value = true
                _usbConnectPrompt.value = null
                peerHubServer.start()
                _state.value = _state.value.copy(isActingAsHost = true, projectDirection = "android_to_win")
                scope.launch {
                    delay(120L)
                    disconnectSecondaryKeepHost()
                }
            }
            "set_language" -> {
                val incoming = json.optString("lang", "auto")
                prefsStore.setLangPref(incoming)
            }
            "set_battery_overlay" -> {
                prefsStore.setShowBatteryOverlay(json.optBoolean("enabled", true))
            }
            "start_learn_dpad_key" -> {
                val slot = json.optString("slot", "F9")
                startLearnDpadKey(slot)
            }
            "set_custom_key_binding" -> {
                val slot = json.optString("slot", "")
                val kind = json.optString("kind", "unassigned")
                val action = json.optString("action", "")
                val label = json.optString("label", "Chưa gán")
                assignCustomKeyPreset(slot, kind, action, label)
            }
            "get_custom_keys" -> {
                syncCustomKeysToHost()
            }
            "installer_push_offer" -> {
                val offerObj = json.optJSONObject("offer")
                if (offerObj != null) {
                    DuoInstallerPush.parseOffer(offerObj, _state.value.hostIp)?.let {
                        handleIncomingInstallerOffer(it)
                    }
                }
            }
            "usb_connect_prompt" -> {
                val hostName = json.optString("hostName", _state.value.hostName.ifBlank { "Windows PC" })
                val hostIp = json.optString("hostIp", _state.value.hostIp.ifBlank { "127.0.0.1" })
                val serial = json.optString("usbSerial", "")
                triggerUsbConnectPrompt(hostName, hostIp, serial)
            }
            "power_command" -> {
                val action = json.optString("action", "cancel_timer")
                val delaySec = json.optInt("delaySec", 0).coerceAtLeast(0)
                handleRemotePowerCommand(action, delaySec)
            }
            "mode_loading" -> {
                val act = json.optBoolean("active", false)
                if (act) {
                    val m = json.optString("mode", "")
                    val label = json.optString("modeLabel", "")
                    val slot = json.optInt("displaySlot", _state.value.displaySlot)
                    val dName = json.optString("deviceName", Build.MODEL ?: "Android")
                    val hName = json.optString("hostName", _state.value.hostName)
                    showModeLoadingOverlay(m, label, slot, dName, hName)
                } else {
                    clearModeLoadingOverlay()
                }
            }
            "project_mode_state" -> {
                val m = json.optString("mode", "source_only")
                val d = json.optString("direction", _state.value.projectDirection)
                val slot = json.optInt("displaySlot", _state.value.displaySlot)
                val receiveHost = d == "win_to_android" && m !in listOf("source_only", "kvm")
                DuoLogger.info("project", "Host project state: $m ($d) slot=#$slot")
                if (m == "source_only") {
                    clearModeLoadingOverlay()
                } else if (receiveHost && _state.value.streamFps <= 0) {
                    showModeLoadingOverlay(m, displaySlot = slot)
                } else if (m == "kvm") {
                    showModeLoadingOverlay("kvm", displaySlot = slot)
                    scope.launch {
                        delay(850L)
                        if (_modeLoadingOverlay.value?.mode == "kvm") clearModeLoadingOverlay()
                    }
                }
                if (m != "source_only") {
                    lockUsbSessionAsNonHost("project_mode_state:$m")
                    triggerFirstPairingKeymapGuideIfNeeded()
                }
                if (receiveHost) {
                    audioEngine.ensurePlaybackStarted()
                    wakeAndroidScreen()
                    // Bring DUO MainActivity to foreground automatically so HTC 5G Hub / Pad 5 Pro immediately
                    // transforms into its independent Monitor #N even if it was on the Home Screen!
                    runCatching {
                        val intent = android.content.Intent(
                            context,
                            Class.forName("com.duo.remote.MainActivity")
                        ).addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                                android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                        )
                        context.startActivity(intent)
                    }
                }
                val prevMode = _state.value.projectMode
                _state.value = _state.value.copy(
                    projectMode = m,
                    projectDirection = d,
                    displaySlot = slot,
                    streamActive = if (receiveHost) true else if (m in listOf("source_only", "kvm")) false else _state.value.streamActive,
                    streamDirection = if (receiveHost) "win_to_android" else _state.value.streamDirection
                )
                if (m == "kvm" && prevMode != "kvm") {
                    onKvmActiveChanged?.invoke(true)
                } else if (m != "kvm" && prevMode == "kvm") {
                    onKvmActiveChanged?.invoke(false)
                }
                if ((m == "source_only" || m == "kvm") && d == "win_to_android") {
                    stopAllStreams(notifyHost = false)
                    if (m == "kvm") {
                        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                        if (pm?.isInteractive == false) {
                            wakeAndroidScreen()
                        }
                    } else {
                        kvmCursorHideJob?.cancel()
                        _kvmCursor.value = null
                        DuoAccessibilityService.instance?.updateKvmCursor(false, 0.5f, 0.5f)
                        DuoBackgroundService.updateFallbackCursor(false, 0.5f, 0.5f, 1f, "crosshair")
                    }
                } else if (m != "kvm") {
                    kvmCursorHideJob?.cancel()
                    _kvmCursor.value = null
                    DuoAccessibilityService.instance?.updateKvmCursor(false, 0.5f, 0.5f)
                    DuoBackgroundService.updateFallbackCursor(false, 0.5f, 0.5f, 1f, "crosshair")
                }
            }
            "kvm_cursor" -> {
                val visible = json.optBoolean("visible", false)
                val nx = json.optDouble("nx", 0.5).toFloat().coerceIn(0f, 1f)
                val ny = json.optDouble("ny", 0.5).toFloat().coerceIn(0f, 1f)
                val scale = json.optDouble("scale", 1.0).toFloat().coerceIn(0.55f, 1.85f)
                val shape = json.optString("shape", "crosshair")
                val pressed = json.optBoolean("pressed", false)
                val clickPulse = json.optString("clickPulse", "")
                val extendOverlay = json.optBoolean("extendOverlay", false)
                kvmCursorHideJob?.cancel()
                if (extendOverlay) {
                    // Dedicated 60Hz Windows Extend Arrow Cursor overlay (fixes missing hardware cursor on MNA-AL00 & portrait VDD!)
                    if (visible) {
                        _kvmCursor.value = KvmCursorOverlayState(
                            visible = true,
                            nx = nx,
                            ny = ny,
                            scale = scale,
                            shape = "arrow",
                            updatedAtMs = System.currentTimeMillis(),
                            pressed = false,
                            extendOverlay = true
                        )
                        kvmCursorHideJob = scope.launch {
                            delay(30_000L)
                            if (_kvmCursor.value?.extendOverlay == true) _kvmCursor.value = null
                        }
                    } else if (_kvmCursor.value?.extendOverlay == true) {
                        _kvmCursor.value = null
                    }
                } else if (visible) {
                    val nowWake = System.currentTimeMillis()
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    if (pm?.isInteractive == false && nowWake - lastKvmWakeMs > 3000L) {
                        lastKvmWakeMs = nowWake
                        wakeAndroidScreen()
                    }
                    DuoAccessibilityService.instance?.updateKvmCursor(true, nx, ny, scale, shape, pressed, clickPulse)
                    if (!DuoAccessibilityService.isOverlayAttached) {
                        _kvmCursor.value = KvmCursorOverlayState(
                            visible = true,
                            nx = nx,
                            ny = ny,
                            scale = scale,
                            shape = shape,
                            updatedAtMs = System.currentTimeMillis(),
                            pressed = pressed,
                            clickPulseTs = if (clickPulse.isNotEmpty()) System.currentTimeMillis() else 0L,
                            extendOverlay = false
                        )
                        kvmCursorHideJob = scope.launch {
                            delay(120_000L)
                            _kvmCursor.value = null
                        }
                    } else {
                        _kvmCursor.value = null
                    }
                    DuoBackgroundService.updateFallbackCursor(!DuoAccessibilityService.isOverlayAttached, nx, ny, scale, shape, pressed, clickPulse)
                } else {
                    _kvmCursor.value = null
                    DuoAccessibilityService.instance?.updateKvmCursor(false, nx, ny, scale, shape, false, "")
                    DuoBackgroundService.updateFallbackCursor(false, nx, ny, scale, shape, false, "")
                }
            }
            "stream_status" -> {
                val act = json.optBoolean("active", false)
                val dir = json.optString("direction", "win_to_android")
                val sw = json.optInt("width", _state.value.streamWidth)
                val sh = json.optInt("height", _state.value.streamHeight)
                val slot = json.optInt("displaySlot", _state.value.displaySlot)
                if (dir == "win_to_android" && act) {
                    audioEngine.ensurePlaybackStarted()
                    _state.value = _state.value.copy(
                        streamActive = true,
                        streamDirection = "win_to_android",
                        displaySlot = slot,
                        streamWidth = if (sw > 0) sw else _state.value.streamWidth,
                        streamHeight = if (sh > 0) sh else _state.value.streamHeight
                    )
                }
            }
            "usb_role_claimed" -> {
                // Another device claimed Host -> immediately dismiss BOTH "Bạn có phải là Host không?" AND
                // "Không có mạng - Bật HotspotSync?" and lock session so neither dialog reappears!
                lockUsbSessionAsNonHost("ws_usb_role_claimed")
            }
            "set_android_screen_blank" -> {
                val blank = json.optBoolean("blank", false)
                _state.value = _state.value.copy(screenBlanked = blank)
                onScreenBlankChanged?.invoke(blank)
            }
            "wake_device" -> {
                wakeAndroidScreen()
            }
            "stream_start", "stream_config" -> {
                val dir = json.optString("direction", _state.value.streamDirection)
                if (dir == "android_to_win") {
                    if (json.optString("type") == "stream_start" && !_state.value.streamActive) {
                        showModeLoadingOverlay("control")
                    }
                    val (devW, devH) = getDeviceResolution()
                    val mode = json.optString("mode", "").lowercase()
                    val safeW = devW.coerceAtLeast(320)
                    val safeH = devH.coerceAtLeast(240)
                    val (reqW, reqH) = if (mode == "custom" && json.optInt("width", 0) >= 320 && json.optInt("height", 0) >= 240) {
                        com.duo.remote.media.H264CodecSupport.alignTo(json.optInt("width", safeW), 16, 320, 3840) to
                            com.duo.remote.media.H264CodecSupport.alignTo(json.optInt("height", safeH), 16, 240, 3840)
                    } else {
                        // ALWAYS derive capture dimensions from THIS device's live orientation & exact aspect ratio
                        // (immune to stale remote orientation or mismatched presets across every aspect ratio!)
                        val maxLong = when (mode) {
                            "4k", "2160p" -> maxOf(safeW, safeH).coerceAtMost(3840)
                            "high", "native", "2k", "1440p" -> maxOf(safeW, safeH).coerceAtMost(2560)
                            "1080p", "portrait_1080" -> maxOf(safeW, safeH).coerceAtMost(1920)
                            "medium", "720p", "portrait_720" -> maxOf(safeW, safeH).coerceAtMost(1280)
                            "low", "480p" -> maxOf(safeW, safeH).coerceAtMost(854)
                            "360p" -> maxOf(safeW, safeH).coerceAtMost(640)
                            else -> maxOf(safeW, safeH).coerceAtMost(1600) // auto
                        }
                        com.duo.remote.media.H264CodecSupport.fitAspectAligned(safeW, safeH, maxLong, alignment = 16)
                    }
                    val fps = json.optInt("fps", if (mode in setOf("low", "360p", "480p")) 30 else 60)
                    val mbps = json.optDouble(
                        "bitrateMbps",
                        when (mode) {
                            "high", "4k", "2160p" -> 20.0
                            "2k", "1440p" -> 14.0
                            "1080p" -> 10.0
                            "medium", "720p" -> 6.0
                            "low", "480p" -> 3.0
                            "360p" -> 1.8
                            else -> 10.0
                        }
                    ).toFloat()
                    val incAudio = json.optBoolean("includeAudio", true)
                    startShareAndroidToWindows(PendingAndroidStreamReq(reqW, reqH, fps, mbps, incAudio))
                }
            }
            "stream_stop" -> {
                val shouldExit = json.optBoolean("exitSecondaryApp", false)
                val userDisconnected = json.optBoolean("userDisconnected", false)
                clearModeLoadingOverlay()
                stopAllStreams(notifyHost = false)
                if (shouldExit || userDisconnected) {
                    hostDisconnectedByUser = true
                    usbAutoConnectSuppressed = true
                }
                if (shouldExit) {
                    performHostDisconnectExit()
                } else if (userDisconnected) {
                    disconnect(userInitiated = false, notifyHost = false)
                }
            }
            "host_disconnect" -> {
                val shouldExit = json.optBoolean("exitSecondaryApp", false)
                clearModeLoadingOverlay()
                stopAllStreams(notifyHost = false)
                hostDisconnectedByUser = true
                usbAutoConnectSuppressed = true
                if (shouldExit) {
                    performHostDisconnectExit()
                } else {
                    disconnect(userInitiated = false, notifyHost = false)
                }
            }
            "request_keyframe" -> DuoCaptureService.instance?.requestKeyframe()
            "touch" -> ensureAccessibilityServiceOrNotify()?.handleTouch(json.optString("action", "up"), json.optDouble("x", 0.5).toFloat(), json.optDouble("y", 0.5).toFloat())
            "kvm_input" -> {
                val kind = json.optString("kind", "")
                when (kind) {
                    "mouse_move" -> {
                        val nx = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f)
                        val ny = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f)
                        DuoAccessibilityService.instance?.updateKvmCursor(true, nx, ny, 1f, "crosshair")
                        if (json.optBoolean("dragging", false)) {
                            ensureAccessibilityServiceOrNotify()?.handleTouch("move", nx, ny)
                        }
                    }
                    "mouse_button" -> {
                        val btn = json.optString("button", "left")
                        val act = json.optString("action", "click")
                        val nx = json.optDouble("x", 0.5).toFloat().coerceIn(0f, 1f)
                        val ny = json.optDouble("y", 0.5).toFloat().coerceIn(0f, 1f)
                        if (btn == "right") {
                            if (act == "click" || act == "up") ensureAccessibilityServiceOrNotify()?.handleSystemAction("back")
                        } else if (act == "down" || act == "up") {
                            ensureAccessibilityServiceOrNotify()?.handleTouch(act, nx, ny)
                        } else {
                            ensureAccessibilityServiceOrNotify()?.handleTouch("down", nx, ny)
                            ensureAccessibilityServiceOrNotify()?.handleTouch("up", nx, ny)
                        }
                    }
                    "mouse_scroll" -> ensureAccessibilityServiceOrNotify()?.handleScroll(
                        json.optDouble("dx", 0.0).toFloat(),
                        json.optDouble("dy", 0.0).toFloat(),
                        json.optDouble("x", 0.5).toFloat(),
                        json.optDouble("y", 0.5).toFloat()
                    )
                    "key" -> ensureAccessibilityServiceOrNotify()?.handleSpecialKey(
                json.optString("key"),
                json.optString("text", "").takeIf { it.isNotEmpty() }
            )
                    "text" -> ensureAccessibilityServiceOrNotify()?.handleTextInput(json.optString("text"))
                    "android_action" -> ensureAccessibilityServiceOrNotify()?.handleSystemAction(json.optString("action"))
                }
            }
            "clipboard_sync" -> {
                applyIncomingClipboardPayload(json, _state.value.hostIp)
            }
            "remote_ime_state" -> {
                val isPwd = json.optBoolean("isPassword", false)
                _remoteImeSignal.value = RemoteImeSignal(
                    active = json.optBoolean("active", false),
                    retrigger = json.optBoolean("retrigger", false),
                    textOnly = json.optBoolean("textOnly", false),
                    hasText = json.optBoolean("hasText", false),
                    isPassword = isPwd,
                    text = if (isPwd) "" else json.optString("text", ""),
                    selStart = json.optInt("selStart", -1),
                    selEnd = json.optInt("selEnd", -1),
                    rectLeft = json.optDouble("rectLeft", -1.0).toFloat(),
                    rectTop = json.optDouble("rectTop", -1.0).toFloat(),
                    rectRight = json.optDouble("rectRight", -1.0).toFloat(),
                    rectBottom = json.optDouble("rectBottom", -1.0).toFloat(),
                    seq = json.optInt("seq", _remoteImeSignal.value.seq + 1),
                    tsMs = System.currentTimeMillis()
                )
            }
            "cursor_state" -> {
                _remoteCursorIsIBeam.value = json.optBoolean("isIBeam", false)
            }
            "touch_multi" -> ensureAccessibilityServiceOrNotify()?.handleMultiTouch(
                json.optString("action", "up"),
                json.optDouble("x0", 0.4).toFloat(),
                json.optDouble("y0", 0.5).toFloat(),
                json.optDouble("x1", 0.6).toFloat(),
                json.optDouble("y1", 0.5).toFloat()
            )
            "mouse_scroll" -> ensureAccessibilityServiceOrNotify()?.handleScroll(json.optDouble("dx", 0.0).toFloat(), json.optDouble("dy", 0.0).toFloat(), json.optDouble("x", 0.5).toFloat(), json.optDouble("y", 0.5).toFloat())
            "android_action" -> ensureAccessibilityServiceOrNotify()?.handleSystemAction(json.optString("action"))
            "kvm_adb_fallback_active" -> {
                if (json.optBoolean("active", true)) {
                    kvmAdbFallbackActiveMs = System.currentTimeMillis()
                } else {
                    kvmAdbFallbackActiveMs = 0L
                }
            }
            "open_accessibility_settings" -> {
                onOpenAccessibilityRequested?.invoke()
            }
            "accessibility_status" -> {
                val enabled = json.optBoolean("enabled", true)
                val settingsEnabled = json.optBoolean("settingsEnabled", false)
                val rebinding = json.optBoolean("rebinding", false)
                val devName = json.optString("deviceName", _state.value.hostName.ifBlank { "Android" })
                if (!enabled && !rebinding) {
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastRemoteA11yToastMs > 20_000L) {
                        lastRemoteA11yToastMs = nowMs
                        val hint = if (settingsEnabled) {
                            "Trợ năng trên $devName đang tự phục hồi (nếu vẫn chưa bấm được, hãy khởi động lại $devName)"
                        } else {
                            "Hãy bật Trợ năng DUO trên $devName để điều khiển cảm ứng"
                        }
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            runCatching {
                                android.widget.Toast.makeText(context.applicationContext, hint, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            "text" -> ensureAccessibilityServiceOrNotify()?.handleTextInput(json.optString("text"))
            "text_delta" -> ensureAccessibilityServiceOrNotify()?.handleTextDelta(
                json.optInt("deleteBefore", 0),
                json.optString("text", "")
            )
            "key" -> ensureAccessibilityServiceOrNotify()?.handleSpecialKey(
                json.optString("key"),
                json.optString("text", "").takeIf { it.isNotEmpty() }
            )
            "file_offer" -> downloadIncomingFile(json.optString("id"), json.optString("name", "file"), json.optLong("size", 0L), json.optString("downloadPath"))
            "audio_bridge_start" -> {
                val dir = json.optString("direction")
                if (dir == "win_to_android") {
                    // Strict mutual exclusion: pause Library SampleSync whenever Live All-Apps bridge starts!
                    sampleSyncEngine.pauseSession(-1)
                    runCatching { mediaPlayer?.pause() }
                    dsdPlayer.stop()
                    audioEngine.ensurePlaybackStarted()
                    _state.value = _state.value.copy(liveAudioDirection = "win_to_android", musicPlaying = false)
                } else if (dir == "android_to_win") {
                    toggleLiveAudioBridge("android_to_win")
                }
            }
            "audio_bridge_stop" -> {
                DuoCaptureService.instance?.stopAudioCapture()
                audioEngine.stopPlayback()
                _state.value = _state.value.copy(liveAudioDirection = "off", musicAudioLevel = 0f)
            }
            "music_library_sync" -> {
                if (json.optString("source") == "windows") {
                    val arr = json.optJSONArray("tracks") ?: JSONArray()
                    val parsed = mutableListOf<TrackInfo>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        parsed.add(
                            TrackInfo(
                                id = obj.optString("id"),
                                title = obj.optString("title", "Track"),
                                artist = obj.optString("artist", "Windows"),
                                album = obj.optString("album", ""),
                                ext = obj.optString("ext", ".flac"),
                                size = obj.optLong("size", 0L),
                                durationMs = obj.optLong("durationMs", 0L),
                                source = "windows",
                                streamPath = obj.optString("streamPath"),
                                sampleRateHz = obj.optInt("sampleRateHz", 44100),
                                bitDepth = obj.optInt("bitDepth", 16),
                                isLossless = obj.optBoolean("isLossless", false),
                                isDsd = obj.optBoolean("isDsd", false),
                                formatBadge = obj.optString("formatBadge", obj.optString("ext").removePrefix(".").uppercase())
                            )
                        )
                    }
                    _windowsTracks.value = parsed
                    com.duo.remote.media.DuoMediaBrowserService.notifyLibraryChanged()
                }
            }
            // Predictive Pre-Cache command from Hub (loads files BEFORE playback starts!)
            "music_precache" -> {
                val arr = json.optJSONArray("tracks") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val tid = obj.optString("id")
                    val sp = obj.optString("streamPath")
                    val owner = extractAndroidOwnerPeerId(sp)
                    val ckey = if (owner.isNotBlank()) "and_${owner}_${tid}" else tid
                    precacheTrackAsync(
                        trackId = tid,
                        streamPath = sp,
                        ext = obj.optString("ext", ".flac"),
                        cacheKey = ckey
                    )
                }
            }
            // Pre-Cache & Pre-Prepare Ready Barrier (starts ALL ready devices on beat 1 simultaneously!)
            "music_prepare" -> {
                val track = TrackInfo(
                    id = json.optString("trackId"),
                    title = json.optString("title", "Hi-Res Stream"),
                    artist = json.optString("artist", "DUO Studio"),
                    album = "",
                    ext = json.optString("ext", ".flac"),
                    size = 0L,
                    durationMs = 0L,
                    source = json.optString("source", "windows"),
                    streamPath = json.optString("streamPath"),
                    sampleRateHz = json.optInt("sampleRateHz", 48000),
                    bitDepth = json.optInt("bitDepth", 24),
                    isLossless = true,
                    isDsd = json.optBoolean("isDsd", false),
                    formatBadge = json.optString("formatBadge", "Lossless")
                )
                setMusicVolume(json.optDouble("volume", _state.value.musicVolume.toDouble()).toFloat())
                prepareTrackForBarrier(track, json.optInt("positionMs", 0))
            }
            "music_sync_pcm_start" -> {
                scheduledSyncPlayJob?.cancel()
                // Strict mutual exclusion: stop any live All-Apps AudioTrack before starting Library SampleSync!
                DuoCaptureService.instance?.stopAudioCapture()
                audioEngine.stopPlayback()
                runCatching { mediaPlayer?.pause() }
                dsdPlayer.stop()
                lagSkippedLocal = false
                val trackGen = json.optInt("trackGen", 1)
                val sr = json.optInt("sampleRate", 48000)
                val startFrame = json.optLong("startFrame", 0L)
                val totalFrames = json.optLong("totalFrames", 0L)
                val originHostUs = json.optLong("syncOriginHostUs", 0L)
                val forceHardLock = json.optBoolean("forceHardLock", false)
                val durMs = json.optInt("durationMs", 0)
                val vol = json.optDouble("volume", _state.value.musicVolume.toDouble()).toFloat()
                val track = TrackInfo(
                    id = json.optString("trackId"),
                    title = json.optString("title", "Hi-Res Stream"),
                    artist = json.optString("artist", "DUO Studio"),
                    album = "",
                    ext = json.optString("ext", ".flac"),
                    size = 0L,
                    durationMs = durMs.toLong(),
                    source = json.optString("source", "windows"),
                    streamPath = "",
                    sampleRateHz = sr,
                    bitDepth = 16,
                    isLossless = true,
                    isDsd = false,
                    formatBadge = json.optString("formatBadge", "${sr / 1000} kHz PTP Sync")
                )
                updateSyncWifiLock(true)
                val curHostIp = _state.value.hostIp
                if (curHostIp.isNotBlank() && curHostIp != "127.0.0.1" && !curHostIp.contains("://")) {
                    ptpClock.triggerBurstRecalibration(curHostIp, DuoProtocol.PTP_PORT)
                }
                setMusicVolume(vol)
                _state.value = _state.value.copy(
                    currentTrack = track,
                    liveAudioDirection = "off",
                    musicPlaying = true,
                    musicDurationMs = durMs,
                    musicPositionMs = ((startFrame * 1000L) / sr.coerceAtLeast(1)).toInt(),
                    musicSyncLagSkipped = false,
                    musicSyncLagReason = "",
                    ptpRttUs = ptpClock.stats.rttUs
                )
                sampleSyncEngine.configureSession(
                    trackGen = trackGen,
                    sr = sr,
                    startFramePos = startFrame,
                    totalTrackFrames = totalFrames,
                    originHostUs = originHostUs,
                    vol = vol,
                    forceHardLock = forceHardLock
                )
                syncBackgroundRuntime(_state.value, _transfers.value)
            }
            "music_sync_pcm_pause" -> {
                val trackGen = json.optInt("trackGen", -1)
                sampleSyncEngine.pauseSession(trackGen)
                _state.value = _state.value.copy(musicPlaying = false)
                updateSyncWifiLock(false)
            }
            "spatial_audio_params" -> {
                val version = json.optInt("version", 1)
                if (version >= 1) {
                    val deviceId = json.optString("deviceId", Build.MODEL ?: "android")
                    val speakerRole = json.optString("speakerRole", "").trim()
                    val finalGainDb = json.optDouble("finalGainDb", 0.0)
                    val linearGain = json.optDouble("linearGain", 1.0).toFloat()
                    val totalDelayMs = json.optDouble("totalDelayMs", 0.0)
                    val rampMs = json.optInt("gainRampMs", 35)
                    val bypassLimiter = json.optBoolean("bypassLimiter", false)
                    sampleSyncEngine.setSpatialParams(
                        linearGain = linearGain,
                        totalDelayMs = totalDelayMs,
                        gainRampMs = rampMs,
                        bypassLimiterFlag = bypassLimiter
                    )
                    if (speakerRole.isNotBlank()) {
                        _state.value = _state.value.copy(speakerPositionRole = speakerRole)
                    }
                    DuoLogger.info(
                        "audio",
                        "Spatial audio applied",
                        "deviceId=$deviceId role=$speakerRole finalGainDb=${String.format("%.2f", finalGainDb)} totalDelayMs=${String.format("%.2f", totalDelayMs)}"
                    )
                }
            }
            "ptp_burst_sync" -> {
                val curHostIp = _state.value.hostIp
                if (curHostIp.isNotBlank() && curHostIp != "127.0.0.1" && !curHostIp.contains("://")) {
                    ptpClock.triggerBurstRecalibration(curHostIp, DuoProtocol.PTP_PORT)
                } else if (_state.value.connected) {
                    // USB/Type-C or WS-only transport: burst 10 sub-ms microsecond clock_sync_req packets over WebSocket!
                    scope.launch {
                        repeat(10) {
                            sendControl(
                                JSONObject()
                                    .put("type", "clock_sync_req")
                                    .put("t0", System.currentTimeMillis())
                                    .put("t1Us", ptpClock.localMonoUs())
                            )
                            delay(25)
                        }
                    }
                }
            }
            "acoustic_ranging_pingpong_req" -> {
                val reqCopy = JSONObject(json.toString())
                Thread({
                    com.duo.remote.media.AcousticRangingResponder.handlePingPongRequest(
                        context = context,
                        req = reqCopy,
                        deviceId = stablePeerId,
                        sendControl = { reply -> sendControl(reply) }
                    )
                }, "DUO-AcousticRangingResponder").apply {
                    isDaemon = true
                    start()
                }
            }
            "acoustic_ranging_tdma_req" -> {
                val reqCopy = JSONObject(json.toString())
                Thread({
                    com.duo.remote.media.AcousticRangingResponder.handleTdmaRequest(
                        context = context,
                        req = reqCopy,
                        deviceId = stablePeerId,
                        sendControl = { reply -> sendControl(reply) }
                    )
                }, "DUO-TdmaRangingResponder").apply {
                    isDaemon = true
                    start()
                }
            }
            "acoustic_ranging_tdma_go" -> {
                val sid = json.optString("sessionId", "")
                val arr = json.optJSONArray("activeSlots")
                val slots = mutableListOf<Int>()
                if (arr != null) {
                    for (i in 0 until arr.length()) slots.add(arr.optInt(i))
                }
                com.duo.remote.media.AcousticRangingResponder.onTdmaGoReceived(sid, slots)
            }
            "acoustic_ranging_ready", "acoustic_ranging_pingpong_res",
            "acoustic_ranging_tdma_ready", "acoustic_ranging_tdma_res" -> {
                handleIncomingAcousticRangingMessage(json)
            }
            "spatial_calibration_sweep" -> {
                val version = json.optInt("version", 1)
                if (version >= 1) {
                    val scheduledUs = json.optLong("scheduledStartHostUs", 0L)
                    val durationMs = json.optInt("durationMs", 1200)
                    val fStartHz = json.optDouble("fStartHz", 200.0)
                    val fEndHz = json.optDouble("fEndHz", 8000.0)
                    val levelDb = json.optDouble("levelDb", -20.0)
                    val bypassLimiter = json.optBoolean("bypassLimiter", true)
                    val sr = 48000
                    val sweep = com.duo.remote.media.MicCalibrationDsp.generateLogSineSweep(
                        sampleRate = sr,
                        durationSec = durationMs / 1000.0,
                        fStartHz = fStartHz,
                        fEndHz = fEndHz,
                        rmsDbfs = levelDb,
                        extraGainDb = 0.0
                    )
                    sampleSyncEngine.playScheduledSweep(
                        samples = sweep,
                        sr = sr,
                        scheduledStartHostUs = scheduledUs,
                        bypassLimiterFlag = bypassLimiter
                    )
                    DuoLogger.info(
                        "audio",
                        "Scheduled calibration sweep",
                        "testId=${json.optString("testId")} startUs=$scheduledUs levelDb=${String.format("%.1f", levelDb)}"
                    )
                }
            }
            "music_sync_go" -> {
                val tid = json.optString("trackId")
                val posMs = json.optInt("positionMs", 0)
                val startAt = json.optLong("startAtServerMs", 0L)
                if (preparedTrackId == tid && mediaPlayer != null) {
                    releasePreparedTrackAt(tid, posMs, startAt)
                } else {
                    val cur = _state.value.currentTrack
                    if (cur != null && cur.id == tid) {
                        playTrackOnAndroid(cur, posMs, startAt)
                    }
                }
            }
            "audio_sync_host_reclaim" -> {
                if (_state.value.actingAsAudioSyncHost) {
                    val curPos = currentPlaybackPosMs()
                    val track = _state.value.currentTrack
                    stopStandbyAudioSyncHost("reclaimed by original host")
                    if (track != null) {
                        sendControl(
                            JSONObject()
                                .put("type", "audio_sync_handoff")
                                .put("trackId", track.id)
                                .put("source", track.source)
                                .put("streamPath", track.streamPath)
                                .put("positionMs", curPos)
                                .put("playing", _state.value.musicPlaying)
                                .put("volume", _state.value.musicVolume.toDouble())
                        )
                    }
                }
            }
            // Precision Multi-Room Synchronized Playback start (legacy + fallback)!
            "music_sync_play" -> {
                lagSkippedLocal = false
                consecutiveResyncs = 0
                consecutiveDriftHits = 0
                _state.value = _state.value.copy(musicSyncLagSkipped = false, musicSyncLagReason = "")
                val track = TrackInfo(
                    id = json.optString("trackId"),
                    title = json.optString("title", "Hi-Res Stream"),
                    artist = json.optString("artist", "DUO Studio"),
                    album = "",
                    ext = json.optString("ext", ".flac"),
                    size = 0L,
                    durationMs = 0L,
                    source = json.optString("source", "windows"),
                    streamPath = json.optString("streamPath"),
                    sampleRateHz = json.optInt("sampleRateHz", 48000),
                    bitDepth = json.optInt("bitDepth", 24),
                    isLossless = true,
                    isDsd = json.optBoolean("isDsd", false),
                    formatBadge = json.optString("formatBadge", "Lossless")
                )
                setMusicVolume(json.optDouble("volume", _state.value.musicVolume.toDouble()).toFloat())
                playTrackOnAndroid(
                    track = track,
                    startPositionMs = json.optInt("positionMs", 0),
                    scheduledStartServerMs = json.optLong("startAtServerMs", 0L)
                )
                startAudioSyncFailoverWatchdog()
            }
            "source_volume_state" -> {
                if (System.currentTimeMillis() - lastAllVolumeWriteMs < 1100L) return
                val lvl = json.optInt("level", _state.value.sourceVolumeLevel).coerceIn(0, 100)
                val muted = json.optBoolean("muted", false)
                _state.value = _state.value.copy(sourceVolumeLevel = lvl, sourceVolumeMuted = muted)
            }
            "source_volume" -> {
                val act = json.optString("action", "set")
                val lvl = json.optInt("level", 80)
                val muted = json.optBoolean("muted", false)
                val (applied, isMuted) = handleLocalHardwareVolumeCommand(act, lvl, muted)
                sendControl(
                    JSONObject()
                        .put("type", "source_volume_state")
                        .put("source", "android")
                        .put("level", applied)
                        .put("muted", isMuted)
                )
            }
            // Zero-Pitch-Shift PLL Drift Lock + Automatic Lag-Skip + Failover Topology Tracking
            "music_sync_beacon" -> {
                lastAudioSyncBeaconRxMs = System.currentTimeMillis()
                // Update failover/failback topology from Host beacon
                json.optString("originHostPeerId").takeIf { it.isNotBlank() }?.let { originAudioHostPeerId = it }
                json.optString("originHostIp").takeIf { it.isNotBlank() }?.let { originAudioHostIp = it }
                val oPort = json.optInt("originHostPort", 0)
                if (oPort > 0) originAudioHostPort = oPort
                json.optString("syncHostPeerId").takeIf { it.isNotBlank() }?.let { currentAudioSyncHostPeerId = it }
                json.optJSONArray("members")?.let { arr ->
                    val list = mutableListOf<Triple<String, String, Int>>()
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        val pid = m.optString("peerId")
                        if (pid.isNotBlank()) list.add(Triple(pid, m.optString("ip"), m.optInt("slot", 99)))
                    }
                    audioSyncMembers = list
                }
                if (_state.value.actingAsAudioSyncHost && currentAudioSyncHostPeerId.isNotBlank() && currentAudioSyncHostPeerId != stablePeerId) {
                    stopStandbyAudioSyncHost("another host took over")
                }

                val tid = json.optString("trackId")
                val playing = json.optBoolean("playing", false)
                val beaconPosMs = json.optInt("positionMs", 0)
                val beaconServerNow = json.optLong("serverNow", 0L)
                if (lagSkippedLocal) return
                val now = System.currentTimeMillis()
                if (now < seekSettleUntilMs) return // Wait for MediaPlayer SEEK_CLOSEST pipeline to settle

                if (_state.value.currentTrack?.id == tid && playing && beaconServerNow > 0L) {
                    val mpPlaying = usingDsdPlayer || runCatching { mediaPlayer?.isPlaying == true }.getOrDefault(false)
                    if (!mpPlaying && _state.value.musicPlaying && !usingDsdPlayer) {
                        // Recovery from MediaTek TV SEEK_CLOSEST decoder pause instead of miscounting as lag!
                        seekStallDetectedForTrack = true
                        seekSettleUntilMs = now + 2200L
                        scope.launch(Dispatchers.Main) {
                            runCatching { mediaPlayer?.start() }
                        }
                        return
                    }
                    val estimatedServerNow = now + _state.value.clockOffsetMs
                    val expectedPosMs = beaconPosMs + (estimatedServerNow - beaconServerNow)
                    val actualPosMs = if (usingDsdPlayer) dsdPlayer.positionMs().toLong()
                    else runCatching { mediaPlayer?.currentPosition?.toLong() }.getOrNull() ?: expectedPosMs
                    val rawDrift = expectedPosMs - actualPosMs
                    filteredDriftMs = if (filteredDriftMs == 0.0) rawDrift.toDouble()
                    else (filteredDriftMs * 0.65) + (rawDrift * 0.35)
                    val drift = filteredDriftMs.toLong()
                    _state.value = _state.value.copy(musicSyncDriftMs = drift)

                    if (abs(rawDrift) > 380L && expectedPosMs > 0L) {
                        consecutiveDriftHits++
                        // Auto lag-skip ONLY when a device is genuinely, extremely laggy (>15s off repeatedly or 24+ failed resyncs!)
                        val extremeLag = abs(rawDrift) > 15000L
                        if ((consecutiveDriftHits >= 5 || (extremeLag && consecutiveDriftHits >= 4)) && now - lastSyncSeekMs > 8500L) {
                            consecutiveDriftHits = 0
                            consecutiveResyncs++
                            lastSyncSeekMs = now
                            filteredDriftMs = 0.0

                            val maxResyncBeforeSkip = if (extremeLag) 8 else 24
                            if (consecutiveResyncs >= maxResyncBeforeSkip) {
                                lagSkippedLocal = true
                                val reason = "drift_${rawDrift}ms"
                                runCatching { mediaPlayer?.pause() }
                                dsdPlayer.pause()
                                _state.value = _state.value.copy(
                                    musicPlaying = false,
                                    musicSyncLagSkipped = true,
                                    musicSyncLagReason = reason
                                )
                                DuoLogger.warn(
                                    "audio",
                                    "Device extremely laggy (${rawDrift}ms x$consecutiveResyncs) -> auto skipped from sync group",
                                    "actual=${actualPosMs}ms expected=${expectedPosMs}ms lead=${deviceSeekLeadMs}ms playing=$mpPlaying"
                                )
                                sendControl(
                                    JSONObject()
                                        .put("type", "music_sync_lag_skip")
                                        .put("trackId", tid)
                                        .put("driftMs", rawDrift)
                                        .put("reason", reason)
                                )
                                return
                            }

                            // Bidirectional damped seek-lead adjustment (fixes overshoot on HTC 5G Hub & M2105K81AC!)
                            if (abs(rawDrift) in 180L..1800L) {
                                deviceSeekLeadMs = (deviceSeekLeadMs + (rawDrift * 0.55).toLong()).coerceIn(-400L, 650L)
                            }
                            val seekTarget = (expectedPosMs + deviceSeekLeadMs).coerceAtLeast(0L).toInt()
                            DuoLogger.warn(
                                "audio",
                                "Music sync drift (${rawDrift}ms) -> SEEK_CLOSEST resync (#$consecutiveResyncs)",
                                "actual=${actualPosMs}ms expected=${expectedPosMs}ms seekTo=${seekTarget}ms lead=${deviceSeekLeadMs}ms playing=$mpPlaying"
                            )
                            seekMusic(seekTarget)
                        }
                    } else {
                        consecutiveDriftHits = 0
                        if (abs(drift) < 120L) consecutiveResyncs = 0
                        // Pitch-LOCKED micro-nudge capped at ±0.4% (0.996x..1.004x) -> ZERO audible pitch shift ("lệch tông")!
                        if (!usingDsdPlayer && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            val mp = mediaPlayer
                            if (mp != null) {
                                runCatching {
                                    val targetSpeed = if (abs(drift) <= 30L) {
                                        1.0f
                                    } else {
                                        (1.0f + (drift.toFloat() / 18000f)).coerceIn(0.996f, 1.004f)
                                    }
                                    val curParams = mp.playbackParams
                                    val curSpeed = curParams?.speed ?: 1.0f
                                    if (abs(curSpeed - targetSpeed) > 0.001f) {
                                        val nextParams = PlaybackParams()
                                            .setSpeed(targetSpeed)
                                            .setPitch(1.0f)
                                            .setAudioFallbackMode(PlaybackParams.AUDIO_FALLBACK_MODE_FAIL)
                                        mp.playbackParams = nextParams
                                    }
                                }
                            }
                        }
                    }
                }
            }
            "music_control" -> {
                when (json.optString("action")) {
                    "pause" -> {
                        sampleSyncEngine.pauseSession(-1)
                        if (usingDsdPlayer) dsdPlayer.pause() else runCatching { mediaPlayer?.pause() }
                        _state.value = _state.value.copy(musicPlaying = false)
                        updateSyncWifiLock(false)
                    }
                    "seek" -> {
                        filteredDriftMs = 0.0
                        seekMusic(json.optInt("positionMs", 0))
                    }
                    "volume" -> setMusicVolume(json.optDouble("volume", 0.85).toFloat())
                }
            }
        }
    }

    private fun syncAndroidMusicToHost() {
        val arr = JSONArray()
        for (t in _androidTracks.value) {
            arr.put(JSONObject().apply {
                put("id", t.id); put("title", t.title); put("artist", t.artist); put("album", t.album)
                put("ext", t.ext); put("size", t.size); put("durationMs", t.durationMs)
                put("source", "android"); put("streamPath", t.streamPath)
                put("formatBadge", t.formatBadge.ifBlank { t.ext.removePrefix(".").uppercase() })
            })
        }
        sendControl(JSONObject().put("type", "music_library_sync").put("source", "android").put("tracks", arr))
    }

    private fun startPingAndClockSyncLoop(allowNetMesh: Boolean) {
        pingJob?.cancel()
        pingJob = scope.launch {
            // Fast 5-packet Min-RTT initial burst -> locks LAN clock offset to ±1-2ms in 300ms!
            repeat(5) {
                sendControl(
                    JSONObject()
                        .put("type", "clock_sync_req")
                        .put("t0", System.currentTimeMillis())
                        .put("t1Us", ptpClock.localMonoUs())
                )
                delay(65)
            }
            var tick = 0
            while (isActive && _state.value.connected) {
                sendControl(
                    JSONObject()
                        .put("type", "clock_sync_req")
                        .put("t0", System.currentTimeMillis())
                        .put("t1Us", ptpClock.localMonoUs())
                )
                if (tick % 3 == 0) {
                    val tel = netMesh.inspectHardwareLinks()
                    _state.value = _state.value.copy(
                        netTelemetry = tel,
                        netMeshActive = allowNetMesh && tel.sharingActive,
                        musicCachedMb = streamCache.totalCachedBytes() / (1024f * 1024f)
                    )
                    sendControl(
                        JSONObject().apply {
                            put("type", "net_telemetry")
                            put("interfaces", JSONArray(tel.interfaces))
                            put("estimatedMbps", tel.estimatedMbps)
                            put("proxyPort", tel.proxyPort)
                            put("sharingEnabled", allowNetMesh && tel.sharingActive)
                        }
                    )
                }
                tick++
                val isUsb = _state.value.hostIp == "127.0.0.1" || _state.value.transport.contains("USB", ignoreCase = true)
                delay(if (isUsb) 650L else 1500L)
            }
        }
    }

    private fun startMusicTicker() {
        musicTickJob?.cancel()
        musicTickJob = scope.launch(Dispatchers.Main) {
            while (isActive) {
                if (_state.value.musicPlaying) {
                    if (usingDsdPlayer) {
                        _state.value = _state.value.copy(
                            musicPositionMs = dsdPlayer.positionMs(),
                            musicDurationMs = dsdPlayer.durationMs().coerceAtLeast(1)
                        )
                    } else {
                        val mp = mediaPlayer
                        if (mp != null) {
                            runCatching {
                                _state.value = _state.value.copy(
                                    musicPositionMs = mp.currentPosition,
                                    musicDurationMs = mp.duration.coerceAtLeast(1)
                                )
                            }
                        }
                    }
                }
                delay(350)
            }
        }
    }

    private fun upsertTransfer(record: TransferRecord) {
        val list = _transfers.value.toMutableList()
        val idx = list.indexOfFirst { it.id == record.id }
        val merged = if (idx >= 0 && record.localUri.isBlank() && list[idx].localUri.isNotBlank()) {
            record.copy(localUri = list[idx].localUri)
        } else {
            record
        }
        if (idx >= 0) list[idx] = merged else list.add(0, merged)
        _transfers.value = list
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = "file_${System.currentTimeMillis()}"
        var size = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0) size = c.getLong(sizeIdx)
            }
        }
        return name to size
    }

    fun clearInstallerSendBanner() {
        _installerSendState.value = InstallerSendState()
    }

    fun resetInstallerSendProgress() {
        val cur = _installerSendState.value
        _installerSendState.value = cur.copy(active = false, completed = false, percent = 0)
    }

    fun scanBluetoothTargets() {
        scope.launch(Dispatchers.IO) {
            val found = BluetoothShareHelper.scanTargets(context, 3200L)
            _bluetoothTargets.value = found
        }
    }

    fun getInstallerDownloadUrl(osHint: String = "auto"): String {
        val ip = DuoInstallerPush.getLocalIpv4().ifBlank { "127.0.0.1" }
        val suffix = if (osHint == "android" || osHint == "windows") "?os=$osHint" else ""
        return "http://$ip:${DuoProtocol.ANDROID_HUB_PORT}/dl$suffix"
    }

    fun sendInstallerSmart(
        targetOs: String,
        method: String,
        targetIp: String = "",
        targetPort: Int = 0,
        targetName: String = "",
        btAddress: String = ""
    ) {
        scope.launch(Dispatchers.IO) {
            val resolvedOs = if (targetOs == "windows") "windows" else "android"
            val myIp = DuoInstallerPush.getLocalIpv4().ifBlank { "127.0.0.1" }
            val myName = Build.MODEL ?: "Android"
            val labelTarget = targetName.ifBlank { targetIp.ifBlank { "Thiết bị nhận" } }
            val fName = if (resolvedOs == "windows") "DUO-Setup-${AppUpdater.CURRENT_VERSION}.exe" else "DUO-v${AppUpdater.CURRENT_VERSION}.apk"

            if (method == "duo_lan" && targetIp.isNotBlank()) {
                val port = if (targetPort > 0) targetPort else if (resolvedOs == "windows") DuoProtocol.HUB_PORT else DuoProtocol.ANDROID_HUB_PORT
                val cachedWin = _state.value.hostIp.takeIf { it.isNotBlank() && _state.value.remoteOs == "windows" }
                val offer = DuoInstallerPush.buildOutgoingOffer(context, resolvedOs, cachedWin)
                _installerSendState.value = InstallerSendState(
                    active = true,
                    percent = 5,
                    fileName = offer.fileName,
                    method = "DUO LAN",
                    message = "Đang gửi ${offer.fileName} tới $labelTarget qua DUO LAN..."
                )
                val ok = DuoInstallerPush.sendOfferHttp(targetIp, port, offer)
                if (!ok) {
                    _installerSendState.value = InstallerSendState(
                        active = false,
                        percent = 0,
                        fileName = offer.fileName,
                        method = "DUO LAN",
                        message = "Không kết nối được DUO LAN tới $labelTarget — thử Quick Share hoặc Bluetooth mồi."
                    )
                }
                return@launch
            }

            if (method == "quickshare" || (method == "auto" && resolvedOs == "android" && btAddress.isBlank())) {
                val apk = DuoInstallerPush.getOwnApkFile(context)
                if (apk != null) {
                    val shareFile = File(File(context.cacheDir, "duo_share").apply { mkdirs() }, fName)
                    runCatching { apk.copyTo(shareFile, overwrite = true) }
                    val actualFile = if (shareFile.exists()) shareFile else apk
                    _installerSendState.value = InstallerSendState(
                        active = true,
                        percent = 25,
                        fileName = fName,
                        method = "Quick Share (Chia sẻ nhanh)",
                        message = "Đang mở Quick Share để gửi $fName tới $labelTarget (Android → Android)"
                    )
                    val ch = BluetoothShareHelper.pushFileViaObexOrShareSheet(
                        context = context,
                        file = actualFile,
                        mimeType = "application/vnd.android.package-archive",
                        preferQuickShare = true
                    )
                    _installerSendState.value = InstallerSendState(
                        active = false,
                        completed = true,
                        percent = 100,
                        fileName = fName,
                        method = ch,
                        message = "Đã chuyển $fName sang Quick Share tới $labelTarget"
                    )
                    return@launch
                }
            }

            // Bluetooth bait (install.html < 1KB) + LAN HTTP User-Agent redirect
            val (baitFile, targetUrl) = BluetoothShareHelper.createInstallBaitHtml(
                context = context,
                hostIp = myIp,
                port = DuoProtocol.ANDROID_HUB_PORT,
                hostName = myName,
                targetOsHint = if (targetOs == "windows" || targetOs == "android") targetOs else "auto"
            )
            _installerSendState.value = InstallerSendState(
                active = true,
                percent = 10,
                fileName = fName,
                method = "Bluetooth mồi + LAN HTTP",
                message = "Đang đẩy install.html qua Bluetooth mồi ($labelTarget) → tải $fName qua $targetUrl"
            )
            val ch = BluetoothShareHelper.pushFileViaObexOrShareSheet(
                context = context,
                file = baitFile,
                mimeType = "text/html",
                targetMac = btAddress.ifBlank { null },
                preferQuickShare = false
            )
            val completedMsg = if (ch == "bluetooth_obex") {
                "Đã đẩy install.html qua Bluetooth OBEX tới $labelTarget — chờ thiết bị mở để tải $fName"
            } else {
                "Đã mở chia sẻ Bluetooth (install.html → $targetUrl) gửi $fName tới $labelTarget"
            }
            _installerSendState.value = InstallerSendState(
                active = false,
                completed = ch == "bluetooth_obex",
                percent = if (ch == "bluetooth_obex") 35 else 100,
                fileName = fName,
                method = ch,
                message = completedMsg
            )
        }
    }

    fun sendInstalledAppsToDuoTargets(
        apps: List<InstalledAppItem>,
        format: AppPackageFormat,
        targets: List<Pair<String, Int>>,
        onProgress: (String) -> Unit = {},
        onComplete: () -> Unit = {}
    ) {
        if (apps.isEmpty()) {
            onComplete()
            return
        }
        scope.launch(Dispatchers.IO) {
            val uris = mutableListOf<Uri>()
            apps.forEachIndexed { idx, app ->
                withContext(Dispatchers.Main) {
                    onProgress("Đang trích xuất (${idx + 1}/${apps.size}): ${app.appName}...")
                }
                runCatching {
                    val bundle = AppPackageManager.extractInstalledApp(context, app, format)
                    uris.add(bundle.uri)
                }.onFailure { err ->
                    DuoLogger.warn("files", "Extract app failed (${app.packageName}): ${err.message}")
                }
            }
            if (uris.isNotEmpty()) {
                sendFilesToDuoTargets(uris, targets)
            }
            withContext(Dispatchers.Main) {
                onComplete()
            }
        }
    }

    fun sendFilesToDuoTargets(uris: List<Uri>, targets: List<Pair<String, Int>>) {
        if (uris.isEmpty()) return
        val effectiveTargets = if (targets.isNotEmpty()) {
            targets
        } else if (_state.value.connected && _state.value.hostIp.isNotBlank()) {
            listOf(_state.value.hostIp to _state.value.hostPort)
        } else {
            return
        }
        for ((ip, port) in effectiveTargets) {
            val base = "http://$ip:$port"
            for (uri in uris) {
                scope.launch(Dispatchers.IO) {
                    val (fileName, fileSize) = queryUriMeta(uri)
                    val fp = ResumableFileHelper.computeUriFingerprint(context, uri, fileSize)
                    val transferId = ResumableFileHelper.deterministicTransferId(fileName, fileSize, fp, "$ip:$port")
                    val job = ResumableFileHelper.PendingUploadJob(
                        transferId = transferId,
                        uri = uri,
                        fileName = fileName,
                        fileSize = fileSize,
                        fingerprint = fp,
                        baseUrl = base,
                        useActiveHost = false
                    )
                    executeResumableUpload(job)
                }
            }
        }
    }

    fun sendUriViaBluetoothOrQuickShare(uri: Uri, targetMac: String = "", preferQuickShare: Boolean = false) {
        scope.launch(Dispatchers.IO) {
            val (name, _) = queryUriMeta(uri)
            val cacheDir = File(context.cacheDir, "duo_share").apply { mkdirs() }
            val tempFile = File(cacheDir, name)
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    FileOutputStream(tempFile).use { fos -> ins.copyTo(fos) }
                }
            }
            if (tempFile.exists()) {
                val mime = context.contentResolver.getType(uri) ?: "*/*"
                BluetoothShareHelper.pushFileViaObexOrShareSheet(
                    context = context,
                    file = tempFile,
                    mimeType = mime,
                    targetMac = targetMac.ifBlank { null },
                    preferQuickShare = preferQuickShare
                )
            }
        }
    }

    fun shareTransferWithApps(record: TransferRecord): String {
        val rawPath = record.localUri.trim()
        if (rawPath.isBlank()) return "Không tìm thấy tệp cục bộ để chia sẻ"
        return runCatching {
            val uri = Uri.parse(rawPath)
            val resolvedUri = if (uri.scheme == "content") {
                uri
            } else {
                val f = File(uri.path ?: rawPath)
                if (!f.exists()) return "Tệp không tồn tại trên thiết bị"
                androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            }
            val mime = context.contentResolver.getType(resolvedUri) ?: "*/*"
            BluetoothShareHelper.shareUriWithApps(context, resolvedUri, mime, preferQuickShare = false)
            "Đã mở menu chia sẻ cho ${record.name}"
        }.getOrElse { e ->
            "Không thể chia sẻ ${record.name}: ${e.message ?: "Lỗi"}"
        }
    }

    private var scheduledPowerJob: Job? = null

    private fun handleRemotePowerCommand(action: String, delaySec: Int) {
        scheduledPowerJob?.cancel()
        scheduledPowerJob = null
        if (action == "cancel_timer") {
            _installerStatusBanner.value = "Đã hủy hẹn giờ nguồn từ thiết bị Host."
            return
        }
        val label = if (action == "restart") "khởi động lại" else "tắt máy"
        if (delaySec > 0) {
            _installerStatusBanner.value = "Host đã hẹn giờ $label sau ${delaySec / 60} phút (${delaySec}s)."
            scheduledPowerJob = scope.launch(Dispatchers.IO) {
                delay(delaySec * 1000L)
                executeLocalAndroidPower(action)
            }
        } else {
            _installerStatusBanner.value = "Đang thực hiện lệnh $label từ Host..."
            scope.launch(Dispatchers.IO) { executeLocalAndroidPower(action) }
        }
    }

    private fun executeLocalAndroidPower(action: String) {
        val cmd = if (action == "restart") "reboot" else "reboot -p"
        runCatching {
            Runtime.getRuntime().exec(arrayOf("sh", "-c", "svc power ${if (action == "restart") "reboot" else "shutdown"} || $cmd"))
        }
    }

    fun getDeviceResolution(): Pair<Int, Int> {
        return runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (wm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    // Use maximumWindowMetrics (real full panel, immune to cutout/split-screen window resizing!)
                    val b = wm.maximumWindowMetrics.bounds
                    if (b.width() > 0 && b.height() > 0) return@runCatching b.width() to b.height()
                } else {
                    val dm = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay?.getRealMetrics(dm)
                    if (dm.widthPixels > 0 && dm.heightPixels > 0) return@runCatching dm.widthPixels to dm.heightPixels
                }
            }
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(320) to dm.heightPixels.coerceAtLeast(240)
        }.getOrElse {
            val dm = context.resources.displayMetrics
            dm.widthPixels.coerceAtLeast(320) to dm.heightPixels.coerceAtLeast(240)
        }
    }

    fun getDeviceRefreshRate(): Int {
        return runCatching {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val d = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                context.display
            } else {
                @Suppress("DEPRECATION")
                wm.defaultDisplay
            }
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && d?.mode != null) {
                d.mode.refreshRate
            } else {
                d?.refreshRate ?: 60f
            }
            kotlin.math.round(raw).toInt().coerceIn(30, 240)
        }.getOrDefault(60)
    }

    fun refreshExternalNetworkNow() {
        val ext = LocalHotspotManager.hasExternalNetwork(context)
        if (_hasExternalNetwork.value != ext) {
            _hasExternalNetwork.value = ext
            DuoLogger.info("network", "External network state changed: hasExternalNetwork=$ext")
        }
    }

    private fun startExternalNetworkMonitor() {
        networkMonitorJob?.cancel()
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        if (cm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            externalNetCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    refreshExternalNetworkNow()
                }
                override fun onLost(network: android.net.Network) {
                    refreshExternalNetworkNow()
                }
                override fun onCapabilitiesChanged(
                    network: android.net.Network,
                    networkCapabilities: android.net.NetworkCapabilities
                ) {
                    refreshExternalNetworkNow()
                }
            }
            if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) {
                externalNetCallback = cb
            }
        }
        networkMonitorJob = scope.launch {
            while (isActive) {
                refreshExternalNetworkNow()
                delay(2000L)
            }
        }
    }

    fun startHotspotSync(onResult: ((HotspotSyncState) -> Unit)? = null) {
        hotspotManager.startHotspotSync { st ->
            if (st.active) {
                runCatching { peerHubServer.start() }
                runCatching { androidMusicServer.start() }
                runCatching { discovery.start() }
                _state.value = _state.value.copy(isActingAsHost = true)
            }
            onResult?.invoke(st)
        }
    }

    fun stopHotspotSync() {
        hotspotManager.stopHotspotSync()
    }

    fun openSystemHotspotSettings(launcherContext: Context? = null) {
        hotspotManager.openSystemHotspotSettings(launcherContext)
    }

    fun openSystemLocationSettings(launcherContext: Context? = null) {
        hotspotManager.openLocationSettings(launcherContext)
    }

    /**
     * "All Sync": Forces immediate sub-millisecond PTP re-lock + phase snap across all connected
     * DUO devices so every speaker plays in unison with zero echo.
     */
    fun triggerAllSync(onSpatialReapply: (() -> Unit)? = null): String {
        val st = _state.value
        val curHostIp = st.hostIp
        // 1. Burst PTP recalibration on this device (UDP over LAN/Hotspot, or microsecond WS burst over USB)
        if (curHostIp.isNotBlank() && curHostIp != "127.0.0.1" && !curHostIp.contains("://")) {
            ptpClock.triggerBurstRecalibration(curHostIp, DuoProtocol.PTP_PORT)
        } else if (st.connected) {
            scope.launch {
                repeat(10) {
                    sendControl(
                        JSONObject()
                            .put("type", "clock_sync_req")
                            .put("t0", System.currentTimeMillis())
                            .put("t1Us", ptpClock.localMonoUs())
                    )
                    delay(25)
                }
            }
        }
        // 2. If connected as Client to Windows/Android Host -> ask Host to hard-lock all speakers from current frame
        if (st.connected) {
            sendControl(JSONObject().put("type", "music_all_sync_request"))
        }
        // 3. If acting as Android Host (or HotspotAudio Host) -> burst PTP across all connected peer clients
        if (peerHubServer.getConnectedClients().isNotEmpty()) {
            peerHubServer.broadcastControl(JSONObject().put("type", "ptp_burst_sync").put("broadcast", true))
        }
        onSpatialReapply?.invoke()
        DuoLogger.info("audio", "All Sync triggered from Android", "connected=${st.connected} peers=${peerHubServer.getConnectedClients().size}")
        return if (st.connected) {
            "Đã gửi lệnh All Sync tới Host & căn lại độ trễ toàn bộ loa (0 echo)"
        } else if (peerHubServer.getConnectedClients().isNotEmpty()) {
            "Đã gửi xung All Sync căn lại đồng bộ ${peerHubServer.getConnectedClients().size} thiết bị"
        } else {
            "Đã căn lại đồng hồ & pha phát âm thanh cục bộ"
        }
    }

    fun release() {
        networkMonitorJob?.cancel()
        externalNetCallback?.let { cb ->
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(cb) }
        }
        externalNetCallback = null
        disconnect()
        disconnectEmbeddedRdp()
        com.duo.remote.network.DuoIrohBridge.stopAll()
        accountSyncManager.stop()
        multiDisplayManager.releaseAll()
        usbLinkManager.stop()
        peerHubServer.stop()
        discovery.stop()
        androidMusicServer.stop()
        hotspotManager.stopHotspotSync()
        wifiDirect.release()
        netMesh.release()
        if (usbAudioArbRegistered) {
            runCatching { context.applicationContext.unregisterReceiver(usbAudioArbReceiver) }
            usbAudioArbRegistered = false
        }
        releaseSystemAudioIfIdle("duo_client_release")
        dsdPlayer.stop()
        decoder.release()
        audioEngine.release()
        sampleSyncEngine.stopAll()
        runCatching { mediaPlayer?.release() }
    }
}
