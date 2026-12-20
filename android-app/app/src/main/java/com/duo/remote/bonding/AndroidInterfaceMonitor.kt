package com.duo.remote.bonding

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import com.duo.remote.core.DuoLogger
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap

/**
 * Collects active physical Android network interfaces (name, IPv4, prefix/subnet, default gateway,
 * transport Wi-Fi/Cellular/Ethernet/USB, link speed) via ConnectivityManager.getLinkProperties()
 * and NetworkCapabilities, and pushes live snapshots into Go core's InterfaceManager.
 *
 * Solves Android 11+ (API 30+) SELinux restriction where Go `net.Interfaces()` (RTM_GETLINK)
 * returns empty in unprivileged app processes.
 */
object AndroidInterfaceMonitor {
    private val trackedNetworks = ConcurrentHashMap<Network, Unit>()

    @Volatile
    private var started = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (started) {
            syncNow(ctx)
            return
        }
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trackedNetworks[network] = Unit
                syncNow(ctx)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                trackedNetworks[network] = Unit
                syncNow(ctx)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trackedNetworks[network] = Unit
                syncNow(ctx)
            }

            override fun onLost(network: Network) {
                trackedNetworks.remove(network)
                syncNow(ctx)
            }
        }
        networkCallback = cb
        started = true

        // Seed existing active networks immediately before callback delivers updates.
        runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.forEach { net -> trackedNetworks[net] = Unit }
        }
        runCatching { cm.registerNetworkCallback(req, cb) }
        syncNow(ctx)
    }

    @Synchronized
    fun stop() {
        val ctx = appContext
        val cb = networkCallback
        networkCallback = null
        started = false
        trackedNetworks.clear()
        if (ctx != null && cb != null) {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
    }

    /**
     * Collects current physical interfaces from ConnectivityManager and pushes JSON into Go core.
     */
    fun syncNow(context: Context): String {
        val json = collectPhysicalInterfacesJson(context)
        runCatching {
            AdaptiveBondingBridge.updateAndroidLocalInterfacesJson(json)
        }.onFailure { t ->
            DuoLogger.log("warn", "network", "AndroidInterfaceMonitor sync to Go failed", t.message ?: "")
        }
        return json
    }

    fun collectPhysicalInterfacesJson(context: Context): String {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val seenNames = HashSet<String>()
        val result = JSONArray()

        val candidates = LinkedHashSet<Network>()
        cm.activeNetwork?.let { candidates.add(it) }
        candidates.addAll(trackedNetworks.keys)
        runCatching {
            @Suppress("DEPRECATION")
            cm.allNetworks.forEach { candidates.add(it) }
        }

        var idxCounter = 1
        for (net in candidates) {
            val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue

            val lp = runCatching { cm.getLinkProperties(net) }.getOrNull() ?: continue
            val ifaceName = lp.interfaceName?.takeIf { it.isNotBlank() } ?: continue
            if (isVirtualName(ifaceName) || !seenNames.add(ifaceName)) continue

            val ipv4Link = lp.linkAddresses.firstOrNull { la ->
                val addr = la.address
                addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress
            } ?: continue

            val ipv4 = ipv4Link.address.hostAddress ?: continue
            val subnet = "$ipv4/${ipv4Link.prefixLength}"

            // Extract IPv4 default gateway from LinkProperties.routes
            val gateway = lp.routes.firstOrNull { r ->
                r.isDefaultRoute && r.gateway is Inet4Address && !r.gateway!!.isAnyLocalAddress
            }?.gateway?.hostAddress
                ?: lp.routes.firstOrNull { r ->
                    r.gateway is Inet4Address && !r.gateway!!.isAnyLocalAddress
                }?.gateway?.hostAddress
                ?: ""

            val transport = classifyTransport(ifaceName, caps)
            val downKbps = caps.linkDownstreamBandwidthKbps
            val linkSpeedBps = if (downKbps > 0) (downKbps.toDouble() * 1000.0) / 8.0 else 0.0

            val obj = JSONObject().apply {
                put("name", ifaceName)
                put("index", idxCounter++)
                put("ipv4", ipv4)
                put("subnet", subnet)
                put("gateway", gateway)
                put("transport", transport)
                put("isUp", true)
                put("isVirtual", false)
                if (linkSpeedBps > 0.0) {
                    put("linkSpeedBps", linkSpeedBps)
                }
            }
            result.put(obj)
        }
        return result.toString()
    }

    private fun classifyTransport(ifaceName: String, caps: NetworkCapabilities): String {
        val low = ifaceName.lowercase()
        if (low.contains("rndis") || low.contains("usb") || low.contains("ncm")) {
            return "usb_tethering"
        }
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }

    private fun isVirtualName(name: String): Boolean {
        val low = name.lowercase()
        return low == "lo" || low.startsWith("tun") || low.startsWith("tap") ||
            low.startsWith("wg") || low.contains("vpn") || low.startsWith("dummy")
    }
}
