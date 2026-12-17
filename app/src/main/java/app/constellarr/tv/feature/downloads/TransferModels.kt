package app.constellarr.tv.feature.downloads

import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.DownloadStorage
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.JobLink
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TvTarget
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.core.ui.formatFailureReason
import app.constellarr.tv.core.ui.formatSpeed
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.floor
import kotlin.math.min

enum class TransferProtocol {
    Usenet,
    Torrent,
}

enum class TransferGroup {
    Active,
    Attention,
    Finished,
}

data class Transfer(
    val id: String,
    val protocol: TransferProtocol,
    val title: String,
    val release: String,
    val link: JobLink?,
    val status: StatusModel,
    val group: TransferGroup,
    val percent: Float?,
    val bytesDone: Long,
    val bytesTotal: Long,
    val bytesPerSecond: Long,
    val remainingSeconds: Double?,
    val error: String?,
    val addedAt: String,
    val finishedAt: String,
    val addedAtEpochMillis: Long = parseEpochMillis(addedAt),
    val finishedAtEpochMillis: Long = parseEpochMillis(finishedAt),
) {
    val key: String get() = "${protocol.name}:$id"
}

data class TransferQueue(
    val active: List<Transfer>,
    val attention: List<Transfer>,
    val finished: List<Transfer>,
)

data class ReleasePickerRequest(
    val libraryId: String,
    val label: String,
    val tvTarget: TvTarget? = null,
)

fun releasePickerRequestFor(link: JobLink?): ReleasePickerRequest? {
    if (link == null || link.libraryId.isBlank()) return null
    return when (link.mediaType) {
        "movie" -> ReleasePickerRequest(
            libraryId = link.libraryId,
            label = link.title.ifBlank { "Movie" },
            tvTarget = null,
        )
        "tv", "series" -> {
            val episodes = link.episodes
            val seasons = episodes.map { it.season }.distinct()
            val target = when {
                episodes.size == 1 -> TvTarget(season = episodes[0].season, episode = episodes[0].episode)
                seasons.size == 1 -> TvTarget(season = seasons[0], episode = 0)
                else -> TvTarget(season = -1, episode = 0)
            }
            val baseTitle = link.title.ifBlank { "Series" }
            val label = when {
                target.episode > 0 -> "$baseTitle · ${formatEpisodeCode(target.season, target.episode)}"
                target.season >= 0 -> "$baseTitle · ${if (target.season == 0) "Specials" else "Season ${target.season}"}"
                else -> baseTitle
            }
            ReleasePickerRequest(
                libraryId = link.libraryId,
                label = label,
                tvTarget = target,
            )
        }
        else -> null
    }
}

private val HELD_STATUS = StatusModel(label = "Held", tone = StatusTone.Neutral)
private val FINISHED_STATUS = StatusModel(label = "Finished", tone = StatusTone.Neutral)
private val SEEDING_STATUS = StatusModel(label = "Seeding", tone = StatusTone.Neutral)
private val CANCELLED_STATUS = StatusModel(label = "Cancelled", tone = StatusTone.Faint)
private val REPLACED_FAILED_STATUS = StatusModel(label = "Failed", tone = StatusTone.Faint)

private const val IMPORT_FAILED_MESSAGE = "The library could not import this download."

private fun stage(label: String, live: Boolean = false): StatusModel =
    if (live) StatusModel(label = label, tone = StatusTone.Signal, live = true)
    else StatusModel(label = label, tone = StatusTone.Neutral)

fun sentence(text: String): String = formatFailureReason(text)

fun linkLabel(link: JobLink): String {
    if (link.mediaType == "music") {
        return if (!link.artist.isNullOrBlank()) "${link.artist} – ${link.title}" else link.title
    }
    val episodes = link.episodes
    if (link.mediaType == "movie" || episodes.isEmpty()) return link.title
    val first = episodes.first()
    val last = episodes.last()
    if (episodes.size == 1) {
        return "${link.title} · ${formatEpisodeCode(first.season, first.episode)}"
    }
    val contiguous = first.season == last.season && (last.episode - first.episode) == (episodes.size - 1)
    val suffix = if (contiguous) {
        "${formatEpisodeCode(first.season, first.episode)}–E${last.episode.toString().padStart(2, '0')}"
    } else {
        "${episodes.size} episodes"
    }
    return "${link.title} · $suffix"
}

private data class FinishedStage(
    val status: StatusModel,
    val group: TransferGroup,
    val error: String? = null,
)

private fun finishedStage(link: JobLink?): FinishedStage = when (link?.import) {
    "pending" -> FinishedStage(status = StatusModel.importing, group = TransferGroup.Active)
    "failed" -> FinishedStage(
        status = StatusModel.failed(),
        group = TransferGroup.Attention,
        error = IMPORT_FAILED_MESSAGE,
    )
    else -> FinishedStage(status = FINISHED_STATUS, group = TransferGroup.Finished)
}

