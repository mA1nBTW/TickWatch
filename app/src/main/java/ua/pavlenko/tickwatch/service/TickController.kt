package ua.pavlenko.tickwatch.service

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import ua.pavlenko.tickwatch.data.TickSettings

/** Единая точка включения/выключения для приложения и плитки. */
object TickController {
    private const val TAG = "TickController"
    private const val START_GRACE_MS = 3_000L

    /** Когда последний раз просили запустить сервис (он стартует асинхронно). */
    @Volatile private var lastStartRequestAt = 0L

    private fun startPending(): Boolean =
        SystemClock.elapsedRealtime() - lastStartRequestAt < START_GRACE_MS

    /** Включено ли тиканье по факту (сервис работает или вот-вот запустится). */
    fun isOn(context: Context): Boolean =
        TickStatus.current.serviceRunning || (TickSettings(context).enabled && startPending())

    /**
     * Флаг "включено" хранится на диске, а сервис после перезагрузки часов не запускается
     * (автозапуска нет). Чтобы плитка и экран не показывали "ВКЛ", когда часы молчат,
     * приводим флаг в соответствие с реальностью.
     */
    fun syncState(context: Context) {
        val s = TickSettings(context)
        if (s.enabled && !TickStatus.current.serviceRunning && !startPending()) s.enabled = false
    }

    /** @return true, если итоговое состояние совпадает с запрошенным. */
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

    /** @return новое состояние (true = включено). */
    fun toggle(context: Context): Boolean {
        val target = !isOn(context)
        val ok = setEnabled(context, target)
        return if (ok) target else !target
    }
}
