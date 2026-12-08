package app.constellarr.tv.feature.downloads

import app.constellarr.tv.core.api.ApiClient
import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.DownloadStorage
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.JobLink
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.ui.StatusModel
import app.constellarr.tv.core.ui.StatusTone
import app.constellarr.tv.core.ui.formatBytes
import app.constellarr.tv.core.ui.formatDuration
import app.constellarr.tv.core.ui.formatEpisodeCode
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

enum class TransferAction {
    Pause,
    Resume,
    Retry,
    Reimport,
    Cancel,
    Dismiss,
    Remove,
    Delete,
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
    val actions: List<TransferAction>,
) {
    val key: String get() = "${protocol.name}:$id"
}

data class TransferQueue(
    val active: List<Transfer>,
    val attention: List<Transfer>,
    val finished: List<Transfer>,
)

data class TransferConfirmation(
    val title: String,
    val message: String,
    val confirmLabel: String,
    val destructive: Boolean = false,
)

private val HELD_STATUS = StatusModel(label = "Held", tone = StatusTone.Neutral)
private val FINISHED_STATUS = StatusModel(label = "Finished", tone = StatusTone.Neutral)
private val SEEDING_STATUS = StatusModel(label = "Seeding", tone = StatusTone.Neutral)
private val CANCELLED_STATUS = StatusModel(label = "Cancelled", tone = StatusTone.Faint)
private val REPLACED_FAILED_STATUS = StatusModel(label = "Failed", tone = StatusTone.Faint)

private const val IMPORT_FAILED_MESSAGE = "The library could not import this download."
private const val KEPT_NOTICE =
    "What has downloaded so far is kept for at least a day; a Retry within that time picks up where it stopped, and one after it starts over."

private val RETRY_SUFFIX_REGEX = Regex("; retry the download$", RegexOption.IGNORE_CASE)

private fun stage(label: String, live: Boolean = false): StatusModel =
    if (live) StatusModel(label = label, tone = StatusTone.Signal, live = true)
    else StatusModel(label = label, tone = StatusTone.Neutral)

fun sentence(text: String): String {
    val trimmed = text.trim().replace(RETRY_SUFFIX_REGEX, "")
    if (trimmed.isEmpty()) return ""
    return trimmed.replaceFirstChar { ch ->
        if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
    }
}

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

fun jobActions(job: DownloadJob): List<TransferAction> {
    val live = job.status != "completed" && job.status != "failed" && job.status != "cancelled"
    val failed = job.status == "failed" && !job.replaced
    return buildList {
        if (job.status == "paused") add(TransferAction.Resume)
        if (live && job.status != "paused") add(TransferAction.Pause)
        if (failed || job.status == "cancelled") add(TransferAction.Retry)
        if (live) add(TransferAction.Cancel)
        if (failed) add(TransferAction.Dismiss)
    }
}

fun torrentActions(job: TorrentJob): List<TransferAction> {
    val extracting = job.processing?.state == "pending" || job.processing?.state == "running"
    val done = (job.status == "completed" || job.status == "failed" || job.status == "cancelled") && !extracting
    val importFailed = job.processing?.state == "failed"
    val reimport = importFailed && job.status == "seeding"
    val stopped = job.status == "failed" || job.status == "cancelled" || (importFailed && !reimport)
    return buildList {
        if (job.status == "paused") add(TransferAction.Resume)
        if (!done && job.status != "paused") add(TransferAction.Pause)
        if (stopped) add(TransferAction.Retry)
        if (reimport) add(TransferAction.Reimport)
        if (!done && job.status != "seeding") add(TransferAction.Cancel)
        if (done || job.status == "seeding") {
            add(TransferAction.Remove)
            add(TransferAction.Delete)
        }
    }
}

private data class FinishedStage(
    val status: StatusModel,
    val group: TransferGroup,
    val error: String? = null,
)

