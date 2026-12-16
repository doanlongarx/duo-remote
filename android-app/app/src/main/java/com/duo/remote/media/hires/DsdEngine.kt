package com.duo.remote.media.hires

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

/**
 * Ported & adapted from Hires-DACV2 (DsdModels, DsdHeaderParser, DsdToPcmDecimator).
 * Supports DSD64 (2.8MHz), DSD128 (5.6MHz), DSD256 (11.2MHz), DSD512 (22.5MHz) in DSF & DFF containers
 * via 64-bit Double-precision 3rd-order CIC decimation to Hi-Res 32-bit Float / 24-bit PCM AudioTrack.
 */
enum class DsdRate(val bitRateHz: Int, val targetPcmHz: Int, val label: String) {
    DSD64(2_822_400, 88_200, "DSD64"),
    DSD128(5_644_800, 176_400, "DSD128"),
    DSD256(11_289_600, 176_400, "DSD256"),
    DSD512(22_579_200, 176_400, "DSD512");

    companion object {
        fun fromBitRateHz(hz: Int): DsdRate? = when {
            hz >= 20_000_000 -> DSD512
            hz >= 10_000_000 -> DSD256
            hz >= 5_000_000 -> DSD128
            hz >= 2_400_000 -> DSD64
            else -> null
        }
    }
}

enum class DsdContainer { DSF, DFF }

data class DsdFileHeader(
    val container: DsdContainer,
    val dsdRate: DsdRate,
    val channelCount: Int,
    val sampleCountPerChannel: Long,
    val isLsbFirst: Boolean,
    val blockSizePerChannel: Int,
    val dataOffset: Long,
    val dataSizeBytes: Long
) {
    val durationMs: Long
        get() = if (dsdRate.bitRateHz > 0 && sampleCountPerChannel > 0L) {
            (sampleCountPerChannel * 1000L) / dsdRate.bitRateHz
        } else 0L
}

object DsdHeaderParser {
    val BIT_REVERSE_LUT = ByteArray(256) { idx ->
        var v = idx
        var r = 0
        for (b in 0 until 8) {
            r = (r shl 1) or (v and 1)
            v = v ushr 1
        }
        r.toByte()
    }

    fun parseFile(file: File): Result<DsdFileHeader> {
        if (!file.exists() || file.length() < 92L) {
            return Result.failure(IllegalArgumentException("DSD file missing or too small"))
        }
        val headSize = minOf(file.length(), 4096L).toInt()
        val head = ByteArray(headSize)
        RandomAccessFile(file, "r").use { it.readFully(head) }
        return parse(head)
    }

    fun parse(bytes: ByteArray): Result<DsdFileHeader> {
        if (bytes.size < 12) return Result.failure(IllegalArgumentException("DSD header too short"))
        return when {
            matchesTag(bytes, 0, "DSD ") -> parseDsf(bytes)
            matchesTag(bytes, 0, "FRM8") -> parseDff(bytes)
            else -> Result.failure(IllegalArgumentException("Not a valid DSF/DFF file"))
        }
    }

    private fun parseDsf(bytes: ByteArray): Result<DsdFileHeader> {
        if (bytes.size < 92) return Result.failure(IllegalArgumentException("Truncated DSF header"))
        val dsdChunkSize = u64Le(bytes, 4).toInt()
        if (dsdChunkSize + 52 > bytes.size || !matchesTag(bytes, dsdChunkSize, "fmt ")) {
            return Result.failure(IllegalArgumentException("Missing DSF fmt chunk"))
        }
        val fmtSize = u64Le(bytes, dsdChunkSize + 4).toInt()
        val channels = u32Le(bytes, dsdChunkSize + 24).toInt()
        val sampleFreq = u32Le(bytes, dsdChunkSize + 28).toInt()
        val bitsPerSample = u32Le(bytes, dsdChunkSize + 32).toInt()
        val sampleCount = u64Le(bytes, dsdChunkSize + 36)
        val blockSizePerChannel = u32Le(bytes, dsdChunkSize + 44).toInt()
        val dsdRate = DsdRate.fromBitRateHz(sampleFreq)
            ?: return Result.failure(IllegalArgumentException("Unsupported DSD rate: $sampleFreq"))
        val dataChunkOffset = dsdChunkSize + fmtSize
        if (dataChunkOffset + 12 > bytes.size || !matchesTag(bytes, dataChunkOffset, "data")) {
            return Result.failure(IllegalArgumentException("Missing DSF data chunk"))
        }
        val dataChunkTotal = u64Le(bytes, dataChunkOffset + 4)
        return Result.success(
            DsdFileHeader(
                container = DsdContainer.DSF,
                dsdRate = dsdRate,
                channelCount = channels.coerceIn(1, 2),
                sampleCountPerChannel = sampleCount,
                isLsbFirst = (bitsPerSample == 1),
                blockSizePerChannel = blockSizePerChannel.coerceAtLeast(1),
                dataOffset = (dataChunkOffset + 12).toLong(),
                dataSizeBytes = (dataChunkTotal - 12L).coerceAtLeast(0L)
            )
        )
    }

