package com.duo.remote.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.TimeUnit

data class InstallerPushOffer(
    val offerId: String,
    val fromDeviceName: String,
    val fromOs: String,
    val fromIp: String,
    val fromPort: Int,
    val targetOs: String,
    val version: String,
    val fileName: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val fallbackUrl: String
)

data class InstallerPushProgress(
    val offerId: String,
    val status: String, // "downloading" | "launching" | "done" | "error"
    val percent: Int = 0,
    val speedMBps: Double = 0.0,
    val error: String = ""
)

object DuoInstallerPush {
    private const val CHANNEL_ID = "duo_installer_push"
    private const val NOTIF_ID = 19849

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun parseOffer(json: JSONObject, fallbackIp: String = ""): InstallerPushOffer? {
        val offerId = json.optString("offerId", "").trim()
        if (offerId.isBlank()) return null
        val ver = json.optString("version", AppUpdater.CURRENT_VERSION).ifBlank { AppUpdater.CURRENT_VERSION }
        val fromOs = json.optString("fromOs", "windows")
        return InstallerPushOffer(
            offerId = offerId,
            fromDeviceName = json.optString("fromDeviceName", "DUO Device").ifBlank { "DUO Device" },
            fromOs = fromOs,
            fromIp = json.optString("fromIp", fallbackIp).ifBlank { fallbackIp },
            fromPort = json.optInt("fromPort", if (fromOs == "android") DuoProtocol.ANDROID_HUB_PORT else DuoProtocol.HUB_PORT),
            targetOs = json.optString("targetOs", "android"),
            version = ver,
            fileName = json.optString("fileName", "DUO-v$ver.apk").ifBlank { "DUO-v$ver.apk" },
            sizeBytes = json.optLong("sizeBytes", 0L),
            downloadUrl = json.optString("downloadUrl", ""),
            fallbackUrl = json.optString(
                "fallbackUrl",
                "https://github.com/${AppUpdater.GITHUB_REPO}/releases/download/v$ver/DUO-v$ver.apk"
            )
        )
    }

    fun offerToJson(o: InstallerPushOffer): JSONObject = JSONObject().apply {
        put("offerId", o.offerId)
        put("fromDeviceName", o.fromDeviceName)
        put("fromOs", o.fromOs)
        put("fromIp", o.fromIp)
        put("fromPort", o.fromPort)
        put("targetOs", o.targetOs)
        put("version", o.version)
        put("fileName", o.fileName)
        put("sizeBytes", o.sizeBytes)
        put("downloadUrl", o.downloadUrl)
        put("fallbackUrl", o.fallbackUrl)
        put("createdAt", System.currentTimeMillis())
    }

