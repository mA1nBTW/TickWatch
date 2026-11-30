package ua.pavlenko.tickwatch.ui

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.service.TickController

/**
 * Invisible activity behind the tile buttons.
 * A foreground service may only be started from the foreground, so the tile opens this
 * activity: it performs the command and closes immediately.
 */
class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.getStringExtra(EXTRA_COMMAND)) {
            CMD_STOPWATCH -> TickController.stopwatchStartPause(this)
            CMD_STOPWATCH_RESET -> TickController.stopwatchReset(this)
            else -> toggleTicking()
        }
        finish()
    }

    private fun toggleTicking() {
        val wantedOn = !TickController.isOn(this)
        val nowOn = TickController.toggle(this)
        val msg = when {
            nowOn -> R.string.toast_on
            wantedOn -> R.string.toast_failed
            else -> R.string.toast_off
        }
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val EXTRA_COMMAND = "command"
        const val CMD_STOPWATCH = "stopwatch"
        const val CMD_STOPWATCH_RESET = "stopwatch_reset"
    }
}
