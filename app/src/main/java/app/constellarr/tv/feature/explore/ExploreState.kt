package app.constellarr.tv.feature.explore

import app.constellarr.tv.core.api.AddChoice
import app.constellarr.tv.core.api.AddOptions
import app.constellarr.tv.core.api.ApiError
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

enum class TitleAction {
    Library,
    Add,
    Request,
    Requested,
    None,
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

private val EXPLORE_TOPICS = setOf("movies", "tv", "requests")

private val MONITOR_LABELS = mapOf(
    "all" to "every episode",
    "future" to "episodes that air from now on",
    "none" to "no episodes",
    "missing" to "episodes without a file",
    "existing" to "episodes that already have a file",
    "first" to "the first season",
    "latest" to "the latest season",
)

val SERIES_MONITOR_OPTIONS: List<Pair<String, String>> = listOf(
    "all" to "All episodes",
    "future" to "Future episodes",
    "missing" to "Missing episodes",
    "first" to "First season",
    "latest" to "Latest season",
    "none" to "Not monitored",
)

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

fun resolveTitleAction(card: ExploreCard, can: (String) -> Boolean): TitleAction {
    if (!card.libraryId.isNullOrBlank()) return TitleAction.Library
    if (can(Permissions.LIBRARY_WRITE)) return TitleAction.Add
    if (!card.requestId.isNullOrBlank()) return TitleAction.Requested
    return if (can(Permissions.REQUESTS_WRITE)) TitleAction.Request else TitleAction.None
}

fun filterExploreRows(rows: List<ExploreRow>, filter: ExploreKindFilter): List<ExploreRow> {
    val wire = filter.wireValue ?: return rows.filter { it.cards.isNotEmpty() }
    return rows.mapNotNull { row ->
        val filtered = row.cards.filter { it.mediaType == wire }
        if (filtered.isEmpty()) null else row.copy(cards = filtered)
    }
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

fun defaultAddChoice(mediaType: String): AddChoice =
    if (mediaType == "movie") {
        AddChoice.Movie(profileId = "", rootId = "", monitored = true, search = true)
    } else {
        AddChoice.Tv(profileId = "", rootId = "", monitor = "all", search = true)
    }

fun describeAdd(
    title: String,
    choice: AddChoice,
    options: AddOptions? = null,
): String {
    val profileName = options?.profiles?.firstOrNull { it.id == choice.profileId }?.name
    val rootPath = options?.roots?.firstOrNull { it.id == choice.rootId }?.path
    val place = listOfNotNull(
        profileName?.takeIf { it.isNotBlank() }?.let { "$it quality" },
        rootPath?.takeIf { it.isNotBlank() }?.let { "in $it" },
    ).joinToString(", ")
    val added = "$title will be added to the library" + if (place.isNotEmpty()) " with $place" else ""
    return when (choice) {
        is AddChoice.Movie -> when {
            choice.search -> "$added. Constellarr will search for it and download the best release."
            choice.monitored -> "$added and wait in Wanted until you choose a release."
            else -> "$added, not monitored. Nothing is downloaded."
        }

        is AddChoice.Tv -> if (choice.monitor == "none") {
            "$added, not monitored. Nothing is downloaded."
        } else {
            val scope = MONITOR_LABELS[choice.monitor] ?: "monitored episodes"
            "$added. Constellarr will search for $scope and download them."
        }
    }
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

internal fun openExploreCard(
    card: ExploreCard,
    onOpenMovie: (String) -> Unit,
    onOpenSeries: (String) -> Unit,
    onOpenExploreTitle: (String, Int) -> Unit,
) {
    val libraryId = card.libraryId?.takeIf { it.isNotBlank() }
    if (libraryId != null) {
        if (card.mediaType == "movie") onOpenMovie(libraryId) else onOpenSeries(libraryId)
    } else {
        onOpenExploreTitle(card.mediaType, card.tmdbId)
    }
}
