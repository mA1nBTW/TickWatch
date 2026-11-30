package ua.pavlenko.tickwatch.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavDecoderTest {

    private fun wav16(rate: Int, channels: Int, samples: ShortArray): ByteArray {
        val data = samples.size * 2
        val b = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            .putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
        b.put("data".toByteArray()).putInt(data)
        samples.forEach { b.putShort(it) }
        return b.array()
    }

    @Test
    fun decodesMono16() {
        val out = WavDecoder.decode(wav16(48_000, 1, shortArrayOf(0, 16384, -16384, 32767)), 48_000)
        assertEquals(4, out.size)
        assertEquals(0.5f, out[1], 1e-4f)
        assertEquals(-0.5f, out[2], 1e-4f)
    }

    @Test
    fun downmixesStereo() {
        val out = WavDecoder.decode(wav16(48_000, 2, shortArrayOf(16384, 0, 0, -16384)), 48_000)
        assertEquals(2, out.size)
        assertEquals(0.25f, out[0], 1e-4f)
        assertEquals(-0.25f, out[1], 1e-4f)
    }

    @Test
    fun resamples44100To48000() {
        val src = ShortArray(44_100) { 1000 }
        val out = WavDecoder.decode(wav16(44_100, 1, src), 48_000)
        assertEquals(1.0, out.size / 48_000.0, 0.001)
    }

    @Test
    fun bundledSoundsDecode() {
        val dir = listOf("src/main/res/raw", "app/src/main/res/raw").map(::File).firstOrNull { it.isDirectory } ?: return
        dir.listFiles { f -> f.name.endsWith(".wav") }!!.forEach { f ->
            val out = WavDecoder.decode(f.readBytes(), 48_000)
            // Ticks are short clicks; stopwatch signals (mark_*) ring for up to 2 s
            val range = if (f.name.startsWith("mark_")) 4_800..96_000 else 400..4_000
            assertTrue("${f.name}: ${out.size}", out.size in range)
        }
    }
}
