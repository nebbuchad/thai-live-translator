package de.thailive.translator.core

import kotlin.math.log10
import kotlin.math.sqrt

/** Converts a mono stream to 16 kHz. Bluetooth hands-free audio can arrive with 8 kHz. */
class Resampler(private val inputRate: Int, private val outputRate: Int = UtteranceSegmenter.SAMPLE_RATE) {
    private val step = inputRate.toDouble() / outputRate
    private var rest = FloatArray(0)
    private var position = 0.0

    fun process(input: FloatArray): FloatArray {
        if (inputRate == outputRate) return input
        val data = rest + input
        val out = ArrayList<Float>((input.size / step).toInt() + 2)
        val reach = maxOf(2, Math.ceil(step).toInt() + 1)
        while (position + reach <= data.size) {
            val i = position.toInt()
            if (step > 1.0) {
                val n = Math.round(step).toInt().coerceAtLeast(1)
                var sum = 0f
                for (k in 0 until n) sum += data[i + k]
                out.add(sum / n)
            } else {
                val f = (position - i).toFloat()
                out.add(data[i] * (1 - f) + data[i + 1] * f)
            }
            position += step
        }
        val used = position.toInt().coerceAtMost(data.size)
        rest = data.copyOfRange(used, data.size)
        position -= used
        return out.toFloatArray()
    }
}

/** Collects samples and hands them out in windows of a fixed size. */
class WindowBuffer(private val size: Int = UtteranceSegmenter.WINDOW) {
    private var window = FloatArray(size)
    private var filled = 0

    fun add(samples: FloatArray, onWindow: (FloatArray) -> Unit) {
        var i = 0
        while (i < samples.size) {
            val n = minOf(size - filled, samples.size - i)
            samples.copyInto(window, filled, i, i + n)
            filled += n
            i += n
            if (filled == size) { onWindow(window); window = FloatArray(size); filled = 0 }
        }
    }
}

/** Puts the last [size] samples of the previous window in front of each window. */
class WindowContext(private val size: Int = 64) {
    private var last = FloatArray(size)

    fun extend(window: FloatArray): FloatArray {
        val extended = last + window
        last = extended.copyOfRange(extended.size - size, extended.size)
        return extended
    }

    fun reset() { last = FloatArray(size) }
}

object Level {
    const val FLOOR_DB = -90f

    /** Loudness in dB below full scale (0 is the maximum). */
    fun db(samples: FloatArray): Float {
        if (samples.isEmpty()) return FLOOR_DB
        var sum = 0.0
        for (s in samples) sum += s * s
        val rms = sqrt(sum / samples.size)
        return if (rms <= 0.0) FLOOR_DB else (20 * log10(rms)).toFloat().coerceAtLeast(FLOOR_DB)
    }
}

data class MicTestResult(val voiceDb: Float, val noiseDb: Float, val speechMs: Long) {
    /** How far the voice stands out from the background; more is better. */
    val clearnessDb: Float get() = (voiceDb - noiseDb).coerceAtLeast(0f)
    val heardSpeech: Boolean get() = speechMs >= 500
}

/** Measures one microphone while somebody talks for a few seconds. */
class MicTest {
    private val voice = ArrayList<Float>()
    private val noise = ArrayList<Float>()

    fun add(window: FloatArray, speechProbability: Float) {
        val db = Level.db(window)
        if (speechProbability >= UtteranceSegmenter.START) voice.add(db)
        else if (speechProbability < UtteranceSegmenter.STAY) noise.add(db)
    }

    fun result() = MicTestResult(median(voice), median(noise), voice.size * UtteranceSegmenter.WINDOW_MS)

    private fun median(v: List<Float>): Float = if (v.isEmpty()) Level.FLOOR_DB else v.sorted()[v.size / 2]

    companion object {
        /** Better microphone, or null if the difference is too small or nothing was heard. */
        fun better(phone: MicTestResult, car: MicTestResult): Microphone? = when {
            !phone.heardSpeech && !car.heardSpeech -> null
            !car.heardSpeech -> Microphone.PHONE
            !phone.heardSpeech -> Microphone.CAR
            phone.clearnessDb - car.clearnessDb > 3f -> Microphone.PHONE
            car.clearnessDb - phone.clearnessDb > 3f -> Microphone.CAR
            else -> null
        }
    }
}

/** 16 bit PCM audio as written by the text-to-speech engine. */
class WavAudio(val sampleRate: Int, val channels: Int, val samples: ShortArray) {
    companion object {
        /** Returns null if this is not an uncompressed 16 bit WAV file. */
        fun parse(bytes: ByteArray): WavAudio? {
            fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
            fun u8(at: Int) = bytes[at].toInt() and 0xFF
            fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
            fun u32(at: Int) = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
            if (bytes.size < 12 || tag(0) != "RIFF" || tag(8) != "WAVE") return null
            var at = 12
            var rate = 0
            var channels = 0
            while (at + 8 <= bytes.size) {
                val id = tag(at)
                val size = u32(at + 4)
                val body = at + 8
                if (id == "fmt ") {
                    if (body + 16 > bytes.size || u16(body) != 1 || u16(body + 14) != 16) return null
                    channels = u16(body + 2)
                    rate = u32(body + 4).toInt()
                } else if (id == "data") {
                    if (rate <= 0 || channels !in 1..2) return null
                    // Engines that stream may leave a wrong length in the header.
                    val available = (bytes.size - body).toLong()
                    val length = (if (size == 0L) available else minOf(size, available)).toInt()
                    return WavAudio(rate, channels, ShortArray(length / 2) { u16(body + 2 * it).toShort() })
                }
                val next = body + size + (size and 1)
                if (next > bytes.size) return null
                at = next.toInt()
            }
            return null
        }
    }
}
