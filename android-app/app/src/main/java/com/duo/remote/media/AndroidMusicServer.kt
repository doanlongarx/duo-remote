package com.duo.remote.media

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.TrackInfo
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Lightweight embedded HTTP/1.1 Range-enabled music streaming server on port 19841
 * allowing Windows PC to browse, stream, and seek Android's local audio library directly.
 */
class AndroidMusicServer(private val context: Context) {
    private val trackUriMap = ConcurrentHashMap<String, Pair<Uri, String>>()
    private val executor = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    fun scanLocalMusic(): List<TrackInfo> {
        val tracks = mutableListOf<TrackInfo>()
        trackUriMap.clear()

        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DISPLAY_NAME
        )

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                "${MediaStore.Audio.Media.IS_MUSIC} != 0",
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext() && tracks.size < 400) {
                    val mediaId = cursor.getLong(idCol)
                    val idStr = mediaId.toString()
                    val title = cursor.getString(titleCol) ?: "Unknown Track"
                    val artist = cursor.getString(artistCol)?.takeIf { it != "<unknown>" } ?: "Android Library"
                    val album = cursor.getString(albumCol) ?: ""
                    val duration = cursor.getLong(durCol)
                    val size = cursor.getLong(sizeCol)
                    val mime = cursor.getString(mimeCol) ?: "audio/mpeg"
                    val displayName = cursor.getString(nameCol) ?: "track.mp3"
                    val ext = displayName.substringAfterLast('.', "mp3").let { ".$it" }
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId)

                    trackUriMap[idStr] = uri to mime
                    tracks.add(
                        TrackInfo(
                            id = idStr,
                            title = title,
                            artist = artist,
                            album = album,
                            ext = ext,
                            size = size,
                            durationMs = duration,
                            source = "android",
                            streamPath = "/api/android-music/stream/$idStr"
                        )
                    )
                }
            }
        }
        return tracks
    }

    fun getUriForTrack(id: String): Uri? = trackUriMap[id]?.first

    fun start() {
        if (running) return
        running = true
        executor.execute {
            try {
                val ss = ServerSocket(DuoProtocol.ANDROID_MEDIA_PORT).apply { reuseAddress = true }
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    executor.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                // server stopped
            }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.tcpNoDelay = true
                val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val path = parts[1]
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }

                val out = s.getOutputStream()
                if (!path.startsWith("/stream/")) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                val id = URLDecoder.decode(path.removePrefix("/stream/"), "UTF-8")
                val entry = trackUriMap[id]
                if (entry == null) {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    out.flush()
                    return
                }

                val (uri, mime) = entry
                val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return
                pfd.use { fd ->
                    val total = fd.statSize
                    var start = 0L
                    var end = total - 1
                    var isPartial = false

                    if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                        val rangeSpec = rangeHeader.removePrefix("bytes=").split("-")
                        start = rangeSpec.getOrNull(0)?.toLongOrNull() ?: 0L
                        end = rangeSpec.getOrNull(1)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
                        isPartial = true
                    }

                    val contentLen = (end - start + 1).coerceAtLeast(0L)
                    val header = buildString {
                        append(if (isPartial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                        append("Content-Type: $mime\r\n")
                        append("Accept-Ranges: bytes\r\n")
                        append("Content-Length: $contentLen\r\n")
                        if (isPartial) append("Content-Range: bytes $start-$end/$total\r\n")
                        append("Connection: close\r\n\r\n")
                    }
                    out.write(header.toByteArray())

                    context.contentResolver.openInputStream(uri)?.use { ins ->
                        var toSkip = start
                        while (toSkip > 0L) {
                            val skipped = ins.skip(toSkip)
                            if (skipped <= 0L) {
                                if (ins.read() < 0) break
                                toSkip -= 1L
                            } else {
                                toSkip -= skipped
                            }
                        }
                        val buf = ByteArray(64 * 1024)
                        var remaining = contentLen
                        while (remaining > 0) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val n = ins.read(buf, 0, toRead)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    out.flush()
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { serverSocket?.close() }
        serverSocket = null
    }
}
