package ua.pavlenko.tickwatch.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal WAV decoder (no Android, covered by tests).
 * Handles PCM 8/16/24/32-bit and 32-bit float, mono and stereo (downmixed to mono).
 * If the file sample rate differs from the target - linear resampling.
 * This makes it possible to simply drop your own ticking recording into res/raw.
 */
object WavDecoder {

    /** Length limit for one beat: longer than a second is certainly not a tick. */
    private const val MAX_SECONDS = 1.0

    fun decode(bytes: ByteArray, targetRate: Int): FloatArray {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && tag(buf, 0) == "RIFF" && tag(buf, 8) == "WAVE") { "Not a WAV file" }

        var format = -1
        var channels = 0
        var rate = 0
        var bits = 0
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = tag(buf, pos)
            val size = buf.getInt(pos + 4)
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    format = buf.getShort(body).toInt() and 0xFFFF
                    channels = buf.getShort(body + 2).toInt()
                    rate = buf.getInt(body + 4)
                    bits = buf.getShort(body + 14).toInt()
                    if (format == 0xFFFE && size >= 26) {
                        // WAVE_FORMAT_EXTENSIBLE: the real format is in the first 2 bytes of the SubFormat GUID
                        format = buf.getShort(body + 24).toInt() and 0xFFFF
                    }
                }
                "data" -> {
                    dataOffset = body
                    dataSize = minOf(size, bytes.size - body)
                }
            }
            if (dataOffset >= 0 && format >= 0) break
            pos = body + size + (size and 1) // chunks are 2-byte aligned
        }
        require(format == 1 || format == 3) { "Unsupported WAV format $format" }
        require(channels in 1..8 && rate > 0 && dataOffset >= 0) { "Broken WAV header" }

        val bytesPerSample = bits / 8
        require(bytesPerSample in 1..4) { "Unsupported bit depth $bits" }
        val frameBytes = bytesPerSample * channels
        var frames = dataSize / frameBytes
        frames = minOf(frames, (rate * MAX_SECONDS).toInt())

        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var acc = 0f
            for (c in 0 until channels) {
                acc += readSample(buf, dataOffset + i * frameBytes + c * bytesPerSample, bits, format)
            }
            mono[i] = acc / channels
        }
        return if (rate == targetRate) mono else resample(mono, rate, targetRate)
    }

    private fun readSample(buf: ByteBuffer, p: Int, bits: Int, format: Int): Float = when {
        format == 3 && bits == 32 -> buf.getFloat(p)
        bits == 8 -> ((buf.get(p).toInt() and 0xFF) - 128) / 128f
        bits == 16 -> buf.getShort(p) / 32768f
        bits == 24 -> {
            val v = (buf.get(p).toInt() and 0xFF) or
                ((buf.get(p + 1).toInt() and 0xFF) shl 8) or
                (buf.get(p + 2).toInt() shl 16)
            v / 8388608f
        }
        bits == 32 -> buf.getInt(p) / 2147483648f
        else -> 0f
    }

    fun resample(src: FloatArray, from: Int, to: Int): FloatArray {
        if (src.isEmpty()) return src
        val outLen = ((src.size.toLong() * to) / from).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val step = from.toDouble() / to
        for (i in 0 until outLen) {
            val x = i * step
            val i0 = x.toInt().coerceAtMost(src.size - 1)
            val i1 = (i0 + 1).coerceAtMost(src.size - 1)
            val t = (x - i0).toFloat()
            out[i] = src[i0] * (1 - t) + src[i1] * t
        }
        return out
    }

    private fun tag(buf: ByteBuffer, p: Int): String =
        String(charArrayOf(buf.get(p).toInt().toChar(), buf.get(p + 1).toInt().toChar(),
            buf.get(p + 2).toInt().toChar(), buf.get(p + 3).toInt().toChar()))
}
