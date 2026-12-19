package app.constellarr.tv.feature.player

import app.constellarr.tv.core.api.OriginalVideo
import app.constellarr.tv.player.PlaybackStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaybackInfoTest {
    private val source = OriginalVideo("hevc", 3840, 2160, false, "DOVIWithHDR10Plus", 10, 23.976)

    @Test
    fun directPlayCanUseSourceDetailsWhileTracksLoad() {
        assertEquals("HEVC · 3840×2160 · 23.976 fps", streamFormat(null, source, converted = false))
        assertEquals("Dolby Vision + HDR10+", rangeLabel(source.rangeType))
        assertEquals("HDR10+", baseLayer(source.rangeType))
        assertNull(baseLayer("DOVI"))
        assertEquals("Dolby Vision + HLG", rangeLabel("DOVIWithHLG"))
        assertNull(rangeLabel("Unknown"))
    }

    @Test
    fun convertedStreamNeverInheritsOriginalVideo() {
        assertEquals("Not reported", streamFormat(null, source, converted = true))
        val stats = PlaybackStats("H264 - MPEG-4 AVC (part 10)", 1920, 1080, 24.0)
        assertEquals("H.264 · 1920×1080 · 24 fps", streamFormat(stats, source, converted = true))
        assertEquals("H.264", streamFormat(stats.copy(width = 0, frameRate = Double.NaN), source, converted = true))
    }

    @Test
    fun networkRateUsesRealElapsedTimeAndIgnoresCounterResets() {
        assertEquals(4.0, receiveMbps(512L, 1_000_512L, 2000L)!!, 0.0001)
        assertEquals(0.0, receiveMbps(512L, 512L, 1000L)!!, 0.0001)
        assertNull(receiveMbps(null, 512L, 1000L))
        assertNull(receiveMbps(512L, 0L, 1000L))
        assertNull(receiveMbps(0L, 512L, 0L))
    }
}
