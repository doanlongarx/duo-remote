package com.duo.remote.core

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.content.FileProvider
import com.duo.remote.PackageInstallerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

data class AppUpdateInfo(
    val currentVersion: String,
    val latestVersion: String,
    val updateAvailable: Boolean,
    val releaseName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val htmlUrl: String,
    val error: String? = null
)

/**
 * In-App Online Auto-Updater checking GitHub Releases (doanlongarx/duo-remote),
 * downloading the latest APK with crash-safe HTTP Range resume (never re-downloading
 * from 0% if Wi-Fi/4G drops mid-download!) + strict ZIP/APK verification before install.
 */
class AppUpdater(private val context: Context) {
    companion object {
        const val CURRENT_VERSION = "6.16.6"
        const val GITHUB_REPO = "doanlongarx/duo-remote"

        fun compareSemVer(a: String?, b: String?): Int {
            val pa = (a ?: "").trim().removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
            val pb = (b ?: "").trim().removePrefix("v").removePrefix("V").split(".").map { it.toIntOrNull() ?: 0 }
            for (i in 0..2) {
                val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }

        internal fun isValidApkFile(file: File, expectedSize: Long): Boolean {
            if (!file.exists() || file.length() < 4096L) return false
            if (expectedSize > 0L && file.length() != expectedSize) return false
            return runCatching {
                ZipFile(file).use { zf ->
                    zf.getEntry("AndroidManifest.xml") != null
                }
            }.getOrDefault(false)
        }
    }

    private val _downloadProgressPct = MutableStateFlow(0)
    val downloadProgressPct: StateFlow<Int> = _downloadProgressPct.asStateFlow()

    private val _isDownloading = MutableStateFlow(false)
    val isDownloading: StateFlow<Boolean> = _isDownloading.asStateFlow()

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private fun isNetworkAvailable(): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    private fun assetKeyFromUrl(apkUrl: String): String {
        val raw = apkUrl.substringAfterLast('/').substringBefore('?').ifBlank { "duo-update-latest.apk" }
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    /** Returns persisted download progress percent (0..99) if a resumable partial APK exists for this URL. */
    fun getResumableProgressPct(apkUrl: String): Int {
        if (apkUrl.isBlank()) return 0
        val updateDir = File(context.cacheDir, "updates")
        val assetKey = assetKeyFromUrl(apkUrl)
        val partFile = File(updateDir, "$assetKey.part")
        val meta = ResumableFileHelper.readMeta(File(updateDir, "$assetKey.meta.json")) ?: return 0
        if (meta.optString("url") != apkUrl || !partFile.exists()) return 0
        val expected = meta.optLong("expectedSize", 0L)
        if (expected <= 0L) return 0
        return ((partFile.length() * 100L) / expected).toInt().coerceIn(0, 99)
    }

    suspend fun checkForUpdate(): AppUpdateInfo = withContext(Dispatchers.IO) {
        val fallback = AppUpdateInfo(
            currentVersion = CURRENT_VERSION,
            latestVersion = CURRENT_VERSION,
            updateAvailable = false,
            releaseName = "DUO v$CURRENT_VERSION",
            releaseNotes = "",
            apkDownloadUrl = "",
            htmlUrl = "https://github.com/$GITHUB_REPO/releases"
        )
        try {
            val req = Request.Builder()
                .url("https://api.github.com/repos/$GITHUB_REPO/releases/latest")
                .addHeader("Accept", "application/vnd.github+json")
                .addHeader("User-Agent", "DUO-Android/$CURRENT_VERSION")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext fallback.copy(error = "HTTP ${resp.code}")
                val json = JSONObject(resp.body?.string() ?: "{}")
                val tag = json.optString("tag_name", CURRENT_VERSION)
                val latest = tag.removePrefix("v").removePrefix("V")
                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val a = assets.optJSONObject(i) ?: continue
                        if (a.optString("name").endsWith(".apk", ignoreCase = true)) {
                            apkUrl = a.optString("browser_download_url")
                            break
                        }
                    }
                }
                AppUpdateInfo(
                    currentVersion = CURRENT_VERSION,
                    latestVersion = latest,
                    updateAvailable = compareSemVer(latest, CURRENT_VERSION) > 0,
                    releaseName = json.optString("name", tag),
                    releaseNotes = json.optString("body", ""),
                    apkDownloadUrl = apkUrl,
                    htmlUrl = json.optString("html_url", fallback.htmlUrl)
                )
            }
        } catch (e: Exception) {
            fallback.copy(error = e.message ?: "Update check failed")
        }
    }

    suspend fun downloadAndInstallApk(
        apkUrl: String,
        onProgress: (Int) -> Unit,
        onStatus: ((String) -> Unit)? = null,
        targetVersion: String = ""
    ): Result<File> =
        withContext(Dispatchers.IO) {
            _isDownloading.value = true
            _downloadProgressPct.value = getResumableProgressPct(apkUrl)
            val emitProgress: (Int) -> Unit = { pct ->
                val clamped = pct.coerceIn(0, 100)
                _downloadProgressPct.value = clamped
                onProgress(clamped)
            }
            try {
                val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val assetKey = assetKeyFromUrl(apkUrl)
                val finalApk = File(updateDir, assetKey)
                val partFile = File(updateDir, "$assetKey.part")
                val metaFile = File(updateDir, "$assetKey.meta.json")

                // Clean up stale artifacts from older update URLs so cache never grows unbounded
                updateDir.listFiles()?.forEach { f ->
                    if (!f.name.startsWith(assetKey)) {
                        runCatching { f.delete() }
                    }
                }

                var meta = ResumableFileHelper.readMeta(metaFile)
                if (meta != null && meta.optString("url") != apkUrl) {
                    runCatching { partFile.delete() }
                    runCatching { finalApk.delete() }
                    runCatching { metaFile.delete() }
                    meta = null
                }
                var expectedSize = meta?.optLong("expectedSize", -1L) ?: -1L
                var savedEtag = meta?.optString("etag", "").orEmpty()

                // Fast path: already downloaded & integrity-verified earlier!
                if (finalApk.exists() && isValidApkFile(finalApk, expectedSize)) {
                    emitProgress(100)
                    launchApkInstaller(finalApk, targetVersion)
                    return@withContext Result.success(finalApk)
                }

                // Auto-resuming download loop (handles Wi-Fi/4G drops seamlessly without restarting from 0!)
                val maxAttempts = 20
                var attempt = 0
                var completed = false

                while (!completed && attempt < maxAttempts) {
                    attempt++
                    var resumeOffset = if (partFile.exists()) partFile.length() else 0L
                    if (expectedSize > 0L && resumeOffset > expectedSize) {
                        runCatching { partFile.delete() }
                        resumeOffset = 0L
                    }
                    if (expectedSize > 0L && resumeOffset == expectedSize && isValidApkFile(partFile, expectedSize)) {
                        completed = true
                        break
                    }

                    // Wait for connectivity before issuing Range request
                    if (!isNetworkAvailable()) {
                        val pct = if (expectedSize > 0L) ((resumeOffset * 100L) / expectedSize).toInt().coerceIn(0, 99) else 0
                        onStatus?.invoke("Máº¥t máº¡ng táº¡i $pct% â€” Äang chá» máº¡ng Ä‘á»ƒ táº£i tiáº¿p...")
                        var waitedMs = 0L
                        while (!isNetworkAvailable() && waitedMs < 90_000L) {
                            delay(1500L)
                            waitedMs += 1500L
                        }
                        if (!isNetworkAvailable()) {
                            return@withContext Result.failure(
                                IllegalStateException("Táº¡m dá»«ng táº¡i $pct% (máº¥t máº¡ng) â€” Báº¥m táº£i láº¡i Ä‘á»ƒ táº£i tiáº¿p")
                            )
                        }
                    }

                    try {
                        val reqBuilder = Request.Builder()
                            .url(apkUrl)
                            .addHeader("User-Agent", "DUO-Android/$CURRENT_VERSION")
                            .addHeader("Accept-Encoding", "identity")
                            .get()
                        if (resumeOffset > 0L) {
                            reqBuilder.addHeader("Range", "bytes=$resumeOffset-")
                            if (savedEtag.isNotBlank()) {
                                reqBuilder.addHeader("If-Range", savedEtag)
                            }
                            val pct = if (expectedSize > 0L) ((resumeOffset * 100L) / expectedSize).toInt().coerceIn(0, 99) else 0
                            onStatus?.invoke("Äang táº£i tiáº¿p tá»« $pct%...")
                        }

                        http.newCall(reqBuilder.build()).execute().use { resp ->
                            val code = resp.code
                            if (code == 416) {
                                val parsed = ResumableFileHelper.parseContentRange(resp.header("Content-Range"))
                                val totalFrom416 = parsed?.third ?: -1L
                                if (totalFrom416 > 0L && partFile.length() == totalFrom416 && isValidApkFile(partFile, totalFrom416)) {
                                    expectedSize = totalFrom416
                                    completed = true
                                    return@use
                                }
                                runCatching { partFile.delete() }
                                runCatching { metaFile.delete() }
                                expectedSize = -1L
                                savedEtag = ""
                                return@use
                            }
                            if (!resp.isSuccessful) {
                                throw IOException("HTTP $code")
                            }
                            val body = resp.body ?: throw IOException("Empty APK body")
                            val etag = resp.header("ETag").orEmpty()
                            if (etag.isNotBlank()) savedEtag = etag

                            val append: Boolean
                            var readTotal: Long
                            if (code == 206 && resumeOffset > 0L) {
                                val cr = ResumableFileHelper.parseContentRange(resp.header("Content-Range"))
                                if (cr != null && cr.first == resumeOffset) {
                                    append = true
                                    readTotal = resumeOffset
                                    if (cr.third > 0L) expectedSize = cr.third
                                    else if (body.contentLength() > 0L) expectedSize = resumeOffset + body.contentLength()
                                } else {
                                    // Range start mismatch -> safely restart from byte 0
                                    append = false
                                    readTotal = 0L
                                    expectedSize = body.contentLength()
                                }
                            } else {
                                // Server returned 200 OK -> truncate cleanly, never splice!
                                append = false
                                readTotal = 0L
                                expectedSize = body.contentLength()
                            }

                            ResumableFileHelper.writeMeta(
                                metaFile,
                                JSONObject()
                                    .put("url", apkUrl)
                                    .put("expectedSize", expectedSize)
                                    .put("etag", savedEtag)
                            )

                            if (expectedSize > 0L && readTotal > 0L) {
                                emitProgress(((readTotal * 100L) / expectedSize).toInt().coerceIn(0, 99))
                            }

                            FileOutputStream(partFile, append).use { out ->
                                body.byteStream().use { ins ->
                                    val buf = ByteArray(64 * 1024)
                                    var lastEmitPct = -1
                                    while (true) {
                                        val n = ins.read(buf)
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        readTotal += n
                                        if (expectedSize > 0L) {
                                            val pct = ((readTotal * 100L) / expectedSize).toInt().coerceIn(0, 99)
                                            if (pct != lastEmitPct) {
                                                lastEmitPct = pct
                                                emitProgress(pct)
                                            }
                                        }
                                    }
                                    out.flush()
                                }
                            }

                            if (expectedSize <= 0L || readTotal == expectedSize) {
                                completed = true
                            } else {
                                // Short read (connection dropped early) -> loop & resume from partFile.length()!
                                val pct = ((readTotal * 100L) / expectedSize).toInt().coerceIn(0, 99)
                                onStatus?.invoke("Máº¥t máº¡ng táº¡i $pct% â€” Tá»± táº£i tiáº¿p khi cĂ³ máº¡ng...")
                                delay(2500L)
                            }
                        }
                    } catch (io: IOException) {
                        val saved = if (partFile.exists()) partFile.length() else 0L
                        val pct = if (expectedSize > 0L) ((saved * 100L) / expectedSize).toInt().coerceIn(0, 99) else 0
                        DuoLogger.warn("updater", "Update interrupted at $pct% ($saved/$expectedSize B), will resume: ${io.message}")
                        if (attempt >= maxAttempts) {
                            return@withContext Result.failure(
                                IllegalStateException("Táº¡m dá»«ng táº¡i $pct% (${io.message ?: "máº¥t máº¡ng"}) â€” Báº¥m táº£i láº¡i Ä‘á»ƒ táº£i tiáº¿p")
                            )
                        }
                        onStatus?.invoke("Máº¥t máº¡ng táº¡i $pct% â€” Äang chá» máº¡ng Ä‘á»ƒ táº£i tiáº¿p...")
                        delay((2000L * attempt.coerceAtMost(3)))
                    }
                }

                if (!completed || !isValidApkFile(partFile, expectedSize)) {
                    // Integrity verification failed -> delete corrupt staging file cleanly so next attempt succeeds
                    runCatching { partFile.delete() }
                    runCatching { metaFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException("GĂ³i APK táº£i vá» chÆ°a khá»›p dung lÆ°á»£ng/chá»¯ kĂ½ ZIP â€” vui lĂ²ng báº¥m táº£i láº¡i")
                    )
                }

                if (finalApk.exists()) runCatching { finalApk.delete() }
                if (!partFile.renameTo(finalApk)) {
                    partFile.copyTo(finalApk, overwrite = true)
                    runCatching { partFile.delete() }
                }
                runCatching { metaFile.delete() }
                emitProgress(100)
                launchApkInstaller(finalApk, targetVersion)
                Result.success(finalApk)
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                _isDownloading.value = false
            }
        }

    private suspend fun launchApkInstaller(apkFile: File, targetVersion: String = "") {
        withContext(Dispatchers.IO) {
            DuoSelfUpdateTracker.markPendingSelfUpdate(context, targetVersion)
            com.duo.remote.control.DuoAccessibilityService.prepareCleanUpgradeOnAndroid9(context)
        }
        withContext(Dispatchers.Main) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val duoInstallerIntent = Intent(context, PackageInstallerActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(PackageInstallerActivity.EXTRA_AUTO_INSTALL, true)
                if (targetVersion.isNotBlank()) {
                    putExtra(PackageInstallerActivity.EXTRA_TARGET_VERSION, targetVersion)
                }
            }
            runCatching { context.startActivity(duoInstallerIntent) }.onFailure {
                val fallbackIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(fallbackIntent)
            }
        }
    }
}
