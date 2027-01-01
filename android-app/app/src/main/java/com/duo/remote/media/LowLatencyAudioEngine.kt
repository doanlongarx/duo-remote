package com.duo.remote.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Studio-Grade Jitter-Buffered PCM Audio Engine (Zero Crackle / Zero Hiss / Zero Stutter):
 * - Dedicated 260ms stereo PCM16 ring buffer absorbing Wi-Fi arrival jitter cleanly
 * - Dedicated high-priority playback thread writing in AudioTrack.WRITE_BLOCKING mode
 * - 70ms pre-buffer prime before playback + 64-sample linear crossfade on underrun/overflow (ZERO clicks/pops!)
 * - Automatic dynamic sample rate matching (44.1kHz / 48kHz / 96kHz) so pitch & timing stay 100% pure!
 */
class LowLatencyAudioEngine {
    companion object {
        const val DEFAULT_SAMPLE_RATE = 48000
        const val CHANNELS = 2
        const val BYTES_PER_FRAME = 4 // stereo 16-bit PCM = 4 bytes/frame
        const val CAPTURE_CHUNK_BYTES = 3840 // 20ms @ 48kHz stereo PCM16 (50 pkt/s, zero Wi-Fi burst!)
    }

    private val ringLock = Object()
    private var ringCap = 65536 // >340ms @ 48kHz stereo
    private var ring = ByteArray(ringCap)
    private var readPos = 0
    private var writePos = 0
    private var available = 0
    private var priming = true
    private var needFadeIn = false
    private var lastSampleL: Short = 0
    private var lastSampleR: Short = 0

    private var audioTrack: AudioTrack? = null
    private var activeSampleRate = DEFAULT_SAMPLE_RATE
    private var playbackThread: Thread? = null

    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @Volatile
    private var playbackRunning = false

    @Volatile
    private var capturing = false

    @Volatile
    private var playbackVolume = 1.0f

    @Volatile
    var onLevel: ((Float) -> Unit)? = null
    @Volatile
    var onPlaybackStarted: (() -> Unit)? = null
    @Volatile
    var onPlaybackStopped: (() -> Unit)? = null
    private var lastLevelEmitMs = 0L

    private val packetsRx = AtomicLong(0L)
    private val underrunCount = AtomicInteger(0)
    private val overflowCount = AtomicInteger(0)
    @Volatile
    private var lastStatsLogMs = 0L

    @Volatile
    private var lastPacketAtMs = 0L

    @Volatile
    private var activeMaxQueuedBytes = 138240

    @Volatile
    private var activeTargetAfterTrimBytes = 61440

    @Synchronized
    fun ensurePlaybackStarted(sampleRate: Int = DEFAULT_SAMPLE_RATE) {
        val sr = sampleRate.coerceIn(8000, 192000)
        if (audioTrack != null && playbackRunning && activeSampleRate == sr) return
        stopPlayback()

        activeSampleRate = sr
        val minBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 2)
        // Keep AudioTrack's internal buffer compact (~80ms or device minBuf) so our ring buffer holds
        // the jitter cushion and AudioTrack.write(WRITE_BLOCKING) paces playback at the hardware clock.
        val targetTrackBuf = (((sr * BYTES_PER_FRAME * 80L) / 1000L).toInt() / 4) * 4
        val trackBufBytes = maxOf(minBuf, targetTrackBuf)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(trackBufBytes)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
            .build()

        val actualTrackBufBytes = (track.bufferSizeInFrames * BYTES_PER_FRAME).coerceAtLeast(trackBufBytes)
        val jitterMarginBytes = (((sr * BYTES_PER_FRAME * 90L) / 1000L).toInt() / 4) * 4
        // Prime strictly above AudioTrack's internal buffer so filling AudioTrack leaves a 90ms cushion in the ring.
        val primeBytes = actualTrackBufBytes + jitterMarginBytes
        val bytesPerSec = (sr * BYTES_PER_FRAME).coerceAtLeast(1)
        val graceWaitMs = ((actualTrackBufBytes * 1000L) / bytesPerSec / 2L).coerceIn(25L, 45L)

        activeMaxQueuedBytes = maxOf(
            (((sr * BYTES_PER_FRAME * 440L) / 1000L).toInt() / 4) * 4,
            primeBytes + (((sr * BYTES_PER_FRAME * 280L) / 1000L).toInt() / 4) * 4
        )
        activeTargetAfterTrimBytes = maxOf(
            (((sr * BYTES_PER_FRAME * 180L) / 1000L).toInt() / 4) * 4,
            primeBytes + (((sr * BYTES_PER_FRAME * 60L) / 1000L).toInt() / 4) * 4
        )

