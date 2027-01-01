package com.duo.remote.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * Unified cross-app USB Audio / audioserver arbitration contract shared across ALL user apps:
 * - com.duo.remote (DUO)
 * - com.hifihub.tv (Hires-DAC)
 * - com.sounddac.player (Sound-DAC)
 * - com.wifihires.audio (WifiHiResAudio)
 * - com.mibox.usbdacbridge (USB DAC Bridge)
 * - Any future app listening on `com.hires.audio.ACTION_USB_AUDIO_CLAIM`.
 *
 * Rule: "Last Active / Foreground App Wins — Idle Apps Never Hold Exclusive USB or AudioTrack."
 * Zero prompts, zero EBUSY conflicts, zero audioserver stalls.
 */
object UsbAudioArbitrationProtocol {
    private const val TAG = "DuoUsbAudioArb"

    const val ACTION_USB_AUDIO_CLAIM = "com.hires.audio.ACTION_USB_AUDIO_CLAIM"
    const val ACTION_USB_AUDIO_RELEASE = "com.hires.audio.ACTION_USB_AUDIO_RELEASE"

    const val EXTRA_OWNER_PACKAGE = "owner_package"
    const val EXTRA_OWNER_MODE = "owner_mode"
    const val EXTRA_TIMESTAMP_MS = "timestamp_ms"
    const val EXTRA_REASON = "reason"

    const val MODE_DIRECT_USB = "DIRECT_USB"
    const val MODE_SYSTEM_AUDIO = "SYSTEM_AUDIO"

    const val PKG_DUO = "com.duo.remote"
    const val PKG_HIRES_DAC = "com.hifihub.tv"
    const val PKG_SOUND_DAC = "com.sounddac.player"
    const val PKG_WIFI_HIRES = "com.wifihires.audio"
    const val PKG_USB_BRIDGE = "com.mibox.usbdacbridge"

    const val LEGACY_BRIDGE_ACTION_YIELD = "com.mibox.usbdacbridge.ACTION_YIELD_USB"
    const val LEGACY_BRIDGE_ACTION_RESUME = "com.mibox.usbdacbridge.ACTION_RESUME_USB"

