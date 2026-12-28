package com.duo.remote.network

import com.duo.remote.core.DuoLogger

/**
 * Native Iroh 1.7.0 P2P QUIC (UDP Hole Punching + UPnP/IGD + Global Relay + Wi-Fi<->4G Migration)
 * JNI Bridge for DUO Android (`libduo_iroh.so`, MIT/Apache-2.0).
 * Opens an authenticated local `127.0.0.1:<port>` TCP proxy over a multiplexed QUIC P2P tunnel
 * to a remote DUO Windows Host's `rdp` (:3389) or `hub` (:19840) service.
 */
object DuoIrohBridge {
    @Volatile
    private var loaded: Boolean = false
    @Volatile
    private var loadError: String? = null

    init {
        try {
            System.loadLibrary("duo_iroh")
            loaded = true
            DuoLogger.info("network", "Loaded native Iroh P2P QUIC engine (${nativeVersion()})")
        } catch (t: Throwable) {
            loaded = false
            loadError = t.message
            DuoLogger.warn("network", "Iroh P2P QUIC native lib unavailable: ${t.message}")
        }
    }

    fun isAvailable(): Boolean = loaded

    fun getLoadError(): String? = loadError

    fun startProxy(endpointAddrJson: String, token: String, target: String): Int {
        if (!loaded || endpointAddrJson.isBlank() || token.isBlank()) return -1
        val port = runCatching { nativeStartProxy(endpointAddrJson, token, target) }.getOrDefault(-1)
        if (port > 0) {
            DuoLogger.info("network", "Iroh P2P QUIC proxy ready on 127.0.0.1:$port (target=$target)")
        } else {
            DuoLogger.warn("network", "Iroh P2P QUIC dial failed (target=$target): ${getLastError()}")
        }
        return port
    }

    fun stopProxy(port: Int) {
        if (!loaded || port <= 0) return
        runCatching { nativeStopProxy(port) }
    }

    fun stopAll() {
        if (!loaded) return
        runCatching { nativeStopAll() }
    }

    fun getLastError(): String {
        if (!loaded) return loadError ?: "unavailable"
        return runCatching { nativeGetLastError() }.getOrDefault("")
    }

    fun getProxyStats(port: Int): String {
        if (!loaded || port <= 0) return ""
        return runCatching { nativeGetProxyStats(port) }.getOrDefault("")
    }

    fun startHost(hubPort: Int, token: String): String {
        if (!loaded || hubPort <= 0 || token.isBlank()) return ""
        val addr = runCatching { nativeStartHost(hubPort, token) }.getOrDefault("")
        if (addr.isNotBlank()) {
            DuoLogger.info("network", "Android Iroh P2P QUIC Host ready (hubPort=$hubPort)")
        } else {
            DuoLogger.warn("network", "Android Iroh P2P QUIC Host start failed: ${getLastError()}")
        }
        return addr
    }

    fun getHostAddr(): String {
        if (!loaded) return ""
        return runCatching { nativeGetHostAddr() }.getOrDefault("")
    }

    fun stopHost() {
        if (!loaded) return
        runCatching { nativeStopHost() }
    }

    fun version(): String = if (loaded) runCatching { nativeVersion() }.getOrDefault("iroh") else "unavailable"

    @JvmStatic
    private external fun nativeVersion(): String

    @JvmStatic
    private external fun nativeGetLastError(): String

    @JvmStatic
    private external fun nativeStartProxy(addrJson: String, token: String, target: String): Int

    @JvmStatic
    private external fun nativeGetProxyStats(port: Int): String

    @JvmStatic
    private external fun nativeStopProxy(port: Int)

    @JvmStatic
    private external fun nativeStopAll()

    @JvmStatic
    private external fun nativeStartHost(hubPort: Int, token: String): String

    @JvmStatic
    private external fun nativeGetHostAddr(): String

    @JvmStatic
    private external fun nativeStopHost()
}