    fun getLocalIpv4(): String {
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress && !it.hostAddress.orEmpty().startsWith("169.254.") }
                ?.hostAddress.orEmpty()
        }.getOrDefault("")
    }

    fun getOwnApkFile(context: Context): File? {
        return runCatching {
            val f = File(context.applicationInfo.sourceDir)
            if (f.exists() && f.isFile && f.length() > 100_000L) f else null
        }.getOrNull()
    }

    fun buildOutgoingOffer(
        context: Context,
        targetOs: String,
        cachedWindowsIp: String? = null
    ): InstallerPushOffer {
        val myIp = getLocalIpv4()
        val ver = AppUpdater.CURRENT_VERSION
        val offerId = "inst_${UUID.randomUUID().toString().take(8)}"
        val myName = Build.MODEL ?: "Android"

        if (targetOs == "android") {
            val apk = getOwnApkFile(context)
            val fallback = "https://github.com/${AppUpdater.GITHUB_REPO}/releases/download/v$ver/DUO-v$ver.apk"
            val url = if (apk != null && myIp.isNotBlank()) {
                "http://$myIp:${DuoProtocol.ANDROID_HUB_PORT}/api/installer/download/android"
            } else fallback
            return InstallerPushOffer(
                offerId = offerId,
                fromDeviceName = myName,
                fromOs = "android",
                fromIp = myIp,
                fromPort = DuoProtocol.ANDROID_HUB_PORT,
                targetOs = "android",
                version = ver,
                fileName = "DUO-v$ver.apk",
                sizeBytes = apk?.length() ?: 0L,
                downloadUrl = url,
                fallbackUrl = fallback
            )
        }

        // targetOs == "windows": use GitHub Release .exe (or a known local Windows Hub .exe if available on LAN)
        val fallback = "https://github.com/${AppUpdater.GITHUB_REPO}/releases/download/v$ver/DUO-Setup-$ver.exe"
        val url = if (!cachedWindowsIp.isNullOrBlank()) {
            "http://$cachedWindowsIp:${DuoProtocol.HUB_PORT}/api/installer/download/windows"
        } else fallback
        return InstallerPushOffer(
            offerId = offerId,
            fromDeviceName = myName,
            fromOs = "android",
            fromIp = myIp,
            fromPort = DuoProtocol.ANDROID_HUB_PORT,
            targetOs = "windows",
            version = ver,
            fileName = "DUO-Setup-$ver.exe",
            sizeBytes = 0L,
            downloadUrl = url,
            fallbackUrl = fallback
        )
    }

    suspend fun sendOfferHttp(targetIp: String, targetPort: Int, offer: InstallerPushOffer): Boolean =
        withContext(Dispatchers.IO) {
            if (targetIp.isBlank() || targetIp == "127.0.0.1") return@withContext false
            runCatching {
                val req = Request.Builder()
                    .url("http://$targetIp:$targetPort/api/installer/offer")
                    .post(offerToJson(offer).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                http.newCall(req).execute().use { resp -> resp.isSuccessful }
            }.getOrDefault(false)
        }

    suspend fun reportDecisionToSender(
        offer: InstallerPushOffer,
        accepted: Boolean,
        status: String,
        percent: Int = if (status == "done") 100 else 0,
        error: String = ""
    ) = withContext(Dispatchers.IO) {
        if (offer.fromIp.isBlank() || offer.fromPort <= 0) return@withContext
        runCatching {
            val payload = JSONObject().apply {
                put("offerId", offer.offerId)
                put("accepted", accepted)
                put("status", status)
                put("deviceName", Build.MODEL ?: "Android")
                put("os", "android")
                put("percent", percent)
                put("error", error)
            }
            val req = Request.Builder()
                .url("http://${offer.fromIp}:${offer.fromPort}/api/installer/decision")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().close()
        }
    }

    fun showSystemNotification(context: Context, offer: InstallerPushOffer) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "DUO Installer Requests",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Thông báo khi thiết bị khác gửi yêu cầu cài đặt DUO"
                }
                nm.createNotificationChannel(ch)
            }
            val intent = Intent(context, Class.forName("com.duo.remote.MainActivity")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                putExtra("installerOfferId", offer.offerId)
            }
            val pi = PendingIntent.getActivity(
                context,
                NOTIF_ID,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val sizeStr = if (offer.sizeBytes > 0L) " (${String.format(java.util.Locale.US, "%.1f", offer.sizeBytes / 1048576.0)} MB)" else ""
            val notif = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("${offer.fromDeviceName} muốn gửi bộ cài đặt DUO")
                .setContentText("${offer.fileName}$sizeStr — Chạm để đồng ý tải & cài đặt.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(NOTIF_ID, notif)
        }
    }

    fun cancelSystemNotification(context: Context) {
        runCatching {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIF_ID)
        }
    }

    suspend fun acceptAndInstallApk(
        context: Context,
        offer: InstallerPushOffer,
        onProgress: (InstallerPushProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelSystemNotification(context)
        reportDecisionToSender(offer, true, "accepted", 0)

        val urls = listOf(offer.downloadUrl, offer.fallbackUrl).filter { it.isNotBlank() }.distinct()
        val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val safeName = offer.fileName.replace(Regex("[^a-zA-Z0-9._-]+"), "_").ifBlank { "DUO-pushed.apk" }
        val dest = File(updateDir, safeName)
        var lastErr = "Không thể tải file cài đặt."

        for (url in urls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .addHeader("User-Agent", "DUO-Android/${AppUpdater.CURRENT_VERSION}")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastErr = "HTTP ${resp.code}"
                        return@use
                    }
                    val body = resp.body ?: run {
                        lastErr = "Empty response"
                        return@use
                    }
                    val total = body.contentLength().takeIf { it > 0L } ?: offer.sizeBytes
                    var received = 0L
                    val startTs = System.currentTimeMillis()
                    var lastEmit = 0L

                    onProgress(InstallerPushProgress(offer.offerId, "downloading", 0, 0.0))

                    BufferedOutputStream(FileOutputStream(dest), 512 * 1024).use { out ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(512 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                received += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 120L) {
                                    lastEmit = now
                                    val elapsed = ((now - startTs).coerceAtLeast(10L)) / 1000.0
                                    val speed = (received / 1048576.0) / elapsed
                                    val pct = if (total > 0L) ((received * 100L) / total).toInt().coerceIn(0, 99) else 0
                                    onProgress(InstallerPushProgress(offer.offerId, "downloading", pct, speed))
                                }
                            }
                            out.flush()
                        }
                    }

                    val elapsed = ((System.currentTimeMillis() - startTs).coerceAtLeast(10L)) / 1000.0
                    val speed = (received / 1048576.0) / elapsed
                    DuoLogger.info(
                        "files",
                        "Downloaded pushed APK $safeName (${String.format(java.util.Locale.US, "%.1f", received / 1048576.0)} MB @ ${String.format(java.util.Locale.US, "%.1f", speed)} MB/s)"
                    )
                    onProgress(InstallerPushProgress(offer.offerId, "launching", 100, speed))

                    DuoSelfUpdateTracker.markPendingSelfUpdate(context, offer.version)
                    withContext(Dispatchers.Main) {
                        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
                        val duoInstallerIntent = Intent(context, com.duo.remote.PackageInstallerActivity::class.java).apply {
                            action = Intent.ACTION_VIEW
                            setDataAndType(uri, "application/vnd.android.package-archive")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            putExtra(com.duo.remote.PackageInstallerActivity.EXTRA_AUTO_INSTALL, true)
                            putExtra(com.duo.remote.PackageInstallerActivity.EXTRA_TARGET_VERSION, offer.version)
                        }
                        runCatching { context.startActivity(duoInstallerIntent) }.onFailure {
                            val fallback = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(uri, "application/vnd.android.package-archive")
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(fallback)
                        }
                    }

                    reportDecisionToSender(offer, true, "done", 100)
                    onProgress(InstallerPushProgress(offer.offerId, "done", 100, speed))
                    return@withContext Result.success(dest)
                }
            } catch (e: Exception) {
                lastErr = e.message ?: "Download error"
            }
        }

        DuoLogger.error("files", "Failed to download pushed APK: $lastErr")
        reportDecisionToSender(offer, true, "error", 0, lastErr)
        onProgress(InstallerPushProgress(offer.offerId, "error", 0, 0.0, lastErr))
        Result.failure(IllegalStateException(lastErr))
    }
}
