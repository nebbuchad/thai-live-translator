package de.thailive.translator.core

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class AudioToolsTest {
    private fun sine(rate: Int, hz: Double = 440.0) = FloatArray(rate) { (0.5 * sin(2 * PI * hz * it / rate)).toFloat() }

    private fun crossings(x: FloatArray) = (1 until x.size).count { x[it - 1] < 0 && x[it] >= 0 }

    @Test fun resamplingKeepsLengthPitchAndLoudness() {
        for (rate in listOf(8000, 16000, 44100, 48000)) {
            val r = Resampler(rate)
            val out = sine(rate).toList().chunked(333).flatMap { r.process(it.toFloatArray()).toList() }.toFloatArray()
            assertTrue("$rate: ${out.size}", abs(out.size - 16_000) < 20)
            assertTrue("$rate: ${crossings(out)}", abs(crossings(out) - 440) <= 1)
            assertEquals(-9.03f, Level.db(out), 0.5f)
        }
    }

    @Test fun windowsAreCompleteAndInOrder() {
        val got = ArrayList<Float>()
        val b = WindowBuffer(4)
        b.add(floatArrayOf(1f, 2f, 3f)) { got.addAll(it.toList()) }
        b.add(floatArrayOf(4f, 5f, 6f, 7f, 8f, 9f)) { got.addAll(it.toList()) }
        assertEquals((1..8).map { it.toFloat() }, got)
    }

    @Test fun levels() {
        assertEquals(-90f, Level.db(FloatArray(10)))
        assertEquals(0f, Level.db(FloatArray(10) { 1f }), 0.01f)
    }

    @Test fun micComparison() {
        fun run(voice: Float, noise: Float) = MicTest().apply {
            repeat(40) { add(FloatArray(512) { voice }, 0.9f); add(FloatArray(512) { noise }, 0.01f) }
        }.result()
        val good = run(0.3f, 0.003f)
        val poor = run(0.05f, 0.02f)
        assertEquals(40f, good.clearnessDb, 0.1f)
        assertEquals(Microphone.CAR, MicTest.better(poor, good))
        assertEquals(Microphone.PHONE, MicTest.better(good, poor))
        assertNull(MicTest.better(good, good))
        assertEquals(Microphone.PHONE, MicTest.better(poor, MicTest().result()))
        assertNull(MicTest.better(MicTest().result(), MicTest().result()))
    }

    private fun wav(dataSize: Int?, samples: ShortArray, format: Int = 1): ByteArray {
        val o = ByteArrayOutputStream()
        fun s(x: String) = o.write(x.toByteArray())
        fun i(x: Int) { for (k in 0..3) o.write(x shr (8 * k)) }
        fun h(x: Int) { o.write(x); o.write(x shr 8) }
        s("RIFF"); i(36); s("WAVE"); s("fmt "); i(16); h(format); h(1); i(24000); i(48000); h(2); h(16)
        s("LIST"); i(3); o.write(ByteArray(4))
        s("data"); i(dataSize ?: samples.size * 2); samples.forEach { h(it.toInt()) }
        return o.toByteArray()
    }

    @Test fun readsWav() {
        val x = shortArrayOf(1, -2, 32767, -32768)
        for (size in listOf(null, 0, -1)) {
            val w = WavAudio.parse(wav(size, x))!!
            assertEquals(24000, w.sampleRate)
            assertArrayEquals(x, w.samples)
        }
        assertNull(WavAudio.parse(wav(null, x, format = 3)))
        assertNull(WavAudio.parse(ByteArray(5)))
        assertNull(WavAudio.parse(ByteArray(100)))
    }

    @Test fun speechModelGetsTheEndOfThePreviousWindow() {
        val c = WindowContext(2)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 2f, 3f), c.extend(floatArrayOf(1f, 2f, 3f)), 0f)
        assertArrayEquals(floatArrayOf(2f, 3f, 4f, 5f, 6f), c.extend(floatArrayOf(4f, 5f, 6f)), 0f)
        c.reset()
        assertArrayEquals(floatArrayOf(0f, 0f, 7f), c.extend(floatArrayOf(7f)), 0f)
        assertEquals(576, WindowContext().extend(FloatArray(UtteranceSegmenter.WINDOW)).size)
    }
}