    private fun parseDff(bytes: ByteArray): Result<DsdFileHeader> {
        if (bytes.size < 16 || !matchesTag(bytes, 12, "DSD ")) {
            return Result.failure(IllegalArgumentException("Invalid DFF file"))
        }
        var offset = 16
        var sampleFreq = 2_822_400
        var channels = 2
        var dataOffset = -1L
        var dataSize = 0L
        while (offset + 12 <= bytes.size) {
            val chunkId = String(bytes, offset, 4, StandardCharsets.US_ASCII)
            val chunkSize = u64Be(bytes, offset + 4)
            val payload = offset + 12
            val padded = if (chunkSize % 2L == 1L) chunkSize + 1L else chunkSize
            if (chunkId == "PROP" && payload + 4 <= bytes.size && matchesTag(bytes, payload, "SND ")) {
                var sub = payload + 4
                val end = (payload + chunkSize).coerceAtMost(bytes.size.toLong()).toInt()
                while (sub + 12 <= end) {
                    val subId = String(bytes, sub, 4, StandardCharsets.US_ASCII)
                    val subSize = u64Be(bytes, sub + 4)
                    val subPay = sub + 12
                    val subPad = if (subSize % 2L == 1L) subSize + 1L else subSize
                    if (subId == "FS  " && subPay + 4 <= end) sampleFreq = u32Be(bytes, subPay).toInt()
                    else if (subId == "CHNL" && subPay + 2 <= end) channels = u16Be(bytes, subPay)
                    sub = (subPay + subPad).toInt()
                }
            } else if (chunkId == "DSD ") {
                dataOffset = payload.toLong()
                dataSize = chunkSize
                break
            }
            val next = payload + padded.toInt()
            if (next <= offset) break
            offset = next
        }
        val dsdRate = DsdRate.fromBitRateHz(sampleFreq)
            ?: return Result.failure(IllegalArgumentException("Unsupported DFF rate: $sampleFreq"))
        if (dataOffset < 0L) return Result.failure(IllegalArgumentException("Missing DFF DSD data chunk"))
        val samplesPerCh = (dataSize * 8L) / channels.coerceAtLeast(1)
        return Result.success(
            DsdFileHeader(
                container = DsdContainer.DFF,
                dsdRate = dsdRate,
                channelCount = channels.coerceIn(1, 2),
                sampleCountPerChannel = samplesPerCh,
                isLsbFirst = false,
                blockSizePerChannel = 4096,
                dataOffset = dataOffset,
                dataSizeBytes = dataSize
            )
        )
    }

    private fun matchesTag(b: ByteArray, o: Int, tag: String): Boolean {
        if (o < 0 || o + tag.length > b.size) return false
        for (i in tag.indices) if (b[o + i].toInt().toChar() != tag[i]) return false
        return true
    }

