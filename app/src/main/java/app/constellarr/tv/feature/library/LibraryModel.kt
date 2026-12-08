package app.constellarr.tv.feature.library

import app.constellarr.tv.core.api.ApiError
import app.constellarr.tv.core.api.AutoSearchResult
import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.IndexerFailure
import app.constellarr.tv.core.api.MediaFile
import app.constellarr.tv.core.api.Movie
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.api.TransferProgress
import app.constellarr.tv.core.ui.MediaKind
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatRelativeOrDate
import app.constellarr.tv.core.ui.parseIsoInstant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.floor

enum class TitleState {
    Downloaded,
    Upgrade,
    Missing,
    Soon,
    Downloading,
    Importing,
    Paused,
    Failed,
    Unmonitored,
}

enum class LibraryTab(val label: String) {
    Movies("Movies"),
    Series("TV Series"),
}

enum class LibraryStatusFilter(val label: String) {
    All("All"),
    Downloaded("Downloaded"),
    Missing("Missing"),
    Downloading("Downloading"),
    Unmonitored("Unmonitored"),
}

enum class LibrarySort(val label: String) {
    RecentlyAdded("Recently added"),
    Title("Title"),
    Year("Year"),
    Rating("Rating"),
    ;

    fun next(): LibrarySort = entries[(ordinal + 1) % entries.size]
}

enum class AutoSearchKind {
    Movie,
    Episode,
    Season,
    Series,
}

data class LibraryCardItem(
    val id: String,
    val title: String,
    val year: Int,
    val poster: String,
    val kind: MediaKind,
    val state: TitleState,
    val status: StatusModel,
    val addedAt: String,
    val rating: Double?,
    val jobId: String? = null,
    val progress: Double? = null,
)

data class SeasonGroup(
    val season: Int,
    val episodes: List<Episode>,
)

data class AutoSearchSummary(
    val tone: StatusTone,
    val title: String,
    val message: String,
    val warning: String?,
)

private val RUNNING_STATES = mapOf(
    "queued" to TitleState.Downloading,
    "downloading" to TitleState.Downloading,
    "importing" to TitleState.Importing,
    "paused" to TitleState.Paused,
    "failed" to TitleState.Failed,
    "import-failed" to TitleState.Failed,
)

private val SEASON_PRIORITY = listOf(
    TitleState.Downloading,
    TitleState.Importing,
    TitleState.Paused,
    TitleState.Failed,
    TitleState.Missing,
    TitleState.Upgrade,
    TitleState.Soon,
    TitleState.Downloaded,
    TitleState.Unmonitored,
)

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
private val NUMERIC_DATE_REGEX = Regex("""^(\d{4})(?:[-/](\d{2})(?:[-/](\d{2})(?:T.*)?)?)?$""")
private val DAY_FIRST_DATE_REGEX = Regex("""^(\d{1,2}) ([A-Za-z]{3}) (\d{4})$""")
private val MONTH_FIRST_DATE_REGEX = Regex("""^([A-Za-z]{3}) (\d{1,2}), (\d{4})$""")

fun usableFiles(files: List<MediaFile>): List<MediaFile> = files.filter { !it.missing }

fun bestFile(files: List<MediaFile>): MediaFile? = usableFiles(files).maxByOrNull { it.score }

fun releaseDay(value: String?): String? {
    val text = value?.trim().orEmpty()
    if (text.isEmpty()) return null
    val numeric = NUMERIC_DATE_REGEX.matchEntire(text)
    val dayFirst = if (numeric == null) DAY_FIRST_DATE_REGEX.matchEntire(text) else null
    val monthFirst = if (numeric == null && dayFirst == null) MONTH_FIRST_DATE_REGEX.matchEntire(text) else null

    val candidate = when {
        numeric != null -> listOf(numeric.groupValues[1], numeric.groupValues[2], numeric.groupValues[3])
            .filter { it.isNotEmpty() }
            .joinToString("-")

        dayFirst != null -> namedIsoDate(dayFirst.groupValues[3], dayFirst.groupValues[2], dayFirst.groupValues[1])
        monthFirst != null -> namedIsoDate(monthFirst.groupValues[3], monthFirst.groupValues[1], monthFirst.groupValues[2])
        else -> null
    } ?: return null

    return if (parseIsoInstant(candidate) != null) candidate else null
}

