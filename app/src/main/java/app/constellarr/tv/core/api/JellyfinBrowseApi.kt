package app.constellarr.tv.core.api

import androidx.compose.runtime.Immutable
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient

/** What Jellyfin knows about one title for the signed-in viewer. */
@Immutable
data class JellyfinWatch(
    val played: Boolean = false,
    val percent: Double? = null,
    val positionSeconds: Double = 0.0,
    val runtimeSeconds: Double = 0.0,
    val unplayedCount: Int? = null,
) {
    val inProgress: Boolean get() = !played && positionSeconds > 0.0
}

@Immutable
data class JellyfinWatchIndex(
    val byImdb: Map<String, JellyfinWatch> = emptyMap(),
    val byTmdb: Map<String, JellyfinWatch> = emptyMap(),
) {
    fun lookup(imdbId: String?, tmdbId: Int? = null): JellyfinWatch? {
        imdbId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let { id -> byImdb[id]?.let { return it } }
        return tmdbId?.takeIf { it > 0 }?.let { byTmdb[it.toString()] }
    }
}

@Immutable
data class JellyfinEpisode(
    val id: String,
    val season: Int,
    val number: Int,
    val title: String,
    val overview: String,
    val runtimeMinutes: Int?,
    val watch: JellyfinWatch,
    /** Public Jellyfin image URL. Jellyfin serves item images without a token. */
    val still: String?,
)

@Serializable
private data class JfUserData(
    @SerialName("Played") val played: Boolean = false,
    @SerialName("PlayedPercentage") val playedPercentage: Double? = null,
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
    @SerialName("UnplayedItemCount") val unplayedItemCount: Int? = null,
)

@Serializable
private data class JfItem(
    @SerialName("Id") val id: String = "",
    @SerialName("Name") val name: String? = null,
    @SerialName("Type") val type: String? = null,
    @SerialName("SeriesId") val seriesId: String? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("Overview") val overview: String? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("ProviderIds") val providerIds: Map<String, String?>? = null,
    @SerialName("ImageTags") val imageTags: Map<String, String>? = null,
    @SerialName("UserData") val userData: JfUserData? = null,
)

@Serializable
private data class JfItems(
    @SerialName("Items") val items: List<JfItem> = emptyList(),
)

private const val TICKS_PER_SECOND_D = 10_000_000.0

private fun JfItem.toWatch(): JellyfinWatch {
    val data = userData
    val runtime = (runTimeTicks ?: 0L) / TICKS_PER_SECOND_D
    return JellyfinWatch(
        played = data?.played == true,
        percent = data?.playedPercentage?.takeIf { it.isFinite() && it > 0.0 },
        positionSeconds = (data?.playbackPositionTicks ?: 0L) / TICKS_PER_SECOND_D,
        runtimeSeconds = runtime,
        unplayedCount = data?.unplayedItemCount,
    )
}

/**
 * Read-only Jellyfin lookups for browsing screens. Every call is optional: screens fall back to
 * Constellarr data when Jellyfin is unreachable, needs a password, or would receive the token in the clear.
 */
object JellyfinBrowseApi {
    private suspend fun session(client: ApiClient): JellyfinSession? {
        val session = client.get<JellyfinSession>("/playback/session")
        // Browsing never prompts; an unencrypted public Jellyfin address simply skips these extras.
        return if (sendsInTheClear(session.serverURL)) null else session
    }

    private fun decodeItems(raw: String): List<JfItem> = try {
        ApiJson.decodeFromString(JfItems.serializer(), raw).items
    } catch (_: Exception) {
        throw ApiError(ApiErrorKind.Server, "Jellyfin sent an answer the app could not read.")
    }

    private fun decodeItem(raw: String): JfItem = try {
        ApiJson.decodeFromString(JfItem.serializer(), raw)
    } catch (_: Exception) {
        throw ApiError(ApiErrorKind.Server, "Jellyfin sent an answer the app could not read.")
    }

    /** Watched state for every movie and series, keyed by IMDb and TMDB ids. */
    suspend fun watchIndex(client: ApiClient, httpClient: OkHttpClient = client.client): JellyfinWatchIndex? {
        val session = session(client) ?: return null
        val raw = PlaybackApi.jellyfinGet(
            session = session,
            httpClient = httpClient,
            path = "/Items",
            query = mapOf(
                "userId" to session.userId,
                "IncludeItemTypes" to "Movie,Series",
                "Recursive" to "true",
                "Fields" to "ProviderIds",
                "EnableImages" to "false",
                "EnableUserData" to "true",
            ),
        )
        val byImdb = HashMap<String, JellyfinWatch>()
        val byTmdb = HashMap<String, JellyfinWatch>()
        for (item in decodeItems(raw)) {
            val watch = item.toWatch()
            val ids = item.providerIds.orEmpty()
            ids.entries.firstOrNull { it.key.equals("Imdb", ignoreCase = true) }?.value
                ?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                ?.let { byImdb[it] = watch }
            ids.entries.firstOrNull { it.key.equals("Tmdb", ignoreCase = true) }?.value
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { byTmdb[it] = watch }
        }
        return JellyfinWatchIndex(byImdb, byTmdb)
    }

