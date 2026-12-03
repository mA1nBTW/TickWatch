package ua.pavlenko.tickwatch.data

import android.content.Context
import android.os.SystemClock

/**
 * Countdown timer state, pure math (no Android), covered by unit tests.
 *
 * Like the stopwatch it lives on the elapsedRealtime clock. Only IDLE / RUNNING / PAUSED
 * are stored; "ringing" is derived from the time: a running timer whose reading passed
 * [durationNs] rings, and after [RING_LIMIT_NS] more it has expired (the service then
 * stops it, so a forgotten timer never rings forever).
 */
data class TimerState(
    val phase: Phase = Phase.IDLE,
    val durationNs: Long = DEFAULT_DURATION_NS,
    /** elapsedRealtime of the (virtual) start: reading = now - zeroNs while running. */
    val zeroNs: Long = 0L,
    /** Frozen reading while paused. */
    val pausedNs: Long = 0L,
    /** Wall clock of the same start, for the tile and the notification countdown. */
    val zeroWallMs: Long = 0L,
    /** Reading at the last start/resume: beats before it were already heard. */
    val fromNs: Long = 0L,
) {
    enum class Phase { IDLE, RUNNING, PAUSED }
    enum class Stage { IDLE, RUNNING, PAUSED, RINGING, EXPIRED }

    val active get() = phase != Phase.IDLE
    val running get() = phase == Phase.RUNNING

    fun elapsedNs(nowNs: Long): Long = when (phase) {
        Phase.IDLE -> 0L
        Phase.PAUSED -> pausedNs
        Phase.RUNNING -> (nowNs - zeroNs).coerceAtLeast(0L)
    }

    fun remainingNs(nowNs: Long): Long = (durationNs - elapsedNs(nowNs)).coerceAtLeast(0L)

    fun stage(nowNs: Long): Stage = when (phase) {
        Phase.IDLE -> Stage.IDLE
        Phase.PAUSED -> Stage.PAUSED
        Phase.RUNNING -> {
            val e = elapsedNs(nowNs)
            when {
                e < durationNs -> Stage.RUNNING
                e < durationNs + RING_LIMIT_NS -> Stage.RINGING
                else -> Stage.EXPIRED
            }
        }
    }

    /** elapsedRealtime when it reaches zero (only meaningful while running). */
    val endNs get() = zeroNs + durationNs

    /** Wall clock when it reaches zero (only meaningful while running). */
    val endWallMs get() = zeroWallMs + durationNs / 1_000_000L

    /** Start, or resume from a pause exactly where it stopped. */
    fun start(nowNs: Long, nowWallMs: Long): TimerState {
        if (running) return this
        val already = if (phase == Phase.PAUSED) pausedNs else 0L
        return TimerState(Phase.RUNNING, durationNs, nowNs - already, 0L, nowWallMs - already / 1_000_000L, already)
    }

    /** Pause while counting down (a ringing timer can only be stopped). */
    fun pause(nowNs: Long): TimerState =
        if (stage(nowNs) == Stage.RUNNING) TimerState(Phase.PAUSED, durationNs, pausedNs = elapsedNs(nowNs)) else this

    /** Back to idle; the duration is kept for the next start. */
    fun stop(): TimerState = TimerState(durationNs = durationNs)

    /** Change the duration (only while idle). */
    fun withDuration(ns: Long): TimerState =
        if (phase == Phase.IDLE) copy(durationNs = ns.coerceIn(MIN_DURATION_NS, MAX_DURATION_NS)) else this

    /** A running timer whose start lies in the future dates from before a reboot. */
    fun sanitized(nowNs: Long): TimerState = if (running && zeroNs > nowNs) stop() else this

    companion object {
        const val SEC = 1_000_000_000L
        const val MIN_DURATION_NS = 5 * SEC
        const val MAX_DURATION_NS = (99 * 60 + 59) * SEC
        const val DEFAULT_DURATION_NS = 5 * 60 * SEC
        /** A ringing timer stops by itself after this time (battery, forgotten watch). */
        const val RING_LIMIT_NS = 5 * 60 * SEC
    }
}

/** Persists the timer in the shared settings file (so the tile, app and service agree). */
class TimerStore(context: Context) {
    private val prefs = TickSettings(context).prefs

    fun state(): TimerState {
        val phase = TimerState.Phase.entries.getOrElse(prefs.getInt(KEY_PHASE, 0)) { TimerState.Phase.IDLE }
        return TimerState(
            phase,
            prefs.getLong(KEY_DURATION, TimerState.DEFAULT_DURATION_NS),
            prefs.getLong(KEY_ZERO, 0L),
            prefs.getLong(KEY_PAUSED, 0L),
            prefs.getLong(KEY_ZERO_WALL, 0L),
            prefs.getLong(KEY_FROM, 0L),
        ).sanitized(SystemClock.elapsedRealtimeNanos())
    }

    private fun save(s: TimerState): TimerState {
        // commit(): the service and the tiles read the new state right after this call
        prefs.edit()
            .putInt(KEY_PHASE, s.phase.ordinal)
            .putLong(KEY_DURATION, s.durationNs)
            .putLong(KEY_ZERO, s.zeroNs)
            .putLong(KEY_PAUSED, s.pausedNs)
            .putLong(KEY_ZERO_WALL, s.zeroWallMs)
            .putLong(KEY_FROM, s.fromNs)
            .commit()
        return s
    }

    fun start(): TimerState = save(state().start(SystemClock.elapsedRealtimeNanos(), System.currentTimeMillis()))

    fun pause(): TimerState = save(state().pause(SystemClock.elapsedRealtimeNanos()))

    fun stop(): TimerState = save(state().stop())

    fun setDuration(ns: Long): TimerState = save(state().withDuration(ns))

    companion object {
        const val KEY_PHASE = "tm_phase"
        const val KEY_DURATION = "tm_duration_ns"
        const val KEY_ZERO = "tm_zero_ns"
        const val KEY_PAUSED = "tm_paused_ns"
        const val KEY_ZERO_WALL = "tm_zero_wall_ms"
        const val KEY_FROM = "tm_from_ns"
        /** Nullable element type: SharedPreferences listeners receive a nullable key. */
        val KEYS: Set<String?> = setOf(KEY_PHASE, KEY_DURATION, KEY_ZERO, KEY_PAUSED, KEY_ZERO_WALL, KEY_FROM)
    }
}
