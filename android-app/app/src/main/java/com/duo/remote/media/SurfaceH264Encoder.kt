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
    private var currentWidth = 1280
    private var currentHeight = 720
    private var cachedConfig: ByteArray? = null
    private var lastKeyframeReqMs = 0L

    @Synchronized
    fun start(width: Int, height: Int, fps: Int = 60, bitrateMbps: Float = 8f): Surface? {
        stop()
        val reqW = DuoProtocol.alignEven(width, 320, 1920)
        val reqH = DuoProtocol.alignEven(height, 320, 1920)
        val targetFps = fps.coerceIn(15, 60)
        val bitrate = (bitrateMbps * 1_000_000f).toInt().coerceIn(2_000_000, 20_000_000)

        fun buildFmt(w: Int, h: Int, f: Int, br: Int, withLatency: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, f)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (withLatency) setInteger(MediaFormat.KEY_LATENCY, 0)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

        val attempts = listOf(
            Triple(reqW, reqH, buildFmt(reqW, reqH, targetFps, bitrate, true)),
            Triple(reqW, reqH, buildFmt(reqW, reqH, 60, bitrate.coerceAtMost(10_000_000), false)),
            Triple(1280, 720, buildFmt(1280, 720, 30, 6_000_000, false))
        )

        var mc: MediaCodec? = null
        var chosenW = reqW
        var chosenH = reqH
        for ((w, h, fmt) in attempts) {
            val cand = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
            val ok = runCatching {
                cand.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            }.getOrDefault(false)
            if (ok) {
                mc = cand
                chosenW = w
                chosenH = h
                break
            } else {
                runCatching { cand.release() }
            }
        }
        val activeCodec = mc ?: return null

        currentWidth = chosenW
        currentHeight = chosenH
        cachedConfig = null
        val surface = activeCodec.createInputSurface()
        activeCodec.start()

        codec = activeCodec
        inputSurface = surface
        running = true

        DuoLogger.info("video", "Started independent Android Display #$displayIndex H264 encoder ${chosenW}x${chosenH}@${targetFps}fps")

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
