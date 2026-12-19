package app.constellarr.tv.navigation

import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

/** [kind] is "movie" for the Movies tab and "tv" for the Shows tab. */
@Serializable
data class LibraryRoute(val kind: String = "movie")

@Serializable
data object SearchRoute

@Serializable
data object ExploreRoute

@Serializable
data object DownloadsRoute

@Serializable
data object AccountRoute

@Serializable
data class MovieDetailRoute(val movieId: String)

@Serializable
data class SeriesDetailRoute(val seriesId: String)

@Serializable
data class ExploreTitleRoute(val mediaType: String, val tmdbId: Int)

@Serializable
data object RequestsRoute

// Only Constellarr IDs travel through navigation routes; stream URLs and tokens never do.
// A negative start means "ask Jellyfin for the resume point"; zero or more starts there without asking.
@Serializable
data class PlayerMovieRoute(val movieId: String, val startSeconds: Double = -1.0)

@Serializable
data class PlayerEpisodeRoute(val seriesId: String, val episodeId: String, val startSeconds: Double = -1.0)
