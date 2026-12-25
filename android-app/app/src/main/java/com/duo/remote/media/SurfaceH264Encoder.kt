package com.duo.remote.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Surface
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger

/**
 * Independent Surface-backed Hardware H.264 Encoder for Android Multi-Display Extend.
 * Each connected extended client (#2, #3, #4, ..., #N) gets its OWN MediaCodec instance
 * and its OWN input Surface bound to an independent VirtualDisplay + Presentation!
 */
class SurfaceH264Encoder(
    private val displayIndex: Int,
    private val onEncodedPacket: (ByteArray) -> Unit
) {
    private var codec: MediaCodec? = null
    var inputSurface: Surface? = null
        private set
    private var drainThread: Thread? = null
    private val seq = AtomicInteger(0)

    @Volatile
    private var running = false
    var actualWidth: Int = 1280
        private set
    var actualHeight: Int = 720
        private set
    private var currentWidth = 1280
    private var currentHeight = 720
    private var cachedConfig: ByteArray? = null
    private var lastKeyframeReqMs = 0L

    @Synchronized
    fun start(width: Int, height: Int, fps: Int = 60, bitrateMbps: Float = 8f): Surface? {
        stop()
        // Strictly preserve exact aspect ratio when capping to 1920px max edge across every display ratio!
        val (fitW, fitH) = H264CodecSupport.fitAspectAligned(
            srcW = width.coerceAtLeast(240),
            srcH = height.coerceAtLeast(240),
            maxLong = 1920,
            alignment = 16
        )
        val configured = H264CodecSupport.createConfiguredEncoder(
            reqWidth = fitW,
            reqHeight = fitH,
            fps = fps.coerceIn(15, 60),
            bitrateMbps = bitrateMbps.coerceIn(2f, 20f),
            forceSoftware = false
        ) ?: return null

        val activeCodec = configured.codec
        val chosenW = configured.width
        val chosenH = configured.height

        currentWidth = chosenW
        currentHeight = chosenH
        actualWidth = chosenW
        actualHeight = chosenH
        cachedConfig = null
        val surface = try {
            val s = activeCodec.createInputSurface()
            activeCodec.start()
            s
        } catch (t: Throwable) {
            DuoLogger.error("video", "SurfaceH264Encoder start failed: ${t.message}")
            runCatching { activeCodec.stop() }
            runCatching { activeCodec.release() }
            return null
        }

        codec = activeCodec
        inputSurface = surface
        running = true

        DuoLogger.info("video", "Started independent Android Display #$displayIndex H264 encoder ${chosenW}x${chosenH}@${configured.fps}fps (${configured.codecName})")

        drainThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (running) {
                val active = codec ?: break
                try {
                    val idx = active.dequeueOutputBuffer(info, 15_000)
                    if (idx >= 0) {
                        val outBuf = active.getOutputBuffer(idx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val payload = ByteArray(info.size)
                            outBuf.get(payload)

                            var flags = DuoProtocol.VIDEO_FLAG_WIN_TO_AND
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (isConfig) {
                                cachedConfig = payload.copyOf()
                                flags = flags or DuoProtocol.VIDEO_FLAG_CONFIG
                            }
                            var finalPayload = payload
                            if (isKey) {
                                flags = flags or DuoProtocol.VIDEO_FLAG_KEYFRAME
                                val cfg = cachedConfig
                                if (!isConfig && cfg != null) {
                                    finalPayload = ByteArray(cfg.size + payload.size)
                                    System.arraycopy(cfg, 0, finalPayload, 0, cfg.size)
                                    System.arraycopy(payload, 0, finalPayload, cfg.size, payload.size)
                                    flags = flags or DuoProtocol.VIDEO_FLAG_CONFIG
                                }
                            }

                            val packet = DuoProtocol.packVideoFrame(
                                payload = finalPayload,
                                width = currentWidth,
                                height = currentHeight,
                                seq = seq.getAndIncrement(),
                                timestampUs = System.nanoTime() / 1000L,
                                flags = flags
                            )
                            onEncodedPacket(packet)
                        }
                        active.releaseOutputBuffer(idx, false)
                    }
                } catch (_: IllegalStateException) {
                    break
                } catch (_: Exception) {
                    // transient
                }
            }
        }, "DUO-ExtEnc-$displayIndex").apply { start() }

        return surface
    }

    fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastKeyframeReqMs < 600L) return
        lastKeyframeReqMs = now
        runCatching {
            val b = Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }
            codec?.setParameters(b)
        }
    }

    @Synchronized
    fun stop() {
        running = false
        runCatching { drainThread?.interrupt() }
        drainThread = null
        runCatching { codec?.signalEndOfInputStream() }
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
        cachedConfig = null
    }
}
