package ua.pavlenko.tickwatch.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import ua.pavlenko.tickwatch.data.TickSound

/** Cache of decoded samples (float, mono, 48 kHz). */
object SoundBank {
    const val SAMPLE_RATE = 48_000
    private const val TAG = "SoundBank"
    private val cache = HashMap<Int, FloatArray>()

    @Synchronized
    fun get(context: Context, resId: Int): FloatArray = cache.getOrPut(resId) {
        try {
            val bytes = context.resources.openRawResource(resId).use { it.readBytes() }
            WavDecoder.decode(bytes, SAMPLE_RATE)
        } catch (e: Exception) {
            Log.e(TAG, "Cannot load sound $resId", e)
            FloatArray(0)
        }
    }

    /** All "tick" and "tock" variants of a sound. Empty (failed to load) ones are dropped. */
    fun load(context: Context, sound: TickSound): TickSamples = TickSamples(
        sound.ticks.map { get(context, it) }.filter { it.isNotEmpty() },
        sound.tocks.map { get(context, it) }.filter { it.isNotEmpty() },
    )
}

/** Sample sets for even ("tick") and odd ("tock") beats. */
class TickSamples(private val ticks: List<FloatArray>, private val tocks: List<FloatArray>) {
    /** Sample for beat k: parity picks the group, a hash picks the variant within it. */
    fun forBeat(k: Long): FloatArray? {
        val group = if (k and 1L == 0L) ticks else tocks.ifEmpty { ticks }
        if (group.isEmpty()) return null
        return group[BeatVariation.variantIndex(k, group.size)]
    }
}

/** Shared audio output parameters for the engine and the preview. */
object TickAudio {
    /**
     * USAGE_MEDIA: loudness follows the watch "Media" volume; ticking is not silenced in "Vibrate".
     * Audio focus is NOT requested - otherwise ticking would pause music and podcasts.
     */
    val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    val format: AudioFormat = AudioFormat.Builder()
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .setSampleRate(SoundBank.SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .build()

    /** Ticking always plays from the watch speaker, even with Bluetooth headphones connected. */
    fun routeToSpeaker(context: Context, track: AudioTrack) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?.let { track.setPreferredDevice(it) }
    }
}
