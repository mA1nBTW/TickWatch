package ua.pavlenko.tickwatch.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.audio.TickEngine
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.ui.MainActivity

/**
 * Foreground-сервис: живёт, пока тиканье включено, и решает, когда звучать.
 *
 * Звучит, только если одновременно: тиканье включено + экран активен (не AOD) +
 * нет режима тишины. При выключенном экране сервис спит и ничего не делает:
 * просыпается только от системного события "экран включён".
 */
class TickService : Service() {

    private lateinit var settings: TickSettings
    private lateinit var engine: TickEngine
    private lateinit var silence: SilenceMonitor
    private val main = Handler(Looper.getMainLooper())

    private var initialized = false
    private var screenOn = true
    private var audioError = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    audioError = false // повторная попытка после ошибки звука
                }
                Intent.ACTION_SCREEN_OFF -> screenOn = false
            }
            evaluate()
        }
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TickSettings.KEY_ENABLED) {
            if (!settings.enabled) stopSelf()
        } else {
            engine.updateConfig(settings.config())
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = TickSettings(this)
        if (!enterForeground()) {
            settings.enabled = false
            stopSelf()
            return
        }
        engine = TickEngine(this).also {
            it.onError = { main.post { audioError = true; evaluate() } }
        }
        silence = SilenceMonitor(this) { evaluate() }
        screenOn = getSystemService(PowerManager::class.java)?.isInteractive ?: true

        registerSystemReceiver(this, screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        })
        settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        silence.register()
        initialized = true
        evaluate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!initialized) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP || !settings.enabled) {
            settings.enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        evaluate()
        return START_STICKY
    }

    override fun onDestroy() {
        if (initialized) {
            initialized = false
            try {
                unregisterReceiver(screenReceiver)
            } catch (_: IllegalArgumentException) {
            }
            settings.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            silence.unregister()
            engine.stop()
        }
        TickStatus.publish(TickState(serviceRunning = false, reason = TickReason.OFF))
        super.onDestroy()
    }

    private fun evaluate() {
        if (!initialized) return
        val reason = when {
            !settings.enabled -> TickReason.OFF
            audioError -> TickReason.ERROR
            !screenOn -> TickReason.SCREEN_OFF
            else -> silence.currentReason() ?: TickReason.PLAYING
        }
        if (reason == TickReason.PLAYING) engine.start(settings.config()) else engine.stop()
        TickStatus.publish(TickState(serviceRunning = true, reason = reason))
    }

    private fun enterForeground(): Boolean = try {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_description)
                setShowBadge(false)
                setSound(null, null)
                enableVibration(false)
            }
        )
        startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        true
    } catch (e: Exception) {
        // Например, ForegroundServiceStartNotAllowedException при старте из фона
        Log.e(TAG, "Cannot enter foreground", e)
        false
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, TickService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tick)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setLocalOnly(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stop),
                    getString(R.string.action_turn_off), stop,
                ).build()
            )
            .build()
    }

    companion object {
        const val ACTION_STOP = "ua.pavlenko.tickwatch.action.STOP"
        private const val TAG = "TickService"
        private const val CHANNEL_ID = "ticking"
        private const val NOTIFICATION_ID = 1
    }
}
