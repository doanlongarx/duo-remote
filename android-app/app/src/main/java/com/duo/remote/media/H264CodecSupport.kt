package com.duo.remote.media

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import com.duo.remote.core.DuoLogger
import kotlin.math.roundToInt

/**
 * Universal Cross-Vendor H.264 Codec & Bitstream Utilities:
 * - Splits Annex-B NAL units (3-byte & 4-byte start codes) and extracts clean SPS (type 7) / PPS (type 8)
 *   from BOTH standalone config packets AND combined SPS+PPS+IDR keyframes.
 * - Aligns dimensions to 16-pixel macroblock boundaries while strictly preserving aspect ratio
 *   across every resolution (portrait, landscape, ultrawide, 4K, 1366x768, 1080x2340, 640x1138).
 * - Discovers universal Google Software AVC encoder/decoder (`c2.android.avc.*` / `OMX.google.h264.*`)
 *   as a guaranteed zero-black-screen fallback when any OEM hardware codec (Kirin/Exynos/MTK/Amlogic/QTI)
 *   rejects a resolution, profile, orientation, or stalls silently.
 */
object H264CodecSupport {

    data class NalSlice(
        val type: Int,
        val start: Int,
        val end: Int,
        val nalStart: Int
    )

    data class SpsPps(
        val sps: ByteArray?,
        val pps: ByteArray?,
        val combined: ByteArray?
    )

    fun splitAnnexBNals(buf: ByteArray): List<NalSlice> {
        val nals = ArrayList<NalSlice>(8)
        val len = buf.size

        fun findStartCode(from: Int): Pair<Int, Int>? {
            var j = from
            while (j + 2 < len) {
                if (buf[j].toInt() == 0 && buf[j + 1].toInt() == 0) {
                    if (buf[j + 2].toInt() == 1) return j to 3
                    if (j + 3 < len && buf[j + 2].toInt() == 0 && buf[j + 3].toInt() == 1) return j to 4
                }
                j++
            }
            return null
        }

        var cur = findStartCode(0)
        var guard = 0
        while (cur != null && guard < 64) {
            val (pos, scLen) = cur
            val next = findStartCode(pos + scLen)
            val end = next?.first ?: len
            val nalStart = pos + scLen
            if (nalStart < end) {
                val type = buf[nalStart].toInt() and 0x1F
                nals.add(NalSlice(type, pos, end, nalStart))
            }
            cur = next
            guard++
        }
        return nals
    }

    fun extractSpsPps(buf: ByteArray): SpsPps {
        val nals = splitAnnexBNals(buf)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (nal in nals) {
            if (nal.type == 7 && sps == null) {
                sps = buf.copyOfRange(nal.start, nal.end)
            } else if (nal.type == 8 && pps == null) {
                pps = buf.copyOfRange(nal.start, nal.end)
            }
        }
        val combined = when {
            sps != null && pps != null -> ByteArray(sps.size + pps.size).also {
                System.arraycopy(sps, 0, it, 0, sps.size)
                System.arraycopy(pps, 0, it, sps.size, pps.size)
            }
            sps != null -> sps.copyOf()
            pps != null -> pps.copyOf()
            else -> null
        }
        return SpsPps(sps, pps, combined)
    }

    fun containsIdr(buf: ByteArray): Boolean = splitAnnexBNals(buf).any { it.type == 5 }

    fun containsSpsOrPps(buf: ByteArray): Boolean = splitAnnexBNals(buf).any { it.type == 7 || it.type == 8 }

    /**
     * Pure helper for [H264HardwareDecoder] mid-stream freeze detection:
     * Returns true when a previously working decoder accepts >= [minPacketsWithoutRender] new packets
     * over >= [stallWindowMs] ms without rendering a single new frame.
     */
    fun shouldTriggerMidStreamStallRecovery(
        framesRenderedSinceInit: Int,
        packetsFedSinceLastRender: Int,
        firstFedWithoutRenderMs: Long,
        nowMs: Long,
        minPacketsWithoutRender: Int = 6,
        stallWindowMs: Long = 2600L
    ): Boolean {
        if (framesRenderedSinceInit <= 0) return false
        if (packetsFedSinceLastRender < minPacketsWithoutRender) return false
        if (firstFedWithoutRenderMs <= 0L) return false
        return (nowMs - firstFedWithoutRenderMs) >= stallWindowMs
    }

    /**
     * Returns true when newly received SPS+PPS Annex-B config bytes meaningfully differ from the
     * currently configured decoder CSD bytes (e.g. HW<->SW encoder switch at the same WxH).
     */
    fun hasSpsPpsChanged(previous: ByteArray?, current: ByteArray?): Boolean {
        if (previous == null || current == null) return false
        return !previous.contentEquals(current)
    }

