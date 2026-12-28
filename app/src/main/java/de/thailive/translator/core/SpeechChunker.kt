package de.thailive.translator.core

/**
 * Whisper reads at most 30 seconds at once. Longer utterances are cut at the
 * longest pause for recognition only; they are still translated as one text.
 */
object SpeechChunker {
    private const val WINDOWS_PER_SECOND = 1000.0 / UtteranceSegmenter.WINDOW_MS

    fun split(utterance: Utterance, minSeconds: Int = 12, maxSeconds: Int = 25): List<FloatArray> {
        val w = UtteranceSegmenter.WINDOW
        val min = (minSeconds * WINDOWS_PER_SECOND).toInt()
        val max = (maxSeconds * WINDOWS_PER_SECOND).toInt()
        val p = utterance.probabilities
        val chunks = ArrayList<FloatArray>()
        var start = 0
        while (p.size - start > max) {
            val cut = bestCut(p, start + min, start + max)
            chunks.add(utterance.samples.copyOfRange(start * w, cut * w))
            start = cut
        }
        chunks.add(utterance.samples.copyOfRange(start * w, p.size * w))
        return chunks
    }

    private fun bestCut(p: FloatArray, from: Int, to: Int): Int {
        var bestStart = -1
        var bestLength = 0
        var runStart = -1
        for (i in from..to) {
            val silent = i < to && p[i] < UtteranceSegmenter.STAY
            if (silent && runStart < 0) runStart = i
            if (!silent && runStart >= 0) {
                if (i - runStart > bestLength) { bestLength = i - runStart; bestStart = runStart }
                runStart = -1
            }
        }
        if (bestStart >= 0) return bestStart + bestLength / 2
        return (from until to).minByOrNull { p[it] }!!
    }
}