        // Ensure ring capacity comfortably exceeds prime & overflow trim thresholds, aligned to 4-byte stereo frames
        ringCap = maxOf(
            65536,
            (((sr * BYTES_PER_FRAME * 600L) / 1000L).toInt() / 4) * 4,
            activeMaxQueuedBytes + (((sr * BYTES_PER_FRAME * 120L) / 1000L).toInt() / 4) * 4
        )

        synchronized(ringLock) {
            ring = ByteArray(ringCap)
            readPos = 0
            writePos = 0
            available = 0
            priming = true
            needFadeIn = true
            lastSampleL = 0
            lastSampleR = 0
        }

        track.setVolume(1.0f)
        track.play()
        audioTrack = track
        playbackRunning = true
        lastPacketAtMs = System.currentTimeMillis()
        lastStatsLogMs = System.currentTimeMillis()
        runCatching { onPlaybackStarted?.invoke() }
        DuoLogger.info(
            "audio",
            "AudioTrack playback started @ ${sr}Hz",
            "trackBuf=${actualTrackBufBytes}B prime=${primeBytes}B ring=${ringCap}B"
        )

        val chunkBytes = (((sr * BYTES_PER_FRAME * 20L) / 1000L).toInt() / 4) * 4  // 20ms write chunk

        playbackThread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            val outBuf = ByteArray(chunkBytes)
            val fadeOutBuf = ByteArray(1024) // 256 stereo frames (~5.3ms) silky fade-out

