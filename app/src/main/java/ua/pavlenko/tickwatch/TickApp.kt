package ua.pavlenko.tickwatch

import android.app.Application
import android.content.SharedPreferences
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.service.TickState
import ua.pavlenko.tickwatch.service.TickStatus
import ua.pavlenko.tickwatch.tile.TickTileService
import ua.pavlenko.tickwatch.tile.TimerTileService

/**
 * Keeps the tiles up to date. An update is requested only when something visible on a
 * tile changes (on/off, rhythm, sound, pause reason, stopwatch/timer state), not on every
 * screen wake - otherwise the system starts throttling tile updates.
 */
class TickApp : Application() {

    private var lastTileSignature: String? = null
    private var lastTimerSignature: String? = null

    private val statusListener: (TickState) -> Unit = { refreshTile() }

    // SharedPreferences holds listeners weakly - keep a strong reference in a field
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshTile() }

    override fun onCreate() {
        super.onCreate()
        TickStatus.addListener(statusListener)
        TickSettings(this).prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private fun refreshTile() {
        val sig = TickTileService.signature(this)
        if (sig != lastTileSignature) {
            lastTileSignature = sig
            TickTileService.requestUpdate(this)
        }
        val timerSig = TimerTileService.signature(this)
        if (timerSig != lastTimerSignature) {
            lastTimerSignature = timerSig
            TimerTileService.requestUpdate(this)
        }
    }
}
