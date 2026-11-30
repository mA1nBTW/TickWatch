package ua.pavlenko.tickwatch.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import ua.pavlenko.tickwatch.data.TickSettings

/** Single entry point for turning ticking on/off from the app and the tile. */
object TickController {
    private const val TAG = "TickController"
    private const val START_GRACE_MS = 3_000L

    /** When the service was last asked to start (it starts asynchronously). */
    @Volatile private var lastStartRequestAt = 0L

    private fun startPending(): Boolean =
        SystemClock.elapsedRealtime() - lastStartRequestAt < START_GRACE_MS

    /** Whether ticking is actually on (service running or about to start). */
    fun isOn(context: Context): Boolean =
        TickStatus.current.serviceRunning || (TickSettings(context).enabled && startPending())

    /**
     * The "enabled" flag is persisted, but the service does not start after a reboot
     * (no autostart by design). So the tile and the app never show ON while the watch is
     * silent, the flag is brought in line with reality.
     */
    fun syncState(context: Context) {
        val s = TickSettings(context)
        if (s.enabled && !TickStatus.current.serviceRunning && !startPending()) s.enabled = false
    }

    /** @return true if the resulting state matches the requested one. */
    fun setEnabled(context: Context, on: Boolean): Boolean {
        val s = TickSettings(context)
        val intent = Intent(context, TickService::class.java)
        if (!on) {
            s.enabled = false
            context.stopService(intent)
            return true
        }
        s.enabled = true
        lastStartRequestAt = SystemClock.elapsedRealtime()
        return try {
            context.startForegroundService(intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Cannot start service", e)
            s.enabled = false
            lastStartRequestAt = 0L
            false
        }
    }

    /** @return the new state (true = on). */
    fun toggle(context: Context): Boolean {
        val target = !isOn(context)
        val ok = setEnabled(context, target)
        return if (ok) target else !target
    }
}
