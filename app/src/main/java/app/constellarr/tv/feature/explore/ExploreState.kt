package app.constellarr.tv.feature.explore

import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.Tailored
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.MediaRequest
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.ServerEvent
import app.constellarr.tv.core.session.SessionState
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import java.util.Locale

enum class ExploreKindFilter(val label: String, val wireValue: String?) {
    All("All", null),
    Movie("Movies", "movie"),
    Tv("TV Series", "tv"),
}

enum class RequestFilterTab(val label: String) {
    All("All"),
    Pending("Pending"),
    Approved("Approved"),
    Available("Available"),
    Declined("Declined"),
}

data class RequestStateDisplay(
    val status: StatusModel,
    val detail: String? = null,
)

private val EXPLORE_TOPICS = setOf("movies", "tv", "requests", "recommendations")

fun SessionState.SignedIn.hasPermission(permission: String): Boolean =
    user?.permissions?.contains(permission) == true

fun canAccessExplore(can: (String) -> Boolean): Boolean =
    can(Permissions.LIBRARY_READ) || can(Permissions.REQUESTS_WRITE) || can(Permissions.REQUESTS_READ)

fun canAccessExplore(signedIn: SessionState.SignedIn): Boolean =
    canAccessExplore { signedIn.hasPermission(it) }

fun shouldRefreshExplore(event: ServerEvent): Boolean = when (event) {
    ServerEvent.Resync -> true
    is ServerEvent.TopicChanged -> event.topic in EXPLORE_TOPICS
    else -> false
}

// Explore answers 503 when neither metadata proxy nor TMDB key is configured.
fun notSetUpReason(error: Throwable?): String? {
    val apiError = error as? ApiError ?: return null
    if (apiError.status != 503) return null
    return apiError.message.ifBlank { "TMDB discovery is not configured on this server." }
}

fun describeApiError(error: Throwable): String = when (error) {
    is ApiError -> error.message.ifBlank { "Something went wrong." }
    else -> error.message?.takeIf { it.isNotBlank() } ?: "Something went wrong."
}

fun cardMediaKind(mediaType: String): MediaKind =
    if (mediaType == "tv") MediaKind.Tv else MediaKind.Movie

fun exploreCardStatus(card: ExploreCard): StatusModel? {
    val libraryStatus = card.libraryStatus?.trim().orEmpty()
    if (libraryStatus.isNotEmpty()) {
        return when (libraryStatus) {
            "available" -> StatusModel.downloaded
            "cutoff-unmet" -> StatusModel.upgradeWanted
            "downloading", "queued" -> StatusModel.downloading(card.progress)
            "importing" -> StatusModel.importing
            "paused" -> StatusModel.paused
            "failed", "import-failed" -> StatusModel.failed()
            "unmonitored" -> StatusModel.unmonitored
            else -> StatusModel.missing
        }
    }
    return when (card.requestStatus) {
        "approving", "approved" -> StatusModel(label = "Approved", tone = StatusTone.Info)
        "pending" -> StatusModel(label = "Requested", tone = StatusTone.Neutral)
        else -> null
    }
}

internal fun curateExplore(rows: List<ExploreRow>, tailored: Tailored?): List<ExploreRow> {
    val top = rows.firstOrNull { it.id == "trending-week" }?.cards.orEmpty().take(10)
    val picks = tailored?.takeIf { it.aiConfigured }?.recommendation?.candidates.orEmpty()
        .filter { it.verified && !it.dismissed && !it.accepted && it.mediaType in listOf("movie", "tv") }
        .mapNotNull { pick ->
            ExploreCard(
                mediaType = pick.mediaType, tmdbId = pick.tmdbId?.takeIf { it > 0 } ?: return@mapNotNull null,
                title = pick.title, year = pick.year, poster = pick.poster, backdrop = pick.backdrop,
                overview = pick.reason, rating = pick.rating, genres = pick.genres,
            )
        }.distinctBy { it.mediaType to it.tmdbId }
    val featured = pickFeaturedCards(rows).map { it.mediaType to it.tmdbId }.toSet()
    val gems = rows.flatMap { it.cards }.distinctBy { it.mediaType to it.tmdbId }
        .filter { it.rating >= 7.5 && it.libraryId.isNullOrBlank() && (it.mediaType to it.tmdbId) !in featured }
        .sortedByDescending { it.rating }.take(16)
    return buildList {
        add(ExploreRow("trending-week", "Top 10 this week", top))
        add(ExploreRow("for-you", "Picked for you", picks))
        rows.find { it.id == "trending-day" }?.let { add(it) }
        add(ExploreRow("gems", "Hidden gems", gems))
        for (row in rows) when (row.id) {
            "trending-week", "trending-day" -> Unit
            "popular-movies" -> add(row.copy(title = "Featured movies"))
            "popular-tv" -> add(row.copy(title = "Featured series"))
            else -> add(row)
        }
    }.filter { it.cards.isNotEmpty() }
}

