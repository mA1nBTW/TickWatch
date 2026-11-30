package ua.pavlenko.tickwatch.data

import android.content.Context
import android.os.SystemClock

/**
 * Stopwatch state, pure math (no Android), covered by unit tests.
 *
 * Time is kept on the elapsedRealtime clock: monotonic, counts deep sleep, unaffected by
 * time zone or NTP changes. [zeroNs] is the elapsedRealtime moment that corresponds to
 * 00:00 of the running stopwatch; when paused, [pausedNs] holds the frozen reading.
 * [zeroWallMs] is the same zero on the wall clock - for the tile and the notification
 * chronometer, which count from wall time.
 */
data class StopwatchState(
    val phase: Phase = Phase.RESET,
    val zeroNs: Long = 0L,
    val pausedNs: Long = 0L,
    val zeroWallMs: Long = 0L,
    /** Reading at the moment of the last start/resume (0 for a fresh start). */
    val fromNs: Long = 0L,
) {
    enum class Phase { RESET, RUNNING, PAUSED }

    val running get() = phase == Phase.RUNNING
    val active get() = phase != Phase.RESET

    /** Reading at [nowNs] (elapsedRealtime), ns. */
    fun elapsedNs(nowNs: Long): Long = when (phase) {
        Phase.RESET -> 0L
        Phase.PAUSED -> pausedNs
        Phase.RUNNING -> (nowNs - zeroNs).coerceAtLeast(0L)
    }

    /** Start from zero or resume from a pause; the reading continues exactly where it stopped. */
    fun start(nowNs: Long, nowWallMs: Long): StopwatchState {
        if (running) return this
        val already = if (phase == Phase.PAUSED) pausedNs else 0L
        return StopwatchState(Phase.RUNNING, nowNs - already, 0L, nowWallMs - already / 1_000_000L, already)
    }

    fun pause(nowNs: Long): StopwatchState =
        if (running) StopwatchState(Phase.PAUSED, 0L, elapsedNs(nowNs), 0L) else this

    fun reset(): StopwatchState = StopwatchState()

    /**
     * A running stopwatch whose zero lies in the future cannot be real: elapsedRealtime
     * starts again from 0 after a reboot. Such a state is dropped.
     */
    fun sanitized(nowNs: Long): StopwatchState =
        if (running && zeroNs > nowNs) StopwatchState() else this
}

/** Persists the stopwatch in the shared settings file (so the tile, app and service agree). */
class StopwatchStore(context: Context) {
    private val prefs = TickSettings(context).prefs

    fun state(): StopwatchState {
        val phase = StopwatchState.Phase.entries.getOrElse(prefs.getInt(KEY_PHASE, 0)) { StopwatchState.Phase.RESET }
        return StopwatchState(
            phase,
            prefs.getLong(KEY_ZERO, 0L),
            prefs.getLong(KEY_PAUSED, 0L),
            prefs.getLong(KEY_ZERO_WALL, 0L),
            prefs.getLong(KEY_FROM, 0L),
        ).sanitized(SystemClock.elapsedRealtimeNanos())
    }

    private fun save(s: StopwatchState) {
        // commit(): the service and the tile read the new state right after this call
        prefs.edit()
            .putInt(KEY_PHASE, s.phase.ordinal)
            .putLong(KEY_ZERO, s.zeroNs)
            .putLong(KEY_PAUSED, s.pausedNs)
            .putLong(KEY_ZERO_WALL, s.zeroWallMs)
            .putLong(KEY_FROM, s.fromNs)
            .commit()
    }

    fun start(): StopwatchState =
        state().start(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()).also(::save)

    fun pause(): StopwatchState = state().pause(SystemClock.elapsedRealtimeNanos()).also(::save)

    fun reset(): StopwatchState = StopwatchState().also(::save)

    companion object {
        const val KEY_PHASE = "sw_phase"
        const val KEY_ZERO = "sw_zero_ns"
        const val KEY_PAUSED = "sw_paused_ns"
        const val KEY_ZERO_WALL = "sw_zero_wall_ms"
        const val KEY_FROM = "sw_from_ns"
        /** Nullable element type: SharedPreferences listeners receive a nullable key. */
        val KEYS: Set<String?> = setOf(KEY_PHASE, KEY_ZERO, KEY_PAUSED, KEY_ZERO_WALL, KEY_FROM)
    }
}
