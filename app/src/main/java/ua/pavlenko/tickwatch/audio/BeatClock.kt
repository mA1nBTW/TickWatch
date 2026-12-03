package ua.pavlenko.tickwatch.audio

/**
 * Pure time math (no Android), covered by unit tests.
 *
 * Beats are numbered from the Unix epoch: beat k happens at
 *   floor(k / bps) seconds + (k mod bps) / bps seconds.
 * So every bps-th beat lands exactly on the start of a second - on the second hand step.
 */
object BeatClock {
    const val NS_PER_SEC = 1_000_000_000L

    /** Wall-clock time of beat k, ns since the epoch. No Long overflow until ~2262. */
    fun beatTimeNs(k: Long, bps: Int): Long {
        val b = bps.toLong()
        val sec = Math.floorDiv(k, b)
        val j = Math.floorMod(k, b)
        return sec * NS_PER_SEC + j * NS_PER_SEC / b
    }

    /** The smallest k for which beatTimeNs(k) >= tNs. */
    fun firstBeatAtOrAfter(tNs: Long, bps: Int): Long {
        val b = bps.toLong()
        val sec = Math.floorDiv(tNs, NS_PER_SEC)
        val rem = tNs - sec * NS_PER_SEC                 // 0 until 1e9
        var k = sec * b + (rem * b + NS_PER_SEC - 1) / NS_PER_SEC
        // Guard against rounding in beatTimeNs
        while (beatTimeNs(k, bps) < tNs) k++
        while (beatTimeNs(k - 1, bps) >= tNs) k--
        return k
    }
}

/**
 * Linear mapping "audio frame index" <-> "wall-clock time".
 * Built from an AudioTimestamp: frame [anchorFrame] is actually heard at [anchorWallNs].
 */
class FrameClock(private val sampleRate: Int) {
    var anchorFrame = 0L
        private set
    var anchorWallNs = 0L
        private set

    var isValid = false
        private set

    /** Set the anchor hard. */
    fun set(frame: Long, monoNs: Long, wallMinusMonoNs: Long) {
        anchorFrame = frame
        anchorWallNs = monoNs + wallMinusMonoNs
        isValid = true
    }

    /**
     * Soft update from a new measurement (like a PLL): small errors (measurement noise,
     * audio-chip crystal drift) are pulled in by 1/[SLEW_DIV] per update, so the intervals
     * between beats stay perfectly even. Large errors (buffer underrun, switching from the
     * fallback mode, a clock change) are corrected at once.
     */
    fun update(frame: Long, monoNs: Long, wallMinusMonoNs: Long) {
        val measured = monoNs + wallMinusMonoNs
        if (!isValid) {
            set(frame, monoNs, wallMinusMonoNs)
            return
        }
        val predicted = wallAt(frame)
        val err = measured - predicted
        anchorFrame = frame
        anchorWallNs = if (err > HARD_RESET_NS || err < -HARD_RESET_NS) measured else predicted + err / SLEW_DIV
    }

    /** The frame that will be heard at wallNs. */
    fun frameAt(wallNs: Long): Long {
        // Clamp the difference to ±1000 s so the multiplication cannot overflow on a clock jump
        val d = (wallNs - anchorWallNs).coerceIn(-MAX_SPAN_NS, MAX_SPAN_NS)
        return anchorFrame + Math.floorDiv(d * sampleRate, BeatClock.NS_PER_SEC)
    }

    /** The moment frame will be heard. */
    fun wallAt(frame: Long): Long {
        val d = (frame - anchorFrame).coerceIn(-MAX_SPAN_FRAMES, MAX_SPAN_FRAMES)
        return anchorWallNs + d * BeatClock.NS_PER_SEC / sampleRate
    }

    private companion object {
        const val MAX_SPAN_NS = 1_000L * BeatClock.NS_PER_SEC
        const val MAX_SPAN_FRAMES = 1_000L * 192_000L
        const val HARD_RESET_NS = 5_000_000L
        const val SLEW_DIV = 10L
    }
}

/** Receiver of scheduled beats. */
fun interface BeatSink {
    /** @param beatIndex beat number k; @param offsetInChunk offset in frames within the current block */
    fun onBeat(beatIndex: Long, offsetInChunk: Int)
}

/**
 * Where beats fall on a time axis: beat k is due [timeNs] after the grid origin.
 * [UniformGrid] - an even rhythm (ticking, stopwatch); [TimerGrid] - the accelerating
 * countdown timer.
 */
interface BeatGrid {
    /** Time of beat k after the grid origin, ns. */
    fun timeNs(k: Long): Long

