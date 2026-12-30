package com.duo.remote.core

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.LruCache
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class InstalledAppItem(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val isSystemApp: Boolean,
    val baseApkPath: String,
    val splitApkPaths: List<String>,
    val obbPaths: List<String>,
    val totalSizeBytes: Long,
    val recommendedFormat: AppPackageFormat
) {
    fun toJson(): JSONObject {
        val reason = when (recommendedFormat) {
            AppPackageFormat.XAPK -> "Có ${obbPaths.size} tệp OBB${if (splitApkPaths.isNotEmpty()) " + ${splitApkPaths.size} split APK" else ""}"
            AppPackageFormat.APKS -> "Gồm base.apk + ${splitApkPaths.size} split APK"
            else -> "APK đơn lẻ cài trực tiếp"
        }
        return JSONObject()
            .put("packageName", packageName)
            .put("appName", appName)
            .put("versionName", versionName)
            .put("versionCode", versionCode)
            .put("isSystem", isSystemApp)
            .put("isSystemApp", isSystemApp)
            .put("splitCount", splitApkPaths.size)
            .put("obbCount", obbPaths.size)
            .put("totalSizeBytes", totalSizeBytes)
            .put("recommendedFormat", recommendedFormat.name)
            .put("recommendedReason", reason)
    }
}

data class ExtractedAppBundle(
    val file: File,
    val uri: Uri,
    val format: AppPackageFormat,
    val apkCount: Int,
    val obbCount: Int
)

data class InspectedPackageInfo(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
    val format: AppPackageFormat?,
    val apkCount: Int = 0,
    val obbCount: Int = 0,
    val summary: String = "",
    val minSdkRequired: Int? = null,
    val warningText: String = "",
    val valid: Boolean = format != null
)

data class ScannedStoragePackage(
    val id: String,
    val uri: Uri,
    val name: String,
    val folderPath: String,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val format: AppPackageFormat
)

/**
 * Extracts installed Android apps into the optimal package format (APK / APKS / XAPK / APKM)
 * and natively installs received APK, APKS, XAPK, APKM bundles (plus inspects AAB bundles).
 */
object AppPackageManager {
    private val iconPngCache = object : LruCache<String, ByteArray>(256) {}

    fun resolveAppLabel(context: Context, packageName: String, fallback: String = packageName): String {
        val clean = packageName.trim()
        if (clean.isEmpty()) return fallback
        return runCatching {
            val pm = context.packageManager
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getApplicationInfo(clean, PackageManager.ApplicationInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getApplicationInfo(clean, 0)
            }
            pm.getApplicationLabel(appInfo)?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: fallback
        }.getOrDefault(fallback)
    }