    /** Resume point and watched state for one playable title. */
    suspend fun itemWatch(
        client: ApiClient,
        target: PlaybackTarget,
        httpClient: OkHttpClient = client.client,
    ): JellyfinWatch? {
        val session = session(client) ?: return null
        val itemId = PlaybackApi.jellyfinItemId(client, target)
        val raw = PlaybackApi.jellyfinGet(
            session = session,
            httpClient = httpClient,
            path = "/Items/${encodeUriComponent(itemId)}",
            query = mapOf("userId" to session.userId),
        )
        return decodeItem(raw).toWatch()
    }

    /**
     * All episodes of the series that [anyEpisode] belongs to, with synopsis, watched state and stills.
     * [anyEpisode] must be an episode Jellyfin can play.
     */
    suspend fun seriesEpisodes(
        client: ApiClient,
        anyEpisode: PlaybackTarget.Episode,
        httpClient: OkHttpClient = client.client,
    ): List<JellyfinEpisode>? {
        val session = session(client) ?: return null
        val itemId = PlaybackApi.jellyfinItemId(client, anyEpisode)
        val episode = decodeItem(
            PlaybackApi.jellyfinGet(
                session = session,
                httpClient = httpClient,
                path = "/Items/${encodeUriComponent(itemId)}",
                query = mapOf("userId" to session.userId),
            ),
        )
        val seriesId = episode.seriesId?.takeIf { it.isNotBlank() } ?: return emptyList()
        val raw = PlaybackApi.jellyfinGet(
            session = session,
            httpClient = httpClient,
            path = "/Shows/${encodeUriComponent(seriesId)}/Episodes",
            query = mapOf(
                "userId" to session.userId,
                "Fields" to "Overview",
                "EnableUserData" to "true",
            ),
        )
        val base = session.serverURL.trimEnd('/')
        return decodeItems(raw).mapNotNull { item ->
            val season = item.parentIndexNumber ?: return@mapNotNull null
            val number = item.indexNumber ?: return@mapNotNull null
            val tag = item.imageTags?.get("Primary")
            JellyfinEpisode(
                id = item.id,
                season = season,
                number = number,
                title = item.name.orEmpty(),
                overview = item.overview.orEmpty().trim(),
                runtimeMinutes = item.runTimeTicks?.let { (it / TICKS_PER_SECOND_D / 60.0).toInt() }?.takeIf { it > 0 },
                watch = item.toWatch(),
                still = tag?.let {
                    "$base/Items/${encodeUriComponent(item.id)}/Images/Primary?fillWidth=480&quality=85&tag=${encodeUriComponent(it)}"
                },
            )
        }
    }

    private suspend fun writeSession(client: ApiClient): JellyfinSession =
        session(client) ?: throw ApiError(
            ApiErrorKind.Invalid,
            "Jellyfin's address is unencrypted http:// across the internet, so the app does not send your Jellyfin sign-in there.",
        )

    private suspend fun postWithLegacyFallback(
        session: JellyfinSession,
        httpClient: OkHttpClient,
        path: String,
        legacyPath: String,
        query: Map<String, String>,
        body: JsonObject = JsonObject(emptyMap()),
    ) {
        try {
            PlaybackApi.jellyfinPost(session, httpClient, path, query, body)
        } catch (e: ApiError) {
            // Jellyfin before 10.9 only has the per-user paths.
            if (e.kind != ApiErrorKind.NotFound) throw e
            PlaybackApi.jellyfinPost(session, httpClient, legacyPath, emptyMap(), body)
        }
    }

    /** Marks a Jellyfin item watched for the signed-in viewer. [jellyfinItemId] comes from Home rows or episode lists. */
    suspend fun markWatched(client: ApiClient, jellyfinItemId: String, httpClient: OkHttpClient = client.client) {
        val session = writeSession(client)
        val id = encodeUriComponent(jellyfinItemId)
        postWithLegacyFallback(
            session = session,
            httpClient = httpClient,
            path = "/UserPlayedItems/$id",
            legacyPath = "/Users/${encodeUriComponent(session.userId)}/PlayedItems/$id",
            query = mapOf("userId" to session.userId),
        )
    }

    /** Clears the resume point, which takes the item out of Continue watching. */
    suspend fun clearResumePoint(client: ApiClient, jellyfinItemId: String, httpClient: OkHttpClient = client.client) {
        val session = writeSession(client)
        val id = encodeUriComponent(jellyfinItemId)
        postWithLegacyFallback(
            session = session,
            httpClient = httpClient,
            path = "/UserItems/$id/UserData",
            legacyPath = "/Users/${encodeUriComponent(session.userId)}/Items/$id/UserData",
            query = mapOf("userId" to session.userId),
            body = buildJsonObject { put("PlaybackPositionTicks", 0) },
        )
    }

    /** The Jellyfin item behind a Constellarr title, for actions that need it. */
    suspend fun itemIdFor(client: ApiClient, target: PlaybackTarget): String = PlaybackApi.jellyfinItemId(client, target)
}
