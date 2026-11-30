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
import android.media.AudioAttributes
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.audio.TickEngine
import ua.pavlenko.tickwatch.data.StopwatchState
import ua.pavlenko.tickwatch.data.StopwatchStore
import ua.pavlenko.tickwatch.data.TickConfig
import ua.pavlenko.tickwatch.data.TickSettings
import ua.pavlenko.tickwatch.ui.MainActivity
import ua.pavlenko.tickwatch.ui.StopwatchActivity

/**
 * Foreground service: alive while ticking is enabled or the stopwatch runs; decides when
 * to make sound.
 *
 * Normal ticking plays when it is enabled, no silent mode is active and the screen is lit -
 * or for the chosen time after it goes off (then the ticks fade out), or always.
 *
 * A running stopwatch was started on purpose, so it ignores the screen and the silent
 * modes; only a call pauses its sound (the time keeps counting).
 *
 * While the screen is dark and nothing plays, the service does nothing and is woken only
 * by system events (display state / screen on).
 */
class TickService : Service() {

    private lateinit var settings: TickSettings
    private lateinit var stopwatch: StopwatchStore
    private lateinit var engine: TickEngine
    private lateinit var silence: SilenceMonitor
    private lateinit var screen: ScreenMonitor
    private val main = Handler(Looper.getMainLooper())
    private var vibrator: Vibrator? = null

    private var initialized = false
    private var audioError = false
    private var lastReason: TickReason? = null
    private var wakeLock: PowerManager.WakeLock? = null

    /** Screen state seen by the last ScreenMonitor callback (to detect on -> off). */
    private var screenWasOn = true
    /** The screen is off, but we keep ticking for the chosen after-screen-off time. */
    private var graceActive = false
    /** The after-screen-off time is ending: the ticks are fading out. */
    private var graceFading = false

    private val graceFade = Runnable {
        if (graceActive) {
            graceFading = true
            engine.fadeOut(graceFadeMs)
        }
    }
    private val graceExpire = Runnable {
        graceActive = false
        graceFading = false
        TickLog.add("after-screen-off time is over")
        evaluate()
    }
    private var graceFadeMs = TickEngine.FADE_OUT_MS