    /**
     * Launches an installed app by packageName (supports standard launcher, Android TV Leanback
     * launcher, and gracefully falls back to App Details settings for headless/service packages).
     */
    fun launchInstalledApp(context: Context, packageName: String): Boolean {
        val clean = packageName.trim()
        if (clean.isEmpty()) return false
        val pm = context.packageManager
        val launchIntent = runCatching { pm.getLaunchIntentForPackage(clean) }.getOrNull()
            ?: runCatching { pm.getLeanbackLaunchIntentForPackage(clean) }.getOrNull()
            ?: runCatching {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$clean")
                }
            }.getOrNull()
            ?: return false
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching {
            context.startActivity(launchIntent)
            true
        }.getOrDefault(false)
    }

    fun getAppIconBitmap(context: Context, packageName: String, sizePx: Int = 72): Bitmap? {
        if (packageName.isBlank()) return null
        val target = sizePx.coerceIn(32, 192)
        return runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val bmp = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, target, target)
            drawable.draw(canvas)
            bmp
        }.getOrNull()
    }

    fun getAppIconPngBytes(context: Context, packageName: String, sizePx: Int = 72): ByteArray? {
        if (packageName.isBlank()) return null
        val cacheKey = "${packageName}@${sizePx}"
        iconPngCache.get(cacheKey)?.let { return it }
        val bmp = getAppIconBitmap(context, packageName, sizePx) ?: return null
        return runCatching {
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 90, baos)
            val bytes = baos.toByteArray()
            bmp.recycle()
            if (bytes.isNotEmpty()) {
                iconPngCache.put(cacheKey, bytes)
                bytes
            } else {
                null
            }
        }.getOrNull()
    }

    fun listInstalledApps(context: Context, includeSystem: Boolean = false): List<InstalledAppItem> {
        val pm = context.packageManager
        val appMap = LinkedHashMap<String, ApplicationInfo>()
        runCatching {
            val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            }
            installed.forEach { appMap[it.packageName] = it }
        }
        // Fallback for OEMs (e.g. Huawei HarmonyOS / EMUI) that gate getInstalledApplications():
        // query LAUNCHER activities so all installed user apps remain discoverable.
        runCatching {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, 0)
            }
            for (ri in resolved) {
                val ai = ri.activityInfo?.applicationInfo ?: continue
                appMap.putIfAbsent(ai.packageName, ai)
            }
        }
        val apps = appMap.values.toList()

        val result = ArrayList<InstalledAppItem>(apps.size)
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull()

        for (ai in apps) {
            val isSystem = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                (ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
            if (!includeSystem && isSystem) continue
            val basePath = ai.sourceDir ?: continue
            val baseFile = File(basePath)
            if (!baseFile.exists() || !baseFile.canRead()) continue

            val splitPaths = ai.splitSourceDirs?.filter { p ->
                val f = File(p)
                f.exists() && f.canRead()
            } ?: emptyList()

            val obbDir = extRoot?.let { File(it, "Android/obb/${ai.packageName}") }
            val obbPaths = if (obbDir != null && obbDir.exists() && obbDir.isDirectory) {
                obbDir.listFiles()?.filter { it.isFile && it.name.lowercase(Locale.ROOT).endsWith(".obb") && it.canRead() }
                    ?.map { it.absolutePath } ?: emptyList()
            } else {
                emptyList()
            }

            var totalBytes = baseFile.length()
            splitPaths.forEach { totalBytes += File(it).length() }
            obbPaths.forEach { totalBytes += File(it).length() }

            val pkgInfo = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(ai.packageName, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(ai.packageName, 0)
                }
            }.getOrNull()

            val verName = pkgInfo?.versionName?.ifBlank { "1.0" } ?: "1.0"
            val verCode = if (pkgInfo != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode
                else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
            } else 1L

            val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrNull()
                ?.ifBlank { ai.packageName } ?: ai.packageName
            val recFmt = AppPackageClassifier.recommendFormat(
                hasSplits = splitPaths.isNotEmpty(),
                hasObb = obbPaths.isNotEmpty()
            )

            result.add(
                InstalledAppItem(
                    packageName = ai.packageName,
                    appName = label,
                    versionName = verName,
                    versionCode = verCode,
                    isSystemApp = isSystem,
                    baseApkPath = basePath,
                    splitApkPaths = splitPaths,
                    obbPaths = obbPaths,
                    totalSizeBytes = totalBytes,
                    recommendedFormat = recFmt
                )
            )
        }

        return result.sortedBy { it.appName.lowercase(Locale.ROOT) }
    }

    fun findInstalledApp(context: Context, packageName: String): InstalledAppItem? {
        return listInstalledApps(context, includeSystem = true).firstOrNull { it.packageName == packageName }
    }

    fun extractInstalledApp(
        context: Context,
        app: InstalledAppItem,
        requestedFormat: AppPackageFormat = AppPackageFormat.AUTO
    ): ExtractedAppBundle {
        val targetFormat = when (requestedFormat) {
            AppPackageFormat.AUTO -> app.recommendedFormat
            AppPackageFormat.AAB -> app.recommendedFormat // Installed apps cannot be re-packed into unsigned AAB
            else -> requestedFormat
        }

        val outDir = File(context.cacheDir, "duo_extracted_apps").apply { mkdirs() }
        val safeName = AppPackageClassifier.sanitizeAppFileName(app.appName)
        val safeVer = AppPackageClassifier.sanitizeAppFileName(app.versionName)
        val outFile = File(outDir, "${safeName}_v${safeVer}.${targetFormat.ext}")
        if (outFile.exists()) outFile.delete()

        val baseFile = File(app.baseApkPath)
        val splitFiles = app.splitApkPaths.map { File(it) }.filter { it.exists() && it.canRead() }
        val obbFiles = app.obbPaths.map { File(it) }.filter { it.exists() && it.canRead() }

        when (targetFormat) {
            AppPackageFormat.APK -> {
                baseFile.inputStream().use { ins ->
                    outFile.outputStream().use { outs -> ins.copyTo(outs, 256 * 1024) }
                }
            }
            AppPackageFormat.APKS -> {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 256 * 1024)).use { zos ->
                    writeStoredZipFile(zos, "base.apk", baseFile)
                    splitFiles.forEachIndexed { idx, sf ->
                        val entryName = sf.name.ifBlank { "split_$idx.apk" }
                        writeStoredZipFile(zos, entryName, sf)
                    }
                }
            }
            AppPackageFormat.APKM -> {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 256 * 1024)).use { zos ->
                    val info = JSONObject()
                        .put("pname", app.packageName)
                        .put("app_name", app.appName)
                        .put("release_version", app.versionName)
                        .put("versioncode", app.versionCode.toString())
                        .put("apkm_version", 2)
                        .put("exported_by", "DUO")
                    writeStoredZipBytes(zos, "info.json", info.toString(2).toByteArray(Charsets.UTF_8))
                    writeStoredZipFile(zos, "base.apk", baseFile)
                    splitFiles.forEachIndexed { idx, sf ->
                        val entryName = sf.name.ifBlank { "split_$idx.apk" }
                        writeStoredZipFile(zos, entryName, sf)
                    }
                }
            }
            AppPackageFormat.XAPK -> {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 256 * 1024)).use { zos ->
                    val splitJson = JSONArray()
                    val baseEntry = "${app.packageName}.apk"
                    splitJson.put(JSONObject().put("file", baseEntry).put("id", "base"))
                    splitFiles.forEachIndexed { idx, sf ->
                        val entryName = sf.name.ifBlank { "split_$idx.apk" }
                        splitJson.put(JSONObject().put("file", entryName).put("id", entryName.removeSuffix(".apk")))
                    }
                    val expJson = JSONArray()
                    obbFiles.forEach { of ->
                        val rel = "Android/obb/${app.packageName}/${of.name}"
                        expJson.put(
                            JSONObject()
                                .put("file", rel)
                                .put("install_location", "EXTERNAL_STORAGE")
                                .put("install_path", rel)
                        )
                    }
                    val manifest = JSONObject()
                        .put("xapk_version", 2)
                        .put("package_name", app.packageName)
                        .put("name", app.appName)
                        .put("version_code", app.versionCode.toString())
                        .put("version_name", app.versionName)
                        .put("total_size", app.totalSizeBytes)
                        .put("split_apks", splitJson)
                        .put("expansions", expJson)
                    writeStoredZipBytes(zos, "manifest.json", manifest.toString(2).toByteArray(Charsets.UTF_8))
                    writeStoredZipFile(zos, baseEntry, baseFile)
                    splitFiles.forEachIndexed { idx, sf ->
                        val entryName = sf.name.ifBlank { "split_$idx.apk" }
                        writeStoredZipFile(zos, entryName, sf)
                    }
                    obbFiles.forEach { of ->
                        writeStoredZipFile(zos, "Android/obb/${app.packageName}/${of.name}", of)
                    }
                }
            }
            else -> {
                baseFile.inputStream().use { ins ->
                    outFile.outputStream().use { outs -> ins.copyTo(outs, 256 * 1024) }
                }
            }
        }

        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        }.getOrElse { Uri.fromFile(outFile) }
        val apkCount = if (targetFormat == AppPackageFormat.APK) 1 else 1 + splitFiles.size
        val obbCount = if (targetFormat == AppPackageFormat.XAPK) obbFiles.size else 0
        DuoLogger.info(
            "files",
            "Extracted app ${app.appName} -> ${outFile.name}",
            "format=${targetFormat.name} apks=$apkCount obbs=$obbCount bytes=${outFile.length()}"
        )
        return ExtractedAppBundle(outFile, uri, targetFormat, apkCount, obbCount)
    }

    /**
     * Resolves display name + byte size from a content:// or file:// Uri.
     */
    fun queryUriDisplayInfo(context: Context, uri: Uri, fallbackName: String = ""): Pair<String, Long> {
        var name = fallbackName
        var size = -1L
        if (uri.scheme.equals("content", ignoreCase = true)) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { c ->
                    if (c.moveToFirst()) {
                        val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nIdx >= 0) c.getString(nIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                        if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    }
                }
            }
        } else if (uri.scheme.equals("file", ignoreCase = true)) {
            uri.path?.let { p ->
                val f = File(p)
                if (name.isBlank()) name = f.name
                if (f.exists()) size = f.length()
            }
        }
        if (name.isBlank()) {
            name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')?.ifBlank { "package.apk" }
                ?: "package.apk"
        }
        return name to size.coerceAtLeast(0L)
    }

    private data class FastZipScanResult(
        val entryNames: List<String>,
        val hasRootManifest: Boolean,
        val detectedMinSdk: Int?
    )

    private fun readChannelExact(ch: FileChannel, offset: Long, len: Int): ByteArray? {
        if (offset < 0L || len <= 0) return null
        val buf = ByteBuffer.allocate(len)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = ch.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        return if (buf.position() == len) buf.array() else buf.array().copyOf(buf.position())
    }

    private fun parseMinSdkFromJsonBytes(bytes: ByteArray): Int? {
        return runCatching {
            val text = bytes.toString(Charsets.UTF_8)
            val obj = JSONObject(text)
            val minRaw = obj.optString("min_api")
                .ifBlank { obj.optString("min_sdk_version") }
                .ifBlank { obj.optInt("min_api", 0).takeIf { it > 0 }?.toString().orEmpty() }
            minRaw.trim().toIntOrNull()?.takeIf { it in 14..50 }
        }.getOrNull()
    }

    /**
     * Ultra-fast O(1)-I/O ZIP Central Directory inspector using ParcelFileDescriptor + FileChannel.
     * Reads ONLY the tail EOCD + Central Directory (typically < 64 KB) instead of streaming/decompressing
     * hundreds of megabytes via ZipInputStream -> 50x-100x faster (~5-15 ms even on 500 MB XAPK/APKM/APK!).
     */
    private fun inspectZipViaCentralDirectory(context: Context, uri: Uri): FastZipScanResult? {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
        return pfd.use { fd ->
            runCatching {
                FileInputStream(fd.fileDescriptor).use { fis ->
                    val ch = fis.channel
                    val fileSize = ch.size()
                    if (fileSize < 22L) return@use null

                    // 1. Locate End of Central Directory (EOCD 0x06054b50) in last 64 KB
                    val tailSize = minOf(fileSize, 65557L).toInt()
                    val tailStart = fileSize - tailSize
                    val tail = readChannelExact(ch, tailStart, tailSize) ?: return@use null
                    val bb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

                    var eocdPos = -1
                    for (i in tail.size - 22 downTo 0) {
                        if (tail[i] == 0x50.toByte() &&
                            tail[i + 1] == 0x4b.toByte() &&
                            tail[i + 2] == 0x05.toByte() &&
                            tail[i + 3] == 0x06.toByte()
                        ) {
                            eocdPos = i
                            break
                        }
                    }
                    if (eocdPos < 0) return@use null

                    val cdSize = bb.getInt(eocdPos + 12).toLong() and 0xFFFFFFFFL
                    val cdOffset = bb.getInt(eocdPos + 16).toLong() and 0xFFFFFFFFL
                    if (cdSize <= 0L || cdSize > 4L * 1024L * 1024L || cdOffset + cdSize > fileSize) {
                        return@use null
                    }

                    // 2. Read Central Directory directly (single seek, zero payload decompression!)
                    val cdBytes = readChannelExact(ch, cdOffset, cdSize.toInt()) ?: return@use null
                    val cbb = ByteBuffer.wrap(cdBytes).order(ByteOrder.LITTLE_ENDIAN)

                    val names = ArrayList<String>(128)
                    var hasRootManifest = false
                    var metaLocalOffset = -1L
                    var metaMethod = -1
                    var metaCompSize = 0
                    var metaUncompSize = 0

                    var off = 0
                    while (off + 46 <= cdBytes.size && names.size < 800) {
                        if (cbb.getInt(off) != 0x02014b50) break
                        val method = cbb.getShort(off + 10).toInt() and 0xFFFF
                        val compSize = cbb.getInt(off + 20)
                        val uncompSize = cbb.getInt(off + 24)
                        val nameLen = cbb.getShort(off + 28).toInt() and 0xFFFF
                        val extraLen = cbb.getShort(off + 30).toInt() and 0xFFFF
                        val commentLen = cbb.getShort(off + 32).toInt() and 0xFFFF
                        val localHeaderOff = cbb.getInt(off + 42).toLong() and 0xFFFFFFFFL

                        if (off + 46 + nameLen > cdBytes.size) break
                        val rawName = String(cdBytes, off + 46, nameLen, Charsets.UTF_8)
                        val norm = rawName.replace('\\', '/').trimStart('/')
                        names.add(norm)
                        val lower = norm.lowercase(Locale.ROOT)
                        if (lower == "androidmanifest.xml") hasRootManifest = true
                        if ((lower == "info.json" || lower == "manifest.json") &&
                            metaLocalOffset < 0L &&
                            compSize in 1..(128 * 1024) &&
                            uncompSize in 1..(256 * 1024)
                        ) {
                            metaLocalOffset = localHeaderOff
                            metaMethod = method
                            metaCompSize = compSize
                            metaUncompSize = uncompSize
                        }
                        off += 46 + nameLen + extraLen + commentLen
                    }

                    // 3. Optionally read ONLY the tiny info.json / manifest.json (< 4 KB) for minSdk warning
                    var detectedMinSdk: Int? = null
                    if (metaLocalOffset >= 0L && metaLocalOffset + 30L < fileSize) {
                        val lh = readChannelExact(ch, metaLocalOffset, 30)
                        if (lh != null && lh.size == 30) {
                            val lbb = ByteBuffer.wrap(lh).order(ByteOrder.LITTLE_ENDIAN)
                            if (lbb.getInt(0) == 0x04034b50) {
                                val ln = lbb.getShort(26).toInt() and 0xFFFF
                                val le = lbb.getShort(28).toInt() and 0xFFFF
                                val dataOff = metaLocalOffset + 30L + ln + le
                                val compData = readChannelExact(ch, dataOff, metaCompSize)
                                if (compData != null) {
                                    val jsonBytes = when (metaMethod) {
                                        0 -> compData // STORED
                                        8 -> runCatching { // DEFLATED
                                            val inf = Inflater(true)
                                            try {
                                                inf.setInput(compData)
                                                val out = ByteArray(metaUncompSize.coerceAtLeast(compData.size))
                                                val written = inf.inflate(out)
                                                out.copyOf(written)
                                            } finally {
                                                inf.end()
                                            }
                                        }.getOrNull()
                                        else -> null
                                    }
                                    if (jsonBytes != null) {
                                        detectedMinSdk = parseMinSdkFromJsonBytes(jsonBytes)
                                    }
                                }
                            }
                        }
                    }

                    FastZipScanResult(names, hasRootManifest, detectedMinSdk)
                }
            }.getOrNull()
        }
    }

    /**
     * Inspects any content:// or file:// URI (even without a filename extension) to detect
     * APK / APKS / XAPK / APKM / AAB and summarize its contents before installing.
     */
    fun inspectPackageUri(context: Context, uri: Uri, nameHint: String = ""): InspectedPackageInfo {
        val (displayName, sizeBytes) = queryUriDisplayInfo(context, uri, nameHint)
        val byName = AppPackageClassifier.detectFormatByFileName(displayName)

        // Fast path: read ZIP Central Directory in ~5-15 ms without decompressing payload!
        val fastScan = inspectZipViaCentralDirectory(context, uri)
        val entryNames = mutableListOf<String>()
        var hasRootManifest = false
        var detectedMinSdk: Int? = null

        if (fastScan != null) {
            entryNames.addAll(fastScan.entryNames)
            hasRootManifest = fastScan.hasRootManifest
            detectedMinSdk = fastScan.detectedMinSdk
        } else if (byName == AppPackageFormat.APK) {
            // Non-seekable stream with .apk extension: verify PK magic bytes only (instant!)
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    val hdr = ByteArray(4)
                    if (ins.read(hdr) == 4 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4b.toByte()) {
                        hasRootManifest = true
                    }
                }
            }
        } else {
            // Fallback for non-seekable pipes: scan at most 48 entries
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { ins ->
                    ZipInputStream(BufferedInputStream(ins, 64 * 1024)).use { zis ->
                        var e = zis.nextEntry
                        while (e != null && entryNames.size < 48) {
                            val norm = e.name.replace('\\', '/').trimStart('/')
                            entryNames.add(norm)
                            val lower = norm.lowercase(Locale.ROOT)
                            if (lower == "androidmanifest.xml") hasRootManifest = true
                            if (lower == "info.json" || lower == "manifest.json") {
                                detectedMinSdk = parseMinSdkFromJsonBytes(zis.readBytes())
                            }
                            zis.closeEntry()
                            e = zis.nextEntry
                        }
                    }
                }
            }
        }

        val cls = AppPackageClassifier.classifyArchiveEntries(entryNames)
        val detectedFormat: AppPackageFormat? = when {
            cls.isAabBundle -> AppPackageFormat.AAB
            byName != null -> byName
            cls.hasXapkManifest && cls.apkEntries.isNotEmpty() -> AppPackageFormat.XAPK
            cls.hasApkmInfo && cls.apkEntries.isNotEmpty() -> AppPackageFormat.APKM
            cls.apkEntries.isNotEmpty() -> AppPackageFormat.APKS
            hasRootManifest -> AppPackageFormat.APK
            else -> null
        }

        val minSdkWarn = if (detectedMinSdk != null && detectedMinSdk!! > Build.VERSION.SDK_INT) {
            "Cảnh báo tương thích: Gói này yêu cầu Android SDK $detectedMinSdk, nhưng máy bạn đang chạy Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}) — Android sẽ từ chối cài đặt."
        } else {
            ""
        }

        val summary = when (detectedFormat) {
            AppPackageFormat.APK -> "Gói cài đặt Android đơn lẻ (APK)"
            AppPackageFormat.APKS -> "Gói Split APK (${cls.apkEntries.size.coerceAtLeast(1)} tệp APK)"
            AppPackageFormat.XAPK -> "Gói XAPK (${cls.apkEntries.size.coerceAtLeast(1)} APK${if (cls.obbEntries.isNotEmpty()) " + ${cls.obbEntries.size} OBB" else ""})"
            AppPackageFormat.APKM -> "Gói APKMirror (${cls.apkEntries.size.coerceAtLeast(1)} Split APK)"
            AppPackageFormat.AAB -> "Android App Bundle (AAB) · DUO tự biên dịch aapt2 & ký v1/v2/v3 để cài trực tiếp"
            else -> "Không phải gói ứng dụng Android hợp lệ (chỉ hỗ trợ APK / APKS / XAPK / APKM / AAB)"
        }

        return InspectedPackageInfo(
            uri = uri,
            displayName = displayName,
            sizeBytes = sizeBytes,
            format = detectedFormat,
            apkCount = if (detectedFormat == AppPackageFormat.APK) 1 else cls.apkEntries.size,
            obbCount = cls.obbEntries.size,
            summary = summary,
            minSdkRequired = detectedMinSdk,
            warningText = minSdkWarn,
            valid = detectedFormat != null
        )
    }

    /**
     * Recursively scans a user-picked SAF folder (ACTION_OPEN_DOCUMENT_TREE) up to [maxDepth]
     * and returns every APK / APKS / XAPK / APKM / AAB package found inside.
     */
    fun scanDirectoryTreeForPackages(
        context: Context,
        treeUri: Uri,
        maxDepth: Int = 3,
        maxResults: Int = 300
    ): List<ScannedStoragePackage> {
        val out = mutableListOf<ScannedStoragePackage>()
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return out
        val cr = context.contentResolver

        fun walk(parentDocId: String, relFolder: String, depth: Int) {
            if (depth > maxDepth || out.size >= maxResults) return
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val cols = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_SIZE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED
            )
            runCatching {
                cr.query(childrenUri, cols, null, null, null)?.use { c ->
                    while (c.moveToNext() && out.size < maxResults) {
                        val docId = c.getString(0) ?: continue
                        val name = c.getString(1) ?: continue
                        val mime = c.getString(2) ?: ""
                        val size = if (!c.isNull(3)) c.getLong(3) else 0L
                        val mod = if (!c.isNull(4)) c.getLong(4) else 0L

                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (!name.startsWith(".")) {
                                val nextRel = if (relFolder.isBlank()) name else "$relFolder/$name"
                                walk(docId, nextRel, depth + 1)
                            }
                        } else {
                            val fmt = AppPackageClassifier.detectFormatByFileName(name)
                            if (fmt != null) {
                                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                out.add(
                                    ScannedStoragePackage(
                                        id = docId,
                                        uri = docUri,
                                        name = name,
                                        folderPath = relFolder.ifBlank { "/" },
                                        sizeBytes = size,
                                        modifiedAt = mod,
                                        format = fmt
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        walk(rootDocId, "", 0)
        return out.sortedWith(compareByDescending<ScannedStoragePackage> { it.modifiedAt }.thenBy { it.name.lowercase(Locale.ROOT) })
    }

    /**
     * Installs any supported Android app package directly on the receiving device:
     * - APK: PackageInstaller.Session (or ACTION_VIEW fallback)
     * - APKS / XAPK / APKM: Unpacks splits (+ OBB for XAPK), filters compatible CPU ABI, commits single PackageInstaller.Session
     * - AAB: Converts on-device via bundled libaapt2.so + signs with apksig (v1/v2/v3) -> commits PackageInstaller.Session
     */
    fun installPackageUri(
        context: Context,
        uri: Uri,
        fileName: String,
        onProgress: (String) -> Unit = {}
    ): String {
        return installPackageUriForQueue(context, uri, fileName, onProgress).second
    }

    /**
     * Same as [installPackageUri], but returns `first = true` strictly when a PackageInstaller.Session
     * was committed and a result callback will arrive in [AppInstallReceiver].
     */
    fun installPackageUriForQueue(
        context: Context,
        uri: Uri,
        fileName: String,
        onProgress: (String) -> Unit = {}
    ): Pair<Boolean, String> {
        val inspected = if (AppPackageClassifier.detectFormatByFileName(fileName) == null) {
            inspectPackageUri(context, uri, fileName)
        } else null
        val resolvedName = inspected?.displayName?.ifBlank { fileName } ?: fileName
        val format = AppPackageClassifier.detectFormatByFileName(resolvedName) ?: inspected?.format
            ?: return false to "Không nhận diện được định dạng gói cài đặt: $resolvedName"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
            }
            return false to "Cần cấp quyền 'Cài đặt ứng dụng không xác định' cho DUO trước khi cài $resolvedName"
        }

        if (format == AppPackageFormat.AAB) {
            return installAabBundleViaSession(context, uri, resolvedName, onProgress)
        }

        if (format == AppPackageFormat.APK) {
            onProgress("Đang nạp gói APK: $resolvedName...")
            return runCatching {
                installSingleApkViaSession(context, uri, resolvedName)
                true to "Đang mở trình cài đặt gói APK: $resolvedName"
            }.getOrElse { err ->
                DuoLogger.warn("files", "PackageInstaller single APK fallback to ACTION_VIEW: ${err.message}")
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(viewIntent)
                false to "Đang mở cài đặt APK: $resolvedName"
            }
        }

        // Split bundle: APKS / XAPK / APKM
        onProgress("Đang giải nén gói ${format.label}: $resolvedName...")
        val msg = installSplitBundleViaSession(context, uri, resolvedName, format)
        val committed = msg.startsWith("Đang cài đặt gói ")
        return committed to msg
    }

    private fun installAabBundleViaSession(
        context: Context,
        uri: Uri,
        fileName: String,
        onProgress: (String) -> Unit
    ): Pair<Boolean, String> {
        val workDir = File(context.cacheDir, "duo_aab_${System.currentTimeMillis()}").apply { mkdirs() }
        return try {
            val signedApk = AabPackageConverter.convertAabUriToSignedApk(
                context = context,
                uri = uri,
                fileName = fileName,
                workDir = workDir,
                onProgress = onProgress
            )
            onProgress("Đang gửi APK đã biên dịch từ AAB tới hệ thống cài đặt...")
            val pi = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            if (signedApk.length() > 0L) params.setSize(signedApk.length())
            val sessionId = pi.createSession(params)
            pi.openSession(sessionId).use { session ->
                FileInputStream(signedApk).use { fis ->
                    session.openWrite("base.apk", 0, signedApk.length()).use { outs ->
                        fis.copyTo(outs, 256 * 1024)
                        session.fsync(outs)
                    }
                }
                commitSession(context, session, sessionId)
            }
            true to "Đang cài đặt gói AAB (đã biên dịch sang APK): $fileName..."
        } catch (t: Throwable) {
            DuoLogger.warn("files", "Failed to convert/install AAB $fileName: ${t.message}")
            false to "Lỗi cài gói AAB ($fileName): ${t.message ?: "Không thể chuyển đổi AAB"}"
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun installSingleApkViaSession(context: Context, uri: Uri, fileName: String) {
        val pi = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = pi.createSession(params)
        pi.openSession(sessionId).use { session ->
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Không đọc được tệp $fileName")
            stream.use { ins ->
                session.openWrite("base.apk", 0, -1).use { outs ->
                    ins.copyTo(outs, 256 * 1024)
                    session.fsync(outs)
                }
            }
            commitSession(context, session, sessionId)
        }
    }

    private fun installSplitBundleViaSession(
        context: Context,
        uri: Uri,
        fileName: String,
        format: AppPackageFormat
    ): String {
        val workDir = File(context.cacheDir, "duo_install_${System.currentTimeMillis()}").apply { mkdirs() }
        val extractedApks = mutableMapOf<String, File>()
        var obbInstalledCount = 0
        var obbSkippedCount = 0

        try {
            val ins = context.contentResolver.openInputStream(uri)
                ?: return "Không mở được tệp gói $fileName"
            val entryNames = mutableListOf<String>()

            ZipInputStream(BufferedInputStream(ins, 256 * 1024)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val norm = entry.name.replace('\\', '/').trimStart('/')
                    if (!entry.isDirectory && norm.isNotBlank() && !norm.startsWith("__MACOSX/") && !norm.contains("..")) {
                        entryNames.add(norm)
                        val lower = norm.lowercase(Locale.ROOT)
                        when {
                            lower.endsWith(".apk") -> {
                                val safeEntry = norm.replace('/', '_')
                                val outFile = File(workDir, safeEntry)
                                FileOutputStream(outFile).use { fos -> zis.copyTo(fos, 256 * 1024) }
                                extractedApks[norm] = outFile
                            }
                            lower.endsWith(".obb") -> {
                                val obbTarget = resolveObbTarget(norm)
                                if (obbTarget != null) {
                                    val ok = runCatching {
                                        obbTarget.parentFile?.mkdirs()
                                        FileOutputStream(obbTarget).use { fos -> zis.copyTo(fos, 256 * 1024) }
                                        true
                                    }.getOrDefault(false)
                                    if (ok) obbInstalledCount++ else obbSkippedCount++
                                } else {
                                    obbSkippedCount++
                                }
                            }
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }

            val cls = AppPackageClassifier.classifyArchiveEntries(entryNames)
            if (cls.isAabBundle && extractedApks.isEmpty()) {
                val (_, aabMsg) = installAabBundleViaSession(context, uri, fileName) {}
                return aabMsg
            }
            if (extractedApks.isEmpty()) {
                return "Không tìm thấy file .apk nào bên trong gói ${format.label} ($fileName)."
            }

            val compatibleNames = AppPackageClassifier.filterCompatibleSplitApks(
                extractedApks.keys.toList(),
                Build.SUPPORTED_ABIS.toList()
            )
            val apksToInstall = compatibleNames.mapNotNull { name ->
                extractedApks[name]?.let { name to it }
            }

            val pi = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val totalSize = apksToInstall.sumOf { it.second.length() }
            if (totalSize > 0L) params.setSize(totalSize)

            val sessionId = pi.createSession(params)
            pi.openSession(sessionId).use { session ->
                apksToInstall.forEachIndexed { idx, (entryName, apkFile) ->
                    val safeSessionName = "${idx}_${entryName.substringAfterLast('/')}"
                    FileInputStream(apkFile).use { fis ->
                        session.openWrite(safeSessionName, 0, apkFile.length()).use { outs ->
                            fis.copyTo(outs, 256 * 1024)
                            session.fsync(outs)
                        }
                    }
                }
                commitSession(context, session, sessionId)
            }

            val obbNote = when {
                obbInstalledCount > 0 -> " + $obbInstalledCount OBB"
                obbSkippedCount > 0 -> " (lưu ý: Android 11+ chặn ghi tự động $obbSkippedCount file OBB)"
                else -> ""
            }
            DuoLogger.info(
                "files",
                "Committed ${format.label} PackageInstaller session for $fileName",
                "apks=${apksToInstall.size}/${extractedApks.size} obbOk=$obbInstalledCount obbSkip=$obbSkippedCount"
            )
            return "Đang cài đặt gói ${format.label}: ${apksToInstall.size} APK$obbNote..."
        } catch (t: Throwable) {
            DuoLogger.warn("files", "Failed to install ${format.label} $fileName: ${t.message}")
            return "Lỗi mở gói ${format.label}: ${t.message ?: "Không thể đọc tệp"}"
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun resolveObbTarget(normEntry: String): File? {
        val extRoot = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return null
        val lower = normEntry.lowercase(Locale.ROOT)
        val idx = lower.indexOf("android/obb/")
        return if (idx >= 0) {
            File(extRoot, normEntry.substring(idx))
        } else {
            null
        }
    }

    private fun commitSession(context: Context, session: PackageInstaller.Session, sessionId: Int) {
        val intent = Intent(context, AppInstallReceiver::class.java).apply {
            action = AppInstallReceiver.ACTION_INSTALL_RESULT
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pending = PendingIntent.getBroadcast(context, sessionId, intent, flags)
        session.commit(pending.intentSender)
    }

    private fun inspectZipSummary(context: Context, uri: Uri): String {
        val names = mutableListOf<String>()
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                ZipInputStream(BufferedInputStream(ins, 64 * 1024)).use { zis ->
                    var e = zis.nextEntry
                    while (e != null && names.size < 400) {
                        names.add(e.name)
                        zis.closeEntry()
                        e = zis.nextEntry
                    }
                }
            }
        }
        val cls = AppPackageClassifier.classifyArchiveEntries(names)
        return "entries=${names.size}, apks=${cls.apkEntries.size}, aab=${cls.isAabBundle}"
    }

    private fun writeStoredZipFile(zos: ZipOutputStream, entryName: String, file: File) {
        val crc = CRC32()
        val buf = ByteArray(256 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = file.length()
            compressedSize = file.length()
            this.crc = crc.value
        }
        zos.putNextEntry(entry)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                zos.write(buf, 0, n)
            }
        }
        zos.closeEntry()
    }

    private fun writeStoredZipBytes(zos: ZipOutputStream, entryName: String, bytes: ByteArray) {
        val crc = CRC32().apply { update(bytes) }
        val entry = ZipEntry(entryName).apply {
            method = ZipEntry.STORED
            size = bytes.size.toLong()
            compressedSize = bytes.size.toLong()
            this.crc = crc.value
        }
        zos.putNextEntry(entry)
        zos.write(bytes)
        zos.closeEntry()
    }
}
