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
    }

    private var mediaProjection: MediaProjection? = null
    private var encoder: H264HardwareEncoder? = null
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
        if (mediaProjection == null && data != null) {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(pendingResultCode, data)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopStreaming()
                }
            }, null)
        }

        onReadyCallback?.invoke(this)
        onReadyCallback = null
        return START_NOT_STICKY
    }

    fun hasProjection(): Boolean = mediaProjection != null

    fun isVideoStreaming(): Boolean = encoder != null

    fun startVideoStream(
        width: Int,
        height: Int,
        fps: Int,
        bitrateMbps: Float,
        onEncodedPacket: (ByteArray) -> Unit
    ) {
        val proj = mediaProjection ?: return
        encoder?.stop()
        val dpi = resources.displayMetrics.densityDpi
        encoder = H264HardwareEncoder(proj, dpi, onEncodedPacket).also {
            it.start(width, height, fps, bitrateMbps)
        }
    }

    fun requestKeyframe() {
        encoder?.requestKeyframe()
    }

    fun startAudioCapture(audioEngine: LowLatencyAudioEngine, onAudioPacket: (ByteArray) -> Unit): Boolean {
        val proj = mediaProjection ?: return false
        this.audioEngine = audioEngine
        return audioEngine.startPlaybackCapture(proj, onAudioPacket)
    }

    fun stopAudioCapture() {
        audioEngine?.stopCapture()
    }

    fun stopStreaming() {
        encoder?.stop()
        encoder = null
        audioEngine?.stopCapture()
    }

    override fun onDestroy() {
        stopStreaming()
        runCatching { mediaProjection?.stop() }
        mediaProjection = null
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
