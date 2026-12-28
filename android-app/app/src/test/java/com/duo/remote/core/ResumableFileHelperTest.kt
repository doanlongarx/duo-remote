package com.duo.remote.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ResumableFileHelperTest {

    @Test
    fun parseContentRangeHandles206And416AndInvalid() {
        val r206 = ResumableFileHelper.parseContentRange("bytes 1024-4095/8192")
        assertEquals(Triple(1024L, 4095L, 8192L), r206)

        val r416 = ResumableFileHelper.parseContentRange("bytes */8192")
        assertEquals(Triple(-1L, -1L, 8192L), r416)

        assertNull(ResumableFileHelper.parseContentRange(null))
        assertNull(ResumableFileHelper.parseContentRange("invalid"))
    }

    @Test
    fun deterministicTransferIdIsStablePerFileAndTarget() {
        val id1 = ResumableFileHelper.deterministicTransferId("movie.mp4", 1048576L, "1048576:abcd", "192.168.1.5:19840")
        val id2 = ResumableFileHelper.deterministicTransferId("movie.mp4", 1048576L, "1048576:abcd", "192.168.1.5:19840")
        val idOtherTarget = ResumableFileHelper.deterministicTransferId("movie.mp4", 1048576L, "1048576:abcd", "192.168.1.9:19840")
        assertEquals(id1, id2)
        assertEquals(12, id1.length)
        assertNotEquals(id1, idOtherTarget)
    }

    @Test
    fun skipExactAdvancesAcrossPartialSkips() {
        val data = ByteArray(10_000) { (it % 251).toByte() }
        val trickyStream = object : ByteArrayInputStream(data) {
            override fun skip(n: Long): Long = super.skip(minOf(n, 73L))
        }
        assertTrue(ResumableFileHelper.skipExact(trickyStream, 4321L))
        assertEquals(data[4321].toInt() and 0xFF, trickyStream.read())
    }

    @Test
    fun isValidApkFileRejectsTruncatedAndAcceptsValidApkZip() {
        val valid = File.createTempFile("duo_valid_", ".apk")
        val truncated = File.createTempFile("duo_trunc_", ".apk")
        try {
            val randomBytes = ByteArray(12_000).also { java.util.Random(42L).nextBytes(it) }
            ZipOutputStream(valid.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                zos.write(randomBytes)
                zos.closeEntry()
            }
            assertTrue(AppUpdater.isValidApkFile(valid, valid.length()))
            assertFalse(AppUpdater.isValidApkFile(valid, valid.length() + 100L))

            val bytes = valid.readBytes()
            truncated.writeBytes(bytes.copyOf(bytes.size / 2))
            assertFalse(AppUpdater.isValidApkFile(truncated, valid.length()))
            assertFalse(AppUpdater.isValidApkFile(truncated, -1L))
        } finally {
            valid.delete()
            truncated.delete()
        }
    }
}
