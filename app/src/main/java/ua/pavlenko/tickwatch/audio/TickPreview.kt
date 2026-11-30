package ua.pavlenko.tickwatch.audio

import android.content.Context
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import ua.pavlenko.tickwatch.data.TickConfig

/**
 * Short sound preview in the settings while ticking itself is off.
 * 1 beat/s - "tick ... tock" (1.2 s), mechanical - one second of movement.
 */
object TickPreview {
    private const val TAG = "TickPreview"
    private val handler = Handler(Looper.getMainLooper())
    private var track: AudioTrack? = null

    fun play(context: Context, config: TickConfig) {
        stop()
        val samples = SoundBank.load(context, config.sound)

        val sr = SoundBank.SAMPLE_RATE
        val bps = config.rhythm.beatsPerSecond
        val beats = if (bps == 1) 2 else bps
        val lengthFrames = (beats - 1) * sr / bps + sr / 10
        val mix = FloatArray(lengthFrames)
        for (k in 0 until beats) {
            val s = samples.forBeat(k.toLong()) ?: return
            val start = k * sr / bps
            val g = BeatVariation.beatGain(k.toLong(), bps) * config.gain
            for (i in s.indices) {
                if (start + i < mix.size) mix[start + i] += s[i] * g
            }
        }
        val pcm = ShortArray(lengthFrames) { (mix[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

        try {
            val t = AudioTrack.Builder()
                .setAudioAttributes(TickAudio.attributes)
                .setAudioFormat(TickAudio.format)
                .setBufferSizeInBytes(pcm.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            if (t.state != AudioTrack.STATE_NO_STATIC_DATA && t.state != AudioTrack.STATE_INITIALIZED) {
                t.release()
                return
            }
            t.write(pcm, 0, pcm.size)
            TickAudio.routeToSpeaker(context, t)
            t.play()
            track = t
            val durationMs = lengthFrames * 1000L / sr
            handler.postDelayed({ if (track === t) stop() }, durationMs + 300)
        } catch (e: Exception) {
            Log.w(TAG, "Preview failed", e)
        }
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        track?.let {
            try {
                it.stop()
            } catch (_: IllegalStateException) {
            }
            it.release()
        }
        track = null
    }
}
