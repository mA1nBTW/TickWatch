package ua.pavlenko.tickwatch.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerGridTest {

    private val ns = 1_000_000_000L

    /** Beat 0 at the start, the last beat exactly at zero, strictly increasing in between. */
    @Test
    fun beatsRunFromStartToExactlyZero() {
        for (seconds in listOf(5L, 60L, 600L, 3_600L)) {
            val g = TimerGrid(seconds * ns)
            assertEquals(0L, g.timeNs(0))
            assertEquals(seconds * ns, g.timeNs(g.lastBeat))
            var prev = 0L
            for (k in 1..g.lastBeat) {
                val t = g.timeNs(k)
                assertTrue("$seconds s beat $k", t > prev)
                prev = t
            }
        }
    }

    /** About 1 beat/s at the start, about 8 at the end, accelerating mostly in the last third. */
    @Test
    fun tempoAcceleratesFromOneToEight() {
        val g = TimerGrid(600 * ns)
        assertEquals(1.0, g.tempoAt(0), 0.01)
        assertEquals(1.26, g.tempoAt(200 * ns), 0.02)
        assertEquals(3.07, g.tempoAt(400 * ns), 0.02)
        assertEquals(8.0, g.tempoAt(600 * ns), 0.01)
        // Intervals: ~1 s at first, ~125 ms at the end
        assertEquals(1.0, (g.timeNs(1) - g.timeNs(0)).toDouble() / ns, 0.01)
        assertEquals(0.125, (g.timeNs(g.lastBeat) - g.timeNs(g.lastBeat - 1)).toDouble() / ns, 0.002)
    }

    @Test
    fun firstAtOrAfterIsConsistentWithTimes() {
        for (seconds in listOf(5L, 90L)) {
            val g = TimerGrid(seconds * ns)
            for (k in 0..g.lastBeat) {
                val t = g.timeNs(k)
                assertEquals(k, g.firstAtOrAfter(t))
                assertEquals(k + 1, g.firstAtOrAfter(t + 1))
            }
            assertEquals(0L, g.firstAtOrAfter(-5 * ns))
            assertEquals(g.lastBeat + 1, g.firstAtOrAfter(seconds * ns + 1))
        }
    }
}