    private fun u16Be(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    private fun u32Be(b: ByteArray, o: Int): Long =
        ((b[o].toInt() and 0xFF).toLong() shl 24) or ((b[o + 1].toInt() and 0xFF).toLong() shl 16) or
            ((b[o + 2].toInt() and 0xFF).toLong() shl 8) or (b[o + 3].toInt() and 0xFF).toLong()
    private fun u64Be(b: ByteArray, o: Int): Long = (u32Be(b, o) shl 32) or u32Be(b, o + 4)
    private fun u32Le(b: ByteArray, o: Int): Long =
        (b[o].toInt() and 0xFF).toLong() or ((b[o + 1].toInt() and 0xFF).toLong() shl 8) or
            ((b[o + 2].toInt() and 0xFF).toLong() shl 16) or ((b[o + 3].toInt() and 0xFF).toLong() shl 24)
    private fun u64Le(b: ByteArray, o: Int): Long = u32Le(b, o) or (u32Le(b, o + 4) shl 32)
}

/**
 * Plays pre-cached local .dsf / .dff DSD files directly to Hi-Res AudioTrack (Float32 88.2kHz / 176.4kHz).
 */
class DsdHiResPlayer {
    private var playThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var volume = 0.85f
    @Volatile private var currentPosMs = 0L
    @Volatile private var totalDurationMs = 0L
    @Volatile private var pendingSeekMs: Long = -1L

    fun isPlaying(): Boolean = running && !paused
    fun positionMs(): Int = currentPosMs.toInt()
    fun durationMs(): Int = totalDurationMs.toInt()

    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        runCatching { audioTrack?.setVolume(volume) }
    }

    fun pause() {
        paused = true
        runCatching { audioTrack?.pause() }
    }

    fun resume() {
        paused = false
        runCatching { audioTrack?.play() }
    }

    fun seekTo(ms: Int) {
        pendingSeekMs = ms.toLong().coerceAtLeast(0L)
    }

    fun stop() {
        running = false
        paused = false
        playThread?.interrupt()
        playThread = null
        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { audioTrack?.release() }
        audioTrack = null
    }

