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
        ActiveScreenEncoderGuard.claim(this) { stop() }
        stop()
        ActiveScreenEncoderGuard.claim(this) { stop() }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (DuoAccessibilityService.instance == null) return false

        // Strictly preserve exact aspect ratio when capping to 1280px max edge!
        // Previously clamping width & height independently to 1280 squashed 1920x1080 -> 1280x1080
        // (vertical stretch on MiBox/TV) and 992x1600 -> 992x1280 (squashed portrait on MiPad 5).
        val (fitW, fitH) = H264CodecSupport.fitAspectAligned(
            srcW = width.coerceAtLeast(240),
            srcH = height.coerceAtLeast(240),
            maxLong = 1280,
            alignment = 16
        )

        val configured = H264CodecSupport.createConfiguredEncoder(
            reqWidth = fitW,
            reqHeight = fitH,
            fps = fps.coerceIn(10, 30),
            bitrateMbps = bitrateMbps.coerceIn(1.5f, 10f),
            forceSoftware = false
        ) ?: return false

        val mc = configured.codec
        val reqW = configured.width
        val reqH = configured.height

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

        DuoLogger.info("video", "Accessibility H264 fallback encoder started ${reqW}x${reqH} (${configured.codecName}, zero MediaProjection conflict)")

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
                            val bmpW = bmp.width.coerceAtLeast(1)
                            val bmpH = bmp.height.coerceAtLeast(1)
                            val srcAspect = bmpW.toFloat() / bmpH.toFloat()
                            val dstAspect = currentWidth.toFloat() / currentHeight.toFloat()
                            val diff = kotlin.math.abs(srcAspect - dstAspect) / dstAspect.coerceAtLeast(0.1f)
                            if (diff <= 0.035f) {
                                canvas.drawBitmap(bmp, null, destRect, paint)
                            } else {
                                // Never stretch non-uniformly if screenshot aspect differs (e.g., mid-rotation)!
                                canvas.drawColor(android.graphics.Color.BLACK)
                                val fitRect = if (srcAspect > dstAspect) {
                                    val h = (currentWidth / srcAspect).toInt().coerceIn(1, currentHeight)
                                    val top = (currentHeight - h) / 2
                                    Rect(0, top, currentWidth, top + h)
                                } else {
                                    val w = (currentHeight * srcAspect).toInt().coerceIn(1, currentWidth)
                                    val left = (currentWidth - w) / 2
                                    Rect(left, 0, left + w, currentHeight)
                                }
                                canvas.drawBitmap(bmp, null, fitRect, paint)
                            }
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
        ActiveScreenEncoderGuard.release(this)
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
