package de.thailive.translator.core

/** Recognises Thai only, but better than the multilingual model. */
fun interface ThaiRecognizer {
    fun recognize(samples: FloatArray): String
}

/**
 * The multilingual model finds out the language and transcribes. If the
 * language is Thai, the Thai model listens again and its text is used.
 */
class HybridTranscriber(private val multilingual: Transcriber, private val thai: ThaiRecognizer?) : Transcriber {
    override fun transcribe(samples: FloatArray, candidates: List<String>, language: String?): Transcript {
        if (language == Languages.THAI) {
            thaiText(samples)?.let { return Transcript(it, Languages.THAI) }
        }
        val general = multilingual.transcribe(samples, candidates, language)
        val isThai = general.language == Languages.THAI || TextRules.isMostlyThaiScript(general.text)
        // Noise that the general model reads as empty must stay empty.
        if (!isThai || TextRules.clean(general.text).isEmpty()) return general
        return Transcript(thaiText(samples) ?: general.text, Languages.THAI)
    }

    private fun thaiText(samples: FloatArray): String? = try {
        thai?.recognize(samples)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: RuntimeException) {
        null
    }
}
