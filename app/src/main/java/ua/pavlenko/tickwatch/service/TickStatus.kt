package ua.pavlenko.tickwatch.service

import java.util.concurrent.CopyOnWriteArraySet

/** Почему тиканье сейчас звучит или молчит. */
enum class TickReason(val text: String, val isPause: Boolean) {
    OFF("Выключено", false),
    PLAYING("Тикает", false),
    SCREEN_OFF("Ждёт включения экрана", false),
    DND("Пауза: «Не беспокоить»", true),
    MUTE("Пауза: режим «Без звука»", true),
    THEATER("Пауза: режим «Театр»", true),
    BEDTIME("Пауза: режим «Сон»", true),
    CALL("Пауза: звонок", true),
    ERROR("Ошибка вывода звука", true),
}

data class TickState(val serviceRunning: Boolean, val reason: TickReason)

/**
 * Текущее состояние на уровне процесса. Сервис публикует, UI и плитка читают.
 * Все вызовы publish идут из главного потока, слушатели тоже вызываются в нём.
 */
object TickStatus {
    @Volatile
    var current = TickState(serviceRunning = false, reason = TickReason.OFF)
        private set

    private val listeners = CopyOnWriteArraySet<(TickState) -> Unit>()

    fun publish(state: TickState) {
        if (state == current) return
        current = state
        listeners.forEach { it(state) }
    }

    fun addListener(l: (TickState) -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: (TickState) -> Unit) {
        listeners.remove(l)
    }
}