    fun startFile(file: File, startPositionMs: Int = 0, onComplete: () -> Unit = {}): Boolean {
        stop()
        val header = DsdHeaderParser.parseFile(file).getOrNull() ?: return false
        val channels = header.channelCount.coerceIn(1, 2)
        val chMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        totalDurationMs = header.durationMs
        currentPosMs = startPositionMs.toLong()

        // Negotiate highest Hi-Res DAC PCM rate supported by this Android device (176.4k -> 88.2k -> 48k/44.1k)
        val candidateRates = listOf(header.dsdRate.targetPcmHz, 88_200, 48_000, 44_100).distinct()
        var chosenTrack: AudioTrack? = null
        var chosenPcmHz = 88_200
        var chosenDecimation = (header.dsdRate.bitRateHz / 88_200).coerceAtLeast(8)

        for (targetHz in candidateRates) {
            val dec = (header.dsdRate.bitRateHz / targetHz).coerceAtLeast(8)
            val actualHz = (header.dsdRate.bitRateHz / dec).coerceIn(44_100, 192_000)
            val built = runCatching {
                val minBuf = AudioTrack.getMinBufferSize(actualHz, chMask, AudioFormat.ENCODING_PCM_FLOAT)
                if (minBuf <= 0) return@runCatching null
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(actualHz)
                            .setChannelMask(chMask)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf.coerceAtLeast(16384) * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
                    .build()
            }.getOrNull()
            if (built != null && built.state == AudioTrack.STATE_INITIALIZED) {
                chosenTrack = built
                chosenPcmHz = actualHz
                chosenDecimation = dec
                break
            } else {
                runCatching { built?.release() }
            }
        }
        val track = chosenTrack ?: return false
        val actualPcmHz = chosenPcmHz
        val decimation = chosenDecimation

        track.setVolume(volume)
        track.play()
        audioTrack = track
        running = true
        paused = false

        playThread = Thread({
            val int1 = DoubleArray(channels)
            val int2 = DoubleArray(channels)
            val int3 = DoubleArray(channels)
            val c1d = DoubleArray(channels)
            val c2d = DoubleArray(channels)
            val c3d = DoubleArray(channels)
            val scale = 0.5 / (decimation.toDouble() * decimation.toDouble() * decimation.toDouble())
            val outFloats = FloatArray(2048 * channels)
            var outIdx = 0
            var bitCounter = 0
            var framesWritten = (startPositionMs.toLong() * actualPcmHz) / 1000L

            fun resetFilter() {
                int1.fill(0.0); int2.fill(0.0); int3.fill(0.0)
                c1d.fill(0.0); c2d.fill(0.0); c3d.fill(0.0)
                bitCounter = 0; outIdx = 0
            }

            fun seekRaf(raf: RandomAccessFile, targetMs: Long) {
                resetFilter()
                val targetBitsPerCh = (targetMs * header.dsdRate.bitRateHz) / 1000L
                val targetBytesPerCh = targetBitsPerCh / 8L
                val pos = if (header.container == DsdContainer.DSF) {
                    val blk = header.blockSizePerChannel.toLong()
                    val blkIdx = targetBytesPerCh / blk
                    header.dataOffset + blkIdx * blk * header.channelCount
                } else {
                    header.dataOffset + targetBytesPerCh * header.channelCount
                }
                raf.seek(pos.coerceIn(header.dataOffset, header.dataOffset + header.dataSizeBytes))
                framesWritten = (targetMs * actualPcmHz) / 1000L
                currentPosMs = targetMs
            }

            try {
                RandomAccessFile(file, "r").use { raf ->
                    if (startPositionMs > 0) seekRaf(raf, startPositionMs.toLong())
                    else raf.seek(header.dataOffset)

                    val dataEnd = minOf(file.length(), header.dataOffset + header.dataSizeBytes)
                    val chunkBuf = ByteArray(
                        if (header.container == DsdContainer.DSF) header.blockSizePerChannel * header.channelCount
                        else 4096 * header.channelCount
                    )

                    while (running && raf.filePointer < dataEnd) {
                        if (paused) {
                            Thread.sleep(25)
                            continue
                        }
                        val sk = pendingSeekMs
                        if (sk >= 0L) {
                            pendingSeekMs = -1L
                            seekRaf(raf, sk)
                        }

                        val remaining = (dataEnd - raf.filePointer).toInt()
                        val toRead = minOf(chunkBuf.size, remaining)
                        if (toRead <= 0) break
                        val read = raf.read(chunkBuf, 0, toRead)
                        if (read <= 0) break

                        val blkPerCh = if (header.container == DsdContainer.DSF) header.blockSizePerChannel else read / header.channelCount
                        val limit = if (header.container == DsdContainer.DSF) minOf(blkPerCh, read / header.channelCount) else blkPerCh

                        for (bIdx in 0 until limit) {
                            if (!running) break
                            for (bit in 7 downTo 0) {
                                for (ch in 0 until channels) {
                                    val raw = if (header.container == DsdContainer.DSF) {
                                        chunkBuf[ch * header.blockSizePerChannel + bIdx]
                                    } else {
                                        chunkBuf[bIdx * header.channelCount + ch]
                                    }
                                    val bv = (if (header.isLsbFirst) DsdHeaderParser.BIT_REVERSE_LUT[raw.toInt() and 0xFF] else raw).toInt() and 0xFF
                                    val s = if (((bv ushr bit) and 1) != 0) 1.0 else -1.0
                                    val i1 = int1[ch] + s
                                    val i2 = int2[ch] + i1
                                    val i3 = int3[ch] + i2
                                    int1[ch] = i1; int2[ch] = i2; int3[ch] = i3
                                }
                                bitCounter++
                                if (bitCounter >= decimation) {
                                    bitCounter = 0
                                    for (ch in 0 until channels) {
                                        val s0 = int3[ch]
                                        val c1 = s0 - c1d[ch]; c1d[ch] = s0
                                        val c2 = c1 - c2d[ch]; c2d[ch] = c1
                                        val c3 = c2 - c3d[ch]; c3d[ch] = c2
                                        outFloats[outIdx++] = (c3 * scale).toFloat().coerceIn(-1f, 1f)
                                    }
                                    framesWritten++
                                    if (outIdx >= outFloats.size) {
                                        track.write(outFloats, 0, outIdx, AudioTrack.WRITE_BLOCKING)
                                        outIdx = 0
                                        currentPosMs = (framesWritten * 1000L) / actualPcmHz
                                    }
                                }
                            }
                        }
                    }
                    if (outIdx > 0 && running) {
                        track.write(outFloats, 0, outIdx, AudioTrack.WRITE_BLOCKING)
                    }
                    if (running) {
                        running = false
                        onComplete()
                    }
                }
            } catch (_: Exception) {
                // stopped
            }
        }, "duo-dsd-hires-player").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }
}
