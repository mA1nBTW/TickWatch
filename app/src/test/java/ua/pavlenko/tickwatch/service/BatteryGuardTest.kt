package ua.pavlenko.tickwatch.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryGuardTest {

    @Test
    fun pausesBelowThresholdAndComesBackWithMargin() {
        val g = BatteryGuard()
        assertFalse(g.update(16, charging = false, saverOn = false, thresholdPct = 15, followSaver = true))
        assertTrue(g.update(14, false, false, 15, true))
        // No flicker at the boundary: stays paused until threshold + 5 %
        assertTrue(g.update(15, false, false, 15, true))
        assertTrue(g.update(19, false, false, 15, true))
        assertFalse(g.update(20, false, false, 15, true))
        assertFalse(g.update(17, false, false, 15, true))
    }

    @Test
    fun chargerResumesAtOnceAndSaverPauses() {
        val g = BatteryGuard()
        assertTrue(g.update(10, false, false, 15, true))
        assertFalse(g.update(10, charging = true, saverOn = false, thresholdPct = 15, followSaver = true))
        assertTrue(g.update(80, false, saverOn = true, thresholdPct = 15, followSaver = true))
        assertFalse(g.update(80, false, saverOn = true, thresholdPct = 15, followSaver = false))
        assertFalse(g.update(80, false, saverOn = false, thresholdPct = 15, followSaver = true))
    }

    @Test
    fun offOrUnknownLevelNeverPauses() {
        val g = BatteryGuard()
        assertFalse(g.update(3, false, false, thresholdPct = 0, followSaver = false))
        assertFalse(g.update(-1, false, false, thresholdPct = 30, followSaver = false))
    }
}