private fun percentOf(done: Long, total: Long): Float =
    if (total > 0L) min(100.0, floor((done.toDouble() / total.toDouble()) * 100.0)).coerceAtLeast(0.0).toFloat()
    else 0f

fun fromJob(job: DownloadJob, paused: Boolean): Transfer {
    val remaining = job.bytesTotal - job.bytesDone
    val remainingSeconds = if (job.status == "downloading" && job.bytesPerSecond > 0L && remaining > 0L) {
        remaining.toDouble() / job.bytesPerSecond.toDouble()
    } else {
        null
    }
    val error = job.error?.takeIf { it.isNotBlank() }?.let(::sentence)
    val percent = if (job.bytesTotal > 0L) {
        percentOf(job.bytesDone, job.bytesTotal)
    } else {
        percentOf(job.segmentsDone.toLong(), job.segmentsTotal.toLong())
    }
    val base = Transfer(
        id = job.id,
        protocol = TransferProtocol.Usenet,
        title = job.link?.let(::linkLabel) ?: job.title,
        release = job.title,
        link = job.link,
        status = StatusModel.queued,
        group = TransferGroup.Active,
        percent = percent,
        bytesDone = job.bytesDone,
        bytesTotal = job.bytesTotal,
        bytesPerSecond = job.bytesPerSecond,
        remainingSeconds = remainingSeconds,
        error = error,
        addedAt = job.createdAt,
        finishedAt = job.finishedAt ?: job.updatedAt,
    )

    if (paused && (job.status == "queued" || job.status == "downloading")) {
        return base.copy(status = HELD_STATUS, group = TransferGroup.Active, percent = percent)
    }
    return when (job.status) {
        "queued" -> base.copy(status = StatusModel.queued, group = TransferGroup.Active, percent = percent)
        "downloading" -> base.copy(
            status = StatusModel.downloading(percent.toDouble()),
            group = TransferGroup.Active,
            percent = percent,
        )
        "verifying", "repairing", "extracting" -> base.copy(
            status = stage(job.status.replaceFirstChar { it.titlecase(Locale.US) }, live = true),
            group = TransferGroup.Active,
            percent = percent,
        )
        "paused" -> base.copy(
            status = stage(if (job.pauseReason == "manual") "Paused by you" else "Paused"),
            group = TransferGroup.Active,
            percent = percent,
        )
        "cancelled" -> base.copy(status = CANCELLED_STATUS, group = TransferGroup.Finished, percent = null)
        "failed" -> if (job.replaced) {
            base.copy(status = REPLACED_FAILED_STATUS, group = TransferGroup.Finished, percent = null)
        } else {
            base.copy(status = StatusModel.failed(), group = TransferGroup.Attention, percent = null)
        }
        "completed" -> {
            val next = finishedStage(job.link)
            base.copy(
                status = next.status,
                group = next.group,
                error = next.error ?: error,
                percent = if (next.group == TransferGroup.Active) 100f else null,
            )
        }
        else -> base.copy(
            status = stage(job.status.ifBlank { "Queued" }.replaceFirstChar { it.titlecase(Locale.US) }),
            group = TransferGroup.Active,
            percent = percent,
        )
    }
}

