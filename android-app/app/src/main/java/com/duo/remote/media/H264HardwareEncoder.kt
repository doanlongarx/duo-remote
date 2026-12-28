package com.duo.remote.media

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Surface
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.util.concurrent.atomic.AtomicInteger

/**
 * Universal Android H.264 Screen Encoder:
 * - Uses 16-pixel macroblock alignment + HW -> downscale -> Software AVC fallback ladder so EVERY
 *   Android brand (Huawei/Kirin, Xiaomi/MIUI/MiTV, Samsung/Exynos, HTC, Qualcomm, MediaTek) and
 *   EVERY resolution/orientation (portrait, landscape, ultrawide, 4K) encodes reliably.
 * - Includes a Zero-Output Watchdog: if an OEM hardware encoder silently produces 0 frames for 2.5s
 *   (common on portrait/odd sizes), automatically retries on universal Software AVC or signals
 *   `onDisplayStopped` for zero-conflict Accessibility H.264 failover.
 */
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
    private var watchdogRunnable: Runnable? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val seq = AtomicInteger(0)
    private val emittedFrames = AtomicInteger(0)

    @Volatile
    private var running = false

    private var currentWidth = 720
    private var currentHeight = 1600
    private var currentFps = 60
    private var currentBitrateMbps = 10f
    private var usingSoftware = false
    private var cachedConfig: ByteArray? = null
    private var lastKeyframeReqMs = 0L

    @Synchronized
    fun start(width: Int, height: Int, fps: Int, bitrateMbps: Float, forceSoftware: Boolean = false): Boolean {
        ActiveScreenEncoderGuard.claim(this) { stop() }
        stop()
        ActiveScreenEncoderGuard.claim(this) { stop() }
        currentFps = fps.coerceIn(15, 120)
        currentBitrateMbps = bitrateMbps.coerceIn(1.5f, 30f)

        val configured = H264CodecSupport.createConfiguredEncoder(
            reqWidth = width,
            reqHeight = height,
            fps = currentFps,
            bitrateMbps = currentBitrateMbps,
            forceSoftware = forceSoftware
        ) ?: run {
            DuoLogger.error("video", "All H264 encoders failed for ${width}x${height}")
            return false
        }

        val activeCodec = configured.codec
        val chosenW = configured.width
        val chosenH = configured.height
        usingSoftware = configured.isSoftware
        currentWidth = chosenW
        currentHeight = chosenH
        cachedConfig = null
        emittedFrames.set(0)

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
                mainHandler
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
        DuoLogger.info(
            "video",
            "Android H264 encoder started ${chosenW}x${chosenH}@${configured.fps}fps (${configured.codecName})"
        )

        codec = activeCodec
        inputSurface = surface
        virtualDisplay = vd
        running = true

        drainThread = Thread({
            val info = MediaCodec.BufferInfo()
            var basePtsUs = -1L
            var lastPtsUs = 0L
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

                            val parsed = H264CodecSupport.extractSpsPps(payload)
                            val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0 ||
                                H264CodecSupport.containsIdr(payload)
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0 ||
                                parsed.combined != null

                            if (parsed.combined != null) {
                                cachedConfig = parsed.combined
                            } else if (isConfig && !isKey) {
                                cachedConfig = payload.copyOf()
                            }

                            var flags = 0 // 0 = Android -> Receiver
                            if (isConfig) flags = flags or DuoProtocol.VIDEO_FLAG_CONFIG
                            var finalPayload = payload
                            if (isKey) {
                                flags = flags or DuoProtocol.VIDEO_FLAG_KEYFRAME
                                val cfg = cachedConfig
                                if (parsed.combined == null && cfg != null) {
                                    // Always prepend SPS+PPS before IDR so receiver decodes frame #1 with ZERO black flash!
                                    finalPayload = ByteArray(cfg.size + payload.size)
                                    System.arraycopy(cfg, 0, finalPayload, 0, cfg.size)
                                    System.arraycopy(payload, 0, finalPayload, cfg.size, payload.size)
                                    flags = flags or DuoProtocol.VIDEO_FLAG_CONFIG
                                }
                            }

                            // Use MediaCodec's real monotonic PTS (prevents presentation-order jitter on every chipset!)
                            val rawPts = if (info.presentationTimeUs > 0L) info.presentationTimeUs else (System.nanoTime() / 1000L)
                            if (basePtsUs < 0L) basePtsUs = rawPts
                            val normPts = (rawPts - basePtsUs).coerceAtLeast(lastPtsUs + 1L)
                            lastPtsUs = normPts

                            val packet = DuoProtocol.packVideoFrame(
                                payload = finalPayload,
                                width = currentWidth,
                                height = currentHeight,
                                seq = seq.getAndIncrement(),
                                timestampUs = normPts,
                                flags = flags
                            )
                            emittedFrames.incrementAndGet()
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

        // Zero-Output Watchdog: detect OEM HW encoders that accept start() but emit 0 packets (e.g. portrait bug)
        val wd = Runnable {
            if (!running || emittedFrames.get() > 0) return@Runnable
            requestKeyframe()
            val wd2 = Runnable {
                if (!running || emittedFrames.get() > 0) return@Runnable
                if (!usingSoftware) {
                    DuoLogger.warn("video", "HW H264 encoder emitted 0 frames in 2.6s — retrying with universal Software AVC encoder")
                    Thread({
                        val swOk = start(width, height, currentFps, currentBitrateMbps, forceSoftware = true)
                        if (!swOk) onDisplayStopped?.invoke()
                    }, "duo-enc-sw-fallback").start()
                } else {
                    DuoLogger.warn("video", "SW H264 MediaProjection encoder still emitted 0 frames — notifying fallback")
                    onDisplayStopped?.invoke()
                }
            }
            watchdogRunnable = wd2
            mainHandler.postDelayed(wd2, 1400L)
        }
        watchdogRunnable = wd
        mainHandler.postDelayed(wd, 1200L)
        return true
    }

    fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastKeyframeReqMs < 350L) return
        lastKeyframeReqMs = now
        runCatching {
            val params = Bundle().apply {
                putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            }
            codec?.setParameters(params)
        }
    }

    fun stop() {
        ActiveScreenEncoderGuard.release(this)
        val dt: Thread?
        val vd: VirtualDisplay?
        val c: MediaCodec?
        val surf: Surface?
        synchronized(this) {
            running = false
            watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            watchdogRunnable = null
            dt = drainThread
            drainThread = null
            vd = virtualDisplay
            virtualDisplay = null
            c = codec
            codec = null
            surf = inputSurface
            inputSurface = null
        }
        if (dt == null && vd == null && c == null && surf == null) return
        val teardown = Thread({
            dt?.interrupt()
            runCatching { vd?.release() }
            runCatching { dt?.join(180L) }
            runCatching { c?.stop() }
            runCatching { c?.release() }
            runCatching { surf?.release() }
        }, "duo-h264-enc-stop").apply {
            isDaemon = true
            start()
        }
        // NEVER block Android UI Main Thread on Qualcomm/OEM MediaCodec.stop() (prevents ANR!)
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { teardown.join(550L) }
        }
    }
}
