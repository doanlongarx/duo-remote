package com.duo.remote.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbAudioArbitrationProtocolTest {

    @Test
    fun yieldsToOtherAppWithNewerOrZeroTimestamp() {
        assertTrue(
            UsbAudioArbitrationProtocol.shouldYieldToClaim(
                ownPackage = "com.duo.remote",
                claimPackage = "com.hifihub.tv",
                claimTimestampMs = 2000L,
                lastOwnClaimTimestampMs = 1000L
            )
        )
        assertTrue(
            UsbAudioArbitrationProtocol.shouldYieldToClaim(
                ownPackage = "com.duo.remote",
                claimPackage = "com.wifihires.audio",
                claimTimestampMs = 0L,
                lastOwnClaimTimestampMs = 1000L
            )
        )
    }

    @Test
    fun ignoresSelfOrBlankOrStaleClaim() {
        assertFalse(
            UsbAudioArbitrationProtocol.shouldYieldToClaim(
                ownPackage = "com.duo.remote",
                claimPackage = "com.duo.remote",
                claimTimestampMs = 5000L,
                lastOwnClaimTimestampMs = 1000L
            )
        )
        assertFalse(
            UsbAudioArbitrationProtocol.shouldYieldToClaim(
                ownPackage = "com.duo.remote",
                claimPackage = "",
                claimTimestampMs = 5000L,
                lastOwnClaimTimestampMs = 1000L
            )
        )
        assertFalse(
            UsbAudioArbitrationProtocol.shouldYieldToClaim(
                ownPackage = "com.duo.remote",
                claimPackage = "com.hifihub.tv",
                claimTimestampMs = 500L,
                lastOwnClaimTimestampMs = 1000L
            )
        )
    }

    @Test
    fun knownPeersContainAllEcosystemApps() {
        val peers = UsbAudioArbitrationProtocol.KNOWN_PEER_PACKAGES
        assertTrue(peers.contains("com.duo.remote"))
        assertTrue(peers.contains("com.hifihub.tv"))
        assertTrue(peers.contains("com.sounddac.player"))
        assertTrue(peers.contains("com.wifihires.audio"))
        assertTrue(peers.contains("com.mibox.usbdacbridge"))
    }
}
