package app.constellarr.tv.player

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReporterTest {

    @Test
    fun reportsAreSerializedAndHungReportTimesOutWithoutBlockingStop() = runTest {
        val started = mutableListOf<ReportEvent>()
        val completed = mutableListOf<Pair<ReportEvent, ReportState>>()
        val startGate = CompletableDeferred<Unit>()

        val reporter = PlaybackReporter(
            send = { event, state ->
                started += event
                when (event) {
                    ReportEvent.Start -> startGate.await()
                    ReportEvent.Progress -> delay(20_000L) // Exceeds 10s report timeout
                    ReportEvent.Stopped -> Unit
                }
                completed += event to state
            },
            initialPositionSeconds = 120.0,
            scope = this,
            nowMs = { testScheduler.currentTime },
        )

        reporter.start()
        advanceTimeBy(100L)
        assertEquals(listOf(ReportEvent.Start), started)

        // Enqueue a progress flush and a stop while Start is still in flight.
        reporter.onTick(125.0)
        reporter.onBackground()
        reporter.stop()
        advanceTimeBy(100L)

        // Nothing else may start until Start completes.
        assertEquals(listOf(ReportEvent.Start), started)

        startGate.complete(Unit)
        advanceTimeBy(500L)
        assertEquals(listOf(ReportEvent.Start, ReportEvent.Progress), started)

        // Progress hangs past the 10s deadline; timeout abandons it so Stopped still delivers in order.
        advanceTimeBy(DEFAULT_REPORT_TIMEOUT_MS + 100L)
        advanceUntilIdle()

        assertEquals(
            listOf(ReportEvent.Start, ReportEvent.Progress, ReportEvent.Stopped),
            started,
        )
        assertEquals(
            listOf(
                ReportEvent.Start to ReportState(positionSeconds = 120.0, paused = false, failed = false),
                ReportEvent.Stopped to ReportState(positionSeconds = 125.0, paused = false, failed = false),
            ),
            completed,
        )
    }

    @Test
    fun seekClockRuleReportsOnlyEngineSamplesAndPeriodicTenSecondTicks() = runTest {
        val sent = mutableListOf<Pair<ReportEvent, ReportState>>()
        val reporter = PlaybackReporter(
            send = { event, state -> sent += event to state },
            initialPositionSeconds = 30.0,
            scope = this,
            nowMs = { testScheduler.currentTime },
        )

        reporter.start()
        advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(30.0, sent.last().second.positionSeconds, 0.001)

        // Tick at 5s does not trigger periodic report yet, but updates engine clock sample.
        advanceTimeBy(5_000L)
        reporter.onTick(35.0)
        advanceUntilIdle()
        assertEquals(1, sent.size)
        assertEquals(35.0, reporter.positionSeconds(), 0.001)

        // User seeks: reporter never reports seek target before an engine sample arrives.
        reporter.onSeeked()
        advanceTimeBy(2_000L)
        assertEquals(1, sent.size)
        assertEquals(35.0, reporter.positionSeconds(), 0.001)

        // First engine sample after seek lands and flushes immediately (gap >= 1s since Start).
        reporter.onTick(600.0)
        advanceUntilIdle()
        assertEquals(2, sent.size)
        assertEquals(ReportEvent.Progress, sent[1].first)
        assertEquals(600.0, sent[1].second.positionSeconds, 0.001)

        // Periodic 10s tick sends next progress; pausing stops periodic reports.
        advanceTimeBy(10_000L)
        reporter.onTick(610.0)
        advanceUntilIdle()
        assertEquals(3, sent.size)
        assertEquals(610.0, sent[2].second.positionSeconds, 0.001)

        advanceTimeBy(2_000L)
        reporter.onPausedChanged(true)
        advanceUntilIdle()
        assertEquals(4, sent.size)
        assertTrue(sent[3].second.paused)

        // While paused, ticking past 10s does not emit periodic progress.
        advanceTimeBy(15_000L)
        reporter.onTick(610.0)
        advanceUntilIdle()
        assertEquals(4, sent.size)

        reporter.stop()
        advanceUntilIdle()
    }

    @Test
    fun endedRuleDistinguishesEndOfFilmFromDroppedStream() = runTest {
        val reporter = PlaybackReporter(
            send = { _, _ -> },
            initialPositionSeconds = 3590.0,
            scope = this,
            nowMs = { testScheduler.currentTime },
        )

        reporter.start()
        // Before any engine tick after load, pendingSeek == Load -> dropped stream, not end.
        assertFalse(reporter.onEnded(durationSeconds = 3600.0))

        // Unknown runtime -> false.
        reporter.onTick(3595.0)
        assertFalse(reporter.onEnded(durationSeconds = 0.0))

        // Far from end (> 30s slack) -> dropped stream.
        reporter.onTick(1800.0)
        assertFalse(reporter.onEnded(durationSeconds = 3600.0))
        assertEquals(1800.0, reporter.positionSeconds(), 0.001)

        // Seek issued without a subsequent engine tick -> dropped stream.
        reporter.onTick(3580.0)
        reporter.onSeeked()
        assertFalse(reporter.onEnded(durationSeconds = 3600.0))

        // Within 30s of known runtime with settled engine tick -> end of film, snaps position to duration.
        reporter.onTick(3575.0)
        assertTrue(reporter.onEnded(durationSeconds = 3600.0))
        assertEquals(3600.0, reporter.positionSeconds(), 0.001)

        reporter.stop()
        advanceUntilIdle()
    }

    @Test
    fun failedSendsLastProgressBeforeFailedStop() = runTest {
        val sent = mutableListOf<Pair<ReportEvent, ReportState>>()
        val reporter = PlaybackReporter(
            send = { event, state -> sent += event to state },
            initialPositionSeconds = 0.0,
            scope = this,
            nowMs = { testScheduler.currentTime },
        )

        reporter.start()
        advanceTimeBy(4_000L)
        reporter.onTick(412.5)
        reporter.onFailed()

        // Subsequent teardown ticks/pause/background after failure must not clobber position or emit extra Progress.
        advanceTimeBy(15_000L)
        reporter.onTick(0.0)
        reporter.onPausedChanged(true)
        reporter.onBackground()

        reporter.stop()
        advanceUntilIdle()

        assertEquals(412.5, reporter.positionSeconds(), 0.001)
        assertEquals(
            listOf(
                ReportEvent.Start to ReportState(positionSeconds = 0.0, paused = false, failed = false),
                ReportEvent.Progress to ReportState(positionSeconds = 412.5, paused = false, failed = false),
                ReportEvent.Stopped to ReportState(positionSeconds = 412.5, paused = true, failed = true),
            ),
            sent,
        )
    }

    @Test
    fun redactStreamUrlsStripsTokensAndSchemes() {
        val raw = "Failed to open 'https://jf.example.com/Videos/99/stream?static=true&ApiKey=supersecret' from http://10.0.0.5:8096/sub.srt"
        val redacted = redactStreamUrls(raw)
        assertEquals("Failed to open 'the stream' from the stream", redacted)
        assertFalse(redacted.contains("supersecret"))
        assertFalse(redacted.contains("jf.example.com"))
    }
}
