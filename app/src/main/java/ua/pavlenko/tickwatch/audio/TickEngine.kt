package ua.pavlenko.tickwatch.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.util.Log
import ua.pavlenko.tickwatch.data.TickConfig
import java.util.Arrays
import kotlin.math.abs

/**
 * Аудио-движок.
 *
 * Почему не таймер "раз в секунду проиграть звук": таймеры Android дрожат на 5-30 мс
 * и уплывают, а запуск звука каждый раз имеет плавающую задержку. На 8 ударах в секунду
 * это слышно как "хромающий" ритм.
 *
 * Как сделано здесь: один непрерывный поток PCM (AudioTrack, MODE_STREAM). Удары
 * вписываются в поток с точностью до сэмпла (1/48000 с), а AudioTimestamp говорит,
 * в какой реальный момент прозвучит каждый кадр. Ритм задают часы аудиочипа,
 * а не планировщик потоков, поэтому дрожания нет.
 *
 * Поток работает только при включённом экране; при выключении AudioTrack
 * полностью освобождается (усилитель динамика выключается, батарея не тратится).
 */
class TickEngine(context: Context) {

    private val appContext = context.applicationContext

    /** Одна сессия = один аудио-поток. Флаг свой у каждой, поэтому два потока не пересекутся. */
    private class Session {
        @Volatile var active = true
        lateinit var thread: Thread
    }

    @Volatile private var config: TickConfig? = null
    private var session: Session? = null

    /** Вызывается из аудио-потока при фатальной ошибке вывода звука. */
    @Volatile var onError: ((Throwable) -> Unit)? = null

    val isRunning: Boolean
        @Synchronized get() = session != null

    fun updateConfig(c: TickConfig) {
        config = c
    }

    @Synchronized
    fun start(c: TickConfig) {
        config = c
        if (session != null) return
        val s = Session()
        s.thread = Thread({ runLoop(s) }, "TickEngine")
        session = s
        s.thread.start()
    }

    /** Останавливает поток. Последний удар доигрывается (до ~50 мс), без щелчка. */
    @Synchronized
    fun stop() {
        val s = session ?: return
        session = null
        s.active = false
        try {
            s.thread.join(STOP_TIMEOUT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private class Voice(val samples: FloatArray, var pos: Int, val gain: Float)

    private fun runLoop(s: Session) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val track = try {
            createTrack()
        } catch (e: Throwable) {
            Log.e(TAG, "AudioTrack creation failed", e)
            if (s.active) onError?.invoke(e)
            return
        }
        try {
            stream(track, s)
        } catch (e: Throwable) {
            Log.e(TAG, "Audio loop failed", e)
            if (s.active) onError?.invoke(e)
        } finally {
            try {
                track.pause()
                track.flush()
                track.stop()
            } catch (_: IllegalStateException) {
            }
            track.release()
        }
    }

    private fun createTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            SoundBank.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        // ~100 мс буфера: запас на случай, если поток на миг не получит CPU.
        // На точность это не влияет - время каждого кадра известно из AudioTimestamp.
        val bufBytes = maxOf(minBuf * 2, SoundBank.SAMPLE_RATE / 10 * BYTES_PER_FRAME)
        val track = AudioTrack.Builder()
            .setAudioAttributes(TickAudio.attributes)
            .setAudioFormat(TickAudio.format)
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IllegalStateException("AudioTrack not initialized")
        }
        TickAudio.routeToSpeaker(appContext, track)
        return track
    }