fun filterExploreRows(rows: List<ExploreRow>, filter: ExploreKindFilter, genre: String = ""): List<ExploreRow> {
    if (filter == ExploreKindFilter.All && genre.isEmpty()) return rows.filter { it.cards.isNotEmpty() }
    val cards = rows.flatMap { it.cards }.filter {
        (filter.wireValue == null || it.mediaType == filter.wireValue) && (genre.isEmpty() || genre in it.genres)
    }.distinctBy { it.mediaType to it.tmdbId }
    return if (cards.isEmpty()) emptyList() else listOf(ExploreRow("filtered", genre.ifEmpty { filter.label }, cards))
}

// Up to maxCount distinct spotlight titles, preferring cards with widescreen backdrops.
fun pickFeaturedCards(rows: List<ExploreRow>, maxCount: Int = 5): List<ExploreCard> {
    if (maxCount <= 0) return emptyList()
    val seen = HashSet<String>()
    val withBackdrop = ArrayList<ExploreCard>(maxCount)
    val rest = ArrayList<ExploreCard>(maxCount)
    for (row in rows) {
        for (card in row.cards) {
            val key = "${card.mediaType}-${card.tmdbId}"
            if (!seen.add(key)) continue
            if (card.backdrop.isNotBlank()) {
                withBackdrop.add(card)
                if (withBackdrop.size >= maxCount) return withBackdrop
            } else {
                rest.add(card)
            }
        }
    }
    return (withBackdrop + rest).take(maxCount)
}

private fun sentence(text: String?): String? {
    val trimmed = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return trimmed.replaceFirstChar { it.titlecase(Locale.US) }
}

fun resolveRequestState(request: MediaRequest, canApprove: Boolean): RequestStateDisplay {
    val deliveryMsg = sentence(request.delivery.message)
    when (request.status) {
        "pending" -> {
            val detail = if (request.delivery.phase == "failed" && deliveryMsg != null) {
                "Last approval failed: $deliveryMsg"
            } else {
                null
            }
            return RequestStateDisplay(
                status = StatusModel(
                    label = if (canApprove) "Needs review" else "Waiting for review",
                    tone = StatusTone.Neutral,
                ),
                detail = detail,
            )
        }

        "approving" -> return if (deliveryMsg != null) {
            RequestStateDisplay(
                status = StatusModel(label = "Approval failed", tone = StatusTone.Destructive),
                detail = "$deliveryMsg. Retrying automatically.",
            )
        } else {
            RequestStateDisplay(
                status = StatusModel(label = "Approving", tone = StatusTone.Signal, live = true),
            )
        }

        "rejected" -> return RequestStateDisplay(
            status = StatusModel(label = "Declined", tone = StatusTone.Neutral),
            detail = sentence(request.decisionNote),
        )

        "cancelled" -> return RequestStateDisplay(
            status = StatusModel(label = "Cancelled", tone = StatusTone.Faint),
        )
    }

    if (request.delivery.available || request.delivery.phase == "available") {
        return RequestStateDisplay(status = StatusModel(label = "Available", tone = StatusTone.Success))
    }

    return when (request.delivery.phase) {
        "downloading" -> {
            val pct = request.delivery.progress?.let { it.coerceIn(0.0, 1.0) * 100.0 }
            RequestStateDisplay(status = StatusModel.downloading(pct))
        }

        "importing" -> RequestStateDisplay(status = StatusModel.importing)
        "searching" -> RequestStateDisplay(status = StatusModel(label = "Searching", tone = StatusTone.Neutral))
        "failed" -> RequestStateDisplay(status = StatusModel.failed(), detail = deliveryMsg)
        "paused" -> RequestStateDisplay(status = StatusModel.paused)
        "cancelled" -> RequestStateDisplay(
            status = StatusModel(label = "Download cancelled", tone = StatusTone.Faint),
            detail = deliveryMsg,
        )

        "unmonitored" -> RequestStateDisplay(status = StatusModel.unmonitored)
        "removed" -> RequestStateDisplay(
            status = StatusModel(label = "Removed", tone = StatusTone.Faint),
            detail = deliveryMsg,
        )

        "unknown" -> RequestStateDisplay(
            status = StatusModel(label = "Unknown", tone = StatusTone.Faint),
            detail = deliveryMsg,
        )

        else -> if (request.status == "available") {
            RequestStateDisplay(status = StatusModel(label = "Available", tone = StatusTone.Success))
        } else {
            RequestStateDisplay(status = StatusModel(label = "Approved", tone = StatusTone.Info))
        }
    }
}

