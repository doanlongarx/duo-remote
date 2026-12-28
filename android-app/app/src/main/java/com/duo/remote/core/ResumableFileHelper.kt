package com.duo.remote.core

import android.content.Context
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.util.zip.CRC32

/**
 * Shared helpers for crash-safe, network-resumable file transfers across DUO Android <-> Windows
 * and Android <-> Android.
 *
 * Guarantees:
 * - Deterministic transferId + 64KB CRC32 fingerprint prevents splicing mismatched files.
 * - Staging files live under `cacheDir/duo_transfer_parts/` until 100% complete & byte-verified,
 *   so partial / broken downloads never pollute Downloads/DUO.
 * - Full backwards compatibility with older DUO peers (404 on `/api/files/upload/status` -> offset 0).
 */
object ResumableFileHelper {
    data class UploadStatusResult(
        val offset: Long,
        val complete: Boolean
    )

    data class PendingUploadJob(
        val transferId: String,
        val uri: Uri,
        val fileName: String,
        val fileSize: Long,
        val fingerprint: String,
        val baseUrl: String,
        val useActiveHost: Boolean
    )

    data class PendingDownloadJob(
        val id: String,
        val name: String,
        val size: Long,
        val downloadPath: String,
        val fingerprint: String = ""
    )

    fun sanitizeId(id: String): String =
        id.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "tx_${System.currentTimeMillis()}" }.take(64)

    fun partsDir(context: Context, subdir: String): File =
        File(context.cacheDir, subdir).apply { mkdirs() }

    fun partFile(context: Context, subdir: String, id: String): File =
        File(partsDir(context, subdir), "${sanitizeId(id)}.duo.part")

    fun metaFile(context: Context, subdir: String, id: String): File =
        File(partsDir(context, subdir), "${sanitizeId(id)}.duo.meta")

    fun cleanupPart(context: Context, subdir: String, id: String) {
        runCatching { partFile(context, subdir, id).delete() }
        runCatching { metaFile(context, subdir, id).delete() }
    }

    fun writeMeta(file: File, json: JSONObject) {
        runCatching { file.writeText(json.toString(), Charsets.UTF_8) }
    }

    fun readMeta(file: File): JSONObject? {
        if (!file.exists()) return null
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    /** Fast <1ms fingerprint: `size:crc32(first 64KB)` so identical files resume cleanly and changed files restart from 0. */
    fun computeUriFingerprint(context: Context, uri: Uri, fileSize: Long): String {
        val crc = CRC32()
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                val buf = ByteArray(64 * 1024)
                var rem = buf.size
                while (rem > 0) {
                    val n = ins.read(buf, 0, rem)
                    if (n <= 0) break
                    crc.update(buf, 0, n)
                    rem -= n
                }
            }
        }
        return "$fileSize:${java.lang.Long.toHexString(crc.value)}"
    }

    /** Deterministic 12-char transfer ID for a given file + target so re-sending an interrupted file resumes cleanly! */
    fun deterministicTransferId(fileName: String, fileSize: Long, fingerprint: String, targetKey: String): String {
        val crc = CRC32()
        val raw = "$fileName|$fileSize|$fingerprint|$targetKey".toByteArray(Charsets.UTF_8)
        crc.update(raw)
        val hex1 = java.lang.Long.toHexString(crc.value).padStart(8, '0')
        val hex2 = Integer.toHexString(raw.contentHashCode()).padStart(8, '0').take(4)
        return (hex1 + hex2).take(12)
    }

    /** Reliable skip loop (InputStream.skip may advance fewer bytes than requested on ContentResolver streams). */
    fun skipExact(ins: InputStream, bytesToSkip: Long): Boolean {
        if (bytesToSkip <= 0L) return true
        var remaining = bytesToSkip
        val discard = ByteArray(64 * 1024)
        while (remaining > 0L) {
            val skipped = ins.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val n = ins.read(discard, 0, minOf(discard.size.toLong(), remaining).toInt())
                if (n <= 0) return false
                remaining -= n
            }
        }
        return true
    }

    fun queryUploadOffset(
        http: OkHttpClient,
        baseUrl: String,
        transferId: String,
        fileSize: Long,
        fingerprint: String
    ): UploadStatusResult {
        return runCatching {
            val qId = URLEncoder.encode(transferId, "UTF-8")
            val qFp = URLEncoder.encode(fingerprint, "UTF-8")
            val req = Request.Builder()
                .url("$baseUrl/api/files/upload/status?id=$qId&size=$fileSize&fp=$qFp")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching UploadStatusResult(0L, false)
                val obj = JSONObject(resp.body?.string() ?: "{}")
                val off = obj.optLong("offset", 0L).coerceIn(0L, fileSize.coerceAtLeast(0L))
                val complete = obj.optBoolean("complete", false)
                UploadStatusResult(off, complete)
            }
        }.getOrDefault(UploadStatusResult(0L, false))
    }

    // Parse Content-Range header (either "bytes start-end/total" or 416 "bytes star/total")
    fun parseContentRange(header: String?): Triple<Long, Long, Long>? {
        if (header.isNullOrBlank()) return null
        val full = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE).find(header)
        if (full != null) {
            val start = full.groupValues[1].toLongOrNull() ?: return null
            val end = full.groupValues[2].toLongOrNull() ?: return null
            val total = full.groupValues[3].toLongOrNull() ?: -1L
            return Triple(start, end, total)
        }
        val star = Regex("""bytes\s+\*/(\d+)""", RegexOption.IGNORE_CASE).find(header)
        if (star != null) {
            val total = star.groupValues[1].toLongOrNull() ?: -1L
            return Triple(-1L, -1L, total)
        }
        return null
    }

    fun copyFileToStream(src: File, out: OutputStream): Long {
        var total = 0L
        FileInputStream(src).use { ins ->
            val buf = ByteArray(512 * 1024)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
        }
        out.flush()
        return total
    }
}
