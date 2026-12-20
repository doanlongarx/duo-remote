package com.duo.remote.bonding

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.ParcelFileDescriptor
import bonding.SocketBinder
import com.duo.remote.core.DuoLogger
import org.json.JSONObject
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class DualNicSelfTestResult(
    val ok: Boolean,
    val model: String,
    val manufacturer: String,
    val wifiAvailable: Boolean,
    val cellularAvailable: Boolean,
    val cellularBoundProbeOk: Boolean,
    val wifiStillAliveAfterCellular: Boolean,
    val suggestedRole: String, // "worker_cellular_ready" | "excluded_single_nic"
    val reason: String,
    val oemHint: String,
    val testedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("ok", ok)
        put("model", model)
        put("manufacturer", manufacturer)
        put("wifiAvailable", wifiAvailable)
        put("cellularAvailable", cellularAvailable)
        put("cellularBoundProbeOk", cellularBoundProbeOk)
        put("wifiStillAliveAfterCellular", wifiStillAliveAfterCellular)
        put("suggestedRole", suggestedRole)
        put("reason", reason)
        put("oemHint", oemHint)
        put("testedAtMs", testedAtMs)
    }
}

/**
 * Manages simultaneous Wi-Fi (Worker -> Host tunnel) and Cellular 4G/5G (SOCKS5 WAN egress)
 * on Android Workers using ConnectivityManager.requestNetwork() + Network.bindSocket().
 *
 * Implements Go `bonding.SocketBinder` so Go's SOCKS5 server binds every outbound Internet
 * socket onto TRANSPORT_CELLULAR while keeping the tunnel to Host strictly on TRANSPORT_WIFI.
 */
class DualInterfaceManager(context: Context) : SocketBinder {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val wifiNetRef = AtomicReference<Network?>(null)
    private val cellularNetRef = AtomicReference<Network?>(null)

    @Volatile
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    var lastSelfTest: DualNicSelfTestResult? = null
        private set

    fun getWifiNetwork(): Network? = wifiNetRef.get() ?: findActiveWifiNetwork()
    fun getCellularNetwork(): Network? = cellularNetRef.get()

    /**
     * Looks up a currently active TRANSPORT_WIFI network even before acquireDualNetworks() finishes,
     * so 1-tap pairing requests to LAN Host IPs never accidentally route over Cellular CGNAT.
     */
    fun findActiveWifiNetwork(): Network? {
        return runCatching {
            cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
        }.getOrNull()
    }

    /**
     * Requests BOTH TRANSPORT_WIFI and TRANSPORT_CELLULAR simultaneously.
     * Caller should register this manager via AdaptiveBondingBridge.setSocketBinder(this).
     */
    @Synchronized
    fun acquireDualNetworks(
        onWifiChanged: ((Boolean) -> Unit)? = null,
        onCellularChanged: ((Boolean) -> Unit)? = null
    ) {
        releaseDualNetworks()

        val wifiReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val wCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetRef.set(network)
                onWifiChanged?.invoke(true)
            }

