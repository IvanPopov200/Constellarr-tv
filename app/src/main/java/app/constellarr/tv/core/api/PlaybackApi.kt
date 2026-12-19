package app.constellarr.tv.core.api

import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed interface PlaybackTarget {
    data class Movie(val id: String) : PlaybackTarget
    data class Episode(val seriesId: String, val episodeId: String) : PlaybackTarget
}

/** Where playback starts: a position in seconds, or one of these choices. */
object PlayStart {
    /** Ask whether to resume when Jellyfin has a resume point. */
    const val ASK = -1.0

    /** Resume at Jellyfin's resume point without asking, or start from the beginning. */
    const val RESUME = -2.0

    const val BEGINNING = 0.0
}

@Serializable
data class JellyfinSession(
    val serverURL: String,
    val userId: String,
    val accessToken: String,
) {
    override fun toString(): String = "JellyfinSession(serverURL=$serverURL, userId=$userId)"
}

enum class PlayMethod(val wireValue: String) {
    DirectPlay("DirectPlay"),
    Transcode("Transcode"),
}

data class ExternalSubtitle(
    val uri: String,
    val label: String,
) {
    override fun toString(): String = "ExternalSubtitle(label=$label)"
}

/**
 * An audio or subtitle track as Jellyfin describes it. The player lines these up with libVLC's
 * tracks to know a track's language and kind when libVLC does not, as for external subtitles.
 */
data class StreamTrack(
    val language: String?,
    val title: String?,
    val displayTitle: String?,
    val forced: Boolean = false,
    val hearingImpaired: Boolean = false,
    val isDefault: Boolean = false,
    val external: Boolean = false,
)

// The video in the original file, as Jellyfin describes it.
data class OriginalVideo(
    val codec: String,
    val width: Int,
    val height: Int,
    // Dolby Vision with no HDR10, HLG or SDR layer to fall back on.
    val dolbyVisionOnly: Boolean,
    val rangeType: String? = null,
    val bitDepth: Int? = null,
    val frameRate: Double? = null,
)

data class PlaybackPlan(
    val session: JellyfinSession,
    val itemId: String,
    val mediaSourceId: String,
    val playSessionId: String,
    val method: PlayMethod,
    val source: String,
    val externalSubtitles: List<ExternalSubtitle>,
    val title: String,
    val subtitle: String?,
    val artworkUrl: String,
    val durationSeconds: Double,
    val resumeSeconds: Double,
    val originalVideo: OriginalVideo? = null,
    // In libVLC's order: the file's own tracks by index, then the external subtitles in the order
    // they are added to the player.
    val audioStreams: List<StreamTrack> = emptyList(),
    val subtitleStreams: List<StreamTrack> = emptyList(),
) {
    override fun toString(): String =
        "PlaybackPlan(itemId=$itemId, method=$method, title=$title, durationSeconds=$durationSeconds)"
}

data class PlaybackReportState(
    val positionSeconds: Double,
    val paused: Boolean,
    val failed: Boolean = false,
)

enum class PlaybackEvent(val path: String) {
    Start("/Sessions/Playing"),
    Progress("/Sessions/Playing/Progress"),
    Stopped("/Sessions/Playing/Stopped"),
}

enum class PlaybackSupport {
    Supported,
    Unsupported,
    Forbidden,
}

const val JELLYFIN_CLEARTEXT_MESSAGE =
    "Your server reaches Jellyfin without encryption; ask the owner to use HTTPS."

fun isJellyfinCleartext(error: Throwable): Boolean =
    error is ApiError && error.status == 409 && error.errorCode == "jellyfin_cleartext"

fun isPasswordRequired(error: Throwable): Boolean =
    error is ApiError && error.booleanFlag("passwordRequired")

fun isConversionRequired(error: Throwable): Boolean =
    error is ApiError && error.booleanFlag("conversionRequired")

@Serializable
private data class PlaybackItemResponse(
    val itemId: String,
)

@Serializable
private data class PlaybackPasswordBody(
    val password: String,
)

