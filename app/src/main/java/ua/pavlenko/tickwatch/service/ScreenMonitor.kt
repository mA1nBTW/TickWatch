package ua.pavlenko.tickwatch.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Display

/**
 * Determines whether the watch screen is really lit (not AOD, not off).
 *
 * Why two signals: pressing a button makes the watch "interactive" and the system sends
 * ACTION_SCREEN_ON. Raise-to-wake on Galaxy Watch can light the display WITHOUT entering the
 * interactive state, so no broadcast arrives. The physical display state from DisplayManager
 * covers that case: STATE_ON = lit, STATE_DOZE / STATE_DOZE_SUSPEND = always-on display (AOD),
 * STATE_OFF = dark. The screen counts as active if either signal says so.
 */
class ScreenMonitor(private val context: Context, private val onChange: (active: Boolean) -> Unit) {

    private val dm = context.getSystemService(DisplayManager::class.java)
    private val pm = context.getSystemService(PowerManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registered = false
    private var lastActive: Boolean? = null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) check("display")
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            check(if (intent.action == Intent.ACTION_SCREEN_ON) "SCREEN_ON" else "SCREEN_OFF")
        }
    }

    fun displayState(): Int = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.state ?: Display.STATE_UNKNOWN

    fun isInteractive(): Boolean = pm?.isInteractive ?: true

    fun isActive(): Boolean {
        val s = displayState()
        return s == Display.STATE_ON || s == Display.STATE_VR || isInteractive()
    }

    fun describe(): String = "display=${stateName(displayState())}, interactive=${isInteractive()}"

    fun register() {
        if (registered) return
        registered = true
        dm?.registerDisplayListener(displayListener, handler)
        registerSystemReceiver(context, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        lastActive = isActive()
        TickLog.add("screen: ${describe()}")
    }

    fun unregister() {
        if (!registered) return
        registered = false
        dm?.unregisterDisplayListener(displayListener)
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun check(source: String) {
        val active = isActive()
        if (active == lastActive) return
        lastActive = active
        TickLog.add("screen ${if (active) "ON" else "OFF"} via $source (${describe()})")
        onChange(active)
    }

    companion object {
        fun stateName(s: Int): String = when (s) {
            Display.STATE_ON -> "ON"
            Display.STATE_OFF -> "OFF"
            Display.STATE_DOZE -> "DOZE(AOD)"
            Display.STATE_DOZE_SUSPEND -> "DOZE_SUSPEND(AOD)"
            Display.STATE_VR -> "VR"
            Display.STATE_ON_SUSPEND -> "ON_SUSPEND"
            else -> "UNKNOWN($s)"
        }
    }
}
