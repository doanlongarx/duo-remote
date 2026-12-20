package com.duo.remote.bonding

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import bonding.HostSocketProtector
import com.duo.remote.core.DuoLogger
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference

/**
 * Android Host VpnService for DUO Adaptive Bonding (Milestone 3).
 *
 * Key guarantees:
 * - Anti-Routing Loop: Every DUO direct/Local Path/DNS socket calls `protect(fd)` + `physicalNetwork.bindSocket(fd)`.
 * - `setUnderlyingNetworks()` is updated via ConnectivityManager.NetworkCallback strictly to report system state.
 * - Local Subnet Bypass:
 *     * API 33+: uses `VpnService.Builder.excludeRoute()` for RFC1918 / link-local USB subnets.
 *     * < API 33: routes LAN/USB into TUN where Go `gVisor netstack` forwards them via `protectAndBindDirectFD()`.
 * - IPv6 Leak Prevention: Captures `::/0` into TUN so Go `gVisor netstack` fails-fast IPv6 to IPv4 immediately.
 * - Fail-Open: `onRevoke()`, `onDestroy()`, or engine errors tear down TUN cleanly without blocking internet.
 * - Strictly dormant while `DUO_ADAPTIVE_BONDING_ENABLED = false`.
 */
class DuoBondingVpnService : VpnService(), HostSocketProtector {
    private val underlyingPhysicalNet = AtomicReference<Network?>(null)
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var tunInterface: ParcelFileDescriptor? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent?.action == ACTION_EMERGENCY_OFF) {
            failOpenShutdown(intent.action ?: ACTION_STOP)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!AdaptiveBondingBridge.isEnabled()) {
            DuoLogger.log("info", "network", "DuoBondingVpnService skipped: DUO_ADAPTIVE_BONDING_ENABLED=false")
            stopSelf()
            return START_NOT_STICKY
        }

        promoteForeground("DUO Adaptive Bonding Host đang hoạt động")
        AndroidInterfaceMonitor.start(this)
        registerUnderlyingNetworkTracker()

        val mtu = intent?.getIntExtra(EXTRA_MTU, DEFAULT_MTU)?.coerceIn(1350, 1400) ?: DEFAULT_MTU
        if (!establishTunAndStartEngine(mtu)) {
            failOpenShutdown("establish_failed")
            stopSelf()
            return START_NOT_STICKY
        }

        return START_STICKY
    }

    private fun establishTunAndStartEngine(mtu: Int): Boolean {
        val builder = Builder()
            .setSession("DUO Adaptive Bonding")
            .setMtu(mtu)
            .addAddress("10.250.0.1", 24)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("1.1.1.1")
            // Capture IPv6 into TUN so apps cannot leak IPv6 outside TUN; Go netstack fails-fast to IPv4!
            .addAddress("fd00:db00::1", 128)
            .addRoute("::", 0)

        // Exclude our own app only? NO — we protect/bind our sockets explicitly so other apps' LAN bypass works cleanly.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lanPrefixes = listOf(
                Pair("10.0.0.0", 8),
                Pair("172.16.0.0", 12),
                Pair("192.168.0.0", 16),
                Pair("169.254.0.0", 16)
            )
            for ((ip, prefixLen) in lanPrefixes) {
                runCatching {
                    builder.excludeRoute(IpPrefix(InetAddress.getByName(ip), prefixLen))
                }
            }
            DuoLogger.log("info", "network", "Android Host VpnService applied API 33+ excludeRoute() for LAN/USB")
        } else {
            DuoLogger.log("info", "network", "Android Host VpnService (< API 33): LAN/USB bypass handled by gVisor netstack")
        }

        val pfd = try {
            builder.establish()
        } catch (t: Throwable) {
            DuoLogger.log("error", "network", "VpnService.Builder.establish() failed", t.message ?: "")
            return false
        } ?: return false

        tunInterface = pfd
        AdaptiveBondingBridge.setAndroidHostSocketProtector(this)

        // Detach a dup'd fd for Go so Kotlin retains ownership lifecycle safety, or pass detachFd directly.
        val rawFd = pfd.detachFd()
        tunInterface = null // Go os.NewFile now owns closing rawFd cleanly on StopHostTun().

        val res = AdaptiveBondingBridge.startAndroidHostTun(rawFd, mtu)
        DuoLogger.log("info", "network", "Android Host gVisor TUN started", "mtu=$mtu res=$res")
        return res.contains("\"ok\":true")
    }

    /**
     * Called by Go gVisor netstack for EVERY Host Local Path, DNS, and < API 33 LAN Bypass socket.
     * Guarantees zero routing loop via VpnService.protect(fd) + physicalNetwork.bindSocket(fd).
     */
    override fun protectAndBindDirectFD(fd: Long) {
        val raw = fd.toInt()
        if (!protect(raw)) {
            throw IOException("VpnService.protect(fd=$raw) returned false")
        }
        val net = underlyingPhysicalNet.get()
        if (net != null) {
            val dup = ParcelFileDescriptor.fromFd(raw)
            try {
                net.bindSocket(dup.fileDescriptor)
            } catch (t: Throwable) {
                throw IOException("bindSocket(HostPhysical, fd=$raw) failed: ${t.message}", t)
            } finally {
                runCatching { dup.close() }
            }
        }
    }

    private fun registerUnderlyingNetworkTracker() {
        unregisterUnderlyingNetworkTracker()
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                underlyingPhysicalNet.set(network)
                // Report underlying network status to Android OS (actual routing happens at socket level!)
                runCatching { setUnderlyingNetworks(arrayOf(network)) }
            }

            override fun onLost(network: Network) {
                if (underlyingPhysicalNet.get() == network) {
                    underlyingPhysicalNet.set(null)
                    runCatching { setUnderlyingNetworks(null) }
                }
            }
        }
        netCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterUnderlyingNetworkTracker() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        netCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        netCallback = null
        underlyingPhysicalNet.set(null)
    }

    private fun failOpenShutdown(reason: String) {
        DuoLogger.log("info", "network", "Android Host VpnService Fail-Open shutdown", "reason=$reason")
        AdaptiveBondingBridge.stopAndroidHostTun()
        AdaptiveBondingBridge.setAndroidHostSocketProtector(null)
        runCatching { tunInterface?.close() }
        tunInterface = null
        unregisterUnderlyingNetworkTracker()
    }

    override fun onRevoke() {
        failOpenShutdown("vpn_revoked_by_os")
        stopSelf()
        super.onRevoke()
    }

    override fun onDestroy() {
        failOpenShutdown("service_destroyed")
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(
                CHANNEL_ID,
                "DUO Adaptive Bonding Host",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
    }

    private fun promoteForeground(text: String) {
        val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("DUO Adaptive Bonding Host")
            .setContentText(text)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    companion object {
        const val CHANNEL_ID = "duo_adaptive_bonding_host_vpn"
        const val NOTIF_ID = 19847
        const val DEFAULT_MTU = 1380
        const val ACTION_START = "com.duo.remote.bonding.VPN_START"
        const val ACTION_STOP = "com.duo.remote.bonding.VPN_STOP"
        const val ACTION_EMERGENCY_OFF = "com.duo.remote.bonding.VPN_EMERGENCY_OFF"
        const val EXTRA_MTU = "mtu"
    }
}
