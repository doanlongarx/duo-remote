package com.duo.remote.media

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Universal Zero-Black-Screen H.264 Decoder (All Android Vendors, All Resolutions & Orientations):
 * - Separates configured input dimensions from decoded output crop dimensions so non-16-aligned
 *   resolutions (1080p/1088, 1366x768, 1080x2340, 640x1138) NEVER loop recreating the decoder!
 * - Extracts SPS (csd-0) and PPS (csd-1) from BOTH standalone config packets AND combined SPS+PPS+IDR
 *   keyframes so Huawei Kirin, Samsung Exynos, MediaTek, Amlogic, and Qualcomm decoders render Frame #1.
 * - Automatic 3-tier codec ladder + Silent-Stall Watchdog: if an OEM hardware decoder fails to
 *   configure, rejects an oversized 4K keyframe, or accepts >= 4 frames over 2.2s with 0 rendered output,
 *   seamlessly hot-swaps to Google Software AVC (`c2.android.avc.decoder` / `OMX.google.h264.decoder`)
 *   and replays the cached keyframe immediately.
 */
class H264HardwareDecoder(
    private val onStats: (width: Int, height: Int, fps: Int, bitrateMbps: Float) -> Unit,
    private val onRequestKeyframe: () -> Unit
) {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var outputSurface: Surface? = null
    private var configuredInputWidth = 0
    private var configuredInputHeight = 0
    private var decodedDisplayWidth = 0
    private var decodedDisplayHeight = 0
    private var waitingForKeyframe = true
    private var lastFedSeq = -1
    private var cachedSps: ByteArray? = null
    private var cachedPps: ByteArray? = null
    private var cachedConfig: ByteArray? = null
    private var configuredConfigBytes: ByteArray? = null
    private var cachedKeyPacket: DuoProtocol.VideoPacket? = null
    private var lastKeyframeReqMs = 0L

    private var usingSoftwareDecoder = false
    private var preferSoftwareForSession = false
    private var midStreamStallCount = 0
    private var packetsFedSinceInit = 0
    private var firstInputAfterInitMs = 0L
    private val packetsFedSinceLastRender = AtomicInteger(0)
    private val firstFedWithoutRenderMs = AtomicLong(0L)
    private val framesRenderedSinceInit = AtomicInteger(0)
    private val lastRenderedAtMsAtomic = AtomicLong(0L)

    private val framesDecoded = AtomicInteger(0)
    private val bytesReceived = AtomicLong(0)
    private var lastStatsTimeMs = System.currentTimeMillis()
    private var drainThread: Thread? = null

    @Volatile
    private var running = false

    fun lastRenderedAtMs(): Long = lastRenderedAtMsAtomic.get()

    private fun requestKeyframeThrottled(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastKeyframeReqMs < 500L) return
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
                requestKeyframeThrottled(force = true)
            } else {
                DuoLogger.info("video", "Decoder output surface detached")
            }
        }
        // Replay cached IDR keyframe immediately so Project/Display shows picture in 0ms without black frame!
        pendingKey?.let { feedPacket(it) }
    }

    fun feedPacket(packet: DuoProtocol.VideoPacket) {
        bytesReceived.addAndGet(packet.payload.size.toLong())
        val parsedNals = H264CodecSupport.extractSpsPps(packet.payload)
        val hasBitStreamConfig = parsedNals.sps != null || parsedNals.pps != null
        val isConfig = (packet.flags and DuoProtocol.VIDEO_FLAG_CONFIG) != 0 || hasBitStreamConfig
        val isKey = (packet.flags and DuoProtocol.VIDEO_FLAG_KEYFRAME) != 0 || H264CodecSupport.containsIdr(packet.payload)

        if (parsedNals.sps != null) cachedSps = parsedNals.sps
        if (parsedNals.pps != null) cachedPps = parsedNals.pps
        if (parsedNals.combined != null) {
            cachedConfig = parsedNals.combined
        } else if (isConfig && !isKey) {
            cachedConfig = packet.payload.copyOf()
        }
        if (isKey) {
            cachedKeyPacket = packet
        }

        var replayKeyAfterSwFallback: DuoProtocol.VideoPacket? = null

        synchronized(lock) {
            val surface = outputSurface ?: return
            if (!surface.isValid) return

            val targetW = packet.width.coerceAtLeast(240)
            val targetH = packet.height.coerceAtLeast(240)

            // Silent-Stall Watchdog #1 (Startup): if HW decoder accepted >= 4 frames over 2.2s and rendered ZERO frames,
            // seamlessly hot-swap to universal Google Software AVC decoder (eliminates Kirin/Exynos/MTK/Amlogic black screens!)
            val nowMs = System.currentTimeMillis()
            if (codec != null &&
                !usingSoftwareDecoder &&
                framesRenderedSinceInit.get() == 0 &&
                packetsFedSinceInit >= 4 &&
                firstInputAfterInitMs > 0L &&
                nowMs - firstInputAfterInitMs >= 2200L
            ) {
                DuoLogger.warn(
                    "video",
                    "HW H264 decoder stalled silently (0 frames rendered after $packetsFedSinceInit packets in ${nowMs - firstInputAfterInitMs}ms) — switching to Software AVC fallback"
                )
                preferSoftwareForSession = true
                initCodecLocked(surface, targetW, targetH, forceSoftware = true, minInputSize = maxOf(packet.payload.size * 2, 2 * 1024 * 1024))
                replayKeyAfterSwFallback = cachedKeyPacket
                requestKeyframeThrottled(force = true)
            } else if (codec != null &&
                H264CodecSupport.shouldTriggerMidStreamStallRecovery(
                    framesRenderedSinceInit = framesRenderedSinceInit.get(),
                    packetsFedSinceLastRender = packetsFedSinceLastRender.get(),
                    firstFedWithoutRenderMs = firstFedWithoutRenderMs.get(),
                    nowMs = nowMs
                )
            ) {
                // Silent-Stall Watchdog #2 (Mid-Stream Freeze): if decoder stops emitting output frames despite
                // receiving >= 6 new packets over >= 2.6s, reinitialize decoder (and escalate to SW AVC on repeat!).
                midStreamStallCount++
                val escalateSw = !usingSoftwareDecoder && midStreamStallCount >= 2
                if (escalateSw) preferSoftwareForSession = true
                DuoLogger.warn(
                    "video",
                    "H264 decoder mid-stream freeze (#$midStreamStallCount: 0 output after ${packetsFedSinceLastRender.get()} packets in ${nowMs - firstFedWithoutRenderMs.get()}ms) — ${if (escalateSw) "switching to Software AVC" else "reinitializing decoder"}"
                )
                initCodecLocked(
                    surface = surface,
                    width = targetW,
                    height = targetH,
                    forceSoftware = preferSoftwareForSession,
                    minInputSize = maxOf(packet.payload.size * 2, 2 * 1024 * 1024)
                )
                replayKeyAfterSwFallback = cachedKeyPacket
                requestKeyframeThrottled(force = true)
            }

            val spsPpsChanged = hasBitStreamConfig && H264CodecSupport.hasSpsPpsChanged(configuredConfigBytes, cachedConfig)
            if (codec == null || targetW != configuredInputWidth || targetH != configuredInputHeight || spsPpsChanged) {
                if (!isKey && !isConfig) {
                    requestKeyframeThrottled()
                    return
                }
                initCodecLocked(
                    surface = surface,
                    width = targetW,
                    height = targetH,
                    forceSoftware = preferSoftwareForSession,
                    minInputSize = maxOf(packet.payload.size * 2, 2 * 1024 * 1024)
                )
            }

            if (waitingForKeyframe) {
                if (!isKey && !isConfig) {
                    requestKeyframeThrottled()
                    return
                }
                if (isKey) {
                    waitingForKeyframe = false
                    lastFedSeq = -1
                }
            } else if (!isKey && !isConfig && lastFedSeq >= 0 && packet.seq != ((lastFedSeq + 1) and 0xFFFF)) {
                // Sequence gap detected (16-bit wraparound-safe)! Never feed orphaned P-frames.
                waitingForKeyframe = true
                requestKeyframeThrottled(force = true)
                return
            }

            val mc = codec ?: return
            var data = packet.payload
            val cfg = cachedConfig
            if (isKey && !hasBitStreamConfig && cfg != null) {
                data = ByteArray(cfg.size + packet.payload.size)
                System.arraycopy(cfg, 0, data, 0, cfg.size)
                System.arraycopy(packet.payload, 0, data, cfg.size, packet.payload.size)
            }

            try {
                val inputIndex = mc.dequeueInputBuffer(8_000)
                if (inputIndex >= 0) {
                    val inputBuf = mc.getInputBuffer(inputIndex) ?: return
                    inputBuf.clear()
                    if (data.size <= inputBuf.capacity()) {
                        inputBuf.put(data)
                        val codecFlags = if (isConfig && !isKey) MediaCodec.BUFFER_FLAG_CODEC_CONFIG else 0
                        mc.queueInputBuffer(inputIndex, 0, data.size, packet.timestampUs, codecFlags)
                        if (isKey || !isConfig) {
                            lastFedSeq = packet.seq
                            val fedNow = System.currentTimeMillis()
                            if (firstInputAfterInitMs == 0L) firstInputAfterInitMs = fedNow
                            if (packetsFedSinceLastRender.getAndIncrement() == 0) {
                                firstFedWithoutRenderMs.set(fedNow)
                            }
                            packetsFedSinceInit++
                        }
                    } else {
                        // Oversized 2K/4K keyframe exceeded OEM decoder input buffer! Never drop silently:
                        // return empty buffer and immediately upgrade to Software AVC with larger KEY_MAX_INPUT_SIZE.
                        mc.queueInputBuffer(inputIndex, 0, 0, 0, 0)
                        DuoLogger.warn(
                            "video",
                            "IDR frame (${data.size}B) exceeded decoder buffer (${inputBuf.capacity()}B) — reconfiguring with larger SW decoder"
                        )
                        preferSoftwareForSession = true
                        initCodecLocked(surface, targetW, targetH, forceSoftware = true, minInputSize = data.size * 2)
                        replayKeyAfterSwFallback = cachedKeyPacket
                        requestKeyframeThrottled(force = true)
                    }
                } else if (!isKey && !isConfig) {
                    // Never silently drop a P-frame and keep decoding broken GOPs -> wait cleanly for next IDR!
                    waitingForKeyframe = true
                    requestKeyframeThrottled(force = true)
                    return
                }
            } catch (e: Exception) {
                DuoLogger.warn("video", "Decoder queue error, re-syncing keyframe", e.message ?: "")
                if (!usingSoftwareDecoder) {
                    preferSoftwareForSession = true
                }
                releaseCodecLocked()
                waitingForKeyframe = true
                requestKeyframeThrottled(force = true)
            }
        }

        if (replayKeyAfterSwFallback != null && replayKeyAfterSwFallback !== packet) {
            feedPacket(replayKeyAfterSwFallback!!)
        }

        val now = System.currentTimeMillis()
        if (now - lastStatsTimeMs >= 1000L && decodedDisplayWidth > 0) {
            val fps = framesDecoded.getAndSet(0)
            val bytes = bytesReceived.getAndSet(0)
            val mbps = (bytes * 8f) / 1_000_000f
            lastStatsTimeMs = now
            onStats(decodedDisplayWidth, decodedDisplayHeight, fps, mbps)
        }
    }

    private fun attachCsdBuffers(fmt: MediaFormat) {
        val sps = cachedSps
        val pps = cachedPps
        if (sps != null && pps != null) {
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
            fmt.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        } else {
            val cfg = cachedConfig
            if (cfg != null) {
                fmt.setByteBuffer("csd-0", ByteBuffer.wrap(cfg))
            }
        }
    }

    private fun initCodecLocked(
        surface: Surface,
        width: Int,
        height: Int,
        forceSoftware: Boolean = false,
        minInputSize: Int = 2 * 1024 * 1024
    ) {
        releaseCodecLocked()
        val safeMaxInput = maxOf(width * height * 3 / 2, minInputSize, 2 * 1024 * 1024)

        fun createPrimaryHwFormat(): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_FRAME_RATE, 60)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    setInteger(MediaFormat.KEY_OPERATING_RATE, 60)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                } else {
                    // Vendor low-latency hints for Android 9/10 Qualcomm/Kirin/MTK decoders (Tier 2 bare format safely catches unsupported OEMs)
                    setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                    setInteger("vendor.low-latency.enable", 1)
                }
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, safeMaxInput)
                attachCsdBuffers(this)
            }

        fun createBareFormat(): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, safeMaxInput)
                attachCsdBuffers(this)
            }

        val swName = H264CodecSupport.findSoftwareAvcDecoderName()
        var activeCodec: MediaCodec? = null
        var isSw = false

        // Tier 1: Hardware AVC with low-latency keys + csd-0/csd-1
        if (!forceSoftware) {
            val hw1 = runCatching { MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
            if (hw1 != null) {
                val ok = runCatching {
                    hw1.configure(createPrimaryHwFormat(), surface, null, 0)
                    hw1.start()
                    true
                }.getOrDefault(false)
                if (ok) {
                    activeCodec = hw1
                    isSw = false
                } else {
                    runCatching { hw1.release() }
                }
            }
        }

        // Tier 2: Hardware AVC with bare safe MediaFormat (no vendor latency/operating-rate keys)
        if (activeCodec == null && !forceSoftware) {
            val hw2 = runCatching { MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC) }.getOrNull()
            if (hw2 != null) {
                val ok = runCatching {
                    hw2.configure(createBareFormat(), surface, null, 0)
                    hw2.start()
                    true
                }.getOrDefault(false)
                if (ok) {
                    DuoLogger.warn("video", "H264 HW decoder configured via bare safe MediaFormat (${width}x${height})")
                    activeCodec = hw2
                    isSw = false
                } else {
                    runCatching { hw2.release() }
                }
            }
        }

        // Tier 3: Universal Software AVC (`c2.android.avc.decoder` / `OMX.google.h264.decoder`)
        if (activeCodec == null) {
            val sw = runCatching {
                if (swName != null) MediaCodec.createByCodecName(swName)
                else MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }.getOrNull()
            if (sw != null) {
                val ok = runCatching {
                    sw.configure(createBareFormat(), surface, null, 0)
                    sw.start()
                    true
                }.getOrDefault(false)
                if (ok) {
                    DuoLogger.warn("video", "H264 decoder fell back to universal Software AVC (${swName ?: "default"}) for ${width}x${height}")
                    activeCodec = sw
                    isSw = true
                } else {
                    runCatching { sw.release() }
                }
            }
        }

        if (activeCodec == null) {
            DuoLogger.error("video", "All H264 decoder tiers failed for ${width}x${height}")
            return
        }

        codec = activeCodec
        configuredInputWidth = width
        configuredInputHeight = height
        configuredConfigBytes = cachedConfig?.copyOf()
        decodedDisplayWidth = width
        decodedDisplayHeight = height
        usingSoftwareDecoder = isSw
        packetsFedSinceInit = 0
        firstInputAfterInitMs = 0L
        packetsFedSinceLastRender.set(0)
        firstFedWithoutRenderMs.set(0L)
        framesRenderedSinceInit.set(0)
        lastFedSeq = -1
        waitingForKeyframe = true
        running = true
        val codecLabel = runCatching { activeCodec.name }.getOrDefault(if (isSw) "sw-avc" else "hw-avc")
        DuoLogger.info("video", "Android H264 decoder active ($codecLabel) ${width}x${height}")

        drainThread = Thread({
            val info = MediaCodec.BufferInfo()
            var firstFrameNotified = false
            var reportedW = width
            var reportedH = height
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
                            // CRITICAL: NEVER overwrite configuredInputWidth/Height! Keep display crop separate so
                            // 1080 vs 1088 or 1366 vs 1360 never triggers an infinite decoder recreation loop!
                            decodedDisplayWidth = cropW
                            decodedDisplayHeight = cropH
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
                                    decodedDisplayWidth = cropW
                                    decodedDisplayHeight = cropH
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
                        framesRenderedSinceInit.incrementAndGet()
                        packetsFedSinceLastRender.set(0)
                        firstFedWithoutRenderMs.set(0L)
                        lastRenderedAtMsAtomic.set(System.currentTimeMillis())
                        val n = framesDecoded.incrementAndGet()
                        if (!firstFrameNotified && n >= 1) {
                            firstFrameNotified = true
                            DuoLogger.info("video", "First frame rendered ${decodedDisplayWidth}x${decodedDisplayHeight} ($codecLabel)")
                            onStats(decodedDisplayWidth, decodedDisplayHeight, 1, 0f)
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
    }

    private fun releaseCodecLocked() {
        running = false
        val dt = drainThread
        drainThread = null
        val c = codec
        codec = null
        if (dt == null && c == null) return
        val teardown = Thread({
            dt?.interrupt()
            runCatching { dt?.join(150L) }
            runCatching { c?.stop() }
            runCatching { c?.release() }
        }, "duo-h264-dec-stop").apply {
            isDaemon = true
            start()
        }
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runCatching { teardown.join(450L) }
        }
    }

    fun reset() {
        synchronized(lock) {
            releaseCodecLocked()
            configuredInputWidth = 0
            configuredInputHeight = 0
            decodedDisplayWidth = 0
            decodedDisplayHeight = 0
            cachedSps = null
            cachedPps = null
            cachedConfig = null
            configuredConfigBytes = null
            cachedKeyPacket = null
            waitingForKeyframe = true
            lastFedSeq = -1
            preferSoftwareForSession = false
            usingSoftwareDecoder = false
            midStreamStallCount = 0
            packetsFedSinceInit = 0
            firstInputAfterInitMs = 0L
            packetsFedSinceLastRender.set(0)
            firstFedWithoutRenderMs.set(0L)
            framesRenderedSinceInit.set(0)
            lastKeyframeReqMs = 0L
        }
    }

    fun release() {
        synchronized(lock) {
            releaseCodecLocked()
            outputSurface = null
            cachedSps = null
            cachedPps = null
            cachedConfig = null
            cachedKeyPacket = null
        }
    }
}
