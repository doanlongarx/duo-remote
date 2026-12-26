package com.duo.remote.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InternetRemoteResolverTest {

    @Test
    fun deviceIdNormalizationAndTopicHashMatchAcrossFormats() {
        assertEquals("699480923", InternetRemoteResolver.normalizeDeviceIdDigits("699 480 923"))
        assertEquals("699480923", InternetRemoteResolver.normalizeDeviceIdDigits("699-480-923"))
        assertEquals("699 480 923", InternetRemoteResolver.formatDeviceIdSpaced("699-480-923"))

        val h1 = InternetRemoteResolver.computeTopicHash("772-332-932")
        val h2 = InternetRemoteResolver.computeTopicHash("772 332 932")
        assertEquals(32, h1.length)
        assertEquals(h1, h2)
    }

    @Test
    fun derivedKeyIsDeterministic32Bytes() {
        val k1 = InternetRemoteResolver.deriveEncryptionKey("772-332-932", "msndw6xp3q")
        val k2 = InternetRemoteResolver.deriveEncryptionKey("772 332 932", " msndw6xp3q ")
        assertEquals(32, k1.size)
        assertTrue(k1.contentEquals(k2))
    }

    @Test
    fun malformedEnvelopeIsRejectedSafely() {
        val (obj, reason) = InternetRemoteResolver.decryptBeaconPayload("772332932", "abc123", "{}")
        assertNull(obj)
        assertEquals("invalid", reason)
    }
}
