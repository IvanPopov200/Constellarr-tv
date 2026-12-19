package app.constellarr.tv.feature.common

import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.JellyfinEpisode
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.JellyfinWatch
import app.constellarr.tv.core.api.JellyfinWatchIndex
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TitleMetadata
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.heroBackdropSrc
import app.constellarr.tv.feature.explore.ExploreKindFilter
import app.constellarr.tv.feature.explore.discoverGenres
import app.constellarr.tv.feature.explore.filterDiscoverRows
import app.constellarr.tv.feature.explore.requestScopeLabel
import app.constellarr.tv.feature.home.jellyfinBackdropUrl
import app.constellarr.tv.feature.home.mergeContinueWatching
import app.constellarr.tv.feature.library.LibraryGridItem
import app.constellarr.tv.feature.library.LibrarySort
import app.constellarr.tv.feature.library.LibraryViewFilter
import app.constellarr.tv.feature.library.filterLibraryGrid
import app.constellarr.tv.feature.library.isViewerVisible
import app.constellarr.tv.feature.library.libraryGenres
import app.constellarr.tv.feature.library.matchesViewFilter
import app.constellarr.tv.feature.library.mergeEpisodes
import app.constellarr.tv.feature.library.pickNextEpisode
import app.constellarr.tv.feature.library.similarMovies
import app.constellarr.tv.feature.library.toLibraryCard
import app.constellarr.tv.feature.search.RecentSearches
import app.constellarr.tv.feature.search.outsideLibrary
import app.constellarr.tv.feature.search.rankLibrarySearch
import java.time.LocalTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarqueeModelTest {
    private val file4k = MediaFile(path = "/m/Dune.Part.Two.2024.2160p.UHD.BluRay.DV.HDR10.TrueHD.Atmos.7.1.x265.mkv", quality = "Bluray-2160p", size = 60_000_000_000)

    private fun movie(id: String, title: String, genres: List<String> = emptyList(), rating: Double? = null, files: List<MediaFile> = listOf(file4k), imdb: String = "tt$id") =
        Movie(id = id, metadata = TitleMetadata(imdbId = imdb, title = title, year = 2024, runtime = 166, genres = genres, rating = rating), status = "available", monitored = true, files = files)

    @Test
    fun specChipsReadResolutionRangeAndAudio() {
        assertEquals(listOf("4K", "Dolby Vision", "Dolby Atmos"), specChips(file4k.path, file4k.quality))
        assertEquals(listOf("HD", "Dolby Digital+"), specChips("Easy.A.2010.1080p.WEB-DL.DDP5.1.H.264.mkv"))
        assertEquals(listOf("HDR10+"), specChips("Show.S01E01.HDR10+.mkv"))
        assertTrue(specChips(null, null).isEmpty())
    }

    @Test
    fun videoAndAudioFactsDescribeTheFile() {
        assertEquals("3840 × 2160 · HEVC · Dolby Vision", videoFact(file4k.path))
        assertEquals("Dolby Atmos TrueHD 7.1", audioFact(file4k.path))
        assertEquals("1920 × 1080 · H.264", videoFact("Easy.A.2010.1080p.WEB-DL.DDP5.1.H.264.mkv"))
        assertEquals("Dolby Digital+ 5.1", audioFact("Easy.A.2010.1080p.WEB-DL.DDP5.1.H.264.mkv"))
        assertEquals("", videoFact("movie.mkv"))
    }

    @Test
    fun endsAtUsesTheTvClock() {
        assertEquals("ends 10:42 PM", endsAtText(42 * 60.0, now = LocalTime.of(22, 0), locale = Locale.US))
        assertEquals("ends 12:30 AM", endsAtText(90 * 60.0, now = LocalTime.of(23, 0), locale = Locale.US))
    }

    @Test
    fun watchContextOnlyForTitlesInProgress() {
        val ctx = watchContext(JellyfinWatch(positionSeconds = 1800.0, runtimeSeconds = 3600.0)) as HeroContext.Progress
        assertEquals(0.5f, ctx.fraction, 0.001f)
        assertTrue(ctx.label.startsWith("30m left · ends "))
        assertNull(watchContext(JellyfinWatch(played = true, positionSeconds = 0.0, runtimeSeconds = 3600.0)))
        assertNull(watchContext(null))
    }

    @Test
    fun movieSubjectCarriesMetaAndChips() {
        val subject = movieSubject(movie("1", "Dune: Part Two", genres = listOf("Science Fiction", "Adventure", "Drama"), rating = 8.2))
        assertEquals("movie", subject.mediaType)
        assertEquals("tt1", subject.imdbId)
        assertEquals(listOf("2024", "2h 46m", "Science Fiction, Adventure"), subject.meta)
        assertEquals(listOf("4K", "Dolby Vision", "Dolby Atmos"), subject.chips)
    }

    @Test
    fun jellyfinSubjectDescribesNextEpisodeAndProgress() {
        val next = JellyfinHomeItem(id = "e1", mediaType = "episode", title = "Andor", season = 2, episode = 3, episodeTitle = "Harvest", libraryId = "s1", episodeId = "ep3")
        val nextSubject = jellyfinSubject(next, null, null, nextUp = true)
        assertEquals("Next episode · S2 · E3 · Harvest", (nextSubject.context as HeroContext.Line).text)
        val resume = JellyfinHomeItem(id = "m1", mediaType = "movie", title = "La La Land", progress = 25.0, minutesLeft = 96, libraryId = "1")
        val progress = jellyfinSubject(resume, movie("1", "La La Land"), null, nextUp = false).context as HeroContext.Progress
        assertEquals(0.25f, progress.fraction, 0.001f)
        assertTrue(progress.label.startsWith("1h 36m left"))
    }

    @Test
    fun backdropSizesForHeroAndCards() {
        assertEquals("/api/v1/tmdb-image/w1280/a.jpg", heroBackdropSrc("/api/v1/tmdb-image/w780/a.jpg"))
        assertEquals("/api/v1/tmdb-image/w780/a.jpg", cardBackdropSrc("/api/v1/tmdb-image/original/a.jpg"))
        assertNull(heroBackdropSrc("  "))
    }

    @Test
    fun continueWatchingMergesNextUpWithoutDuplicatingShows() {
        val cw = listOf(
            JellyfinHomeItem(id = "a", mediaType = "movie", title = "A", libraryId = "m1"),
            JellyfinHomeItem(id = "b", mediaType = "episode", title = "Show", libraryId = "s1", episodeId = "e1"),
        )
        val nextUp = listOf(
            JellyfinHomeItem(id = "c", mediaType = "episode", title = "Show", libraryId = "s1", episodeId = "e2"),
            JellyfinHomeItem(id = "d", mediaType = "episode", title = "Other", libraryId = "s2", episodeId = "e9"),
            JellyfinHomeItem(id = "a", mediaType = "movie", title = "A", libraryId = "m1"),
        )
        val merged = mergeContinueWatching(cw, nextUp)
        assertEquals(listOf("a", "b", "d"), merged.map { it.item.id })
        assertEquals(listOf(false, false, true), merged.map { it.nextUp })
    }

    @Test
    fun jellyfinBackdropComesFromThePublicPosterAddress() {
        assertEquals(
            "https://jf.example/Items/abc/Images/Backdrop?fillWidth=640&quality=85",
            jellyfinBackdropUrl("https://jf.example/Items/abc/Images/Primary?fillWidth=384&quality=90&tag=x", 640),
        )
        assertNull(jellyfinBackdropUrl("/api/v1/tmdb-image/w300/a.jpg", 640))
        assertNull(jellyfinBackdropUrl("", 640))
    }

    @Test
    fun libraryHidesTitlesViewersCannotWatch() {
        val playable = movie("1", "Has file").toLibraryCard()
        val wanted = Movie(id = "2", metadata = TitleMetadata(title = "Wanted"), status = "wanted", monitored = true).toLibraryCard()
        val downloading = Movie(id = "3", metadata = TitleMetadata(title = "Coming"), status = "downloading", monitored = true, progress = 40.0).toLibraryCard()
        assertTrue(isViewerVisible(playable, playable = true))
        assertFalse(isViewerVisible(wanted, playable = false))
        assertTrue(isViewerVisible(downloading, playable = false))
    }

    @Test
    fun libraryFiltersUseJellyfinWatchState() {
        fun item(id: String, watch: JellyfinWatch?, genres: List<String> = listOf("Drama")) =
            LibraryGridItem(movie(id, "T$id").toLibraryCard(), "tt$id", genres, playable = true, watch = watch)
        val unwatched = item("1", null)
        val watched = item("2", JellyfinWatch(played = true))
        val inProgress = item("3", JellyfinWatch(positionSeconds = 10.0, runtimeSeconds = 100.0), genres = listOf("Comedy"))
        val all = listOf(unwatched, watched, inProgress)
        assertEquals(listOf(unwatched), all.filter { matchesViewFilter(it, LibraryViewFilter.Unwatched) })
        assertEquals(listOf(inProgress), all.filter { matchesViewFilter(it, LibraryViewFilter.InProgress) })
        assertEquals(listOf("Drama", "Comedy"), libraryGenres(all))
        assertEquals(listOf("T3"), filterLibraryGrid(all, LibraryViewFilter.All, "Comedy", LibrarySort.Title).map { it.card.title })
        assertEquals(listOf("T1", "T2", "T3"), filterLibraryGrid(all, LibraryViewFilter.All, null, LibrarySort.Title).map { it.card.title })
    }

    @Test
    fun seriesInProgressMeansSomeEpisodesWatched() {
        val series = Series(id = "s", metadata = TitleMetadata(title = "Show")).toLibraryCard()
        val partly = LibraryGridItem(series, "tt", emptyList(), true, JellyfinWatch(percent = 40.0, unplayedCount = 3))
        val untouched = LibraryGridItem(series, "tt", emptyList(), true, JellyfinWatch(unplayedCount = 8), episodeCount = 8)
        val someWatched = LibraryGridItem(series, "tt", emptyList(), true, JellyfinWatch(unplayedCount = 5), episodeCount = 8)
        assertTrue(partly.inProgress)
        assertFalse(untouched.inProgress)
        assertTrue(someWatched.inProgress)
        assertEquals(MediaKind.Tv, series.kind)
    }

    private fun episode(id: String, season: Int, number: Int, hasFile: Boolean = true) =
        Episode(id = id, season = season, number = number, title = "E$number", files = if (hasFile) listOf(MediaFile(path = "/e.mkv")) else emptyList())

    private fun jf(season: Int, number: Int, played: Boolean = false, position: Double = 0.0) =
        JellyfinEpisode("jf$season$number", season, number, "E$number", "Synopsis $number", 50, JellyfinWatch(played = played, positionSeconds = position, runtimeSeconds = 3000.0), null)

    @Test
    fun nextEpisodePrefersInProgressThenTheOneAfterTheLastWatched() {
        val episodes = listOf(episode("a", 1, 1), episode("b", 1, 2), episode("c", 1, 3), episode("s", 0, 1))
        val firstTime = pickNextEpisode(mergeEpisodes(episodes, null))
        assertEquals("a", firstTime?.episode?.id)

        val watchedTwo = pickNextEpisode(mergeEpisodes(episodes, listOf(jf(1, 1, played = true), jf(1, 2, played = true))))
        assertEquals("c", watchedTwo?.episode?.id)

        val midway = pickNextEpisode(mergeEpisodes(episodes, listOf(jf(1, 1, played = true), jf(1, 3, position = 600.0))))
        assertEquals("c", midway?.episode?.id)

        val allWatched = pickNextEpisode(mergeEpisodes(episodes.take(2), listOf(jf(1, 1, played = true), jf(1, 2, played = true))))
        assertEquals("a", allWatched?.episode?.id)

        assertNull(pickNextEpisode(mergeEpisodes(listOf(episode("x", 1, 1, hasFile = false)), null)))
    }

    @Test
    fun mergedEpisodesCarryJellyfinSynopsis() {
        val merged = mergeEpisodes(listOf(episode("a", 1, 1)), listOf(jf(1, 1)))
        assertEquals("Synopsis 1", merged.single().jellyfin?.overview)
        assertTrue(merged.single().playable)
    }

    @Test
    fun similarMoviesShareGenresAndArePlayable() {
        val dune = movie("1", "Dune", listOf("Science Fiction", "Adventure"))
        val library = listOf(
            dune,
            movie("2", "Arrival", listOf("Science Fiction", "Drama"), rating = 7.9),
            movie("3", "Interstellar", listOf("Science Fiction", "Adventure"), rating = 8.6),
            movie("4", "Notebook", listOf("Romance")),
            movie("5", "Missing file", listOf("Science Fiction"), files = emptyList()),
        )
        assertEquals(listOf("3", "2"), similarMovies(dune, library).map { it.id })
    }

    @Test
    fun discoverFiltersKeepRowsAndDropEmptyOnes() {
        val rows = listOf(
            ExploreRow("a", "Trending", listOf(ExploreCard(mediaType = "movie", tmdbId = 1, genres = listOf("Drama")), ExploreCard(mediaType = "tv", tmdbId = 2, genres = listOf("Comedy")))),
            ExploreRow("b", "Movies", listOf(ExploreCard(mediaType = "movie", tmdbId = 3, genres = listOf("Comedy")))),
        )
        val shows = filterDiscoverRows(rows, ExploreKindFilter.Tv, null)
        assertEquals(listOf("a"), shows.map { it.id })
        assertEquals(listOf(2), shows.single().cards.map { it.tmdbId })
        assertEquals(listOf("a", "b"), filterDiscoverRows(rows, ExploreKindFilter.All, "Comedy").map { it.id })
        assertEquals(listOf("Comedy", "Drama"), discoverGenres(rows))
    }

    @Test
    fun requestScopeNamesTheSeasons() {
        val show = ExploreCard(mediaType = "tv", tmdbId = 9, title = "The Bear")
        assertEquals("The Bear (all seasons, including future seasons)", requestScopeLabel(show, emptyList()))
        assertEquals("The Bear (season 2)", requestScopeLabel(show, listOf(2)))
        assertEquals("The Bear (seasons 1, 3)", requestScopeLabel(show, listOf(3, 1)))
        assertEquals("Heat", requestScopeLabel(ExploreCard(mediaType = "movie", title = "Heat"), listOf(1)))
    }

    @Test
    fun searchShowsEachTitleOnce() {
        val cards = listOf(
            ExploreCard(mediaType = "movie", tmdbId = 1, title = "In library", libraryId = "m1", libraryStatus = "available"),
            ExploreCard(mediaType = "movie", tmdbId = 2, title = "Not yet"),
            ExploreCard(mediaType = "movie", tmdbId = 2, title = "Not yet duplicate"),
            ExploreCard(mediaType = "tv", tmdbId = 3, title = "Requested", libraryId = "s9", libraryStatus = "wanted"),
        )
        assertEquals(listOf(2, 3), outsideLibrary(cards, setOf("m1")).map { it.tmdbId })
        assertEquals(listOf(2), outsideLibrary(cards, setOf("m1", "s9")).map { it.tmdbId })
    }

    @Test
    fun searchRanksWordStartsBeforeLooseMatches() {
        val movies = listOf(
            movie("1", "Grand Budapest Hotel"),
            movie("2", "The Dark Knight"),
            movie("3", "Darkman"),
        )
        assertEquals(listOf("3", "2"), rankLibrarySearch(movies, emptyList(), "dark").map { it.id })
        assertEquals(listOf("1"), rankLibrarySearch(movies, emptyList(), "budapest").map { it.id })
    }

    @Test
    fun recentSearchesKeepTheNewestFirstWithoutDuplicates() {
        RecentSearches.remember("dune")
        RecentSearches.remember("andor")
        RecentSearches.remember("Dune")
        RecentSearches.remember("x")
        assertEquals(listOf("Dune", "andor"), RecentSearches.all().take(2))
        assertFalse(RecentSearches.all().contains("x"))
    }

    @Test
    fun watchIndexLooksUpByImdbThenTmdb() {
        val watched = JellyfinWatch(played = true)
        val index = JellyfinWatchIndex(byImdb = mapOf("tt1" to watched), byTmdb = mapOf("42" to watched))
        assertEquals(watched, index.lookup("TT1"))
        assertEquals(watched, index.lookup(null, 42))
        assertNull(index.lookup("tt2", 7))
    }
}