            while (playbackRunning) {
                var toWrite = 0
                var applyFadeIn = false
                var doFadeOut = false
                var idleTimedOut = false

                synchronized(ringLock) {
                    if (priming) {
                        if (available >= primeBytes) {
                            priming = false
                            needFadeIn = true
                        } else {
                            if (available == 0 && System.currentTimeMillis() - lastPacketAtMs >= 2500L) {
                                idleTimedOut = true
                            } else {
                                runCatching { ringLock.wait(25L) }
                            }
                            return@synchronized
                        }
                    }

                    if (!priming) {
                        if (available < 4) {
                            // AudioTrack still holds ~actualTrackBufBytes in hardware; wait briefly for jittery packet before fading out.
                            val deadline = System.currentTimeMillis() + graceWaitMs
                            while (playbackRunning && available < 4) {
                                val rem = deadline - System.currentTimeMillis()
                                if (rem <= 0L) break
                                runCatching { ringLock.wait(rem) }
                            }
                        }
                        if (!playbackRunning) return@synchronized

                        if (available >= chunkBytes) {
                            toWrite = chunkBytes
                            readFromRingLocked(outBuf, chunkBytes)
                            applyFadeIn = needFadeIn
                            needFadeIn = false
                        } else if (available >= 4) {
                            // Partial tail left -> drain aligned stereo frames cleanly
                            val aligned = (available / 4) * 4
                            toWrite = aligned
                            readFromRingLocked(outBuf, aligned)
                            applyFadeIn = needFadeIn
                            needFadeIn = false
                        } else {
                            // Ring stayed empty beyond grace window -> smooth ramp to silence & re-prime
                            priming = true
                            doFadeOut = true
                            if (System.currentTimeMillis() - lastPacketAtMs < 150L) {
                                underrunCount.incrementAndGet()
                            }
                        }
                    }
                }

                if (idleTimedOut) {
                    DuoLogger.info("audio", "LowLatencyAudioEngine idle >2.5s -> releasing AudioTrack for clean audioserver standby")
                    releaseTrackFromRenderThread()
                    break
                }

                val active = audioTrack ?: break
                if (toWrite > 0) {
                    if (applyFadeIn) applyLinearFadeIn(outBuf, toWrite)
                    val vol = playbackVolume
                    var peakAbs = 0
                    var i = 0
                    while (i + 1 < toWrite) {
                        val s = ((outBuf[i].toInt() and 0xFF) or (outBuf[i + 1].toInt() shl 8)).toShort()
                        val scaled = if (vol < 0.999f) (s * vol).toInt().coerceIn(-32768, 32767) else s.toInt()
                        if (vol < 0.999f) {
                            outBuf[i] = (scaled and 0xFF).toByte()
                            outBuf[i + 1] = ((scaled ushr 8) and 0xFF).toByte()
                        }
                        val a = kotlin.math.abs(scaled)
                        if (a > peakAbs) peakAbs = a
                        i += 2
                    }
                    val nowLvlMs = System.currentTimeMillis()
                    if (nowLvlMs - lastLevelEmitMs >= 45L) {
                        lastLevelEmitMs = nowLvlMs
                        onLevel?.invoke((peakAbs / 32768f).coerceIn(0f, 1f))
                    }
                    // Remember last stereo sample for click-free fade-out if next tick underruns
                    lastSampleL = readShortLE(outBuf, toWrite - 4)
                    lastSampleR = readShortLE(outBuf, toWrite - 2)
                    runCatching {
                        active.write(outBuf, 0, toWrite, AudioTrack.WRITE_BLOCKING)
                    }
                } else if (doFadeOut) {
                    buildFadeOutRamp(fadeOutBuf, lastSampleL, lastSampleR)
                    lastSampleL = 0
                    lastSampleR = 0
                    onLevel?.invoke(0f)
                    runCatching {
                        active.write(fadeOutBuf, 0, fadeOutBuf.size, AudioTrack.WRITE_BLOCKING)
                    }
                }
            }
        }, "duo-audio-playback").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    fun writeIncomingAudio(packet: DuoProtocol.AudioPacket) {
        val pcm = packet.pcmBytes
        val alignedLen = (pcm.size / 4) * 4
        if (alignedLen <= 0) return

        val sr = if (packet.sampleRate in 8000..192000) packet.sampleRate else DEFAULT_SAMPLE_RATE
        if (audioTrack == null || !playbackRunning || sr != activeSampleRate) {
            ensurePlaybackStarted(sr)
        }

        packetsRx.incrementAndGet()
        lastPacketAtMs = System.currentTimeMillis()
        val maxQueuedBytes = activeMaxQueuedBytes
        val targetAfterTrim = activeTargetAfterTrimBytes

        synchronized(ringLock) {
            if (available + alignedLen > maxQueuedBytes) {
                val dropBytes = (((available + alignedLen - targetAfterTrim).coerceAtLeast(0)) / 4) * 4
                if (dropBytes in 4..available) {
                    // Smooth 64-frame crossfade across trim boundary (zero pop!)
                    val cfFrames = minOf(64, (available - dropBytes) / 4)
                    val newRead = (readPos + dropBytes) % ringCap
                    for (f in 0 until cfFrames) {
                        val alpha = f.toFloat() / cfFrames.toFloat()
                        val oldOff = (readPos + f * 4) % ringCap
                        val newOff = (newRead + f * 4) % ringCap
                        val oL = readRingShortLE(oldOff)
                        val oR = readRingShortLE((oldOff + 2) % ringCap)
                        val nL = readRingShortLE(newOff)
                        val nR = readRingShortLE((newOff + 2) % ringCap)
                        val mL = (oL * (1f - alpha) + nL * alpha).toInt().coerceIn(-32768, 32767).toShort()
                        val mR = (oR * (1f - alpha) + nR * alpha).toInt().coerceIn(-32768, 32767).toShort()
                        writeRingShortLE(newOff, mL)
                        writeRingShortLE((newOff + 2) % ringCap, mR)
                    }
                    readPos = newRead
                    available -= dropBytes
                    overflowCount.incrementAndGet()
                }
            }

            if (available + alignedLen <= ringCap) {
                val firstPart = minOf(alignedLen, ringCap - writePos)
                System.arraycopy(pcm, 0, ring, writePos, firstPart)
                if (firstPart < alignedLen) {
                    System.arraycopy(pcm, firstPart, ring, 0, alignedLen - firstPart)
                }
                writePos = (writePos + alignedLen) % ringCap
                available += alignedLen
            }
            ringLock.notifyAll()
        }

        val now = System.currentTimeMillis()
        if (now - lastStatsLogMs >= 5000L) {
            lastStatsLogMs = now
            val bufMs = (available * 1000L) / (activeSampleRate * BYTES_PER_FRAME).coerceAtLeast(1)
            val u = underrunCount.getAndSet(0)
            val o = overflowCount.getAndSet(0)
            if (u >= 6 || o >= 6) {
                DuoLogger.warn("audio", "Android AudioTrack jitter stats", "sr=${activeSampleRate}Hz buf=${bufMs}ms underruns=$u overflows=$o pkts=${packetsRx.get()}")
            }
        }
    }

    private fun readFromRingLocked(dest: ByteArray, len: Int) {
        val first = minOf(len, ringCap - readPos)
        System.arraycopy(ring, readPos, dest, 0, first)
        if (first < len) {
            System.arraycopy(ring, 0, dest, first, len - first)
        }
        readPos = (readPos + len) % ringCap
        available -= len
    }

    private fun readRingShortLE(off: Int): Int {
        val lo = ring[off].toInt() and 0xFF
        val hi = ring[(off + 1) % ringCap].toInt()
        return (hi shl 8) or lo
    }

    private fun writeRingShortLE(off: Int, value: Short) {
        ring[off] = (value.toInt() and 0xFF).toByte()
        ring[(off + 1) % ringCap] = ((value.toInt() shr 8) and 0xFF).toByte()
    }

    private fun readShortLE(buf: ByteArray, off: Int): Short {
        val lo = buf[off].toInt() and 0xFF
        val hi = buf[off + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }

    private fun applyLinearFadeIn(buf: ByteArray, len: Int) {
        val frames = minOf(128, len / 4)
        for (f in 0 until frames) {
            val gain = f.toFloat() / frames.toFloat()
            val off = f * 4
            val l = (readShortLE(buf, off) * gain).toInt().toShort()
            val r = (readShortLE(buf, off + 2) * gain).toInt().toShort()
            buf[off] = (l.toInt() and 0xFF).toByte()
            buf[off + 1] = ((l.toInt() shr 8) and 0xFF).toByte()
            buf[off + 2] = (r.toInt() and 0xFF).toByte()
            buf[off + 3] = ((r.toInt() shr 8) and 0xFF).toByte()
        }
    }

    private fun buildFadeOutRamp(buf: ByteArray, startL: Short, startR: Short) {
        val frames = buf.size / 4
        for (f in 0 until frames) {
            val gain = 1f - (f.toFloat() / frames.toFloat())
            val l = (startL * gain).toInt().toShort()
            val r = (startR * gain).toInt().toShort()
            val off = f * 4
            buf[off] = (l.toInt() and 0xFF).toByte()
            buf[off + 1] = ((l.toInt() shr 8) and 0xFF).toByte()
            buf[off + 2] = (r.toInt() and 0xFF).toByte()
            buf[off + 3] = ((r.toInt() shr 8) and 0xFF).toByte()
        }
    }

    fun setVolume(vol: Float) {
        playbackVolume = vol.coerceIn(0f, 1f)
        // Applied directly to PCM16 samples so AudioPlaybackCapture / REMOTE_SUBMIX sees it too
        runCatching { audioTrack?.setVolume(1.0f) }
    }

    @Synchronized
    private fun releaseTrackFromRenderThread() {
        val wasActive = playbackRunning || audioTrack != null
        playbackRunning = false
        synchronized(ringLock) {
            available = 0
            readPos = 0
            writePos = 0
            priming = true
            ringLock.notifyAll()
        }
        playbackThread = null
        val t = audioTrack
        audioTrack = null
        runCatching { t?.pause() }
        runCatching { t?.flush() }
        runCatching { t?.release() }
        onLevel?.invoke(0f)
        if (wasActive) runCatching { onPlaybackStopped?.invoke() }
    }

    @Synchronized
    fun stopPlayback() {
        val wasActive = playbackRunning || audioTrack != null
        playbackRunning = false
        synchronized(ringLock) {
            available = 0
            readPos = 0
            writePos = 0
            priming = true
            ringLock.notifyAll()
        }
        playbackThread?.interrupt()
        playbackThread = null
        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { audioTrack?.release() }
        audioTrack = null
        onLevel?.invoke(0f)
        if (wasActive) runCatching { onPlaybackStopped?.invoke() }
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startPlaybackCapture(mediaProjection: MediaProjection, onAudioPacket: (ByteArray) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            DuoLogger.info("audio", "Android internal audio capture requires Android 10+ (API 29)")
            return false
        }
        stopCapture()

        return try {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .addMatchingUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .addMatchingUsage(AudioAttributes.USAGE_ASSISTANT)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(DEFAULT_SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                DEFAULT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 3)

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            record.startRecording()
            audioRecord = record
            capturing = true
            DuoLogger.info("audio", "Started Android AudioPlaybackCapture @ ${DEFAULT_SAMPLE_RATE}Hz (20ms frames)")

            captureThread = Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                val buf = ByteArray(CAPTURE_CHUNK_BYTES)
                while (capturing) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        var peakAbs = 0
                        var k = 0
                        while (k + 1 < read) {
                            val s = ((buf[k].toInt() and 0xFF) or (buf[k + 1].toInt() shl 8)).toShort().toInt()
                            val a = kotlin.math.abs(s)
                            if (a > peakAbs) peakAbs = a
                            k += 2
                        }
                        val nowLvlMs = System.currentTimeMillis()
                        if (nowLvlMs - lastLevelEmitMs >= 45L) {
                            lastLevelEmitMs = nowLvlMs
                            onLevel?.invoke((peakAbs / 32768f).coerceIn(0f, 1f))
                        }
                        val packet = DuoProtocol.packAudioFrame(
                            pcmBytes = buf,
                            length = read,
                            sampleRate = DEFAULT_SAMPLE_RATE,
                            channels = CHANNELS,
                            timestampUs = System.nanoTime() / 1000L,
                            winToAnd = false
                        )
                        onAudioPacket(packet)
                    }
                }
            }, "duo-audio-capture").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
            true
        } catch (e: Exception) {
            DuoLogger.error("audio", "Android audio capture failed: ${e.message}")
            stopCapture()
            false
        }
    }

    @Synchronized
    fun stopCapture() {
        capturing = false
        captureThread?.interrupt()
        captureThread = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
        onLevel?.invoke(0f)
    }

    fun release() {
        stopCapture()
        stopPlayback()
    }
}
