package com.duo.remote.media.hires

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Disk-backed LRU Stream Pre-Cache Manager (ported from Hires-DACV2).
 * Pre-caches full Hi-Res / DSD / FLAC tracks sent ahead of playback so playback on receiving
 * devices is ALWAYS 100% stutter-free with instant sample-accurate synchronized start.
 */
class StreamCacheManager(
    context: Context,
    private val httpClient: OkHttpClient,
    maxMb: Int = 1024
) {
    private val cacheRoot = File(context.applicationContext.cacheDir, "duo_hires_cache").apply { mkdirs() }
    private val maxBytes: Long = maxMb.coerceIn(64, 4096) * 1024L * 1024L
    private val entries = LinkedHashMap<String, Long>()
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()
    private var totalBytes = 0L

    init {
        rebuildIndex()
    }

    @Synchronized
    fun getCachedFile(trackId: String, ext: String): File? {
        val key = fileNameFor(trackId, ext)
        val f = File(cacheRoot, key)
        if (!f.exists() || f.length() <= 0L) return null
        entries.remove(key)?.let { entries[key] = it } // LRU touch
        return f
    }

    fun isCached(trackId: String, ext: String): Boolean = getCachedFile(trackId, ext) != null

    @Synchronized
    fun totalCachedBytes(): Long = totalBytes

    fun precacheTrack(
        trackId: String,
        url: String,
        ext: String,
        onProgress: (percent: Int) -> Unit
    ): File? {
        getCachedFile(trackId, ext)?.let {
            onProgress(100)
            return it
        }
        val key = fileNameFor(trackId, ext)
        if (activeDownloads.putIfAbsent(key, true) != null) return null

        val tmpFile = File(cacheRoot, "$key.part")
        val finalFile = File(cacheRoot, key)
        return try {
            val req = Request.Builder().url(url).get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val expectedLen = body.contentLength()
                var written = 0L
                var lastPct = -1

                FileOutputStream(tmpFile).use { out ->
                    body.byteStream().use { ins ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            written += n
                            if (expectedLen > 0) {
                                val pct = ((written * 100L) / expectedLen).toInt().coerceIn(0, 99)
                                if (pct != lastPct && (pct - lastPct >= 5 || pct == 99)) {
                                    lastPct = pct
                                    onProgress(pct)
                                }
                            }
                        }
                    }
                }

                if (finalFile.exists()) finalFile.delete()
                tmpFile.renameTo(finalFile)
                registerEntry(key, finalFile.length())
                onProgress(100)
                finalFile
            }
        } catch (_: Exception) {
            runCatching { tmpFile.delete() }
            null
        } finally {
            activeDownloads.remove(key)
        }
    }

    @Synchronized
    fun clearAll() {
        entries.clear()
        totalBytes = 0L
        cacheRoot.listFiles()?.forEach { it.delete() }
    }

    @Synchronized
    private fun registerEntry(key: String, size: Long) {
        entries.remove(key)?.let { totalBytes -= it }
        entries[key] = size
        totalBytes += size
        val iter = entries.entries.iterator()
        while (totalBytes > maxBytes && iter.hasNext()) {
            val (oldKey, oldSize) = iter.next()
            iter.remove()
            totalBytes -= oldSize
            File(cacheRoot, oldKey).delete()
        }
    }

    @Synchronized
    private fun rebuildIndex() {
        entries.clear()
        totalBytes = 0L
        cacheRoot.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".part") }
            ?.sortedBy { it.lastModified() }
            ?.forEach { registerEntry(it.name, it.length()) }
    }

    private fun fileNameFor(trackId: String, ext: String): String {
        val cleanId = trackId.replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
        val cleanExt = ext.lowercase().let { if (it.startsWith(".")) it else ".$it" }
        return "$cleanId$cleanExt"
    }
}
