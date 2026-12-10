package app.constellarr.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PausedSeekClockTest {

    @Test
    fun seekWhilePausedIsReportedOnceWhenLibVlcSettles() {
        val clock = PausedSeekClock()
        clock.onSeek(1_393_900L)

        assertEquals(1_393_900L, clock.settle(playing = false))
        assertNull(clock.settle(playing = false))
    }

    @Test
    fun latestOfSeveralSeeksWins() {
        val clock = PausedSeekClock()
        clock.onSeek(120_000L)
        clock.onSeek(110_000L)
        clock.onSeek(100_000L)

        assertEquals(100_000L, clock.settle(playing = false))
    }

    @Test
    fun libVlcsOwnTimeReplacesTheTarget() {
        val clock = PausedSeekClock()
        clock.onSeek(600_000L)
        clock.onTimeChanged()

        assertNull(clock.settle(playing = false))
    }

    @Test
    fun targetIsHeldWhilePlayingAndReportedIfPlaybackPausesFirst() {
        val clock = PausedSeekClock()
        clock.onSeek(600_000L)

        // Buffering completes while playing: a time event is on its way, so nothing is reported yet.
        assertNull(clock.settle(playing = true))
        // The viewer pauses before that event arrives.
        assertEquals(600_000L, clock.settle(playing = false))
    }

    @Test
    fun newMediaDropsAPendingTarget() {
        val clock = PausedSeekClock()
        clock.onSeek(600_000L)
        clock.reset()

        assertNull(clock.settle(playing = false))
    }
}
