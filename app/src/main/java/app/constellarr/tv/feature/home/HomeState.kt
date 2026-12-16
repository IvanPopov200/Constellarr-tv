package app.constellarr.tv.feature.home

import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.AuthUser
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.ExploreCard
import app.constellarr.tv.core.api.ExploreRow
import app.constellarr.tv.core.api.JellyfinHomeItem
import app.constellarr.tv.core.api.JellyfinRows
import app.constellarr.tv.core.api.JobLink
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.OperationalAlert
import app.constellarr.tv.core.api.Permissions
import app.constellarr.tv.core.api.PlaybackTarget
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TransferPolicy
import app.constellarr.tv.core.api.TransferProgress
import app.constellarr.tv.core.api.patchDownloadJobs
import app.constellarr.tv.core.api.patchTorrentJobs
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.core.ui.parseIsoInstant
import app.constellarr.tv.feature.library.TitleState
import app.constellarr.tv.feature.library.movieState
import app.constellarr.tv.feature.library.movieStatus
import app.constellarr.tv.feature.library.patchMovieProgress
import app.constellarr.tv.feature.library.seriesState
import app.constellarr.tv.feature.library.seriesStatus
import java.util.Locale
import kotlin.math.floor

const val HOME_RECENT_LIMIT = 16

data class HomePermissions(
    val canReadLibrary: Boolean,
    val canReadDownloads: Boolean,
    val canReadMonitoring: Boolean,
) {
    val hasAnySection: Boolean
        get() = canReadLibrary || canReadDownloads || canReadMonitoring

    companion object {
        fun fromUser(user: AuthUser?): HomePermissions {
            val perms = user?.permissions.orEmpty()
            return HomePermissions(
                canReadLibrary = Permissions.LIBRARY_READ in perms,
                canReadDownloads = Permissions.DOWNLOADS_READ in perms,
                canReadMonitoring = Permissions.MONITORING_READ in perms,
            )
        }
    }
}

data class RecentLibraryCard(
    val key: String,
    val id: String,
    val title: String,
    val poster: String,
    val kind: MediaKind,
    val status: StatusModel?,
    val meta: String,
    val rating: Double?,
    val progress: Float?,
    val addedAt: String,
)

data class ActiveTransferItem(
    val key: String,
    val id: String,
    val protocol: String,
    val title: String,
    val poster: String?,
    val kind: MediaKind?,
    val status: StatusModel,
    val percent: Float,
    val bytesPerSecond: Long,
    val remainingSeconds: Double?,
    val addedAt: String,
)

sealed interface HomeSpotlight {
    data class Resume(val item: JellyfinHomeItem, val next: Boolean = false) : HomeSpotlight
    data class Explore(val card: ExploreCard, val rowTitle: String) : HomeSpotlight
    data class Recent(val card: RecentLibraryCard) : HomeSpotlight
}

data class HomeAlertBanner(
    val title: String,
    val message: String,
    val tone: StatusTone,
    val openDownloads: Boolean,
)

data class ProgressPatchResult(
    val state: HomeUiState,
    val needsDownloadsReload: Boolean,
)