    /** The first beat at or after [tNs]; may be beyond [lastBeat] (= no more beats). */
    fun firstAtOrAfter(tNs: Long): Long

    /** Number of the last beat; endless grids return Long.MAX_VALUE. */
    val lastBeat: Long get() = Long.MAX_VALUE

    /** Nominal distance from beat k-1 to beat k, in audio frames. */
    fun intervalFrames(k: Long, sampleRate: Int): Long =
        ((timeNs(k) - timeNs(k - 1)) * sampleRate + BeatClock.NS_PER_SEC / 2) / BeatClock.NS_PER_SEC
}

/** [bps] even beats per second; with the Unix epoch as origin every bps-th beat starts a second. */
class UniformGrid(val bps: Int) : BeatGrid {
    override fun timeNs(k: Long): Long = BeatClock.beatTimeNs(k, bps)
    override fun firstAtOrAfter(tNs: Long): Long = BeatClock.firstBeatAtOrAfter(tNs, bps)
    override fun intervalFrames(k: Long, sampleRate: Int): Long = (sampleRate / bps).toLong()
}

/**
 * Decides which beats fall into the next block of audio frames [chunkStart, chunkEnd).
 *
 * Two modes:
 *  - free-running (sync off, uniform grid only): beats are exactly sampleRate / bps frames
 *    apart, forever. The rhythm is perfectly even and never corrected.
 *  - synced (sync on): beat k is due at [origin] + grid.timeNs(k) on the FrameClock time
 *    axis. For normal ticking the origin is the Unix epoch, so every bps-th beat lands on
 *    the start of a wall-clock second; for the stopwatch and the timer it is the moment
 *    of "Start". A beat is never moved by more than [MAX_STEP_PERCENT] % of its interval
 *    relative to the previous beat. Any correction of the mapping (the first precise
 *    AudioTimestamp after start, fallback -> timestamp switch, NTP time change, offset
 *    slider) is pulled in smoothly over a few beats, so two beats can never collide and
 *    the tempo never audibly jumps.
 */
class BeatScheduler(private val sampleRate: Int) {
    private var grid: BeatGrid = UniformGrid(1)
    private var offsetNs = 0L
    private var sync = true
    /** Time of beat 0 on the FrameClock time axis, ns. */
    private var originNs = 0L

    /** Number of the next beat (drives tick/tock parity, sample variants, signals). */
    private var nextBeat = UNSET
    /** Frame where the previous beat was placed; UNSET before the first beat. */
    private var lastFrame = UNSET
    /** lastFrame belongs to the current grid, so the next beat follows it at one interval. */
    private var anchored = false
    /** For the first beat after a restart: minimal distance to the previous beat. */
    private var restartGap = 0L
    /** For the first beat after a restart: how late (frames) it may still be played. */
    private var restartLate = 0L
    /** For the first beat after a restart: the smallest allowed beat number. */
    private var restartMinBeat = Long.MIN_VALUE

    /**
     * Even rhythm. A rhythm or mode change (or coming back from another grid) restarts
     * the beat grid (the first new beat comes no sooner than half an interval after the
     * last old one). An offset change does not: it is pulled in smoothly like any other
     * correction.
     */
    fun configure(beatsPerSecond: Int, offsetMs: Int, syncToSeconds: Boolean = true) {
        offsetNs = offsetMs * 1_000_000L
        val b = beatsPerSecond.coerceAtLeast(1)
        val g = grid
        if (g !is UniformGrid || g.bps != b || syncToSeconds != sync) {
            grid = UniformGrid(b)
            sync = syncToSeconds
            reset()
        }
    }

    /** Any other grid (the timer). Always synced; follow with [restart]. */
    fun useGrid(newGrid: BeatGrid, offsetMs: Int) {
        offsetNs = offsetMs * 1_000_000L
        grid = newGrid
        sync = true
    }

    /**
     * Moves beat 0 to [originNs]. Small changes (clock measurement noise) are absorbed
     * smoothly; to jump to a new grid (stopwatch start, resume, reset) call [restart].
     */
    fun setOrigin(originNs: Long) {
        this.originNs = originNs
    }

    fun reset() {
        restart(gapFrames = grid.intervalFrames(1, sampleRate) / 2, lateFrames = 0)
    }

    /**
     * Starts a new grid. The first beat is the earliest one not older than [lateFrames]
     * and not below [minBeat]; if it is already due, it is played at once (the stopwatch
     * "Start" beat). It comes at least [gapFrames] after the previous beat. The following
     * beats glide onto the exact grid.
     */
    fun restart(gapFrames: Long, lateFrames: Long, minBeat: Long = Long.MIN_VALUE) {
        nextBeat = UNSET
        anchored = false
        restartGap = gapFrames
        restartLate = lateFrames
        restartMinBeat = minBeat
    }

