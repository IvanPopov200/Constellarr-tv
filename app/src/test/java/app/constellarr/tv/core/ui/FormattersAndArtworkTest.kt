package app.constellarr.tv.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

class FormattersAndArtworkTest {

    @Test
    fun formatBytesHandlesUnitsAndInvalidInputs() {
        assertEquals(UNKNOWN_VALUE, formatBytes(-1L))
        assertEquals("0 B", formatBytes(0L))
        assertEquals("512 B", formatBytes(512L))
        assertEquals("1.0 KB", formatBytes(1024L))
        assertEquals("1.5 KB", formatBytes(1536L))
        assertEquals("12 KB", formatBytes(12L * 1024L))
        assertEquals("1.0 MB", formatBytes(1024L * 1024L))
        assertEquals("2.5 GB", formatBytes((2.5 * 1024 * 1024 * 1024).toLong()))
        assertEquals("14 GB", formatBytes(14L * 1024L * 1024L * 1024L))
    }

    @Test
    fun formatSpeedHandlesValidAndInvalidInputs() {
        assertEquals(UNKNOWN_VALUE, formatSpeed(-10.0))
        assertEquals(UNKNOWN_VALUE, formatSpeed(Double.NaN))
        assertEquals(UNKNOWN_VALUE, formatSpeed(Double.POSITIVE_INFINITY))
        assertEquals("0 B/s", formatSpeed(0.0))
        assertEquals("1.5 MB/s", formatSpeed(1.5 * 1024 * 1024))
        assertEquals("42 MB/s", formatSpeed(42.0 * 1024 * 1024))
    }

    @Test
    fun formatDurationMatchesTvSummaryStyle() {
        assertEquals(UNKNOWN_VALUE, formatDuration(-1.0))
        assertEquals(UNKNOWN_VALUE, formatDuration(Double.NaN))
        assertEquals("0m", formatDuration(0.0))
        assertEquals("< 1m", formatDuration(25.0))
        assertEquals("1m", formatDuration(60.0))
        assertEquals("42m", formatDuration(42.0 * 60.0))
        assertEquals("1h", formatDuration(3600.0))
        assertEquals("1h 24m", formatDuration(5040.0))
    }

    @Test
    fun formatClockFormatsMinutesAndHours() {
        assertEquals(UNKNOWN_VALUE, formatClock(-0.5))
        assertEquals(UNKNOWN_VALUE, formatClock(Double.NaN))
        assertEquals("0:00", formatClock(0.0))
        assertEquals("0:09", formatClock(9.8))
        assertEquals("12:05", formatClock(12 * 60 + 5.4))
        assertEquals("1:04:22", formatClock(3600 + 4 * 60 + 22.9))
    }

    @Test
    fun formatEpisodeCodePadsSeasonAndEpisode() {
        assertEquals("S01E02", formatEpisodeCode(1, 2))
        assertEquals("S10E14", formatEpisodeCode(10, 14))
        assertEquals("S03", formatEpisodeCode(3, null))
        assertEquals("E07", formatEpisodeCode(null, 7))
        assertEquals("", formatEpisodeCode(null, null))
        assertEquals("", formatEpisodeCode(-1, -2))
    }

    @Test
    fun formatRelativeOrDateHandlesRelativeDatesAndZeroTime() {
        val now = Instant.parse("2026-06-15T12:00:00Z")
        val utc = ZoneOffset.UTC

        assertEquals("just now", formatRelativeOrDate("2026-06-15T11:59:45Z", now, utc))
        assertEquals("5m ago", formatRelativeOrDate("2026-06-15T11:55:00Z", now, utc))
        assertEquals("in 3h", formatRelativeOrDate("2026-06-15T15:00:00Z", now, utc))
        assertEquals("2d ago", formatRelativeOrDate("2026-06-13T12:00:00Z", now, utc))
        assertEquals("10 Jan", formatRelativeOrDate("2026-01-10T00:00:00Z", now, utc))
        assertEquals("8 Dec 2025", formatRelativeOrDate("2025-12-08", now, utc))

        // Reject Go zero time and impossible dates.
        assertEquals(UNKNOWN_VALUE, formatRelativeOrDate("0001-01-01T00:00:00Z", now, utc))
        assertEquals(UNKNOWN_VALUE, formatRelativeOrDate("2026-02-31", now, utc))
        assertEquals(UNKNOWN_VALUE, formatRelativeOrDate("not-a-date", now, utc))
    }

