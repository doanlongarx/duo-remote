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
    private val sessionGen = AtomicLong(0L)

    @Volatile private var instancePtr: Long = 0L
    @Volatile private var pendingAuthLatch: CountDownLatch? = null
    @Volatile private var pendingAuthCancelled: Boolean = false
    @Volatile private var pendingAuthUser: String = ""
    @Volatile private var pendingAuthPass: String = ""
    @Volatile private var authAttemptCount: Int = 0
    @Volatile private var currentCredKey: String = ""
    @Volatile private var currentHost: String = ""
    @Volatile private var currentPort: Int = 3389
    @Volatile private var currentModeLabel: String = ""
    @Volatile private var currentDeviceName: String = ""
    @Volatile private var currentIrohPort: Int = -1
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
    @Volatile var cursorRemoteX: Int = -1
        private set
    @Volatile var cursorRemoteY: Int = -1
        private set

    @Volatile var onFrameUpdated: (() -> Unit)? = null
    @Volatile var onSessionEnded: (() -> Unit)? = null

    fun markFrameDrawn() {
        renderedFramesWindow.incrementAndGet()
    }

    private val _state = MutableStateFlow(EmbeddedRdpUiState())
    val state: StateFlow<EmbeddedRdpUiState> = _state.asStateFlow()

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

    fun getSavedPassword(credKey: String): String {
        if (credKey.isBlank()) return ""
        return prefs.getString("pw_$credKey", "") ?: ""
    }

    fun savePassword(credKey: String, username: String, password: String) {
        if (credKey.isBlank()) return
        prefs.edit()
            .putString("user_$credKey", username)
            .putString("pw_$credKey", password)
            .apply()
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

        val savedUser = prefs.getString("user_$credKey", null)?.takeIf { it.isNotBlank() }
        val resolvedUser = username.trim().ifBlank { savedUser ?: "ADMIN" }
        val resolvedPass = explicitPassword ?: getSavedPassword(credKey)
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
                    _state.value = _state.value.copy(
                        width = width,
                        height = height,
                        connecting = false,
                        connected = true,
                        reconnecting = false,
                        errorMessage = null
                    )
                    frameDirty.set(true)
                    onFrameUpdated?.invoke()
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
                    // First attempt: try configured/saved username & password (supports blank password seamlessly!)
                    if (authAttemptCount == 1 && pendingAuthUser.isNotBlank()) {
                        u.setLength(0); u.append(pendingAuthUser)
                        d.setLength(0)
                        p.setLength(0); p.append(pendingAuthPass)
                        return true
                    }
                    // Otherwise prompt cleanly INSIDE DUO's own UI (never opens external app!)
                    val latch = CountDownLatch(1)
                    pendingAuthCancelled = false
                    pendingAuthLatch = latch
                    _state.value = _state.value.copy(
                        needsAuthPrompt = true,
                        username = u.toString().ifBlank { pendingAuthUser },
                        authPromptHint = if (authAttemptCount > 1) {
                            "Windows yêu cầu mật khẩu tài khoản ${pendingAuthUser} (nhập mật khẩu Windows rồi bấm Đăng nhập)"
                        } else {
                            "Nhập tài khoản & mật khẩu Windows để kết nối"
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
                        onFrameUpdated?.invoke()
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
                    onFrameUpdated?.invoke()
                }

                override fun OnRemoteClipboardChanged(data: String?) {
                    if (data.isNullOrEmpty()) return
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
                        }
                        onFrameUpdated?.invoke()
                        return
                    }
                    runCatching {
                        val bmp = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
                        synchronized(pointerLock) {
                            pointerBitmap = bmp
                            pointerHotX = hotX.coerceIn(0, width - 1)
                            pointerHotY = hotY.coerceIn(0, height - 1)
                            pointerHidden = false
                        }
                        onFrameUpdated?.invoke()
                    }
                }
                override fun OnPointerSetNull() {
                    if (sessionGen.get() != gen) return
                    synchronized(pointerLock) {
                        pointerHidden = true
                    }
                    onFrameUpdated?.invoke()
                }
                override fun OnPointerSetDefault() {
                    if (sessionGen.get() != gen) return
                    synchronized(pointerLock) {
                        pointerBitmap = null
                        pointerHotX = 0
                        pointerHotY = 0
                        pointerHidden = false
                    }
                    onFrameUpdated?.invoke()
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

    fun submitAuthCredentials(username: String, password: String, remember: Boolean) {
        pendingAuthUser = username.trim().ifBlank { "ADMIN" }
        pendingAuthPass = password
        if (remember && currentCredKey.isNotBlank()) {
            savePassword(currentCredKey, pendingAuthUser, password)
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

    fun sendMouseWheelAtCurrentCursor(delta: Int) {
        val st = _state.value
        val w = st.width.coerceAtLeast(1)
        val h = st.height.coerceAtLeast(1)
        val x = if (cursorRemoteX in 0 until w) cursorRemoteX else w / 2
        val y = if (cursorRemoteY in 0 until h) cursorRemoteY else h / 2
        sendMouseWheel(x, y, delta)
    }

    fun promptPasswordChange() {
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
        onFrameUpdated?.invoke()
        pendingMoveX.set(x)
        pendingMoveY.set(y)
        val nowNs = System.nanoTime()
        val elapsedNs = nowNs - lastMoveSentNs
        if (elapsedNs >= 16_000_000L) {
            if (moveFlushScheduled.compareAndSet(false, true)) {
                inputExecutor.execute { flushPendingMouseMove() }
            }
        } else if (moveFlushScheduled.compareAndSet(false, true)) {
            val delayMs = ((16_000_000L - elapsedNs) / 1_000_000L).coerceIn(1L, 16L)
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

    fun sendMouseLeft(x: Int, y: Int, down: Boolean) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        cursorRemoteX = x
        cursorRemoteY = y
        onFrameUpdated?.invoke()
        val flags = LibFreeRDP.PTRFLAGS_LBUTTON or (if (down) LibFreeRDP.PTRFLAGS_DOWN else 0)
        pendingMoveX.set(-1)
        pendingMoveY.set(-1)
        inputExecutor.execute {
            val ok = runCatching { LibFreeRDP.sendCursorEvent(inst, x, y, flags) }.getOrDefault(false)
            if (ok && _state.value.reconnecting) markSessionAlive()
        }
    }

    fun sendMouseClick(x: Int, y: Int, rightButton: Boolean = false) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        cursorRemoteX = x
        cursorRemoteY = y
        onFrameUpdated?.invoke()
        val btn = if (rightButton) LibFreeRDP.PTRFLAGS_RBUTTON else LibFreeRDP.PTRFLAGS_LBUTTON
        inputExecutor.execute {
            val ok = runCatching {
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
        onFrameUpdated?.invoke()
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

    fun sendTextDelta(deleteBefore: Int, text: String) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        inputExecutor.execute {
            runCatching {
                repeat(deleteBefore.coerceIn(0, 64)) {
                    LibFreeRDP.sendKeyEvent(inst, 0x0E, true)  // Backspace scancode
                    LibFreeRDP.sendKeyEvent(inst, 0x0E, false)
                }
                for (ch in text) {
                    if (ch == '\n') {
                        LibFreeRDP.sendKeyEvent(inst, 0x1C, true)
                        LibFreeRDP.sendKeyEvent(inst, 0x1C, false)
                    } else {
                        val cp = ch.code
                        LibFreeRDP.sendUnicodeKeyEvent(inst, cp, true)
                        LibFreeRDP.sendUnicodeKeyEvent(inst, cp, false)
                    }
                }
            }
        }
    }

    fun sendSpecialKey(key: String) {
        val inst = instancePtr
        if (inst == 0L || (!_state.value.connected && !_state.value.reconnecting)) return
        inputExecutor.execute {
            runCatching {
                fun tap(sc: Int) {
                    LibFreeRDP.sendKeyEvent(inst, sc, true)
                    LibFreeRDP.sendKeyEvent(inst, sc, false)
                }
                fun ctrlTap(sc: Int) {
                    LibFreeRDP.sendKeyEvent(inst, 0x1D, true) // LCtrl
                    tap(sc)
                    LibFreeRDP.sendKeyEvent(inst, 0x1D, false)
                }
                when (key) {
                    "Enter" -> tap(0x1C)
                    "Backspace" -> tap(0x0E)
                    "Tab" -> tap(0x0F)
                    "Escape" -> tap(0x01)
                    "Space" -> tap(0x39)
                    "ArrowUp" -> tap(0x148)
                    "ArrowDown" -> tap(0x150)
                    "ArrowLeft" -> tap(0x14B)
                    "ArrowRight" -> tap(0x14D)
                    "Delete" -> tap(0x153)
                    "Home" -> tap(0x147)
                    "End" -> tap(0x14F)
                    "Win" -> tap(0x15B)
                    "Ctrl+C" -> ctrlTap(0x2E)
                    "Ctrl+V" -> ctrlTap(0x2F)
                    "Ctrl+X" -> ctrlTap(0x2D)
                    "Ctrl+A" -> ctrlTap(0x1E)
                    "Ctrl+Z" -> ctrlTap(0x2C)
                    "Alt+Tab" -> {
                        LibFreeRDP.sendKeyEvent(inst, 0x38, true)
                        tap(0x0F)
                        LibFreeRDP.sendKeyEvent(inst, 0x38, false)
                    }
                    "Alt+F4" -> {
                        LibFreeRDP.sendKeyEvent(inst, 0x38, true)
                        tap(0x3E)
                        LibFreeRDP.sendKeyEvent(inst, 0x38, false)
                    }
                }
            }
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