    /** In sync mode a valid [clock] is required; in free-running mode it is not used. */
    fun collect(clock: FrameClock, chunkStart: Long, chunkEnd: Long, sink: BeatSink) {
        var guard = 0
        while (guard++ < MAX_ITERATIONS) {
            if (nextBeat != UNSET && nextBeat > grid.lastBeat) return // a finite grid is over
            val frame = if (anchored) nextAnchoredFrame(clock) else firstFrame(clock, chunkStart)
            if (nextBeat > grid.lastBeat) return
            if (frame >= chunkEnd) return
            // A beat computed for a moment already written (right after a correction or a
            // stopwatch start) is played at once rather than lost.
            val at = maxOf(frame, chunkStart)
            sink.onBeat(nextBeat, (at - chunkStart).toInt())
            lastFrame = at
            anchored = true
            nextBeat++
        }
    }

    /** The first beat after start or a restart. */
    private fun firstFrame(clock: FrameClock, chunkStart: Long): Long {
        val notBefore = if (lastFrame == UNSET) Long.MIN_VALUE else lastFrame + restartGap
        if (!sync) {
            if (nextBeat == UNSET) nextBeat = 0
            return maxOf(chunkStart, notBefore)
        }
        if (nextBeat == UNSET) {
            // A late-allowed restart picks the due beat even if the previous tick was just
            // played (it is then moved to notBefore); a normal restart picks a beat after it.
            val from = if (restartLate > 0) chunkStart - restartLate else maxOf(chunkStart, notBefore)
            nextBeat = maxOf(beatNearOrAfter(clock, from), restartMinBeat)
        }
        return maxOf(target(clock, nextBeat), notBefore)
    }

    private fun nextAnchoredFrame(clock: FrameClock): Long {
        val interval = grid.intervalFrames(nextBeat, sampleRate)
        val natural = lastFrame + interval
        if (!sync) return natural
        var err = target(clock, nextBeat) - natural
        if (err > interval / 2 || err < -interval / 2) {
            // The grid moved by more than half a beat (big clock change): continue with the
            // beat that is now closest to the natural position instead of rushing or waiting.
            nextBeat = beatNearOrAfter(clock, natural - interval / 2)
            if (nextBeat > grid.lastBeat) return natural
            err = target(clock, nextBeat) - natural
        }
        val maxStep = interval * MAX_STEP_PERCENT / 100
        return natural + err.coerceIn(-maxStep, maxStep)
    }

    /** Frame at which beat k should ideally be heard. */
    private fun target(clock: FrameClock, k: Long): Long =
        clock.frameAt(originNs + grid.timeNs(k) + offsetNs)

    /** First beat whose ideal frame is at or after [frame]. */
    private fun beatNearOrAfter(clock: FrameClock, frame: Long): Long =
        grid.firstAtOrAfter(clock.wallAt(frame) - originNs - offsetNs)

    private companion object {
        const val UNSET = Long.MIN_VALUE
        const val MAX_ITERATIONS = 64
        /** Max correction per beat: 3 % of an interval (3.75 ms at 8 beats/s). Inaudible. */
        const val MAX_STEP_PERCENT = 3L
    }
}

/** Stopwatch signals, by beat number counted from the stopwatch start. */
enum class StopwatchMark { START, QUARTER, MINUTE }

object StopwatchMarks {
    /** Which signal (if any) accompanies beat [k] at [bps] beats per second. */
    fun at(k: Long, bps: Int): StopwatchMark? {
        if (k < 0) return null
        if (k == 0L) return StopwatchMark.START
        val perQuarter = 15L * bps
        if (k % perQuarter != 0L) return null
        return if (k % (4 * perQuarter) == 0L) StopwatchMark.MINUTE else StopwatchMark.QUARTER
    }
}

/** A living movement: per-beat variation (no Android, covered by tests). */
object BeatVariation {
    /** Repeatable pseudo-random choice of the sample variant for beat k. */
    fun variantIndex(beatIndex: Long, count: Int): Int {
        if (count <= 1) return 0
        val h = (beatIndex * -7046029254386353131L) ushr 33
        return (h % count).toInt()
    }

    /** Pseudo-random but repeatable loudness variation of mechanical beats (±7%). */
    fun beatGain(beatIndex: Long, bps: Int): Float {
        if (bps == 1) return 1f
        val h = (beatIndex * 2654435761L) ushr 16
        return 0.93f + 0.07f * ((h % 1000L).toFloat() / 1000f)
    }
}