    @Test
    fun statusModelFactoriesMatchSharedVocabulary() {
        assertEquals(StatusModel("Downloaded", StatusTone.Neutral, false), StatusModel.downloaded)
        assertEquals(StatusModel("Missing", StatusTone.Signal, false), StatusModel.missing)
        assertEquals(StatusModel("Importing", StatusTone.Signal, true), StatusModel.importing)
        assertEquals(StatusModel("Downloading 42%", StatusTone.Signal, true), StatusModel.downloading(42.9))
        assertEquals(StatusModel("Downloading", StatusTone.Signal, true), StatusModel.downloading(null))
        assertEquals(StatusModel("Failed — Disk full", StatusTone.Destructive, false), StatusModel.failed("Disk full"))
        assertEquals(StatusModel("Failed", StatusTone.Destructive, false), StatusModel.failed(null))
        assertEquals(StatusModel("Upgrade wanted", StatusTone.Info, false), StatusModel.statusForLibraryWord("upgrade_wanted"))
        assertEquals(StatusModel("Unmonitored", StatusTone.Faint, false), StatusModel.statusForLibraryWord("unmonitored"))
        assertEquals(StatusModel("Paused", StatusTone.Neutral, false), StatusModel.statusForLibraryWord("paused"))
        assertEquals(StatusModel("Queued", StatusTone.Neutral, false), StatusModel.statusForLibraryWord("queued"))
        assertEquals(StatusModel("Failed — Disk full", StatusTone.Destructive, false), StatusModel.statusForLibraryWord("import-failed", error = "disk full"))
        assertNull(StatusModel.statusForLibraryWord("   "))
    }

    @Test
    fun formatFailureReasonCoversBackendErrors() {
        assertEquals(
            "Too many articles are missing for PAR2 repair to rebuild this release.",
            formatFailureReason("too many missing articles (42 damaged blocks exceed 10 available PAR2 repair blocks)"),
        )
        assertEquals(
            "This release is missing or incomplete on the configured Usenet servers.",
            formatFailureReason("too many missing articles: release is unavailable on the configured Usenet servers"),
        )
        assertEquals(
            "This release is missing or incomplete on the configured Usenet servers.",
            formatFailureReason("too many missing articles on the configured Usenet servers"),
        )
        assertEquals(
            "Some articles are missing and the release has no repair data.",
            formatFailureReason("3 missing segment(s) and no PAR2; retry the download"),
        )
        assertEquals(
            "Some articles are missing and repair could not rebuild them.",
            formatFailureReason("4 missing segment(s) and PAR2 recovery could not repair"),
        )
        assertEquals(
            "Release rejected and blocklisted.",
            formatFailureReason("release rejected by user"),
        )
        assertEquals("Disk full", formatFailureReason("disk full; retry the download"))
        assertEquals("", formatFailureReason("   "))
    }

    @Test
    fun resolveArtworkCapsLocalThumbnailsAndProtectsExternalAuth() {
        val local = resolveArtwork(
            serverUrl = "https://constellarr.local/",
            token = "secret-token",
            src = "/api/v1/artwork/movies/42/poster",
            pixelWidth = 720,
        )
        assertEquals("https://constellarr.local/api/v1/artwork/movies/42/poster?w=384", local?.uri)
        assertEquals("Bearer secret-token", local?.headers?.get("Authorization"))

        val localWithQuery = resolveArtwork(
            serverUrl = "https://constellarr.local",
            token = "secret-token",
            src = "/api/v1/artwork/movies/42/poster?v=2",
            pixelWidth = 200,
        )
        assertEquals("https://constellarr.local/api/v1/artwork/movies/42/poster?v=2&w=200", localWithQuery?.uri)

        val tmdbSmall = resolveArtwork(
            serverUrl = "https://constellarr.local",
            token = "secret-token",
            src = "/api/v1/tmdb-image/w500/abc.jpg",
            pixelWidth = 256,
        )
        assertEquals("https://constellarr.local/api/v1/tmdb-image/w500/abc.jpg?w=256", tmdbSmall?.uri)

        val tmdbLarge = resolveArtwork(
            serverUrl = "https://constellarr.local",
            token = "secret-token",
            src = "/api/v1/tmdb-image/w1280/backdrop.jpg",
            pixelWidth = 1080,
        )
        assertEquals("https://constellarr.local/api/v1/tmdb-image/w1280/backdrop.jpg", tmdbLarge?.uri)
        assertEquals("Bearer secret-token", tmdbLarge?.headers?.get("Authorization"))

        val external = resolveArtwork(
            serverUrl = "https://constellarr.local",
            token = "secret-token",
            src = "https://image.tmdb.org/t/p/w500/poster.jpg",
            pixelWidth = 400,
        )
        assertEquals("https://image.tmdb.org/t/p/w500/poster.jpg", external?.uri)
        assertTrue(external?.headers?.isEmpty() == true)

        assertNull(resolveArtwork("https://constellarr.local", "secret-token", null, 300))
        assertNull(resolveArtwork("https://constellarr.local", "secret-token", "/relative/non-api.png", 300))
        assertFalse(local?.headers?.isEmpty() == true)
    }

    @Test
    fun artworkHttpClientDisablesRedirects() {
        val client = ArtworkImageLoader.createNoRedirectOkHttpClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertTrue(client.dispatcher.maxRequestsPerHost >= 16)
    }
}
