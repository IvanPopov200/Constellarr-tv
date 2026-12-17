package app.constellarr.tv.feature.downloads

import app.constellarr.tv.core.api.DownloadJob
import app.constellarr.tv.core.api.DownloadsApi
import app.constellarr.tv.core.api.EpisodeRef
import app.constellarr.tv.core.api.JobLink
import app.constellarr.tv.core.api.TorrentJob
import app.constellarr.tv.core.api.TorrentProcessing
import app.constellarr.tv.core.api.TvTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class TransferModelsTest {

    @Test
    fun buildQueueGroupsAndSortsDeterministically() {
        val jobs = listOf(
            DownloadJob(
                id = "job-newer",
                title = "Newer Active",
                status = "downloading",
                bytesDone = 500,
                bytesTotal = 1000,
                bytesPerSecond = 100,
                createdAt = "2026-05-01T10:05:00Z",
            ),
            DownloadJob(
                id = "job-older",
                title = "Older Paused",
                status = "paused",
                pauseReason = "manual",
                bytesDone = 200,
                bytesTotal = 1000,
                createdAt = "2026-05-01T10:00:00Z",
            ),
            DownloadJob(
                id = "job-fail-old",
                title = "Old Failure",
                status = "failed",
                error = "missing articles; retry the download",
                updatedAt = "2026-05-01T09:00:00Z",
                finishedAt = "2026-05-01T09:00:00Z",
            ),
            DownloadJob(
                id = "job-fail-new",
                title = "New Failure",
                status = "failed",
                error = "unpack failed",
                updatedAt = "2026-05-01T11:00:00Z",
                finishedAt = "2026-05-01T11:00:00Z",
            ),
            DownloadJob(
                id = "job-replaced",
                title = "Replaced Failure",
                status = "failed",
                replaced = true,
                finishedAt = "2026-05-01T08:00:00Z",
            ),
            DownloadJob(
                id = "job-done",
                title = "Completed",
                status = "completed",
                finishedAt = "2026-05-01T12:00:00Z",
                link = JobLink(mediaType = "movie", libraryId = "m1", title = "Heat", import = "imported"),
            ),
        )
        val torrents = listOf(
            TorrentJob(
                id = "tor-mid",
                name = "Middle Torrent",
                status = "downloading",
                bytesDone = 250,
                bytesTotal = 1000,
                downloadRate = 50,
                etaSeconds = 15,
                addedAt = "2026-05-01T10:02:00Z",
            ),
        )

        val queue = buildQueue(jobs = jobs, torrents = torrents, paused = false)

        // Active keeps addedAt ascending order regardless of pause state.
        assertEquals(listOf("job-older", "tor-mid", "job-newer"), queue.active.map { it.id })
        assertEquals("Paused by you", queue.active[0].status.label)

        // Attention shows latest failures first with cleaned error sentences.
        assertEquals(listOf("job-fail-new", "job-fail-old"), queue.attention.map { it.id })
        assertEquals("Missing articles", queue.attention[1].error)

        // Finished shows latest first and includes replaced failures.
        assertEquals(listOf("job-done", "job-replaced"), queue.finished.map { it.id })
        assertNull(queue.finished[0].percent)
    }

    @Test
    fun buildQueueCapsFinishedAtHistoryLimit() {
        val finishedJobs = (1..35).map { idx ->
            val minute = idx.toString().padStart(2, '0')
            DownloadJob(
                id = "job-$minute",
                title = "Movie $idx",
                status = "completed",
                finishedAt = "2026-05-01T10:$minute:00Z",
            )
        }

        val queue = buildQueue(jobs = finishedJobs)
        assertEquals(DownloadsApi.HISTORY_LIMIT, queue.finished.size)
        assertEquals("job-35", queue.finished.first().id)
        assertEquals("job-11", queue.finished.last().id)
    }

    @Test
    fun completedImportPendingStaysActiveAndImportFailedMovesToAttention() {
        val pending = fromJob(
            DownloadJob(
                id = "p1",
                title = "Release.A",
                status = "completed",
                link = JobLink(mediaType = "movie", libraryId = "m1", title = "Arrival", import = "pending"),
            ),
            paused = false,
        )
        assertEquals(TransferGroup.Active, pending.group)
        assertEquals("Importing", pending.status.label)
        assertEquals(100f, pending.percent)

        val failed = fromJob(
            DownloadJob(
                id = "f1",
                title = "Release.B",
                status = "completed",
                link = JobLink(mediaType = "movie", libraryId = "m2", title = "Dune", import = "failed"),
            ),
            paused = false,
        )
        assertEquals(TransferGroup.Attention, failed.group)
        assertNull(failed.percent)
        assertNotNull(failed.error)
    }

    @Test
    fun queuePauseHoldsQueuedAndDownloadingTransfers() {
        val job = fromJob(
            DownloadJob(id = "d1", title = "Release", status = "downloading", bytesDone = 10, bytesTotal = 100),
            paused = true,
        )
        val torrent = fromTorrent(
            TorrentJob(id = "t1", name = "Torrent", status = "queued", bytesDone = 0, bytesTotal = 100),
            paused = true,
        )
        assertEquals("Held", job.status.label)
        assertEquals(TransferGroup.Active, job.group)
        assertEquals("Held", torrent.status.label)
        assertEquals(TransferGroup.Active, torrent.group)
    }

    @Test
    fun torrentProcessingAndSeedingActionsMatchState() {
        val seedingImportFailed = TorrentJob(
            id = "t-seed",
            name = "Show.S01E01",
            status = "seeding",
            processing = TorrentProcessing(state = "failed", error = "rar corrupt"),
        )
        val transfer = fromTorrent(seedingImportFailed, paused = false)
        assertEquals(TransferGroup.Attention, transfer.group)
        assertEquals("Rar corrupt", transfer.error)
    }

    @Test
    fun linkLabelFormatsMoviesEpisodesAndMusic() {
        assertEquals(
            "Heat",
            linkLabel(JobLink(mediaType = "movie", libraryId = "1", title = "Heat")),
        )
        assertEquals(
            "Andor · S01E03",
            linkLabel(
                JobLink(
                    mediaType = "tv",
                    libraryId = "2",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(1, 3)),
                ),
            ),
        )
        assertEquals(
            "Andor · S01E01–E03",
            linkLabel(
                JobLink(
                    mediaType = "tv",
                    libraryId = "2",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(1, 1), EpisodeRef(1, 2), EpisodeRef(1, 3)),
                ),
            ),
        )
        assertEquals(
            "Andor · 2 episodes",
            linkLabel(
                JobLink(
                    mediaType = "tv",
                    libraryId = "2",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(1, 1), EpisodeRef(1, 5)),
                ),
            ),
        )
        assertEquals(
            "Daft Punk – Discovery",
            linkLabel(JobLink(mediaType = "music", libraryId = "3", title = "Discovery", artist = "Daft Punk")),
        )
    }

    @Test
    fun releasePickerRequestForDerivesMovieSeasonEpisodeAndSeriesTargets() {
        assertEquals(
            ReleasePickerRequest(libraryId = "m1", label = "Heat", tvTarget = null),
            releasePickerRequestFor(JobLink(mediaType = "movie", libraryId = "m1", title = "Heat")),
        )
        assertEquals(
            ReleasePickerRequest(libraryId = "s1", label = "Andor · S01E03", tvTarget = TvTarget(1, 3)),
            releasePickerRequestFor(
                JobLink(
                    mediaType = "tv",
                    libraryId = "s1",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(1, 3)),
                ),
            ),
        )
        assertEquals(
            ReleasePickerRequest(libraryId = "s1", label = "Andor · Season 2", tvTarget = TvTarget(2, 0)),
            releasePickerRequestFor(
                JobLink(
                    mediaType = "tv",
                    libraryId = "s1",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(2, 1), EpisodeRef(2, 2)),
                ),
            ),
        )
        assertEquals(
            ReleasePickerRequest(libraryId = "s1", label = "Andor · Specials", tvTarget = TvTarget(0, 0)),
            releasePickerRequestFor(
                JobLink(
                    mediaType = "series",
                    libraryId = "s1",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(0, 1), EpisodeRef(0, 2)),
                ),
            ),
        )
        assertEquals(
            ReleasePickerRequest(libraryId = "s1", label = "Andor", tvTarget = TvTarget(-1, 0)),
            releasePickerRequestFor(
                JobLink(
                    mediaType = "tv",
                    libraryId = "s1",
                    title = "Andor",
                    episodes = listOf(EpisodeRef(1, 1), EpisodeRef(2, 1)),
                ),
            ),
        )
        assertNull(releasePickerRequestFor(JobLink(mediaType = "music", libraryId = "a1", title = "Discovery")))
        assertNull(releasePickerRequestFor(JobLink(mediaType = "movie", libraryId = "", title = "Missing ID")))
        assertNull(releasePickerRequestFor(null))
    }

    @Test
    fun failedJobUsesCleanFailureMessageAndStatusPill() {
        val transfer = fromJob(
            DownloadJob(
                id = "job-missing",
                title = "Movie.2026.2160p",
                status = "failed",
                error = "too many missing articles (42 damaged blocks exceed 10 available PAR2 repair blocks)",
            ),
            paused = false,
        )
        assertEquals(TransferGroup.Attention, transfer.group)
        assertEquals("Failed", transfer.status.label)
        assertEquals("Too many articles are missing for PAR2 repair to rebuild this release.", transfer.error)
    }

}