            override fun onLost(network: Network) {
                if (wifiNetRef.get() == network) {
                    wifiNetRef.set(null)
                    onWifiChanged?.invoke(false)
                }
            }
        }
        wifiCallback = wCb
        try {
            cm.requestNetwork(wifiReq, wCb)
        } catch (t: Throwable) {
            DuoLogger.log("warn", "network", "Bonding DualNIC requestNetwork(WIFI) failed", t.message ?: "")
        }

        val cellReq = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val cCb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellularNetRef.set(network)
                onCellularChanged?.invoke(true)
            }

            override fun onLost(network: Network) {
                if (cellularNetRef.get() == network) {
                    cellularNetRef.set(null)
                    onCellularChanged?.invoke(false)
                }
            }
        }
        cellularCallback = cCb
        try {
            cm.requestNetwork(cellReq, cCb)
        } catch (t: Throwable) {
            DuoLogger.log("warn", "network", "Bonding DualNIC requestNetwork(CELLULAR) failed", t.message ?: "")
        }
    }

    @Synchronized
    fun releaseDualNetworks() {
        wifiCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        cellularCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiCallback = null
        cellularCallback = null
        wifiNetRef.set(null)
        cellularNetRef.set(null)
    }

    /**
     * Called by Go core (gomobile SocketBinder) for Worker -> Host tunnel sockets.
     * Duplicates fd via ParcelFileDescriptor.fromFd() so Network.bindSocket() marks
     * the underlying kernel socket without closing Go's original descriptor.
     */
    override fun bindWifiFD(fd: Long) {
        val net = wifiNetRef.get()
            ?: throw IOException("Bonding DualNIC: TRANSPORT_WIFI unavailable for Host tunnel")
        bindRawFdToNetwork(fd.toInt(), net, "WIFI")
    }

    /**
     * Called by Go core (gomobile SocketBinder) for every SOCKS5 outbound WAN socket.
     */
    override fun bindCellularFD(fd: Long) {
        val net = cellularNetRef.get()
            ?: throw IOException("Bonding DualNIC: TRANSPORT_CELLULAR unavailable for WAN egress")
        bindRawFdToNetwork(fd.toInt(), net, "CELLULAR")
    }

    private fun bindRawFdToNetwork(fd: Int, network: Network, label: String) {
        val pfd = ParcelFileDescriptor.fromFd(fd)
        try {
            network.bindSocket(pfd.fileDescriptor)
        } catch (t: Throwable) {
            throw IOException("bindSocket($label, fd=$fd) failed: ${t.message}", t)
        } finally {
            runCatching { pfd.close() }
        }
    }

    /**
     * Pairing-time Dual-Interface Self-Test:
     * Verifies whether this device/ROM (e.g. Huawei MNA-AL00, Xiaomi M2105K81AC) can keep
     * Wi-Fi and Cellular active simultaneously AND actually bind outbound traffic onto Cellular.
     * Logs detailed model-specific diagnostics and returns a structured result for Host & UI.
     */
    fun runDualInterfaceSelfTest(timeoutMs: Long = 5000L): DualNicSelfTestResult {
        val model = Build.MODEL ?: "Unknown"
        val manufacturer = Build.MANUFACTURER ?: "Unknown"
        val oemHint = buildOemDualNicHint(model, manufacturer)

        val wifiLatch = CountDownLatch(1)
        val cellLatch = CountDownLatch(1)

        acquireDualNetworks(
            onWifiChanged = { up -> if (up) wifiLatch.countDown() },
            onCellularChanged = { up -> if (up) cellLatch.countDown() }
        )

        val hasWifi = wifiLatch.await(timeoutMs, TimeUnit.MILLISECONDS) || wifiNetRef.get() != null
        val hasCell = cellLatch.await(timeoutMs, TimeUnit.MILLISECONDS) || cellularNetRef.get() != null

        var cellProbeOk = false
        var cellProbeErr = ""
        val cellNet = cellularNetRef.get()
        if (hasCell && cellNet != null) {
            // Retry briefly to absorb Huawei EMUI / Xiaomi rmnet route activation delay right after onAvailable.
            // Use explicit IPv4 InetAddress + cellNet.socketFactory so we avoid dual-stack `::` ENETUNREACH glitches.
            val probeTargets = listOf(
                InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)),
                InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
            )
            for (attempt in 0 until 2) {
                for (addr in probeTargets) {
                    val probeSock = runCatching { cellNet.socketFactory.createSocket() }.getOrElse { Socket() }
                    try {
                        cellNet.bindSocket(probeSock)
                        probeSock.connect(InetSocketAddress(addr, 443), 2500)
                        cellProbeOk = true
                        cellProbeErr = ""
                        break
                    } catch (t: Throwable) {
                        cellProbeErr = t.message ?: t.javaClass.simpleName
                    } finally {
                        runCatching { probeSock.close() }
                    }
                }
                if (cellProbeOk) break
                if (attempt == 0) {
                    runCatching { Thread.sleep(450L) }
                }
            }
        }

        // Verify ROM did not tear down Wi-Fi when Cellular became active
        val wifiStillAlive = wifiNetRef.get()?.let { wn ->
            cm.getNetworkCapabilities(wn)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        } ?: false

        val ok = hasWifi && hasCell && cellProbeOk && wifiStillAlive
        val reason = when {
            ok -> "[$model] Đạt Self-Test: giữ đồng thời Wi-Fi + 4G/5G và bindSocket Cellular thành công"
            !hasWifi -> "[$model] Không có kết nối Wi-Fi để duy trì kênh tunnel tới Host"
            !hasCell -> "[$model] Không lấy được TRANSPORT_CELLULAR đồng thời với Wi-Fi (hãy bật Dữ liệu di động). $oemHint"
            !wifiStillAlive -> "[$model] ROM đã ngắt Wi-Fi khi bật Cellular; loại khỏi nhóm gom để tránh đứt kết nối. $oemHint"
            else -> "[$model] Bind socket qua 4G/5G thất bại ($cellProbeErr). $oemHint"
        }

        val result = DualNicSelfTestResult(
            ok = ok,
            model = model,
            manufacturer = manufacturer,
            wifiAvailable = hasWifi,
            cellularAvailable = hasCell,
            cellularBoundProbeOk = cellProbeOk,
            wifiStillAliveAfterCellular = wifiStillAlive,
            suggestedRole = if (ok) "worker_cellular_ready" else "excluded_single_nic",
            reason = reason,
            oemHint = oemHint
        )
        lastSelfTest = result

        DuoLogger.log(
            if (ok) "info" else "warn",
            "network",
            "Bonding Dual-NIC Self-Test (${if (ok) "PASS" else "FAIL"}) on $manufacturer $model",
            result.toJson().toString()
        )
        return result
    }

    companion object {
        fun buildOemDualNicHint(model: String, manufacturer: String): String {
            val m = model.uppercase()
            val mfg = manufacturer.uppercase()
            return when {
                m.contains("MNA-AL00") || mfg.contains("HUAWEI") ->
                    "Huawei ($model): Bật 'Dữ liệu di động luôn hoạt động' trong Tùy chọn nhà phát triển và đặt Quản lý khởi chạy DUO = Thủ công."
                m.contains("M2105K81AC") || mfg.contains("XIAOMI") || mfg.contains("REDMI") ->
                    "Xiaomi ($model): Bật 'Dữ liệu di động luôn bật' trong Tùy chọn nhà phát triển, cho phép Tự khởi chạy và tắt Tiết kiệm pin cho DUO."
                else ->
                    "Hãy bật 'Mobile data always active' trong Developer Options và tắt tối ưu pin cho DUO."
            }
        }
    }
}
