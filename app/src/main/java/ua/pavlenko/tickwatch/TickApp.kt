package ua.pavlenko.tickwatch

import android.app.Application
import android.content.SharedPreferences
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.service.TickState
import ua.pavlenko.tickwatch.service.TickStatus
import ua.pavlenko.tickwatch.tile.TickTileService

/**
 * Держит плитку в актуальном состоянии. Обновление запрашиваем только когда меняется
 * то, что на ней видно (вкл/выкл, ритм, звук, причина паузы), а не на каждое
 * включение экрана - иначе система начнёт троттлить обновления.
 */
class TickApp : Application() {

    private var lastTileSignature: String? = null

    private val statusListener: (TickState) -> Unit = { refreshTile() }

    // SharedPreferences хранит слушателей по слабой ссылке - держим поле
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshTile() }

    override fun onCreate() {
        super.onCreate()
        TickStatus.addListener(statusListener)
        TickSettings(this).prefs.registerOnSharedPreferenceChangeListener(prefListener)
    }

    private fun refreshTile() {
        val sig = TickTileService.signature(this)
        if (sig == lastTileSignature) return
        lastTileSignature = sig
        TickTileService.requestUpdate(this)
    }
}