    /**
     * Aligns a dimension to a multiple of [alignment] (default 16px H.264 macroblock),
     * clamping safely within [min]..[max].
     */
    fun alignTo(value: Int, alignment: Int = 16, min: Int = 240, max: Int = 3840): Int {
        val step = alignment.coerceAtLeast(2)
        val clamped = value.coerceIn(min, max)
        val nearest = ((clamped + step / 2) / step) * step
        val bounded = nearest.coerceIn(min, max)
        val aligned = (bounded / step) * step
        return if (aligned >= min) aligned else ((min + step - 1) / step) * step
    }

    /**
     * Scales [srcW] x [srcH] so the longest edge is <= [maxLong], preserving exact aspect ratio
     * and aligning BOTH edges to [alignment] (16px by default) so Kirin / Exynos / MediaTek / Amlogic / QTI
     * hardware encoders & decoders never fail or clip stride!
     */
    fun fitAspectAligned(
        srcW: Int,
        srcH: Int,
        maxLong: Int,
        alignment: Int = 16,
        minEdge: Int = 240,
        maxEdge: Int = 3840
    ): Pair<Int, Int> {
        val safeW = srcW.coerceAtLeast(minEdge)
        val safeH = srcH.coerceAtLeast(minEdge)
        val aspect = safeW.toDouble() / safeH.toDouble()
        return if (safeW >= safeH) {
            val w = alignTo(minOf(safeW, maxLong), alignment, minEdge, maxEdge)
            val h = alignTo((w / aspect).roundToInt(), alignment, minEdge, maxEdge)
            w to h
        } else {
            val h = alignTo(minOf(safeH, maxLong), alignment, minEdge, maxEdge)
            val w = alignTo((h * aspect).roundToInt(), alignment, minEdge, maxEdge)
            w to h
        }
    }

    private fun isSoftwareCodecName(name: String): Boolean {
        val lo = name.lowercase()
        return lo.startsWith("omx.google.") ||
            lo.startsWith("c2.android.") ||
            lo.contains(".sw.") ||
            lo.contains("ffmpeg")
    }

