package ua.pavlenko.tickwatch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerStateTest {

    private val s = 1_000_000_000L

    @Test
    fun countsDownRingsThenExpires() {
        val t = TimerState(durationNs = 60 * s).start(nowNs = 100 * s, nowWallMs = 5_000_000L)
        assertEquals(TimerState.Stage.RUNNING, t.stage(159 * s))
        assertEquals(1 * s, t.remainingNs(159 * s))
        assertEquals(TimerState.Stage.RINGING, t.stage(160 * s))
        assertEquals(0L, t.remainingNs(200 * s))
        assertEquals(TimerState.Stage.RINGING, t.stage(160 * s + TimerState.RING_LIMIT_NS - 1))
        assertEquals(TimerState.Stage.EXPIRED, t.stage(160 * s + TimerState.RING_LIMIT_NS))
        assertEquals(5_060_000L, t.endWallMs)
    }

    @Test
    fun pauseAndResumeKeepTheReading() {
        var t = TimerState(durationNs = 60 * s).start(100 * s, 0L)
        t = t.pause(nowNs = 120 * s)
        assertEquals(TimerState.Stage.PAUSED, t.stage(999 * s))
        assertEquals(40 * s, t.remainingNs(999 * s))
        t = t.start(nowNs = 500 * s, nowWallMs = 0L)
        assertEquals(20 * s, t.fromNs)
        assertEquals(40 * s, t.remainingNs(500 * s))
        assertEquals(TimerState.Stage.RINGING, t.stage(540 * s))
    }

    @Test
    fun ringingTimerCannotBePausedOnlyStopped() {
        val t = TimerState(durationNs = 10 * s).start(0L, 0L)
        assertEquals(t, t.pause(nowNs = 11 * s))
        val stopped = t.stop()
        assertFalse(stopped.active)
        assertEquals(10 * s, stopped.durationNs) // kept for the next start
    }

    @Test
    fun durationIsClampedAndOnlyChangedWhileIdle() {
        val idle = TimerState()
        assertEquals(TimerState.MIN_DURATION_NS, idle.withDuration(1 * s).durationNs)
        assertEquals(TimerState.MAX_DURATION_NS, idle.withDuration(10_000 * s).durationNs)
        val running = idle.withDuration(90 * s).start(0L, 0L)
        assertEquals(90 * s, running.withDuration(30 * s).durationNs)
    }

    @Test
    fun aRunningTimerFromBeforeARebootIsDropped() {
        val t = TimerState(durationNs = 60 * s).start(nowNs = 900 * s, nowWallMs = 0L)
        assertTrue(t.sanitized(950 * s).running)
        assertFalse(t.sanitized(10 * s).active)
    }
}