data class HomeUiState(
    val jellyfinRows: JellyfinRows = JellyfinRows(),
    val jellyfinLoaded: Boolean = false,
    val jellyfinLoading: Boolean = false,
    val jellyfinError: String? = null,
    val movies: List<Movie> = emptyList(),
    val series: List<Series> = emptyList(),
    val liveMoviePercents: Map<String, Double> = emptyMap(),
    val libraryLoaded: Boolean = false,
    val libraryLoading: Boolean = false,
    val libraryError: String? = null,
    val downloads: List<DownloadJob> = emptyList(),
    val torrents: List<TorrentJob> = emptyList(),
    val policy: TransferPolicy? = null,
    val downloadsLoaded: Boolean = false,
    val downloadsLoading: Boolean = false,
    val downloadsError: String? = null,
    val exploreRow: ExploreRow? = null,
    val exploreLoaded: Boolean = false,
    val exploreLoading: Boolean = false,
    val exploreError: String? = null,
    val firingAlerts: List<OperationalAlert> = emptyList(),
    val alertsLoaded: Boolean = false,
    val alertsLoading: Boolean = false,
    val alertsError: String? = null,
) {
    val continueWatching: List<JellyfinHomeItem>
        get() = applyPosterFallbacks(jellyfinRows.continueWatching, movies, series)

    val nextUp: List<JellyfinHomeItem>
        get() = applyPosterFallbacks(jellyfinRows.nextUp, movies, series)

    val recentlyAdded: List<RecentLibraryCard>
        get() = buildRecentlyAdded(movies, series, liveMoviePercents, HOME_RECENT_LIMIT)

    val activeTransfers: List<ActiveTransferItem>
        get() = buildActiveTransfers(downloads, torrents, policy?.effective?.paused == true)

    val spotlight: HomeSpotlight?
        get() = pickHomeSpotlight(continueWatching, exploreRow, recentlyAdded, nextUp)

    fun hasAnyContent(): Boolean =
        continueWatching.isNotEmpty() ||
            nextUp.isNotEmpty() ||
            recentlyAdded.isNotEmpty() ||
            activeTransfers.isNotEmpty() ||
            (exploreRow != null && exploreRow.cards.isNotEmpty()) ||
            firingAlerts.isNotEmpty()

    fun isInitialLoading(permissions: HomePermissions): Boolean {
        if (hasAnyContent()) return false
        val anyPermittedLoading = (permissions.canReadLibrary && (jellyfinLoading || libraryLoading || exploreLoading)) ||
            (permissions.canReadDownloads && downloadsLoading) ||
            (permissions.canReadMonitoring && alertsLoading)
        val anyPermittedLoaded = (permissions.canReadLibrary && (jellyfinLoaded || libraryLoaded || exploreLoaded)) ||
            (permissions.canReadDownloads && downloadsLoaded) ||
            (permissions.canReadMonitoring && alertsLoaded)
        return anyPermittedLoading && !anyPermittedLoaded
    }

    fun firstError(permissions: HomePermissions): String? = listOfNotNull(
        if (permissions.canReadLibrary) libraryError else null,
        if (permissions.canReadLibrary) jellyfinError else null,
        if (permissions.canReadDownloads) downloadsError else null,
        if (permissions.canReadLibrary) exploreError else null,
        if (permissions.canReadMonitoring) alertsError else null,
    ).firstOrNull()

    fun isEmpty(permissions: HomePermissions): Boolean {
        if (hasAnyContent()) return false
        val anyLoading = (permissions.canReadLibrary && (jellyfinLoading || libraryLoading || exploreLoading)) ||
            (permissions.canReadDownloads && downloadsLoading) ||
            (permissions.canReadMonitoring && alertsLoading)
        if (anyLoading) return false
        return firstError(permissions) == null
    }
}

fun applyProgressToHomeState(state: HomeUiState, transfer: TransferProgress): ProgressPatchResult {
    val updatedPercents = patchMovieProgress(state.liveMoviePercents, state.movies, transfer)
    val topic = transfer.topic.lowercase(Locale.US)
    var needsReload = false
    var nextDownloads = state.downloads
    var nextTorrents = state.torrents

    when (topic) {
        "downloads", "usenet" -> {
            val patched = patchDownloadJobs(state.downloads, transfer)
            if (patched != null) {
                nextDownloads = patched
            } else {
                needsReload = true
            }
        }

        "torrents", "torrent" -> {
            val patched = patchTorrentJobs(state.torrents, transfer)
            if (patched != null) {
                nextTorrents = patched
            } else {
                needsReload = true
            }
        }

        else -> {
            val patchedDownloads = patchDownloadJobs(state.downloads, transfer)
            val patchedTorrents = patchTorrentJobs(state.torrents, transfer)
            if (patchedDownloads != null) {
                nextDownloads = patchedDownloads
            } else if (patchedTorrents != null) {
                nextTorrents = patchedTorrents
            } else {
                needsReload = true
            }
        }
    }

    return ProgressPatchResult(
        state = state.copy(
            downloads = nextDownloads,
            torrents = nextTorrents,
            liveMoviePercents = updatedPercents,
        ),
        needsDownloadsReload = needsReload,
    )
}

fun isExploreUnavailableError(error: Throwable): Boolean =
    error is ApiError && error.status == 503