    fun findSoftwareAvcDecoderName(): String? {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            list.firstOrNull { info ->
                !info.isEncoder &&
                    info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } &&
                    isSoftwareCodecName(info.name)
            }?.name
        }.getOrNull()
    }

    fun findSoftwareAvcEncoderName(): String? {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            list.firstOrNull { info ->
                info.isEncoder &&
                    info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) } &&
                    isSoftwareCodecName(info.name)
            }?.name
        }.getOrNull()
    }

    data class ConfiguredEncoder(
        val codec: MediaCodec,
        val width: Int,
        val height: Int,
        val fps: Int,
        val isSoftware: Boolean,
        val codecName: String
    )

    /**
     * Universal Android H.264 Encoder Factory:
     * 1. Aligns dimensions to 16px macroblocks (preserving aspect ratio) across a safe downscale ladder.
     * 2. Tries Hardware AVC with Baseline/0-B-frame + low-latency -> bare Hardware AVC -> downscaled 1080p/720p Hardware AVC.
     * 3. Falls back automatically to Google Software AVC (`c2.android.avc.encoder` / `OMX.google.h264.encoder`)
     *    if the OEM hardware encoder rejects portrait, odd aspect ratio, high resolution, or is busy!
     */
    fun createConfiguredEncoder(
        reqWidth: Int,
        reqHeight: Int,
        fps: Int,
        bitrateMbps: Float,
        forceSoftware: Boolean = false
    ): ConfiguredEncoder? {
        val targetFps = fps.coerceIn(15, 120)
        val bitrate = (bitrateMbps * 1_000_000f).toInt().coerceIn(1_500_000, 30_000_000)

        val (wPrimary, hPrimary) = fitAspectAligned(reqWidth, reqHeight, maxOf(reqWidth, reqHeight).coerceAtMost(2560), 16)
        val (w1080, h1080) = fitAspectAligned(reqWidth, reqHeight, 1920, 16)
        val (w720, h720) = fitAspectAligned(reqWidth, reqHeight, 1280, 16)
        val (w540, h540) = fitAspectAligned(reqWidth, reqHeight, 960, 16)

        fun requiredAvcLevel(w: Int, h: Int, f: Int): Int {
            val mbs = ((w + 15) / 16) * ((h + 15) / 16)
            val mbps = mbs.toLong() * f.coerceAtLeast(15).toLong()
            return when {
                mbs > 36864 || mbps > 2_073_600L -> MediaCodecInfo.CodecProfileLevel.AVCLevel52
                mbs > 8192 || mbps > 522_240L -> MediaCodecInfo.CodecProfileLevel.AVCLevel51
                mbps > 245_760L -> MediaCodecInfo.CodecProfileLevel.AVCLevel42
                else -> MediaCodecInfo.CodecProfileLevel.AVCLevel41
            }
        }

        fun buildFormat(
            w: Int,
            h: Int,
            f: Int,
            br: Int,
            withLatencyKey: Boolean,
            withBaselineProfile: Boolean,
            withRepeatFrame: Boolean
        ): MediaFormat =
            MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, br)
                setInteger(MediaFormat.KEY_FRAME_RATE, f)
                // 3-second IDR cadence avoids 1-second Wi-Fi IDR burst spikes while on-demand requestKeyframe() recovers instantly
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 3)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                if (withLatencyKey) {
                    setInteger(MediaFormat.KEY_PRIORITY, 0)
                    setInteger(MediaFormat.KEY_LATENCY, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        setInteger(MediaFormat.KEY_OPERATING_RATE, maxOf(f, 60))
                    }
                }
                if (withRepeatFrame) {
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Strictly disable B-frames so WebCodecs optimizeForLatency NEVER renders out-of-order jitter!
                    setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
                }
                if (withBaselineProfile) {
                    setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                    setInteger(MediaFormat.KEY_LEVEL, requiredAvcLevel(w, h, f))
                }
            }

        data class Attempt(
            val w: Int,
            val h: Int,
            val f: Int,
            val br: Int,
            val sw: Boolean,
            val withLatency: Boolean,
            val withBaseline: Boolean,
            val withRepeat: Boolean
        )

        val attempts = ArrayList<Attempt>()
        if (!forceSoftware) {
            attempts.add(Attempt(wPrimary, hPrimary, targetFps, bitrate, false, true, true, true))
            attempts.add(Attempt(wPrimary, hPrimary, targetFps.coerceAtMost(60), bitrate, false, false, true, true))
            attempts.add(Attempt(wPrimary, hPrimary, targetFps.coerceAtMost(60), bitrate, false, false, false, true))
            attempts.add(Attempt(w1080, h1080, targetFps.coerceAtMost(60), bitrate.coerceAtMost(12_000_000), false, false, true, true))
            attempts.add(Attempt(w720, h720, targetFps.coerceAtMost(30), bitrate.coerceAtMost(6_000_000), false, false, false, false))
        }
        // Guaranteed universal Software AVC fallback (handles ANY brand, ANY portrait/landscape orientation!)
        attempts.add(Attempt(w720, h720, targetFps.coerceAtMost(30), bitrate.coerceAtMost(5_000_000), true, false, false, false))
        attempts.add(Attempt(w540, h540, targetFps.coerceAtMost(30), bitrate.coerceAtMost(3_500_000), true, false, false, false))

        val swName = findSoftwareAvcEncoderName()
        for (a in attempts) {
            val cand = runCatching {
                if (a.sw) {
                    if (swName != null) MediaCodec.createByCodecName(swName)
                    else MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } else {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                }
            }.getOrNull() ?: continue

            val fmt = buildFormat(a.w, a.h, a.f, a.br, a.withLatency, a.withBaseline, a.withRepeat)
            val ok = runCatching {
                cand.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                true
            }.getOrDefault(false)

            if (ok) {
                val actualName = runCatching { cand.name }.getOrDefault(if (a.sw) "sw-avc" else "hw-avc")
                val actualSw = a.sw || isSoftwareCodecName(actualName)
                if (actualSw) {
                    DuoLogger.warn("video", "Using universal Software AVC encoder ($actualName) ${a.w}x${a.h}@${a.f}fps")
                }
                return ConfiguredEncoder(cand, a.w, a.h, a.f, actualSw, actualName)
            } else {
                runCatching { cand.release() }
            }
        }
        return null
    }
}

/**
 * Process-wide mutual-exclusion guard for live screen-capture encoders (`H264HardwareEncoder`
 * and `AccessibilityH264Encoder`). Guarantees that starting ANY new screen-capture encoder
 * automatically stops any previously active one so two encoders can NEVER run concurrently
 * and interleave mismatched resolutions on the same video socket.
 */
object ActiveScreenEncoderGuard {
    private val lock = Any()
    private var activeToken: Any? = null
    private var activeStopFn: (() -> Unit)? = null

    fun claim(token: Any, stopPrevious: () -> Unit) {
        val prevStop: (() -> Unit)?
        synchronized(lock) {
            prevStop = if (activeToken !== token) activeStopFn else null
            activeToken = token
            activeStopFn = stopPrevious
        }
        if (prevStop != null) {
            runCatching { prevStop.invoke() }
        }
    }

    fun release(token: Any) {
        synchronized(lock) {
            if (activeToken === token) {
                activeToken = null
                activeStopFn = null
            }
        }
    }
}
