package app.constellarr.tv.feature.library

import app.constellarr.tv.core.api.AutoSearchResult
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.IndexerFailure
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TitleMetadata
import app.constellarr.tv.core.api.TransferProgress
import app.constellarr.tv.core.ui.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFilterSortTest {

    @Test
    fun filtersAndSortsMoviesCorrectly() {
        val movies = listOf(
            Movie(
                id = "m-downloaded",
                metadata = TitleMetadata(title = "Dune", year = 2021, rating = 8.1),
                monitored = true,
                status = "available",
                addedAt = "2026-01-01T10:00:00Z",
            ),
            Movie(
                id = "m-missing",
                metadata = TitleMetadata(title = "Arrival", year = 2016, rating = 8.8),
                monitored = true,
                status = "wanted",
                addedAt = "2026-01-05T10:00:00Z",
            ),
            Movie(
                id = "m-downloading",
                metadata = TitleMetadata(title = "Blade Runner", year = 1982, rating = 8.5),
                monitored = true,
                status = "downloading",
                jobId = "job-1",
                progress = 55.0,
                addedAt = "2026-01-03T10:00:00Z",
            ),
            Movie(
                id = "m-unmonitored",
                metadata = TitleMetadata(title = "Zodiac", year = 2007, rating = null),
                monitored = false,
                status = "unmonitored",
                addedAt = "2026-01-02T10:00:00Z",
            ),
        )
        val cards = movies.map { it.toLibraryCard() }

        val counts = countByFilter(cards)
        assertEquals(4, counts[LibraryStatusFilter.All])
        assertEquals(1, counts[LibraryStatusFilter.Downloaded])
        assertEquals(1, counts[LibraryStatusFilter.Missing])
        assertEquals(1, counts[LibraryStatusFilter.Downloading])
        assertEquals(1, counts[LibraryStatusFilter.Unmonitored])

        assertEquals(
            listOf("m-missing", "m-downloading", "m-unmonitored", "m-downloaded"),
            filterAndSortLibrary(cards, LibraryStatusFilter.All, LibrarySort.RecentlyAdded).map { it.id },
        )
        assertEquals(
            listOf("m-missing", "m-downloading", "m-downloaded", "m-unmonitored"),
            filterAndSortLibrary(cards, LibraryStatusFilter.All, LibrarySort.Title).map { it.id },
        )
        assertEquals(
            listOf("m-downloaded", "m-missing", "m-unmonitored", "m-downloading"),
            filterAndSortLibrary(cards, LibraryStatusFilter.All, LibrarySort.Year).map { it.id },
        )
        assertEquals(
            listOf("m-missing", "m-downloading", "m-downloaded", "m-unmonitored"),
            filterAndSortLibrary(cards, LibraryStatusFilter.All, LibrarySort.Rating).map { it.id },
        )
        assertEquals(
            listOf("m-downloading"),
            filterAndSortLibrary(cards, LibraryStatusFilter.Downloading, LibrarySort.Title).map { it.id },
        )
    }

    @Test
    fun seriesStatesAndFiltersWorkCorrectly() {
        val series = listOf(
            Series(
                id = "s-done",
                metadata = TitleMetadata(title = "Chernobyl", year = 2019, rating = 9.3),
                monitored = true,
                downloaded = 5,
                total = 5,
                wanted = 0,
                addedAt = "2026-01-04T00:00:00Z",
            ),
            Series(
                id = "s-missing",
                metadata = TitleMetadata(title = "Andor", year = 2022, rating = 8.6),
                monitored = true,
                downloaded = 6,
                total = 12,
                wanted = 6,
                missing = 6,
                addedAt = "2026-01-06T00:00:00Z",
            ),
            Series(
                id = "s-unmon",
                metadata = TitleMetadata(title = "Lost", year = 2004, rating = 8.3),
                monitored = false,
                downloaded = 0,
                total = 121,
                addedAt = "2026-01-01T00:00:00Z",
            ),
        )
        val cards = series.map { it.toLibraryCard() }

        assertEquals(listOf("s-done"), filterAndSortLibrary(cards, LibraryStatusFilter.Downloaded, LibrarySort.Title).map { it.id })
        assertEquals(listOf("s-missing"), filterAndSortLibrary(cards, LibraryStatusFilter.Missing, LibrarySort.Title).map { it.id })
        assertEquals(listOf("s-unmon"), filterAndSortLibrary(cards, LibraryStatusFilter.Unmonitored, LibrarySort.Title).map { it.id })
    }

    @Test
    fun patchMovieProgressUpdatesOnlyActiveMatchingJob() {
        val movie = Movie(id = "m-1", status = "downloading", jobId = "j-1")
        val initial = emptyMap<String, Double>()

        val updated = patchMovieProgress(initial, listOf(movie), TransferProgress(id = "j-1", percent = 64.9))
        assertEquals(64.0, updated["j-1"])

        val unchangedSamePercent = patchMovieProgress(updated, listOf(movie), TransferProgress(id = "j-1", percent = 64.2))
        assertSame(updated, unchangedSamePercent)

        val unchangedOtherJob = patchMovieProgress(updated, listOf(movie), TransferProgress(id = "j-other", percent = 20.0))
        assertSame(updated, unchangedOtherJob)
    }

    @Test
    fun groupSeasonsAndPickNextPlayableEpisodeOrderProperly() {
        val usable = MediaFile(rootId = "r1", path = "/tv/s01e02.mkv", size = 1024L, quality = "1080p", score = 100)
        val missingFile = MediaFile(rootId = "r1", path = "/tv/s01e01.mkv", size = 1024L, missing = true)
        val specialFile = MediaFile(rootId = "r1", path = "/tv/s00e01.mkv", size = 512L)

        val episodes = listOf(
            Episode(id = "sp-1", season = 0, number = 1, title = "Special", files = listOf(specialFile)),
            Episode(id = "s2-1", season = 2, number = 1, title = "S2 Premiere", files = listOf(usable)),
            Episode(id = "s1-2", season = 1, number = 2, title = "Second", files = listOf(usable)),
            Episode(id = "s1-1", season = 1, number = 1, title = "Pilot", files = listOf(missingFile)),
        )

        val grouped = groupSeasons(episodes)
        assertEquals(listOf(1, 2, 0), grouped.map { it.season })
        assertEquals(listOf("s1-1", "s1-2"), grouped[0].episodes.map { it.id })

        val next = pickNextPlayableEpisode(episodes)
        assertEquals("s1-2", next?.id)

        val specialsOnly = listOf(
            Episode(id = "sp-1", season = 0, number = 1, files = listOf(specialFile)),
            Episode(id = "s1-1", season = 1, number = 1, files = emptyList()),
        )
        assertEquals("sp-1", pickNextPlayableEpisode(specialsOnly)?.id)
        assertNull(pickNextPlayableEpisode(listOf(Episode(id = "s1-1", season = 1, number = 1))))
    }

    @Test
    fun removalMessageAndAutoSearchSummaryIncludeDetailsAndIndexerWarnings() {
        val shared = MediaFile(rootId = "r1", path = "/tv/double.mkv", size = 2L * 1024 * 1024 * 1024)
        val keepMsg = removalMessage("Andor", listOf(shared, shared), deleteFiles = false)
        assertTrue(keepMsg.contains("stay on disk"))

        val deleteMsg = removalMessage("Andor", listOf(shared, shared), deleteFiles = true)
        assertTrue(deleteMsg.contains("Its file (2.0 GB)"))
        assertTrue(deleteMsg.contains(".recycle"))

        val summary = describeAutoSearchResult(
            AutoSearchResult(
                grabbed = 1,
                jobs = listOf(DownloadJob(id = "j1", title = "Dune.2021.2160p")),
                failures = listOf(IndexerFailure(indexer = "NZBGeek", error = "timeout")),
            ),
        )
        assertEquals(StatusTone.Success, summary.tone)
        assertEquals("Download started", summary.title)
        assertNotNull(summary.warning)
        assertTrue(summary.warning!!.contains("NZBGeek: timeout"))
    }
}
