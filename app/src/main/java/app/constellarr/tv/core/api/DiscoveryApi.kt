package app.constellarr.tv.core.api

import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add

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
    val genres: List<String> = emptyList(),
    val requestSeasons: List<Int> = emptyList(),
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
    val seasons: List<TitleSeason> = emptyList(),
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
data class TitleSeason(val number: Int, val name: String = "")

@Serializable
data class Pick(
    val title: String,
    val mediaType: String,
    val libraryId: String = "",
    val tmdbId: Int? = null,
    val poster: String = "",
    val backdrop: String = "",
    val rating: Double = 0.0,
    val genres: List<String> = emptyList(),
    val year: Int? = null,
    val reason: String = "",
    val verified: Boolean = false,
    val accepted: Boolean = false,
    val dismissed: Boolean = false,
)

@Serializable
data class Recommendation(val id: String, val candidates: List<Pick> = emptyList())

@Serializable
data class Tailored(val aiConfigured: Boolean, val refreshing: Boolean = false, val recommendation: Recommendation? = null)

@Serializable
private data class ExploreSearch(val cards: List<ExploreCard> = emptyList())

@Serializable
private data class AIStatus(val configured: Boolean)

@Serializable
private data class WatchResult(val picks: List<Pick> = emptyList())

@Serializable
private data class WatchInput(val mood: String, val maxMins: Int = 0)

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

    suspend fun acquire(client: ApiClient, card: ExploreCard, manual: Boolean, seasons: List<Int>): ExploreCard =
        client.post("/explore", body = buildJsonObject {
            put("mediaType", card.mediaType)
            put("tmdbId", card.tmdbId)
            put("action", if (manual) "add" else "request")
            if (manual) put("search", "manual")
            else if (card.mediaType == "tv" && seasons.isNotEmpty()) putJsonArray("seasons") {
                seasons.sorted().forEach { add(it) }
            }
        })

    suspend fun search(client: ApiClient, term: String): List<ExploreCard> =
        client.get<ExploreSearch>("/explore/search", query = mapOf("q" to term)).cards

    suspend fun tailored(client: ApiClient): Tailored = client.get("/explore/tailored")

    suspend fun watchAvailable(client: ApiClient): Boolean = client.get<AIStatus>("/ai/status").configured

    suspend fun watchTonight(client: ApiClient, mood: String, maxMins: Int): List<Pick> =
        client.post<WatchInput, WatchResult>("/home/watch-tonight", WatchInput(mood, maxMins)).picks
}
