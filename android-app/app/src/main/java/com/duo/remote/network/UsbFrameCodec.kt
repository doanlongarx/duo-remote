package com.duo.remote.network

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin binary framing codec & Android USB device classifier for DUO direct Android <-> Android USB-C AOA links.
 *
 * Wire format (12-byte big-endian header + payload):
 * - [0..1]  Magic: 0x44, 0x55 ("DU")
 * - [2]     Command: HELLO(1), OPEN(2), DATA(3), CLOSE(4), PING(5), PONG(6)
 * - [3]     Flags (reserved = 0)
 * - [4..7]  Stream ID (Int; USB Host uses odd IDs 1,3,5..., Accessory uses even IDs 2,4,6...)
 * - [8..11] Payload length (0..MAX_PAYLOAD_BYTES)
 * - [12..]  Payload bytes
 *
 * Total frame size is strictly <= 16384 bytes so every Android AOA Accessory FileOutputStream.write()
 * fits in a single kernel transfer buffer (prevents EINVAL/truncation on EMUI/MIUI/HarmonyOS!).
 */
object UsbFrameCodec {
    const val MAGIC_0: Byte = 0x44 // 'D'
    const val MAGIC_1: Byte = 0x55 // 'U'
    const val HEADER_SIZE = 12
    const val MAX_USB_PACKET_BYTES = 16384
    const val MAX_PAYLOAD_BYTES = 16300 // 16300 + 12 = 16312 <= 16384

    const val CMD_HELLO: Byte = 1
    const val CMD_OPEN: Byte = 2
    const val CMD_DATA: Byte = 3
    const val CMD_CLOSE: Byte = 4
    const val CMD_PING: Byte = 5
    const val CMD_PONG: Byte = 6

    const val AOA_VENDOR_ID = 0x18D1
    const val AOA_PID_MIN = 0x2D00
    const val AOA_PID_MAX = 0x2D05

    const val AOA_MANUFACTURER = "DUO"
    const val AOA_MODEL = "DUO_USB_LINK"
    const val AOA_DESCRIPTION = "DUO Direct USB-C Link"
    const val AOA_VERSION = "1.0"
    const val AOA_URI = "https://github.com/doanlongarx/duo-remote"
    const val AOA_SERIAL = "DUO-USB-001"

    enum class DeviceClassification {
        AOA_READY,
        ANDROID_HANDSHAKE,
        IGNORE
    }

    private val KNOWN_ANDROID_OEM_VIDS = setOf(
        0x18D1, // Google
        0x2717, // Xiaomi
        0x12D1, // Huawei / Honor
        0x351B, // Honor
        0x04E8, // Samsung
        0x05C6, // Qualcomm
        0x0E8D, // MediaTek
        0x2A70, // OnePlus
        0x22D9, // Oppo / Realme
        0x2D95, // Vivo
        0x0FCE, // Sony
        0x22B8, // Motorola
        0x0B05, // ASUS
        0x17EF, // Lenovo
        0x0BB4, // HTC
        0x2B0E, // Nothing
        0x1004, // LG
        0x19D2, // ZTE
        0x0955, // NVIDIA
        0x2916  // Android generic
    )

    // Standard USB interface classes
    private const val CLASS_AUDIO = 0x01
    private const val CLASS_COMM = 0x02
    private const val CLASS_HID = 0x03
    private const val CLASS_STILL_IMAGE = 0x06 // MTP / PTP
    private const val CLASS_PRINTER = 0x07
    private const val CLASS_MASS_STORAGE = 0x08
    private const val CLASS_HUB = 0x09
    private const val CLASS_WIRELESS = 0xE0 // RNDIS / NCM
    private const val CLASS_VENDOR_SPEC = 0xFF // ADB / MTP vendor / AOA

