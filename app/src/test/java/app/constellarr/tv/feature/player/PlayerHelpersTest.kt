package app.constellarr.tv.feature.player

import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.OriginalVideo
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.player.VideoProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHelpersTest {

    @Test
    fun videoProblemNoticeNamesWhatTheFileIsAndOffersConversion() {
        val missingDecoder = videoProblemNotice(
            VideoProblem.NoHardwareDecoder,
            OriginalVideo(codec = "av1", width = 3840, height = 2160, dolbyVisionOnly = false),
        )
        assertTrue(missingDecoder.message.contains("AV1 at 3840×2160"))
        assertTrue(missingDecoder.message.contains("Jellyfin can convert it"))

        val dolbyVision = videoProblemNotice(
            VideoProblem.DolbyVisionOnly,
            OriginalVideo(codec = "hevc", width = 3840, height = 2160, dolbyVisionOnly = true),
        )
        assertTrue(dolbyVision.message.contains("Dolby Vision"))
        assertTrue(dolbyVision.message.contains("lowers the picture quality"))
    }

    @Test
    fun selectResumePointRequiresPastTenSecondsAndUnderNinetyPercent() {
        assertEquals(0.0, selectResumePoint(0.0, 3600.0), 0.001)
        assertEquals(0.0, selectResumePoint(10.0, 3600.0), 0.001)
        assertEquals(11.0, selectResumePoint(11.0, 3600.0), 0.001)
        assertEquals(1800.0, selectResumePoint(1800.0, 3600.0), 0.001)
        assertEquals(3239.0, selectResumePoint(3239.0, 3600.0), 0.001)
        assertEquals(0.0, selectResumePoint(3240.0, 3600.0), 0.001)
        assertEquals(0.0, selectResumePoint(3550.0, 3600.0), 0.001)
        // Unknown runtime still offers resume when past 10s.
        assertEquals(120.0, selectResumePoint(120.0, 0.0), 0.001)
        assertEquals(0.0, selectResumePoint(Double.NaN, 3600.0), 0.001)
    }

    @Test
    fun findNextPlayableEpisodeSkipsMissingFilesAndCrossesSeasons() {
        val playable = listOf(MediaFile(path = "/tv/ep.mkv", missing = false))
        val missingOnly = listOf(MediaFile(path = "/tv/gone.mkv", missing = true))

        val series = Series(
            id = "series-1",
            episodes = listOf(
                Episode(id = "s0e1", seriesId = "series-1", season = 0, number = 1, title = "Special", files = playable),
                Episode(id = "s2e1", seriesId = "series-1", season = 2, number = 1, title = "Season Two", files = playable),
                Episode(id = "s1e1", seriesId = "series-1", season = 1, number = 1, title = "Pilot", files = playable),
                Episode(id = "s1e2", seriesId = "series-1", season = 1, number = 2, title = "Missing", files = missingOnly),
                Episode(id = "s1e3", seriesId = "series-1", season = 1, number = 3, title = "No File", files = emptyList()),
                Episode(id = "s1e4", seriesId = "series-1", season = 1, number = 4, title = "Fourth", files = playable),
            ),
        )

        val fromFirst = findNextPlayableEpisode(series, "s1e1")
        assertNotNull(fromFirst)
        assertEquals("s1e4", fromFirst!!.episodeId)
        assertEquals("Up next: S01E04 · Fourth", formatUpNextLabel(fromFirst))

        val acrossSeason = findNextPlayableEpisode(series, "s1e4")
        assertNotNull(acrossSeason)
        assertEquals("s2e1", acrossSeason!!.episodeId)
        assertEquals("Up next: S02E01 · Season Two", formatUpNextLabel(acrossSeason))

        assertNull(findNextPlayableEpisode(series, "s2e1"))
        assertNull(findNextPlayableEpisode(series, "unknown"))
    }

    @Test
    fun shouldShowUpNextTriggersWithinLast45Seconds() {
        assertFalse(shouldShowUpNext(0.0, 1200.0))
        assertFalse(shouldShowUpNext(1100.0, 1200.0))
        assertFalse(shouldShowUpNext(1154.9, 1200.0))
        assertTrue(shouldShowUpNext(1155.0, 1200.0))
        assertTrue(shouldShowUpNext(1195.0, 1200.0))
        assertFalse(shouldShowUpNext(10.0, 0.0))
        assertFalse(shouldShowUpNext(Double.NaN, 1200.0))
    }

    @Test
    fun clampSeekTargetAndQualityLabels() {
        assertEquals(0.0, clampSeekTarget(-5.0, 100.0), 0.001)
        assertEquals(50.0, clampSeekTarget(50.0, 100.0), 0.001)
        assertEquals(99.0, clampSeekTarget(120.0, 100.0), 0.001)
        assertEquals(42.0, clampSeekTarget(42.0, 0.0), 0.001)

        assertEquals("Original", qualityButtonLabel(null))
        assertEquals("Converted 20M", qualityButtonLabel(20_000_000L))
        assertEquals("Converted 8M", qualityButtonLabel(8_000_000L))
        assertEquals("Converted 3M", qualityButtonLabel(3_000_000L))
    }
}
