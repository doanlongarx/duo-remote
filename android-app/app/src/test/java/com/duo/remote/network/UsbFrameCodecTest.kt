package com.duo.remote.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbFrameCodecTest {

    @Test
    fun encodeAndDecodeFragmentedAndCoalescedFrames() {
        val f1 = UsbFrameCodec.encodeFrame(UsbFrameCodec.CMD_HELLO, 0, """{"name":"MNA-AL00"}""".toByteArray())
        val f2 = UsbFrameCodec.encodeFrame(UsbFrameCodec.CMD_OPEN, 3, UsbFrameCodec.encodeOpenPayload(19843))
        val f3 = UsbFrameCodec.encodeFrame(UsbFrameCodec.CMD_DATA, 3, ByteArray(1024) { (it % 251).toByte() })

        // Prepend random leading noise to test magic resync + split across tiny 7-byte USB reads
        val stream = byteArrayOf(0x00, 0x7F, 0x44, 0x01) + f1 + f2 + f3
        val decoder = UsbFrameCodec.StreamFrameDecoder()
        val decoded = mutableListOf<UsbFrameCodec.Frame>()

        var pos = 0
        while (pos < stream.size) {
            val step = minOf(7, stream.size - pos)
            decoded.addAll(decoder.feed(stream.copyOfRange(pos, pos + step)))
            pos += step
        }

        assertEquals(3, decoded.size)
        assertEquals(UsbFrameCodec.CMD_HELLO, decoded[0].cmd)
        assertEquals("""{"name":"MNA-AL00"}""", String(decoded[0].payload))
        assertEquals(UsbFrameCodec.CMD_OPEN, decoded[1].cmd)
        assertEquals(3, decoded[1].streamId)
        assertEquals(19843, UsbFrameCodec.decodeOpenPort(decoded[1].payload))
        assertEquals(UsbFrameCodec.CMD_DATA, decoded[2].cmd)
        assertEquals(1024, decoded[2].payload.size)
        assertArrayEquals(ByteArray(1024) { (it % 251).toByte() }, decoded[2].payload)
    }

    @Test
    fun frameAlwaysFitsInAndroidAoa16KbLimit() {
        val maxFrame = UsbFrameCodec.encodeFrame(
            UsbFrameCodec.CMD_DATA,
            99,
            ByteArray(UsbFrameCodec.MAX_PAYLOAD_BYTES) { 0x5A }
        )
        assert(maxFrame.size <= UsbFrameCodec.MAX_USB_PACKET_BYTES)
    }

    @Test
    fun classifiesHuaweiXiaomiAndAoaDevicesAccurately() {
        // Huawei MNA-AL00 VID=0x12D1
        assertEquals(
            UsbFrameCodec.DeviceClassification.ANDROID_HANDSHAKE,
            UsbFrameCodec.classifyUsbDevice(0x12D1, 0x107E, 0x00, listOf(0xFF, 0x06))
        )
        // Xiaomi M2105K81AC VID=0x2717
        assertEquals(
            UsbFrameCodec.DeviceClassification.ANDROID_HANDSHAKE,
            UsbFrameCodec.classifyUsbDevice(0x2717, 0xFF48, 0x00, listOf(0xFF))
        )
        // AOA mode device (0x18D1:0x2D01)
        assertEquals(
            UsbFrameCodec.DeviceClassification.AOA_READY,
            UsbFrameCodec.classifyUsbDevice(0x18D1, 0x2D01, 0x00, listOf(0xFF))
        )
        // USB Mouse (HID only, Logitech VID=0x046D) -> must be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(0x046D, 0xC52B, 0x00, listOf(0x03))
        )
        // USB Hub -> must be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(0x2109, 0x2817, 0x09, listOf(0x09))
        )
        // Internal MediaTek MT7663 Wi-Fi/BT combo chip on MiBox (0x0E8D:0x7663) -> MUST be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(
                vendorId = 0x0E8D,
                productId = 0x7663,
                deviceClass = 0xEF,
                interfaceClasses = listOf(0xE0, 0xE0, 0xFF),
                interfaceSubclasses = listOf(0x01, 0x01, 0xFF),
                interfaceProtocols = listOf(0x01, 0x01, 0xFF),
                productName = "Wireless_Device",
                interfaceNames = listOf("BT_ACL_If", "BT_SCO_If", "WiFi_If")
            )
        )
        // Generic Bluetooth HCI USB dongle (any vendor) -> MUST be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(
                vendorId = 0x0BDA,
                productId = 0x8771,
                deviceClass = 0xE0,
                interfaceClasses = listOf(0xE0),
                interfaceSubclasses = listOf(0x01),
                interfaceProtocols = listOf(0x01),
                productName = "Bluetooth Radio",
                interfaceNames = emptyList()
            )
        )
        // Real MediaTek Android phone (MTP + ADB, NOT MT76xx/79xx wireless chip) -> still recognized!
        assertEquals(
            UsbFrameCodec.DeviceClassification.ANDROID_HANDSHAKE,
            UsbFrameCodec.classifyUsbDevice(
                vendorId = 0x0E8D,
                productId = 0x2008,
                deviceClass = 0x00,
                interfaceClasses = listOf(0x06, 0xFF),
                interfaceSubclasses = listOf(0x01, 0x42),
                interfaceProtocols = listOf(0x01, 0x01),
                productName = "Android Phone",
                interfaceNames = listOf("MTP", "ADB Interface")
            )
        )
        // Composite Hi-Res USB DAC (XMOS / FiiO / Topping: IAD 0xEF + CLASS_AUDIO 0x01 + DFU/Vendor 0xFF) -> MUST be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(
                vendorId = 0x20B1,
                productId = 0x3008,
                deviceClass = 0xEF,
                interfaceClasses = listOf(0x01, 0x01, 0xFE, 0xFF),
                productName = "XMOS USB Audio 2.0 DAC"
            )
        )
        // OEM-VID USB-C Audio Dongle (e.g. Huawei 0x12D1 / Samsung 0x04E8 / Sony 0x0FCE with CLASS_AUDIO 0x01 + HID 0x03) -> MUST be ignored!
        assertEquals(
            UsbFrameCodec.DeviceClassification.IGNORE,
            UsbFrameCodec.classifyUsbDevice(
                vendorId = 0x12D1,
                productId = 0x3A07,
                deviceClass = 0x00,
                interfaceClasses = listOf(0x01, 0x01, 0x01, 0x03),
                productName = "HUAWEI USB-C HEADSET"
            )
        )
    }
}
