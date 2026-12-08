package app.constellarr.tv.core.api

import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.Serializable

@Serializable
data class DiscoveryPermissions(
    val approve: Boolean = false,
    val requestsWrite: Boolean = false,
    val libraryWrite: Boolean = false,
)

@Serializable
data class ExploreCard(
    val mediaType: String = "movie",
    val tmdbId: Int = 0,
    val imdbId: String? = null,
    val title: String = "",
    val year: Int? = null,
    val overview: String = "",
    val poster: String = "",
    val backdrop: String = "",
    val rating: Double = 0.0,
    val libraryId: String? = null,
    val libraryStatus: String? = null,
    val progress: Double? = null,
    val requestId: String? = null,
    val requestStatus: String? = null,
)

@Serializable
data class ExploreRow(
    val id: String = "",
    val title: String = "",
    val cards: List<ExploreCard> = emptyList(),
)

@Serializable
data class ExploreResponse(
    val rows: List<ExploreRow> = emptyList(),
    val region: String = "",
    val permissions: DiscoveryPermissions = DiscoveryPermissions(),
)

@Serializable
data class TitlePerson(
    val id: Int = 0,
    val name: String = "",
    val role: String = "",
    val photo: String = "",
)

@Serializable
data class TitleTrailer(
    val key: String = "",
    val name: String = "",
    val type: String = "",
)

@Serializable
data class TitleView(
    val tmdbId: Int = 0,
    val card: ExploreCard = ExploreCard(),
    val tagline: String = "",
    val logo: String = "",
    val backdrop: String = "",
    val studio: String = "",
    val keywords: List<String> = emptyList(),
    val trailers: List<TitleTrailer> = emptyList(),
    val people: List<TitlePerson> = emptyList(),
    val permissions: DiscoveryPermissions = DiscoveryPermissions(),
)

@Serializable
data class SearchTitle(
    val imdbId: String = "",
    val title: String = "",
    val year: Int = 0,
    val type: String = "",
    val totalSeasons: Int? = null,
    val runtime: Int = 0,
    val rating: Double? = null,
    val poster: String = "",
    val plot: String = "",
)

@Serializable
data class QualityProfile(
    val id: String = "",
    val name: String = "",
)

@Serializable
data class RootFolder(
    val id: String = "",
    val path: String = "",
)

data class AddOptions(
    val profiles: List<QualityProfile>,
    val roots: List<RootFolder>,
)

sealed interface AddChoice {
    val profileId: String
    val rootId: String
    val search: Boolean

    data class Movie(
        override val profileId: String = "",
        override val rootId: String = "",
        val monitored: Boolean = true,
        override val search: Boolean = true,
    ) : AddChoice

    data class Tv(
        override val profileId: String = "",
        override val rootId: String = "",
        val monitor: String = "all",
        override val search: Boolean = true,
    ) : AddChoice
}

@Serializable
private data class ExploreRequestBody(
    val mediaType: String,
    val tmdbId: Int,
    val action: String = "request",
)

@Serializable
private data class MediaConfigResponse(
    val rootFolders: List<RootFolder> = emptyList(),
)

@Serializable
private data class AddTitleMetadata(
    val imdbId: String,
    val title: String,
    val year: Int,
    val type: String,
    val poster: String,
)

@Serializable
private data class AddMovieBody(
    val imdbId: String,
    val metadata: AddTitleMetadata,
    val profileId: String,
    val rootId: String,
    val monitored: Boolean,
    val autoDownload: Boolean,
)

@Serializable
private data class AddSeriesBody(
    val imdbId: String,
    val metadata: AddTitleMetadata,
    val profileId: String,
    val rootId: String,
    val monitored: Boolean,
    val monitorMode: String,
)

@Serializable
private data class AddedIdResponse(
    val id: String,
)

object DiscoveryApi {
    private val REGION_REGEX = Regex("^[A-Za-z]{2}$")

    fun deviceRegion(locale: Locale = Locale.getDefault()): String? {
        val country = locale.country
        return if (REGION_REGEX.matches(country)) country.uppercase(Locale.ROOT) else null
    }

    suspend fun getExplore(client: ApiClient, region: String? = null): ExploreResponse =
        client.get("/explore", query = mapOf("region" to region))

    suspend fun getTitleByTmdb(client: ApiClient, mediaType: String, tmdbId: Int): TitleView =
        client.get("/explore/title", query = mapOf("type" to mediaType, "tmdb" to tmdbId))

    suspend fun getTitleByImdb(client: ApiClient, mediaType: String, imdbId: String): TitleView =
        client.get("/explore/title", query = mapOf("type" to mediaType, "imdb" to imdbId))

    suspend fun getTitleRows(client: ApiClient, mediaType: String, tmdbId: Int): List<ExploreRow> =
        client.get<List<ExploreRow>?>("/explore/title/rows", query = mapOf("type" to mediaType, "tmdb" to tmdbId))
            .orEmpty()

    suspend fun searchTitles(client: ApiClient, mediaType: String, query: String): List<SearchTitle> {
        val path = if (mediaType == "movie") "/movies/discover" else "/tv/discover"
        return client.get<List<SearchTitle>?>(path, query = mapOf("q" to query.trim())).orEmpty()
    }

    suspend fun requestTitle(client: ApiClient, mediaType: String, tmdbId: Int): ExploreCard =
        client.post(
            path = "/explore",
            body = ExploreRequestBody(mediaType = mediaType, tmdbId = tmdbId),
        )

    // Profiles and roots require settings.read; fall back to empty lists so server defaults apply.
    suspend fun getAddOptions(client: ApiClient, mediaType: String): AddOptions = coroutineScope {
        val profilesDeferred = async {
            runCatching { client.get<List<QualityProfile>?>("/movie-profiles").orEmpty() }.getOrDefault(emptyList())
        }
        val configPath = if (mediaType == "movie") "/movie-config" else "/tv-config"
        val rootsDeferred = async {
            runCatching { client.get<MediaConfigResponse>(configPath).rootFolders }.getOrDefault(emptyList())
        }
        AddOptions(profiles = profilesDeferred.await(), roots = rootsDeferred.await())
    }

    suspend fun addTitle(
        client: ApiClient,
        card: ExploreCard,
        imdbId: String,
        choice: AddChoice,
    ): String {
        val metadata = AddTitleMetadata(
            imdbId = imdbId,
            title = card.title,
            year = card.year ?: 0,
            type = if (card.mediaType == "movie") "movie" else "series",
            poster = card.poster,
        )
        return when (choice) {
            is AddChoice.Movie -> {
                val monitored = choice.monitored || choice.search
                client.post<AddMovieBody, AddedIdResponse>(
                    path = "/movies",
                    body = AddMovieBody(
                        imdbId = imdbId,
                        metadata = metadata,
                        profileId = choice.profileId,
                        rootId = choice.rootId,
                        monitored = monitored,
                        autoDownload = monitored && choice.search,
                    ),
                ).id
            }

            is AddChoice.Tv -> {
                client.post<AddSeriesBody, AddedIdResponse>(
                    path = "/tv",
                    body = AddSeriesBody(
                        imdbId = imdbId,
                        metadata = metadata,
                        profileId = choice.profileId,
                        rootId = choice.rootId,
                        monitored = choice.monitor != "none",
                        monitorMode = choice.monitor,
                    ),
                ).id
            }
        }
    }
}