fun jellyfinPlaybackTarget(item: JellyfinHomeItem): PlaybackTarget? {
    val libraryId = item.libraryId?.takeIf { it.isNotBlank() } ?: return null
    return when (item.mediaType) {
        "movie" -> PlaybackTarget.Movie(libraryId)
        else -> {
            val episodeId = item.episodeId?.takeIf { it.isNotBlank() } ?: return null
            PlaybackTarget.Episode(seriesId = libraryId, episodeId = episodeId)
        }
    }
}

fun jellyfinSeriesId(item: JellyfinHomeItem): String? {
    if (item.mediaType == "movie") return null
    return item.libraryId?.takeIf { it.isNotBlank() }
}

fun jellyfinCardDetail(item: JellyfinHomeItem): String? {
    if (item.mediaType == "movie") return null
    val code = formatEpisodeCode(item.season, item.episode).takeIf { it.isNotBlank() }
    val episodeTitle = item.episodeTitle?.takeIf { it.isNotBlank() }
    return listOfNotNull(code, episodeTitle).joinToString(" · ").takeIf { it.isNotBlank() }
}

fun jellyfinRemainingText(item: JellyfinHomeItem): String? {
    val minutes = item.minutesLeft ?: return null
    if (minutes <= 0) return null
    return "${formatDuration(minutes * 60.0)} left"
}

fun jellyfinWatchedPercent(item: JellyfinHomeItem): Float? {
    val value = item.progress ?: return null
    if (!value.isFinite() || value <= 0.0) return null
    return value.toFloat().coerceIn(0f, 100f)
}

fun applyPosterFallbacks(
    items: List<JellyfinHomeItem>,
    movies: List<Movie>,
    series: List<Series>,
): List<JellyfinHomeItem> {
    if (items.isEmpty()) return emptyList()
    val moviePosters = movies.associate { it.id to it.metadata.poster }
    val seriesPosters = series.associate { it.id to it.metadata.poster }
    return items.map { item ->
        if (item.image.isNotBlank() || item.libraryId.isNullOrBlank()) {
            item
        } else {
            val fallback = if (item.mediaType == "movie") {
                moviePosters[item.libraryId]
            } else {
                seriesPosters[item.libraryId]
            }
            if (!fallback.isNullOrBlank()) item.copy(image = fallback) else item
        }
    }
}

fun buildRecentlyAdded(
    movies: List<Movie>,
    series: List<Series>,
    liveMoviePercents: Map<String, Double> = emptyMap(),
    limit: Int = HOME_RECENT_LIMIT,
): List<RecentLibraryCard> {
    val movieCards = movies.map { movie ->
        val state = movieState(movie)
        val livePercent = movie.jobId?.let { liveMoviePercents[it] } ?: movie.progress
        RecentLibraryCard(
            key = "movie:${movie.id}",
            id = movie.id,
            title = movie.metadata.title.ifBlank { "Untitled" },
            poster = movie.metadata.poster,
            kind = MediaKind.Movie,
            status = if (state == TitleState.Downloaded) null else movieStatus(movie, livePercent),
            meta = if (movie.metadata.year > 0) movie.metadata.year.toString() else "Movie",
            rating = movie.metadata.rating?.takeIf { it > 0.0 },
            progress = if (movie.status == "downloading") livePercent?.toFloat() else null,
            addedAt = movie.addedAt,
        )
    }
    val seriesCards = series.map { show ->
        val state = seriesState(show)
        RecentLibraryCard(
            key = "tv:${show.id}",
            id = show.id,
            title = show.metadata.title.ifBlank { "Untitled" },
            poster = show.metadata.poster,
            kind = MediaKind.Tv,
            status = if (state == TitleState.Downloaded) null else seriesStatus(show),
            meta = if (show.metadata.year > 0) show.metadata.year.toString() else "Series",
            rating = show.metadata.rating?.takeIf { it > 0.0 },
            progress = null,
            addedAt = show.addedAt,
        )
    }
    return (movieCards + seriesCards)
        .sortedWith(
            Comparator<RecentLibraryCard> { a, b ->
                val left = parseIsoInstant(a.addedAt)?.toEpochMilli() ?: 0L
                val right = parseIsoInstant(b.addedAt)?.toEpochMilli() ?: 0L
                right.compareTo(left)
            }.thenBy { it.key },
        )
        .take(limit)
}

