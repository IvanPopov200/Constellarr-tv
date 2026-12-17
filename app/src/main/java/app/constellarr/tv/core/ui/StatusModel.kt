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

private val RETRY_SUFFIX_REGEX = Regex(";\\s*retry the download$", RegexOption.IGNORE_CASE)
private val MISSING_NO_PAR2_REGEX = Regex("missing segment\\(s\\) and no PAR2", RegexOption.IGNORE_CASE)
private val MISSING_PAR2_FAILED_REGEX = Regex("missing segment\\(s\\) and PAR2 recovery could not repair", RegexOption.IGNORE_CASE)
private val DAMAGED_BLOCKS_EXCEED_REGEX = Regex("damaged blocks exceed", RegexOption.IGNORE_CASE)
private val TOO_MANY_MISSING_REGEX = Regex("too many missing articles|release is unavailable", RegexOption.IGNORE_CASE)
private val RELEASE_REJECTED_REGEX = Regex("release rejected by user", RegexOption.IGNORE_CASE)

fun formatFailureReason(error: String?): String {
    val trimmed = error?.trim()?.replace(RETRY_SUFFIX_REGEX, "").orEmpty()
    if (trimmed.isEmpty()) return ""
    return when {
        MISSING_NO_PAR2_REGEX.containsMatchIn(trimmed) ->
            "Some articles are missing and the release has no repair data."
        MISSING_PAR2_FAILED_REGEX.containsMatchIn(trimmed) ->
            "Some articles are missing and repair could not rebuild them."
        DAMAGED_BLOCKS_EXCEED_REGEX.containsMatchIn(trimmed) ->
            "Too many articles are missing for PAR2 repair to rebuild this release."
        TOO_MANY_MISSING_REGEX.containsMatchIn(trimmed) ->
            "This release is missing or incomplete on the configured Usenet servers."
        RELEASE_REJECTED_REGEX.containsMatchIn(trimmed) ->
            "Release rejected and blocklisted."
        else -> trimmed.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.US) else ch.toString()
        }
    }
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
            val formatted = formatFailureReason(reason).takeIf { it.isNotEmpty() }
            val label = if (formatted != null) "Failed — $formatted" else "Failed"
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
                "failed", "import_failed", "error" -> failed(error)
                else -> StatusModel(
                    label = raw.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.US) },
                    tone = StatusTone.Neutral,
                )
            }
        }
    }
}
