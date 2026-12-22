package com.duo.remote.media

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.duo.remote.core.DuoLogger

data class AuracastCapability(
    val bluetoothEnabled: Boolean = false,
    val leAudioSupported: Boolean = false,
    val broadcastSourceSupported: Boolean = false,
    val broadcastAssistantSupported: Boolean = false,
    val statusText: String = ""
)

/**
 * Bluetooth Auracast (LE Audio Broadcast) capability detector & launcher for Android 13+ (API 33+).
 * Safely handles older Android versions (9-12) without crashing and guides users to OS Audio Sharing
 * when system-privileged BluetoothLeBroadcast APIs require OEM system permissions.
 */
object AuracastController {

    fun inspectCapability(context: Context): AuracastCapability {
        val bm = context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = bm?.adapter
        if (adapter == null) {
            return AuracastCapability(
                statusText = "Thiết bị không có phần cứng Bluetooth."
            )
        }
        val btOn = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return AuracastCapability(
                bluetoothEnabled = btOn,
                leAudioSupported = false,
                broadcastSourceSupported = false,
                broadcastAssistantSupported = false,
                statusText = "Android ${Build.VERSION.RELEASE} chưa hỗ trợ Bluetooth Auracast (yêu cầu Android 13+ & phần cứng LE Audio). Khuyên dùng HotspotAudio ngay bên dưới."
            )
        }

        val leSupported = runCatching {
            adapter.isLeAudioSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
        }.getOrDefault(false)
        val sourceSupported = runCatching {
            adapter.isLeAudioBroadcastSourceSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
        }.getOrDefault(false)
        val assistantSupported = runCatching {
            adapter.isLeAudioBroadcastAssistantSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
        }.getOrDefault(false)

        val msg = when {
            !btOn -> "Bluetooth đang tắt — hãy bật Bluetooth để phát hoặc nhận sóng Auracast (LE Audio)."
            sourceSupported -> "Sẵn sàng phát sóng Bluetooth Auracast (LE Audio Broadcast) tới không giới hạn thiết bị hỗ trợ."
            assistantSupported || leSupported -> "Thiết bị hỗ trợ nhận LE Audio / Auracast (không hỗ trợ làm nguồn phát — hãy dùng HotspotAudio để phát đa phòng)."
            else -> "Chip Bluetooth trên thiết bị này chưa hỗ trợ phần cứng Auracast (LE Audio). Hãy dùng HotspotAudio ngay bên dưới."
        }
        return AuracastCapability(
            bluetoothEnabled = btOn,
            leAudioSupported = leSupported,
            broadcastSourceSupported = sourceSupported,
            broadcastAssistantSupported = assistantSupported,
            statusText = msg
        )
    }

    /**
     * Opens system Audio Sharing / Bluetooth LE Audio Broadcast settings (Android 13-15 OEM entry points)
     * so the user can start/join an Auracast broadcast directly with full OS audio routing.
     */
    fun openAuracastSettings(context: Context, broadcastName: String = "DUO Auracast"): String {
        val cap = inspectCapability(context)
        DuoLogger.info(
            "audio",
            "Auracast launch requested ($broadcastName)",
            "bt=${cap.bluetoothEnabled} le=${cap.leAudioSupported} src=${cap.broadcastSourceSupported} asst=${cap.broadcastAssistantSupported}"
        )
        val intents = listOf(
            Intent("android.settings.AUDIO_SHARING_SETTINGS"),
            Intent("com.android.settings.BLUETOOTH_LE_AUDIO_BROADCAST"),
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        )
        for (it in intents) {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(it) }.isSuccess) {
                return if (cap.broadcastSourceSupported) {
                    "Đã mở cài đặt Bluetooth Auracast / Audio Sharing — chọn 'Chia sẻ âm thanh (Auracast)' để phát sóng \"$broadcastName\"."
                } else {
                    "Đã mở cài đặt Bluetooth (${cap.statusText})"
                }
            }
        }
        return cap.statusText
    }
}