fun pickHomeSpotlight(
    continueWatching: List<JellyfinHomeItem>,
    exploreRow: ExploreRow?,
    recentlyAdded: List<RecentLibraryCard>,
    nextUp: List<JellyfinHomeItem> = emptyList(),
): HomeSpotlight? {
    continueWatching.firstOrNull()?.let { return HomeSpotlight.Resume(it) }
    nextUp.firstOrNull()?.let { return HomeSpotlight.Resume(it, next = true) }
    if (exploreRow != null && exploreRow.cards.isNotEmpty()) {
        val featured = exploreRow.cards.firstOrNull { it.backdrop.isNotBlank() } ?: exploreRow.cards.first()
        return HomeSpotlight.Explore(card = featured, rowTitle = exploreRow.title)
    }
    recentlyAdded.firstOrNull()?.let { return HomeSpotlight.Recent(it) }
    return null
}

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

fun formatJobLinkTitle(link: JobLink): String {
    if (link.mediaType == "music") {
        return if (!link.artist.isNullOrBlank()) "${link.artist} – ${link.title}" else link.title
    }
    val episodes = link.episodes
    if (link.mediaType == "movie" || episodes.isEmpty()) return link.title
    val epPart = if (episodes.size == 1) {
        formatEpisodeCode(episodes[0].season, episodes[0].episode)
    } else {
        "${episodes.size} episodes"
    }
    return "${link.title} · $epPart"
}

private fun mediaKindFromString(type: String?): MediaKind? = when (type) {
    "movie" -> MediaKind.Movie
    "tv" -> MediaKind.Tv
    "music" -> MediaKind.Music
    else -> null
}

private fun percentOf(done: Long, total: Long): Double =
    if (total > 0L) floor(((done.toDouble() / total.toDouble()) * 100.0).coerceIn(0.0, 100.0)) else 0.0

private fun sentenceCase(value: String): String =
    value.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }

private fun usenetActiveStatus(job: DownloadJob, percent: Double, held: Boolean): StatusModel? {
    if (held && (job.status == "queued" || job.status == "downloading")) {
        return StatusModel(label = "Held", tone = StatusTone.Neutral)
    }
    return when (job.status) {
        "queued" -> StatusModel.queued
        "downloading" -> StatusModel.downloading(percent)
        "paused" -> if (job.pauseReason == "manual") {
            StatusModel(label = "Paused by you", tone = StatusTone.Neutral)
        } else {
            StatusModel.paused
        }

        "verifying", "repairing", "extracting" -> StatusModel(
            label = sentenceCase(job.status),
            tone = StatusTone.Signal,
            live = true,
        )

        "completed" -> if (job.link?.import == "pending") StatusModel.importing else null
        else -> null
    }
}

private fun torrentActiveStatus(torrent: TorrentJob, percent: Double, held: Boolean): StatusModel? {
    val processing = torrent.processing?.state
    if (processing == "pending" || processing == "running") {
        return StatusModel(label = "Extracting", tone = StatusTone.Signal, live = true)
    }
    if (processing == "failed") return null
    if (held && (torrent.status == "queued" || torrent.status == "downloading")) {
        return StatusModel(label = "Held", tone = StatusTone.Neutral)
    }
    return when (torrent.status) {
        "queued" -> StatusModel.queued
        "metadata" -> StatusModel(label = "Finding metadata", tone = StatusTone.Signal, live = true)
        "checking" -> StatusModel(label = "Checking", tone = StatusTone.Signal, live = true)
        "downloading" -> StatusModel.downloading(percent)
        "paused" -> StatusModel.paused
        "seeding", "completed" -> if (torrent.link?.import == "pending") StatusModel.importing else null
        else -> null
    }
}

