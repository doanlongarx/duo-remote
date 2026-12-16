package com.duo.remote.media

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.os.Build
import com.duo.remote.core.DuoProtocol

class LowLatencyAudioEngine {
    companion object {
        const val SAMPLE_RATE = 48000
        const val CHANNELS = 2
        const val CHUNK_BYTES = 1920 // 10ms @ 48kHz stereo PCM16
    }

    private var audioTrack: AudioTrack? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null

    @Volatile
    private var capturing = false

    @Volatile
    private var playbackVolume = 1.0f

    @Synchronized
    fun ensurePlaybackStarted() {
        if (audioTrack != null) return
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(CHUNK_BYTES * 2)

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
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)

        val track = builder.build()
        track.setVolume(playbackVolume)
        track.play()
        audioTrack = track
    }

    fun writeIncomingAudio(packet: DuoProtocol.AudioPacket) {
        // Play only Windows -> Android audio frames
        if (packet.flags != 1) return
        if (audioTrack == null) ensurePlaybackStarted()
        runCatching {
            audioTrack?.write(packet.pcmBytes, 0, packet.pcmBytes.size, AudioTrack.WRITE_NON_BLOCKING)
        }
    }

    fun setVolume(vol: Float) {
        playbackVolume = vol.coerceIn(0f, 1f)
        runCatching { audioTrack?.setVolume(playbackVolume) }
    }

    @Synchronized
    fun stopPlayback() {
        runCatching { audioTrack?.pause() }
        runCatching { audioTrack?.flush() }
        runCatching { audioTrack?.release() }
        audioTrack = null
    }

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startPlaybackCapture(mediaProjection: MediaProjection, onAudioPacket: (ByteArray) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        stopCapture()

        return try {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_BYTES * 2)

            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf)
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()

            record.startRecording()
            audioRecord = record
            capturing = true

            captureThread = Thread({
                val buf = ByteArray(CHUNK_BYTES)
                while (capturing) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        val packet = DuoProtocol.packAudioFrame(
                            pcmBytes = buf,
                            length = read,
                            sampleRate = SAMPLE_RATE,
                            channels = CHANNELS,
                            timestampUs = System.nanoTime() / 1000L,
                            winToAnd = false
                        )
                        onAudioPacket(packet)
                    }
                }
            }, "duo-audio-capture").apply {
                priority = Thread.MAX_PRIORITY
                start()
            }
            true
        } catch (_: Exception) {
            stopCapture()
            false
        }
    }

    @Synchronized
    fun stopCapture() {
        capturing = false
        captureThread?.interrupt()
        captureThread = null
        runCatching { audioRecord?.stop() }
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    fun release() {
        stopCapture()
        stopPlayback()
    }
}
