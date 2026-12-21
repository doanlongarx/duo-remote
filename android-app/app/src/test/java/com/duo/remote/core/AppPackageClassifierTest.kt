package com.duo.remote.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppPackageClassifierTest {

    @Test
    fun recommendFormat_selectsBestPackageByAppNeeds() {
        assertEquals(AppPackageFormat.APK, AppPackageClassifier.recommendFormat(hasSplits = false, hasObb = false))
        assertEquals(AppPackageFormat.APKS, AppPackageClassifier.recommendFormat(hasSplits = true, hasObb = false))
        assertEquals(AppPackageFormat.XAPK, AppPackageClassifier.recommendFormat(hasSplits = false, hasObb = true))
        assertEquals(AppPackageFormat.XAPK, AppPackageClassifier.recommendFormat(hasSplits = true, hasObb = true))
    }

    @Test
    fun detectFormatByFileName_recognizesAllFiveFormats() {
        assertEquals(AppPackageFormat.APK, AppPackageClassifier.detectFormatByFileName("DUO.apk"))
        assertEquals(AppPackageFormat.AAB, AppPackageClassifier.detectFormatByFileName("release.AAB"))
        assertEquals(AppPackageFormat.APKS, AppPackageClassifier.detectFormatByFileName("App_v2.apks"))
        assertEquals(AppPackageFormat.XAPK, AppPackageClassifier.detectFormatByFileName("Game_HD.xapk"))
        assertEquals(AppPackageFormat.APKM, AppPackageClassifier.detectFormatByFileName("YouTube.apkm"))
        assertNull(AppPackageClassifier.detectFormatByFileName("archive.zip"))
        assertNull(AppPackageClassifier.detectFormatByFileName("no_extension"))
        assertTrue(AppPackageClassifier.isAppPackageFileName("sample.xapk"))
        assertFalse(AppPackageClassifier.isAppPackageFileName("readme.pdf"))
    }

    @Test
    fun classifyArchiveEntries_distinguishesAabApksXapkApkm() {
        val aab = AppPackageClassifier.classifyArchiveEntries(
            listOf("BundleConfig.pb", "base/manifest/AndroidManifest.xml", "base/dex/classes.dex")
        )
        assertTrue(aab.isAabBundle)
        assertTrue(aab.apkEntries.isEmpty())

        val xapk = AppPackageClassifier.classifyArchiveEntries(
            listOf(
                "manifest.json",
                "com.demo.game.apk",
                "config.arm64_v8a.apk",
                "Android/obb/com.demo.game/main.10.com.demo.game.obb"
            )
        )
        assertFalse(xapk.isAabBundle)
        assertTrue(xapk.hasXapkManifest)
        assertEquals(2, xapk.apkEntries.size)
        assertEquals(1, xapk.obbEntries.size)

        val apkm = AppPackageClassifier.classifyArchiveEntries(
            listOf("info.json", "base.apk", "split_config.arm64_v8a.apk", "split_config.vi.apk")
        )
        assertTrue(apkm.hasApkmInfo)
        assertEquals(3, apkm.apkEntries.size)
    }

    @Test
    fun filterCompatibleSplitApks_selectsDeviceAbiAndOrdersBaseFirst() {
        val entries = listOf(
            "split_config.armeabi_v7a.apk",
            "split_config.x86_64.apk",
            "split_config.arm64_v8a.apk",
            "split_config.xxhdpi.apk",
            "base.apk"
        )
        val filtered = AppPackageClassifier.filterCompatibleSplitApks(
            entries,
            deviceAbis = listOf("arm64-v8a", "armeabi-v7a")
        )
        assertEquals("base.apk", filtered.first())
        assertTrue(filtered.contains("split_config.arm64_v8a.apk"))
        assertTrue(filtered.contains("split_config.xxhdpi.apk"))
        assertFalse(filtered.contains("split_config.armeabi_v7a.apk"))
        assertFalse(filtered.contains("split_config.x86_64.apk"))
    }

    @Test
    fun sanitizeAppFileName_stripsIllegalCharacters() {
        assertEquals("My_App_2.0", AppPackageClassifier.sanitizeAppFileName("My/App: 2.0"))
        assertEquals("duo_app", AppPackageClassifier.sanitizeAppFileName("   ///   "))
    }
}
