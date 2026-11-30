package ua.pavlenko.tickwatch.service

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log

/**
 * Watches the modes in which the watch must stay silent:
 *  - Do Not Disturb (Galaxy Watch Bedtime mode turns it on as well);
 *  - sound mode "Mute". "Vibrate" does NOT silence ticking;
 *  - Theater and Bedtime via Wear OS global flags, if the firmware sets them;
 *  - a call or an incoming call on the watch.
 */
class SilenceMonitor(private val context: Context, private val onChange: () -> Unit) {

    private val nm = context.getSystemService(NotificationManager::class.java)
    private val am = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var modeListener: Any? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) = onChange()
    }

    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = this@SilenceMonitor.onChange()
    }

    fun currentReason(): TickReason? {
        val filter = nm?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
        if (filter != NotificationManager.INTERRUPTION_FILTER_ALL &&
            filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        ) return TickReason.DND
        if (readGlobal(KEY_THEATER) == 1) return TickReason.THEATER
        if (readGlobal(KEY_BEDTIME) == 1) return TickReason.BEDTIME
        if (am?.ringerMode == AudioManager.RINGER_MODE_SILENT) return TickReason.MUTE
        if (am != null && am.mode != AudioManager.MODE_NORMAL) return TickReason.CALL
        return null
    }

    /** A call or an incoming call: the only thing that silences a running stopwatch. */
    fun inCall(): Boolean = am != null && am.mode != AudioManager.MODE_NORMAL

    fun register() {
        if (registered) return
        registered = true
        val filter = IntentFilter().apply {
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
        }
        registerSystemReceiver(context, receiver, filter)
        for (key in listOf(KEY_THEATER, KEY_BEDTIME)) {
            try {
                context.contentResolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot observe $key", e)
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && am != null) {
            val l = AudioManager.OnModeChangedListener { onChange() }
            am.addOnModeChangedListener(context.mainExecutor, l)
            modeListener = l
        }
    }

    fun unregister() {
        if (!registered) return
        registered = false
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }
        context.contentResolver.unregisterContentObserver(observer)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            (modeListener as? AudioManager.OnModeChangedListener)?.let { am?.removeOnModeChangedListener(it) }
        }
        modeListener = null
    }

    private fun readGlobal(key: String): Int = try {
        Settings.Global.getInt(context.contentResolver, key, 0)
    } catch (e: Exception) {
        // Hidden keys may be unreadable on some firmware - then they are simply ignored
        0
    }

    private companion object {
        const val TAG = "SilenceMonitor"
        const val KEY_THEATER = "theater_mode_on"
        const val KEY_BEDTIME = "bedtime_mode"
    }
}

/**
 * Registers a receiver for system broadcasts. These broadcasts are protected (other apps
 * cannot send them), so RECEIVER_EXPORTED is safe and guarantees delivery on all versions.
 */
fun registerSystemReceiver(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
    } else {
        context.registerReceiver(receiver, filter)
    }
}
