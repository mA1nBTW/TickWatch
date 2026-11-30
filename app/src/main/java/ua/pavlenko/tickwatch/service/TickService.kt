package ua.pavlenko.tickwatch.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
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
 * Foreground service: alive while ticking is enabled, decides when to make sound.
 *
 * Sound plays only when all of these hold: ticking is enabled, the screen is lit
 * (not AOD) - unless the user enabled "tick with screen off" - and no silent mode is
 * active. While the screen is dark (and that option is off) the service does nothing
 * and is woken only by system events (display state / screen on).
 */
class TickService : Service() {

    private lateinit var settings: TickSettings
    private lateinit var engine: TickEngine
    private lateinit var silence: SilenceMonitor
    private lateinit var screen: ScreenMonitor
    private val main = Handler(Looper.getMainLooper())

    private var initialized = false
    private var audioError = false
    private var lastReason: TickReason? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TickSettings.KEY_ENABLED) {
            if (!settings.enabled) stopSelf()
        } else {
            engine.updateConfig(settings.config())
            if (key == TickSettings.KEY_SCREEN_OFF) evaluate()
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
            it.onError = { e ->
                TickLog.add("audio error: ${e.javaClass.simpleName}: ${e.message}")
                main.post { audioError = true; evaluate() }
            }
        }
        silence = SilenceMonitor(this) { evaluate() }
        screen = ScreenMonitor(this) { active ->
            if (active) audioError = false // retry after an audio error on the next wake
            evaluate()
        }
        settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        silence.register()
        screen.register()
        initialized = true
        TickLog.add("service started")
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
            settings.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
            silence.unregister()
            screen.unregister()
            engine.stop()
            holdWakeLock(false)
            TickLog.add("service stopped")
        }
        TickStatus.publish(TickState(serviceRunning = false, reason = TickReason.OFF))
        super.onDestroy()
    }

    private fun evaluate() {
        if (!initialized) return
        val screenOn = screen.isActive()
        val reason = when {
            !settings.enabled -> TickReason.OFF
            audioError -> TickReason.ERROR
            !screenOn && !settings.tickWhenScreenOff -> TickReason.SCREEN_OFF
            else -> silence.currentReason() ?: TickReason.PLAYING
        }
        if (reason == TickReason.PLAYING) engine.start(settings.config()) else engine.stop()
        // With the screen off the CPU may sleep and starve the audio thread; keep it awake
        // only while we are actually ticking in the dark.
        holdWakeLock(reason == TickReason.PLAYING && !screenOn)
        if (reason != lastReason) {
            lastReason = reason
            TickLog.add("state: $reason")
        }
        TickStatus.publish(TickState(serviceRunning = true, reason = reason))
    }

    private fun holdWakeLock(hold: Boolean) {
        val wl = wakeLock ?: (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TickWatch:ticking")
            .also { it.setReferenceCounted(false); wakeLock = it }
        if (hold && !wl.isHeld) {
            wl.acquire()
            TickLog.add("wake lock on (screen off)")
        } else if (!hold && wl.isHeld) {
            wl.release()
            TickLog.add("wake lock off")
        }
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
        // e.g. ForegroundServiceStartNotAllowedException when started from the background
        Log.e(TAG, "Cannot enter foreground", e)
        TickLog.add("cannot start foreground service: ${e.javaClass.simpleName}")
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
