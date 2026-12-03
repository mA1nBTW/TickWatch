package ua.pavlenko.tickwatch.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.util.Log

/**
 * Battery protection decision, pure logic (unit-tested).
 *
 * Normal ticking pauses below [thresholdPct] or while the system battery saver is on
 * (if [followSaver]). It comes back only [MARGIN_PCT] above the threshold, or at once on
 * the charger - so it never flickers on and off at the boundary. thresholdPct = 0: off.
 */
class BatteryGuard {
    var blocked = false
        private set

    fun update(levelPct: Int, charging: Boolean, saverOn: Boolean, thresholdPct: Int, followSaver: Boolean): Boolean {
        blocked = when {
            charging -> false
            followSaver && saverOn -> true
            thresholdPct <= 0 || levelPct < 0 -> false
            blocked -> levelPct < thresholdPct + MARGIN_PCT
            else -> levelPct < thresholdPct
        }
        return blocked
    }

    companion object {
        const val MARGIN_PCT = 5
    }
}

/**
 * Battery level, charging and battery saver, read on demand (one call, no polling).
 * While the screen is on or sound plays, changes are also delivered as they happen;
 * otherwise nothing is registered, so the protection costs nothing in standby.
 */
class BatteryMonitor(private val context: Context, private val onChange: () -> Unit) {

    data class Snapshot(val levelPct: Int, val charging: Boolean, val saverOn: Boolean)

    private val pm = context.getSystemService(PowerManager::class.java)
    private var watching = false
    private var lastLevel = -1
    private var lastCharging = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                // Sent also for voltage/temperature changes: react to level/charging only
                val s = read(intent)
                if (s.levelPct == lastLevel && s.charging == lastCharging) return
            }
            onChange()
        }
    }

    fun snapshot(): Snapshot {
        val sticky = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read battery state", e)
            null
        }
        val s = if (sticky != null) read(sticky) else Snapshot(-1, false, false)
        lastLevel = s.levelPct
        lastCharging = s.charging
        return s.copy(saverOn = pm?.isPowerSaveMode == true)
    }

    private fun read(i: Intent): Snapshot {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        val charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return Snapshot(pct, charging, false)
    }

    /** Receive changes only while it matters (screen on or sound playing). */
    fun watch(on: Boolean) {
        if (on == watching) return
        watching = on
        if (on) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_BATTERY_CHANGED)
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            }
            registerSystemReceiver(context, receiver, filter)
        } else {
            try {
                context.unregisterReceiver(receiver)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private companion object {
        const val TAG = "BatteryMonitor"
    }
}