@Serializable
private data class JellyfinMediaStream(
    @SerialName("Type") val type: String? = null,
    @SerialName("Index") val index: Int = 0,
    @SerialName("IsExternal") val isExternal: Boolean = false,
    @SerialName("Codec") val codec: String? = null,
    @SerialName("DisplayTitle") val displayTitle: String? = null,
    @SerialName("Width") val width: Int? = null,
    @SerialName("Height") val height: Int? = null,
    @SerialName("VideoRangeType") val videoRangeType: String? = null,
    @SerialName("BitDepth") val bitDepth: Int? = null,
    @SerialName("RealFrameRate") val realFrameRate: Double? = null,
    @SerialName("AverageFrameRate") val averageFrameRate: Double? = null,
    @SerialName("Language") val language: String? = null,
    @SerialName("Title") val title: String? = null,
    @SerialName("IsForced") val isForced: Boolean = false,
    @SerialName("IsDefault") val isDefault: Boolean = false,
    @SerialName("IsHearingImpaired") val isHearingImpaired: Boolean = false,
)

private fun JellyfinMediaStream.toStreamTrack(): StreamTrack = StreamTrack(
    language = language,
    title = title,
    displayTitle = displayTitle,
    forced = isForced,
    hearingImpaired = isHearingImpaired,
    isDefault = isDefault,
    external = isExternal,
)

@Serializable
private data class JellyfinMediaSource(
    @SerialName("Id") val id: String = "",
    @SerialName("VideoType") val videoType: String? = null,
    @SerialName("TranscodingUrl") val transcodingUrl: String? = null,
    @SerialName("MediaStreams") val mediaStreams: List<JellyfinMediaStream> = emptyList(),
)

@Serializable
private data class JellyfinPlaybackInfoResponse(
    @SerialName("MediaSources") val mediaSources: List<JellyfinMediaSource> = emptyList(),
    @SerialName("PlaySessionId") val playSessionId: String? = null,
    @SerialName("ErrorCode") val errorCode: String? = null,
)

@Serializable
private data class JellyfinUserData(
    @SerialName("PlaybackPositionTicks") val playbackPositionTicks: Long? = null,
)

@Serializable
private data class JellyfinItemDetail(
    @SerialName("Name") val name: String? = null,
    @SerialName("SeriesName") val seriesName: String? = null,
    @SerialName("ParentIndexNumber") val parentIndexNumber: Int? = null,
    @SerialName("IndexNumber") val indexNumber: Int? = null,
    @SerialName("RunTimeTicks") val runTimeTicks: Long? = null,
    @SerialName("UserData") val userData: JellyfinUserData? = null,
)

private const val TICKS_PER_SECOND = 10_000_000.0
private val JELLYFIN_JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val LEGACY_API_KEY_REGEX = Regex("([?&])api_?key=", RegexOption.IGNORE_CASE)

object PlaybackApi {
    private fun itemPath(target: PlaybackTarget): String = when (target) {
        is PlaybackTarget.Movie -> "/movies/${encodeUriComponent(target.id)}/playback"
        is PlaybackTarget.Episode ->
            "/tv/${encodeUriComponent(target.seriesId)}/episodes/${encodeUriComponent(target.episodeId)}/playback"
    }

    private fun jellyfinUrl(base: String, path: String, query: Map<String, String> = emptyMap()): String {
        val qs = query.entries.joinToString("&") { (k, v) -> "${encodeUriComponent(k)}=${encodeUriComponent(v)}" }
        return if (qs.isEmpty()) "$base$path" else "$base$path?$qs"
    }

    // Jellyfin 12+ requires ApiKey; rewrite legacy api_key query params if returned by TranscodingUrl.
    internal fun withApiKey(address: String, token: String): String {
        if (LEGACY_API_KEY_REGEX.containsMatchIn(address)) {
            return LEGACY_API_KEY_REGEX.replace(address, "$1ApiKey=")
        }
        val sep = if (address.contains('?')) '&' else '?'
        return "$address${sep}ApiKey=${encodeUriComponent(token)}"
    }

    private fun episodeCode(season: Int?, episode: Int?): String {
        if (season == null || episode == null) return ""
        return "S${season.toString().padStart(2, '0')}E${episode.toString().padStart(2, '0')}"
    }

