package ua.pavlenko.tickwatch.ui

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.service.TickController

/**
 * Invisible activity behind the tile button.
 * A foreground service may only be started from the foreground, so the tile opens this
 * activity: it toggles ticking and closes immediately.
 */
class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wantedOn = !TickController.isOn(this)
        val nowOn = TickController.toggle(this)
        val msg = when {
            nowOn -> R.string.toast_on
            wantedOn -> R.string.toast_failed
            else -> R.string.toast_off
        }
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}
