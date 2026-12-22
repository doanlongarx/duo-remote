package com.duo.remote.network

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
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

        // On Android 9-12 (including Huawei EMUI/HarmonyOS), LocalOnlyHotspot requires Location (GPS) ON
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.S_V2) {
            val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val locEnabled = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) lm?.isLocationEnabled == true else true
            }.getOrDefault(true)
            if (!locEnabled) {
                val st = HotspotSyncState(
                    active = false,
                    starting = false,
                    error = "Android 12 yêu cầu bật Vị trí (GPS) để tự tạo HotspotSync, hoặc bạn có thể mở Điểm phát sóng hệ thống."
                )
                _state.value = st
                onStarted?.invoke(st)
                return
            }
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

    private fun findActivity(ctx: Context): android.app.Activity? {
        var cur: Context? = ctx
        while (cur is android.content.ContextWrapper) {
            if (cur is android.app.Activity) return cur
            cur = cur.baseContext
        }
        return null
    }

    fun openSystemHotspotSettings(launcherContext: Context? = null): Boolean {
        val rawCtx = launcherContext ?: context
        val activity = findActivity(rawCtx)
        val ctx: Context = activity ?: rawCtx
        val pm = ctx.packageManager
        val isActivityCtx = activity != null
        val candidates = buildHotspotSettingsIntents(Build.MANUFACTURER.orEmpty())

        for (intent in candidates) {
            if (!isActivityCtx) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val flags = if (intent.component != null) 0 else PackageManager.MATCH_DEFAULT_ONLY
            val resolved = runCatching {
                pm.resolveActivity(intent, flags)
            }.getOrNull() ?: continue
            // Skip unexported internal activities (e.g., Huawei EMUI TetherSettings stub that silently finishes!)
            if (resolved.activityInfo == null || !resolved.activityInfo.exported) continue
            val launched = runCatching {
                ctx.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launched) {
                DuoLogger.info(
                    "network",
                    "Opened system Hotspot settings",
                    "component=${resolved.activityInfo.packageName}/${resolved.activityInfo.name}"
                )
                return true
            }
        }
        // Final guaranteed fallback: main Android Settings screen
        val fallback = Intent(Settings.ACTION_SETTINGS).apply {
            if (!isActivityCtx) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            ctx.startActivity(fallback)
            true
        }.getOrDefault(false)
    }

    fun openLocationSettings(launcherContext: Context? = null) {
        val rawCtx = launcherContext ?: context
        val activity = findActivity(rawCtx)
        val ctx: Context = activity ?: rawCtx
        val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(intent) }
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
        internal fun buildHotspotSettingsIntents(manufacturer: String): List<Intent> {
            val isHuaweiOrHonor = manufacturer.equals("HUAWEI", ignoreCase = true) ||
                manufacturer.equals("HONOR", ignoreCase = true)
            val list = mutableListOf<Intent>()
            if (isHuaweiOrHonor) {
                // Huawei EMUI / HarmonyOS real exported Personal Hotspot & Mobile Network entries
                // (Do NOT use unexported com.android.settings.TetherSettings which silently drops on EMUI!)
                list += Intent().setClassName("com.android.settings", "com.android.settings.Settings\$WifiApSettingsActivity")
                list += Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity")
                list += Intent(Settings.ACTION_WIRELESS_SETTINGS)
            } else {
                list += Intent("android.settings.TETHER_SETTINGS")
                list += Intent().setClassName("com.android.settings", "com.android.settings.Settings\$TetherSettingsActivity")
                list += Intent().setClassName("com.android.settings", "com.android.settings.Settings\$WifiApSettingsActivity")
                list += Intent(Settings.ACTION_WIRELESS_SETTINGS)
            }
            list += Intent(Settings.ACTION_WIFI_SETTINGS)
            list += Intent(Settings.ACTION_SETTINGS)
            return list
        }

        internal fun isExternalInternetNetwork(
            hasWifi: Boolean,
            hasCellular: Boolean,
            hasEthernet: Boolean,
            hasInternet: Boolean,
            isNotRestricted: Boolean,
            isNotVpn: Boolean,
            isNotSuspended: Boolean,
            hasUsableIpv4: Boolean
        ): Boolean {
            val isExternalTransport = hasWifi || hasCellular || hasEthernet
            return isExternalTransport &&
                hasInternet &&
                isNotRestricted &&
                isNotVpn &&
                isNotSuspended &&
                hasUsableIpv4
        }

        fun hasExternalNetwork(context: Context): Boolean {
            return runCatching {
                val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return false

                fun checkNetwork(net: android.net.Network): Boolean {
                    val caps = cm.getNetworkCapabilities(net) ?: return false
                    val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                    val hasEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                    val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val isNotRestricted = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                    val isNotVpn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    val isNotSuspended = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                    } else {
                        true
                    }
                    val lp = cm.getLinkProperties(net) ?: return false
                    val hasUsableIpv4 = lp.linkAddresses.any { la ->
                        val a = la.address
                        a is Inet4Address && !a.isLoopbackAddress && !(a.hostAddress ?: "").startsWith("169.254.")
                    }
                    return isExternalInternetNetwork(
                        hasWifi = hasWifi,
                        hasCellular = hasCellular,
                        hasEthernet = hasEthernet,
                        hasInternet = hasInternet,
                        isNotRestricted = isNotRestricted,
                        isNotVpn = isNotVpn,
                        isNotSuspended = isNotSuspended,
                        hasUsableIpv4 = hasUsableIpv4
                    )
                }

                // 1. Fast path: check active default network first
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    val active = cm.activeNetwork
                    if (active != null && checkNetwork(active)) return true
                }
                // 2. Scan all registered networks, strictly requiring NET_CAPABILITY_INTERNET & NOT_RESTRICTED
                //    so background VoLTE/IMS/XCAP SIM networks (active even when Mobile Data is OFF on Huawei/Xiaomi)
                //    NEVER falsely report the phone as online!
                @Suppress("DEPRECATION")
                val networks = cm.allNetworks
                for (net in networks) {
                    if (checkNetwork(net)) return true
                }
                false
            }.getOrDefault(false)
        }
    }
}
