package com.duo.remote.network

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectState(
    val supported: Boolean = false,
    val groupActive: Boolean = false,
    val ssid: String = "",
    val passphrase: String = "",
    val groupOwnerIp: String = "192.168.49.1",
    val statusText: String = "Direct P2P ready (no Wi-Fi router required)",
    val peers: List<String> = emptyList()
)

/**
 * Direct Device-to-Device Wi-Fi Direct (P2P) Manager — connects devices directly
 * without any intermediate Wi-Fi router or LAN!
 * Listens for Android P2P connection/peer broadcasts + delayed group refresh so SSID & passphrase
 * populate reliably on Android 8–15.
 */
class WifiDirectManager(private val context: Context) {
    private val manager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false

    private val _state = MutableStateFlow(WifiDirectState(supported = manager != null))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    private val p2pReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refreshGroupInfo()
                WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                    val mgr = manager ?: return
                    val ch = channel ?: return
                    runCatching {
                        mgr.requestPeers(ch) { list ->
                            val names = list?.deviceList?.map { d: WifiP2pDevice -> "${d.deviceName} (${d.deviceAddress})" }.orEmpty()
                            _state.value = _state.value.copy(
                                peers = names,
                                statusText = if (names.isEmpty()) _state.value.statusText else "Found ${names.size} P2P peer(s)"
                            )
                        }
                    }
                }
            }
        }
    }

    init {
        if (manager != null) {
            channel = manager.initialize(context, Looper.getMainLooper(), null)
            registerReceiverSafe()
        }
    }

    private fun registerReceiverSafe() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(p2pReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(p2pReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    @SuppressLint("MissingPermission")
    fun startDirectGroup() {
        val mgr = manager ?: return
        val ch = channel ?: return
        _state.value = _state.value.copy(statusText = "Creating Direct P2P Group...")
        mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                refreshGroupInfo()
                // Android 9+ finishes configuring group interface ~500-900ms after onSuccess
                mainHandler.postDelayed({ refreshGroupInfo() }, 850L)
            }

            override fun onFailure(reason: Int) {
                refreshGroupInfo()
                _state.value = _state.value.copy(
                    statusText = if (reason == WifiP2pManager.BUSY) "P2P Busy (checking existing group...)"
                    else "P2P group error ($reason) — enable Wi-Fi & Location"
                )
            }
        })
    }

    @SuppressLint("MissingPermission")
    fun refreshGroupInfo() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            mgr.requestGroupInfo(ch) { group ->
                if (group != null) {
                    _state.value = _state.value.copy(
                        groupActive = true,
                        ssid = group.networkName ?: "",
                        passphrase = group.passphrase ?: "",
                        groupOwnerIp = "192.168.49.1",
                        statusText = "Direct P2P Active — connect other device to Wi-Fi \"${group.networkName}\""
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        val mgr = manager ?: return
        val ch = channel ?: return
        mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                mgr.requestPeers(ch) { list ->
                    val names = list?.deviceList?.map { d: WifiP2pDevice -> "${d.deviceName} (${d.deviceAddress})" }.orEmpty()
                    _state.value = _state.value.copy(
                        peers = names,
                        statusText = if (names.isEmpty()) "Scanning nearby Wi-Fi Direct peers..." else "Found ${names.size} P2P peer(s)"
                    )
                }
            }

            override fun onFailure(reason: Int) {
                _state.value = _state.value.copy(statusText = "P2P scan failed ($reason)")
            }
        })
    }

    fun stopGroup() {
        val mgr = manager ?: return
        val ch = channel ?: return
        runCatching {
            mgr.removeGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = WifiDirectState(supported = true, statusText = "Direct P2P stopped")
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(groupActive = false, statusText = "Direct P2P idle")
                }
            })
        }
    }

    fun release() {
        mainHandler.removeCallbacksAndMessages(null)
        stopGroup()
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(p2pReceiver) }
            receiverRegistered = false
        }
    }
}
