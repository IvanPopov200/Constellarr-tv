package app.constellarr.tv.core.api

import kotlinx.serialization.Serializable

@Serializable
data class JellyfinHomeItem(
    val id: String = "",
    val mediaType: String = "movie",
    val title: String = "",
    val episodeTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val year: Int? = null,
    val progress: Double? = null,
    val minutesLeft: Int? = null,
    val image: String = "",
    val url: String = "",
    val libraryId: String? = null,
    val episodeId: String? = null,
)

@Serializable
data class JellyfinRows(
    val continueWatching: List<JellyfinHomeItem> = emptyList(),
    val nextUp: List<JellyfinHomeItem> = emptyList(),
    val error: String? = null,
)

@Serializable
data class OperationalAlert(
    val name: String = "",
    val enabled: Boolean = false,
    val severity: String = "info",
    val firing: Boolean = false,
    val value: Long = 0,
    val message: String? = null,
    val since: String? = null,
)

@Serializable
private data class AlertsEnvelope(
    val alerts: List<OperationalAlert> = emptyList(),
)

object HomeApi {
    // Older servers without /home/jellyfin return 404; treat that the same as no linked Jellyfin rows.
    suspend fun getJellyfinRows(client: ApiClient): JellyfinRows = try {
        client.get<JellyfinRows?>("/home/jellyfin") ?: JellyfinRows()
    } catch (error: ApiError) {
        if (error.kind == ApiErrorKind.NotFound) JellyfinRows() else throw error
    }

    suspend fun getAlerts(client: ApiClient): List<OperationalAlert> =
        client.get<AlertsEnvelope>("/operations/alerts").alerts

    suspend fun getFiringAlerts(client: ApiClient): List<OperationalAlert> =
        getAlerts(client).filter { it.enabled && it.firing }
}
