package de.thailive.translator.core

/** One finished utterance: 16 kHz mono samples and a speech probability per window. */
class Utterance(val samples: FloatArray, val probabilities: FloatArray, val speechMs: Long)

/**
 * Turns a stream of audio windows with speech probabilities into utterances.
 * An utterance ends only after [silenceMs] of uninterrupted silence, so short
 * pauses in the middle of a sentence do not cut it.
 */
class UtteranceSegmenter(silenceMs: Int = DEFAULT_SILENCE_MS, maxUtteranceMs: Int = 120_000) {
    val silenceMs: Int = silenceMs.coerceIn(MIN_SILENCE_MS, MAX_SILENCE_MS)

    private val silenceWindowsToEnd = ceilDiv(this.silenceMs * SAMPLES_PER_MS, WINDOW)
    private val maxWindows = maxUtteranceMs * SAMPLES_PER_MS / WINDOW
    private val preRoll = ArrayDeque<Pair<FloatArray, Float>>()
    private val windows = ArrayList<FloatArray>()
    private val probabilities = ArrayList<Float>()
    private var speechWindows = 0
    private var silentRun = 0
    private var active = false
    private var previousWasSpeech = false

    /** True while someone is speaking, including a pause that is still too short. */
    val isSpeaking: Boolean get() = active && speechWindows >= MIN_SPEECH_WINDOWS

    /** Feed exactly [WINDOW] samples. Returns an utterance when one has just ended. */
    fun push(window: FloatArray, probability: Float): Utterance? {
        require(window.size == WINDOW) { "Expected $WINDOW samples, got ${window.size}" }
        val speech = probability >= START || (previousWasSpeech && probability >= STAY)
        previousWasSpeech = speech

        if (!active) {
            if (!speech) {
                preRoll.addLast(window to probability)
                if (preRoll.size > PRE_ROLL_WINDOWS) preRoll.removeFirst()
                return null
            }
            active = true
            for ((w, p) in preRoll) { windows.add(w); probabilities.add(p) }
            preRoll.clear()
        }

        windows.add(window)
        probabilities.add(probability)
        if (speech) { speechWindows++; silentRun = 0 } else silentRun++

        return if (silentRun >= silenceWindowsToEnd || windows.size >= maxWindows) finish() else null
    }

    /** Ends the running utterance now, or returns null if there was no real speech. */
    fun flush(): Utterance? = if (active) finish() else { reset(); null }

    fun reset() {
        preRoll.clear(); windows.clear(); probabilities.clear()
        speechWindows = 0; silentRun = 0; active = false; previousWasSpeech = false
    }

    private fun finish(): Utterance? {
        val enough = speechWindows >= MIN_SPEECH_WINDOWS
        val keep = windows.size - (silentRun - TAIL_WINDOWS).coerceAtLeast(0)
        val result = if (!enough) null else {
            val samples = FloatArray(keep * WINDOW)
            for (i in 0 until keep) windows[i].copyInto(samples, i * WINDOW)
            Utterance(samples, FloatArray(keep) { probabilities[it] }, speechWindows * WINDOW_MS)
        }
        reset()
        return result
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val SAMPLES_PER_MS = SAMPLE_RATE / 1000
        const val WINDOW = 512
        const val WINDOW_MS = (WINDOW / SAMPLES_PER_MS).toLong() // 32 ms
        const val DEFAULT_SILENCE_MS = 1500
        const val MIN_SILENCE_MS = 1000
        const val MAX_SILENCE_MS = 3000
        const val START = 0.5f
        const val STAY = 0.35f
        private const val PRE_ROLL_WINDOWS = 10 // about 0.3 s before the first sound
        private const val TAIL_WINDOWS = 10
        private const val MIN_SPEECH_WINDOWS = 8 // about 0.25 s of speech

        private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b
    }
}
