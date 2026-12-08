package app.constellarr.tv.feature.home

import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.EpisodeRef
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.JobLink
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.OperationalAlert
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TitleMetadata
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TransferProgress
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeModelTest {

    @Test
    fun jellyfinPlaybackTargetResolvesMatchedMovieAndEpisode() {
        val movie = JellyfinHomeItem(id = "jf-1", mediaType = "movie", title = "Heat", libraryId = "m-1")
        assertEquals(PlaybackTarget.Movie("m-1"), jellyfinPlaybackTarget(movie))

        val episode = JellyfinHomeItem(
            id = "jf-2",
            mediaType = "tv",
            title = "Andor",
            libraryId = "s-1",
            episodeId = "ep-2",
            season = 1,
            episode = 2,
            episodeTitle = "That Would Be Me",
        )
        assertEquals(PlaybackTarget.Episode("s-1", "ep-2"), jellyfinPlaybackTarget(episode))
        assertEquals("S01E02 · That Would Be Me", jellyfinCardDetail(episode))

        val unmatchedEpisode = episode.copy(episodeId = null)
        assertNull(jellyfinPlaybackTarget(unmatchedEpisode))
        assertEquals("s-1", jellyfinSeriesId(unmatchedEpisode))

        val unlinkedMovie = movie.copy(libraryId = null)
        assertNull(jellyfinPlaybackTarget(unlinkedMovie))
    }

    @Test
    fun applyPosterFallbacksFillsBlankImagesFromLibrary() {
        val movies = listOf(
            Movie(id = "m-1", metadata = TitleMetadata(title = "Heat", poster = "/api/v1/posters/heat.jpg")),
        )
        val series = listOf(
            Series(id = "s-1", metadata = TitleMetadata(title = "Andor", poster = "/api/v1/posters/andor.jpg")),
        )
        val items = listOf(
            JellyfinHomeItem(id = "1", mediaType = "movie", title = "Heat", libraryId = "m-1", image = ""),
            JellyfinHomeItem(id = "2", mediaType = "tv", title = "Andor", libraryId = "s-1", image = ""),
            JellyfinHomeItem(id = "3", mediaType = "movie", title = "Existing", libraryId = "m-1", image = "/api/v1/existing.jpg"),
        )

        val resolved = applyPosterFallbacks(items, movies, series)
        assertEquals("/api/v1/posters/heat.jpg", resolved[0].image)
        assertEquals("/api/v1/posters/andor.jpg", resolved[1].image)
        assertEquals("/api/v1/existing.jpg", resolved[2].image)
    }

    @Test
    fun buildRecentlyAddedMergesNewestFirstAndRespectsLimit() {
        val movies = (1..10).map { idx ->
            Movie(
                id = "m-$idx",
                metadata = TitleMetadata(title = "Movie $idx", year = 2020 + (idx % 5)),
                monitored = true,
                status = if (idx == 10) "downloading" else "available",
                progress = if (idx == 10) 42.0 else null,
                addedAt = "2026-01-${idx.toString().padStart(2, '0')}T12:00:00Z",
            )
        }
        val series = (1..10).map { idx ->
            Series(
                id = "s-$idx",
                metadata = TitleMetadata(title = "Series $idx", year = 2022),
                monitored = true,
                downloaded = 5,
                total = 5,
                status = "available",
                addedAt = "2026-01-${idx.toString().padStart(2, '0')}T18:00:00Z",
            )
        }

        val recent = buildRecentlyAdded(movies, series, limit = 16)
        assertEquals(16, recent.size)
        assertEquals("tv:s-10", recent[0].key)
        assertEquals(MediaKind.Tv, recent[0].kind)
        assertNull(recent[0].status)

        assertEquals("movie:m-10", recent[1].key)
        assertEquals(MediaKind.Movie, recent[1].kind)
        assertNotNull(recent[1].status)
        assertEquals("Downloading 42%", recent[1].status?.label)
        assertEquals(42f, recent[1].progress)
    }

    @Test
    fun pickHomeSpotlightPrioritizesContinueWatchingThenExploreBackdropThenRecent() {
        val cw = JellyfinHomeItem(id = "cw-1", mediaType = "movie", title = "Heat", libraryId = "m-1", progress = 35.0)
        val exploreNoBackdrop = ExploreCard(mediaType = "movie", tmdbId = 1, title = "No Backdrop", backdrop = "")
        val exploreWithBackdrop = ExploreCard(mediaType = "movie", tmdbId = 2, title = "With Backdrop", backdrop = "/api/v1/tmdb-image/b.jpg")
        val row = ExploreRow(id = "trending", title = "Trending", cards = listOf(exploreNoBackdrop, exploreWithBackdrop))
        val recent = RecentLibraryCard(
            key = "movie:m-2",
            id = "m-2",
            title = "Arrival",
            poster = "",
            kind = MediaKind.Movie,
            status = null,
            meta = "2016",
            rating = 8.0,
            progress = null,
            addedAt = "2026-01-05T00:00:00Z",
        )

        val first = pickHomeSpotlight(listOf(cw), row, listOf(recent))
        assertTrue(first is HomeSpotlight.Resume)
        assertEquals("cw-1", (first as HomeSpotlight.Resume).item.id)

        val second = pickHomeSpotlight(emptyList(), row, listOf(recent))
        assertTrue(second is HomeSpotlight.Explore)
        assertEquals(2, (second as HomeSpotlight.Explore).card.tmdbId)

        val third = pickHomeSpotlight(emptyList(), null, listOf(recent))
        assertTrue(third is HomeSpotlight.Recent)
        assertEquals("m-2", (third as HomeSpotlight.Recent).card.id)

        assertNull(pickHomeSpotlight(emptyList(), null, emptyList()))
    }

    @Test
    fun activeTransfersAndLiveProgressPatchingWorkCorrectly() {
        val usenetJob = DownloadJob(
            id = "u-1",
            title = "Heat.1995.2160p",
            status = "downloading",
            bytesDone = 200L,
            bytesTotal = 1000L,
            bytesPerSecond = 50L,
            createdAt = "2026-02-01T10:00:00Z",
            link = JobLink(mediaType = "movie", libraryId = "m-1", title = "Heat"),
        )
        val torrentJob = TorrentJob(
            id = "t-1",
            name = "Andor.S01E02",
            status = "downloading",
            bytesDone = 500L,
            bytesTotal = 1000L,
            downloadRate = 100L,
            etaSeconds = 5L,
            addedAt = "2026-02-01T09:00:00Z",
            link = JobLink(
                mediaType = "tv",
                libraryId = "s-1",
                title = "Andor",
                episodes = listOf(EpisodeRef(season = 1, episode = 2)),
            ),
        )
        val completedJob = DownloadJob(id = "u-done", title = "Done", status = "completed", link = JobLink(import = "done"))

        val transfers = buildActiveTransfers(listOf(usenetJob, completedJob), listOf(torrentJob), policyHeld = false)
        assertEquals(2, transfers.size)
        // Older addedAt comes first for stable ordering.
        assertEquals("torrent:t-1", transfers[0].key)
        assertEquals("Andor · S01E02", transfers[0].title)
        assertEquals("usenet:u-1", transfers[1].key)
        assertEquals("Heat", transfers[1].title)

        val state = HomeUiState(downloads = listOf(usenetJob), torrents = listOf(torrentJob))
        val patched = applyProgressToHomeState(
            state,
            TransferProgress(topic = "downloads", id = "u-1", state = "downloading", percent = 75.0, bytesPerSecond = 250L),
        )
        assertFalse(patched.needsDownloadsReload)
        assertEquals(750L, patched.state.downloads.first().bytesDone)
        assertEquals(250L, patched.state.downloads.first().bytesPerSecond)

        val unknownPatch = applyProgressToHomeState(
            state,
            TransferProgress(topic = "downloads", id = "unknown", state = "downloading", percent = 10.0),
        )
        assertTrue(unknownPatch.needsDownloadsReload)
    }

    @Test
    fun explore503AndAlertsAreClassifiedProperly() {
        assertTrue(isExploreUnavailableError(ApiError(ApiErrorKind.Server, "TMDB not configured", status = 503)))
        assertFalse(isExploreUnavailableError(ApiError(ApiErrorKind.Server, "Internal error", status = 500)))

        val alerts = listOf(
            OperationalAlert(name = "provider_failures", enabled = true, severity = "warning", firing = true, message = "Indexer down"),
            OperationalAlert(name = "filesystem_low_space", enabled = true, severity = "critical", firing = true, message = "Disk full"),
        )
        val banner = buildAlertBanner(alerts, canReadDownloads = true)
        assertNotNull(banner)
        assertEquals("Low disk space (+1 more)", banner!!.title)
        assertEquals(StatusTone.Destructive, banner.tone)
        assertTrue(banner.openDownloads)
    }
}
