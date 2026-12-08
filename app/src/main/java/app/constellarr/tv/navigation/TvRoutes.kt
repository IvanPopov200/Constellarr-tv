package app.constellarr.tv.navigation

import kotlinx.serialization.Serializable

@Serializable
data object HomeRoute

@Serializable
data object LibraryRoute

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
@Serializable
data class PlayerMovieRoute(val movieId: String)

@Serializable
data class PlayerEpisodeRoute(val seriesId: String, val episodeId: String)
