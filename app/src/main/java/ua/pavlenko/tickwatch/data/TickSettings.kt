package ua.pavlenko.tickwatch.data

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.StringRes
import ua.pavlenko.tickwatch.R

/** Ticking rhythm: beats per second. */
enum class Rhythm(val beatsPerSecond: Int, @StringRes val title: Int, @StringRes val subtitle: Int) {
    QUARTZ(1, R.string.rhythm_1, R.string.rhythm_1_sub),
    MECH_5(5, R.string.rhythm_5, R.string.rhythm_5_sub),
    MECH_6(6, R.string.rhythm_6, R.string.rhythm_6_sub),
    MECH_8(8, R.string.rhythm_8, R.string.rhythm_8_sub);

    companion object {
        val DEFAULT = MECH_8
        fun fromBps(bps: Int): Rhythm = entries.firstOrNull { it.beatsPerSecond == bps } ?: DEFAULT
    }
}

/**
 * A set of sounds. "Tick" (even beats) and "tock" (odd beats) alternate, like a real lever
 * escapement. Each group may hold several variants: one is picked per beat, so the movement
 * sounds alive instead of repeating one identical sample.
 *
 * The id is stored in settings - never change existing ids.
 */
enum class TickSound(
    val id: String,
    @StringRes val title: Int,
    @StringRes val subtitle: Int,
    val ticks: IntArray,
    val tocks: IntArray,
) {
    AUTOMATIC(
        "auto", R.string.sound_auto, R.string.sound_auto_sub,
        intArrayOf(R.raw.tick_auto_a1, R.raw.tick_auto_a2, R.raw.tick_auto_a3),
        intArrayOf(R.raw.tick_auto_b1, R.raw.tick_auto_b2, R.raw.tick_auto_b3),
    ),
    AUTOMATIC_SOFT(
        "autosoft", R.string.sound_auto_soft, R.string.sound_soft_sub,
        intArrayOf(R.raw.tick_autosoft_a1, R.raw.tick_autosoft_a2, R.raw.tick_autosoft_a3),
        intArrayOf(R.raw.tick_autosoft_b1, R.raw.tick_autosoft_b2, R.raw.tick_autosoft_b3),
    ),
    STEEL(
        "steel", R.string.sound_steel, R.string.sound_steel_sub,
        intArrayOf(R.raw.tick_steel_a1), intArrayOf(R.raw.tick_steel_b1),
    ),
    STEEL_SOFT(
        "steelsoft", R.string.sound_steel_soft, R.string.sound_soft_sub,
        intArrayOf(R.raw.tick_steelsoft_a1), intArrayOf(R.raw.tick_steelsoft_b1),
    ),
    VINTAGE(
        "rec", R.string.sound_vintage, R.string.sound_vintage_sub,
        intArrayOf(R.raw.tick_rec_a1, R.raw.tick_rec_a2, R.raw.tick_rec_a3),
        intArrayOf(R.raw.tick_rec_b1, R.raw.tick_rec_b2, R.raw.tick_rec_b3),
    ),
    VINTAGE_SOFT(
        "recsoft", R.string.sound_vintage_soft, R.string.sound_soft_sub,
        intArrayOf(R.raw.tick_recsoft_a1, R.raw.tick_recsoft_a2, R.raw.tick_recsoft_a3),
        intArrayOf(R.raw.tick_recsoft_b1, R.raw.tick_recsoft_b2, R.raw.tick_recsoft_b3),
    ),
    SYNTH_SOFT("heuer", R.string.sound_synth_soft, R.string.sound_synth_sub, intArrayOf(R.raw.tick_heuer_a), intArrayOf(R.raw.tick_heuer_b)),
    SYNTH_CLASSIC("classic", R.string.sound_synth_classic, R.string.sound_synth_sub, intArrayOf(R.raw.tick_classic_a), intArrayOf(R.raw.tick_classic_b)),
    SYNTH_MUFFLED("muffled", R.string.sound_synth_muffled, R.string.sound_synth_sub, intArrayOf(R.raw.tick_muffled_a), intArrayOf(R.raw.tick_muffled_b)),
    SYNTH_QUARTZ("quartz", R.string.sound_synth_quartz, R.string.sound_synth_sub, intArrayOf(R.raw.tick_quartz_a), intArrayOf(R.raw.tick_quartz_b));

    companion object {
        val DEFAULT = AUTOMATIC
        fun fromId(id: String?): TickSound = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Immutable settings snapshot handed to the audio engine. */
data class TickConfig(
    val rhythm: Rhythm,
    val sound: TickSound,
    /** 0..100 */
    val volume: Int,
    /** Shift of the tick relative to the start of the second, ms. Positive = later. */
    val offsetMs: Int,
    /** Every bps-th beat lands on the start of a second. Off = free-running, perfectly even. */
    val syncToSeconds: Boolean,
    /**
     * elapsedRealtime (ns) of 00:00 of a running stopwatch, or null. While set, beats are
     * counted from the stopwatch start (always synced) and the stopwatch signals play.
     */
    val stopwatchZeroNs: Long? = null,
    /** Stopwatch reading at its last start/resume: beats before it were already played. */
    val stopwatchFromNs: Long = 0L,
    /**
     * elapsedRealtime (ns) of the start of a running countdown timer, or null. While set,
     * the accelerating timer beats play (they take precedence over the stopwatch), and
     * from zero on the bell rings.
     */
    val timerZeroNs: Long? = null,
    val timerDurationNs: Long = 0L,
    /** Timer reading at its last start/resume: beats before it were already played. */
    val timerFromNs: Long = 0L,
) {
    /** Quadratic curve: the slider feels even to the ear. */
    val gain: Float get() = (volume / 100f).let { it * it }

    /**
     * Stopwatch signals must never be missed: they follow the volume more gently and
     * stay audible even at volume 0 (the stopwatch was started on purpose).
     */
    val markGain: Float get() = (volume / 100f * 0.8f).coerceIn(0.3f, 0.8f)

    /** The timer bell must wake you up: never quieter than half volume. */
    val ringGain: Float get() = (volume / 100f).coerceIn(0.5f, 0.9f)
}

/** SharedPreferences wrapper. All instances share one file. */
class TickSettings(context: Context) {
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** User intent "ticking is on". */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var rhythm: Rhythm
        get() = Rhythm.fromBps(prefs.getInt(KEY_RHYTHM, Rhythm.DEFAULT.beatsPerSecond))
        set(v) = prefs.edit().putInt(KEY_RHYTHM, v.beatsPerSecond).apply()

    var sound: TickSound
        get() = TickSound.fromId(prefs.getString(KEY_SOUND, TickSound.DEFAULT.id))
        set(v) = prefs.edit().putString(KEY_SOUND, v.id).apply()

    var volume: Int
        get() = prefs.getInt(KEY_VOLUME, DEFAULT_VOLUME).coerceIn(0, 100)
        set(v) = prefs.edit().putInt(KEY_VOLUME, v.coerceIn(0, 100)).apply()

    var offsetMs: Int
        get() = prefs.getInt(KEY_OFFSET, 0).coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)
        set(v) = prefs.edit().putInt(KEY_OFFSET, v.coerceIn(-MAX_OFFSET_MS, MAX_OFFSET_MS)).apply()

    /** Align beats with the second hand (see [TickConfig.syncToSeconds]). */
    var syncToSeconds: Boolean
        get() = prefs.getBoolean(KEY_SYNC, true)
        set(v) = prefs.edit().putBoolean(KEY_SYNC, v).apply()

    /**
     * How long ticking continues after the screen goes off (or into AOD), seconds:
     * 0..[MAX_AFTER_SCREEN_S], or [ALWAYS]. Migrates the old on/off switch ("always").
     */
    var afterScreenOffS: Int
        get() = when {
            prefs.contains(KEY_AFTER_SCREEN) -> prefs.getInt(KEY_AFTER_SCREEN, 0)
                .let { if (it == ALWAYS) ALWAYS else it.coerceIn(0, MAX_AFTER_SCREEN_S) }
            prefs.getBoolean(KEY_SCREEN_OFF_LEGACY, false) -> ALWAYS
            else -> 0
        }
        set(v) = prefs.edit().putInt(KEY_AFTER_SCREEN, v).remove(KEY_SCREEN_OFF_LEGACY).apply()

    /** Battery protection: normal ticking pauses below this charge, %; 0 = off. */
    var batteryGuardPct: Int
        get() = prefs.getInt(KEY_GUARD_PCT, DEFAULT_GUARD_PCT).let { if (it in GUARD_STEPS) it else DEFAULT_GUARD_PCT }
        set(v) = prefs.edit().putInt(KEY_GUARD_PCT, v).apply()

    /** Battery protection also pauses ticking while the system battery saver is on. */
    var batteryGuardSaver: Boolean
        get() = prefs.getBoolean(KEY_GUARD_SAVER, true)
        set(v) = prefs.edit().putBoolean(KEY_GUARD_SAVER, v).apply()

    fun config(): TickConfig = TickConfig(rhythm, sound, volume, offsetMs, syncToSeconds)

    companion object {
        const val FILE = "tick_settings"
        const val KEY_ENABLED = "enabled"
        const val KEY_RHYTHM = "rhythm"
        const val KEY_SOUND = "sound"
        const val KEY_VOLUME = "volume"
        const val KEY_OFFSET = "offset_ms"
        const val KEY_SYNC = "sync_seconds"
        const val KEY_AFTER_SCREEN = "after_screen_off_s"
        const val KEY_GUARD_PCT = "battery_guard_pct"
        const val KEY_GUARD_SAVER = "battery_guard_saver"
        /** Battery protection thresholds offered in the app; 0 = off. */
        val GUARD_STEPS = listOf(0, 10, 15, 20, 30)
        const val DEFAULT_GUARD_PCT = 15
        /** 1.1.4 had an on/off switch "tick with screen off"; read once for migration. */
        const val KEY_SCREEN_OFF_LEGACY = "tick_screen_off"
        const val ALWAYS = -1
        const val MAX_AFTER_SCREEN_S = 60
        const val AFTER_SCREEN_STEP_S = 5
        const val DEFAULT_VOLUME = 50
        const val MAX_OFFSET_MS = 150
    }
}
