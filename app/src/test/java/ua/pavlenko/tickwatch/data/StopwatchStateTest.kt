package ua.pavlenko.tickwatch.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopwatchStateTest {

    private val s = 1_000_000_000L

    @Test
    fun startPauseResumeKeepsTheReading() {
        var sw = StopwatchState()
        assertEquals(0L, sw.elapsedNs(123 * s))
        sw = sw.start(nowNs = 100 * s, nowWallMs = 1_000_000L)
        assertTrue(sw.running)
        assertEquals(0L, sw.fromNs)
        assertEquals(7 * s, sw.elapsedNs(107 * s))
        sw = sw.pause(nowNs = 112 * s)
        assertEquals(12 * s, sw.elapsedNs(500 * s)) // frozen while paused
        sw = sw.start(nowNs = 200 * s, nowWallMs = 2_000_000L)
        assertEquals(12 * s, sw.fromNs)
        assertEquals(12 * s, sw.elapsedNs(200 * s))
        assertEquals(20 * s, sw.elapsedNs(208 * s))
        // Wall zero follows the reading, for the tile and the notification chronometer
        assertEquals(2_000_000L - 12_000L, sw.zeroWallMs)
        assertFalse(sw.reset().active)
    }

    @Test
    fun startWhileRunningAndPauseWhenStoppedAreIgnored() {
        val running = StopwatchState().start(10 * s, 0L)
        assertEquals(running, running.start(20 * s, 0L))
        val reset = StopwatchState()
        assertEquals(reset, reset.pause(5 * s))
    }

    @Test
    fun aRunningStopwatchFromBeforeARebootIsDropped() {
        val sw = StopwatchState().start(nowNs = 900 * s, nowWallMs = 0L)
        assertTrue(sw.sanitized(nowNs = 950 * s).running)
        assertFalse(sw.sanitized(nowNs = 30 * s).active) // elapsedRealtime restarted from 0
    }
}
