package ua.pavlenko.tickwatch.audio

import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * Beats of the countdown timer: they start at about 1 per second and speed up towards
 * the end, reaching about [END_BPS] per second at zero.
 *
 * Tempo over the progress p = t / duration: f(p) = 1 + (END_BPS - 1) * p^3. It barely
 * changes during the first third, grows noticeably in the second and races in the last:
 * for a 10-minute timer that is ~1.3 beats/s at 3:20, ~3 at 6:40, ~6 at 9:00.
 *
 * The phase (number of beats so far) is the integral of the tempo, scaled very slightly
 * so that the last beat, [lastBeat], falls exactly on zero: that is where the bell rings.
 * Pure math, unit-tested.
 */
class TimerGrid(val durationNs: Long) : BeatGrid {

    private val durationS = durationNs.toDouble() / NS
    private val rawBeats = durationS * (1.0 + (END_BPS - 1.0) / 4.0)

    /** Beat number at zero: beats 0..lastBeat, the last one exactly at [durationNs]. */
    override val lastBeat: Long = rawBeats.roundToLong().coerceAtLeast(1L)

    private val scale = lastBeat / rawBeats

    // timeNs is asked for the same beat many times in a row (once per audio block)
    private var cachedBeat = Long.MIN_VALUE
    private var cachedTime = 0L

    /** Beats elapsed at [tNs] after the start (fractional). */
    fun phaseAt(tNs: Long): Double {
        val t = (tNs.toDouble() / NS).coerceIn(0.0, durationS)
        val p = t / durationS
        return scale * (t + (END_BPS - 1.0) * durationS * p * p * p * p / 4.0)
    }

    /** Tempo at [tNs] after the start, beats per second. */
    fun tempoAt(tNs: Long): Double {
        val p = (tNs.toDouble() / NS / durationS).coerceIn(0.0, 1.0)
        return scale * (1.0 + (END_BPS - 1.0) * p * p * p)
    }

    override fun timeNs(k: Long): Long {
        if (k <= 0) return 0L
        if (k >= lastBeat) return durationNs
        if (k == cachedBeat) return cachedTime
        // The phase rises monotonically: bisection always converges, deterministically.
        var lo = 0L
        var hi = durationNs
        while (hi - lo > 1) {
            val mid = lo + (hi - lo) / 2
            if (phaseAt(mid) < k) lo = mid else hi = mid
        }
        cachedBeat = k
        cachedTime = hi
        return hi
    }

    override fun firstAtOrAfter(tNs: Long): Long {
        if (tNs <= 0) return 0L
        if (tNs > durationNs) return lastBeat + 1
        var k = ceil(phaseAt(tNs) - 1e-9).toLong().coerceIn(0L, lastBeat)
        // Guard against rounding at the edges
        while (k > 0 && timeNs(k - 1) >= tNs) k--
        while (k <= lastBeat && timeNs(k) < tNs) k++
        return k
    }

    companion object {
        /** Beats per second at the very end. */
        const val END_BPS = 8.0
        private const val NS = 1_000_000_000.0
    }
}
