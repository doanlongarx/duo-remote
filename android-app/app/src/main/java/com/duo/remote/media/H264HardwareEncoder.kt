package com.duo.remote.media

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.view.Surface
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger

class H264HardwareEncoder(
    private val mediaProjection: MediaProjection,
    private val densityDpi: Int,
    private val onEncodedPacket: (ByteArray) -> Unit,
    private val onDisplayStopped: (() -> Unit)? = null
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var drainThread: Thread? = null
    private val seq = AtomicInteger(0)

    @Volatile
    private var running = false

    private var currentWidth = 720
    private var currentHeight = 1600
    private var cachedConfig: ByteArray? = null
    private var lastKeyframeReqMs = 0L

    @Synchronized
    fun start(width: Int, height: Int, fps: Int, bitrateMbps: Float): Boolean {
        stop()
        val reqW = DuoProtocol.alignEven(width, 320, 2560)
        val reqH = DuoProtocol.alignEven(height, 320, 2560)
        val targetFps = fps.coerceIn(15, 120)
        val bitrate = (bitrateMbps * 1_000_000f).toInt().coerceIn(1_500_000, 35_000_000)

        fun buildFormat(w: Int, h: Int, f: Int, br: Int, withLatencyKey: Boolean): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, f)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (withLatencyKey) setInteger(MediaFormat.KEY_LATENCY, 0)
                setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

        // Graceful Qualcomm/Android 9+ configuration fallback ladder preserving exact aspect ratio
        val aspect = reqW.toFloat() / reqH.coerceAtLeast(1).toFloat()
        val safeW = if (reqW >= reqH) minOf(reqW, 1920) else DuoProtocol.alignEven((minOf(reqH, 1920) * aspect).toInt(), 320, 1920)
        val safeH = if (reqH >= reqW) minOf(reqH, 1920) else DuoProtocol.alignEven((minOf(reqW, 1920) / aspect).toInt(), 320, 1920)
        val attempts = listOf(
            Triple(reqW, reqH, buildFormat(reqW, reqH, targetFps, bitrate, true)),
            Triple(reqW, reqH, buildFormat(reqW, reqH, targetFps.coerceAtMost(60), bitrate, false)),
            Triple(safeW, safeH, buildFormat(safeW, safeH, targetFps.coerceAtMost(60), bitrate.coerceAtMost(14_000_000), false))
        )

        var mc: MediaCodec? = null
        var chosenW = reqW
        var chosenH = reqH
        for ((w, h, fmt) in attempts) {
            val candidate = runCatching { MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull() ?: continue
            val ok = runCatching {
                candidate.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            }.getOrDefault(false)
            if (ok) {
                mc = candidate
                chosenW = w
                chosenH = h
                break
            } else {
                runCatching { candidate.release() }
            }
        }
        val activeCodec = mc ?: run {
            DuoLogger.error("video", "Failed to configure any H264 hardware encoder for ${reqW}x${reqH}")
            return false
        }

        currentWidth = chosenW
        currentHeight = chosenH
        cachedConfig = null

        var surface: Surface? = null
        val vdCallback = object : VirtualDisplay.Callback() {
            override fun onStopped() {
                if (running) {
                    DuoLogger.warn("video", "VirtualDisplay DUO-Mirror stopped externally")
                    onDisplayStopped?.invoke()
                }
            }
        }
        val vd: VirtualDisplay? = try {
            surface = activeCodec.createInputSurface()
            activeCodec.start()
            mediaProjection.createVirtualDisplay(
                "DUO-Mirror",
                chosenW,
                chosenH,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                vdCallback,
                android.os.Handler(android.os.Looper.getMainLooper())
            )
        } catch (t: Throwable) {
            DuoLogger.error("video", "H264HardwareEncoder createVirtualDisplay failed: ${t.javaClass.simpleName}: ${t.message}")
            runCatching { activeCodec.stop() }
            runCatching { activeCodec.release() }
            runCatching { surface?.release() }
            return false
        }
        if (vd == null) {
            DuoLogger.error("video", "H264HardwareEncoder createVirtualDisplay returned null")
            runCatching { activeCodec.stop() }
            runCatching { activeCodec.release() }
            runCatching { surface?.release() }
            return false
        }
        DuoLogger.info("video", "Android H264 encoder started ${chosenW}x${chosenH}@${targetFps}fps")

        codec = activeCodec
        inputSurface = surface
        virtualDisplay = vd
        running = true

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

                            var flags = 0 // 0 = Android -> Windows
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
                                    // Always prepend SPS+PPS before IDR so receiver decodes frame #1 with ZERO black flash!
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
        }, "duo-h264-encoder").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
        return true
    }

    fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastKeyframeReqMs < 750L) return
        lastKeyframeReqMs = now
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            codec?.setParameters(params)
        }
    }

    @Synchronized
    fun stop() {
        running = false
        drainThread?.interrupt()
        drainThread = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }
}