private fun namedIsoDate(year: String, monthName: String, day: String): String? {
    val idx = MONTHS.indexOf(monthName.lowercase(Locale.US))
    if (idx < 0) return null
    val month = (idx + 1).toString().padStart(2, '0')
    val paddedDay = day.padStart(2, '0')
    return "$year-$month-$paddedDay"
}

fun upcomingDay(
    day: String?,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String? {
    val instant = parseIsoInstant(day, zoneId) ?: return null
    val startOfToday = today.atStartOfDay(zoneId).toInstant()
    return if (!instant.isBefore(startOfToday)) day else null
}

fun movieState(movie: Movie): TitleState {
    RUNNING_STATES[movie.status]?.let { return it }
    when (movie.status) {
        "available" -> return if (movie.monitored) TitleState.Downloaded else TitleState.Unmonitored
        "cutoff-unmet" -> return TitleState.Upgrade
        "wanted" -> return TitleState.Missing
        "missing" -> return TitleState.Soon
        "unmonitored" -> return TitleState.Unmonitored
    }
    if (!movie.monitored) return TitleState.Unmonitored
    return if (bestFile(movie.files) != null) TitleState.Downloaded else TitleState.Missing
}

fun seriesState(series: Series): TitleState {
    RUNNING_STATES[series.status]?.let { return it }
    if (!series.monitored) return TitleState.Unmonitored
    val hasMissing = if (series.episodes.isNotEmpty()) {
        series.episodes.any { episodeState(it) == TitleState.Missing }
    } else {
        val missingCount = series.missing ?: if (series.downloaded < series.total) series.wanted else 0
        missingCount > 0
    }
    if (hasMissing) return TitleState.Missing
    if (series.wanted > 0 || series.status == "cutoff-unmet") return TitleState.Upgrade
    return if (series.downloaded > 0) TitleState.Downloaded else TitleState.Soon
}

fun episodeState(episode: Episode): TitleState {
    RUNNING_STATES[episode.status]?.let { return it }
    when (episode.status) {
        "available" -> return TitleState.Downloaded
        "cutoff-unmet" -> return TitleState.Upgrade
        "unmonitored" -> return TitleState.Unmonitored
        "wanted" -> return TitleState.Missing
        "missing" -> return TitleState.Soon
    }
    if (bestFile(episode.files) != null) return TitleState.Downloaded
    return if (episode.monitored) TitleState.Missing else TitleState.Unmonitored
}

fun seasonState(episodes: List<Episode>): TitleState {
    val states = episodes.mapTo(HashSet()) { episodeState(it) }
    return SEASON_PRIORITY.firstOrNull { it in states } ?: TitleState.Soon
}

fun statusFor(
    state: TitleState,
    progress: Double? = null,
    releaseDate: String? = null,
    error: String? = null,
): StatusModel = when (state) {
    TitleState.Downloaded -> StatusModel.downloaded
    TitleState.Upgrade -> StatusModel.upgradeWanted
    TitleState.Missing -> StatusModel.missing
    TitleState.Soon -> StatusModel.comingSoon(releaseDate)
    TitleState.Downloading -> StatusModel.downloading(progress)
    TitleState.Importing -> StatusModel.importing
    TitleState.Paused -> StatusModel.paused
    TitleState.Failed -> StatusModel.failed(error)
    TitleState.Unmonitored -> StatusModel.unmonitored
}

fun movieStatus(movie: Movie, livePercent: Double? = null): StatusModel {
    val percent = if (movie.status == "downloading") livePercent ?: movie.progress else movie.progress
    return statusFor(
        state = movieState(movie),
        progress = percent,
        releaseDate = upcomingDay(releaseDay(movie.metadata.released)),
        error = movie.error,
    )
}

fun seriesStatus(series: Series): StatusModel = statusFor(
    state = seriesState(series),
    error = series.error,
)

fun episodeStatus(episode: Episode): StatusModel = statusFor(
    state = episodeState(episode),
    releaseDate = upcomingDay(episode.airDate),
    error = episode.error,
)

fun Movie.toLibraryCard(livePercent: Double? = null): LibraryCardItem {
    val effectivePercent = if (status == "downloading") livePercent ?: progress else progress
    return LibraryCardItem(
        id = id,
        title = metadata.title.ifBlank { "Untitled" },
        year = metadata.year,
        poster = metadata.poster,
        kind = MediaKind.Movie,
        state = movieState(this),
        status = movieStatus(this, livePercent),
        addedAt = addedAt,
        rating = metadata.rating?.takeIf { it > 0.0 },
        jobId = if (status == "downloading") jobId else null,
        progress = if (status == "downloading") effectivePercent else null,
    )
}

fun Series.toLibraryCard(): LibraryCardItem = LibraryCardItem(
    id = id,
    title = metadata.title.ifBlank { "Untitled" },
    year = metadata.year,
    poster = metadata.poster,
    kind = MediaKind.Tv,
    state = seriesState(this),
    status = seriesStatus(this),
    addedAt = addedAt,
    rating = metadata.rating?.takeIf { it > 0.0 },
)

fun matchesFilter(state: TitleState, filter: LibraryStatusFilter): Boolean = when (filter) {
    LibraryStatusFilter.All -> true
    LibraryStatusFilter.Downloaded -> state == TitleState.Downloaded || state == TitleState.Upgrade
    LibraryStatusFilter.Missing -> state == TitleState.Missing || state == TitleState.Failed
    LibraryStatusFilter.Downloading -> state == TitleState.Downloading || state == TitleState.Importing || state == TitleState.Paused
    LibraryStatusFilter.Unmonitored -> state == TitleState.Unmonitored
}

fun countByFilter(items: List<LibraryCardItem>): Map<LibraryStatusFilter, Int> =
    LibraryStatusFilter.entries.associateWith { filter ->
        if (filter == LibraryStatusFilter.All) items.size else items.count { matchesFilter(it.state, filter) }
    }

fun filterAndSortLibrary(
    items: List<LibraryCardItem>,
    filter: LibraryStatusFilter,
    sort: LibrarySort,
): List<LibraryCardItem> {
    val filtered = items.filter { matchesFilter(it.state, filter) }
    val titleComparator = Comparator<LibraryCardItem> { a, b ->
        a.title.compareTo(b.title, ignoreCase = true)
    }
    return when (sort) {
        LibrarySort.Title -> filtered.sortedWith(titleComparator)
        LibrarySort.RecentlyAdded -> filtered.sortedWith(
            Comparator<LibraryCardItem> { a, b ->
                val left = parseIsoInstant(a.addedAt)?.toEpochMilli()
                val right = parseIsoInstant(b.addedAt)?.toEpochMilli()
                compareNullableDescending(left, right)
            }.thenComparing(titleComparator),
        )

        LibrarySort.Year -> filtered.sortedWith(
            Comparator<LibraryCardItem> { a, b ->
                val left = a.year.takeIf { it > 0 }
                val right = b.year.takeIf { it > 0 }
                compareNullableDescending(left, right)
            }.thenComparing(titleComparator),
        )

        LibrarySort.Rating -> filtered.sortedWith(
            Comparator<LibraryCardItem> { a, b ->
                val left = a.rating?.takeIf { it > 0.0 }
                val right = b.rating?.takeIf { it > 0.0 }
                compareNullableDescending(left, right)
            }.thenComparing(titleComparator),
        )
    }
}

private fun <T : Comparable<T>> compareNullableDescending(left: T?, right: T?): Int = when {
    left == null && right == null -> 0
    left == null -> 1
    right == null -> -1
    else -> right.compareTo(left)
}

fun patchMovieProgress(
    current: Map<String, Double>,
    movies: List<Movie>,
    transfer: TransferProgress,
): Map<String, Double> {
    if (transfer.id.isBlank() || !transfer.percent.isFinite()) return current
    val whole = floor(transfer.percent.coerceIn(0.0, 100.0))
    if (current[transfer.id] == whole) return current
    val matchesMovie = movies.any { it.jobId == transfer.id && it.status == "downloading" }
    if (!matchesMovie) return current
    return current + (transfer.id to whole)
}

fun seasonLabel(season: Int): String = if (season == 0) "Specials" else "Season $season"

// Regular seasons in ascending order with Specials (0) last.
fun groupSeasons(episodes: List<Episode>): List<SeasonGroup> = episodes
    .groupBy { it.season }
    .entries
    .sortedWith { (a, _), (b, _) ->
        when {
            a == b -> 0
            a == 0 -> 1
            b == 0 -> -1
            else -> a.compareTo(b)
        }
    }
    .map { (season, list) ->
        SeasonGroup(
            season = season,
            episodes = list.sortedBy { it.number },
        )
    }

// Prefers the first playable regular episode in season/episode order, falling back to specials.
fun pickNextPlayableEpisode(episodes: List<Episode>): Episode? {
    val grouped = groupSeasons(episodes)
    val regularPlayable = grouped
        .filter { it.season > 0 }
        .asSequence()
        .flatMap { it.episodes.asSequence() }
        .firstOrNull { usableFiles(it.files).isNotEmpty() }
    if (regularPlayable != null) return regularPlayable
    return grouped
        .filter { it.season == 0 }
        .asSequence()
        .flatMap { it.episodes.asSequence() }
        .firstOrNull { usableFiles(it.files).isNotEmpty() }
}

fun fileName(path: String): String =
    path.substringAfterLast('/').substringAfterLast('\\').ifBlank { path }

fun removalMessage(
    title: String,
    files: List<MediaFile>,
    deleteFiles: Boolean,
    companions: String = "their subtitles",
): String {
    val kept = "$title leaves the library and is no longer searched for. Running downloads are left alone."
    if (!deleteFiles) return "$kept Its files stay on disk."
    val unique = LinkedHashMap<String, MediaFile>()
    for (file in files) {
        unique.putIfAbsent("${file.rootId}:${file.path}", file)
    }
    val totalSize = formatBytes(unique.values.sumOf { it.size })
    val fileCountLabel = if (unique.size == 1) "Its file" else "Its ${unique.size} files"
    return "$kept $fileCountLabel ($totalSize) and $companions move to the .recycle folder inside the library folder."
}

fun autoSearchWarning(what: String, kind: AutoSearchKind, hasFiles: Boolean): String = when (kind) {
    AutoSearchKind.Movie -> if (hasFiles) {
        "Constellarr will search your indexers for $what and immediately start downloading the best upgrade that fits the quality profile, which may replace its existing file."
    } else {
        "Constellarr will search your indexers for $what and immediately start downloading the best release that fits the quality profile."
    }

    AutoSearchKind.Episode -> if (hasFiles) {
        "Automatic search only considers monitored, aired episodes. Constellarr will search your indexers for $what if it is monitored and has aired, and immediately start downloading the best upgrade that fits the quality profile, which may replace its existing file; a matching season pack or multi-episode release may also replace other episode files."
    } else {
        "Automatic search only considers monitored, aired episodes. Constellarr will search your indexers for $what if it is monitored and has aired, and immediately start downloading the best release that fits the quality profile; a matching season pack or multi-episode release may also replace other episode files."
    }

    AutoSearchKind.Season, AutoSearchKind.Series -> if (hasFiles) {
        "Constellarr will search your indexers for monitored, aired episodes of $what that need a download or upgrade and immediately start downloading the best matching releases, which may replace existing episode files."
    } else {
        "Constellarr will search your indexers for monitored, aired episodes of $what and immediately start downloading the best matching releases."
    }
}

fun movieMonitorConfirmMessage(movie: Movie, nextMonitored: Boolean): String {
    val name = movie.metadata.title.ifBlank { "This movie" }
    return if (nextMonitored) {
        if (movie.autoDownload) {
            "$name will be searched for whenever a matching release or an upgrade appears. Constellarr may then queue a download automatically, without asking again."
        } else {
            "$name will be marked as monitored so Constellarr tracks its availability and quality."
        }
    } else {
        "$name will no longer be monitored or automatically searched for upgrades. Existing files stay on disk."
    }
}

fun seriesMonitorConfirmMessage(series: Series, nextMonitored: Boolean): String {
    val name = series.metadata.title.ifBlank { "This series" }
    return if (nextMonitored) {
        "$name and its monitored episodes: aired episodes without a file, or below the quality cutoff, will be searched for. Constellarr may then queue a download automatically, without asking again."
    } else {
        "$name will no longer be monitored or automatically searched for missing episodes. Existing files stay on disk."
    }
}

fun seriesRefreshConfirmMessage(series: Series): String {
    val name = series.metadata.title.ifBlank { "This series" }
    if (!series.monitored || !series.autoDownload) {
        return "Constellarr will refresh metadata and episode listings for $name from your metadata provider."
    }
    val listed = if (series.monitorMode == "none" || series.monitorMode == "existing") {
        ""
    } else {
        val scope = if (series.monitorMode == "future") "that air today" else "that have already aired"
        "Episodes listed since the last refresh $scope will be monitored and searched for. "
    }
    return "${listed}A refresh can also change air dates, and monitored episodes that have then aired without a file will be searched for. Constellarr may then queue a download automatically, without asking again."
}

fun indexerFailureWarning(failures: List<IndexerFailure>): String? {
    if (failures.isEmpty()) return null
    val details = failures.joinToString("; ") { failure ->
        val retryNote = failure.until?.takeIf { it.isNotBlank() }?.let { ", tried again ${formatRelativeOrDate(it)}" }.orEmpty()
        "${failure.indexer}: ${failure.error}$retryNote"
    }
    return "Not every indexer answered, so results may be missing. $details."
}

fun describeAutoSearchResult(result: AutoSearchResult): AutoSearchSummary {
    val warning = indexerFailureWarning(result.failures)
    val reason = result.reason?.trim()?.takeIf { it.isNotEmpty() }
    if (result.grabbed > 0) {
        val titles = result.jobs.mapNotNull { it.title.takeIf(String::isNotBlank) }
        val base = if (result.grabbed == 1) {
            titles.firstOrNull()?.let { "$it is now queued to download." } ?: "Queued 1 download."
        } else {
            val suffix = when {
                titles.isEmpty() -> ""
                titles.size <= 3 -> ": ${titles.joinToString(", ")}"
                else -> ": ${titles.take(3).joinToString(", ")} and ${titles.size - 3} more"
            }
            "Queued ${result.grabbed} downloads$suffix."
        }
        return AutoSearchSummary(
            tone = StatusTone.Success,
            title = if (result.grabbed == 1) "Download started" else "Downloads started",
            message = if (reason != null) "$base $reason" else base,
            warning = warning,
        )
    }
    val checked = if (result.considered > 0) {
        "Considered ${result.considered} ${if (result.considered == 1) "release" else "releases"}."
    } else {
        ""
    }
    val detail = reason ?: if (result.considered > 0) "None fits the quality profile." else "No releases were found."
    return AutoSearchSummary(
        tone = StatusTone.Info,
        title = "No release grabbed",
        message = listOf(checked, detail).filter { it.isNotBlank() }.joinToString(" "),
        warning = warning,
    )
}

fun describeApiError(error: Throwable): String = when (error) {
    is ApiError -> error.message.ifBlank { "The server answered ${error.status}." }
    else -> error.message?.takeIf { it.isNotBlank() } ?: "Something went wrong."
}