    fun classifyUsbDevice(
        vendorId: Int,
        productId: Int,
        deviceClass: Int,
        interfaceClasses: List<Int>
    ): DeviceClassification {
        if (vendorId == AOA_VENDOR_ID && productId in AOA_PID_MIN..AOA_PID_MAX) {
            return DeviceClassification.AOA_READY
        }
        // Never touch USB hubs, pure mice/keyboards (HID), audio DACs, printers, or flash drives
        if (deviceClass == CLASS_HUB || deviceClass == CLASS_HID || deviceClass == CLASS_AUDIO || deviceClass == CLASS_PRINTER) {
            return DeviceClassification.IGNORE
        }
        val hasPurePeripheralOnly = interfaceClasses.isNotEmpty() && interfaceClasses.all {
            it == CLASS_HID || it == CLASS_AUDIO || it == CLASS_PRINTER || it == CLASS_HUB || it == CLASS_MASS_STORAGE
        }
        if (hasPurePeripheralOnly && vendorId !in KNOWN_ANDROID_OEM_VIDS) {
            return DeviceClassification.IGNORE
        }
        if (vendorId in KNOWN_ANDROID_OEM_VIDS) {
            return DeviceClassification.ANDROID_HANDSHAKE
        }
        val hasAndroidLikeIf = interfaceClasses.any {
            it == CLASS_VENDOR_SPEC || it == CLASS_STILL_IMAGE || it == CLASS_WIRELESS || it == CLASS_COMM
        }
        return if (hasAndroidLikeIf) DeviceClassification.ANDROID_HANDSHAKE else DeviceClassification.IGNORE
    }

    data class Frame(
        val cmd: Byte,
        val flags: Byte,
        val streamId: Int,
        val payload: ByteArray
    )

    fun encodeFrame(
        cmd: Byte,
        streamId: Int,
        payload: ByteArray = ByteArray(0),
        offset: Int = 0,
        length: Int = payload.size - offset,
        flags: Byte = 0
    ): ByteArray {
        val safeLen = length.coerceIn(0, MAX_PAYLOAD_BYTES)
        val out = ByteArray(HEADER_SIZE + safeLen)
        out[0] = MAGIC_0
        out[1] = MAGIC_1
        out[2] = cmd
        out[3] = flags
        ByteBuffer.wrap(out, 4, 8).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(streamId)
            putInt(safeLen)
        }
        if (safeLen > 0) {
            System.arraycopy(payload, offset, out, HEADER_SIZE, safeLen)
        }
        return out
    }

    fun encodeOpenPayload(targetPort: Int): ByteArray {
        val buf = ByteArray(2)
        buf[0] = ((targetPort shr 8) and 0xFF).toByte()
        buf[1] = (targetPort and 0xFF).toByte()
        return buf
    }

    fun decodeOpenPort(payload: ByteArray): Int {
        if (payload.size < 2) return 0
        return ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
    }

    /**
     * Stateful streaming frame decoder tolerant of arbitrary USB bulk segmentation & resync.
     */
    class StreamFrameDecoder {
        private val buffer = ByteArrayOutputStream(32768)
        private var pending = ByteArray(0)
        private var readPos = 0

        fun feed(chunk: ByteArray, length: Int = chunk.size): List<Frame> {
            if (length <= 0) return emptyList()
            val remaining = pending.size - readPos
            val merged = ByteArray(remaining + length)
            if (remaining > 0) {
                System.arraycopy(pending, readPos, merged, 0, remaining)
            }
            System.arraycopy(chunk, 0, merged, remaining, length)
            pending = merged
            readPos = 0

            val frames = mutableListOf<Frame>()
            while (pending.size - readPos >= HEADER_SIZE) {
                // Resync to magic "DU" if stream had leading noise
                if (pending[readPos] != MAGIC_0 || pending[readPos + 1] != MAGIC_1) {
                    readPos++
                    continue
                }
                val cmd = pending[readPos + 2]
                val flags = pending[readPos + 3]
                val bb = ByteBuffer.wrap(pending, readPos + 4, 8).order(ByteOrder.BIG_ENDIAN)
                val streamId = bb.int
                val payloadLen = bb.int
                if (payloadLen < 0 || payloadLen > MAX_PAYLOAD_BYTES) {
                    // Corrupted header -> advance past magic and resync
                    readPos += 2
                    continue
                }
                val totalLen = HEADER_SIZE + payloadLen
                if (pending.size - readPos < totalLen) {
                    break // Wait for more bytes
                }
                val payload = if (payloadLen > 0) {
                    pending.copyOfRange(readPos + HEADER_SIZE, readPos + totalLen)
                } else {
                    ByteArray(0)
                }
                frames.add(Frame(cmd, flags, streamId, payload))
                readPos += totalLen
            }

            if (readPos > 0) {
                pending = if (readPos >= pending.size) {
                    ByteArray(0)
                } else {
                    pending.copyOfRange(readPos, pending.size)
                }
                readPos = 0
            }
            return frames
        }

        fun reset() {
            buffer.reset()
            pending = ByteArray(0)
            readPos = 0
        }
    }
}