    private val vibrateMinute = Runnable {
        if (stopwatch.state().running) vibrate()
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            TickSettings.KEY_ENABLED -> if (!shouldRun()) stopSelf() else evaluate()
            in StopwatchStore.KEYS -> {
                if (!shouldRun()) {
                    stopSelf()
                } else {
                    evaluate()
                    updateNotification()
                }
            }
            else -> {
                engine.updateConfig(currentConfig())
                evaluate()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = TickSettings(this)
        stopwatch = StopwatchStore(this)
        if (!enterForeground()) {
            settings.enabled = false
            stopSelf()
            return
        }
        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(VIBRATOR_SERVICE) as? Vibrator
        }
        engine = TickEngine(this).also {
            it.onError = { e ->
                TickLog.add("audio error: ${e.javaClass.simpleName}: ${e.message}")
                main.post { audioError = true; evaluate() }
            }
            // Vibrate exactly when the minute gong is heard (uptimeMillis = System.nanoTime base)
            it.onMinuteMark = { monoNs -> main.postAtTime(vibrateMinute, monoNs / 1_000_000L) }
        }
        silence = SilenceMonitor(this) { evaluate() }
        screen = ScreenMonitor(this) { active -> onScreen(active) }
        screenWasOn = screen.isActive()
        settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        silence.register()
        screen.register()
        initialized = true
        TickLog.add("service started")
        evaluate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!initialized) return START_NOT_STICKY
        if (intent?.action == ACTION_STOP) settings.enabled = false
        if (!shouldRun()) {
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
            main.removeCallbacksAndMessages(null)
            engine.stop()
            holdWakeLock(false)
            TickLog.add("service stopped")
        }
        TickStatus.publish(TickState(serviceRunning = false, reason = TickReason.OFF))
        super.onDestroy()
    }

    private fun shouldRun(): Boolean = settings.enabled || stopwatch.state().running

    private fun currentConfig(sw: StopwatchState = stopwatch.state()): TickConfig =
        settings.config().copy(
            stopwatchZeroNs = if (sw.running) sw.zeroNs else null,
            stopwatchFromNs = sw.fromNs,
        )

    private fun onScreen(active: Boolean) {
        if (active) {
            audioError = false // retry after an audio error on the next wake
            endGrace()
        } else if (screenWasOn) {
            beginGrace()
        }
        screenWasOn = active
        evaluate()
    }

    /** The screen just went off: keep normal ticking for the chosen time, then fade out. */
    private fun beginGrace() {
        endGrace()
        val secs = settings.afterScreenOffS
        if (secs <= 0 || lastReason != TickReason.PLAYING) return // 0 s, "always", or not ticking
        val totalMs = secs * 1000L
        graceFadeMs = minOf(TickEngine.FADE_OUT_MS, totalMs)
        graceActive = true
        main.postDelayed(graceFade, totalMs - graceFadeMs)
        main.postDelayed(graceExpire, totalMs)
        TickLog.add("screen off: ticking $secs s more")
    }

    private fun endGrace() {
        main.removeCallbacks(graceFade)
        main.removeCallbacks(graceExpire)
        graceActive = false
        graceFading = false
    }

    private fun evaluate() {
        if (!initialized) return
        val sw = stopwatch.state()
        val screenOn = screen.isActive()
        val always = settings.afterScreenOffS == TickSettings.ALWAYS
        val reason = when {
            !settings.enabled && !sw.running -> TickReason.OFF
            audioError -> TickReason.ERROR
            sw.running -> if (silence.inCall()) TickReason.CALL else TickReason.STOPWATCH
            !screenOn && !always && !graceActive -> TickReason.SCREEN_OFF
            else -> silence.currentReason() ?: TickReason.PLAYING
        }
        val playing = reason == TickReason.PLAYING || reason == TickReason.STOPWATCH
        if (playing) {
            engine.start(currentConfig(sw))
            // Keep fading out only at the end of the after-screen-off time of normal ticking
            if (!(graceFading && reason == TickReason.PLAYING)) engine.fadeIn()
        } else {
            engine.stop()
            if (graceActive) endGrace()
        }
        // With the screen off the CPU may sleep and starve the audio thread; keep it awake
        // only while we are actually making sound in the dark.
        holdWakeLock(playing && !screenOn)
        if (reason != lastReason) {
            lastReason = reason
            TickLog.add("state: $reason")
        }
        TickStatus.publish(TickState(serviceRunning = true, reason = reason))
    }

    private fun vibrate() {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = VibrationEffect.createOneShot(MINUTE_VIBRATION_MS, VibrationEffect.DEFAULT_AMPLITUDE)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                v.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vibration failed", e)
        }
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

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.w(TAG, "Cannot update notification", e)
        }
    }

    private fun buildNotification(): Notification {
        val sw = StopwatchStore(this).state()
        val target = if (sw.active) StopwatchActivity::class.java else MainActivity::class.java
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, TickService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tick)
            .setContentIntent(open)
            .setOngoing(true)
            .setLocalOnly(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        when {
            sw.running -> b.setContentTitle(getString(R.string.stopwatch_title))
                .setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(sw.zeroWallMs)
            sw.active -> b.setContentTitle(getString(R.string.stopwatch_title))
                .setContentText(getString(R.string.stopwatch_paused_at, formatElapsed(sw.elapsedNs(SystemClock.elapsedRealtimeNanos()))))
            else -> b.setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stop),
                        getString(R.string.action_turn_off), stop,
                    ).build()
                )
        }
        return b.build()
    }

    companion object {
        const val ACTION_STOP = "ua.pavlenko.tickwatch.action.STOP"
        private const val TAG = "TickService"
        private const val CHANNEL_ID = "ticking"
        private const val NOTIFICATION_ID = 1
        private const val MINUTE_VIBRATION_MS = 120L

        /** "m:ss" for a stopwatch reading (minutes keep counting past 59). */
        fun formatElapsed(ns: Long): String {
            val totalS = ns / 1_000_000_000L
            return "%d:%02d".format(totalS / 60, totalS % 60)
        }
    }
}
