package ua.pavlenko.tickwatch.audio

/**
 * Чистая математика времени (без Android), покрыта юнит-тестами.
 *
 * Удары нумеруются от эпохи Unix: удар k приходится на время
 *   floor(k / bps) секунд + (k mod bps) / bps секунды.
 * Поэтому каждый bps-й удар ровно совпадает с началом секунды - с шагом секундной стрелки.
 */
object BeatClock {
    const val NS_PER_SEC = 1_000_000_000L

    /** Время удара k по стенным часам, нс от эпохи. Без переполнения Long до ~2262 года. */
    fun beatTimeNs(k: Long, bps: Int): Long {
        val b = bps.toLong()
        val sec = Math.floorDiv(k, b)
        val j = Math.floorMod(k, b)
        return sec * NS_PER_SEC + j * NS_PER_SEC / b
    }

    /** Наименьший k, для которого beatTimeNs(k) >= tNs. */
    fun firstBeatAtOrAfter(tNs: Long, bps: Int): Long {
        val b = bps.toLong()
        val sec = Math.floorDiv(tNs, NS_PER_SEC)
        val rem = tNs - sec * NS_PER_SEC                 // 0 until 1e9
        var k = sec * b + (rem * b + NS_PER_SEC - 1) / NS_PER_SEC
        // Подстраховка от округлений в beatTimeNs
        while (beatTimeNs(k, bps) < tNs) k++
        while (beatTimeNs(k - 1, bps) >= tNs) k--
        return k
    }
}

/**
 * Линейное соответствие "номер аудио-кадра" <-> "время по стенным часам".
 * Строится из AudioTimestamp: кадр [anchorFrame] реально звучит в момент [anchorWallNs].
 */
class FrameClock(private val sampleRate: Int) {
    var anchorFrame = 0L
        private set
    var anchorWallNs = 0L
        private set

    var isValid = false
        private set

    /** Жёстко поставить привязку. */
    fun set(frame: Long, monoNs: Long, wallMinusMonoNs: Long) {
        anchorFrame = frame
        anchorWallNs = monoNs + wallMinusMonoNs
        isValid = true
    }

    /**
     * Мягкое обновление по новому измерению (как PLL): мелкую ошибку (шум измерения,
     * дрейф кварца аудиочипа) подтягиваем на 1/[SLEW_DIV] за раз, чтобы интервалы
     * между ударами оставались идеально ровными. Большую ошибку (опустошение буфера,
     * переход с запасного режима, перевод часов) исправляем сразу.
     */
    fun update(frame: Long, monoNs: Long, wallMinusMonoNs: Long) {
        val measured = monoNs + wallMinusMonoNs
        if (!isValid) {
            set(frame, monoNs, wallMinusMonoNs)
            return
        }
        val predicted = wallAt(frame)
        val err = measured - predicted
        anchorFrame = frame
        anchorWallNs = if (err > HARD_RESET_NS || err < -HARD_RESET_NS) measured else predicted + err / SLEW_DIV
    }

    /** Кадр, который прозвучит в момент wallNs. */
    fun frameAt(wallNs: Long): Long {
        // Ограничиваем разницу ±1000 с, чтобы умножение не переполнилось при скачке часов
        val d = (wallNs - anchorWallNs).coerceIn(-MAX_SPAN_NS, MAX_SPAN_NS)
        return anchorFrame + Math.floorDiv(d * sampleRate, BeatClock.NS_PER_SEC)
    }

    /** Момент, когда прозвучит кадр frame. */
    fun wallAt(frame: Long): Long {
        val d = (frame - anchorFrame).coerceIn(-MAX_SPAN_FRAMES, MAX_SPAN_FRAMES)
        return anchorWallNs + d * BeatClock.NS_PER_SEC / sampleRate
    }

    private companion object {
        const val MAX_SPAN_NS = 1_000L * BeatClock.NS_PER_SEC
        const val MAX_SPAN_FRAMES = 1_000L * 192_000L
        const val HARD_RESET_NS = 5_000_000L
        const val SLEW_DIV = 10L
    }
}

/** Получатель запланированных ударов. */
fun interface BeatSink {
    /** @param beatIndex номер удара k; @param offsetInChunk смещение в кадрах внутри текущего блока */
    fun onBeat(beatIndex: Long, offsetInChunk: Int)
}

/**
 * Решает, какие удары попадают в очередной блок аудио-кадров [chunkStart, chunkEnd).
 * Помнит номер следующего удара, поэтому ни один удар не проигрывается дважды,
 * а при скачке системного времени (синхронизация NTP) аккуратно пересинхронизируется.
 */
class BeatScheduler(private val sampleRate: Int) {
    private var bps = 1
    private var offsetNs = 0L
    private var nextBeat = UNSET

    /** Небольшое опоздание (поток проснулся позже) - играем удар сразу, а не теряем. */
    private val lateToleranceFrames = sampleRate * 15L / 1000

    fun configure(beatsPerSecond: Int, offsetMs: Int) {
        val newOffset = offsetMs * 1_000_000L
        if (beatsPerSecond != bps || newOffset != offsetNs) {
            bps = beatsPerSecond.coerceAtLeast(1)
            offsetNs = newOffset
            nextBeat = UNSET
        }
    }

    fun reset() {
        nextBeat = UNSET
    }

    fun collect(clock: FrameClock, chunkStart: Long, chunkEnd: Long, sink: BeatSink) {
        if (nextBeat == UNSET) resync(clock, chunkStart)
        var guard = 0
        while (guard++ < MAX_ITERATIONS) {
            val f = clock.frameAt(BeatClock.beatTimeNs(nextBeat, bps) + offsetNs)
            if (f >= chunkEnd) {
                // Часы перевели назад: следующий удар "уехал" далеко в будущее
                if (f > chunkEnd + 2L * sampleRate) {
                    resync(clock, chunkStart)
                    continue
                }
                return
            }
            when {
                f >= chunkStart -> sink.onBeat(nextBeat, (f - chunkStart).toInt())
                f >= chunkStart - lateToleranceFrames -> sink.onBeat(nextBeat, 0)
                f < chunkStart - sampleRate -> {
                    // Часы перевели вперёд: не "догоняем" пропущенные удары
                    resync(clock, chunkStart)
                    continue
                }
                // Иначе удар безнадёжно опоздал (>15 мс) - молча пропускаем
            }
            nextBeat++
        }
    }

    private fun resync(clock: FrameClock, chunkStart: Long) {
        nextBeat = BeatClock.firstBeatAtOrAfter(clock.wallAt(chunkStart) - offsetNs, bps)
    }

    private companion object {
        const val UNSET = Long.MIN_VALUE
        const val MAX_ITERATIONS = 64
    }
}

/** Живость хода: вариации ударов (без Android, покрыто тестами). */
object BeatVariation {
    /** Повторяемый псевдослучайный выбор варианта сэмпла для удара k. */
    fun variantIndex(beatIndex: Long, count: Int): Int {
        if (count <= 1) return 0
        val h = (beatIndex * -7046029254386353131L) ushr 33
        return (h % count).toInt()
    }

    /** Псевдослучайная, но повторяемая вариация громкости ударов механики (±7%). */
    fun beatGain(beatIndex: Long, bps: Int): Float {
        if (bps == 1) return 1f
        val h = (beatIndex * 2654435761L) ushr 16
        return 0.93f + 0.07f * ((h % 1000L).toFloat() / 1000f)
    }
}
