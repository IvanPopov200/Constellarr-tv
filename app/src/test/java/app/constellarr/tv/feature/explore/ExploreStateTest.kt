package app.constellarr.tv.feature.explore

import app.constellarr.tv.core.api.AddChoice
import app.constellarr.tv.core.api.AddOptions
import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.ApiErrorKind
import app.constellarr.tv.core.api.DeliveryState
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.MediaRequest
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.QualityProfile
import app.constellarr.tv.core.api.RootFolder
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreStateTest {
    @Test
    fun exploreCardStatusMapsLibraryAndRequestStates() {
        assertEquals(StatusModel.downloaded, exploreCardStatus(ExploreCard(libraryStatus = "available")))
        assertEquals(StatusModel.upgradeWanted, exploreCardStatus(ExploreCard(libraryStatus = "cutoff-unmet")))
        assertEquals(
            StatusModel.downloading(64.0),
            exploreCardStatus(ExploreCard(libraryStatus = "downloading", progress = 64.0)),
        )
        assertEquals(StatusModel.importing, exploreCardStatus(ExploreCard(libraryStatus = "importing")))
        assertEquals(StatusModel.paused, exploreCardStatus(ExploreCard(libraryStatus = "paused")))
        assertEquals(StatusModel.failed(), exploreCardStatus(ExploreCard(libraryStatus = "import-failed")))
        assertEquals(StatusModel.unmonitored, exploreCardStatus(ExploreCard(libraryStatus = "unmonitored")))
        assertEquals(StatusModel.missing, exploreCardStatus(ExploreCard(libraryStatus = "wanted")))

        assertEquals(
            StatusModel("Approved", StatusTone.Info),
            exploreCardStatus(ExploreCard(requestStatus = "approved")),
        )
        assertEquals(
            StatusModel("Requested", StatusTone.Neutral),
            exploreCardStatus(ExploreCard(requestStatus = "pending")),
        )
        assertNull(exploreCardStatus(ExploreCard()))
    }

    @Test
    fun resolveTitleActionFollowsPermissionPrecedence() {
        val inLibrary = ExploreCard(libraryId = "mov-1", requestId = "req-1")
        assertEquals(TitleAction.Library, resolveTitleAction(inLibrary) { false })

        val notInLibrary = ExploreCard(requestId = "req-1")
        assertEquals(
            TitleAction.Add,
            resolveTitleAction(notInLibrary) { it == Permissions.LIBRARY_WRITE },
        )
        assertEquals(
            TitleAction.Requested,
            resolveTitleAction(notInLibrary) { it == Permissions.REQUESTS_WRITE },
        )

        val unrequested = ExploreCard()
        assertEquals(
            TitleAction.Request,
            resolveTitleAction(unrequested) { it == Permissions.REQUESTS_WRITE },
        )
        assertEquals(TitleAction.None, resolveTitleAction(unrequested) { it == Permissions.LIBRARY_READ })
    }

    @Test
    fun canAccessExploreChecksAnyAllowedPermission() {
        assertTrue(canAccessExplore { it == Permissions.LIBRARY_READ })
        assertTrue(canAccessExplore { it == Permissions.REQUESTS_READ })
        assertTrue(canAccessExplore { it == Permissions.REQUESTS_WRITE })
        assertFalse(canAccessExplore { it == Permissions.DOWNLOADS_READ })
    }

    @Test
    fun pickFeaturedCardsPrefersBackdropsAndDeduplicates() {
        val rows = listOf(
            ExploreRow(
                id = "r1",
                cards = listOf(
                    ExploreCard(mediaType = "movie", tmdbId = 1, title = "No Backdrop"),
                    ExploreCard(mediaType = "movie", tmdbId = 2, title = "Backdrop 1", backdrop = "/b1.jpg"),
                    ExploreCard(mediaType = "movie", tmdbId = 2, title = "Duplicate", backdrop = "/b1.jpg"),
                ),
            ),
            ExploreRow(
                id = "r2",
                cards = listOf(
                    ExploreCard(mediaType = "tv", tmdbId = 3, title = "Backdrop 2", backdrop = "/b2.jpg"),
                    ExploreCard(mediaType = "movie", tmdbId = 4, title = "No Backdrop 2"),
                ),
            ),
        )
        val picked = pickFeaturedCards(rows, maxCount = 3)
        assertEquals(listOf(2, 3, 1), picked.map { it.tmdbId })
    }

    @Test
    fun filterExploreRowsFiltersByKindAndDropsEmptyRows() {
        val rows = listOf(
            ExploreRow(
                id = "mixed",
                cards = listOf(
                    ExploreCard(mediaType = "movie", tmdbId = 1),
                    ExploreCard(mediaType = "tv", tmdbId = 2),
                ),
            ),
            ExploreRow(
                id = "movies-only",
                cards = listOf(ExploreCard(mediaType = "movie", tmdbId = 3)),
            ),
        )
        val tvRows = filterExploreRows(rows, ExploreKindFilter.Tv)
        assertEquals(1, tvRows.size)
        assertEquals(listOf(2), tvRows.first().cards.map { it.tmdbId })
    }

    @Test
    fun describeAddExplainsProfileFolderAndSearchBehavior() {
        val options = AddOptions(
            profiles = listOf(QualityProfile(id = "p1", name = "4K HDR")),
            roots = listOf(RootFolder(id = "r1", path = "/media/movies")),
        )
        val movieSearch = describeAdd(
            title = "Dune",
            choice = AddChoice.Movie(profileId = "p1", rootId = "r1", monitored = true, search = true),
            options = options,
        )
        assertTrue(movieSearch.contains("4K HDR quality"))
        assertTrue(movieSearch.contains("in /media/movies"))
        assertTrue(movieSearch.contains("download the best release"))

        val tvUnmonitored = describeAdd(
            title = "Severance",
            choice = AddChoice.Tv(monitor = "none", search = false),
        )
        assertTrue(tvUnmonitored.contains("Nothing is downloaded"))
    }

    @Test
    fun requestStateAndFilteringWorkForReviewersAndRequesters() {
        val pending = MediaRequest(id = "1", status = "pending")
        val declined = MediaRequest(id = "2", status = "rejected", decisionNote = "already on Plex")
        val downloading = MediaRequest(
            id = "3",
            status = "approved",
            libraryId = "mov-3",
            mediaType = "movie",
            delivery = DeliveryState(phase = "downloading", progress = 0.52),
        )
        val removed = MediaRequest(
            id = "4",
            status = "available",
            libraryId = "mov-4",
            mediaType = "movie",
            delivery = DeliveryState(phase = "removed"),
        )

        assertEquals("Needs review", resolveRequestState(pending, canApprove = true).status.label)
        assertEquals("Waiting for review", resolveRequestState(pending, canApprove = false).status.label)
        assertEquals("Already on Plex", resolveRequestState(declined, canApprove = false).detail)
        assertEquals("Downloading 52%", resolveRequestState(downloading, canApprove = false).status.label)
        assertTrue(canOpenRequestInLibrary(downloading))
        assertFalse(canOpenRequestInLibrary(removed))

        val all = listOf(pending, declined, downloading, removed)
        assertEquals(listOf("1"), filterRequests(all, RequestFilterTab.Pending).map { it.id })
        assertEquals(listOf("3"), filterRequests(all, RequestFilterTab.Approved).map { it.id })
        assertEquals(listOf("4"), filterRequests(all, RequestFilterTab.Available).map { it.id })
        assertEquals(listOf("2"), filterRequests(all, RequestFilterTab.Declined).map { it.id })
    }

    @Test
    fun notSetUpAndSseRefreshBehaveAsExpected() {
        val err503 = ApiError(ApiErrorKind.Server, "Add a TMDB key first.", status = 503)
        val err500 = ApiError(ApiErrorKind.Server, "Internal error", status = 500)
        assertEquals("Add a TMDB key first.", notSetUpReason(err503))
        assertNull(notSetUpReason(err500))

        assertTrue(shouldRefreshExplore(ServerEvent.Resync))
        assertTrue(shouldRefreshExplore(ServerEvent.TopicChanged("requests")))
        assertTrue(shouldRefreshExplore(ServerEvent.TopicChanged("movies")))
        assertTrue(shouldRefreshExplore(ServerEvent.TopicChanged("tv")))
        assertFalse(shouldRefreshExplore(ServerEvent.TopicChanged("downloads")))
    }
}