fun filterRequests(requests: List<MediaRequest>, tab: RequestFilterTab): List<MediaRequest> = when (tab) {
    RequestFilterTab.All -> requests
    RequestFilterTab.Pending -> requests.filter { it.status == "pending" || it.status == "approving" }
    RequestFilterTab.Approved -> requests.filter { it.status == "approved" }
    RequestFilterTab.Available -> requests.filter { it.status == "available" }
    RequestFilterTab.Declined -> requests.filter { it.status == "rejected" || it.status == "cancelled" }
}

fun requesterDisplayName(request: MediaRequest, currentUserId: String?): String =
    if (!currentUserId.isNullOrEmpty() && request.userId == currentUserId) {
        "You"
    } else {
        request.userName.ifBlank { "Unknown user" }
    }

fun canOpenRequestInLibrary(request: MediaRequest): Boolean =
    request.libraryId.isNotBlank() &&
        request.delivery.phase != "removed" &&
        (request.mediaType == "movie" || request.mediaType == "tv")

internal fun ExploreCard.canRequest(signedIn: SessionState.SignedIn): Boolean =
    signedIn.hasPermission(Permissions.REQUESTS_WRITE) && libraryStatus != "available" &&
        (requestId.isNullOrBlank() || requestSeasons.isNotEmpty() || requestStatus in listOf("rejected", "cancelled"))

// Keep the request action reachable for catalogued titles that have no files yet.
internal fun ExploreCard.libraryShortcut(signedIn: SessionState.SignedIn): String? =
    libraryId?.takeIf { it.isNotBlank() && !canRequest(signedIn) }

internal fun openExploreCard(
    signedIn: SessionState.SignedIn,
    card: ExploreCard,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
) {
    val libraryId = card.libraryShortcut(signedIn)
    if (libraryId != null) {
        if (card.mediaType == "movie") onOpenMovie(libraryId) else onOpenSeries(libraryId)
    } else {
        onOpenExploreTitle(card.mediaType, card.tmdbId)
    }
}

/** Discover keeps its rows when filtered: each row keeps only matching titles, and empty rows drop out. */
fun filterDiscoverRows(rows: List<ExploreRow>, filter: ExploreKindFilter, genre: String?): List<ExploreRow> = rows
    .map { row ->
        row.copy(
            cards = row.cards.filter {
                (filter.wireValue == null || it.mediaType == filter.wireValue) && (genre.isNullOrBlank() || genre in it.genres)
            },
        )
    }
    .filter { it.cards.isNotEmpty() }

/** Genres across Discover, most common first. */
fun discoverGenres(rows: List<ExploreRow>): List<String> = rows
    .flatMap { it.cards }
    .distinctBy { it.mediaType to it.tmdbId }
    .flatMap { it.genres }
    .filter { it.isNotBlank() }
    .groupingBy { it }
    .eachCount()
    .entries
    .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
    .map { it.key }
