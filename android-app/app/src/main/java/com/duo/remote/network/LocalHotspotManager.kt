package com.duo.remote.network

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.duo.remote.core.DuoLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.net.NetworkInterface

data class HotspotSyncState(
    val active: Boolean = false,
    val starting: Boolean = false,
    val ssid: String = "",
    val password: String = "",
    val hostIp: String = "192.168.43.1",
    val wifiQrPayload: String = "",
    val error: String? = null
)

/**
 * Offline HotspotSync & Network Connectivity Detector for Android Host.
 * - Detects when device has ZERO external network (no Internet, Wi-Fi, 4G/5G, or Ethernet).
 * - Launches a local Wi-Fi Hotspot (LocalOnlyHotspot API 26+) so other Android/Windows devices
 *   can connect directly to this Host for full DUO features (Control, Mirror/Extend, Files, Apps, Audio).
 */
class LocalHotspotManager(private val context: Context) {

    private val _state = MutableStateFlow(HotspotSyncState())
    val state: StateFlow<HotspotSyncState> = _state.asStateFlow()

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    fun hasAnyExternalNetwork(): Boolean {
        return hasExternalNetwork(context)
    }

    @SuppressLint("MissingPermission")
    fun startHotspotSync(onStarted: ((HotspotSyncState) -> Unit)? = null) {
        if (_state.value.active && reservation != null) {
            onStarted?.invoke(_state.value)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            val st = HotspotSyncState(
                active = false,
                error = "Android dưới 8.0 không hỗ trợ tạo Hotspot tự động — vui lòng bật Điểm phát sóng di động trong Cài đặt."
            )
            _state.value = st
            onStarted?.invoke(st)
            return
        }

        val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiMgr == null) {
            val st = HotspotSyncState(active = false, error = "Không tìm thấy dịch vụ Wi-Fi trên thiết bị.")
            _state.value = st
            onStarted?.invoke(st)
            return
        }

        _state.value = _state.value.copy(starting = true, error = null)
        runCatching {
            wifiMgr.startLocalOnlyHotspot(
                object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                        reservation = res
                        val ssid: String
                        val pass: String
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val cfg = res.softApConfiguration
                            ssid = cfg.ssid?.trim('"').orEmpty().ifBlank { "DUO-HotspotSync" }
                            pass = cfg.passphrase.orEmpty()
                        } else {
                            @Suppress("DEPRECATION")
                            val cfg = res.wifiConfiguration
                            ssid = cfg?.SSID?.trim('"').orEmpty().ifBlank { "DUO-HotspotSync" }
                            pass = cfg?.preSharedKey.orEmpty()
                        }
                        val hostIp = detectHotspotIp()
                        val escapedSsid = ssid.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
                        val escapedPass = pass.replace("\\", "\\\\").replace(";", "\\;").replace(":", "\\:")
                        val qr = "WIFI:T:WPA;S:$escapedSsid;P:$escapedPass;;"
                        val next = HotspotSyncState(
                            active = true,
                            starting = false,
                            ssid = ssid,
                            password = pass,
                            hostIp = hostIp,
                            wifiQrPayload = qr,
                            error = null
                        )
                        _state.value = next
                        DuoLogger.info("network", "HotspotSync started on Android: $ssid ($hostIp)")
                        onStarted?.invoke(next)
                    }

                    override fun onStopped() {
                        reservation = null
                        _state.value = HotspotSyncState(active = false, starting = false)
                        DuoLogger.info("network", "HotspotSync stopped on Android")
                    }

                    override fun onFailed(reason: Int) {
                        reservation = null
                        val reasonText = when (reason) {
                            ERROR_NO_CHANNEL -> "Không chọn được kênh Wi-Fi (hãy bật Wi-Fi trước)."
                            ERROR_INCOMPATIBLE_MODE -> "Thiết bị đang bật điểm phát sóng khác — hãy tắt hoặc dùng ngay điểm phát sóng hiện có."
                            ERROR_TETHERING_DISALLOWED -> "Hệ thống chưa cấp quyền Vị trí / Thiết bị lân cận để mở HotspotSync."
                            else -> "Không mở được HotspotSync (mã $reason) — bạn có thể mở Điểm phát sóng trong Cài đặt."
                        }
                        val next = HotspotSyncState(active = false, starting = false, error = reasonText)
                        _state.value = next
                        DuoLogger.warn("network", "HotspotSync failed (reason=$reason): $reasonText")
                        onStarted?.invoke(next)
                    }
                },
                Handler(Looper.getMainLooper())
            )
        }.onFailure { err ->
            val next = HotspotSyncState(
                active = false,
                starting = false,
                error = "Cần cấp quyền Vị trí / Thiết bị Wi-Fi lân cận để bật HotspotSync (${err.message ?: "Permission"})."
            )
            _state.value = next
            DuoLogger.warn("network", "HotspotSync start exception: ${err.message}")
            onStarted?.invoke(next)
        }
    }

    fun stopHotspotSync() {
        runCatching { reservation?.close() }
        reservation = null
        _state.value = HotspotSyncState(active = false, starting = false)
    }

    fun openSystemHotspotSettings() {
        val intents = listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
            Intent(Settings.ACTION_WIRELESS_SETTINGS),
            Intent(Settings.ACTION_WIFI_SETTINGS)
        )
        for (intent in intents) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }

    private fun detectHotspotIp(): String {
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (name.contains("ap") || name.contains("swlan") || ip.startsWith("192.168.43.") || ip.startsWith("192.168.49.")) {
                            return ip
                        }
                    }
                }
            }
        }
        return "192.168.43.1"
    }

    companion object {
        fun hasExternalNetwork(context: Context): Boolean {
            return runCatching {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false
                val networks = cm.allNetworks
                for (net in networks) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    val isExternalTransport =
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    if (!isExternalTransport) continue
                    // Ignore dummy VPN-only or unconfigured interfaces
                    val lp = cm.getLinkProperties(net)
                    val hasIpv4 = lp?.linkAddresses?.any { la ->
                        val a = la.address
                        a is Inet4Address && !a.isLoopbackAddress && !(a.hostAddress ?: "").startsWith("169.254.")
                    } ?: true
                    if (hasIpv4) return true
                }
                false
            }.getOrDefault(false)
        }
    }
}
