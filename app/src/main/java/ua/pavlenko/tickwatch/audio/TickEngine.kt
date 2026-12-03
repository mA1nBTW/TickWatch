package ua.pavlenko.tickwatch.audio

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import android.os.SystemClock
import android.util.Log
import ua.pavlenko.tickwatch.R
import ua.pavlenko.tickwatch.data.TickConfig
import ua.pavlenko.tickwatch.data.TimerState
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
 * audio chip clock, not by the thread scheduler, so there is no jitter.
 *
 * Time: [FrameClock] maps audio frames to the monotonic clock (System.nanoTime), measured
 * with AudioTimestamp. The beat grid is placed on that axis by its origin: the Unix epoch
 * for normal ticking (beats on the second hand), or the stopwatch start. BeatScheduler
 * glides onto any correction, so the rhythm never jumps.
 *
 * Countdown timer: its own accelerating grid ([TimerGrid]) from the moment of start; at
 * zero the bell rings every [RING_PERIOD_NS] until the timer is stopped.
 *
 * Loudness: every session fades in; [fadeOut] fades the ticks out (end of the "keep
 * ticking after the screen goes off" period). Stopwatch signals are never faded.
 *
 * The stream runs only while sound is wanted; otherwise the AudioTrack is released
 * completely (speaker amplifier off, no battery drain).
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

    /** Fade requests: the audio thread applies a request when [fadeSeq] changes. */
    @Volatile private var fadeTarget = 1f
    @Volatile private var fadeMs = FADE_IN_MS
    @Volatile private var fadeSeq = 0

    /** Called from the audio thread on a fatal audio output error. */
    @Volatile var onError: ((Throwable) -> Unit)? = null

    /**
     * Called from the audio thread when a stopwatch minute signal has been scheduled.
     * The argument is the moment it will be heard, System.nanoTime() base - the same clock
     * as SystemClock.uptimeMillis(), so a vibration can be posted exactly at that moment.
     */
    @Volatile var onMinuteMark: ((Long) -> Unit)? = null

    /** Like [onMinuteMark], for every ring of the timer bell. */
    @Volatile var onTimerRing: ((Long) -> Unit)? = null

    val isRunning: Boolean
        @Synchronized get() = session != null

    fun updateConfig(c: TickConfig) {
        config = c
    }

    /** Starts the sound (a new session always fades in). If already running, just updates the config. */
    @Synchronized
    fun start(c: TickConfig) {
        config = c
        if (session != null) return
        requestFade(1f, FADE_IN_MS)
        val s = Session()
        s.thread = Thread({ runLoop(s) }, "TickEngine")
        session = s
        s.thread.start()
    }

    /** Fades the ticks out over [ms]; the stream keeps running until [stop]. */
    fun fadeOut(ms: Long) {
        requestFade(0f, ms)
    }

    /** Brings the ticks back up after [fadeOut]. No effect if they are already up. */
    fun fadeIn() {
        requestFade(1f, FADE_IN_MS)
    }

    private fun requestFade(target: Float, ms: Long) {
        if (fadeTarget == target && fadeMs == ms) return
        fadeTarget = target
        fadeMs = ms
        fadeSeq++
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
        var samples = SoundBank.load(appContext, cfg.sound)
        val quarterSound = SoundBank.get(appContext, R.raw.mark_quarter)
        val minuteSound = SoundBank.get(appContext, R.raw.mark_minute)
        val ringSound = SoundBank.get(appContext, R.raw.mark_ring)
        var gain = cfg.gain
        var markGain = cfg.markGain
        var ringGain = cfg.ringGain
        var stopwatchZero = cfg.stopwatchZeroNs
        var timerZero = cfg.timerZeroNs
        var timerGrid: TimerGrid? = null
        /** Index of the next bell ring after zero. */
        var ringNext = 0L

        fun startTimerGrid(c: TickConfig) {
            val g = TimerGrid(c.timerDurationNs)
            timerGrid = g
            scheduler.useGrid(g, c.offsetMs)
            // The due beat plays at once (start), never one heard before a pause
            scheduler.restart(STOPWATCH_GAP_FRAMES, STOPWATCH_LATE_FRAMES, g.firstAtOrAfter(c.timerFromNs))
            ringNext = 0L
        }

        if (timerZero != null) {
            startTimerGrid(cfg)
        } else {
            scheduler.configure(cfg.rhythm.beatsPerSecond, cfg.offsetMs, cfg.syncToSeconds || stopwatchZero != null)
            if (stopwatchZero != null) restartForStopwatch(scheduler, cfg)
        }

        var written = 0L
        var clockState = CLOCK_ESTIMATE
        var lastTimestampTry = 0L
        var lastFallbackAnchor = 0L
        var wallMinusMono = wallMinusMonoNs()
        var elapsedMinusMono = elapsedMinusMonoNs()

        // Fade envelope over frames: from envFrom at envStart to envTo after envLen frames
        var envFrom = 0f
        var envTo = 1f
        var envStart = 0L
        var envLen = msToFrames(FADE_IN_MS)
        var seenFadeSeq = fadeSeq
        fun envAt(frame: Long): Float {
            if (frame >= envStart + envLen) return envTo
            if (frame <= envStart) return envFrom
            val x = (frame - envStart).toFloat() / envLen
            return envFrom + (envTo - envFrom) * (x * x * (3f - 2f * x)) // smoothstep
        }

        val sink = BeatSink { k, offset ->
            val frame = written + offset
            val tg = if (timerZero != null) timerGrid else null
            // The timer's last beat is zero itself: the bell sounds there instead of a tick
            val smp = if (tg != null && k >= tg.lastBeat) null else samples.forBeat(k)
            if (smp != null) {
                val g = BeatVariation.beatGain(k, cfg.rhythm.beatsPerSecond) * gain * envAt(frame)
                if (g > 0.001f) voices.add(Voice(smp, -offset, g))
            }
            if (tg != null) {
                if (k == 0L) voices.add(Voice(quarterSound, -offset, markGain))
            } else if (stopwatchZero != null) {
                when (StopwatchMarks.at(k, cfg.rhythm.beatsPerSecond)) {
                    StopwatchMark.START, StopwatchMark.QUARTER ->
                        voices.add(Voice(quarterSound, -offset, markGain))
                    StopwatchMark.MINUTE -> {
                        voices.add(Voice(minuteSound, -offset, markGain))
                        onMinuteMark?.invoke(clock.wallAt(frame))
                    }
                    null -> {}
                }
            }
        }

        track.play()
        val startedAt = System.nanoTime()
        // Until the first AudioTimestamp: estimate that frame 0 is heard shortly after play().
        // The precise measurement that follows is glided in by the scheduler, inaudibly.
        clock.set(0, startedAt + START_LATENCY_NS, 0)

        while (session.active || voices.isNotEmpty()) {
            // 1. Pick up settings changes on the fly
            val c = config
            if (c != null && c !== cfg) {
                if (c.timerZeroNs != null) {
                    // Timer (takes precedence): a new start/resume/duration starts its grid anew
                    if (c.timerZeroNs != cfg.timerZeroNs || c.timerDurationNs != cfg.timerDurationNs) {
                        startTimerGrid(c)
                    } else if (c.offsetMs != cfg.offsetMs) {
                        timerGrid?.let { scheduler.useGrid(it, c.offsetMs) }
                    }
                } else {
                    val leftTimer = cfg.timerZeroNs != null
                    val wasSync = cfg.syncToSeconds || cfg.stopwatchZeroNs != null
                    val nowSync = c.syncToSeconds || c.stopwatchZeroNs != null
                    if (leftTimer || c.rhythm != cfg.rhythm || c.offsetMs != cfg.offsetMs || nowSync != wasSync) {
                        scheduler.configure(c.rhythm.beatsPerSecond, c.offsetMs, nowSync)
                    }
                    if (c.stopwatchZeroNs != cfg.stopwatchZeroNs || leftTimer) {
                        // Stopwatch started / resumed: first beat at once, then exactly on its grid.
                        // Stopwatch reset: back to the second hand with the normal spacing rules.
                        if (c.stopwatchZeroNs != null) {
                            restartForStopwatch(scheduler, c)
                        } else if (!leftTimer) {
                            scheduler.reset()
                        }
                    }
                }
                if (c.sound != cfg.sound) samples = SoundBank.load(appContext, c.sound)
                gain = c.gain
                markGain = c.markGain
                ringGain = c.ringGain
                stopwatchZero = c.stopwatchZeroNs
                timerZero = c.timerZeroNs
                cfg = c
            }

            // 2. Fade requests
            val fs = fadeSeq
            if (fs != seenFadeSeq) {
                seenFadeSeq = fs
                envFrom = envAt(written)
                envTo = fadeTarget
                envStart = written
                envLen = msToFrames(fadeMs)
            }

            // 3. Mapping "audio frame -> monotonic time" (only needed for synced beats)
            val synced = cfg.syncToSeconds || stopwatchZero != null || timerZero != null
            val now = System.nanoTime()
            if (synced && now - lastTimestampTry > CLOCK_REFRESH_NS) {
                lastTimestampTry = now
                // Offsets between clocks: wall time has 1 ms resolution, small fluctuations
                // are ignored so the beats stay perfectly even. A real change is accepted.
                val wm = wallMinusMonoNs()
                if (abs(wm - wallMinusMono) > CLOCK_JITTER_NS) wallMinusMono = wm
                val em = elapsedMinusMonoNs()
                if (abs(em - elapsedMinusMono) > CLOCK_JITTER_NS) elapsedMinusMono = em

                if (track.getTimestamp(ts) && ts.nanoTime > 0) {
                    clock.update(ts.framePosition, ts.nanoTime, 0)
                    clockState = CLOCK_TIMESTAMP
                } else if (clockState != CLOCK_TIMESTAMP) {
                    // Fallback if the device gives no timestamp: playback position
                    // without hardware latency (compensated by the "Offset" setting).
                    // The anchor is set rarely: the position updates in jumps, and between
                    // anchors time advances evenly with the frame counter anyway.
                    val waitedEnough = now - startedAt > TIMESTAMP_WAIT_NS
                    val anchorDue = clockState == CLOCK_ESTIMATE || now - lastFallbackAnchor > FALLBACK_REANCHOR_NS
                    if (waitedEnough && anchorDue) {
                        val head = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                        clock.update(head, now, 0)
                        clockState = CLOCK_FALLBACK
                        lastFallbackAnchor = now
                    }
                }
            }
            // Beat 0 on the monotonic axis: the timer start, the stopwatch start, or the Unix epoch
            val tmZero = timerZero
            val swZero = stopwatchZero
            scheduler.setOrigin(
                when {
                    tmZero != null -> tmZero - elapsedMinusMono
                    swZero != null -> swZero - elapsedMinusMono
                    else -> -wallMinusMono
                }
            )

            // 4. Schedule the beats that fall into this block
            Arrays.fill(mix, 0f)
            if (session.active) {
                scheduler.collect(clock, written, written + chunk, sink)
            }
            // The timer bell: from zero on, every RING_PERIOD_NS until the timer is stopped
            val tg = timerGrid
            if (session.active && tmZero != null && tg != null) {
                val zeroMono = tmZero - elapsedMinusMono + tg.durationNs + cfg.offsetMs * 1_000_000L
                while (ringNext < MAX_RINGS) {
                    val f = clock.frameAt(zeroMono + ringNext * RING_PERIOD_NS)
                    if (f >= written + chunk) break
                    if (f >= written - RING_LATE_FRAMES) { // rings long past (restart while ringing) are skipped
                        val at = maxOf(f, written)
                        voices.add(Voice(ringSound, -(at - written).toInt(), ringGain))
                        onTimerRing?.invoke(clock.wallAt(at))
                    }
                    ringNext++
                }
            }

            // 5. Mix active voices. pos < 0 - the voice starts inside the block after -pos frames.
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

            // 6. To 16 bit with clipping (volume and fades are applied per voice)
            for (i in 0 until chunk) {
                val x = mix[i].coerceIn(-1f, 1f)
                pcm[i] = (x * 32767f).toInt().toShort()
            }

            // 7. Blocking write: the loop pace is set by the audio chip clock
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

    /**
     * Stopwatch started or resumed: the due beat plays at once (even ~0.4 s late), but never
     * one from before the start/resume point - those were already heard before the pause.
     */
    private fun restartForStopwatch(scheduler: BeatScheduler, c: TickConfig) {
        val minBeat = BeatClock.firstBeatAtOrAfter(c.stopwatchFromNs, c.rhythm.beatsPerSecond)
        scheduler.restart(STOPWATCH_GAP_FRAMES, STOPWATCH_LATE_FRAMES, minBeat)
    }

    private fun msToFrames(ms: Long): Long = (ms * SoundBank.SAMPLE_RATE / 1000).coerceAtLeast(1)

    private fun wallMinusMonoNs(): Long = System.currentTimeMillis() * 1_000_000L - System.nanoTime()

    private fun elapsedMinusMonoNs(): Long = SystemClock.elapsedRealtimeNanos() - System.nanoTime()

    companion object {
        private const val TAG = "TickEngine"
        private const val BYTES_PER_FRAME = 2
        private const val STOP_TIMEOUT_MS = 400L
        private const val CLOCK_ESTIMATE = 0
        private const val CLOCK_FALLBACK = 1
        private const val CLOCK_TIMESTAMP = 2
        private const val CLOCK_REFRESH_NS = 200_000_000L
        private const val TIMESTAMP_WAIT_NS = 500_000_000L
        private const val FALLBACK_REANCHOR_NS = 5_000_000_000L
        private const val CLOCK_JITTER_NS = 3_000_000L
        /** Rough output latency used until the first AudioTimestamp arrives. */
        private const val START_LATENCY_NS = 40_000_000L
        /** Stopwatch start: the first beat may come 400 ms late and 50 ms after a previous tick. */
        private const val STOPWATCH_GAP_FRAMES = SoundBank.SAMPLE_RATE * 50L / 1000
        private const val STOPWATCH_LATE_FRAMES = SoundBank.SAMPLE_RATE * 400L / 1000

        /** The timer bell repeats this often; stops by itself after the ring limit. */
        const val RING_PERIOD_NS = 2_000_000_000L
        private const val MAX_RINGS = TimerState.RING_LIMIT_NS / RING_PERIOD_NS
        private const val RING_LATE_FRAMES = SoundBank.SAMPLE_RATE * 1L

        /** Ticks fade in over this time whenever the sound starts. */
        const val FADE_IN_MS = 600L
        /** Ticks fade out over this time at the end of the after-screen-off period. */
        const val FADE_OUT_MS = 1_500L
    }
}
