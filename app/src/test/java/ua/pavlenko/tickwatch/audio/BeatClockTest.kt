package ua.pavlenko.tickwatch.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatClockTest {

    private val ns = BeatClock.NS_PER_SEC

    @Test
    fun beatsLandOnSecondBoundaries() {
        for (bps in listOf(1, 6, 8)) {
            val k = 1_764_460_800L * bps // 2025-11-30 00:00:00 UTC
            assertEquals(1_764_460_800L * ns, BeatClock.beatTimeNs(k, bps))
            assertEquals(1_764_460_801L * ns, BeatClock.beatTimeNs(k + bps, bps))
        }
    }

    @Test
    fun eightBeatsAreEvenlySpaced() {
        val base = 1_764_460_800L * 8
        for (j in 0 until 8) {
            assertEquals(1_764_460_800L * ns + j * 125_000_000L, BeatClock.beatTimeNs(base + j, 8))
        }
    }

    @Test
    fun firstBeatAtOrAfterIsExact() {
        for (bps in listOf(1, 6, 8)) {
            var t = 1_764_460_800L * ns - 3 * ns
            repeat(5000) {
                val k = BeatClock.firstBeatAtOrAfter(t, bps)
                assertTrue(BeatClock.beatTimeNs(k, bps) >= t)
                assertTrue(BeatClock.beatTimeNs(k - 1, bps) < t)
                t += 1_234_567L
            }
        }
    }

    @Test
    fun frameClockRoundTrip() {
        val c = FrameClock(48_000)
        c.set(frame = 1000, monoNs = 5 * ns, wallMinusMonoNs = 1_764_460_800L * ns)
        val wall = c.wallAt(49_000)
        assertEquals(1_764_460_800L * ns + 6 * ns, wall)
        assertEquals(49_000L, c.frameAt(wall))
    }

    /** Симуляция: 60 с при 8 уд/с, блоки по 10 мс - каждый удар ровно один раз и точно в срок. */
    @Test
    fun schedulerEmitsEveryBeatOnceAtExactFrame() {
        val sr = 48_000
        val chunk = 480
        val clock = FrameClock(sr)
        val startWall = 1_764_460_800L * ns + 123_456_789L
        clock.set(0, 0, startWall)
        val sched = BeatScheduler(sr)
        sched.configure(8, 0)
        val beats = ArrayList<Pair<Long, Long>>()
        var written = 0L
        while (written < 60L * sr) {
            sched.collect(clock, written, written + chunk) { k, off -> beats.add(k to written + off) }
            written += chunk
        }
        assertEquals(480, beats.size)
        for (i in 1 until beats.size) assertEquals(beats[i - 1].first + 1, beats[i].first)
        for ((k, frame) in beats) {
            assertEquals(clock.frameAt(BeatClock.beatTimeNs(k, 8)), frame)
        }
    }

    @Test
    fun schedulerSurvivesClockJumps() {
        val sr = 48_000
        val clock = FrameClock(sr)
        val sched = BeatScheduler(sr)
        sched.configure(1, 0)
        clock.set(0, 0, 1_000L * ns)
        var count = 0
        var written = 0L
        repeat(300) {
            sched.collect(clock, written, written + 480) { _, _ -> count++ }
            written += 480
        }
        // Часы перевели на час вперёд: не должно быть шквала "догоняющих" ударов
        clock.set(written, 0, 1_000L * ns + 3600L * ns)
        var after = 0
        repeat(300) {
            sched.collect(clock, written, written + 480) { _, _ -> after++ }
            written += 480
        }
        assertTrue("after jump: $after", after in 2..4)
        // И на час назад
        clock.set(written, 0, 1_000L * ns)
        var back = 0
        repeat(300) {
            sched.collect(clock, written, written + 480) { _, _ -> back++ }
            written += 480
        }
        assertTrue("after back jump: $back", back in 2..4)
        assertTrue(count in 2..4)
    }

    /**
     * Реалистичный режим: часы аудиочипа спешат на 80 ppm, привязку обновляем каждые
     * 200 мс с шумом timestamp ±40 мкс. Интервалы между ударами 8 уд/с должны быть
     * 6000 кадров ±3 (±0.06 мс), удары не теряются и не дублируются.
     */
    @Test
    fun schedulerStableUnderReanchoring() {
        val sr = 48_000
        val chunk = 480
        val clock = FrameClock(sr)
        val sched = BeatScheduler(sr)
        sched.configure(8, 0)
        val rnd = java.util.Random(42)
        val w0 = 1_764_460_800L * ns + 777_000_000L
        fun trueWall(frame: Long): Long = w0 + (frame * ns / sr * (1.0 + 80e-6)).toLong()
        clock.set(0, 0, w0)
        val beats = ArrayList<Pair<Long, Long>>()
        var written = 0L
        while (written < 120L * sr) {
            if (written % (sr / 5) == 0L && written > 0) {
                val presented = written - 4_800
                val noise = (rnd.nextGaussian() * 40_000).toLong()
                clock.update(presented, 0, trueWall(presented) + noise)
            }
            sched.collect(clock, written, written + chunk) { k, off -> beats.add(k to written + off) }
            written += chunk
        }
        for (i in 1 until beats.size) {
            assertEquals(beats[i - 1].first + 1, beats[i].first)
            val d = beats[i].second - beats[i - 1].second
            assertTrue("interval $d at $i", d in 5_997..6_003)
        }
        assertTrue(beats.size in 955..962)
    }

    /** Варианты сэмпла используются примерно поровну и не залипают на одном. */
    @Test
    fun variantsAreSpreadEvenly() {
        val counts = IntArray(3)
        val start = 1_764_460_800L * 5
        for (k in start until start + 3000) counts[BeatVariation.variantIndex(k, 3)]++
        for (c in counts) assertTrue("counts ${counts.toList()}", c in 850..1150)
        var maxRun = 1
        var run = 1
        for (k in start + 1 until start + 3000) {
            run = if (BeatVariation.variantIndex(k, 3) == BeatVariation.variantIndex(k - 1, 3)) run + 1 else 1
            maxRun = maxOf(maxRun, run)
        }
        assertTrue("max run $maxRun", maxRun <= 8)
        assertEquals(0, BeatVariation.variantIndex(start, 1))
    }

    @Test
    fun offsetDelaysBeats() {
        val sr = 48_000
        val clock = FrameClock(sr)
        clock.set(0, 0, 10L * ns)
        val sched = BeatScheduler(sr)
        sched.configure(1, 50)
        val frames = ArrayList<Long>()
        var w = 0L
        while (w < 3L * sr) {
            sched.collect(clock, w, w + 480) { _, off -> frames.add(w + off) }
            w += 480
        }
        assertEquals(listOf(2400L, 50_400L, 98_400L), frames)
    }
}
