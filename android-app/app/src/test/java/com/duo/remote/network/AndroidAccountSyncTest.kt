package com.duo.remote.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidAccountSyncTest {

    @Test
    fun emailAndPhoneNormalizationMatchesWindowsRules() {
        val e = AccountSyncCrypto.normalizeAccountIdentifier("email", "  User.Name@Gmail.COM ")
        assertTrue(e is AccountSyncCrypto.NormalizeResult.Ok)
        assertEquals("email:user.name@gmail.com", (e as AccountSyncCrypto.NormalizeResult.Ok).canonical)

        val badE = AccountSyncCrypto.normalizeAccountIdentifier("email", "invalid")
        assertTrue(badE is AccountSyncCrypto.NormalizeResult.Error)

        val p1 = AccountSyncCrypto.normalizeAccountIdentifier("phone", "0901 234 567") as AccountSyncCrypto.NormalizeResult.Ok
        val p2 = AccountSyncCrypto.normalizeAccountIdentifier("phone", "+84 901-234-567") as AccountSyncCrypto.NormalizeResult.Ok
        val p3 = AccountSyncCrypto.normalizeAccountIdentifier("phone", "84901234567") as AccountSyncCrypto.NormalizeResult.Ok
        val p4 = AccountSyncCrypto.normalizeAccountIdentifier("phone", "0084 901 234 567") as AccountSyncCrypto.NormalizeResult.Ok
        assertEquals("phone:84901234567", p1.canonical)
        assertEquals(p1.canonical, p2.canonical)
        assertEquals(p1.canonical, p3.canonical)
        assertEquals(p1.canonical, p4.canonical)

        val badP = AccountSyncCrypto.normalizeAccountIdentifier("phone", "1234")
        assertTrue(badP is AccountSyncCrypto.NormalizeResult.Error)
    }

    @Test
    fun topicHashAndAesGcmRoundTripAndWindowsCrossPlatformVector() {
        val canonical = "email:test.duo@gmail.com"
        val pw = "my-secret-sync-pw"

        // Exact cross-platform match with Windows electron/accountSync.ts
        assertEquals("2de4e39355d2cb7af11771f84af2d58e", AccountSyncCrypto.computeAccountTopicHash(canonical))
        val keyHex = AccountSyncCrypto.deriveAccountKey(canonical, pw).joinToString("") { "%02x".format(it) }
        assertEquals("07b08fd39d4e51384e50c75b99b9d9459cf5c8d1093bf8994cbe0263b8ecedc7", keyHex)

        // Decrypt real envelope encrypted by Windows Node.js crypto.createCipheriv('aes-256-gcm')
        val windowsEnv = """{"v":1,"iv":"XssfEHPWW/fmCKu0","ct":"wcQrUXrDSCDN4dRhj1cZJF2l3wUhTrkuyLpmupQFhjvqHsRNUSLnMSvdS4KNGNSi0YW3ejdTVK2eNgVe","tag":"ndBdeVls40M3UWmVnl/v6Q==","ts":1798263146994}"""
        val (winPlain, winReason) = AccountSyncCrypto.decryptEnvelopeRaw(canonical, pw, windowsEnv)
        assertEquals("ok", winReason)
        assertEquals("""{"themeMode":"dark","language":"vi","spatialCardOpacity":65}""", winPlain)

        // Android encrypt -> Android decrypt round-trip
        val rawPayload = """{"themeMode":"dark","language":"vi","spatialCardOpacity":65,"updatedAt":1798260000000}"""
        val env = AccountSyncCrypto.encryptEnvelopeRaw(canonical, pw, rawPayload)
        val (dec, okReason) = AccountSyncCrypto.decryptEnvelopeRaw(canonical, pw, env)
        assertEquals("ok", okReason)
        assertNotNull(dec)
        assertEquals(rawPayload, dec)

        // Wrong password must fail GCM authentication cleanly
        val (wrongObj, wrongReason) = AccountSyncCrypto.decryptEnvelopeRaw(canonical, "wrong-pw", env)
        assertNull(wrongObj)
        assertEquals("wrong_password", wrongReason)

        // Malformed envelope rejected as invalid
        val (badObj, badReason) = AccountSyncCrypto.decryptEnvelopeRaw(canonical, pw, "{}")
        assertNull(badObj)
        assertEquals("invalid", badReason)
    }

    @Test
    fun rdpUriKeepsLiteralColonsForMicrosoftRemoteDesktop() {
        val proxy = AndroidRdpTunnelProxy(okhttp3.OkHttpClient())
        val uri = proxy.buildRdpUri("127.0.0.1:54321", "ADMIN")
        assertEquals("rdp://full%20address=s:127.0.0.1:54321&username=s:ADMIN&audiomode=i:0&redirectclipboard=i:1", uri)
        assertTrue(!uri.contains("%3A"))
        assertTrue(!uri.contains("%3a"))

        val uriSpaces = proxy.buildRdpUri("192.168.1.50:3389", "Doan Long")
        assertEquals("rdp://full%20address=s:192.168.1.50:3389&username=s:Doan%20Long&audiomode=i:0&redirectclipboard=i:1", uriSpaces)
    }
}
