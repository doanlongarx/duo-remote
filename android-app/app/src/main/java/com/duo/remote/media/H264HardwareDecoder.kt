package com.duo.remote.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class H264HardwareDecoder(
    private val onStats: (width: Int, height: Int, fps: Int, bitrateMbps: Float) -> Unit,
    private val onRequestKeyframe: () -> Unit
) {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var outputSurface: Surface? = null
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var waitingForKeyframe = true

    private val framesDecoded = AtomicInteger(0)
    private val bytesReceived = AtomicLong(0)
    private var lastStatsTimeMs = System.currentTimeMillis()
    private var drainThread: Thread? = null

    @Volatile
    private var running = false

    fun attachSurface(surface: Surface?) {
        synchronized(lock) {
            if (outputSurface === surface) return
            releaseCodecLocked()
            outputSurface = surface
            waitingForKeyframe = true
            if (surface != null) {
                onRequestKeyframe()
            }
        }
    }

    fun feedPacket(packet: DuoProtocol.VideoPacket) {
        // Only decode Windows -> Android frames
        if ((packet.flags and DuoProtocol.VIDEO_FLAG_WIN_TO_AND) == 0) return

        bytesReceived.addAndGet(packet.payload.size.toLong())
        val isKey = (packet.flags and DuoProtocol.VIDEO_FLAG_KEYFRAME) != 0
        val isConfig = (packet.flags and DuoProtocol.VIDEO_FLAG_CONFIG) != 0

        synchronized(lock) {
            val surface = outputSurface ?: return
            if (!surface.isValid) return

            val targetW = packet.width.coerceAtLeast(320)
            val targetH = packet.height.coerceAtLeast(240)

            if (codec == null || targetW != configuredWidth || targetH != configuredHeight) {
                if (!isKey && !isConfig) {
                    onRequestKeyframe()
                    return
                }
                initCodecLocked(surface, targetW, targetH)
            }

            if (waitingForKeyframe) {
                if (!isKey && !isConfig) return
                if (isKey) waitingForKeyframe = false
            }

            val mc = codec ?: return
            try {
                val inputIndex = mc.dequeueInputBuffer(8_000)
                if (inputIndex >= 0) {
                    val inputBuf = mc.getInputBuffer(inputIndex) ?: return
                    inputBuf.clear()
                    if (packet.payload.size <= inputBuf.capacity()) {
                        inputBuf.put(packet.payload)
                        val codecFlags = if (isConfig && !isKey) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                        mc.queueInputBuffer(inputIndex, 0, packet.payload.size, packet.timestampUs, codecFlags)
                    } else {
                        mc.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                    }
                }
            } catch (_: Exception) {
                releaseCodecLocked()
                waitingForKeyframe = true
                onRequestKeyframe()
            }
        }

        val now = System.currentTimeMillis()
        if (now - lastStatsTimeMs >= 1000L) {
            val fps = framesDecoded.getAndSet(0)
            val bytes = bytesReceived.getAndSet(0)
            val mbps = (bytes * 8f) / 1_000_000f
            lastStatsTimeMs = now
            onStats(configuredWidth, configuredHeight, fps, mbps)
        }
    }

    private fun initCodecLocked(surface: Surface, width: Int, height: Int) {
        releaseCodecLocked()
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height)
            }
            val mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            mc.configure(format, surface, null, 0)
            mc.start()
            codec = mc
            configuredWidth = width
            configuredHeight = height
            waitingForKeyframe = true
            running = true
            onStats(width, height, 0, 0f)

            drainThread = Thread({
                val info = MediaCodec.BufferInfo()
                while (running) {
                    val active = codec ?: break
                    try {
                        val outIdx = active.dequeueOutputBuffer(info, 12_000)
                        if (outIdx >= 0) {
                            // Immediate zero-delay GPU surface render!
                            active.releaseOutputBuffer(outIdx, true)
                            framesDecoded.incrementAndGet()
                        }
                    } catch (_: IllegalStateException) {
                        break
                    } catch (_: Exception) {
                        // transient
                    }
                }
            }, "duo-h264-decoder").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
        } catch (_: Exception) {
            releaseCodecLocked()
        }
    }

    private fun releaseCodecLocked() {
        running = false
        drainThread?.interrupt()
        drainThread = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
    }

    fun reset() {
        synchronized(lock) {
            releaseCodecLocked()
            waitingForKeyframe = true
        }
    }

    fun release() {
        synchronized(lock) {
            releaseCodecLocked()
            outputSurface = null
        }
    }
}
