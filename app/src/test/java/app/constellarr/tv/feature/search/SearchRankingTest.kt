package app.constellarr.tv.feature.search

import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TitleMetadata
import app.constellarr.tv.core.ui.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchRankingTest {
    private fun movie(
        id: String,
        title: String,
        year: Int = 2020,
        status: String = "available",
        progress: Double? = null,
    ) = Movie(
        id = id,
        metadata = TitleMetadata(title = title, year = year, rating = 8.1),
        status = status,
        progress = progress,
    )

    private fun series(
        id: String,
        title: String,
        year: Int = 2021,
        status: String = "available",
    ) = Series(
        id = id,
        metadata = TitleMetadata(title = title, year = year, rating = 8.5),
        status = status,
    )

    @Test
    fun blankQueryReturnsEmpty() {
        val hits = rankLibrarySearch(
            movies = listOf(movie("m1", "Dune", 2021)),
            series = listOf(series("s1", "Dune: Prophecy", 2024)),
            query = "   ",
        )
        assertTrue(hits.isEmpty())
    }

    @Test
    fun ranksStartsWithBeforeContainsBeforeYearMatch() {
        val hits = rankLibrarySearch(
            movies = listOf(
                movie("m-year", "Interstellar", year = 2014),
                movie("m-contains", "Beyond 2014", year = 2018),
                movie("m-starts", "2014 Odyssey", year = 2020),
            ),
            series = emptyList(),
            query = "2014",
        )
        assertEquals(listOf("m-starts", "m-contains", "m-year"), hits.map { it.id })
    }

    @Test
    fun ranksCombinedMoviesAndSeriesCaseInsensitively() {
        val hits = rankLibrarySearch(
            movies = listOf(
                movie("m-contains", "The Dune Chronicles", year = 2022),
                movie("m-starts", "Dune: Part Two", year = 2024, status = "downloading", progress = 42.0),
                movie("m-miss", "Arrival", year = 2016),
            ),
            series = listOf(
                series("s-starts", "Dune", year = 2000),
            ),
            query = "  dUnE ",
        )
        assertEquals(listOf("s-starts", "m-starts", "m-contains"), hits.map { it.id })
        assertEquals(MediaKind.Tv, hits[0].kind)
        assertEquals(MediaKind.Movie, hits[1].kind)
        assertEquals(42f, hits[1].progress)
        assertNull(hits[2].progress)
    }

    @Test
    fun enforcesLimitAndDeterministicTieBreaking() {
        val hits = rankLibrarySearch(
            movies = listOf(
                movie("m-old", "Star", year = 1999),
                movie("m-new", "Star", year = 2023),
                movie("m-alpha", "Starlight", year = 2020),
            ),
            series = listOf(
                series("s-mid", "Star", year = 2010),
            ),
            query = "star",
            limit = 3,
        )
        assertEquals(listOf("m-new", "s-mid", "m-old"), hits.map { it.id })
    }
}