private fun finishedStage(link: JobLink?): FinishedStage = when (link?.import) {
    "pending" -> FinishedStage(status = StatusModel.importing, group = TransferGroup.Active)
    "failed" -> FinishedStage(
        status = StatusModel.failed(IMPORT_FAILED_MESSAGE),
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
        actions = jobActions(job),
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
            base.copy(status = StatusModel.failed(error), group = TransferGroup.Attention, percent = null)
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
        actions = torrentActions(job),
    )

    if (processing == "pending" || processing == "running") {
        return base.copy(status = stage("Extracting", live = true), group = TransferGroup.Active, percent = percent)
    }
    if (processing == "failed") {
        return base.copy(status = StatusModel.failed(error), group = TransferGroup.Attention, percent = null)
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
        "failed" -> base.copy(status = StatusModel.failed(error), group = TransferGroup.Attention, percent = null)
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

// Active queue stays in added order so rows do not jump on pause/resume; failures and history show latest first.
fun buildQueue(
    jobs: List<DownloadJob> = emptyList(),
    torrents: List<TorrentJob> = emptyList(),
    paused: Boolean = false,
): TransferQueue {
    val all = jobs.map { fromJob(it, paused) } + torrents.map { fromTorrent(it, paused) }
    val activeComparator = compareBy<Transfer>({ parseEpochMillis(it.addedAt) }, { it.id })
    val latestComparator = compareByDescending<Transfer> { parseEpochMillis(it.finishedAt) }.thenBy { it.id }
    return TransferQueue(
        active = all.filter { it.group == TransferGroup.Active }.sortedWith(activeComparator),
        attention = all.filter { it.group == TransferGroup.Attention }.sortedWith(latestComparator),
        finished = all.filter { it.group == TransferGroup.Finished }.sortedWith(latestComparator).take(DownloadsApi.HISTORY_LIMIT),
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

fun transferActionLabel(action: TransferAction): String = when (action) {
    TransferAction.Pause -> "Pause"
    TransferAction.Resume -> "Resume"
    TransferAction.Retry -> "Retry"
    TransferAction.Reimport -> "Retry import"
    TransferAction.Cancel -> "Cancel download"
    TransferAction.Dismiss -> "Dismiss failure"
    TransferAction.Remove -> "Remove from list"
    TransferAction.Delete -> "Remove and delete files"
}

fun transferActionConfirmation(transfer: Transfer, action: TransferAction): TransferConfirmation? {
    val title = transfer.title
    val usenet = transfer.protocol == TransferProtocol.Usenet
    val seeding = if (transfer.status.label == "Seeding") " and stops seeding" else ""
    return when (action) {
        TransferAction.Pause, TransferAction.Resume -> null
        TransferAction.Retry -> TransferConfirmation(
            title = "Download again?",
            message = if (usenet) {
                "$title goes back into the queue. It picks up where it stopped while its partial download is still kept, and starts over otherwise."
            } else {
                "$title goes back into the queue and picks up where it stopped."
            },
            confirmLabel = "Retry",
            destructive = false,
        )
        TransferAction.Reimport -> TransferConfirmation(
            title = "Retry the import?",
            message = "$title keeps seeding while its downloaded files are prepared for the library again. Nothing downloads again.",
            confirmLabel = "Retry import",
            destructive = false,
        )
        TransferAction.Cancel -> TransferConfirmation(
            title = "Cancel this download?",
            message = if (usenet) {
                "$title stops. $KEPT_NOTICE"
            } else {
                "$title stops and stays in the list. Downloaded pieces are kept, so Retry picks up where it stopped."
            },
            confirmLabel = "Cancel download",
            destructive = true,
        )
        TransferAction.Dismiss -> TransferConfirmation(
            title = "Dismiss this failure?",
            message = "$title moves to Finished. $KEPT_NOTICE",
            confirmLabel = "Dismiss",
            destructive = false,
        )
        TransferAction.Remove -> TransferConfirmation(
            title = "Remove this torrent?",
            message = "$title leaves the list$seeding. Its downloaded files stay on disk.",
            confirmLabel = "Remove",
            destructive = true,
        )
        TransferAction.Delete -> {
            val size = if (transfer.bytesTotal > 0L) " (${formatBytes(transfer.bytesTotal)})" else ""
            TransferConfirmation(
                title = "Remove and delete files?",
                message = "$title leaves the list$seeding, and its downloaded files$size are deleted from disk. Copies already imported into the library stay.",
                confirmLabel = "Delete files",
                destructive = true,
            )
        }
    }
}

fun queuePauseConfirmation(pausing: Boolean): TransferConfirmation = if (pausing) {
    TransferConfirmation(
        title = "Pause all transfers?",
        message = "Active and queued Usenet downloads and torrents will pause until you resume the queue.",
        confirmLabel = "Pause all",
        destructive = false,
    )
} else {
    TransferConfirmation(
        title = "Resume all transfers?",
        message = "Queued and held Usenet downloads and torrents start downloading, unless the schedule or low disk space still holds them. Transfers you paused one by one stay paused.",
        confirmLabel = "Resume all",
        destructive = false,
    )
}

suspend fun executeTransferAction(client: ApiClient, transfer: Transfer, action: TransferAction) {
    val usenet = transfer.protocol == TransferProtocol.Usenet
    when (action) {
        TransferAction.Pause -> if (usenet) DownloadsApi.pauseDownload(client, transfer.id) else DownloadsApi.pauseTorrent(client, transfer.id)
        TransferAction.Resume -> if (usenet) DownloadsApi.resumeDownload(client, transfer.id) else DownloadsApi.resumeTorrent(client, transfer.id)
        TransferAction.Retry, TransferAction.Reimport -> if (usenet) DownloadsApi.retryDownload(client, transfer.id) else DownloadsApi.resumeTorrent(client, transfer.id)
        TransferAction.Cancel, TransferAction.Dismiss -> if (usenet) DownloadsApi.cancelDownload(client, transfer.id) else DownloadsApi.cancelTorrent(client, transfer.id)
        TransferAction.Remove -> DownloadsApi.removeTorrent(client, transfer.id, deleteFiles = false)
        TransferAction.Delete -> DownloadsApi.removeTorrent(client, transfer.id, deleteFiles = true)
    }
}
