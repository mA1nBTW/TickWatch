package ua.pavlenko.tickwatch.data

import android.content.Context
import android.content.SharedPreferences
import ua.pavlenko.tickwatch.R

/** Ритм тиканья: сколько ударов в секунду. */
enum class Rhythm(val beatsPerSecond: Int, val title: String, val subtitle: String, val short: String) {
    QUARTZ(1, "1 удар/с", "Синхронно с секундной стрелкой", "1 уд/с"),
    MECH_5(5, "5 ударов/с", "Механика, 18 000 пк/ч, как в записи", "5 уд/с"),
    MECH_6(6, "6 ударов/с", "Механика, 21 600 пк/ч", "6 уд/с"),
    MECH_8(8, "8 ударов/с", "Механика, 28 800 пк/ч", "8 уд/с");

    companion object {
        fun fromBps(bps: Int): Rhythm = entries.firstOrNull { it.beatsPerSecond == bps } ?: QUARTZ
    }
}

/**
 * Набор звуков. "Тик" (ticks) и "так" (tocks) чередуются, как у настоящего анкерного спуска.
 * В каждой группе может быть несколько вариантов: для каждого удара выбирается один из них,
 * поэтому ход звучит живо, а не как один и тот же повторяющийся сэмпл.
 */
enum class TickSound(val id: String, val title: String, val subtitle: String, val ticks: IntArray, val tocks: IntArray) {
    RECORDED(
        "rec", "Запись", "Настоящие часы, как в референсе",
        intArrayOf(R.raw.tick_rec_a1, R.raw.tick_rec_a2, R.raw.tick_rec_a3),
        intArrayOf(R.raw.tick_rec_b1, R.raw.tick_rec_b2, R.raw.tick_rec_b3),
    ),
    RECORDED_SOFT(
        "recsoft", "Запись, глуше", "Те же часы, мягче и глуше",
        intArrayOf(R.raw.tick_recsoft_a1, R.raw.tick_recsoft_a2, R.raw.tick_recsoft_a3),
        intArrayOf(R.raw.tick_recsoft_b1, R.raw.tick_recsoft_b2, R.raw.tick_recsoft_b3),
    ),
    HEUER("heuer", "Heuer (синтез)", "Глуховатый, мягкий щелчок", intArrayOf(R.raw.tick_heuer_a), intArrayOf(R.raw.tick_heuer_b)),
    CLASSIC("classic", "Классика (синтез)", "Звонче и чётче", intArrayOf(R.raw.tick_classic_a), intArrayOf(R.raw.tick_classic_b)),
    MUFFLED("muffled", "Глухой (синтез)", "Как часы под манжетой", intArrayOf(R.raw.tick_muffled_a), intArrayOf(R.raw.tick_muffled_b)),
    QUARTZ("quartz", "Кварц (синтез)", "Одиночный удар мотора", intArrayOf(R.raw.tick_quartz_a), intArrayOf(R.raw.tick_quartz_b));

    companion object {
        val DEFAULT = RECORDED
        fun fromId(id: String?): TickSound = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Неизменяемый снимок настроек, который получает аудио-движок. */
data class TickConfig(
    val rhythm: Rhythm,
    val sound: TickSound,
    /** 0..100 */
    val volume: Int,
    /** Сдвиг тика относительно начала секунды, мс. Плюс = позже. */
    val offsetMs: Int,
) {
    /** Квадратичная кривая: ползунок ощущается равномерным на слух. */
    val gain: Float get() = (volume / 100f).let { it * it }
}

/** Обёртка над SharedPreferences. Все экземпляры смотрят в один файл. */
class TickSettings(context: Context) {
    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Намерение пользователя "тиканье включено". */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) = prefs.edit().putBoolean(KEY_ENABLED, v).apply()

    var rhythm: Rhythm
        get() = Rhythm.fromBps(prefs.getInt(KEY_RHYTHM, Rhythm.MECH_5.beatsPerSecond))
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

    fun config(): TickConfig = TickConfig(rhythm, sound, volume, offsetMs)

    companion object {
        const val FILE = "tick_settings"
        const val KEY_ENABLED = "enabled"
        const val KEY_RHYTHM = "rhythm"
        const val KEY_SOUND = "sound"
        const val KEY_VOLUME = "volume"
        const val KEY_OFFSET = "offset_ms"
        const val DEFAULT_VOLUME = 50
        const val MAX_OFFSET_MS = 150
    }
}
