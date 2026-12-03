package ua.pavlenko.tickwatch.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import ua.pavlenko.tickwatch.data.StopwatchState
import ua.pavlenko.tickwatch.data.StopwatchStore
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.data.TimerState
import ua.pavlenko.tickwatch.data.TimerStore

/** Single entry point for ticking, the stopwatch and the timer, used by the app and the tiles. */
object TickController {
    private const val TAG = "TickController"
    private const val START_GRACE_MS = 3_000L

    /** When the service was last asked to start (it starts asynchronously). */
    @Volatile private var lastStartRequestAt = 0L

    private fun startPending(): Boolean =
        SystemClock.elapsedRealtime() - lastStartRequestAt < START_GRACE_MS

    /** Whether ticking is actually on (service running or about to start). */
    fun isOn(context: Context): Boolean =
        TickSettings(context).enabled && (TickStatus.current.serviceRunning || startPending())

    /**
     * The "enabled" flag is persisted, but the service does not start after a reboot
     * (no autostart by design). So the tile and the app never show ON while the watch is
     * silent, the flag is brought in line with reality. A stopwatch or timer that cannot be
     * running any more (the watch restarted) is reset.
     */
    fun syncState(context: Context) {
        val s = TickSettings(context)
        val running = TickStatus.current.serviceRunning || startPending()
        if (s.enabled && !running) s.enabled = false
        val store = StopwatchStore(context)
        val sw = store.state()
        if (sw.running && !running) store.reset()
        val timers = TimerStore(context)
        if (timers.state().running && !running) timers.stop()
    }

    /** @return true if the resulting state matches the requested one. */
    fun setEnabled(context: Context, on: Boolean): Boolean {
        val s = TickSettings(context)
        if (!on) {
            s.enabled = false // the service stops itself unless the stopwatch is running
            return true
        }
        s.enabled = true
        if (startService(context)) return true
        s.enabled = false
        return false
    }

    /** @return the new state (true = on). */
    fun toggle(context: Context): Boolean {
        val target = !isOn(context)
        val ok = setEnabled(context, target)
        return if (ok) target else !target
    }

    /**
     * Start or resume the stopwatch if it is not running, pause it if it is. Must be called
     * from the foreground (an activity): starting the service needs it.
     */
    fun stopwatchStartPause(context: Context): StopwatchState {
        val store = StopwatchStore(context)
        if (store.state().running) return store.pause()
        val started = store.start()
        if (!startService(context)) {
            TickLog.add("stopwatch: cannot start the service")
        }
        return started
    }

    fun stopwatchReset(context: Context): StopwatchState = StopwatchStore(context).reset()

    /**
     * The timer's main button: start or resume; pause while counting down; stop while
     * ringing. Must be called from the foreground (an activity).
     */
    fun timerMain(context: Context): TimerState {
        val store = TimerStore(context)
        val s = store.state()
        return when (s.stage(SystemClock.elapsedRealtimeNanos())) {
            TimerState.Stage.RUNNING -> store.pause()
            TimerState.Stage.RINGING, TimerState.Stage.EXPIRED -> store.stop()
            TimerState.Stage.IDLE, TimerState.Stage.PAUSED -> {
                val started = store.start()
                if (!startService(context)) TickLog.add("timer: cannot start the service")
                started
            }
        }
    }

    fun timerStop(context: Context): TimerState = TimerStore(context).stop()

    /** Change the duration of an idle timer by [deltaNs] (the tile's -1 / +1 min buttons). */
    fun timerAdjust(context: Context, deltaNs: Long): TimerState {
        val store = TimerStore(context)
        return store.setDuration(store.state().durationNs + deltaNs)
    }

    fun timerSetDuration(context: Context, ns: Long): TimerState = TimerStore(context).setDuration(ns)

    private fun startService(context: Context): Boolean {
        lastStartRequestAt = SystemClock.elapsedRealtime()
        return try {
            context.startForegroundService(Intent(context, TickService::class.java))
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start service", e)
            lastStartRequestAt = 0L
            false
        }
    }
}
