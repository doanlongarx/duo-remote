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
import java.util.Locale
import java.util.zip.CRC32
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

/**
 * Extracts installed Android apps into the optimal package format (APK / APKS / XAPK / APKM)
 * and natively installs received APK, APKS, XAPK, APKM bundles (plus inspects AAB bundles).
 */
object AppPackageManager {
    private val iconPngCache = object : LruCache<String, ByteArray>(256) {}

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
     * Installs any supported Android app package directly on the receiving device:
     * - APK: PackageInstaller.Session (or ACTION_VIEW fallback)
     * - APKS / XAPK / APKM: Unpacks splits (+ OBB for XAPK), filters compatible CPU ABI, commits single PackageInstaller.Session
     * - AAB: Inspects archive and explains clearly that unsigned Play Store bundles cannot be installed directly on Android
     */
    fun installPackageUri(context: Context, uri: Uri, fileName: String): String {
        return installPackageUriForQueue(context, uri, fileName).second
    }

    /**
     * Same as [installPackageUri], but returns `first = true` strictly when a PackageInstaller.Session
     * was committed and a result callback will arrive in [AppInstallReceiver].
     */
    fun installPackageUriForQueue(context: Context, uri: Uri, fileName: String): Pair<Boolean, String> {
        val format = AppPackageClassifier.detectFormatByFileName(fileName)
            ?: return false to "Không nhận diện được định dạng gói cài đặt: $fileName"

        if (format == AppPackageFormat.AAB) {
            val summary = inspectZipSummary(context, uri)
            DuoLogger.info("files", "Inspected AAB bundle: $fileName", summary)
            return false to "Tệp .AAB là gói nhà phát triển (Android App Bundle) chưa ký để nộp Google Play, Android không cài trực tiếp được ($summary). Hãy chuyển sang .APK / .APKS / .XAPK / .APKM để cài."
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            runCatching {
                val permIntent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
            }
            return false to "Cần cấp quyền 'Cài đặt ứng dụng không xác định' cho DUO trước khi cài $fileName"
        }

        if (format == AppPackageFormat.APK) {
            return runCatching {
                installSingleApkViaSession(context, uri, fileName)
                true to "Đang mở trình cài đặt gói APK: $fileName"
            }.getOrElse { err ->
                DuoLogger.warn("files", "PackageInstaller single APK fallback to ACTION_VIEW: ${err.message}")
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(viewIntent)
                false to "Đang mở cài đặt APK: $fileName"
            }
        }

        // Split bundle: APKS / XAPK / APKM
        val msg = installSplitBundleViaSession(context, uri, fileName, format)
        val committed = msg.startsWith("Đang cài đặt gói ")
        return committed to msg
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
                return "Tệp này là gói AAB (Android App Bundle) chưa tách APK, không thể cài trực tiếp trên Android."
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
