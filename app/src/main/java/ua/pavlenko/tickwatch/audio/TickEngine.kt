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
 * Audio engine.
 *
 * Why not a timer "play a sound once per second": Android timers jitter by 5-30 ms
 * and drift, and starting a sound each time has a variable latency. At 8 beats per second
 * that is heard as a "limping" rhythm.
 *
 * What is done here: one continuous PCM stream (AudioTrack, MODE_STREAM). Beats are
 * written into the stream with sample accuracy (1/48000 s). The rhythm is set by the
 * audio chip clock, not by the thread scheduler, so there is no jitter. When ticking is
 * synced to the seconds, AudioTimestamp tells when each frame is actually heard and
 * BeatScheduler pulls the beats onto the second grid smoothly.
 *
 * The stream runs only while the screen is lit; when it goes dark the AudioTrack is
 * released completely (speaker amplifier off, no battery drain).
 */
class TickEngine(context: Context) {

    private val appContext = context.applicationContext

    /** One session = one audio thread. Each has its own flag, so two threads never overlap. */
    private class Session {
        @Volatile var active = true
        lateinit var thread: Thread
    }

    @Volatile private var config: TickConfig? = null
    private var session: Session? = null

    /** Called from the audio thread on a fatal audio output error. */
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

    /** Stops the thread. The last beat finishes playing (up to ~50 ms), without a click. */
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
        // ~100 ms of buffer: headroom in case the thread briefly does not get the CPU.
        // Accuracy is unaffected - the time of every frame is known from AudioTimestamp.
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
        val chunk = sr / 100                       // 10 ms block
        val mix = FloatArray(chunk)
        val pcm = ShortArray(chunk)
        val voices = ArrayList<Voice>(8)

        val clock = FrameClock(sr)
        val scheduler = BeatScheduler(sr)
        val ts = AudioTimestamp()

        var cfg = config ?: return
        scheduler.configure(cfg.rhythm.beatsPerSecond, cfg.offsetMs, cfg.syncToSeconds)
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
            // 1. Pick up settings changes on the fly
            val c = config
            if (c != null && c !== cfg) {
                if (c.rhythm != cfg.rhythm || c.offsetMs != cfg.offsetMs || c.syncToSeconds != cfg.syncToSeconds) {
                    scheduler.configure(c.rhythm.beatsPerSecond, c.offsetMs, c.syncToSeconds)
                }
                if (c.sound != cfg.sound) samples = SoundBank.load(appContext, c.sound)
                gain = c.gain
                cfg = c
            }

            // 2. Mapping "audio frame -> real time" (only needed to sync with the seconds)
            val now = System.nanoTime()
            val tsDue = cfg.syncToSeconds &&
                (clockState == CLOCK_NONE || now - lastTimestampTry > CLOCK_REFRESH_NS)
            if (tsDue) {
                lastTimestampTry = now
                // The wall clock is read with 1 ms resolution; small fluctuations are ignored
                // so the intervals between beats stay perfectly even. A real clock change
                // (time sync) above 3 ms is accepted.
                val wm = wallMinusMonoNs()
                if (abs(wm - wallMinusMono) > WALL_JITTER_NS) wallMinusMono = wm

                if (track.getTimestamp(ts) && ts.nanoTime > 0) {
                    clock.update(ts.framePosition, ts.nanoTime, wallMinusMono)
                    clockState = CLOCK_TIMESTAMP
                } else if (clockState != CLOCK_TIMESTAMP) {
                    // Fallback if the device gives no timestamp: playback position
                    // without hardware latency (compensated by the "Offset" setting).
                    // The anchor is set rarely: the position updates in jumps, and between
                    // anchors time advances evenly with the frame counter anyway.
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

            // 3. Schedule the beats that fall into this block
            Arrays.fill(mix, 0f)
            if (session.active && (clockState != CLOCK_NONE || !cfg.syncToSeconds)) {
                scheduler.collect(clock, written, written + chunk, sink)
            }

            // 4. Mix active beats. pos < 0 - the beat starts inside the block after -pos frames.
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

            // 5. Volume + conversion to 16 bit with clipping
            for (i in 0 until chunk) {
                val x = (mix[i] * gain).coerceIn(-1f, 1f)
                pcm[i] = (x * 32767f).toInt().toShort()
            }

            // 6. Blocking write: the loop pace is set by the audio chip clock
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
