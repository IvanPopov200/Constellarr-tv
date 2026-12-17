package app.constellarr.tv.core.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.constellarr.tv.core.theme.ConstellarrColors
import java.util.Locale
import kotlin.math.floor

enum class MediaKind {
    Movie,
    Tv,
    Music,
}

fun MediaKind.hueColor(): Color = when (this) {
    MediaKind.Movie -> ConstellarrColors.HueMovies
    MediaKind.Tv -> ConstellarrColors.HueTv
    MediaKind.Music -> ConstellarrColors.HueMusic
}

enum class StatusTone {
    Neutral,
    Signal,
    Success,
    Destructive,
    Info,
    Faint,
}

fun StatusTone.color(): Color = when (this) {
    StatusTone.Neutral -> ConstellarrColors.MutedForeground
    StatusTone.Signal -> ConstellarrColors.Signal
    StatusTone.Success -> ConstellarrColors.Success
    StatusTone.Destructive -> ConstellarrColors.Destructive
    StatusTone.Info -> ConstellarrColors.Info
    StatusTone.Faint -> ConstellarrColors.FaintForeground
}

@Immutable
data class StatusModel(
    val label: String,
    val tone: StatusTone,
    val live: Boolean = false,
) {
    companion object {
        val downloaded = StatusModel(label = "Downloaded", tone = StatusTone.Neutral)
        val missing = StatusModel(label = "Missing", tone = StatusTone.Signal)
        val importing = StatusModel(label = "Importing", tone = StatusTone.Signal, live = true)
        val upgradeWanted = StatusModel(label = "Upgrade wanted", tone = StatusTone.Info)
        val unmonitored = StatusModel(label = "Unmonitored", tone = StatusTone.Faint)
        val paused = StatusModel(label = "Paused", tone = StatusTone.Neutral)
        val queued = StatusModel(label = "Queued", tone = StatusTone.Neutral)

        fun comingSoon(dateIso: String? = null): StatusModel {
            val formatted = dateIso?.takeIf { it.isNotBlank() }?.let { formatDate(it) }
            val label = if (formatted != null && formatted != UNKNOWN_VALUE) {
                "Coming soon · $formatted"
            } else {
                "Coming soon"
            }
            return StatusModel(label = label, tone = StatusTone.Neutral)
        }

        fun downloading(percent: Double? = null): StatusModel {
            val label = if (percent != null && percent.isFinite()) {
                val clamped = floor(percent.coerceIn(0.0, 100.0)).toInt()
                "Downloading $clamped%"
            } else {
                "Downloading"
            }
            return StatusModel(label = label, tone = StatusTone.Signal, live = true)
        }

        fun failed(reason: String? = null): StatusModel {
            val trimmed = reason?.trim()?.takeIf { it.isNotEmpty() }
            val label = if (trimmed != null) "Failed — $trimmed" else "Failed"
            return StatusModel(label = label, tone = StatusTone.Destructive)
        }

        fun statusForLibraryWord(
            status: String?,
            progress: Double? = null,
            error: String? = null,
            releaseDate: String? = null,
        ): StatusModel? {
            val raw = status?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val normalized = raw.lowercase(Locale.US).replace('-', '_').replace(' ', '_')
            return when (normalized) {
                "downloaded", "available", "complete", "completed", "ended_with_file" -> downloaded
                "missing", "wanted" -> missing
                "coming_soon", "comingsoon", "upcoming", "announced", "tba" -> comingSoon(releaseDate)
                "downloading", "active" -> downloading(progress)
                "importing", "unpacking", "verifying", "post_processing", "postprocessing", "extracting" -> importing
                "queued", "pending", "waiting" -> queued
                "paused" -> paused
                "upgrade_wanted", "upgradewanted", "upgrade" -> upgradeWanted
                "unmonitored" -> unmonitored
                "failed", "error" -> failed(error)
                else -> StatusModel(
                    label = raw.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.US) },
                    tone = StatusTone.Neutral,
                )
            }
        }
    }
}
