package com.duo.remote.media

import com.duo.remote.core.TrackInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DuoMediaBrowseCatalogTest {

    private val sampleTracks = listOf(
        TrackInfo(
            id = "w1",
            title = "Hotel California",
            artist = "Eagles",
            album = "Hell Freezes Over",
            ext = ".flac",
            size = 42_000_000L,
            durationMs = 390_000L,
            sampleRateHz = 96000,
            bitDepth = 24,
            isLossless = true,
            isDsd = false,
            formatBadge = "FLAC 24/96",
            source = "windows",
            streamPath = "/api/music/stream/w1"
        ),
        TrackInfo(
            id = "a1",
            title = "Nơi Này Có Anh",
            artist = "Sơn Tùng M-TP",
            album = "Single",
            ext = ".mp3",
            size = 9_500_000L,
            durationMs = 260_000L,
            sampleRateHz = 44100,
            bitDepth = 16,
            isLossless = false,
            isDsd = false,
            formatBadge = "MP3 320k",
            source = "android",
            streamPath = "/api/android-music/stream/a1"
        )
    )

    @Test
    fun `encodeMediaId and findByMediaId roundtrip accurately across sources`() {
        val idWin = DuoMediaBrowseCatalog.encodeMediaId(sampleTracks[0])
        assertEquals("windows:w1", idWin)
        val found = DuoMediaBrowseCatalog.findByMediaId(sampleTracks, idWin)
        assertNotNull(found)
        assertEquals("Hotel California", found?.title)

        val fallback = DuoMediaBrowseCatalog.findByMediaId(sampleTracks, "a1")
        assertEquals("Nơi Này Có Anh", fallback?.title)

        assertNull(DuoMediaBrowseCatalog.findByMediaId(sampleTracks, "unknown"))
    }

    @Test
    fun `searchTracks matches title, artist, and album case-insensitively`() {
        val byArtist = DuoMediaBrowseCatalog.searchTracks(sampleTracks, "eagles")
        assertEquals(1, byArtist.size)
        assertEquals("w1", byArtist.first().id)

        val byTitle = DuoMediaBrowseCatalog.searchTracks(sampleTracks, "nơi này")
        assertEquals(1, byTitle.size)
        assertEquals("a1", byTitle.first().id)

        val all = DuoMediaBrowseCatalog.searchTracks(sampleTracks, "")
        assertEquals(2, all.size)
    }

    @Test
    fun `formatVolumeSubtitle reflects muted and percentage states`() {
        assertEquals("Đã tắt tiếng (0%)", DuoMediaBrowseCatalog.formatVolumeSubtitle(0, false))
        assertEquals("Đã tắt tiếng (0%)", DuoMediaBrowseCatalog.formatVolumeSubtitle(60, true))
        assertEquals("Âm lượng: 75%", DuoMediaBrowseCatalog.formatVolumeSubtitle(75, false))
    }
}
