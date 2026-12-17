package app.constellarr.tv.core.ui

import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

const val UNKNOWN_VALUE = "—"

private val BYTE_UNITS = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
private val ISO_DATE_REGEX = Regex("""^(\d{4})(?:-(\d{2})(?:-(\d{2})(T.+)?)?)?$""")
private val SAME_YEAR_DATE_FORMATTER = DateTimeFormatter.ofPattern("d MMM", Locale.US)
private val OTHER_YEAR_DATE_FORMATTER = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return UNKNOWN_VALUE
    return formatByteCount(bytes.toDouble())
}

fun formatSpeed(bytesPerSecond: Double): String {
    if (!bytesPerSecond.isFinite() || bytesPerSecond < 0.0) return UNKNOWN_VALUE
    return "${formatByteCount(bytesPerSecond)}/s"
}

private fun formatByteCount(bytes: Double): String {
    val unitIndex = if (bytes < 1.0) {
        0
    } else {
        min(floor(ln(bytes) / ln(1024.0)).toInt(), BYTE_UNITS.lastIndex)
    }
    val value = bytes / 1024.0.pow(unitIndex)
    val formatted = if (value >= 10.0 || unitIndex == 0) {
        value.roundToLong().toString()
    } else {
        String.format(Locale.US, "%.1f", value)
    }
    return "$formatted ${BYTE_UNITS[unitIndex]}"
}

fun formatDuration(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0.0) return UNKNOWN_VALUE
    if (seconds == 0.0) return "0m"
    val totalSeconds = seconds.roundToLong()
    if (totalSeconds < 60L) return "< 1m"
    val totalMinutes = totalSeconds / 60L
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        else -> "${minutes}m"
    }
}

fun formatClock(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0.0) return UNKNOWN_VALUE
    val totalSeconds = floor(seconds).toLong()
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val secs = totalSeconds % 60L
    return if (hours > 0L) {
        String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
    } else {
        String.format(Locale.US, "%d:%02d", minutes, secs)
    }
}

fun formatEpisodeCode(season: Int?, episode: Int?): String {
    val s = season?.takeIf { it >= 0 }?.let { "S${it.toString().padStart(2, '0')}" }
    val e = episode?.takeIf { it >= 0 }?.let { "E${it.toString().padStart(2, '0')}" }
    return listOfNotNull(s, e).joinToString("")
}

internal fun parseIsoInstant(iso: String?, zoneId: ZoneId = ZoneId.systemDefault()): Instant? {
    val trimmed = iso?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val match = ISO_DATE_REGEX.matchEntire(trimmed) ?: return null
    val year = match.groupValues[1].toIntOrNull() ?: return null
    // Reject Go's zero time (year 0001) and non-existent calendar dates.
    if (year < 1000) return null
    val month = match.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
    val day = match.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 1
    val date = try {
        LocalDate.of(year, month, day)
    } catch (_: DateTimeException) {
        return null
    }
    val hasTime = match.groupValues[4].isNotEmpty()
    if (!hasTime) {
        return date.atStartOfDay(zoneId).toInstant()
    }
    return try {
        when {
            trimmed.endsWith("Z", ignoreCase = true) -> Instant.parse(trimmed)
            trimmed.indexOf('+', startIndex = 10) >= 0 || trimmed.indexOf('-', startIndex = 10) >= 0 ->
                OffsetDateTime.parse(trimmed).toInstant()
            else -> LocalDateTime.parse(trimmed).atZone(zoneId).toInstant()
        }
    } catch (_: DateTimeException) {
        try {
            Instant.parse(trimmed)
        } catch (_: DateTimeException) {
            try {
                OffsetDateTime.parse(trimmed).toInstant()
            } catch (_: DateTimeException) {
                try {
                    LocalDateTime.parse(trimmed).atZone(zoneId).toInstant()
                } catch (_: DateTimeException) {
                    null
                }
            }
        }
    }
}

fun formatDate(
    iso: String,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val instant = parseIsoInstant(iso, zoneId) ?: return UNKNOWN_VALUE
    val targetDate = instant.atZone(zoneId).toLocalDate()
    val currentYear = now.atZone(zoneId).year
    val formatter = if (targetDate.year == currentYear) {
        SAME_YEAR_DATE_FORMATTER
    } else {
        OTHER_YEAR_DATE_FORMATTER
    }
    return targetDate.format(formatter)
}

fun formatRelativeOrDate(
    iso: String,
    now: Instant = Instant.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
): String {
    val instant = parseIsoInstant(iso, zoneId) ?: return UNKNOWN_VALUE
    val diffSeconds = Duration.between(now, instant).seconds
    val minutes = (abs(diffSeconds).toDouble() / 60.0).roundToLong()
    if (minutes < 1L) return "just now"
    val hours = (minutes.toDouble() / 60.0).roundToLong()
    val days = (hours.toDouble() / 24.0).roundToLong()
    val amount = when {
        minutes < 60L -> "${minutes}m"
        hours < 24L -> "${hours}h"
        days <= 30L -> "${days}d"
        else -> return formatDate(iso, now, zoneId)
    }
    return if (diffSeconds < 0L) "$amount ago" else "in $amount"
}
