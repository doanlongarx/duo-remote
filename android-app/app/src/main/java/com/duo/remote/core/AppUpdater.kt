package com.duo.remote.core

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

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
 * downloading the latest APK with progress, and triggering Android Package Installer.
 */
class AppUpdater(private val context: Context) {
    companion object {
        const val CURRENT_VERSION = "6.11.41"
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
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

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

    suspend fun downloadAndInstallApk(apkUrl: String, onProgress: (Int) -> Unit): Result<File> =
        withContext(Dispatchers.IO) {
            try {
                val updateDir = File(context.cacheDir, "updates").apply { mkdirs() }
                val dest = File(updateDir, "duo-update-latest.apk")
                val req = Request.Builder()
                    .url(apkUrl)
                    .addHeader("User-Agent", "DUO-Android/$CURRENT_VERSION")
                    .get()
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                    val body = resp.body ?: return@withContext Result.failure(IllegalStateException("Empty APK body"))
                    val total = body.contentLength()
                    var readTotal = 0L
                    FileOutputStream(dest).use { out ->
                        body.byteStream().use { ins ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = ins.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                                readTotal += n
                                if (total > 0) onProgress(((readTotal * 100L) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
                onProgress(100)
                withContext(Dispatchers.Main) {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "application/vnd.android.package-archive")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
                Result.success(dest)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun compareSemVer(a: String, b: String): Int {
        val pa = a.split(".").map { it.toIntOrNull() ?: 0 }
        val pb = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0..2) {
            val d = (pa.getOrElse(i) { 0 }) - (pb.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}
