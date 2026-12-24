package com.duo.remote.media

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.view.Surface
import com.duo.remote.control.DuoAccessibilityService
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Zero-Conflict Android 11+ (API 30+) H.264 Screen Encoder backed by AccessibilityService.takeScreenshot().
 *
 * Used automatically when another persistent app (such as USB DAC Bridge on Android TV) repeatedly
 * claims Android's single system-wide MediaProjection slot. Feeds standard H.264 NALUs over the
 * exact same DuoProtocol video channel with zero MediaProjection conflict or permission popups.
 */
class AccessibilityH264Encoder(
    private val onEncodedPacket: (ByteArray) -> Unit
) {
    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var drainThread: Thread? = null
    private var captureThread: Thread? = null
    private val seq = AtomicInteger(0)

    @Volatile
    private var running = false

    private var currentWidth = 1280
    private var currentHeight = 720
    private var cachedConfig: ByteArray? = null
    private var lastKeyframeReqMs = 0L

    @Synchronized
    fun start(width: Int, height: Int, fps: Int, bitrateMbps: Float): Boolean {
        stop()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (DuoAccessibilityService.instance == null) return false

        val reqW = DuoProtocol.alignEven(width.coerceAtMost(1280), 320, 1920)
        val reqH = DuoProtocol.alignEven(height.coerceAtMost(1280), 240, 1920)
        val targetFps = fps.coerceIn(10, 30)
        val bitrate = (bitrateMbps * 1_000_000f).toInt().coerceIn(1_500_000, 10_000_000)

        fun buildFormat(w: Int, h: Int, f: Int, br: Int): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, f)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
            }

        val mc = runCatching {
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            c.configure(buildFormat(reqW, reqH, targetFps, bitrate), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            c
        }.getOrNull() ?: return false

        val surface = try {
            val s = mc.createInputSurface()
            mc.start()
            s
        } catch (t: Throwable) {
            DuoLogger.error("video", "AccessibilityH264Encoder start failed: ${t.message}")
            runCatching { mc.stop() }
            runCatching { mc.release() }
            return false
        }

        currentWidth = reqW
        currentHeight = reqH
        cachedConfig = null
        codec = mc
        inputSurface = surface
        running = true

        DuoLogger.info("video", "Accessibility H264 fallback encoder started ${reqW}x${reqH} (zero MediaProjection conflict)")

        drainThread = Thread({
            val info = MediaCodec.BufferInfo()
            while (running) {
                val active = codec ?: break
                try {
                    val idx = active.dequeueOutputBuffer(info, 20_000)
                    if (idx >= 0) {
                        val outBuf = active.getOutputBuffer(idx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val payload = ByteArray(info.size)
                            outBuf.get(payload)

                            var flags = 0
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
        }, "duo-a11y-h264-drain").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }

        captureThread = Thread({
            val destRect = Rect(0, 0, currentWidth, currentHeight)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var intervalMs = 110L
            var rateLimitLogged = false
            var consecutiveSuccess = 0
            while (running) {
                val t0 = System.currentTimeMillis()
                val a11y = DuoAccessibilityService.instance
                val surf = inputSurface
                if (a11y == null || surf == null || !surf.isValid) {
                    try { Thread.sleep(250L) } catch (_: InterruptedException) { break }
                    continue
                }
                val latch = CountDownLatch(1)
                val bmpRef = AtomicReference<Bitmap?>(null)
                val errRef = AtomicInteger(0)
                a11y.captureDisplayBitmap { bmp, err ->
                    bmpRef.set(bmp)
                    errRef.set(err)
                    latch.countDown()
                }
                val finished = try {
                    latch.await(1500L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running) {
                    bmpRef.getAndSet(null)?.recycle()
                    break
                }
                val bmp = bmpRef.getAndSet(null)
                val err = errRef.get()
                if (finished && bmp != null) {
                    consecutiveSuccess++
                    try {
                        val canvas = surf.lockCanvas(null)
                        try {
                            canvas.drawBitmap(bmp, null, destRect, paint)
                        } finally {
                            surf.unlockCanvasAndPost(canvas)
                        }
                    } catch (_: Throwable) {
                        // surface released
                    } finally {
                        runCatching { bmp.recycle() }
                    }
                    if (consecutiveSuccess >= 15 && intervalMs > 120L) {
                        // Gently probe slightly faster cadence if OS allows it
                        intervalMs = (intervalMs - 40L).coerceAtLeast(120L)
                        consecutiveSuccess = 0
                    }
                } else if (err == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                    consecutiveSuccess = 0
                    intervalMs = (intervalMs + 140L).coerceAtMost(1060L)
                    if (!rateLimitLogged) {
                        rateLimitLogged = true
                        DuoLogger.info("video", "Accessibility screenshot cadence adapted to ${intervalMs}ms")
                    }
                } else {
                    consecutiveSuccess = 0
                }
                val elapsed = System.currentTimeMillis() - t0
                val sleepMs = (intervalMs - elapsed).coerceAtLeast(25L)
                try {
                    Thread.sleep(sleepMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "duo-a11y-capture").apply {
            start()
        }
        return true
    }

    fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastKeyframeReqMs < 600L) return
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
        captureThread?.interrupt()
        captureThread = null
        drainThread?.interrupt()
        drainThread = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { inputSurface?.release() }
        inputSurface = null
    }
}
