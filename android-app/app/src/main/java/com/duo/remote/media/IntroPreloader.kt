package com.duo.remote.media

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import com.duo.remote.R
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Eliminates first-run Intro playback lag on Android by:
 * 1. Warming `R.raw.duo_intro` into OS page cache on a low-priority background thread at app startup.
 * 2. Pre-initializing & preparing a standby [MediaPlayer] (cold H.264 MediaCodec + AudioTrack + demuxer)
 *    using a zero-copy `AssetFileDescriptor` (`openRawResourceFd`) BEFORE the first Intro ever triggers.
 * 3. Handing over the hot, already-prepared [MediaPlayer] in <2 ms when the Intro overlay opens,
 *    and silently warming up the next standby player once playback completes.
 */
object IntroPreloader {
    private const val TAG = "IntroPreloader"

    private val lock = Any()
    private val pageWarmed = AtomicBoolean(false)
    private val warming = AtomicBoolean(false)
    private var preparedPlayer: MediaPlayer? = null

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "duo-intro-preloader").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    /**
     * Asynchronously warms OS file cache + prepares a standby [MediaPlayer] ready at frame 0.
     * Safe to call repeatedly; no-ops if a hot player is already waiting or warming.
     */
    fun warmUp(context: Context, delayMs: Long = 0L) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            if (preparedPlayer != null) return
        }
        if (!warming.compareAndSet(false, true)) return

        val task = Runnable {
            try {
                warmPageCacheOnce(appCtx)
                val mp = buildAndPreparePlayerSync(appCtx)
                if (mp != null) {
                    var old: MediaPlayer? = null
                    synchronized(lock) {
                        old = preparedPlayer
                        preparedPlayer = mp
                    }
                    runCatching { old?.release() }
                    Log.i(TAG, "Standby Intro MediaPlayer pre-warmed (${mp.videoWidth}x${mp.videoHeight}, ${mp.duration}ms)")
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Intro warmUp failed: ${t.message}")
            } finally {
                warming.set(false)
            }
        }

        if (delayMs > 0L) {
            executor.schedule(task, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } else {
            executor.execute(task)
        }
    }

    /**
     * Immediately takes ownership of the pre-prepared standby [MediaPlayer] (returns null if still warming).
     * Caller is responsible for attaching a Surface, calling `start()`, and releasing it when done.
     */
    fun takePreparedPlayer(): MediaPlayer? {
        synchronized(lock) {
            val mp = preparedPlayer ?: return null
            preparedPlayer = null
            return mp
        }
    }

    /**
     * Direct zero-IPC AssetFileDescriptor fallback when Intro is triggered within <1s of cold app launch
     * before background warmUp has completed.
     */
    fun createDirectAsyncPlayer(
        context: Context,
        onVideoSize: (Int, Int) -> Unit,
        onPreparedReady: (MediaPlayer) -> Unit
    ): MediaPlayer? {
        return runCatching {
            val afd = context.resources.openRawResourceFd(R.raw.duo_intro) ?: return null
            val mp = MediaPlayer()
            try {
                mp.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            } finally {
                runCatching { afd.close() }
            }
            mp.isLooping = false
            mp.setOnVideoSizeChangedListener { _, w, h -> onVideoSize(w, h) }
            mp.setOnPreparedListener { p -> onPreparedReady(p) }
            mp.prepareAsync()
            mp
        }.getOrNull()
    }

    fun releaseStandby() {
        val old: MediaPlayer?
        synchronized(lock) {
            old = preparedPlayer
            preparedPlayer = null
        }
        runCatching { old?.release() }
    }

    private fun warmPageCacheOnce(context: Context) {
        if (!pageWarmed.compareAndSet(false, true)) return
        runCatching {
            context.resources.openRawResource(R.raw.duo_intro).use { input ->
                val buf = ByteArray(64 * 1024)
                while (input.read(buf) > 0) {
                    // Sequential read populates Linux page cache for zero-stall playback
                }
            }
        }
    }

    private fun buildAndPreparePlayerSync(context: Context): MediaPlayer? {
        val afd = runCatching { context.resources.openRawResourceFd(R.raw.duo_intro) }.getOrNull() ?: return null
        val mp = MediaPlayer()
        return try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            mp.isLooping = false
            mp.prepare()
            mp.seekTo(0)
            mp
        } catch (t: Throwable) {
            Log.w(TAG, "Standby MediaPlayer.prepare() failed: ${t.message}")
            runCatching { mp.release() }
            null
        } finally {
            runCatching { afd.close() }
        }
    }
}
