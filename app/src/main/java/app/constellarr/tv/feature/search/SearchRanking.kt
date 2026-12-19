package app.constellarr.tv.feature.search

import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusModel
import java.util.Locale

data class LibrarySearchHit(
    val id: String,
    val title: String,
    val year: Int,
    val poster: String,
    val rating: Double?,
    val kind: MediaKind,
    val status: StatusModel?,
    val progress: Float?,
)

private data class ScoredHit(
    val tier: Int,
    val hit: LibrarySearchHit,
)

fun rankLibrarySearch(
    movies: List<Movie>,
    series: List<Series>,
    query: String,
    limit: Int = 24,
): List<LibrarySearchHit> {
    val needle = query.trim().lowercase(Locale.US)
    if (needle.isEmpty() || limit <= 0) return emptyList()

    val scored = ArrayList<ScoredHit>()

    for (movie in movies) {
        val title = movie.metadata.title
        val year = movie.metadata.year
        val tier = matchTier(title = title, year = year, needle = needle) ?: continue
        val status = StatusModel.statusForLibraryWord(
            status = movie.status,
            progress = movie.progress,
            error = movie.error,
            releaseDate = movie.metadata.released,
        )
        scored.add(
            ScoredHit(
                tier = tier,
                hit = LibrarySearchHit(
                    id = movie.id,
                    title = title,
                    year = year,
                    poster = movie.metadata.poster,
                    rating = movie.metadata.rating,
                    kind = MediaKind.Movie,
                    status = status,
                    progress = if (movie.status == "downloading") movie.progress?.toFloat() else null,
                ),
            ),
        )
    }

    for (show in series) {
        val title = show.metadata.title
        val year = show.metadata.year
        val tier = matchTier(title = title, year = year, needle = needle) ?: continue
        val status = StatusModel.statusForLibraryWord(
            status = show.status,
            error = show.error,
            releaseDate = show.metadata.released,
        )
        scored.add(
            ScoredHit(
                tier = tier,
                hit = LibrarySearchHit(
                    id = show.id,
                    title = title,
                    year = year,
                    poster = show.metadata.poster,
                    rating = show.metadata.rating,
                    kind = MediaKind.Tv,
                    status = status,
                    progress = null,
                ),
            ),
        )
    }

    return scored
        .sortedWith(
            compareBy<ScoredHit>({ it.tier }, { it.hit.title.lowercase(Locale.US) }, { -it.hit.year }),
        )
        .take(limit)
        .map { it.hit }
}

private fun matchTier(title: String, year: Int, needle: String): Int? {
    val normalizedTitle = title.trim().lowercase(Locale.US)
    if (normalizedTitle.startsWith(needle)) return 0
    // "dark" finds "The Dark Knight" before titles that only contain the letters.
    if (normalizedTitle.split(WORD_BREAK).any { it.startsWith(needle) }) return 1
    if (normalizedTitle.contains(needle)) return 2
    if (year > 0 && year.toString().contains(needle)) return 3
    return null
}

private val WORD_BREAK = Regex("[^\\p{L}\\p{N}]+")

/** Searches typed this session, newest first, for the Search screen's shortcuts. */
object RecentSearches {
    private const val MAX = 8
    private val items = ArrayDeque<String>()

    @Synchronized
    fun all(): List<String> = items.toList()

    @Synchronized
    fun remember(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return
        items.removeAll { it.equals(trimmed, ignoreCase = true) }
        items.addFirst(trimmed)
        while (items.size > MAX) items.removeLast()
    }
}
