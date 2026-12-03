package ua.pavlenko.tickwatch.service

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import ua.pavlenko.tickwatch.R
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

/** Why ticking is currently audible or silent. */
enum class TickReason(@StringRes val text: Int, val isPause: Boolean) {
    OFF(R.string.reason_off, false),
    PLAYING(R.string.reason_playing, false),
    STOPWATCH(R.string.reason_stopwatch, false),
    TIMER(R.string.reason_timer, false),
    TIMER_RINGING(R.string.reason_timer_ringing, false),
    BATTERY(R.string.reason_battery, true),
    SCREEN_OFF(R.string.reason_screen_off, false),
    DND(R.string.reason_dnd, true),
    MUTE(R.string.reason_mute, true),
    THEATER(R.string.reason_theater, true),
    BEDTIME(R.string.reason_bedtime, true),
    CALL(R.string.reason_call, true),
    ERROR(R.string.reason_error, true),
}

data class TickState(val serviceRunning: Boolean, val reason: TickReason)

/**
 * Process-wide current state. The service publishes, the UI and the tile read.
 * publish() is called on the main thread; listeners run on it too.
 */
object TickStatus {
    @Volatile
    var current = TickState(serviceRunning = false, reason = TickReason.OFF)
        private set

    private val listeners = CopyOnWriteArraySet<(TickState) -> Unit>()

    fun publish(state: TickState) {
        if (state == current) return
        current = state
        listeners.forEach { it(state) }
    }

    fun addListener(l: (TickState) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (TickState) -> Unit) {
        listeners.remove(l)
    }
}

/**
 * Small in-memory event log shown in the app under "Diagnostics".
 * Makes it possible to see exactly what the system reported (screen state, pauses, errors)
 * when the watch does not tick when expected. Kept in memory only, last [MAX] entries.
 */
object TickLog {
    private const val MAX = 40
    private val entries = ArrayDeque<String>()
    private val listeners = CopyOnWriteArraySet<(List<String>) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val time = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun add(text: String) {
        val snapshot: List<String>
        synchronized(this) {
            entries.addFirst("${time.format(Date())}  $text")
            while (entries.size > MAX) entries.removeLast()
            snapshot = entries.toList()
        }
        main.post { listeners.forEach { it(snapshot) } }
    }

    fun snapshot(): List<String> = synchronized(this) { entries.toList() }

    fun addListener(l: (List<String>) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (List<String>) -> Unit) {
        listeners.remove(l)
    }
}
