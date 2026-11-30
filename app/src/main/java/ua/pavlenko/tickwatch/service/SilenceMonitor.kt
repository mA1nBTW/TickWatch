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
 * Следит за режимами, в которых часы должны молчать:
 *  - «Не беспокоить» (на Galaxy Watch его же включает режим «Сон»);
 *  - режим звука «Без звука» (Mute). Режим «Вибрация» тиканье НЕ глушит;
 *  - «Театр» и «Сон» через системные флаги Wear OS - если прошивка их выставляет;
 *  - звонок или входящий вызов на часах.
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
        // Скрытые ключи могут быть недоступны на некоторых прошивках - тогда просто не учитываем
        0
    }

    private companion object {
        const val TAG = "SilenceMonitor"
        const val KEY_THEATER = "theater_mode_on"
        const val KEY_BEDTIME = "bedtime_mode"
    }
}

/**
 * Регистрация приёмника системных broadcast'ов. Эти события защищены системой
 * (подделать их другое приложение не может), поэтому RECEIVER_EXPORTED безопасен
 * и гарантирует доставку на всех версиях.
 */
fun registerSystemReceiver(context: Context, receiver: BroadcastReceiver, filter: IntentFilter) {
    if (android.os.Build.VERSION.SDK_INT >= 33) {
        context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
    } else {
        context.registerReceiver(receiver, filter)
    }
}