    // Original file profile: libVLC decodes any container/codec so server transcoding stays off.
    private fun originalProfileBody(userId: String, mediaSourceId: String): JsonObject = buildJsonObject {
        put("UserId", userId)
        put("MediaSourceId", mediaSourceId)
        put("EnableDirectPlay", true)
        put("EnableDirectStream", true)
        put("EnableTranscoding", false)
        put("SubtitleStreamIndex", -1)
        put(
            "DeviceProfile",
            buildJsonObject {
                put("Name", "Constellarr")
                put("MaxStaticBitrate", 1_000_000_000L)
                put("MaxStreamingBitrate", 1_000_000_000L)
                put("DirectPlayProfiles", buildJsonArray { add(buildJsonObject { put("Type", "Video") }) })
                put("TranscodingProfiles", JsonArray(emptyList()))
                put("ContainerProfiles", JsonArray(emptyList()))
                put("CodecProfiles", JsonArray(emptyList()))
                put("SubtitleProfiles", JsonArray(emptyList()))
            },
        )
    }

    // No subtitle is chosen here either. Otherwise Jellyfin burns in the account's default one, and for that
    // it first copies every subtitle track out of the file, which holds a large film back for minutes.
    // Jellyfin reads the choice only beside a matching MediaSourceId.
    private fun transcodeProfileBody(userId: String, mediaSourceId: String, maxBitrate: Long): JsonObject = buildJsonObject {
        put("UserId", userId)
        put("MediaSourceId", mediaSourceId)
        put("MaxStreamingBitrate", maxBitrate)
        put("EnableDirectPlay", false)
        put("EnableDirectStream", false)
        put("EnableTranscoding", true)
        put("SubtitleStreamIndex", -1)
        put(
            "DeviceProfile",
            buildJsonObject {
                put("Name", "Constellarr")
                put("MaxStreamingBitrate", maxBitrate)
                put("MaxStaticBitrate", maxBitrate)
                put("DirectPlayProfiles", JsonArray(emptyList()))
                put(
                    "TranscodingProfiles",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("Container", "ts")
                                put("Type", "Video")
                                put("VideoCodec", "h264")
                                put("AudioCodec", "aac")
                                put("Protocol", "hls")
                                put("Context", "Streaming")
                                put("MaxAudioChannels", "2")
                                put("MinSegments", 1)
                                put("BreakOnNonKeyFrames", true)
                            },
                        )
                    },
                )
                put("ContainerProfiles", JsonArray(emptyList()))
                put("CodecProfiles", JsonArray(emptyList()))
                put("SubtitleProfiles", JsonArray(emptyList()))
            },
        )
    }

    private fun mapSetupFailure(step: String, error: Throwable): Nothing {
        if (error is CancellationException) throw error
        if (error !is ApiError || error.kind == ApiErrorKind.Network || error.kind == ApiErrorKind.Redirected) {
            throw error
        }
        if (isJellyfinCleartext(error)) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = JELLYFIN_CLEARTEXT_MESSAGE,
                status = 409,
                bodyJson = buildJsonObject { put("code", "jellyfin_cleartext") },
            )
        }
        if (step == "session" && isPasswordRequired(error)) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = "Quick Connect is off on your Jellyfin server, so Constellarr needs your Jellyfin password once to start playback for your account. Constellarr does not keep it.",
                status = 409,
                bodyJson = buildJsonObject { put("passwordRequired", true) },
            )
        }
        if (error.errorCode == "device_token_required") {
            throw ApiError(ApiErrorKind.Forbidden, "Playback requires a device sign-in. Sign out and use a pairing code or your account.", 403)
        }
        if (step == "session" && error.status == 409) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = "Your account is not linked to a Jellyfin user, or Jellyfin is not connected. Ask an administrator to check the Jellyfin connection in Constellarr.",
                status = 409,
            )
        }
        if (error.kind == ApiErrorKind.NotFound) {
            val msg = if (step == "item") {
                "Jellyfin does not have this title yet."
            } else {
                "This Constellarr server cannot hand playback to this device yet. Update Constellarr."
            }
            throw ApiError(ApiErrorKind.NotFound, msg, 404)
        }
        if (error.kind == ApiErrorKind.Unauthorized) {
            throw ApiError(
                kind = ApiErrorKind.Unauthorized,
                message = "Constellarr no longer accepts this device. Connect again with a new device token.",
                status = error.status,
            )
        }
        if (error.kind == ApiErrorKind.Forbidden) {
            throw ApiError(
                kind = ApiErrorKind.Forbidden,
                message = "Your account is not allowed to play from the library.",
                status = error.status,
            )
        }
        if (step == "session" && error.status == 502) {
            throw ApiError(error.kind, "Constellarr could not reach Jellyfin. Try again later.", error.status)
        }
        throw ApiError(error.kind, "Constellarr answered ${error.status} while getting the stream ready.", error.status)
    }

    private suspend fun jellyfinRequest(
        session: JellyfinSession,
        httpClient: OkHttpClient,
        appVersion: String,
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonObject? = null,
    ): String {
        val base = session.serverURL.trimEnd('/')
        val address = jellyfinUrl(base, path, query)
        // Omit DeviceId so Jellyfin keeps the device that Constellarr registered this token under.
        val authHeader =
            """MediaBrowser Client="Constellarr", Device="Constellarr TV", Version="$appVersion", Token="${session.accessToken}""""

        val reqBuilder = Request.Builder()
            .url(address)
            .header("Authorization", authHeader)
            .header("X-Emby-Authorization", authHeader)
            .header("Accept", "application/json")

        if (method == "POST") {
            val payload = body?.toString() ?: "{}"
            reqBuilder.post(payload.toRequestBody(JELLYFIN_JSON_MEDIA_TYPE))
        } else {
            reqBuilder.get()
        }

        val strictClient = noRedirectClient(httpClient)
        val raw = awaitCall(
            call = strictClient.newCall(reqBuilder.build()),
            networkErrorMessage = "Jellyfin could not be reached. Check that this device can reach your Jellyfin server.",
        )

        if (raw.statusCode in 300..399) {
            throw ApiError(
                kind = ApiErrorKind.Redirected,
                message = "Jellyfin redirected the request, and the app does not send your Jellyfin sign-in on. Check the Jellyfin address set in Constellarr and any proxy or sign-in page in front of Jellyfin.",
                status = raw.statusCode,
            )
        }
        if (raw.statusCode == 401) {
            throw ApiError(
                kind = ApiErrorKind.Unauthorized,
                message = "Jellyfin no longer accepts the sign-in Constellarr gave this device. Try again to get a new one.",
                status = 401,
            )
        }
        if (raw.statusCode !in 200..299) {
            val kind = if (raw.statusCode == 404) ApiErrorKind.NotFound else ApiErrorKind.Server
            throw ApiError(kind, "Jellyfin answered ${raw.statusCode}.", raw.statusCode)
        }
        return raw.body
    }

    // Read-only Jellyfin access for browsing screens (watched marks, resume points, episode stills).
    internal suspend fun jellyfinGet(
        session: JellyfinSession,
        httpClient: OkHttpClient,
        path: String,
        query: Map<String, String> = emptyMap(),
        appVersion: String = "0.1.0",
    ): String = jellyfinRequest(session, httpClient, appVersion, "GET", path, query)

    internal suspend fun jellyfinPost(
        session: JellyfinSession,
        httpClient: OkHttpClient,
        path: String,
        query: Map<String, String> = emptyMap(),
        body: JsonObject = JsonObject(emptyMap()),
        appVersion: String = "0.1.0",
    ): String = jellyfinRequest(session, httpClient, appVersion, "POST", path, query, body)

    internal suspend fun jellyfinItemId(client: ApiClient, target: PlaybackTarget): String =
        client.get<PlaybackItemResponse>(itemPath(target)).itemId

    suspend fun connectPlayback(client: ApiClient, password: String) {
        try {
            client.post<PlaybackPasswordBody, Unit>(
                path = "/playback/session",
                body = PlaybackPasswordBody(password = password),
            )
        } catch (error: ApiError) {
            if (error.status == 400) {
                throw ApiError(ApiErrorKind.Invalid, "Jellyfin did not accept that password.", 400)
            }
            if (error.kind == ApiErrorKind.RateLimited) {
                throw ApiError(ApiErrorKind.RateLimited, "Too many wrong passwords. Wait a few minutes, then try again.", 429)
            }
            mapSetupFailure("session", error)
        }
    }

    suspend fun checkPlaybackSupport(client: ApiClient): PlaybackSupport = try {
        client.get<JellyfinSession>("/playback/session")
        PlaybackSupport.Supported
    } catch (error: ApiError) {
        when (error.kind) {
            ApiErrorKind.Network -> throw error
            ApiErrorKind.NotFound -> PlaybackSupport.Unsupported
            ApiErrorKind.Forbidden -> PlaybackSupport.Forbidden
            else -> PlaybackSupport.Supported
        }
    }

    suspend fun loadPlayback(
        client: ApiClient,
        target: PlaybackTarget,
        mayReach: suspend (String) -> Boolean,
        maxBitrate: Long? = null,
        appVersion: String = "0.1.0",
        httpClient: OkHttpClient = client.client,
    ): PlaybackPlan = coroutineScope {
        val session = try {
            client.get<JellyfinSession>("/playback/session")
        } catch (e: Throwable) {
            mapSetupFailure("session", e)
        }
        val itemId = try {
            client.get<PlaybackItemResponse>(itemPath(target)).itemId
        } catch (e: Throwable) {
            mapSetupFailure("item", e)
        }
        coroutineContext.ensureActive()

        if (!mayReach(session.serverURL)) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = "Playback did not start, because Jellyfin's address in Constellarr is unencrypted http:// across the internet. Ask an administrator to give Jellyfin an https:// address in Constellarr.",
                status = 0,
            )
        }
        coroutineContext.ensureActive()

        val base = session.serverURL.trimEnd('/')
        val encodedId = encodeUriComponent(itemId)
        val userQuery = mapOf("userId" to session.userId)
        val converted = maxBitrate != null
        val playbackBody = if (!converted) {
            originalProfileBody(session.userId, itemId)
        } else {
            transcodeProfileBody(session.userId, itemId, maxBitrate)
        }

        val itemDeferred = async {
            val raw = jellyfinRequest(session, httpClient, appVersion, "GET", "/Items/$encodedId", userQuery)
            try {
                ApiJson.decodeFromString(JellyfinItemDetail.serializer(), raw)
            } catch (_: Exception) {
                throw ApiError(ApiErrorKind.Server, "Jellyfin sent an answer the app could not read.")
            }
        }
        val infoDeferred = async {
            val raw = jellyfinRequest(
                session = session,
                httpClient = httpClient,
                appVersion = appVersion,
                method = "POST",
                path = "/Items/$encodedId/PlaybackInfo",
                query = userQuery,
                body = playbackBody,
            )
            try {
                ApiJson.decodeFromString(JellyfinPlaybackInfoResponse.serializer(), raw)
            } catch (_: Exception) {
                throw ApiError(ApiErrorKind.Server, "Jellyfin sent an answer the app could not read.")
            }
        }

        val item = itemDeferred.await()
        val info = infoDeferred.await()

        val source = info.mediaSources.firstOrNull()
        val playSessionId = info.playSessionId
        if (!info.errorCode.isNullOrBlank() || source == null || playSessionId.isNullOrBlank()) {
            throw ApiError(ApiErrorKind.Server, "Jellyfin has no playable file for this title.")
        }
        if (converted && source.transcodingUrl.isNullOrBlank()) {
            throw ApiError(ApiErrorKind.Server, "Jellyfin did not offer a converted stream for this title.")
        }
        // Disc folders cannot be sent as a single file; require explicit user confirmation to transcode.
        if (!converted && (source.videoType == "Dvd" || source.videoType == "BluRay")) {
            throw ApiError(
                kind = ApiErrorKind.Invalid,
                message = "This title is a DVD or Blu-ray folder, which Jellyfin cannot send as one file. It can convert it to a stream this device plays.",
                status = 0,
                bodyJson = buildJsonObject { put("conversionRequired", true) },
            )
        }

        val streamUrl = if (converted) {
            withApiKey("$base${source.transcodingUrl}", session.accessToken)
        } else {
            jellyfinUrl(
                base = base,
                path = "/Videos/$encodedId/stream",
                query = mapOf(
                    "static" to "true",
                    "mediaSourceId" to source.id,
                    "PlaySessionId" to playSessionId,
                    "ApiKey" to session.accessToken,
                ),
            )
        }

        val encodedSourceId = encodeUriComponent(source.id)
        val externalSubtitleStreams = source.mediaStreams
            .filter { it.type == "Subtitle" && it.isExternal && !it.codec.isNullOrBlank() }
        val externalSubtitles = externalSubtitleStreams
            .map { s ->
                val ext = if (s.codec == "subrip") "srt" else s.codec!!
                ExternalSubtitle(
                    uri = jellyfinUrl(
                        base = base,
                        path = "/Videos/$encodedId/$encodedSourceId/Subtitles/${s.index}/Stream.$ext",
                        query = mapOf("ApiKey" to session.accessToken),
                    ),
                    label = s.displayTitle ?: "Subtitle ${s.index}",
                )
            }

        val originalVideo = source.mediaStreams
            .firstOrNull { it.type == "Video" && !it.codec.isNullOrBlank() }
            ?.let { video ->
                OriginalVideo(
                    codec = video.codec!!.lowercase(),
                    width = video.width ?: 0,
                    height = video.height ?: 0,
                    // Jellyfin names every Dolby Vision file that has a fallback layer "DOVIWith…".
                    dolbyVisionOnly = video.videoRangeType == "DOVI",
                    rangeType = video.videoRangeType,
                    bitDepth = video.bitDepth,
                    frameRate = video.averageFrameRate?.takeIf { it > 0 } ?: video.realFrameRate,
                )
            }

        val episodeTag = episodeCode(item.parentIndexNumber, item.indexNumber)
        val subtitle = if (target is PlaybackTarget.Episode) {
            listOfNotNull(
                item.seriesName?.takeIf { it.isNotBlank() },
                episodeTag.takeIf { it.isNotBlank() },
            ).joinToString(" · ").ifEmpty { null }
        } else {
            null
        }

        PlaybackPlan(
            session = session,
            itemId = itemId,
            mediaSourceId = source.id,
            playSessionId = playSessionId,
            method = if (converted) PlayMethod.Transcode else PlayMethod.DirectPlay,
            source = streamUrl,
            externalSubtitles = externalSubtitles,
            title = item.name.orEmpty(),
            subtitle = subtitle,
            artworkUrl = jellyfinUrl(base, "/Items/$encodedId/Images/Primary", mapOf("maxWidth" to "600")),
            durationSeconds = (item.runTimeTicks ?: 0L) / TICKS_PER_SECOND,
            resumeSeconds = (item.userData?.playbackPositionTicks ?: 0L) / TICKS_PER_SECOND,
            originalVideo = originalVideo,
            // A converted stream has one audio track and none of the file's subtitles; the external
            // subtitles are added to it all the same.
            audioStreams = if (converted) {
                emptyList()
            } else {
                source.mediaStreams
                    .filter { it.type == "Audio" && !it.isExternal }
                    .sortedBy { it.index }
                    .map { it.toStreamTrack() }
            },
            subtitleStreams = if (converted) {
                emptyList()
            } else {
                source.mediaStreams
                    .filter { it.type == "Subtitle" && !it.isExternal }
                    .sortedBy { it.index }
                    .map { it.toStreamTrack() }
            } + externalSubtitleStreams.map { it.toStreamTrack() },
        )
    }

    suspend fun reportPlayback(
        playback: PlaybackPlan,
        event: PlaybackEvent,
        state: PlaybackReportState,
        appVersion: String = "0.1.0",
        httpClient: OkHttpClient = defaultOkHttpClient(),
    ) {
        val body = buildJsonObject {
            put("ItemId", playback.itemId)
            put("MediaSourceId", playback.mediaSourceId)
            put("PlaySessionId", playback.playSessionId)
            put("PositionTicks", (max(0.0, state.positionSeconds) * TICKS_PER_SECOND).roundToLong())
            put("IsPaused", state.paused)
            put("CanSeek", true)
            put("PlayMethod", playback.method.wireValue)
            if (event == PlaybackEvent.Stopped) {
                put("Failed", state.failed)
            }
        }
        jellyfinRequest(
            session = playback.session,
            httpClient = httpClient,
            appVersion = appVersion,
            method = "POST",
            path = event.path,
            body = body,
        )
    }
}
