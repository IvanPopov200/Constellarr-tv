package app.constellarr.tv.feature.player

import app.constellarr.tv.core.api.Episode
import app.constellarr.tv.core.api.PlaybackEvent
import app.constellarr.tv.core.api.PlaybackReportState
import app.constellarr.tv.core.api.Series
import app.constellarr.tv.core.ui.formatEpisodeCode
import app.constellarr.tv.player.ReportEvent
import app.constellarr.tv.player.ReportState

const val CONVERTED_FALLBACK_BITRATE = 8_000_000L
const val RESUME_MIN_SECONDS = 10.0
const val RESUME_MAX_FRACTION = 0.90
const val UP_NEXT_WINDOW_SECONDS = 45.0
const val SEEK_STEP_SECONDS = 10.0
const val OVERLAY_AUTO_HIDE_MS = 4_000L

data class QualityOption(
    val label: String,
    val shortLabel: String,
    val maxBitrate: Long?,
)

val QUALITY_OPTIONS: List<QualityOption> = listOf(
    QualityOption(label = "Original file", shortLabel = "Original", maxBitrate = null),
    QualityOption(label = "Converted · 20 Mbps", shortLabel = "Converted 20M", maxBitrate = 20_000_000L),
    QualityOption(label = "Converted · 8 Mbps", shortLabel = "Converted 8M", maxBitrate = 8_000_000L),
    QualityOption(label = "Converted · 3 Mbps", shortLabel = "Converted 3M", maxBitrate = 3_000_000L),
)

fun qualityButtonLabel(maxBitrate: Long?): String =
    QUALITY_OPTIONS.firstOrNull { it.maxBitrate == maxBitrate }?.shortLabel
        ?: if (maxBitrate == null) "Original" else "Converted"

data class UpNextEpisode(
    val seriesId: String,
    val episodeId: String,
    val season: Int,
    val number: Int,
    val title: String,
)

// Offer resume only when past 10s and before 90% of the runtime.
fun selectResumePoint(resumeSeconds: Double, durationSeconds: Double): Double {
    if (!resumeSeconds.isFinite() || resumeSeconds <= RESUME_MIN_SECONDS) return 0.0
    if (durationSeconds.isFinite() && durationSeconds > 0.0 && resumeSeconds >= durationSeconds * RESUME_MAX_FRACTION) {
        return 0.0
    }
    return resumeSeconds
}

fun Episode.hasPlayableFile(): Boolean = files.any { !it.missing }

fun findNextPlayableEpisode(series: Series, currentEpisodeId: String): UpNextEpisode? {
    val current = series.episodes.firstOrNull { it.id == currentEpisodeId } ?: return null
    val ordered = if (current.season > 0) {
        series.episodes
            .filter { it.season > 0 }
            .sortedWith(compareBy<Episode>({ it.season }, { it.number }, { it.id }))
    } else {
        series.episodes
            .filter { it.season == current.season }
            .sortedWith(compareBy<Episode>({ it.number }, { it.id }))
    }
    val currentIndex = ordered.indexOfFirst { it.id == currentEpisodeId }
    if (currentIndex < 0) return null
    val next = ordered.drop(currentIndex + 1).firstOrNull { it.hasPlayableFile() } ?: return null
    return UpNextEpisode(
        seriesId = series.id.ifBlank { next.seriesId },
        episodeId = next.id,
        season = next.season,
        number = next.number,
        title = next.title,
    )
}

fun shouldShowUpNext(positionSeconds: Double, durationSeconds: Double): Boolean {
    if (!durationSeconds.isFinite() || durationSeconds <= 0.0) return false
    if (!positionSeconds.isFinite() || positionSeconds <= 0.0) return false
    val remaining = durationSeconds - positionSeconds
    return remaining <= UP_NEXT_WINDOW_SECONDS
}

fun formatUpNextLabel(upNext: UpNextEpisode): String {
    val code = formatEpisodeCode(upNext.season, upNext.number)
    val detail = listOfNotNull(
        code.takeIf { it.isNotBlank() },
        upNext.title.takeIf { it.isNotBlank() },
    ).joinToString(" · ")
    return if (detail.isNotEmpty()) "Up next: $detail" else "Up next"
}

fun clampSeekTarget(targetSeconds: Double, durationSeconds: Double): Double {
    if (!targetSeconds.isFinite()) return 0.0
    return if (durationSeconds.isFinite() && durationSeconds > 1.0) {
        targetSeconds.coerceIn(0.0, durationSeconds - 1.0)
    } else {
        targetSeconds.coerceAtLeast(0.0)
    }
}

internal fun ReportEvent.toApiEvent(): PlaybackEvent = when (this) {
    ReportEvent.Start -> PlaybackEvent.Start
    ReportEvent.Progress -> PlaybackEvent.Progress
    ReportEvent.Stopped -> PlaybackEvent.Stopped
}

internal fun ReportState.toApiState(): PlaybackReportState = PlaybackReportState(
    positionSeconds = positionSeconds,
    paused = paused,
    failed = failed,
)
