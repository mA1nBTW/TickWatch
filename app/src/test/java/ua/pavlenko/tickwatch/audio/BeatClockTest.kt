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

    /** Simulation: 60 s at 8 beats/s, 10 ms blocks - every beat exactly once and exactly on time. */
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
        // Clock moved an hour forward: no burst of "catch-up" beats
        clock.set(written, 0, 1_000L * ns + 3600L * ns)
        var after = 0
        repeat(300) {
            sched.collect(clock, written, written + 480) { _, _ -> after++ }
            written += 480
        }
        assertTrue("after jump: $after", after in 2..4)
        // And an hour back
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
     * Realistic mode: the audio chip clock runs 80 ppm fast, the anchor is updated every
     * 200 ms with ±40 µs timestamp noise. Intervals at 8 beats/s must be 6000 frames ±3
     * (±0.06 ms), with no lost or duplicated beats.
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

    /** Sample variants are used about equally and never get stuck on one. */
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
    /**
     * The bug users heard: right after the screen turns on, the engine plays on a rough
     * estimate (no output latency known), then the first precise AudioTimestamp arrives and
     * the beat grid moves by tens of ms. Previously two beats collided and the tempo jumped.
     * Now every interval must stay within 3 % of nominal, no beat is lost, and the beats
     * still converge exactly onto the second grid.
     */
    @Test
    fun startupCorrectionIsSmooth() {
        for (shiftMs in listOf(-80L, -40L, 25L, 90L)) {
            val sr = 48_000
            val chunk = 480
            val clock = FrameClock(sr)
            val sched = BeatScheduler(sr)
            sched.configure(8, 0, syncToSeconds = true)
            val w0 = 1_764_460_800L * ns + 300_000_000L
            clock.set(0, 0, w0 + shiftMs * 1_000_000L)   // rough estimate
            val beats = ArrayList<Pair<Long, Long>>()
            var written = 0L
            while (written < 10L * sr) {
                if (written == 33_600L) clock.update(written, 0, w0 + written * ns / sr) // precise
                sched.collect(clock, written, written + chunk) { k, off -> beats.add(k to written + off) }
                written += chunk
            }
            for (i in 1 until beats.size) {
                val d = beats[i].second - beats[i - 1].second
                assertTrue("shift $shiftMs: interval $d at $i", d in 5_820..6_180)
            }
            assertTrue("shift $shiftMs: ${beats.size} beats", beats.size in 79..81)
            val (k, frame) = beats.last()
            assertEquals("shift $shiftMs: not converged", clock.frameAt(BeatClock.beatTimeNs(k, 8)), frame)
        }
    }

    /** Sync off: exactly sampleRate / bps frames apart, whatever the clock does (even invalid). */
    @Test
    fun freeRunningIsPerfectlyEven() {
        val sr = 48_000
        val clock = FrameClock(sr) // never set
        val sched = BeatScheduler(sr)
        sched.configure(6, 40, syncToSeconds = false)
        val frames = ArrayList<Long>()
        var w = 0L
        while (w < 20L * sr) {
            sched.collect(clock, w, w + 480) { _, off -> frames.add(w + off) }
            w += 480
        }
        assertEquals(0L, frames.first())
        assertEquals(120, frames.size)
        for (i in 1 until frames.size) assertEquals(8_000L, frames[i] - frames[i - 1])
    }

    /** Moving the offset slider while ticking glides the beats instead of jumping. */
    @Test
    fun offsetChangeIsSmooth() {
        val sr = 48_000
        val clock = FrameClock(sr)
        clock.set(0, 0, 1_764_460_800L * ns)
        val sched = BeatScheduler(sr)
        sched.configure(8, 0)
        val frames = ArrayList<Long>()
        var w = 0L
        while (w < 6L * sr) {
            if (w == 2L * sr) sched.configure(8, 100)
            sched.collect(clock, w, w + 480) { _, off -> frames.add(w + off) }
            w += 480
        }
        for (i in 1 until frames.size) assertTrue(frames[i] - frames[i - 1] in 5_820..6_180)
        assertEquals(4_800L, frames.last() % 6_000L) // +100 ms reached
    }

    /** Changing the rhythm never puts two beats closer than half an interval. */
    @Test
    fun rhythmChangeKeepsDistance() {
        val sr = 48_000
        val clock = FrameClock(sr)
        clock.set(0, 0, 1_764_460_800L * ns + 10_000_000L)
        for (sync in listOf(true, false)) {
            val sched = BeatScheduler(sr)
            sched.configure(1, 0, sync)
            val frames = ArrayList<Long>()
            var w = 0L
            while (w < 4L * sr) {
                if (w == 2L * sr + 4_800) sched.configure(8, 0, sync)
                sched.collect(clock, w, w + 480) { _, off -> frames.add(w + off) }
                w += 480
            }
            for (i in 1 until frames.size) assertTrue("sync=$sync ${frames[i] - frames[i - 1]}", frames[i] - frames[i - 1] >= 3_000)
            assertTrue("sync=$sync count ${frames.size}", frames.size in 17..19)
        }
    }
    /** Signals: start at beat 0, a quarter every 15 s, a minute every 60 s, nothing else. */
    @Test
    fun stopwatchMarksAtTheRightBeats() {
        for (bps in listOf(1, 5, 6, 8)) {
            assertEquals(StopwatchMark.START, StopwatchMarks.at(0, bps))
            assertEquals(StopwatchMark.QUARTER, StopwatchMarks.at(15L * bps, bps))
            assertEquals(StopwatchMark.QUARTER, StopwatchMarks.at(45L * bps, bps))
            assertEquals(StopwatchMark.MINUTE, StopwatchMarks.at(60L * bps, bps))
            assertEquals(StopwatchMark.MINUTE, StopwatchMarks.at(600L * bps, bps))
            assertEquals(null, StopwatchMarks.at(15L * bps + 1, bps))
            assertEquals(null, StopwatchMarks.at(-15L * bps, bps))
            val quarters = (1L..3600L * bps).count { StopwatchMarks.at(it, bps) == StopwatchMark.QUARTER }
            val minutes = (1L..3600L * bps).count { StopwatchMarks.at(it, bps) == StopwatchMark.MINUTE }
            assertEquals(180, quarters)
            assertEquals(60, minutes)
        }
    }

    /**
     * Stopwatch started while ticking: the start beat (k = 0) plays at once although it is
     * already ~100 ms late, never closer than 50 ms to the previous tick; then the beats
     * glide (max 3 % per beat) onto the stopwatch grid, so every 15 s / 60 s signal is
     * heard exactly on time.
     */
    @Test
    fun stopwatchStartBeatAtOnceThenExactGrid() {
        for (bps in listOf(1, 5, 8)) {
            val sr = 48_000
            val clock = FrameClock(sr)
            clock.set(0, 0, 0)                       // frame f is heard at f / sr seconds
            val sched = BeatScheduler(sr)
            sched.configure(bps, 0)
            sched.setOrigin(-1_764_460_800L * ns - 333_000_000L) // wall grid
            val beats = ArrayList<Triple<Long, Long, Boolean>>()
            var zero = -1L
            var w = 0L
            while (w < 100L * sr) {
                if (zero < 0 && w >= 7L * sr + 4_800) {
                    zero = (w - 4_800) * ns / sr   // pressed ~100 ms before this block is written
                    sched.setOrigin(zero)
                    sched.restart(sr * 50L / 1000, sr * 400L / 1000, minBeat = 0)
                }
                val sw = zero >= 0
                sched.collect(clock, w, w + 480) { k, off -> beats.add(Triple(k, w + off, sw)) }
                w += 480
            }
            val swBeats = beats.filter { it.third }
            assertEquals("bps $bps", 0L, swBeats.first().first)
            val all = beats.map { it.second }
            for (i in 1 until all.size) assertTrue("bps $bps gap", all[i] - all[i - 1] >= sr * 50L / 1000)
            for (i in 2 until swBeats.size) {
                val d = swBeats[i].second - swBeats[i - 1].second
                assertTrue("bps $bps interval $d", d in (sr / bps * 97 / 100)..(sr / bps * 103 / 100))
            }
            var marks = 0
            for ((k, frame, _) in swBeats) {
                if (StopwatchMarks.at(k, bps) == StopwatchMark.QUARTER || StopwatchMarks.at(k, bps) == StopwatchMark.MINUTE) {
                    assertEquals("bps $bps beat $k", clock.frameAt(zero + BeatClock.beatTimeNs(k, bps)), frame)
                    marks++
                }
            }
            assertEquals("bps $bps marks", 6, marks) // 15, 30 ... 90 s
        }
    }

    /** Resume after a pause right after the 15 s signal: it is not repeated, the grid continues. */
    @Test
    fun stopwatchResumeDoesNotRepeatBeats() {
        for (bps in listOf(1, 8)) {
            val sr = 48_000
            val clock = FrameClock(sr)
            clock.set(0, 0, 0)
            val sched = BeatScheduler(sr)
            sched.configure(bps, 0)
            var zero = 0L
            sched.setOrigin(zero)
            sched.restart(sr * 50L / 1000, sr * 400L / 1000, minBeat = 0)
            val played = ArrayList<Long>()
            var w = 0L
            while (w * ns / sr < 15_070_000_000L) {
                sched.collect(clock, w, w + 480) { k, _ -> played.add(k) }
                w += 480
            }
            val pausedNs = w * ns / sr - zero
            w += 5L * sr // 5 s of pause: nothing scheduled
            zero = w * ns / sr - pausedNs
            sched.setOrigin(zero)
            sched.restart(sr * 50L / 1000, sr * 400L / 1000, BeatClock.firstBeatAtOrAfter(pausedNs, bps))
            val resumed = ArrayList<Long>()
            val end = w + 20L * sr
            while (w < end) {
                sched.collect(clock, w, w + 480) { k, _ -> resumed.add(k) }
                w += 480
            }
            assertEquals("bps $bps", 1, (played + resumed).count { it == 15L * bps })
            assertEquals("bps $bps", played.last() + 1, resumed.first())
            for (i in 1 until resumed.size) assertEquals(resumed[i - 1] + 1, resumed[i])
        }
    }
    /**
     * Timer started while ticking: the start beat plays at once, the beats glide onto the
     * accelerating grid, and the last one - the bell - falls exactly on zero; nothing after.
     */
    @Test
    fun timerStartsAtOnceAndEndsExactlyAtZero() {
        for (seconds in listOf(10L, 60L)) {
            val sr = 48_000
            val clock = FrameClock(sr)
            clock.set(0, 0, 0)
            val sched = BeatScheduler(sr)
            sched.configure(6, 0)
            sched.setOrigin(-1_764_460_800L * ns)
            val grid = TimerGrid(seconds * ns)
            val beats = ArrayList<Triple<Long, Long, Boolean>>()
            var zero = -1L
            var w = 0L
            while (w < (seconds + 10) * sr) {
                if (zero < 0 && w >= 3L * sr + 4_800) {
                    zero = (w - 4_800) * ns / sr
                    sched.setOrigin(zero)
                    sched.useGrid(grid, 0)
                    sched.restart(sr * 50L / 1000, sr * 400L / 1000, minBeat = 0)
                }
                val tm = zero >= 0
                sched.collect(clock, w, w + 480) { k, off -> beats.add(Triple(k, w + off, tm)) }
                w += 480
            }
            val tb = beats.filter { it.third }
            assertEquals(0L, tb.first().first)
            assertEquals(grid.lastBeat, tb.last().first)
            assertEquals("$seconds s", clock.frameAt(zero + seconds * ns), tb.last().second)
            val all = beats.map { it.second }
            for (i in 1 until all.size) assertTrue(all[i] - all[i - 1] >= sr * 50L / 1000)
            for ((k, frame, _) in tb) {
                if (grid.timeNs(k) > 5 * ns) assertEquals("$seconds s beat $k", clock.frameAt(zero + grid.timeNs(k)), frame)
            }
        }
    }

    /** Pause and resume of the timer: every beat exactly once, the last still exactly at zero. */
    @Test
    fun timerResumeContinuesWithoutRepeats() {
        val sr = 48_000
        val clock = FrameClock(sr)
        clock.set(0, 0, 0)
        val sched = BeatScheduler(sr)
        val grid = TimerGrid(30 * ns)
        var zero = 0L
        sched.setOrigin(zero)
        sched.useGrid(grid, 0)
        sched.restart(sr * 50L / 1000, sr * 400L / 1000, minBeat = 0)
        val ks = ArrayList<Long>()
        var w = 0L
        while (w * ns / sr < 12_340_000_000L) {
            sched.collect(clock, w, w + 480) { k, _ -> ks.add(k) }
            w += 480
        }
        val pausedNs = w * ns / sr - zero
        w += 7L * sr
        zero = w * ns / sr - pausedNs
        sched.setOrigin(zero)
        sched.restart(sr * 50L / 1000, sr * 400L / 1000, grid.firstAtOrAfter(pausedNs))
        var lastFrame = 0L
        val end = w + 40L * sr
        while (w < end) {
            sched.collect(clock, w, w + 480) { k, off -> ks.add(k); lastFrame = w + off }
            w += 480
        }
        assertEquals((0L..grid.lastBeat).toList(), ks)
        assertEquals(clock.frameAt(zero + 30 * ns), lastFrame)
    }
}
