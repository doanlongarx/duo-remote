package com.duo.remote.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Flicker-Free Hardware H.264 Decoder:
 * - Throttles keyframe requests (min 1500ms spacing) to eliminate initial-connect keyframe storms!
 * - Caches SPS+PPS config NALs and prepends onto first IDR so frame #1 renders immediately without black flashing!
 * - Stable surface lifecycle (works cleanly with TextureView inside Jetpack Compose without SurfaceView hole flicker!).
 */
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
    private var cachedConfig: ByteArray? = null
    private var cachedKeyPacket: DuoProtocol.VideoPacket? = null
    private var lastKeyframeReqMs = 0L

    private val framesDecoded = AtomicInteger(0)
    private val bytesReceived = AtomicLong(0)
    private var lastStatsTimeMs = System.currentTimeMillis()
    private var drainThread: Thread? = null

    @Volatile
    private var running = false

    private fun requestKeyframeThrottled() {
        val now = System.currentTimeMillis()
        if (now - lastKeyframeReqMs < 1500L) return
        lastKeyframeReqMs = now
        onRequestKeyframe()
    }

    fun attachSurface(surface: Surface?) {
        var pendingKey: DuoProtocol.VideoPacket? = null
        synchronized(lock) {
            if (outputSurface === surface) return
            releaseCodecLocked()
            outputSurface = surface
            waitingForKeyframe = true
            if (surface != null && surface.isValid) {
                DuoLogger.info("video", "Decoder output surface attached")
                lastKeyframeReqMs = 0L
                pendingKey = cachedKeyPacket
                requestKeyframeThrottled()
            } else {
                DuoLogger.info("video", "Decoder output surface detached")
            }
        }
        // Replay cached IDR keyframe immediately so Project/Display shows picture in 0ms without black frame!
        pendingKey?.let { feedPacket(it) }
    }

    fun feedPacket(packet: DuoProtocol.VideoPacket) {
        bytesReceived.addAndGet(packet.payload.size.toLong())
        val isKey = (packet.flags and DuoProtocol.VIDEO_FLAG_KEYFRAME) != 0
        val isConfig = (packet.flags and DuoProtocol.VIDEO_FLAG_CONFIG) != 0

        if (isConfig && !isKey) {
            cachedConfig = packet.payload.copyOf()
        } else if (isKey) {
            cachedKeyPacket = packet
        }

        synchronized(lock) {
            val surface = outputSurface ?: return
            if (!surface.isValid) return

            val targetW = packet.width.coerceAtLeast(320)
            val targetH = packet.height.coerceAtLeast(240)

            if (codec == null || targetW != configuredWidth || targetH != configuredHeight) {
                if (!isKey && !isConfig) {
                    requestKeyframeThrottled()
                    return
                }
                initCodecLocked(surface, targetW, targetH)
            }

            if (waitingForKeyframe) {
                if (!isKey && !isConfig) {
                    requestKeyframeThrottled()
                    return
                }
                if (isKey) waitingForKeyframe = false
            }

            val mc = codec ?: return
            var data = packet.payload
            val cfg = cachedConfig
            if (isKey && !isConfig && cfg != null) {
                data = ByteArray(cfg.size + packet.payload.size)
                System.arraycopy(cfg, 0, data, 0, cfg.size)
                System.arraycopy(packet.payload, 0, data, cfg.size, packet.payload.size)
            }

            try {
                // Keep WS receive thread responsive: never block 10ms waiting for a full decoder queue
                val inputIndex = mc.dequeueInputBuffer(2_000)
                if (inputIndex >= 0) {
                    val inputBuf = mc.getInputBuffer(inputIndex) ?: return
                    inputBuf.clear()
                    if (data.size <= inputBuf.capacity()) {
                        inputBuf.put(data)
                        val codecFlags = if (isConfig && !isKey) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                        mc.queueInputBuffer(inputIndex, 0, data.size, packet.timestampUs, codecFlags)
                    } else {
                        mc.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                    }
                } else if (!isKey && !isConfig) {
                    // Drop stale non-keyframe under backlog rather than building lag!
                    return
                }
            } catch (e: Exception) {
                DuoLogger.warn("video", "Decoder queue error, re-syncing keyframe", e.message ?: "")
                releaseCodecLocked()
                waitingForKeyframe = true
                requestKeyframeThrottled()
            }
        }

        val now = System.currentTimeMillis()
        if (now - lastStatsTimeMs >= 1000L && configuredWidth > 0) {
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
            val primaryFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    setInteger(MediaFormat.KEY_OPERATING_RATE, 60)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(width * height, 1024 * 1024))
            }
            var mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try {
                mc.configure(primaryFormat, surface, null, 0)
            } catch (vendorEx: Exception) {
                runCatching { mc.release() }
                DuoLogger.warn("video", "Retrying H264 decoder with safe MediaFormat for ${width}x${height}", vendorEx.message ?: "")
                mc = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                val safeFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
                mc.configure(safeFormat, surface, null, 0)
            }
            mc.start()
            codec = mc
            configuredWidth = width
            configuredHeight = height
            waitingForKeyframe = true
            running = true
            DuoLogger.info("video", "Android H264 decoder configured ${width}x${height}")

            drainThread = Thread({
                val info = MediaCodec.BufferInfo()
                var firstFrameNotified = false
                var reportedW = configuredWidth
                var reportedH = configuredHeight
                while (running) {
                    val active = codec ?: break
                    try {
                        var latestIdx = active.dequeueOutputBuffer(info, 8_000)
                        if (latestIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            val fmt = active.outputFormat
                            val rawW = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else reportedW
                            val rawH = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else reportedH
                            val cropW = if (fmt.containsKey("crop-left") && fmt.containsKey("crop-right")) {
                                fmt.getInteger("crop-right") - fmt.getInteger("crop-left") + 1
                            } else rawW
                            val cropH = if (fmt.containsKey("crop-top") && fmt.containsKey("crop-bottom")) {
                                fmt.getInteger("crop-bottom") - fmt.getInteger("crop-top") + 1
                            } else rawH
                            if (cropW > 0 && cropH > 0 && (cropW != reportedW || cropH != reportedH)) {
                                reportedW = cropW
                                reportedH = cropH
                                configuredWidth = cropW
                                configuredHeight = cropH
                                onStats(cropW, cropH, maxOf(1, framesDecoded.get()), 0f)
                            }
                            continue
                        }
                        if (latestIdx >= 0) {
                            // Zero-lag frame-skip: if MediaTek/Qualcomm decoder buffered multiple frames,
                            // discard older queued frames and render ONLY the freshest frame immediately!
                            while (true) {
                                val nextIdx = active.dequeueOutputBuffer(info, 0)
                                if (nextIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                                    val fmt = active.outputFormat
                                    val cropW = if (fmt.containsKey("crop-left") && fmt.containsKey("crop-right")) {
                                        fmt.getInteger("crop-right") - fmt.getInteger("crop-left") + 1
                                    } else if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else reportedW
                                    val cropH = if (fmt.containsKey("crop-top") && fmt.containsKey("crop-bottom")) {
                                        fmt.getInteger("crop-bottom") - fmt.getInteger("crop-top") + 1
                                    } else if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else reportedH
                                    if (cropW > 0 && cropH > 0 && (cropW != reportedW || cropH != reportedH)) {
                                        reportedW = cropW
                                        reportedH = cropH
                                        configuredWidth = cropW
                                        configuredHeight = cropH
                                        onStats(cropW, cropH, maxOf(1, framesDecoded.get()), 0f)
                                    }
                                } else if (nextIdx >= 0) {
                                    active.releaseOutputBuffer(latestIdx, false)
                                    latestIdx = nextIdx
                                    framesDecoded.incrementAndGet()
                                } else {
                                    break
                                }
                            }
                            active.releaseOutputBuffer(latestIdx, true)
                            val n = framesDecoded.incrementAndGet()
                            if (!firstFrameNotified && n >= 1) {
                                firstFrameNotified = true
                                DuoLogger.info("video", "First frame rendered ${configuredWidth}x${configuredHeight}")
                                onStats(configuredWidth, configuredHeight, 1, 0f)
                            }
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
        } catch (e: Exception) {
            DuoLogger.error("video", "Decoder init failed (${width}x${height})", e.message ?: "")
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
            configuredWidth = 0
            configuredHeight = 0
            cachedConfig = null
            cachedKeyPacket = null
            waitingForKeyframe = true
            lastKeyframeReqMs = 0L
        }
    }

    fun release() {
        synchronized(lock) {
            releaseCodecLocked()
            outputSurface = null
            cachedConfig = null
            cachedKeyPacket = null
        }
    }
}