fun buildActiveTransfers(
    jobs: List<DownloadJob>,
    torrents: List<TorrentJob>,
    policyHeld: Boolean = false,
): List<ActiveTransferItem> {
    val items = ArrayList<ActiveTransferItem>()
    for (job in jobs) {
        val percent = if (job.bytesTotal > 0L) {
            percentOf(job.bytesDone, job.bytesTotal)
        } else {
            percentOf(job.segmentsDone.toLong(), job.segmentsTotal.toLong())
        }
        val status = usenetActiveStatus(job, percent, policyHeld) ?: continue
        val speed = if (job.status == "downloading" && !policyHeld) job.bytesPerSecond else 0L
        val leftBytes = (job.bytesTotal - job.bytesDone).coerceAtLeast(0L)
        val remaining = if (speed > 0L && leftBytes > 0L) leftBytes.toDouble() / speed.toDouble() else null
        items.add(
            ActiveTransferItem(
                key = "usenet:${job.id}",
                id = job.id,
                protocol = "usenet",
                title = job.link?.let(::formatJobLinkTitle) ?: job.title.ifBlank { "Usenet transfer" },
                poster = job.link?.poster,
                kind = mediaKindFromString(job.link?.mediaType),
                status = status,
                percent = if (status == StatusModel.importing) 100f else percent.toFloat(),
                bytesPerSecond = speed,
                remainingSeconds = remaining,
                addedAt = job.createdAt,
            ),
        )
    }
    for (torrent in torrents) {
        val percent = if (torrent.bytesTotal > 0L) {
            percentOf(torrent.bytesDone, torrent.bytesTotal)
        } else {
            percentOf(torrent.piecesDone.toLong(), torrent.piecesTotal.toLong())
        }
        val status = torrentActiveStatus(torrent, percent, policyHeld) ?: continue
        val moving = torrent.status == "downloading" && !policyHeld
        val fallbackTitle = torrent.title?.takeIf { it.isNotBlank() }
            ?: torrent.name.takeIf { it.isNotBlank() }
            ?: torrent.infoHash
        items.add(
            ActiveTransferItem(
                key = "torrent:${torrent.id}",
                id = torrent.id,
                protocol = "torrent",
                title = torrent.link?.let(::formatJobLinkTitle) ?: fallbackTitle,
                poster = torrent.link?.poster,
                kind = mediaKindFromString(torrent.link?.mediaType),
                status = status,
                percent = if (status == StatusModel.importing) 100f else percent.toFloat(),
                bytesPerSecond = if (moving) torrent.downloadRate else 0L,
                remainingSeconds = if (moving && torrent.etaSeconds > 0L) torrent.etaSeconds.toDouble() else null,
                addedAt = torrent.addedAt,
            ),
        )
    }
    return items.sortedWith(
        Comparator<ActiveTransferItem> { a, b ->
            val left = parseIsoInstant(a.addedAt)?.toEpochMilli() ?: 0L
            val right = parseIsoInstant(b.addedAt)?.toEpochMilli() ?: 0L
            left.compareTo(right)
        }.thenBy { it.key },
    )
}

private val ALERT_TITLES = mapOf(
    "filesystem_low_space" to "Low disk space",
    "provider_failures" to "Provider failures",
    "download_import_failures" to "Download and import failures",
    "job_stuck" to "Stuck downloads",
    "db_health" to "Database unreachable",
)

private val DOWNLOAD_ALERTS = setOf(
    "filesystem_low_space",
    "download_import_failures",
    "job_stuck",
)

fun buildAlertBanner(alerts: List<OperationalAlert>, canReadDownloads: Boolean): HomeAlertBanner? {
    if (alerts.isEmpty()) return null
    val severityRank = mapOf("critical" to 0, "warning" to 1, "info" to 2)
    val sorted = alerts.sortedBy { severityRank[it.severity.lowercase(Locale.US)] ?: 1 }
    val primary = sorted.first()
    val primaryTitle = ALERT_TITLES[primary.name]
        ?: sentenceCase(primary.name.replace('_', ' '))
    val title = if (sorted.size == 1) {
        primaryTitle
    } else {
        "$primaryTitle (+${sorted.size - 1} more)"
    }
    val openDownloads = canReadDownloads && sorted.any { it.name in DOWNLOAD_ALERTS }
    val baseMessage = primary.message?.trim().orEmpty()
    val message = if (openDownloads) {
        baseMessage.ifBlank { "Check active and failed transfers in Downloads." }
    } else {
        listOf(baseMessage, "Check System health in the web app.")
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }
    val tone = if (sorted.any { it.severity.equals("critical", ignoreCase = true) }) {
        StatusTone.Destructive
    } else {
        StatusTone.Signal
    }
    return HomeAlertBanner(
        title = title,
        message = message,
        tone = tone,
        openDownloads = openDownloads,
    )
}
