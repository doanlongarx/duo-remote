package com.duo.remote.core

import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.SocketFactory

object DuoProtocol {
    const val HUB_PORT = 19840          // Windows PC Hub port (+ adb reverse USB 0ms)
    const val ANDROID_HUB_PORT = 19843  // Android-to-Android Hub port (keeps :19840 free for USB adb reverse!)
    const val USB_PEER_HUB_PORT = 19853 // Direct Android <-> Android USB-C AOA loopback proxy -> remote :19843
    const val USB_PEER_MEDIA_PORT = 19851 // Direct Android <-> Android USB-C AOA loopback proxy -> remote :19841
    const val ANDROID_MEDIA_PORT = 19841
    const val DISCOVERY_PORT = 19842
    const val PTP_PORT = 19844          // IEEE-1588 PTPv2-style UDP microsecond clock sync

    const val VIDEO_MAGIC = 0x44554F56 // "DUOV"
    const val AUDIO_MAGIC = 0x44554F41 // "DUOA" (live desktop audio)
    const val SYNC_AUDIO_MAGIC = 0x44554F53 // "DUOS" (sample-accurate multi-room music PCM)

    const val VIDEO_FLAG_KEYFRAME = 0x01
    const val VIDEO_FLAG_CONFIG = 0x02
    const val VIDEO_FLAG_WIN_TO_AND = 0x04

    data class VideoPacket(
        val flags: Int,
        val codec: Int,
        val width: Int,
        val height: Int,
        val seq: Int,
        val timestampUs: Long,
        val payload: ByteArray
    )

    data class AudioPacket(
        val flags: Int,
        val channels: Int,
        val sampleRate: Int,
        val timestampUs: Long,
        val pcmBytes: ByteArray
    )

    data class SyncAudioPacket(
        val trackGen: Int,
        val sampleRate: Int,
        val channels: Int,
        val frameIndex: Long,
        val targetHostUs: Long,
        val pcmBytes: ByteArray
    )

    fun packVideoFrame(
        payload: ByteArray,
        width: Int,
        height: Int,
        seq: Int,
        timestampUs: Long,
        flags: Int
    ): ByteArray {
        val out = ByteArray(20 + payload.size)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(VIDEO_MAGIC)
        bb.put(flags.toByte())
        bb.put(1.toByte()) // H.264 Annex-B
        bb.putShort(width.toShort())
        bb.putShort(height.toShort())
        bb.putShort((seq and 0xFFFF).toShort())
        bb.putLong(timestampUs)
        System.arraycopy(payload, 0, out, 20, payload.size)
        return out
    }

    fun unpackVideoFrame(data: ByteArray): VideoPacket? {
        if (data.size <= 20) return null
        val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != VIDEO_MAGIC) return null
        val flags = bb.get().toInt() and 0xFF
        val codec = bb.get().toInt() and 0xFF
        val width = bb.short.toInt() and 0xFFFF
        val height = bb.short.toInt() and 0xFFFF
        val seq = bb.short.toInt() and 0xFFFF
        val timestampUs = bb.long
        val payload = data.copyOfRange(20, data.size)
        return VideoPacket(flags, codec, width, height, seq, timestampUs, payload)
    }

    fun packAudioFrame(
        pcmBytes: ByteArray,
        length: Int,
        sampleRate: Int,
        channels: Int,
        timestampUs: Long,
        winToAnd: Boolean
    ): ByteArray {
        val out = ByteArray(16 + length)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(AUDIO_MAGIC)
        bb.put(if (winToAnd) 1.toByte() else 0.toByte())
        bb.put(channels.toByte())
        bb.putShort(sampleRate.toShort())
        bb.putLong(timestampUs)
        System.arraycopy(pcmBytes, 0, out, 16, length)
        return out
    }

    fun unpackAudioFrame(data: ByteArray): AudioPacket? {
        if (data.size <= 16) return null
        val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != AUDIO_MAGIC) return null
        val flags = bb.get().toInt() and 0xFF
        val channels = bb.get().toInt() and 0xFF
        val sampleRate = bb.short.toInt() and 0xFFFF
        val timestampUs = bb.long
        val pcmBytes = data.copyOfRange(16, data.size)
        return AudioPacket(flags, channels, sampleRate, timestampUs, pcmBytes)
    }

    fun packSyncAudioFrame(
        trackGen: Int,
        sampleRate: Int,
        channels: Int,
        frameIndex: Long,
        targetHostUs: Long,
        pcmBytes: ByteArray,
        length: Int = pcmBytes.size
    ): ByteArray {
        val out = ByteArray(32 + length)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN)
        bb.putInt(SYNC_AUDIO_MAGIC)
        bb.putInt(trackGen)
        bb.putInt(sampleRate)
        bb.putInt(channels)
        bb.putLong(frameIndex)
        bb.putLong(targetHostUs)
        System.arraycopy(pcmBytes, 0, out, 32, length)
        return out
    }

    fun unpackSyncAudioFrame(data: ByteArray): SyncAudioPacket? {
        if (data.size <= 32) return null
        val bb = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        if (bb.int != SYNC_AUDIO_MAGIC) return null
        val trackGen = bb.int
        val sampleRate = bb.int
        val channels = bb.int
        val frameIndex = bb.long
        val targetHostUs = bb.long
        val pcmBytes = data.copyOfRange(32, data.size)
        return SyncAudioPacket(trackGen, sampleRate, channels, frameIndex, targetHostUs, pcmBytes)
    }

    fun alignEven(value: Int, minVal: Int = 320, maxVal: Int = 3840): Int {
        val clamped = value.coerceIn(minVal, maxVal)
        return clamped - (clamped % 2)
    }
}

class TcpNoDelaySocketFactory : SocketFactory() {
    private val delegate = getDefault()

    private fun tune(socket: Socket): Socket {
        runCatching {
            socket.tcpNoDelay = true
            socket.keepAlive = true
            socket.sendBufferSize = 512 * 1024
            socket.receiveBufferSize = 512 * 1024
        }
        return socket
    }

    override fun createSocket(): Socket = tune(delegate.createSocket())
    override fun createSocket(host: String, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        tune(delegate.createSocket(host, port, localHost, localPort))
    override fun createSocket(host: InetAddress, port: Int): Socket = tune(delegate.createSocket(host, port))
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        tune(delegate.createSocket(address, port, localAddress, localPort))
}

data class DiscoveredHost(
    val name: String,
    val ip: String,
    val port: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val lastSeenMs: Long,
    val mac: String = "",
    val online: Boolean = true,
    val os: String = "windows", // "windows" | "android"
    val peerId: String = "",
    val version: String = "",
    val duoInstalled: Boolean = true,
    val firstSeenMs: Long = 0L,
    val transport: String = "" // "usb" | "hotspot" | "wifi"
)

data class TransferRecord(
    val id: String,
    val name: String,
    val size: Long,
    val transferred: Long,
    val direction: String, // "outgoing" | "incoming"
    val status: String,    // "queued" | "transferring" | "done" | "error"
    val speedBps: Long = 0,
    val error: String? = null,
    val localUri: String = "",
    val modifiedAt: Long = System.currentTimeMillis()
)

data class TrackInfo(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val ext: String,
    val size: Long,
    val durationMs: Long,
    val source: String, // "windows" | "android"
    val streamPath: String,
    val sampleRateHz: Int = 44100,
    val bitDepth: Int = 16,
    val isLossless: Boolean = false,
    val isDsd: Boolean = false,
    val formatBadge: String = ""
)
