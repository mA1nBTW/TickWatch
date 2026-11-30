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
 * Decides which beats fall into the next block of audio frames [chunkStart, chunkEnd).
 * Remembers the next beat number, so no beat is ever played twice, and resyncs
 * gracefully when the system clock jumps (NTP sync).
 */
class BeatScheduler(private val sampleRate: Int) {
    private var bps = 1
    private var offsetNs = 0L
    private var nextBeat = UNSET

    /** Slightly late (the thread woke up late) - play the beat right away instead of losing it. */
    private val lateToleranceFrames = sampleRate * 15L / 1000

    fun configure(beatsPerSecond: Int, offsetMs: Int) {
        val newOffset = offsetMs * 1_000_000L
        if (beatsPerSecond != bps || newOffset != offsetNs) {
            bps = beatsPerSecond.coerceAtLeast(1)
            offsetNs = newOffset
            nextBeat = UNSET
        }
    }

    fun reset() {
        nextBeat = UNSET
    }

    fun collect(clock: FrameClock, chunkStart: Long, chunkEnd: Long, sink: BeatSink) {
        if (nextBeat == UNSET) resync(clock, chunkStart)
        var guard = 0
        while (guard++ < MAX_ITERATIONS) {
            val f = clock.frameAt(BeatClock.beatTimeNs(nextBeat, bps) + offsetNs)
            if (f >= chunkEnd) {
                // Clock moved back: the next beat is now far in the future
                if (f > chunkEnd + 2L * sampleRate) {
                    resync(clock, chunkStart)
                    continue
                }
                return
            }
            when {
                f >= chunkStart -> sink.onBeat(nextBeat, (f - chunkStart).toInt())
                f >= chunkStart - lateToleranceFrames -> sink.onBeat(nextBeat, 0)
                f < chunkStart - sampleRate -> {
                    // Clock moved forward: do not "catch up" with missed beats
                    resync(clock, chunkStart)
                    continue
                }
                // Otherwise the beat is hopelessly late (>15 ms) - skip it silently
            }
            nextBeat++
        }
    }

    private fun resync(clock: FrameClock, chunkStart: Long) {
        nextBeat = BeatClock.firstBeatAtOrAfter(clock.wallAt(chunkStart) - offsetNs, bps)
    }

    private companion object {
        const val UNSET = Long.MIN_VALUE
        const val MAX_ITERATIONS = 64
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
