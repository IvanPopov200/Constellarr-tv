package app.constellarr.tv.core.api

import kotlinx.serialization.Serializable

@Serializable
data class Series(
    val id: String = "",
    val metadata: TitleMetadata = TitleMetadata(),
    val monitored: Boolean = false,
    val monitorMode: String = "",
    val autoDownload: Boolean = true,
    val profileId: String = "",
    val rootId: String = "",
    val tags: List<String> = emptyList(),
    val addedAt: String = "",
    val updatedAt: String = "",
    val lastRefreshAt: String? = null,
    val error: String = "",
    val episodes: List<Episode> = emptyList(),
    val status: String = "",
    val downloaded: Int = 0,
    val total: Int = 0,
    val wanted: Int = 0,
    val missing: Int? = null,
)

@Serializable
data class Episode(
    val id: String = "",
    val seriesId: String = "",
    val imdbId: String = "",
    val title: String = "",
    val season: Int = 0,
    val number: Int = 0,
    val airDate: String = "",
    val rating: Double? = null,
    val manual: Boolean = false,
    val monitored: Boolean = false,
    val files: List<MediaFile> = emptyList(),
    val lastSearchAt: String? = null,
    val error: String = "",
    val status: String = "",
)

// season -1 is the whole series, 0 is specials; episode 0 is the whole season.
@Serializable
data class TvTarget(
    val season: Int,
    val episode: Int,
)

@Serializable
private data class GrabTvBody(
    val season: Int,
    val episode: Int,
    val releaseId: String,
    val override: Boolean,
)

object TvApi {
    private fun tvPath(id: String, suffix: String = ""): String =
        "/tv/${encodeUriComponent(id)}$suffix"

    suspend fun listSeries(client: ApiClient): List<Series> =
        client.get<List<Series>?>("/tv").orEmpty()

    suspend fun getSeries(client: ApiClient, id: String): Series =
        client.get(tvPath(id))

    suspend fun searchReleases(client: ApiClient, id: String, target: TvTarget): SearchResults<Release> {
        var failures: List<IndexerFailure> = emptyList()
        val releases = client.post<TvTarget, List<Release>?>(
            path = tvPath(id, "/search"),
            body = target,
            onHeaders = { headers -> failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures")) },
        ).orEmpty()
        return SearchResults(releases = releases, failures = failures)
    }

    suspend fun grabRelease(client: ApiClient, id: String, target: TvTarget, release: Release) {
        client.post<GrabTvBody, Unit>(
            path = tvPath(id, "/grab"),
            body = GrabTvBody(
                season = target.season,
                episode = target.episode,
                releaseId = release.id,
                override = !release.decision.allowed,
            ),
        )
    }

    suspend fun history(client: ApiClient, id: String): List<HistoryEntry> =
        client.get<List<HistoryEntry>?>(tvPath(id, "/history")).orEmpty()
}
