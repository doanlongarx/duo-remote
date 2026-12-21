package com.duo.remote.core

import java.util.Locale

enum class AppPackageFormat(val ext: String, val label: String) {
    AUTO("auto", "Tự động"),
    APK("apk", "APK"),
    APKS("apks", "APKS"),
    XAPK("xapk", "XAPK"),
    APKM("apkm", "APKM"),
    AAB("aab", "AAB");

    companion object {
        fun fromExt(raw: String?): AppPackageFormat? {
            val clean = raw?.trim()?.removePrefix(".")?.lowercase(Locale.ROOT) ?: return null
            return when (clean) {
                "apk" -> APK
                "apks" -> APKS
                "xapk" -> XAPK
                "apkm" -> APKM
                "aab" -> AAB
                "auto" -> AUTO
                else -> null
            }
        }
    }
}

data class ArchiveClassification(
    val apkEntries: List<String>,
    val obbEntries: List<String>,
    val hasXapkManifest: Boolean,
    val hasApkmInfo: Boolean,
    val isAabBundle: Boolean
)

/**
 * Pure Kotlin classifier for Android App Package formats (APK, AAB, APKS, XAPK, APKM).
 * Zero Android framework imports so JUnit tests execute directly on JVM.
 */
object AppPackageClassifier {

    private val KNOWN_ABI_TOKENS = mapOf(
        "arm64_v8a" to "arm64-v8a",
        "arm64-v8a" to "arm64-v8a",
        "armeabi_v7a" to "armeabi-v7a",
        "armeabi-v7a" to "armeabi-v7a",
        "armeabi" to "armeabi",
        "x86_64" to "x86_64",
        "x86-64" to "x86_64",
        "x86" to "x86"
    )

    fun recommendFormat(hasSplits: Boolean, hasObb: Boolean): AppPackageFormat {
        return when {
            hasObb -> AppPackageFormat.XAPK
            hasSplits -> AppPackageFormat.APKS
            else -> AppPackageFormat.APK
        }
    }

    fun detectFormatByFileName(fileName: String): AppPackageFormat? {
        val ext = fileName.substringAfterLast('.', "")
        if (ext == fileName || ext.isBlank()) return null
        val fmt = AppPackageFormat.fromExt(ext)
        return if (fmt == AppPackageFormat.AUTO) null else fmt
    }

    fun isAppPackageFileName(fileName: String): Boolean = detectFormatByFileName(fileName) != null

    fun classifyArchiveEntries(entryNames: List<String>): ArchiveClassification {
        val apks = mutableListOf<String>()
        val obbs = mutableListOf<String>()
        var hasXapkManifest = false
        var hasApkmInfo = false
        var hasBundleConfig = false
        var hasBaseManifestPb = false

        for (raw in entryNames) {
            val norm = raw.replace('\\', '/').trimStart('/')
            if (norm.isBlank() || norm.endsWith("/") || norm.startsWith("__MACOSX/")) continue
            val lower = norm.lowercase(Locale.ROOT)
            val baseName = lower.substringAfterLast('/')
            when {
                lower.endsWith(".apk") -> apks.add(norm)
                lower.endsWith(".obb") -> obbs.add(norm)
                baseName == "manifest.json" -> hasXapkManifest = true
                baseName == "info.json" -> hasApkmInfo = true
                baseName == "bundleconfig.pb" -> hasBundleConfig = true
                lower == "base/manifest/androidmanifest.xml" -> hasBaseManifestPb = true
            }
        }

        return ArchiveClassification(
            apkEntries = apks,
            obbEntries = obbs,
            hasXapkManifest = hasXapkManifest,
            hasApkmInfo = hasApkmInfo,
            isAabBundle = hasBundleConfig || (hasBaseManifestPb && apks.isEmpty())
        )
    }

    /**
     * Detects if a split APK filename targets a specific CPU ABI (e.g. split_config.arm64_v8a.apk).
     * Returns canonical ABI string (e.g. "arm64-v8a") or null if architecture-independent.
     */
    fun extractAbiFromSplitName(entryName: String): String? {
        val base = entryName.replace('\\', '/').substringAfterLast('/').lowercase(Locale.ROOT)
        if (!base.endsWith(".apk")) return null
        // Check longer tokens first (arm64_v8a / x86_64 before x86)
        val ordered = listOf("arm64_v8a", "arm64-v8a", "armeabi_v7a", "armeabi-v7a", "x86_64", "x86-64", "armeabi", "x86")
        for (tok in ordered) {
            val regex = Regex("""(^|[._\-])${Regex.escape(tok)}([._\-]|$)""")
            if (regex.containsMatchIn(base.removeSuffix(".apk"))) {
                return KNOWN_ABI_TOKENS[tok]
            }
        }
        return null
    }

    /**
     * Filters split APKs inside an APKS/XAPK/APKM bundle so only base.apk, architecture-neutral splits
     * (DPI, language, dynamic features), and the best matching CPU ABI split for this device are installed.
     */
    fun filterCompatibleSplitApks(apkEntryNames: List<String>, deviceAbis: List<String>): List<String> {
        if (apkEntryNames.size <= 1) return apkEntryNames
        val abiEntries = mutableListOf<Pair<String, String>>()
        val neutralEntries = mutableListOf<String>()

        for (entry in apkEntryNames) {
            val abi = extractAbiFromSplitName(entry)
            if (abi == null) neutralEntries.add(entry)
            else abiEntries.add(entry to abi)
        }

        if (abiEntries.isEmpty() || deviceAbis.isEmpty()) {
            return apkEntryNames
        }

        val normalizedDeviceAbis = deviceAbis.map { it.lowercase(Locale.ROOT) }
        val preferredAbi = normalizedDeviceAbis.firstOrNull { dAbi ->
            abiEntries.any { it.second.equals(dAbi, ignoreCase = true) }
        }

        val selectedAbiEntries = if (preferredAbi != null) {
            abiEntries.filter { it.second.equals(preferredAbi, ignoreCase = true) }.map { it.first }
        } else {
            // Fallback: keep all if none matched known tokens
            abiEntries.map { it.first }
        }

        // Put base.apk first so PackageInstaller always sees base manifest cleanly
        val combined = (neutralEntries + selectedAbiEntries).distinct()
        return combined.sortedBy { name ->
            val b = name.replace('\\', '/').substringAfterLast('/').lowercase(Locale.ROOT)
            when {
                b == "base.apk" || b == "base-master.apk" -> 0
                !b.startsWith("split_") && !b.startsWith("config.") -> 1
                else -> 2
            }
        }
    }

    fun sanitizeAppFileName(raw: String): String {
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\s]+"""), "_")
            .trim('_', '.', ' ')
        return cleaned.ifBlank { "duo_app" }.take(64)
    }
}
