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
import ua.pavlenko.tickwatch.data.TimerState
import ua.pavlenko.tickwatch.data.TimerStore
import ua.pavlenko.tickwatch.ui.MainActivity
import ua.pavlenko.tickwatch.ui.StopwatchActivity
import ua.pavlenko.tickwatch.ui.TimerActivity

/**
 * Foreground service: alive while ticking is enabled or the stopwatch / timer runs;
 * decides when to make sound.
 *
 * Normal ticking plays when it is enabled, no silent mode is active, battery protection
 * allows it and the screen is lit - or for the chosen time after it goes off (then the
 * ticks fade out), or always.
 *
 * A running timer or stopwatch was started on purpose, so it ignores the screen, the
 * silent modes and battery protection; only a call pauses its sound (the time keeps
 * counting). The timer takes precedence over the stopwatch.
 *
 * While the screen is dark and nothing plays, the service does nothing and is woken only
 * by system events (display state / screen on).
 */
class TickService : Service() {

    private lateinit var settings: TickSettings
    private lateinit var stopwatch: StopwatchStore
    private lateinit var timer: TimerStore
    private lateinit var engine: TickEngine
    private lateinit var silence: SilenceMonitor
    private lateinit var screen: ScreenMonitor
    private lateinit var battery: BatteryMonitor
    private val guard = BatteryGuard()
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
        if (stopwatch.state().running && !timer.state().running) vibrate(MINUTE_PATTERN)
    }
    private val vibrateRing = Runnable {
        if (timer.state().stage(SystemClock.elapsedRealtimeNanos()) == TimerState.Stage.RINGING) vibrate(RING_PATTERN)
    }

    /** Timer reached zero or its ring limit: refresh state, tiles and notification. */
    private val timerMilestone = Runnable {
        evaluate()
        updateNotification()
        scheduleTimerMilestone()
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            TickSettings.KEY_ENABLED -> if (!shouldRun()) stopSelf() else evaluate()
            in StopwatchStore.KEYS, in TimerStore.KEYS -> {
                if (!shouldRun()) {
                    stopSelf()
                } else {
                    evaluate()
                    updateNotification()
                    scheduleTimerMilestone()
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
        timer = TimerStore(this)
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
            // Vibrate exactly when the gong / bell is heard (uptimeMillis = System.nanoTime base)
            it.onMinuteMark = { monoNs -> main.postAtTime(vibrateMinute, monoNs / 1_000_000L) }
            it.onTimerRing = { monoNs -> main.postAtTime(vibrateRing, monoNs / 1_000_000L) }
        }
        silence = SilenceMonitor(this) { evaluate() }
        screen = ScreenMonitor(this) { active -> onScreen(active) }
        battery = BatteryMonitor(this) { evaluate() }
        screenWasOn = screen.isActive()
        settings.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        silence.register()
        screen.register()
        initialized = true
        TickLog.add("service started")
        evaluate()
        scheduleTimerMilestone()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!initialized) return START_NOT_STICKY
        when (intent?.action) {
            ACTION_STOP -> settings.enabled = false
            ACTION_TIMER_STOP -> timer.stop()
        }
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
            battery.watch(false)
            main.removeCallbacksAndMessages(null)
            engine.stop()
            holdWakeLock(false)
            TickLog.add("service stopped")
        }
        TickStatus.publish(TickState(serviceRunning = false, reason = TickReason.OFF))
        super.onDestroy()
    }

    private fun shouldRun(): Boolean =
        settings.enabled || stopwatch.state().running || timer.state().running

    private fun currentConfig(
        sw: StopwatchState = stopwatch.state(),
        tm: TimerState = timer.state(),
    ): TickConfig {
        val timerOn = tm.running && tm.stage(SystemClock.elapsedRealtimeNanos()) != TimerState.Stage.EXPIRED
        return settings.config().copy(
            stopwatchZeroNs = if (sw.running) sw.zeroNs else null,
            stopwatchFromNs = sw.fromNs,
            timerZeroNs = if (timerOn) tm.zeroNs else null,
            timerDurationNs = tm.durationNs,
            timerFromNs = tm.fromNs,
        )
    }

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

    /** Wake up exactly when the running timer reaches zero, and again at its ring limit. */
    private fun scheduleTimerMilestone() {
        main.removeCallbacks(timerMilestone)
        val tm = timer.state()
        if (!tm.running) return
        val now = SystemClock.elapsedRealtimeNanos()
        val at = when (tm.stage(now)) {
            TimerState.Stage.RUNNING -> tm.endNs
            TimerState.Stage.RINGING -> tm.endNs + TimerState.RING_LIMIT_NS
            else -> return
        }
        main.postDelayed(timerMilestone, (at - now) / 1_000_000L + 20)
    }

    private fun evaluate() {
        if (!initialized) return
        val now = SystemClock.elapsedRealtimeNanos()
        val sw = stopwatch.state()
        var tm = timer.state()
        if (tm.stage(now) == TimerState.Stage.EXPIRED) {
            // Rang for the whole ring limit without anyone stopping it
            TickLog.add("timer: nobody stopped the bell, stopped automatically")
            main.post { timer.stop() } // not from inside a preference callback
            tm = tm.stop()
        }
        val timerOn = tm.running
        val screenOn = screen.isActive()
        val always = settings.afterScreenOffS == TickSettings.ALWAYS
        val batt = battery.snapshot()
        val batteryBlocked = guard.update(
            batt.levelPct, batt.charging, batt.saverOn,
            settings.batteryGuardPct, settings.batteryGuardSaver,
        )
        val reason = when {
            !settings.enabled && !sw.running && !timerOn -> TickReason.OFF
            audioError -> TickReason.ERROR
            timerOn -> when {
                silence.inCall() -> TickReason.CALL
                tm.stage(now) == TimerState.Stage.RINGING -> TickReason.TIMER_RINGING
                else -> TickReason.TIMER
            }
            sw.running -> if (silence.inCall()) TickReason.CALL else TickReason.STOPWATCH
            batteryBlocked -> TickReason.BATTERY
            !screenOn && !always && !graceActive -> TickReason.SCREEN_OFF
            else -> silence.currentReason() ?: TickReason.PLAYING
        }
        val playing = reason == TickReason.PLAYING || reason == TickReason.STOPWATCH ||
            reason == TickReason.TIMER || reason == TickReason.TIMER_RINGING
        if (playing) {
            engine.start(currentConfig(sw, tm))
            // Keep fading out only at the end of the after-screen-off time of normal ticking
            if (!(graceFading && reason == TickReason.PLAYING)) engine.fadeIn()
        } else {
            engine.stop()
            if (graceActive) endGrace()
        }
        // With the screen off the CPU may sleep and starve the audio thread; keep it awake
        // only while we are actually making sound in the dark.
        holdWakeLock(playing && !screenOn)
        // Battery changes matter only while the screen is on or sound plays; otherwise
        // the next screen-on reads the battery anyway - nothing runs in standby.
        battery.watch(screenOn || playing)
        if (reason != lastReason) {
            lastReason = reason
            TickLog.add("state: $reason (battery ${batt.levelPct}%${if (batt.charging) ", charging" else ""})")
        }
        TickStatus.publish(TickState(serviceRunning = true, reason = reason))
    }

    private fun vibrate(pattern: LongArray) {
        val v = vibrator ?: return
        if (!v.hasVibrator()) return
        val effect = VibrationEffect.createWaveform(pattern, -1)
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
        val now = SystemClock.elapsedRealtimeNanos()
        val sw = StopwatchStore(this).state()
        val tm = TimerStore(this).state()
        val target = when {
            tm.active -> TimerActivity::class.java
            sw.active -> StopwatchActivity::class.java
            else -> MainActivity::class.java
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun serviceAction(code: Int, action: String) = PendingIntent.getService(
            this, code,
            Intent(this, TickService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_tick)
            .setContentIntent(open)
            .setOngoing(true)
            .setLocalOnly(true)
            .setCategory(Notification.CATEGORY_SERVICE)
        when {
            tm.stage(now) == TimerState.Stage.RINGING -> b.setContentTitle(getString(R.string.timer_title))
                .setContentText(getString(R.string.timer_done))
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stop),
                        getString(R.string.timer_stop), serviceAction(2, ACTION_TIMER_STOP),
                    ).build()
                )
            tm.running -> b.setContentTitle(getString(R.string.timer_title))
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setShowWhen(true)
                .setWhen(tm.endWallMs)
            tm.active -> b.setContentTitle(getString(R.string.timer_title))
                .setContentText(getString(R.string.timer_paused_left, formatElapsed(tm.remainingNs(now) + 999_999_999L)))
            sw.running -> b.setContentTitle(getString(R.string.stopwatch_title))
                .setUsesChronometer(true)
                .setShowWhen(true)
                .setWhen(sw.zeroWallMs)
            sw.active -> b.setContentTitle(getString(R.string.stopwatch_title))
                .setContentText(getString(R.string.stopwatch_paused_at, formatElapsed(sw.elapsedNs(now))))
            else -> b.setContentTitle(getString(R.string.notification_title))
                .setContentText(getString(R.string.notification_text))
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_stop),
                        getString(R.string.action_turn_off), serviceAction(1, ACTION_STOP),
                    ).build()
                )
        }
        return b.build()
    }

    companion object {
        const val ACTION_STOP = "ua.pavlenko.tickwatch.action.STOP"
        const val ACTION_TIMER_STOP = "ua.pavlenko.tickwatch.action.TIMER_STOP"
        private const val TAG = "TickService"
        private const val CHANNEL_ID = "ticking"
        private const val NOTIFICATION_ID = 1
        /** Stopwatch minute: one short pulse. */
        private val MINUTE_PATTERN = longArrayOf(0, 120)
        /** Timer bell: two pulses, like the "ding-ding". */
        private val RING_PATTERN = longArrayOf(0, 220, 140, 220)

        /** "m:ss" for a reading (minutes keep counting past 59). */
        fun formatElapsed(ns: Long): String {
            val totalS = ns / 1_000_000_000L
            return "%d:%02d".format(totalS / 60, totalS % 60)
        }
    }
}
