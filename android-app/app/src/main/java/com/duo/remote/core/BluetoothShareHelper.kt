package com.duo.remote.core

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

data class BluetoothScanTarget(
    val id: String,
    val name: String,
    val address: String,
    val deviceType: String, // "windows" | "android" | "other"
    val paired: Boolean,
    val ready: Boolean = false,
    val connected: Boolean = false
)

object BluetoothShareHelper {
    private val OBEX_OPP_UUID = UUID.fromString("00001105-0000-1000-8000-00805F9B34FB")

    fun hasBluetoothPermissions(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun classifyDevice(name: String, btClass: BluetoothClass?): String {
        val major = btClass?.majorDeviceClass ?: -1
        if (major == BluetoothClass.Device.Major.COMPUTER) return "windows"
        if (major == BluetoothClass.Device.Major.PHONE) return "android"
        val lower = name.lowercase()
        val nonTargetRegex = Regex("(microphone|headset|earbud|freebuds|haylou|speaker|hifi|soundbar|airpods|fosi|bravia)")
        if (nonTargetRegex.containsMatchIn(lower)) return "other"
        if (lower.contains("desktop") || lower.contains("laptop") || lower.contains("pc") || lower.contains("win") || lower.contains("book") || lower.contains("thinkpad") || lower.contains("surface")) {
            return "windows"
        }
        if (lower.contains("htc") || lower.contains("galaxy") || lower.contains("xiaomi") || lower.contains("redmi") || lower.contains("pixel") || lower.contains("oppo") || lower.contains("vivo") || lower.contains("realme") || lower.contains("pad") || lower.contains("phone")) {
            return "android"
        }
        return "other"
    }

    @SuppressLint("MissingPermission")
    suspend fun scanTargets(context: Context, scanDurationMs: Long = 3500L): List<BluetoothScanTarget> =
        withContext(Dispatchers.IO) {
            val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter: BluetoothAdapter = mgr?.adapter ?: return@withContext emptyList()
            if (!adapter.isEnabled || !hasBluetoothPermissions(context)) {
                return@withContext emptyList()
            }

            val connectedAddrs = HashSet<String>()
            runCatching {
                mgr.getConnectedDevices(BluetoothProfile.GATT)?.forEach { dev ->
                    dev.address?.takeIf { it.isNotBlank() }?.let { connectedAddrs.add(it) }
                }
                mgr.getConnectedDevices(BluetoothProfile.GATT_SERVER)?.forEach { dev ->
                    dev.address?.takeIf { it.isNotBlank() }?.let { connectedAddrs.add(it) }
                }
            }

            fun isDeviceConnected(dev: BluetoothDevice): Boolean {
                val addr = dev.address.orEmpty()
                if (connectedAddrs.contains(addr)) return true
                return runCatching {
                    val m = dev.javaClass.getMethod("isConnected")
                    (m.invoke(dev) as? Boolean) == true
                }.getOrDefault(false)
            }

            val foundMap = LinkedHashMap<String, BluetoothScanTarget>()
            runCatching {
                adapter.bondedDevices?.forEach { dev ->
                    val addr = dev.address.orEmpty()
                    val nm = dev.name ?: addr.ifBlank { "Bluetooth Device" }
                    val conn = isDeviceConnected(dev)
                    if (addr.isNotBlank()) {
                        foundMap[addr] = BluetoothScanTarget(
                            id = "bt-${addr.replace(":", "").lowercase()}",
                            name = nm,
                            address = addr,
                            deviceType = classifyDevice(nm, dev.bluetoothClass),
                            paired = true,
                            ready = conn,
                            connected = conn
                        )
                    }
                }
            }

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == BluetoothDevice.ACTION_FOUND) {
                        @Suppress("DEPRECATION")
                        val dev = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val addr = dev.address.orEmpty()
                        if (addr.isBlank()) return
                        val nm = runCatching { dev.name }.getOrNull() ?: addr
                        val conn = isDeviceConnected(dev)
                        foundMap[addr] = BluetoothScanTarget(
                            id = "bt-${addr.replace(":", "").lowercase()}",
                            name = nm,
                            address = addr,
                            deviceType = classifyDevice(nm, runCatching { dev.bluetoothClass }.getOrNull()),
                            paired = runCatching { dev.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false),
                            ready = true,
                            connected = conn
                        )
                    }
                }
            }

            runCatching {
                context.registerReceiver(receiver, IntentFilter(BluetoothDevice.ACTION_FOUND))
                adapter.cancelDiscovery()
                adapter.startDiscovery()
            }
            delay(scanDurationMs)
            runCatching { adapter.cancelDiscovery() }
            runCatching { context.unregisterReceiver(receiver) }

            foundMap.values.sortedWith(
                compareByDescending<BluetoothScanTarget> { it.ready }
                    .thenBy {
                        when (it.deviceType) {
                            "android" -> 0
                            "windows" -> 1
                            else -> 2
                        }
                    }
                    .thenByDescending { it.connected }
                    .thenByDescending { it.paired }
                    .thenBy { it.name.lowercase() }
            )
        }

    fun createInstallBaitHtml(
        context: Context,
        hostIp: String,
        port: Int,
        hostName: String,
        targetOsHint: String = "auto"
    ): Pair<File, String> {
        val dir = File(context.cacheDir, "duo_share").apply { mkdirs() }
        val file = File(dir, "install.html")
        val q = if (targetOsHint == "android" || targetOsHint == "windows") "?os=$targetOsHint" else ""
        val targetUrl = "http://$hostIp:$port/dl$q"
        val safeHost = hostName.replace("<", "").replace(">", "").replace("\"", "")
        val html = "<!doctype html><html lang=\"vi\"><head><meta charset=\"utf-8\">" +
            "<meta http-equiv=\"refresh\" content=\"0; url=$targetUrl\">" +
            "<title>DUO Setup</title></head>" +
            "<body style=\"font-family:sans-serif;padding:24px;background:#F6F4F0;color:#0B0B0B\">" +
            "<h3>Đang chuyển hướng tải DUO từ $safeHost...</h3>" +
            "<p><a href=\"$targetUrl\" style=\"display:inline-block;padding:12px 20px;border-radius:99px;background:#D95D24;color:#fff;text-decoration:none;font-weight:700\">Tải bộ cài DUO ngay</a></p>" +
            "</body></html>"
        file.writeText(html, Charsets.UTF_8)
        return file to targetUrl
    }

    /**
     * Attempts direct Bluetooth OBEX Object Push (CONNECT + PUT) to a specific MAC when paired;
     * falls back smoothly to Android System Bluetooth / Quick Share sheet if direct RFCOMM is unavailable.
     */
    @SuppressLint("MissingPermission")
    suspend fun pushFileViaObexOrShareSheet(
        context: Context,
        file: File,
        mimeType: String,
        targetMac: String? = null,
        preferQuickShare: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        if (!targetMac.isNullOrBlank() && hasBluetoothPermissions(context)) {
            val obexOk = tryDirectObexPush(context, targetMac, file)
            if (obexOk) return@withContext "bluetooth_obex"
        }
        withContext(Dispatchers.Main) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            if (preferQuickShare) {
                launchShareUri(context, uri, mimeType, preferQuickShare = true, preferBluetooth = false)
                "quick_share"
            } else {
                launchShareUri(context, uri, mimeType, preferQuickShare = false, preferBluetooth = true)
                "bluetooth_chooser"
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun tryDirectObexPush(context: Context, targetMac: String, file: File): Boolean {
        return runCatching {
            val mgr = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
            val dev = mgr.adapter?.getRemoteDevice(targetMac) ?: return false
            mgr.adapter?.cancelDiscovery()
            val sock = dev.createInsecureRfcommSocketToServiceRecord(OBEX_OPP_UUID)
            sock.connect()
            sock.use { s ->
                val out = s.outputStream
                val ins = s.inputStream
                // OBEX CONNECT: 0x80, length=7, version=0x10, flags=0x00, maxPkt=0x2000 (8192)
                val connectReq = byteArrayOf(0x80.toByte(), 0x00, 0x07, 0x10, 0x00, 0x20, 0x00)
                out.write(connectReq)
                out.flush()
                val respBuf = ByteArray(1024)
                val cn = ins.read(respBuf)
                if (cn < 3 || respBuf[0] != 0xA0.toByte()) return false

                val data = file.readBytes()
                val nameBytes = (file.name + "\u0000").toByteArray(Charsets.UTF_16BE)
                val nameHdrLen = 3 + nameBytes.size
                val bodyHdrLen = 3 + data.size

                val pkt = ByteArrayOutputStream()
                val totalLen = 3 + nameHdrLen + 5 + bodyHdrLen
                pkt.write(0x82) // PUT Final
                pkt.write((totalLen shr 8) and 0xFF)
                pkt.write(totalLen and 0xFF)
                // Name Header (0x01)
                pkt.write(0x01)
                pkt.write((nameHdrLen shr 8) and 0xFF)
                pkt.write(nameHdrLen and 0xFF)
                pkt.write(nameBytes)
                // Length Header (0xC3)
                pkt.write(0xC3)
                pkt.write((data.size shr 24) and 0xFF)
                pkt.write((data.size shr 16) and 0xFF)
                pkt.write((data.size shr 8) and 0xFF)
                pkt.write(data.size and 0xFF)
                // End-of-Body Header (0x49)
                pkt.write(0x49)
                pkt.write((bodyHdrLen shr 8) and 0xFF)
                pkt.write(bodyHdrLen and 0xFF)
                pkt.write(data)

                out.write(pkt.toByteArray())
                out.flush()
                val pn = ins.read(respBuf)
                val ok = pn >= 3 && (respBuf[0] == 0xA0.toByte())
                // Disconnect OBEX cleanly
                runCatching {
                    out.write(byteArrayOf(0x81.toByte(), 0x00, 0x03))
                    out.flush()
                }
                ok
            }
        }.getOrDefault(false)
    }

    fun shareUriWithApps(context: Context, uri: Uri, mimeType: String, preferQuickShare: Boolean = false) {
        launchShareUri(context, uri, mimeType, preferQuickShare = preferQuickShare, preferBluetooth = false)
    }

    fun shareFileWithApps(context: Context, file: File, mimeType: String, preferQuickShare: Boolean = false) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        launchShareUri(context, uri, mimeType, preferQuickShare = preferQuickShare, preferBluetooth = false)
    }

    private fun launchShareUri(
        context: Context,
        uri: Uri,
        mimeType: String,
        preferQuickShare: Boolean,
        preferBluetooth: Boolean
    ) {
        val baseIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (preferQuickShare) {
            for (pkg in listOf("com.google.android.gms", "com.samsung.android.app.sharelive")) {
                val specific = Intent(baseIntent).setPackage(pkg)
                if (specific.resolveActivity(context.packageManager) != null) {
                    runCatching { context.startActivity(specific); return }
                }
            }
        }
        if (preferBluetooth) {
            val btIntent = Intent(baseIntent).setPackage("com.android.bluetooth")
            if (btIntent.resolveActivity(context.packageManager) != null) {
                runCatching { context.startActivity(btIntent); return }
            }
        }
        val chooser = Intent.createChooser(baseIntent, "Chia sẻ tệp").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun generateQrBitmap(content: String, sizePx: Int = 420): ImageBitmap? {
        return runCatching {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            for (x in 0 until sizePx) {
                for (y in 0 until sizePx) {
                    bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                }
            }
            bmp.asImageBitmap()
        }.getOrNull()
    }
}
