package com.duo.remote.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Build
import android.os.Process
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.PtpClockEngine
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

data class SampleSyncStats(
    val active: Boolean = false,
    val phaseErrorUs: Long = 0L,
    val skewPpm: Int = 0,
    val dacLatencyMs: Int = 0,
    val positionMs: Int = 0,
    val timestampLocked: Boolean = false,
    val audioLevel: Float = 0f
)

/**
 * Sample-Accurate Multi-Room Audio Renderer (AudioTrack + AudioTimestamp + 4-pt Cubic Hermite Resampler).
 *
 * Eliminates comb filtering & echo across heterogeneous devices (phones, tablets, Windows PC, and
 * MediaTek Android TV HDMI sinks like MiTV-MOEU0) by directly measuring physical hardware DAC output
 * frame timestamps via AudioTrack.getTimestamp() mapped onto Host's microsecond PTP timeline, then
 * locking phase & crystal clock skew via damped PI sub-sample resampling (~20.8 µs/sample @ 48kHz).
 */
class SampleAccurateAudioEngine(
    private val ptpClock: PtpClockEngine,
    private val onStats: (SampleSyncStats) -> Unit = {},
    private val onTrackCompleted: () -> Unit = {},
    private val onPlaybackStarted: () -> Unit = {},
    private val onPlaybackStopped: () -> Unit = {}
) {
    companion object {
        const val DEFAULT_SR = 48000
        private const val RING_SECONDS = 5
        private const val MAX_FRAMES = DEFAULT_SR * RING_SECONDS // 240,000 stereo frames
        private const val BLOCK_FRAMES = 480 // 10ms hardware write cadence (eliminates AudioFlinger UNDERRUN crackle)
    }

    private val lock = Object()
    private val ringL = FloatArray(MAX_FRAMES)
    private val ringR = FloatArray(MAX_FRAMES)
    private val ringStamp = LongArray(MAX_FRAMES) { -1L }

    @Volatile private var activeGen = -1
    @Volatile private var sampleRate = DEFAULT_SR
    @Volatile private var startFrame = 0L
    @Volatile private var totalFrames = 0L
    @Volatile private var syncOriginHostUs = 0L
    @Volatile private var isPlaying = false
    @Volatile private var volume = 0.85f
    @Volatile private var spatialTargetGain = 1.0f
    @Volatile private var spatialCurGain = 1.0f
    @Volatile private var spatialRampCoef = 0.0006f
    @Volatile private var spatialDelayUs = 0L
    @Volatile private var bypassLimiter = false
    @Volatile private var highestWrittenFrame = -1L
    @Volatile private var hardLockEpoch = 0

    private fun isCalibrationSweepActive(): Boolean = isPlaying && activeGen >= 999_001

    private var audioTrack: AudioTrack? = null
    private var trackSampleRate = 0
    private var renderThread: Thread? = null
    @Volatile private var threadRunning = false

    fun configureSession(
        trackGen: Int,
        sr: Int,
        startFramePos: Long,
        totalTrackFrames: Long,
        originHostUs: Long,
        vol: Float,
        forceHardLock: Boolean = false
    ) {
        val cleanSr = sr.coerceIn(22050, 192000)
        synchronized(lock) {
            if (activeGen != trackGen) {
                ringStamp.fill(-1L)
                highestWrittenFrame = startFramePos - 1L
            }
            activeGen = trackGen
            sampleRate = cleanSr
            startFrame = startFramePos.coerceAtLeast(0L)
            totalFrames = totalTrackFrames.coerceAtLeast(0L)
            syncOriginHostUs = originHostUs
            isPlaying = true
            if (forceHardLock) {
                hardLockEpoch++
            }
        }
        setVolume(vol)
        ensureRenderLoop(cleanSr)
    }

    fun pushSyncPcmPacket(
        trackGen: Int,
        sr: Int,
        channels: Int,
        frameIndex: Long,
        pcmBytes: ByteArray
    ) {
        val ch = channels.coerceIn(1, 2)
        val frames = pcmBytes.size / (2 * ch)
        if (frames <= 0 || trackGen != activeGen) return
        // Decode PCM16 -> Float32 OUTSIDE lock so audio render thread never stalls waiting on network decoding
        val bb = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        val tmpL = FloatArray(frames)
        val tmpR = if (ch == 1) tmpL else FloatArray(frames)
        if (ch == 1) {
            for (i in 0 until frames) {
                tmpL[i] = bb.short / 32768f
            }
        } else {
            for (i in 0 until frames) {
                tmpL[i] = bb.short / 32768f
                tmpR[i] = bb.short / 32768f
            }
        }
        synchronized(lock) {
            if (trackGen != activeGen) return
            if (sr != sampleRate && sr > 0) sampleRate = sr
            for (i in 0 until frames) {
                val f = frameIndex + i
                val slot = (f % MAX_FRAMES).toInt()
                ringL[slot] = tmpL[i]
                ringR[slot] = tmpR[i]
                ringStamp[slot] = f
            }
            val endFrame = frameIndex + frames - 1L
            if (endFrame > highestWrittenFrame) highestWrittenFrame = endFrame
        }
    }

    fun pauseSession(gen: Int) {
        synchronized(lock) {
            if (gen <= 0 || gen == activeGen) {
                isPlaying = false
            }
        }
        onStats(SampleSyncStats(active = true, positionMs = 0))
    }

    fun stopAll() {
        synchronized(lock) {
            isPlaying = false
            activeGen = -1
        }
        stopRenderLoop()
    }

    fun setVolume(vol: Float) {
        val v = vol.coerceIn(0f, 1f)
        volume = v
        // Apply volume directly inside PCM samples instead of AudioTrack.setVolume()
        // so AudioPlaybackCapture / REMOTE_SUBMIX (e.g. USB DAC Audio Bridge on MiBox)
        // receives the exact music slider level without double-attenuating normal speakers.
        runCatching { audioTrack?.setVolume(1.0f) }
    }

    /**
     * Applies per-speaker spatial audio parameters pushed by Host (or local Android Host):
     * smooth gain ramp (20-50 ms), acoustic + mic delay offset, and soft-clip limiter control.
     */
    fun setSpatialParams(
        linearGain: Float,
        totalDelayMs: Double,
        gainRampMs: Int = 35,
        bypassLimiterFlag: Boolean = false
    ) {
        val sr = sampleRate.coerceAtLeast(22050)
        val clampedRampMs = gainRampMs.coerceIn(20, 50)
        val rampSamples = (sr * clampedRampMs) / 1000.0
        val cleanGain = linearGain.coerceIn(0f, 8f)
        val cleanDelayUs = (totalDelayMs.coerceAtLeast(0.0) * 1000.0).toLong()
        spatialRampCoef = (1.0 - kotlin.math.exp(-4.6 / rampSamples.coerceAtLeast(1.0))).toFloat()
        // Always persist music spatial params independently; sweep rendering ignores them via activeGen >= 999_001
        spatialTargetGain = cleanGain
        spatialDelayUs = cleanDelayUs
        bypassLimiter = bypassLimiterFlag
    }

    /**
     * Schedules a mono calibration sine sweep through the exact same PTP-synced AudioTrack timeline.
     * Music spatial gain/delay are preserved untouched and bypassed automatically while activeGen >= 999_001.
     */
    fun playScheduledSweep(
        samples: FloatArray,
        sr: Int,
        scheduledStartHostUs: Long,
        bypassLimiterFlag: Boolean = true
    ) {
        val cleanSr = sr.coerceIn(22050, 192000)
        val sweepGen = 999_001 + ((System.nanoTime() and 0x7FFF).toInt())
        synchronized(lock) {
            activeGen = sweepGen
            sampleRate = cleanSr
            startFrame = 0L
            totalFrames = samples.size.toLong()
            syncOriginHostUs = scheduledStartHostUs
            sweepBypassLimiter = bypassLimiterFlag
            highestWrittenFrame = (samples.size - 1).toLong()
            for (i in samples.indices) {
                val slot = i % MAX_FRAMES
                ringL[slot] = samples[i]
                ringR[slot] = samples[i]
                ringStamp[slot] = i.toLong()
            }
            isPlaying = true
        }
        ensureRenderLoop(cleanSr)
    }

    @Volatile private var sweepBypassLimiter = true

    fun isSessionActive(): Boolean = threadRunning && activeGen > 0

    @Synchronized
    private fun ensureRenderLoop(sr: Int) {
        if (threadRunning && audioTrack != null && trackSampleRate == sr) return
        stopRenderLoop()

        val minBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(BLOCK_FRAMES * 4 * 4)
        // 100ms HAL buffer + PERFORMANCE_MODE_NONE eliminates AudioFlinger UNDERRUN crackles on
        // Android 9 / Xiaomi / MediaTek TV while AudioTimestamp still delivers microsecond DAC phase!
        val desiredBuf = ((sr * 4 * 100L) / 1000L).toInt()
        val bufBytes = maxOf(minBuf, (desiredBuf / 4) * 4)

        val builder = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sr)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bufBytes)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE)
        }

        val track = builder.build()
        track.setVolume(1.0f)
        track.play()
        audioTrack = track
        trackSampleRate = sr
        threadRunning = true
        runCatching { onPlaybackStarted() }

        // Downstream AudioFlinger/HDMI sink latency excluding AudioTrack's own buffer (prevents double counting!)
        val bufMs = (track.bufferSizeInFrames * 1000) / sr
        val totalGetLatencyMs = runCatching {
            val m = AudioTrack::class.java.getMethod("getLatency")
            (m.invoke(track) as? Int ?: (bufMs + 35)).coerceIn(20, 260)
        }.getOrDefault(bufMs + 35)
        val afSinkLatencyUs = ((totalGetLatencyMs - bufMs).coerceIn(12, 180)) * 1000L

        DuoLogger.info(
            "audio",
            "SampleAccurateAudioEngine started @ ${sr}Hz",
            "trackBuf=${track.bufferSizeInFrames}f totalLat=${totalGetLatencyMs}ms afSink=${afSinkLatencyUs / 1000}ms"
        )

        renderThread = Thread({
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
            val outShorts = ShortArray(BLOCK_FRAMES * 2)
            val ts = AudioTimestamp()
            var totalWrittenFrames = 0L
            var prevRawFramePos = 0L
            var framePosHighBits = 0L
            var prevHeadRaw = 0L
            var headHighBits = 0L
            var hasLockedTimestamp = false
            var dacRefFrame = 0L
            var dacRefHostUs = 0L
            var smoothHeadOffsetUs: Double? = null
            var pendingJumpOffsetUs: Double? = null
            var pendingJumpCount = 0
            var lastLoggedMs = 0L

            var curGen = -1
            var curHardLockEpoch = 0
            var readCursor = 0.0
            var cursorInit = false
            var integralErr = 0.0
            var ratio = 1.0
            var fadeInRem = 0
            var fadeInTotal = 64
            var wasFrameMissing = false
            var blockPeak = 0f
            var lastPhaseErrUs = 0L
            var lastSkewPpm = 0
            var lastDacLatencyMs = totalGetLatencyMs
            var lastL = 0f
            var lastR = 0f
            var curVolume = volume
            var silentIdleBlocks = 0
            val volRampCoef = (1.0 - kotlin.math.exp(-4.6 / (sr * 0.025).coerceAtLeast(1.0))).toFloat()

            while (threadRunning) {
                val nowHostUs = ptpClock.hostNowUs()
                // 1. Query hardware DAC AudioTimestamp OR unwrap hardware playbackHeadPosition
                val gotTs = runCatching { track.getTimestamp(ts) }.getOrDefault(false)
                if (gotTs && ts.nanoTime > 0L) {
                    val raw = ts.framePosition
                    if (raw < prevRawFramePos && prevRawFramePos - raw > (1L shl 30)) {
                        framePosHighBits += (1L shl 32)
                    }
                    prevRawFramePos = raw
                    val unwrapped = framePosHighBits + raw
                    if (unwrapped > 0L && unwrapped <= totalWrittenFrames + sr) {
                        val rawOffsetUs = ptpClock.monoNsToHostUs(ts.nanoTime).toDouble() -
                            (unwrapped.toDouble() * 1_000_000.0) / sr.toDouble()
                        dacRefFrame = unwrapped
                        dacRefHostUs = ptpClock.monoNsToHostUs(ts.nanoTime)
                        hasLockedTimestamp = true
                        val prevOffset = smoothHeadOffsetUs
                        if (prevOffset == null) {
                            smoothHeadOffsetUs = rawOffsetUs
                            pendingJumpOffsetUs = null
                            pendingJumpCount = 0
                        } else if (abs(rawOffsetUs - prevOffset) > 45_000.0) {
                            // Require 3 consecutive consistent readings before accepting a >45ms HAL discontinuity
                            // (prevents oscillating AudioTimestamp glitches on Huawei/Xiaomi from snapping playback).
                            val cand = pendingJumpOffsetUs
                            if (cand != null && abs(rawOffsetUs - cand) <= 10_000.0) {
                                pendingJumpCount++
                                pendingJumpOffsetUs = cand * 0.5 + rawOffsetUs * 0.5
                                if (pendingJumpCount >= 3) {
                                    smoothHeadOffsetUs = pendingJumpOffsetUs
                                    pendingJumpOffsetUs = null
                                    pendingJumpCount = 0
                                }
                            } else {
                                pendingJumpOffsetUs = rawOffsetUs
                                pendingJumpCount = 1
                            }
                        } else {
                            smoothHeadOffsetUs = prevOffset * 0.94 + rawOffsetUs * 0.06
                            pendingJumpOffsetUs = null
                            pendingJumpCount = 0
                        }
                        val bufferedFrames = (totalWrittenFrames - unwrapped).coerceAtLeast(0L)
                        lastDacLatencyMs = ((bufferedFrames * 1000L) / sr).toInt()
                    }
                } else if (!hasLockedTimestamp) {
                    // Fallback for HALs where AudioTimestamp returns false (e.g. MediaTek HDMI TV):
                    // track hardware DMA playbackHeadPosition + afSinkLatencyUs, smoothed via EMA to reject DMA burst jumps!
                    val headRaw = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
                    if (headRaw < prevHeadRaw && prevHeadRaw - headRaw > (1L shl 30)) {
                        headHighBits += (1L shl 32)
                    }
                    prevHeadRaw = headRaw
                    val headUnwrapped = headHighBits + headRaw
                    if (headUnwrapped > 0L && headUnwrapped <= totalWrittenFrames + sr) {
                        val rawOffsetUs = (nowHostUs - afSinkLatencyUs).toDouble() -
                            (headUnwrapped.toDouble() * 1_000_000.0) / sr.toDouble()
                        smoothHeadOffsetUs = smoothHeadOffsetUs?.let { prev ->
                            if (abs(rawOffsetUs - prev) > 60_000.0) rawOffsetUs else prev * 0.96 + rawOffsetUs * 0.04
                        } ?: rawOffsetUs
                        val aheadFrames = (totalWrittenFrames - headUnwrapped).coerceAtLeast(0L)
                        lastDacLatencyMs = ((aheadFrames * 1000L) / sr).toInt() + (afSinkLatencyUs / 1000L).toInt()
                    }
                }

                // 2. Determine EXACT host microsecond when `totalWrittenFrames` exits speakers/HDMI
                val nextOutHostUs: Long = smoothHeadOffsetUs?.let { originAtFrame0 ->
                    val base = (originAtFrame0 + (totalWrittenFrames.toDouble() * 1_000_000.0) / sr.toDouble()).toLong()
                    if (hasLockedTimestamp) base else base + afSinkLatencyUs
                } ?: (nowHostUs + ((totalGetLatencyMs * 1000L) / 2L))

                val snapGen: Int
                val snapPlaying: Boolean
                val snapOriginUs: Long
                val snapStartFrame: Long
                val snapTotalFrames: Long
                val snapHardLockEpoch: Int
                synchronized(lock) {
                    snapGen = activeGen
                    snapPlaying = isPlaying
                    snapOriginUs = syncOriginHostUs
                    snapStartFrame = startFrame
                    snapTotalFrames = totalFrames
                    snapHardLockEpoch = hardLockEpoch
                }

                if (snapGen != curGen || snapHardLockEpoch != curHardLockEpoch) {
                    curGen = snapGen
                    curHardLockEpoch = snapHardLockEpoch
                    cursorInit = false
                    integralErr = 0.0
                    ratio = 1.0
                    fadeInRem = 96
                    fadeInTotal = 96
                    wasFrameMissing = false
                    lastPhaseErrUs = 0L
                }

                val isSweep = snapGen >= 999_001
                val blockUs = (BLOCK_FRAMES * 1_000_000.0) / sr.toDouble()
                val blockEndHostUs = nextOutHostUs + blockUs.toLong()
                val effectiveOriginUs = snapOriginUs + if (isSweep) 0L else spatialDelayUs

                if (!snapPlaying || snapGen <= 0 || blockEndHostUs <= effectiveOriginUs) {
                    blockPeak = 0f
                    // Smooth exponential decay prevents clicks on pause
                    for (i in 0 until BLOCK_FRAMES) {
                        lastL *= 0.88f
                        lastR *= 0.88f
                        if (abs(lastL) < 1e-5f) lastL = 0f
                        if (abs(lastR) < 1e-5f) lastR = 0f
                        outShorts[i * 2] = (lastL * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
                        outShorts[i * 2 + 1] = (lastR * 32767f).roundToInt().coerceIn(-32767, 32767).toShort()
                    }
                    // Release AudioTrack cleanly after ~1.5s of paused/stopped idle so audioserver
                    // and USB DAC never stay pinned by DUO when the user switches to another audio app!
                    if (!snapPlaying || snapGen <= 0) {
                        silentIdleBlocks++
                        if (silentIdleBlocks >= 150) {
                            DuoLogger.info("audio", "SampleAccurateAudioEngine idle >1.5s -> releasing AudioTrack cleanly")
                            releaseTrackFromRenderThread()
                            break
                        }
                    } else {
                        silentIdleBlocks = 0
                    }
                } else {
                    silentIdleBlocks = 0
                    var startOut = 0
                    if (nextOutHostUs < effectiveOriginUs) {
                        // Sub-sample alignment onto exact Beat-1 inside this block
                        val waitUs = (effectiveOriginUs - nextOutHostUs).toDouble()
                        val waitFrames = (waitUs * sr.toDouble()) / 1_000_000.0
                        val pad = floor(waitFrames).toInt().coerceIn(0, BLOCK_FRAMES)
                        for (i in 0 until pad) {
                            outShorts[i * 2] = 0
                            outShorts[i * 2 + 1] = 0
                        }
                        val fracSkip = waitFrames - pad
                        readCursor = snapStartFrame.toDouble() + (1.0 - fracSkip)
                        cursorInit = true
                        integralErr = 0.0
                        ratio = 1.0
                        fadeInRem = 64
                        fadeInTotal = 64
                        startOut = pad
                    } else {
                        val desiredFrame =
                            snapStartFrame.toDouble() +
                                ((nextOutHostUs - effectiveOriginUs).toDouble() * sr.toDouble()) / 1_000_000.0
                        if (!cursorInit) {
                            readCursor = desiredFrame
                            cursorInit = true
                            integralErr = 0.0
                            ratio = 1.0
                            fadeInRem = 64
                            fadeInTotal = 64
                        } else {
                            val errFrames = desiredFrame - readCursor
                            lastPhaseErrUs = ((errFrames * 1_000_000.0) / sr.toDouble()).toLong()
                            if (abs(errFrames) > 1680.0) {
                                // > 35ms mismatch: silent crossfaded sample snap to exact microsecond phase!
                                readCursor = desiredFrame
                                integralErr = 0.0
                                ratio = 1.0
                                fadeInRem = 96
                                fadeInTotal = 96
                                DuoLogger.info(
                                    "audio",
                                    "DAC phase locked (${lastPhaseErrUs}us -> 0us)",
                                    "dacLat=${lastDacLatencyMs}ms ts=$hasLockedTimestamp ptpRtt=${ptpClock.stats.rttUs}us"
                                )
                            } else {
                                // ±24 frame (±0.5ms) deadband + smooth EMA prevents AudioTimestamp jitter grain
                                val effErr = if (abs(errFrames) < 24.0) 0.0 else errFrames
                                val dtSec = BLOCK_FRAMES.toDouble() / sr.toDouble()
                                integralErr = (integralErr + effErr * dtSec).coerceIn(-60.0, 60.0)
                                val adj = 0.00008 * effErr + 0.000008 * integralErr
                                val targetRatio = (1.0 + adj).coerceIn(0.9985, 1.0015)
                                ratio = ratio * 0.85 + targetRatio * 0.15
                                lastSkewPpm = ((ratio - 1.0) * 1_000_000.0).roundToInt()
                            }
                        }
                    }

                    // Render [startOut .. BLOCK_FRAMES) via 4-point Cubic Hermite Resampler
                    var completedNow = false
                    var curPeak = 0f
                    synchronized(lock) {
                        for (i in startOut until BLOCK_FRAMES) {
                            if (snapTotalFrames > 0L && readCursor >= snapTotalFrames) {
                                outShorts[i * 2] = 0
                                outShorts[i * 2 + 1] = 0
                                completedNow = true
                                continue
                            }
                            val i1 = floor(readCursor).toLong()
                            val slot1 = (i1 % MAX_FRAMES).toInt()
                            if (i1 < 0L || ringStamp[slot1] != i1) {
                                // Frame not yet buffered -> fade gently to silence & mark recovery fade-in
                                wasFrameMissing = true
                                lastL *= 0.85f
                                lastR *= 0.85f
                                outShorts[i * 2] = (lastL * 32767f).roundToInt().toShort()
                                outShorts[i * 2 + 1] = (lastR * 32767f).roundToInt().toShort()
                                readCursor += ratio
                                continue
                            }
                            if (wasFrameMissing) {
                                wasFrameMissing = false
                                fadeInRem = 64
                                fadeInTotal = 64
                            }
                            val t = (readCursor - i1).toFloat()
                            var l = hermiteAt(true, i1, t)
                            var r = hermiteAt(false, i1, t)
                            if (fadeInRem > 0) {
                                val a = (1f - fadeInRem.toFloat() / fadeInTotal.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
                                l *= a
                                r *= a
                                fadeInRem--
                            }
                            lastL = l
                            lastR = r
                            val sampleAbs = maxOf(abs(l), abs(r))
                            if (sampleAbs > curPeak) curPeak = sampleAbs
                            val activeGain: Double
                            val activeBypassLimiter: Boolean
                            if (isSweep) {
                                activeGain = 1.0
                                activeBypassLimiter = sweepBypassLimiter
                            } else {
                                spatialCurGain += (spatialTargetGain - spatialCurGain) * spatialRampCoef
                                curVolume += (volume - curVolume) * volRampCoef
                                activeGain = spatialCurGain.toDouble() * curVolume.toDouble()
                                activeBypassLimiter = bypassLimiter
                            }
                            var oL = l.toDouble() * activeGain
                            var oR = r.toDouble() * activeGain
                            if (!activeBypassLimiter) {
                                oL = SpatialAudioEngine.softLimitSample(oL)
                                oR = SpatialAudioEngine.softLimitSample(oR)
                            }
                            outShorts[i * 2] = (oL * 32767.0).roundToInt().coerceIn(-32767, 32767).toShort()
                            outShorts[i * 2 + 1] = (oR * 32767.0).roundToInt().coerceIn(-32767, 32767).toShort()
                            readCursor += ratio
                        }
                        if (completedNow) {
                            isPlaying = false
                        }
                    }
                    blockPeak = blockPeak * 0.45f + curPeak.coerceIn(0f, 1f) * 0.55f
                    if (completedNow) {
                        onTrackCompleted()
                    }
                }

                val written = runCatching {
                    track.write(outShorts, 0, outShorts.size, AudioTrack.WRITE_BLOCKING)
                }.getOrDefault(-1)
                if (written > 0) {
                    totalWrittenFrames += (written / 2)
                } else {
                    try {
                        Thread.sleep(5L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }

                val nowWall = System.currentTimeMillis()
                val statsIntervalMs = if (snapPlaying) 85L else 400L
                if (nowWall - lastLoggedMs >= statsIntervalMs) {
                    lastLoggedMs = nowWall
                    val posMs = ((readCursor * 1000.0) / sr.toDouble()).toInt().coerceAtLeast(0)
                    onStats(
                        SampleSyncStats(
                            active = snapPlaying,
                            phaseErrorUs = lastPhaseErrUs,
                            skewPpm = lastSkewPpm,
                            dacLatencyMs = lastDacLatencyMs,
                            positionMs = posMs,
                            timestampLocked = hasLockedTimestamp,
                            audioLevel = if (snapPlaying) blockPeak.coerceIn(0f, 1f) else 0f
                        )
                    )
                }
            }
        }, "DUO-SampleAccurate-Audio").apply {
            isDaemon = true
            start()
        }
    }

    // Lock must be held by caller; falls back to neighbor sample instead of 0f to prevent Hermite click spikes
    private fun sampleOrFallback(left: Boolean, idx: Long, fallback: Float): Float {
        if (idx < 0L) return fallback
        val slot = (idx % MAX_FRAMES).toInt()
        if (ringStamp[slot] != idx) return fallback
        return if (left) ringL[slot] else ringR[slot]
    }

    // 4-point Cubic Hermite interpolation (lock held)
    private fun hermiteAt(left: Boolean, i1: Long, t: Float): Float {
        val y1 = sampleOrFallback(left, i1, 0f)
        val y0 = sampleOrFallback(left, i1 - 1L, y1)
        val y2 = sampleOrFallback(left, i1 + 1L, y1)
        val y3 = sampleOrFallback(left, i1 + 2L, y2)
        val c0 = y1
        val c1 = 0.5f * (y2 - y0)
        val c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3
        val c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2)
        return ((c3 * t + c2) * t + c1) * t + c0
    }

    @Synchronized
    private fun releaseTrackFromRenderThread() {
        val wasActive = threadRunning || audioTrack != null
        threadRunning = false
        renderThread = null
        val t = audioTrack
        audioTrack = null
        trackSampleRate = 0
        runCatching {
            t?.pause()
            t?.flush()
            t?.release()
        }
        if (wasActive) runCatching { onPlaybackStopped() }
    }

    @Synchronized
    private fun stopRenderLoop() {
        val wasActive = threadRunning || audioTrack != null
        threadRunning = false
        renderThread?.interrupt()
        renderThread = null
        val t = audioTrack
        audioTrack = null
        trackSampleRate = 0
        runCatching {
            t?.pause()
            t?.flush()
            t?.release()
        }
        if (wasActive) runCatching { onPlaybackStopped() }
    }
}