    val KNOWN_PEER_PACKAGES = listOf(
        PKG_DUO,
        PKG_HIRES_DAC,
        PKG_SOUND_DAC,
        PKG_WIFI_HIRES,
        PKG_USB_BRIDGE
    )

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)
    }

    /**
     * Pure deterministic last-active-wins arbitration check (safe for JVM unit tests).
     * Returns true if [ownPackage] must immediately yield audio/USB to [claimPackage].
     */
    fun shouldYieldToClaim(
        ownPackage: String,
        claimPackage: String?,
        claimTimestampMs: Long,
        lastOwnClaimTimestampMs: Long
    ): Boolean {
        val other = claimPackage?.trim().orEmpty()
        if (other.isEmpty() || other.equals(ownPackage, ignoreCase = true)) return false
        if (claimTimestampMs > 0L && lastOwnClaimTimestampMs > 0L && claimTimestampMs < lastOwnClaimTimestampMs) {
            return false
        }
        return true
    }

    fun broadcastClaim(
        context: Context,
        mode: String = MODE_SYSTEM_AUDIO,
        reason: String,
        timestampMs: Long = System.currentTimeMillis()
    ): Int {
        val ownPkg = context.packageName
        var notifiedCount = 0

        // 1. Ecosystem-wide implicit broadcast for all running dynamic receivers (including future apps)
        runCatching {
            context.sendBroadcast(
                Intent(ACTION_USB_AUDIO_CLAIM).apply {
                    putExtra(EXTRA_OWNER_PACKAGE, ownPkg)
                    putExtra(EXTRA_OWNER_MODE, mode)
                    putExtra(EXTRA_TIMESTAMP_MS, timestampMs)
                    putExtra(EXTRA_REASON, reason)
                }
            )
        }.onFailure { err ->
            Log.w(TAG, "Global USB_AUDIO_CLAIM failed: ${err.message}")
        }

        // 2. Explicit-package broadcasts for static manifest receivers (e.g. usb-dac-bridge on Android 8+)
        for (peer in KNOWN_PEER_PACKAGES) {
            if (peer.equals(ownPkg, ignoreCase = true)) continue
            if (!isPackageInstalled(context, peer)) continue
            notifiedCount++
            if (peer == PKG_USB_BRIDGE) {
                runCatching {
                    context.sendBroadcast(
                        Intent(ACTION_USB_AUDIO_CLAIM).apply {
                            setPackage(PKG_USB_BRIDGE)
                            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                            putExtra(EXTRA_OWNER_PACKAGE, ownPkg)
                            putExtra(EXTRA_OWNER_MODE, mode)
                            putExtra(EXTRA_TIMESTAMP_MS, timestampMs)
                            putExtra(EXTRA_REASON, reason)
                        }
                    )
                }
                val legacyAction = if (mode == MODE_DIRECT_USB) {
                    LEGACY_BRIDGE_ACTION_YIELD
                } else {
                    LEGACY_BRIDGE_ACTION_RESUME
                }
                runCatching {
                    context.sendBroadcast(
                        Intent(legacyAction).apply {
                            setPackage(PKG_USB_BRIDGE)
                            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                        }
                    )
                }
            }
        }
        Log.i(TAG, "Broadcast USB_AUDIO_CLAIM(owner=$ownPkg, mode=$mode, peers=$notifiedCount): $reason")
        return notifiedCount
    }

    fun broadcastRelease(
        context: Context,
        reason: String,
        timestampMs: Long = System.currentTimeMillis()
    ): Int {
        val ownPkg = context.packageName
        var notifiedCount = 0

        runCatching {
            context.sendBroadcast(
                Intent(ACTION_USB_AUDIO_RELEASE).apply {
                    putExtra(EXTRA_OWNER_PACKAGE, ownPkg)
                    putExtra(EXTRA_TIMESTAMP_MS, timestampMs)
                    putExtra(EXTRA_REASON, reason)
                }
            )
        }.onFailure { err ->
            Log.w(TAG, "Global USB_AUDIO_RELEASE failed: ${err.message}")
        }

        for (peer in KNOWN_PEER_PACKAGES) {
            if (peer.equals(ownPkg, ignoreCase = true)) continue
            if (!isPackageInstalled(context, peer)) continue
            notifiedCount++
            if (peer == PKG_USB_BRIDGE) {
                runCatching {
                    context.sendBroadcast(
                        Intent(ACTION_USB_AUDIO_RELEASE).apply {
                            setPackage(PKG_USB_BRIDGE)
                            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                            putExtra(EXTRA_OWNER_PACKAGE, ownPkg)
                            putExtra(EXTRA_TIMESTAMP_MS, timestampMs)
                            putExtra(EXTRA_REASON, reason)
                        }
                    )
                }
            }
        }
        Log.i(TAG, "Broadcast USB_AUDIO_RELEASE(owner=$ownPkg, peers=$notifiedCount): $reason")
        return notifiedCount
    }

    fun registerClaimReceiver(context: Context, receiver: BroadcastReceiver) {
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_AUDIO_CLAIM)
            addAction(LEGACY_BRIDGE_ACTION_YIELD)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            context.registerReceiver(receiver, filter)
        }
    }

    fun requestAudioFocus(
        audioManager: AudioManager,
        listener: AudioManager.OnAudioFocusChangeListener
    ): AudioFocusRequest? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                audioManager.requestAudioFocus(req)
                req
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    listener,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN
                )
                null
            }
        }.getOrNull()
    }

    fun abandonAudioFocus(
        audioManager: AudioManager,
        request: AudioFocusRequest?,
        listener: AudioManager.OnAudioFocusChangeListener
    ) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && request != null) {
                audioManager.abandonAudioFocusRequest(request)
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(listener)
            }
        }
    }
}
