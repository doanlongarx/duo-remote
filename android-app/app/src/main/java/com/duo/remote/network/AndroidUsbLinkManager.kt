package com.duo.remote.network

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import com.duo.remote.core.AppUpdater
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class UsbPeerHello(
    val deviceName: String,
    val peerId: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val version: String,
    val remoteUsbRole: String, // "usb_host" | "usb_accessory"
    val localUsbRole: String,  // "usb_host" | "usb_accessory"
    val localHubProxyPort: Int,
    val localMediaProxyPort: Int
)

/**
 * Direct Android <-> Android USB-C / OTG Plug-and-Play Link Engine using Android Open Accessory (AOA v1/v2).
 *
 * Works 100% OFFLINE with ZERO Wi-Fi, ZERO Cellular, ZERO PC, and ZERO Root:
 * - Side A (whichever Android becomes USB Host on the USB-C cable) automatically switches Side B into
 *   DUO AOA Accessory mode (`0x18D1:0x2D00..0x2D05`) and opens raw Bulk IN/OUT endpoints.
 * - Side B receives `USB_ACCESSORY_ATTACHED`, opens `ParcelFileDescriptor`, and starts the exact same
 *   full-duplex binary TCP multiplexer (`UsbFrameCodec`).
 * - Both sides expose local loopback proxy ports:
 *   - `127.0.0.1:19853` -> remote AndroidPeerHubServer `:19843`
 *   - `127.0.0.1:19851` -> remote AndroidMusicServer `:19841`
 * - Every DUO feature (Remote Control, Duplicate/Extend/Second Screen Only/KVM, File Transfer,
 *   Send App, Hi-Res Multi-Room Music, Role Swap) works transparently over the USB-C cable!
 */
class AndroidUsbLinkManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val peerIdProvider: () -> String,
    private val resolutionProvider: () -> Pair<Int, Int>,
    private val onPeerConnected: (UsbPeerHello) -> Unit,
    private val onPeerDisconnected: () -> Unit
) {
    companion object {
        private const val ACTION_USB_PERMISSION = "com.duo.remote.USB_DIRECT_LINK_PERMISSION"
        private const val AOA_GET_PROTOCOL = 51
        private const val AOA_SEND_STRING = 52
        private const val AOA_START_ACCESSORY = 53
        private const val MAX_AUTO_PERMISSION_PROMPTS = 2
        private const val PERMISSION_PROMPT_COOLDOWN_MS = 15_000L
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var started = false

    @Volatile
    var isLinkActive: Boolean = false
        private set

    @Volatile
    var currentPeer: UsbPeerHello? = null
        private set

    private var scanJob: Job? = null
    private var activeSession: ActiveUsbMuxSession? = null
    private val permissionRequestedAt = ConcurrentHashMap<String, Long>()
    private val permissionAttempts = ConcurrentHashMap<String, Int>()
    private val deniedDevices = ConcurrentHashMap.newKeySet<String>()
    private val handshakeAttemptedAt = ConcurrentHashMap<String, Long>()
    private val nonAoaDevices = ConcurrentHashMap.newKeySet<String>()
    private val sessionLock = Any()

    private fun deviceKey(dev: UsbDevice): String = "${dev.deviceId}:${dev.vendorId}:${dev.productId}"

    private fun classifyDevice(dev: UsbDevice): UsbFrameCodec.DeviceClassification {
        val count = dev.interfaceCount
        val ifClasses = ArrayList<Int>(count)
        val ifSubclasses = ArrayList<Int>(count)
        val ifProtocols = ArrayList<Int>(count)
        val ifNames = ArrayList<String>(count)
        for (i in 0 until count) {
            val intf = dev.getInterface(i)
            ifClasses.add(intf.interfaceClass)
            ifSubclasses.add(intf.interfaceSubclass)
            ifProtocols.add(intf.interfaceProtocol)
            val nm = runCatching { intf.name }.getOrNull()
            if (!nm.isNullOrBlank()) ifNames.add(nm)
        }
        val prodName = runCatching { dev.productName }.getOrNull()
        return UsbFrameCodec.classifyUsbDevice(
            vendorId = dev.vendorId,
            productId = dev.productId,
            deviceClass = dev.deviceClass,
            interfaceClasses = ifClasses,
            interfaceSubclasses = ifSubclasses,
            interfaceProtocols = ifProtocols,
            productName = prodName,
            interfaceNames = ifNames
        )
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val dev = getParcelableDevice(intent)
                    val acc = getParcelableAccessory(intent)
                    if (granted) {
                        if (dev != null) {
                            val k = deviceKey(dev)
                            deniedDevices.remove(k)
                            permissionAttempts.remove("dev:$k")
                        }
                        DuoLogger.info("network", "USB-C direct permission granted (dev=${dev?.deviceName}, acc=${acc?.model})")
                        executor.execute {
                            if (acc != null) openAccessorySession(acc)
                            else if (dev != null) handleHostUsbDevice(dev)
                        }
                    } else {
                        if (dev != null) {
                            deniedDevices.add(deviceKey(dev))
                        }
                        if (acc != null) {
                            deniedDevices.add("acc:${acc.manufacturer}:${acc.model}:${acc.serial}")
                        }
                        DuoLogger.warn("network", "USB-C direct permission denied by user (suppressing auto re-prompt until replug)")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val dev = getParcelableDevice(intent)
                    if (dev != null) {
                        DuoLogger.info("network", "USB-C device attached: vid=0x${dev.vendorId.toString(16)} pid=0x${dev.productId.toString(16)} (${dev.deviceName})")
                        executor.execute { handleHostUsbDevice(dev) }
                    } else {
                        scanNow()
                    }
                }
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                    val acc = getParcelableAccessory(intent)
                    if (acc != null) {
                        DuoLogger.info("network", "USB-C AOA accessory attached: ${acc.manufacturer}/${acc.model}")
                        executor.execute { tryConnectAccessory(acc) }
                    } else {
                        scanNow()
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val dev = getParcelableDevice(intent)
                    if (dev != null) {
                        val k = deviceKey(dev)
                        deniedDevices.remove(k)
                        nonAoaDevices.remove(k)
                        permissionAttempts.remove("dev:$k")
                        permissionRequestedAt.remove("dev:$k")
                        handshakeAttemptedAt.remove("hs:$k")
                    }
                    if (activeSession?.matchesDevice(dev) == true) {
                        DuoLogger.info("network", "USB-C host device detached -> closing direct link")
                        closeActiveSession()
                    }
                }
                UsbManager.ACTION_USB_ACCESSORY_DETACHED -> {
                    val acc = getParcelableAccessory(intent)
                    if (acc != null) {
                        val ak = "acc:${acc.manufacturer}:${acc.model}:${acc.serial}"
                        deniedDevices.remove(ak)
                        permissionAttempts.remove(ak)
                        permissionRequestedAt.remove(ak)
                    }
                    if (activeSession?.matchesAccessory(acc) == true) {
                        DuoLogger.info("network", "USB-C accessory detached -> closing direct link")
                        closeActiveSession()
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getParcelableDevice(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }

    @Suppress("DEPRECATION")
    private fun getParcelableAccessory(intent: Intent): UsbAccessory? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }

    fun start() {
        if (started || usbManager == null) return
        started = true
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            addAction(UsbManager.ACTION_USB_ACCESSORY_DETACHED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                appContext.registerReceiver(usbReceiver, filter)
            }
        }
        scanJob = scope.launch(Dispatchers.IO) {
            // Event-driven via ACTION_USB_DEVICE_ATTACHED / ACTION_USB_ACCESSORY_ATTACHED.
            // Keep only a gentle, screen-aware fallback poll so we never hammer IUsbManager Binder IPC!
            val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            var idlePolls = 0
            while (isActive) {
                val intervalMs = if (idlePolls < 2) 10_000L else 25_000L
                delay(intervalMs)
                if (isLinkActive) {
                    idlePolls = 0
                    continue
                }
                val screenOn = runCatching { pm?.isInteractive ?: true }.getOrDefault(true)
                if (!screenOn) continue
                val foundCandidate = runCatching { scanOnce() }.getOrDefault(false)
                idlePolls = if (foundCandidate) 0 else (idlePolls + 1).coerceAtMost(10)
            }
        }
        scanNow()
    }

    fun stop() {
        if (!started) return
        started = false
        scanJob?.cancel()
        scanJob = null
        runCatching { appContext.unregisterReceiver(usbReceiver) }
        closeActiveSession()
    }

    fun handleUsbIntent(intent: Intent?) {
        if (intent == null || usbManager == null) return
        when (intent.action) {
            UsbManager.ACTION_USB_ACCESSORY_ATTACHED -> {
                val acc = getParcelableAccessory(intent)
                if (acc != null) {
                    executor.execute { tryConnectAccessory(acc) }
                } else {
                    scanNow()
                }
            }
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                val dev = getParcelableDevice(intent)
                if (dev != null) {
                    executor.execute { handleHostUsbDevice(dev) }
                } else {
                    scanNow()
                }
            }
        }
    }

    fun scanNow() {
        if (usbManager == null) return
        deniedDevices.clear()
        permissionAttempts.clear()
        executor.execute {
            runCatching { scanOnce() }
        }
    }

    private fun scanOnce(): Boolean {
        val mgr = usbManager ?: return false
        if (isLinkActive) return false

        // 1. Check Accessory mode first (this Android is peripheral plugged into another DUO Android Host)
        val accessories = runCatching { mgr.accessoryList }.getOrNull()
        if (!accessories.isNullOrEmpty()) {
            for (acc in accessories) {
                if (isDuoAccessory(acc)) {
                    tryConnectAccessory(acc)
                    return true
                }
            }
        }

        // 2. Check USB Host mode (this Android sees another Android plugged into its USB-C port)
        val devices = runCatching { mgr.deviceList?.values?.toList() }.getOrNull().orEmpty()
        if (devices.isEmpty()) return false

        // Prefer devices already switched into AOA mode first!
        val sorted = devices.sortedByDescending {
            it.vendorId == UsbFrameCodec.AOA_VENDOR_ID &&
                it.productId in UsbFrameCodec.AOA_PID_MIN..UsbFrameCodec.AOA_PID_MAX
        }
        for (dev in sorted) {
            val k = deviceKey(dev)
            if (deniedDevices.contains(k) || nonAoaDevices.contains(k)) continue
            val cls = classifyDevice(dev)
            if (cls != UsbFrameCodec.DeviceClassification.IGNORE) {
                handleHostUsbDevice(dev)
                return true
            }
        }
        return false
    }

    private fun isDuoAccessory(acc: UsbAccessory): Boolean {
        val mfg = acc.manufacturer.orEmpty().trim()
        val mod = acc.model.orEmpty().trim()
        return mfg.equals(UsbFrameCodec.AOA_MANUFACTURER, ignoreCase = true) &&
            mod.equals(UsbFrameCodec.AOA_MODEL, ignoreCase = true)
    }

    private fun makePermissionIntent(): PendingIntent {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName)
        return PendingIntent.getBroadcast(appContext, 19853, intent, flags)
    }

    private fun tryConnectAccessory(acc: UsbAccessory) {
        val mgr = usbManager ?: return
        if (!isDuoAccessory(acc) || isLinkActive) return
        if (!mgr.hasPermission(acc)) {
            val key = "acc:${acc.manufacturer}:${acc.model}:${acc.serial}"
            val now = System.currentTimeMillis()
            val prev = permissionRequestedAt[key] ?: 0L
            if (now - prev < 5000L) return
            permissionRequestedAt[key] = now
            DuoLogger.info("network", "Requesting Android USB Accessory permission for ${acc.manufacturer}/${acc.model}")
            runCatching { mgr.requestPermission(acc, makePermissionIntent()) }
            return
        }
        openAccessorySession(acc)
    }

    private fun handleHostUsbDevice(dev: UsbDevice) {
        val mgr = usbManager ?: return
        if (isLinkActive) return
        val devKey = deviceKey(dev)
        if (deniedDevices.contains(devKey) || nonAoaDevices.contains(devKey)) return
        val cls = classifyDevice(dev)
        if (cls == UsbFrameCodec.DeviceClassification.IGNORE) return

        if (!mgr.hasPermission(dev)) {
            val key = "dev:$devKey"
            val attempts = permissionAttempts[key] ?: 0
            if (attempts >= MAX_AUTO_PERMISSION_PROMPTS) {
                deniedDevices.add(devKey)
                DuoLogger.info(
                    "network",
                    "Stopping auto USB permission prompt for ${dev.deviceName} (vid=0x${dev.vendorId.toString(16)} pid=0x${dev.productId.toString(16)}) after $attempts attempts"
                )
                return
            }
            val now = System.currentTimeMillis()
            val prev = permissionRequestedAt[key] ?: 0L
            if (now - prev < PERMISSION_PROMPT_COOLDOWN_MS) return
            permissionRequestedAt[key] = now
            permissionAttempts[key] = attempts + 1
            DuoLogger.info(
                "network",
                "Requesting Android USB Host permission for ${dev.deviceName} (vid=0x${dev.vendorId.toString(16)} pid=0x${dev.productId.toString(16)}, mode=$cls, attempt=${attempts + 1}/$MAX_AUTO_PERMISSION_PROMPTS)"
            )
            runCatching { mgr.requestPermission(dev, makePermissionIntent()) }
            return
        }

        if (cls == UsbFrameCodec.DeviceClassification.AOA_READY) {
            openHostAoaSession(dev)
        } else {
            // Switch peer Android device into AOA Accessory mode (re-enumerates as 0x18D1:0x2D00/0x2D01)
            val key = "hs:$devKey"
            val now = System.currentTimeMillis()
            val prev = handshakeAttemptedAt[key] ?: 0L
            if (now - prev < 4000L) return
            handshakeAttemptedAt[key] = now
            initiateAoaSwitch(dev, devKey)
        }
    }

    private fun initiateAoaSwitch(dev: UsbDevice, devKey: String) {
        val mgr = usbManager ?: return
        val conn = runCatching { mgr.openDevice(dev) }.getOrNull() ?: return
        try {
            val verBuf = ByteArray(2)
            val protoLen = conn.controlTransfer(0xC0, AOA_GET_PROTOCOL, 0, 0, verBuf, 2, 1000)
            val aoaVer = if (protoLen >= 2) {
                (verBuf[0].toInt() and 0xFF) or ((verBuf[1].toInt() and 0xFF) shl 8)
            } else -1
            if (aoaVer < 1) {
                nonAoaDevices.add(devKey)
                DuoLogger.info("network", "USB device ${dev.deviceName} does not support AOA (proto=$aoaVer, len=$protoLen) -> skipped")
                return
            }
            DuoLogger.info("network", "USB Android peer supports AOA v$aoaVer! Switching ${dev.deviceName} into DUO USB-C Link mode...")
            sendAoaString(conn, 0, UsbFrameCodec.AOA_MANUFACTURER)
            sendAoaString(conn, 1, UsbFrameCodec.AOA_MODEL)
            sendAoaString(conn, 2, UsbFrameCodec.AOA_DESCRIPTION)
            sendAoaString(conn, 3, UsbFrameCodec.AOA_VERSION)
            sendAoaString(conn, 4, UsbFrameCodec.AOA_URI)
            sendAoaString(conn, 5, UsbFrameCodec.AOA_SERIAL)
            val startRc = conn.controlTransfer(0x40, AOA_START_ACCESSORY, 0, 0, null, 0, 1000)
            DuoLogger.info("network", "AOA START_ACCESSORY sent to ${dev.deviceName} (rc=$startRc) -> waiting for re-enumeration")
        } catch (e: Exception) {
            DuoLogger.warn("network", "AOA handshake error on ${dev.deviceName}: ${e.message}")
        } finally {
            runCatching { conn.close() }
        }
    }

    private fun sendAoaString(conn: UsbDeviceConnection, index: Int, value: String) {
        val bytes = (value + "\u0000").toByteArray(Charsets.UTF_8)
        conn.controlTransfer(0x40, AOA_SEND_STRING, 0, index, bytes, bytes.size, 1000)
    }

    private fun openHostAoaSession(dev: UsbDevice) {
        val mgr = usbManager ?: return
        synchronized(sessionLock) {
            if (isLinkActive) return
            val conn = runCatching { mgr.openDevice(dev) }.getOrNull() ?: return
            var targetIntf: UsbInterface? = null
            var inEp: UsbEndpoint? = null
            var outEp: UsbEndpoint? = null
            for (i in 0 until dev.interfaceCount) {
                val intf = dev.getInterface(i)
                var candidateIn: UsbEndpoint? = null
                var candidateOut: UsbEndpoint? = null
                for (e in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN && candidateIn == null) candidateIn = ep
                        if (ep.direction == UsbConstants.USB_DIR_OUT && candidateOut == null) candidateOut = ep
                    }
                }
                if (candidateIn != null && candidateOut != null) {
                    targetIntf = intf
                    inEp = candidateIn
                    outEp = candidateOut
                    break
                }
            }
            if (targetIntf == null || inEp == null || outEp == null) {
                runCatching { conn.close() }
                DuoLogger.warn("network", "AOA device ${dev.deviceName} missing bulk IN/OUT endpoints")
                return
            }
            if (!conn.claimInterface(targetIntf, true)) {
                runCatching { conn.close() }
                DuoLogger.warn("network", "Failed to claim AOA interface on ${dev.deviceName}")
                return
            }

            val transport = HostBulkTransport(dev, conn, targetIntf, inEp, outEp)
            startMuxSession(transport, localRole = "usb_host")
        }
    }

    private fun openAccessorySession(acc: UsbAccessory) {
        val mgr = usbManager ?: return
        synchronized(sessionLock) {
            if (isLinkActive) return
            val pfd = runCatching { mgr.openAccessory(acc) }.getOrNull() ?: run {
                DuoLogger.warn("network", "openAccessory returned null for ${acc.model}")
                return
            }
            val transport = AccessoryPfdTransport(acc, pfd)
            startMuxSession(transport, localRole = "usb_accessory")
        }
    }

    private fun startMuxSession(transport: UsbByteTransport, localRole: String) {
        closeActiveSession()
        val sess = ActiveUsbMuxSession(
            transport = transport,
            localRole = localRole,
            executor = executor,
            peerIdProvider = peerIdProvider,
            resolutionProvider = resolutionProvider,
            onHelloReceived = { peer ->
                currentPeer = peer
                isLinkActive = true
                DuoLogger.info(
                    "network",
                    "Direct Android <-> Android USB-C link UP! Peer=${peer.deviceName} (${peer.remoteUsbRole}), local=$localRole -> proxy 127.0.0.1:${peer.localHubProxyPort}"
                )
                onPeerConnected(peer)
            },
            onClosed = {
                closeActiveSession()
            }
        )
        activeSession = sess
        isLinkActive = true
        sess.start()
    }

    private fun closeActiveSession() {
        val old: ActiveUsbMuxSession?
        val wasConnected: Boolean
        synchronized(sessionLock) {
            old = activeSession
            activeSession = null
            wasConnected = isLinkActive || currentPeer != null
            isLinkActive = false
            currentPeer = null
        }
        old?.close()
        if (wasConnected) {
            onPeerDisconnected()
        }
    }

    private interface UsbByteTransport {
        fun read(buf: ByteArray): Int
        fun write(data: ByteArray): Boolean
        fun close()
        fun matchesDevice(dev: UsbDevice?): Boolean = false
        fun matchesAccessory(acc: UsbAccessory?): Boolean = false
    }

    private class HostBulkTransport(
        private val dev: UsbDevice,
        private val conn: UsbDeviceConnection,
        private val intf: UsbInterface,
        private val inEp: UsbEndpoint,
        private val outEp: UsbEndpoint
    ) : UsbByteTransport {
        private val writeLock = Any()

        override fun read(buf: ByteArray): Int {
            val n = conn.bulkTransfer(inEp, buf, buf.size, 300)
            // Timeout returns -1 on Android UsbDeviceConnection; distinguish benign timeout vs real disconnect via keepalive
            return n
        }

        override fun write(data: ByteArray): Boolean {
            synchronized(writeLock) {
                var off = 0
                while (off < data.size) {
                    val chunkLen = minOf(UsbFrameCodec.MAX_USB_PACKET_BYTES, data.size - off)
                    val chunk = if (off == 0 && chunkLen == data.size) data else data.copyOfRange(off, off + chunkLen)
                    val sent = conn.bulkTransfer(outEp, chunk, chunk.size, 1500)
                    if (sent <= 0) return false
                    off += sent
                }
                return true
            }
        }

        override fun close() {
            runCatching { conn.releaseInterface(intf) }
            runCatching { conn.close() }
        }

        override fun matchesDevice(dev: UsbDevice?): Boolean = dev != null && dev.deviceId == this.dev.deviceId
    }

    private class AccessoryPfdTransport(
        private val acc: UsbAccessory,
        private val pfd: ParcelFileDescriptor
    ) : UsbByteTransport {
        private val inStream = FileInputStream(pfd.fileDescriptor)
        private val outStream = FileOutputStream(pfd.fileDescriptor)
        private val writeLock = Any()

        override fun read(buf: ByteArray): Int = inStream.read(buf)

        override fun write(data: ByteArray): Boolean {
            synchronized(writeLock) {
                return runCatching {
                    outStream.write(data)
                    outStream.flush()
                    true
                }.getOrDefault(false)
            }
        }

        override fun close() {
            runCatching { inStream.close() }
            runCatching { outStream.close() }
            runCatching { pfd.close() }
        }

        override fun matchesAccessory(acc: UsbAccessory?): Boolean =
            acc != null && acc.manufacturer == this.acc.manufacturer && acc.model == this.acc.model
    }

    private class ActiveUsbMuxSession(
        private val transport: UsbByteTransport,
        private val localRole: String,
        private val executor: java.util.concurrent.ExecutorService,
        private val peerIdProvider: () -> String,
        private val resolutionProvider: () -> Pair<Int, Int>,
        private val onHelloReceived: (UsbPeerHello) -> Unit,
        private val onClosed: () -> Unit
    ) {
        private val running = AtomicBoolean(true)
        private val nextStreamId = AtomicInteger(if (localRole == "usb_host") 1 else 2)
        private val streams = ConcurrentHashMap<Int, Socket>()
        private var hubProxyServer: ServerSocket? = null
        private var mediaProxyServer: ServerSocket? = null
        private val decoder = UsbFrameCodec.StreamFrameDecoder()

        // 2-lane priority USB writer: small control/touch/hello/ping frames ALWAYS jump ahead of bulk video frames!
        private val highPriorityTx = ConcurrentLinkedQueue<ByteArray>()
        private val normalTx = ConcurrentLinkedQueue<ByteArray>()
        private val txLock = ReentrantLock()
        private val txAvailable = txLock.newCondition()
        private var readerThread: Thread? = null
        private var writerThread: Thread? = null

        @Volatile
        private var lastRxMs = System.currentTimeMillis()

        @Volatile
        private var helloEmitted = false

        fun matchesDevice(dev: UsbDevice?): Boolean = transport.matchesDevice(dev)
        fun matchesAccessory(acc: UsbAccessory?): Boolean = transport.matchesAccessory(acc)

        fun start() {
            // Open local loopback proxies: 127.0.0.1:19853 -> remote :19843, 127.0.0.1:19851 -> remote :19841
            startLocalProxy(DuoProtocol.USB_PEER_HUB_PORT, DuoProtocol.ANDROID_HUB_PORT) { hubProxyServer = it }
            startLocalProxy(DuoProtocol.USB_PEER_MEDIA_PORT, DuoProtocol.ANDROID_MEDIA_PORT) { mediaProxyServer = it }

            // Start MAX_PRIORITY USB writer & reader threads so wired USB-C transfers run with near-zero scheduling jitter
            writerThread = Thread({ writerLoop() }, "duo-usb-tx-$localRole").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }
            readerThread = Thread({ readerLoop() }, "duo-usb-rx-$localRole").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }

            // Send immediate HELLO + periodic keepalive PING
            executor.execute { keepaliveLoop() }
        }

        private fun writerLoop() {
            try {
                while (running.get()) {
                    var frame = highPriorityTx.poll() ?: normalTx.poll()
                    if (frame == null) {
                        txLock.withLock {
                            while (running.get() && highPriorityTx.isEmpty() && normalTx.isEmpty()) {
                                txAvailable.await()
                            }
                        }
                        continue
                    }
                    if (!transport.write(frame)) {
                        shutdownAndNotify()
                        break
                    }
                }
            } catch (_: InterruptedException) {
                // normal teardown
            } catch (_: Exception) {
                if (running.get()) shutdownAndNotify()
            }
        }

        private fun startLocalProxy(localPort: Int, remoteTargetPort: Int, assign: (ServerSocket) -> Unit) {
            executor.execute {
                try {
                    val ss = ServerSocket(localPort, 32, InetAddress.getByName("127.0.0.1")).apply {
                        reuseAddress = true
                    }
                    assign(ss)
                    while (running.get()) {
                        val sock = ss.accept()
                        runCatching { sock.tcpNoDelay = true }
                        val sid = nextStreamId.getAndAdd(2)
                        streams[sid] = sock
                        if (!sendFrame(UsbFrameCodec.CMD_OPEN, sid, UsbFrameCodec.encodeOpenPayload(remoteTargetPort))) {
                            closeStreamLocal(sid, sendRemoteClose = false)
                            continue
                        }
                        executor.execute { pumpSocketToUsb(sid, sock) }
                    }
                } catch (_: Exception) {
                    // closed normally on teardown
                }
            }
        }

        private fun sendFrame(cmd: Byte, streamId: Int, payload: ByteArray = ByteArray(0), offset: Int = 0, len: Int = payload.size - offset): Boolean {
            if (!running.get()) return false
            val frame = UsbFrameCodec.encodeFrame(cmd, streamId, payload, offset, len)
            val isHighPriority = cmd != UsbFrameCodec.CMD_DATA || len <= 1024
            if (isHighPriority) {
                highPriorityTx.offer(frame)
            } else {
                normalTx.offer(frame)
            }
            txLock.withLock { txAvailable.signal() }
            return true
        }

        private fun sendHello() {
            val (sw, sh) = resolutionProvider()
            val json = JSONObject().apply {
                put("deviceName", Build.MODEL ?: "Android")
                put("peerId", peerIdProvider())
                put("screenWidth", sw)
                put("screenHeight", sh)
                put("version", AppUpdater.CURRENT_VERSION)
                put("usbRole", localRole)
            }.toString().toByteArray(Charsets.UTF_8)
            sendFrame(UsbFrameCodec.CMD_HELLO, 0, json)
        }

        private fun keepaliveLoop() {
            try {
                // Burst 3 HELLOs during first second so whichever side boots reader slightly later gets HELLO immediately
                repeat(3) {
                    if (!running.get()) return
                    sendHello()
                    Thread.sleep(320L)
                }
                while (running.get()) {
                    Thread.sleep(2200L)
                    if (!running.get()) break
                    if (!sendFrame(UsbFrameCodec.CMD_PING, 0)) break
                    if (System.currentTimeMillis() - lastRxMs > 9000L) {
                        DuoLogger.warn("network", "USB-C direct link timed out (no keepalive for 9s) -> closing")
                        shutdownAndNotify()
                        break
                    }
                }
            } catch (_: Exception) {
                // interrupted
            }
        }

        private fun readerLoop() {
            val buf = ByteArray(UsbFrameCodec.MAX_USB_PACKET_BYTES)
            var consecutiveEmptyErrors = 0
            try {
                while (running.get()) {
                    val n = transport.read(buf)
                    if (n > 0) {
                        consecutiveEmptyErrors = 0
                        lastRxMs = System.currentTimeMillis()
                        val frames = decoder.feed(buf, n)
                        for (f in frames) {
                            handleFrame(f)
                        }
                    } else if (n == 0) {
                        Thread.sleep(5L)
                    } else {
                        // On HostBulkTransport, -1 is a normal 300ms poll timeout; keepalive checks liveness.
                        // On AccessoryPfdTransport, -1 means EOF (cable unplugged)!
                        if (localRole == "usb_accessory") {
                            break
                        }
                        consecutiveEmptyErrors++
                        if (consecutiveEmptyErrors > 40) {
                            // 12 seconds of pure errors with no keepalive
                            if (System.currentTimeMillis() - lastRxMs > 9500L) break
                        }
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    DuoLogger.info("network", "USB-C reader ended: ${e.message}")
                }
            } finally {
                shutdownAndNotify()
            }
        }

        private fun handleFrame(frame: UsbFrameCodec.Frame) {
            when (frame.cmd) {
                UsbFrameCodec.CMD_HELLO -> {
                    runCatching {
                        val json = JSONObject(String(frame.payload, Charsets.UTF_8))
                        val peer = UsbPeerHello(
                            deviceName = json.optString("deviceName", "Android"),
                            peerId = json.optString("peerId", ""),
                            screenWidth = json.optInt("screenWidth", 1080),
                            screenHeight = json.optInt("screenHeight", 1920),
                            version = json.optString("version", ""),
                            remoteUsbRole = json.optString("usbRole", if (localRole == "usb_host") "usb_accessory" else "usb_host"),
                            localUsbRole = localRole,
                            localHubProxyPort = DuoProtocol.USB_PEER_HUB_PORT,
                            localMediaProxyPort = DuoProtocol.USB_PEER_MEDIA_PORT
                        )
                        if (!helloEmitted) {
                            helloEmitted = true
                            sendHello()
                            onHelloReceived(peer)
                        }
                    }
                }
                UsbFrameCodec.CMD_OPEN -> {
                    val targetPort = UsbFrameCodec.decodeOpenPort(frame.payload)
                    val allowedPort = when (targetPort) {
                        DuoProtocol.ANDROID_HUB_PORT, DuoProtocol.ANDROID_MEDIA_PORT -> targetPort
                        else -> DuoProtocol.ANDROID_HUB_PORT
                    }
                    val sid = frame.streamId
                    executor.execute {
                        try {
                            val sock = Socket("127.0.0.1", allowedPort)
                            sock.tcpNoDelay = true
                            streams[sid] = sock
                            pumpSocketToUsb(sid, sock)
                        } catch (_: Exception) {
                            sendFrame(UsbFrameCodec.CMD_CLOSE, sid)
                        }
                    }
                }
                UsbFrameCodec.CMD_DATA -> {
                    val sock = streams[frame.streamId] ?: return
                    runCatching {
                        val os = sock.getOutputStream()
                        os.write(frame.payload)
                        os.flush()
                    }.onFailure {
                        closeStreamLocal(frame.streamId, sendRemoteClose = true)
                    }
                }
                UsbFrameCodec.CMD_CLOSE -> {
                    closeStreamLocal(frame.streamId, sendRemoteClose = false)
                }
                UsbFrameCodec.CMD_PING -> {
                    sendFrame(UsbFrameCodec.CMD_PONG, 0)
                }
                UsbFrameCodec.CMD_PONG -> Unit
            }
        }

        private fun pumpSocketToUsb(sid: Int, sock: Socket) {
            val buf = ByteArray(UsbFrameCodec.MAX_PAYLOAD_BYTES)
            try {
                sock.tcpNoDelay = true
                val ins = sock.getInputStream()
                while (running.get()) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    if (!sendFrame(UsbFrameCodec.CMD_DATA, sid, buf, 0, n)) break
                }
            } catch (_: Exception) {
                // socket closed
            } finally {
                closeStreamLocal(sid, sendRemoteClose = true)
            }
        }

        private fun closeStreamLocal(sid: Int, sendRemoteClose: Boolean) {
            val sock = streams.remove(sid)
            runCatching { sock?.close() }
            if (sendRemoteClose && running.get()) {
                sendFrame(UsbFrameCodec.CMD_CLOSE, sid)
            }
        }

        private fun shutdownAndNotify() {
            if (running.compareAndSet(true, false)) {
                close()
                onClosed()
            }
        }

        fun close() {
            running.set(false)
            txLock.withLock { txAvailable.signalAll() }
            writerThread?.interrupt()
            readerThread?.interrupt()
            highPriorityTx.clear()
            normalTx.clear()
            runCatching { hubProxyServer?.close() }
            runCatching { mediaProxyServer?.close() }
            hubProxyServer = null
            mediaProxyServer = null
            val all = streams.values.toList()
            streams.clear()
            all.forEach { runCatching { it.close() } }
            transport.close()
        }
    }
}
