package com.duo.remote.core

import com.android.apksig.ApkVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class AabPackageConverterTest {

    @Test
    fun mapsStandardAabEntriesToApkPaths() {
        assertEquals("AndroidManifest.xml", AabPackageConverter.mapAabEntryToApkPath("base/manifest/AndroidManifest.xml"))
        assertEquals("resources.pb", AabPackageConverter.mapAabEntryToApkPath("base/resources.pb"))
        assertEquals("classes.dex", AabPackageConverter.mapAabEntryToApkPath("base/dex/classes.dex"))
        assertEquals("classes2.dex", AabPackageConverter.mapAabEntryToApkPath("base/dex/classes2.dex"))
        assertEquals("res/layout/main.xml", AabPackageConverter.mapAabEntryToApkPath("base/res/layout/main.xml"))
        assertEquals("assets/data.bin", AabPackageConverter.mapAabEntryToApkPath("base/assets/data.bin"))
        assertEquals("lib/arm64-v8a/libfoo.so", AabPackageConverter.mapAabEntryToApkPath("base/lib/arm64-v8a/libfoo.so"))
        assertEquals("kotlin/reflect.kotlin_builtins", AabPackageConverter.mapAabEntryToApkPath("base/root/kotlin/reflect.kotlin_builtins"))

        assertNull(AabPackageConverter.mapAabEntryToApkPath("BundleConfig.pb"))
        assertNull(AabPackageConverter.mapAabEntryToApkPath("META-INF/MANIFEST.MF"))
        assertNull(AabPackageConverter.mapAabEntryToApkPath("BUNDLE-METADATA/com.android.tools.build.libraries/dependencies.pb"))
        assertNull(AabPackageConverter.mapAabEntryToApkPath("base/root/META-INF/CERT.SF"))
    }

    @Test
    fun repacksAabFilteringToDevicePreferredAbi() {
        val dir = Files.createTempDirectory("duo_aab_repack_test").toFile()
        try {
            val aab = File(dir, "sample.aab")
            ZipOutputStream(FileOutputStream(aab)).use { zos ->
                fun put(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray())
                    zos.closeEntry()
                }
                put("BundleConfig.pb", "cfg")
                put("base/manifest/AndroidManifest.xml", "proto-manifest")
                put("base/resources.pb", "proto-res")
                put("base/dex/classes.dex", "dex-bytes")
                put("base/lib/arm64-v8a/libcore.so", "arm64-lib")
                put("base/lib/armeabi-v7a/libcore.so", "arm32-lib")
                put("base/lib/x86_64/libcore.so", "x86-lib")
                put("base/assets/hello.txt", "hello")
            }

            val protoApk = File(dir, "proto.apk")
            val res = AabPackageConverter.repackAabFileToProtoApk(aab, protoApk, listOf("arm64-v8a", "armeabi-v7a"))
            assertEquals("arm64-v8a", res.matchedAbi)
            assertEquals(1, res.dexCount)
            assertEquals(1, res.nativeLibCount)

            ZipFile(protoApk).use { zf ->
                assertNotNull(zf.getEntry("AndroidManifest.xml"))
                assertNotNull(zf.getEntry("resources.pb"))
                assertNotNull(zf.getEntry("classes.dex"))
                assertNotNull(zf.getEntry("lib/arm64-v8a/libcore.so"))
                assertNotNull(zf.getEntry("assets/hello.txt"))
                assertNull(zf.getEntry("lib/armeabi-v7a/libcore.so"))
                assertNull(zf.getEntry("lib/x86_64/libcore.so"))
                assertNull(zf.getEntry("BundleConfig.pb"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun alignsAndSignsApkWithValidV1V2V3Signatures() {
        val dir = Files.createTempDirectory("duo_aab_sign_test").toFile()
        try {
            val unsignedApk = File(dir, "unsigned.apk")
            ZipOutputStream(FileOutputStream(unsignedApk)).use { zos ->
                fun put(name: String, data: ByteArray) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(data)
                    zos.closeEntry()
                }
                put("AndroidManifest.xml", ByteArray(64) { 0x03 })
                put("resources.arsc", ByteArray(128) { 0x02 })
                put("classes.dex", ByteArray(256) { 0x64 })
                put("lib/arm64-v8a/libnative.so", ByteArray(512) { 0x7F })
            }

            val alignedApk = File(dir, "aligned.apk")
            val signedApk = File(dir, "signed.apk")
            val ksFile = File(dir, "signer.p12")

            AabPackageConverter.alignApkForInstall(unsignedApk, alignedApk)
            val (key1, cert1) = AabPackageConverter.loadOrCreateLocalSigningKey(ksFile)
            assertTrue(ksFile.exists() && ksFile.length() > 0L)
            // Loading a second time must return the exact same persistent certificate
            val (_, cert2) = AabPackageConverter.loadOrCreateLocalSigningKey(ksFile)
            assertEquals(cert1.serialNumber, cert2.serialNumber)

            AabPackageConverter.signApkWithKey(key1, cert1, alignedApk, signedApk)
            assertTrue(signedApk.exists() && signedApk.length() > 0L)

            val verifyResult = ApkVerifier.Builder(signedApk)
                .setMinCheckedPlatformVersion(21)
                .setMaxCheckedPlatformVersion(35)
                .build()
                .verify()
            assertTrue("Expected APK signature valid, errors=${verifyResult.errors}", verifyResult.isVerified)
            assertTrue(verifyResult.isVerifiedUsingV1Scheme)
            assertTrue(verifyResult.isVerifiedUsingV2Scheme)
            assertTrue(verifyResult.isVerifiedUsingV3Scheme)
            assertFalse(verifyResult.signerCertificates.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }
}