    private fun stream(track: AudioTrack, session: Session) {
        val sr = SoundBank.SAMPLE_RATE
        val chunk = sr / 100                       // блок 10 мс
        val mix = FloatArray(chunk)
        val pcm = ShortArray(chunk)
        val voices = ArrayList<Voice>(8)

        val clock = FrameClock(sr)
        val scheduler = BeatScheduler(sr)
        val ts = AudioTimestamp()

        var cfg = config ?: return
        scheduler.configure(cfg.rhythm.beatsPerSecond, cfg.offsetMs)
        var samples = SoundBank.load(appContext, cfg.sound)
        var gain = cfg.gain

        var written = 0L
        var clockState = CLOCK_NONE
        var lastTimestampTry = 0L
        var lastFallbackAnchor = 0L
        var wallMinusMono = wallMinusMonoNs()
        val startedAt = System.nanoTime()

        val sink = BeatSink { k, offset ->
            val smp = samples.forBeat(k)
            if (smp != null) {
                voices.add(Voice(smp, -offset, BeatVariation.beatGain(k, cfg.rhythm.beatsPerSecond)))
            }
        }

        track.play()

        while (session.active || voices.isNotEmpty()) {
            // 1. Подхватить изменения настроек на лету
            val c = config
            if (c != null && c !== cfg) {
                if (c.rhythm != cfg.rhythm || c.offsetMs != cfg.offsetMs) {
                    scheduler.configure(c.rhythm.beatsPerSecond, c.offsetMs)
                }
                if (c.sound != cfg.sound) samples = SoundBank.load(appContext, c.sound)
                gain = c.gain
                cfg = c
            }

            // 2. Привязка "аудио-кадр -> реальное время"
            val now = System.nanoTime()
            val tsDue = clockState == CLOCK_NONE || now - lastTimestampTry > CLOCK_REFRESH_NS
            if (tsDue) {
                lastTimestampTry = now
                // Стенные часы читаются с точностью 1 мс; мелкие колебания игнорируем,
                // чтобы интервалы между ударами были идеально ровными. Реальный перевод
                // часов (синхронизация времени) больше 3 мс - его принимаем.
                val wm = wallMinusMonoNs()
                if (abs(wm - wallMinusMono) > WALL_JITTER_NS) wallMinusMono = wm

                if (track.getTimestamp(ts) && ts.nanoTime > 0) {
                    clock.update(ts.framePosition, ts.nanoTime, wallMinusMono)
                    clockState = CLOCK_TIMESTAMP
                } else if (clockState != CLOCK_TIMESTAMP) {
                    // Запасной путь, если устройство не отдаёт timestamp: позиция
                    // воспроизведения без учёта задержки железа (её компенсирует "Сдвиг").
                    // Якорь ставим редко: позиция обновляется рывками, а между якорями
                    // время и так идёт ровно по счётчику кадров.
                    val waitedEnough = now - startedAt > TIMESTAMP_WAIT_NS
                    val anchorDue = clockState == CLOCK_NONE || now - lastFallbackAnchor > FALLBACK_REANCHOR_NS
                    if (waitedEnough && anchorDue) {
                        val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                        clock.update(head, now, wallMinusMono)
                        clockState = CLOCK_FALLBACK
                        lastFallbackAnchor = now
                    }
                }
            }

            // 3. Запланировать удары, попадающие в этот блок
            Arrays.fill(mix, 0f)
            if (session.active && clockState != CLOCK_NONE) {
                scheduler.collect(clock, written, written + chunk, sink)
            }

            // 4. Смешать активные удары. pos < 0 - удар начнётся внутри блока через -pos кадров.
            val iter = voices.iterator()
            while (iter.hasNext()) {
                val v = iter.next()
                val smp = v.samples
                var i = if (v.pos < 0) -v.pos else 0
                var p = if (v.pos < 0) 0 else v.pos
                while (i < chunk && p < smp.size) {
                    mix[i] += smp[p] * v.gain
                    i++
                    p++
                }
                v.pos = p
                if (p >= smp.size) iter.remove()
            }

            // 5. Громкость + перевод в 16 бит с ограничением
            for (i in 0 until chunk) {
                val x = (mix[i] * gain).coerceIn(-1f, 1f)
                pcm[i] = (x * 32767f).toInt().toShort()
            }

            // 6. Блокирующая запись: темп цикла задают часы аудиочипа
            var off = 0
            while (off < chunk) {
                val n = track.write(pcm, off, chunk - off, AudioTrack.WRITE_BLOCKING)
                if (n < 0) throw IllegalStateException("AudioTrack.write error $n")
                if (n == 0) {
                    if (!session.active) break
                    Thread.sleep(2)
                }
                off += n
            }
            written += chunk
        }
    }

    private fun wallMinusMonoNs(): Long = System.currentTimeMillis() * 1_000_000L - System.nanoTime()

    private companion object {
        const val TAG = "TickEngine"
        const val BYTES_PER_FRAME = 2
        const val STOP_TIMEOUT_MS = 400L
        const val CLOCK_NONE = 0
        const val CLOCK_FALLBACK = 1
        const val CLOCK_TIMESTAMP = 2
        const val CLOCK_REFRESH_NS = 200_000_000L
        const val TIMESTAMP_WAIT_NS = 500_000_000L
        const val FALLBACK_REANCHOR_NS = 5_000_000_000L
        const val WALL_JITTER_NS = 3_000_000L
    }
}
