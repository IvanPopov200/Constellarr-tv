package app.constellarr.tv.core.api

import kotlinx.serialization.Serializable

@Serializable
data class ExternalRating(
    val source: String = "",
    val value: String = "",
)

@Serializable
data class TitleMetadata(
    val imdbId: String = "",
    val title: String = "",
    val year: Int = 0,
    val type: String = "",
    val released: String = "",
    val rating: Double? = null,
    val votes: Int = 0,
    val runtime: Int = 0,
    val directors: List<String> = emptyList(),
    val cast: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val languages: List<String> = emptyList(),
    val countries: List<String> = emptyList(),
    val certification: String = "",
    val poster: String = "",
    val plot: String = "",
    val totalSeasons: Int? = null,
    val ratings: List<ExternalRating> = emptyList(),
)

@Serializable
data class MediaFile(
    val rootId: String = "",
    val path: String = "",
    val size: Long = 0,
    val quality: String = "",
    val score: Int = 0,
    val importedAt: String = "",
    val missing: Boolean = false,
)

@Serializable
data class Movie(
    val id: String = "",
    val metadata: TitleMetadata = TitleMetadata(),
    val monitored: Boolean = false,
    val autoDownload: Boolean = false,
    val profileId: String = "",
    val rootId: String = "",
    val tags: List<String> = emptyList(),
    val collection: String = "",
    val files: List<MediaFile> = emptyList(),
    val status: String = "",
    val addedAt: String = "",
    val updatedAt: String = "",
    val lastSearchAt: String? = null,
    val error: String = "",
    val jobId: String? = null,
    val jobProtocol: String? = null,
    val progress: Double? = null,
)

@Serializable
data class HistoryEntry(
    val id: Long = 0,
    val type: String = "",
    val message: String = "",
    val createdAt: String = "",
    val episodeId: String? = null,
)

@Serializable
data class ReleaseDetails(
    val quality: String = "",
    val resolution: Int = 0,
    val source: String = "",
    val codec: String = "",
    val audio: String = "",
    val hdr: String = "",
    val language: String = "",
    val group: String = "",
    val edition: String = "",
    val proper: Boolean = false,
)

@Serializable
data class ReleaseDecision(
    val details: ReleaseDetails = ReleaseDetails(),
    val score: Int = 0,
    val rank: Int = 0,
    val allowed: Boolean = false,
    val upgrade: Boolean = false,
    val reasons: List<String> = emptyList(),
)

@Serializable
data class Release(
    val id: String = "",
    val title: String = "",
    val size: Long = 0,
    val published: String = "",
    val protocol: String? = null,
    val source: String? = null,
    val seeders: Int? = null,
    val decision: ReleaseDecision = ReleaseDecision(),
    val overridable: Boolean? = null,
    val pack: Boolean? = null,
)

data class SearchResults<T>(
    val releases: List<T>,
    val failures: List<IndexerFailure>,
)

@Serializable
data class AutoSearchResult(
    val grabbed: Int = 0,
    val jobs: List<DownloadJob> = emptyList(),
    val considered: Int = 0,
    val reason: String? = null,
    val failures: List<IndexerFailure> = emptyList(),
)

@Serializable
data class DeleteResult(
    val ok: Boolean = false,
)

@Serializable
private data class BulkMonitorBody(
    val ids: List<String>,
    val monitored: Boolean,
)

@Serializable
private data class GrabMovieBody(
    val releaseId: String,
    val override: Boolean,
)

internal fun headerValue(headers: Map<String, String>, name: String): String? =
    headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

object MoviesApi {
    private fun moviePath(id: String, suffix: String = ""): String =
        "/movies/${encodeUriComponent(id)}$suffix"

    suspend fun listMovies(client: ApiClient): List<Movie> =
        client.get<List<Movie>?>("/movies").orEmpty()

    suspend fun getMovie(client: ApiClient, id: String): Movie =
        client.get(moviePath(id))

    suspend fun setMonitored(client: ApiClient, id: String, monitored: Boolean): Movie {
        val updated = client.post<BulkMonitorBody, List<Movie>>(
            path = "/movies/bulk",
            body = BulkMonitorBody(ids = listOf(id), monitored = monitored),
        )
        return updated.first()
    }

    suspend fun refreshMovie(client: ApiClient, id: String): Movie =
        client.post(moviePath(id, "/refresh"))

    suspend fun deleteMovie(client: ApiClient, id: String, deleteFiles: Boolean): DeleteResult =
        client.delete(moviePath(id), query = mapOf("deleteFiles" to deleteFiles))

    suspend fun searchReleases(client: ApiClient, id: String): SearchResults<Release> {
        var failures: List<IndexerFailure> = emptyList()
        val releases = client.post<List<Release>?>(
            path = moviePath(id, "/search"),
            onHeaders = { headers -> failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures")) },
        ).orEmpty()
        return SearchResults(releases = releases, failures = failures)
    }

    suspend fun autoSearch(client: ApiClient, id: String): AutoSearchResult {
        var failures: List<IndexerFailure> = emptyList()
        val result = client.post<AutoSearchResult>(
            path = moviePath(id, "/search/auto"),
            onHeaders = { headers -> failures = parseIndexerFailures(headerValue(headers, "X-Indexer-Failures")) },
        )
        return result.copy(failures = failures)
    }

    suspend fun grabRelease(client: ApiClient, id: String, release: Release) {
        client.post<GrabMovieBody, Unit>(
            path = moviePath(id, "/grab"),
            body = GrabMovieBody(releaseId = release.id, override = !release.decision.allowed),
        )
    }

    suspend fun history(client: ApiClient, id: String): List<HistoryEntry> =
        client.get<List<HistoryEntry>?>(moviePath(id, "/history")).orEmpty()
}