fun fromTorrent(job: TorrentJob, paused: Boolean): Transfer {
    val name = job.title?.takeIf { it.isNotBlank() }
        ?: job.name.takeIf { it.isNotBlank() }
        ?: job.infoHash
    val processing = job.processing?.state
    val error = when {
        processing == "failed" -> sentence(
            job.processing.error?.takeIf { it.isNotBlank() } ?: "The download could not be prepared for import.",
        )
        !job.error.isNullOrBlank() -> sentence(job.error)
        else -> null
    }
    val percent = when {
        job.status == "completed" || job.status == "seeding" -> 100f
        job.bytesTotal > 0L -> percentOf(job.bytesDone, job.bytesTotal)
        else -> percentOf(job.piecesDone.toLong(), job.piecesTotal.toLong())
    }
    val base = Transfer(
        id = job.id,
        protocol = TransferProtocol.Torrent,
        title = job.link?.let(::linkLabel) ?: name,
        release = job.name.ifBlank { name },
        link = job.link,
        status = StatusModel.queued,
        group = TransferGroup.Active,
        percent = percent,
        bytesDone = job.bytesDone,
        bytesTotal = job.bytesTotal,
        bytesPerSecond = job.downloadRate,
        remainingSeconds = if (job.status == "downloading" && job.etaSeconds > 0L) job.etaSeconds.toDouble() else null,
        error = error,
        addedAt = job.addedAt,
        finishedAt = job.completedAt ?: job.updatedAt,
    )

    if (processing == "pending" || processing == "running") {
        return base.copy(status = stage("Extracting", live = true), group = TransferGroup.Active, percent = percent)
    }
    if (processing == "failed") {
        return base.copy(status = StatusModel.failed(), group = TransferGroup.Attention, percent = null)
    }
    if (paused && (job.status == "queued" || job.status == "downloading")) {
        return base.copy(status = HELD_STATUS, group = TransferGroup.Active, percent = percent)
    }
    return when (job.status) {
        "queued" -> base.copy(status = StatusModel.queued, group = TransferGroup.Active, percent = percent)
        "metadata" -> base.copy(status = stage("Finding metadata", live = true), group = TransferGroup.Active, percent = percent)
        "checking" -> base.copy(status = stage("Checking", live = true), group = TransferGroup.Active, percent = percent)
        "downloading" -> base.copy(
            status = StatusModel.downloading(percent.toDouble()),
            group = TransferGroup.Active,
            percent = percent,
        )
        "paused" -> base.copy(status = stage("Paused"), group = TransferGroup.Active, percent = percent)
        "seeding" -> {
            val next = finishedStage(job.link)
            if (next.group == TransferGroup.Finished) {
                base.copy(status = SEEDING_STATUS, group = TransferGroup.Active, percent = percent)
            } else {
                base.copy(
                    status = next.status,
                    group = next.group,
                    error = next.error ?: error,
                    percent = if (next.group == TransferGroup.Active) 100f else null,
                )
            }
        }
        "cancelled" -> base.copy(status = CANCELLED_STATUS, group = TransferGroup.Finished, percent = null)
        "failed" -> base.copy(status = StatusModel.failed(), group = TransferGroup.Attention, percent = null)
        "completed" -> {
            val next = finishedStage(job.link)
            base.copy(
                status = next.status,
                group = next.group,
                error = next.error ?: error,
                percent = if (next.group == TransferGroup.Active) 100f else null,
            )
        }
        else -> base.copy(
            status = stage(job.status.ifBlank { "Queued" }.replaceFirstChar { it.titlecase(Locale.US) }),
            group = TransferGroup.Active,
            percent = percent,
        )
    }
}

private fun parseEpochMillis(iso: String): Long {
    val trimmed = iso.trim()
    if (trimmed.isEmpty()) return 0L
    return try {
        when {
            trimmed.endsWith("Z", ignoreCase = true) -> Instant.parse(trimmed).toEpochMilli()
            trimmed.indexOf('+', startIndex = 10) >= 0 || trimmed.indexOf('-', startIndex = 10) >= 0 ->
                OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
            else -> LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli()
        }
    } catch (_: Exception) {
        try {
            Instant.parse(trimmed).toEpochMilli()
        } catch (_: Exception) {
            try {
                OffsetDateTime.parse(trimmed).toInstant().toEpochMilli()
            } catch (_: Exception) {
                try {
                    LocalDateTime.parse(trimmed).toInstant(ZoneOffset.UTC).toEpochMilli()
                } catch (_: Exception) {
                    0L
                }
            }
        }
    }
}

// Active queue stays in added order so rows do not jump on pause/resume; failures and history show latest first.
fun buildQueue(
    jobs: List<DownloadJob> = emptyList(),
    torrents: List<TorrentJob> = emptyList(),
    paused: Boolean = false,
): TransferQueue {
    val active = ArrayList<Transfer>()
    val attention = ArrayList<Transfer>()
    val finished = ArrayList<Transfer>()
    for (job in jobs) {
        val transfer = fromJob(job, paused)
        when (transfer.group) {
            TransferGroup.Active -> active.add(transfer)
            TransferGroup.Attention -> attention.add(transfer)
            TransferGroup.Finished -> finished.add(transfer)
        }
    }
    for (torrent in torrents) {
        val transfer = fromTorrent(torrent, paused)
        when (transfer.group) {
            TransferGroup.Active -> active.add(transfer)
            TransferGroup.Attention -> attention.add(transfer)
            TransferGroup.Finished -> finished.add(transfer)
        }
    }
    val activeComparator = compareBy<Transfer>({ it.addedAtEpochMillis }, { it.id })
    val latestComparator = compareByDescending<Transfer> { it.finishedAtEpochMillis }.thenBy { it.id }
    active.sortWith(activeComparator)
    attention.sortWith(latestComparator)
    finished.sortWith(latestComparator)
    return TransferQueue(
        active = active,
        attention = attention,
        finished = if (finished.size > DownloadsApi.HISTORY_LIMIT) finished.subList(0, DownloadsApi.HISTORY_LIMIT).toList() else finished,
    )
}

fun liveFigures(transfer: Transfer): String {
    if (transfer.bytesPerSecond <= 0L || transfer.group != TransferGroup.Active) return ""
    val left = transfer.remainingSeconds?.let { " · ${formatDuration(it)} left" }.orEmpty()
    return "${formatSpeed(transfer.bytesPerSecond.toDouble())}$left"
}

fun storageLine(storage: DownloadStorage): String {
    val reserve = if (storage.reserveBytes > 0L) " · keeps ${formatBytes(storage.reserveBytes)} clear" else ""
    return "${formatBytes(storage.freeBytes)} free of ${formatBytes(storage.totalBytes)}$reserve"
}
