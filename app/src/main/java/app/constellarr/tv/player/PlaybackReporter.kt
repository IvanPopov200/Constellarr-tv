package app.constellarr.tv.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val DEFAULT_REPORT_INTERVAL_MS = 10_000L
const val DEFAULT_REPORT_GAP_MS = 1_000L
const val DEFAULT_REPORT_TIMEOUT_MS = 10_000L
const val DEFAULT_END_SLACK_SECONDS = 30.0

enum class ReportEvent {
    Start,
    Progress,
    Stopped,
}

data class ReportState(
    val positionSeconds: Double,
    val paused: Boolean,
    val failed: Boolean = false,
)

class PlaybackReporter(
    private val send: suspend (ReportEvent, ReportState) -> Unit,
    initialPositionSeconds: Double,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val reportIntervalMs: Long = DEFAULT_REPORT_INTERVAL_MS,
    private val reportGapMs: Long = DEFAULT_REPORT_GAP_MS,
    private val reportTimeoutMs: Long = DEFAULT_REPORT_TIMEOUT_MS,
    private val endSlackSeconds: Double = DEFAULT_END_SLACK_SECONDS,
) {
    private enum class Phase {
        Idle,
        Playing,
        Failed,
        Stopped,
    }

    private enum class PendingSeek {
        Load,
        User,
    }

    private data class QueuedReport(
        val event: ReportEvent,
        val state: ReportState,
    )

    private val queue = Channel<QueuedReport>(Channel.UNLIMITED)
    private var phase: Phase = Phase.Idle
    private var paused: Boolean = false
    private var lastReportMs: Long = 0L
    private var trailingJob: Job? = null

    // Always reflects the engine's latest clock sample (never a seek target); before the first sample, the resume point.
    private var clockSeconds: Double = initialPositionSeconds.coerceAtLeast(0.0)
    private var pendingSeek: PendingSeek? = PendingSeek.Load

    init {
        scope.launch {
            for (item in queue) {
                try {
                    // Abandon hung reports so one stalled call never blocks stop or a subsequent start.
                    withTimeoutOrNull(reportTimeoutMs) {
                        send(item.event, item.state)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // Swallow transient network errors so the serialized queue keeps draining.
                }
            }
        }
    }

    fun start() {
        if (phase != Phase.Idle) return
        phase = Phase.Playing
        lastReportMs = nowMs()
        enqueue(ReportEvent.Start, snapshot())
    }

    // Engine clock samples drive periodic reports; the first sample after a user seek flushes promptly.
    fun onTick(seconds: Double) {
        if (phase == Phase.Failed || phase == Phase.Stopped) return
        if (!seconds.isFinite() || seconds < 0.0) return
        val seekLanded = pendingSeek == PendingSeek.User
        clockSeconds = seconds
        pendingSeek = null
        if (seekLanded) {
            scheduleSoon()
        } else if (
            phase == Phase.Playing &&
            !paused &&
            trailingJob == null &&
            nowMs() - lastReportMs >= reportIntervalMs
        ) {
            flushProgress()
        }
    }

    fun onPausedChanged(isPaused: Boolean) {
        if (isPaused == paused) return
        paused = isPaused
        scheduleSoon()
    }

    fun onSeeked() {
        pendingSeek = PendingSeek.User
    }

    fun positionSeconds(): Double = clockSeconds

    // A stop without an error is only end-of-film when runtime is known, no seek followed the last sample,
    // and that sample is within 30s of the runtime; otherwise it indicates a dropped stream.
    fun onEnded(durationSeconds: Double): Boolean {
        if (
            pendingSeek != null ||
            !durationSeconds.isFinite() ||
            durationSeconds <= 0.0 ||
            clockSeconds < durationSeconds - endSlackSeconds
        ) {
            return false
        }
        clockSeconds = durationSeconds
        return true
    }

    // Jellyfin ignores position on a failed stop, so send the last sample as progress before failing.
    fun onFailed() {
        if (phase != Phase.Playing) return
        flushProgress()
        phase = Phase.Failed
    }

    fun onBackground() {
        if (phase == Phase.Playing) {
            flushProgress()
        }
    }

    fun stop() {
        cancelTrailing()
        if (phase == Phase.Playing || phase == Phase.Failed) {
            enqueue(
                ReportEvent.Stopped,
                snapshot(failed = phase == Phase.Failed),
            )
        }
        phase = Phase.Stopped
        queue.close()
    }

    private fun snapshot(failed: Boolean = false): ReportState = ReportState(
        positionSeconds = clockSeconds,
        paused = paused,
        failed = failed,
    )

    private fun enqueue(event: ReportEvent, state: ReportState) {
        queue.trySend(QueuedReport(event, state))
    }

    private fun cancelTrailing() {
        trailingJob?.cancel()
        trailingJob = null
    }

    private fun flushProgress() {
        cancelTrailing()
        lastReportMs = nowMs()
        enqueue(ReportEvent.Progress, snapshot())
    }

    private fun scheduleSoon() {
        if (phase != Phase.Playing || trailingJob != null) return
        val waitMs = lastReportMs + reportGapMs - nowMs()
        if (waitMs <= 0L) {
            flushProgress()
        } else {
            trailingJob = scope.launch {
                delay(waitMs)
                trailingJob = null
                if (phase == Phase.Playing) {
                    flushProgress()
                }
            }
        }
    }
}
