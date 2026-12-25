package com.duo.remote.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import com.duo.remote.core.DuoLogger

/**
 * Foreground Service managing Android MediaProjection, Hardware H.264 Screen Encoding,
 * and Android 10+ AudioPlaybackCapture so screen/audio streaming stays active in background.
 */
class DuoCaptureService : Service() {

    companion object {
        const val CHANNEL_ID = "duo_capture_channel"
        const val NOTIF_ID = 1984

        @Volatile
        var instance: DuoCaptureService? = null
            private set

        @Volatile
        var pendingResultCode: Int = 0

        @Volatile
        var pendingResultData: Intent? = null

        @Volatile
        var onReadyCallback: ((DuoCaptureService) -> Unit)? = null

        @Volatile
        var onProjectionRevokedCallback: (() -> Unit)? = null
    }

    @Volatile
    private var mediaProjection: MediaProjection? = null
    @Volatile
    private var projectionCreatedAtMs: Long = 0L
    @Volatile
    private var encoder: H264HardwareEncoder? = null
    @Volatile
    private var a11yEncoder: AccessibilityH264Encoder? = null
    @Volatile
    private var audioEngine: LowLatencyAudioEngine? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val data = pendingResultData
        val code = pendingResultCode
        if (data != null) {
            pendingResultData = null
            pendingResultCode = 0
            val oldProj = mediaProjection
            if (oldProj != null) {
                stopStreaming("refresh_projection")
                mediaProjection = null
                runCatching { oldProj.stop() }
            }
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val fresh = runCatching { mpm.getMediaProjection(code, data) }
                .onFailure { DuoLogger.error("video", "getMediaProjection failed: ${it.message}") }
                .getOrNull()
            if (fresh != null) {
                mediaProjection = fresh
                projectionCreatedAtMs = System.currentTimeMillis()
                fresh.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        if (mediaProjection !== fresh) return
                        val ageMs = System.currentTimeMillis() - projectionCreatedAtMs
                        if (ageMs < 1500L) {
                            // Xiaomi / Android TV ROM quirk: MediaProjectionManagerService can emit a spurious
                            // early onStop() right after grant while VirtualDisplay stays 100% active.
                            DuoLogger.warn("video", "Ignoring early spurious MediaProjection.onStop() (age=${ageMs}ms)")
                            return
                        }
                        // Another app (e.g. USB DAC Bridge on Android TV) claimed Android's single MediaProjection slot.
                        // SurfaceFlinger stops compositing DUO-Mirror immediately on Android 11+, so clear projection,
                        // tear down the frozen encoder, and notify DuoClient to recover seamlessly (or switch to
                        // zero-conflict Accessibility H264 capture so both video & USB DAC work simultaneously!).
                        DuoLogger.warn("video", "MediaProjection revoked by another app (age=${ageMs}ms) — triggering seamless recovery")
                        mediaProjection = null
                        stopStreaming("media_projection_revoked")
                        onProjectionRevokedCallback?.invoke()
                    }
                }, null)
            }
        }

        val cb = onReadyCallback
        onReadyCallback = null
        cb?.invoke(this)
        return START_NOT_STICKY
    }

    fun hasProjection(): Boolean = mediaProjection != null

    fun isVideoStreaming(): Boolean = encoder != null || a11yEncoder != null

    fun startAccessibilityVideoStream(
        width: Int,
        height: Int,
        fps: Int,
        bitrateMbps: Float,
        onEncodedPacket: (ByteArray) -> Unit
    ): Boolean {
        encoder?.stop()
        encoder = null
        a11yEncoder?.stop()
        a11yEncoder = null
        val enc = AccessibilityH264Encoder(onEncodedPacket)
        val ok = enc.start(width, height, fps, bitrateMbps)
        if (!ok) {
            enc.stop()
            return false
        }
        a11yEncoder = enc
        return true
    }

    fun startVideoStream(
        width: Int,
        height: Int,
        fps: Int,
        bitrateMbps: Float,
        onEncodedPacket: (ByteArray) -> Unit
    ): Boolean {
        val proj = mediaProjection ?: return false
        a11yEncoder?.stop()
        a11yEncoder = null
        encoder?.stop()
        encoder = null
        val dpi = resources.displayMetrics.densityDpi
        val enc = H264HardwareEncoder(
            mediaProjection = proj,
            densityDpi = dpi,
            onEncodedPacket = onEncodedPacket,
            onDisplayStopped = {
                DuoLogger.warn("video", "VirtualDisplay stopped by system — clearing projection for auto-recovery")
                if (mediaProjection === proj) {
                    mediaProjection = null
                }
                stopStreaming("virtual_display_stopped")
                onProjectionRevokedCallback?.invoke()
            }
        )
        val ok = enc.start(width, height, fps, bitrateMbps)
        if (!ok) {
            enc.stop()
            // Clear projection so caller requests a fresh token instead of looping on a dead projection
            if (mediaProjection === proj) {
                mediaProjection = null
            }
            return false
        }
        encoder = enc
        return true
    }

    fun requestKeyframe() {
        encoder?.requestKeyframe()
        a11yEncoder?.requestKeyframe()
    }

    fun startAudioCapture(audioEngine: LowLatencyAudioEngine, onAudioPacket: (ByteArray) -> Unit): Boolean {
        val proj = mediaProjection ?: return false
        this.audioEngine = audioEngine
        return audioEngine.startPlaybackCapture(proj, onAudioPacket)
    }

    fun stopAudioCapture() {
        audioEngine?.stopCapture()
    }

    fun stopVideoOnly(reason: String = "switch") {
        val hadVideo = encoder != null || a11yEncoder != null
        encoder?.stop()
        encoder = null
        a11yEncoder?.stop()
        a11yEncoder = null
        if (hadVideo) {
            DuoLogger.info("video", "DuoCaptureService.stopVideoOnly", "reason=$reason")
        }
    }

    fun stopStreaming(reason: String = "manual") {
        val hadActive = encoder != null || a11yEncoder != null || audioEngine != null
        encoder?.stop()
        encoder = null
        a11yEncoder?.stop()
        a11yEncoder = null
        audioEngine?.stopCapture()
        if (hadActive) {
            DuoLogger.info("video", "DuoCaptureService.stopStreaming", "reason=$reason")
        }
    }

    override fun onDestroy() {
        stopStreaming("service_destroyed")
        val proj = mediaProjection
        mediaProjection = null
        runCatching { proj?.stop() }
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "DUO Live Screen & Audio Bridge",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("DUO Active")
            .setContentText("Zero-latency Windows ↔ Android screen & audio bridge running")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
    }
}
