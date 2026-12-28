package de.thailive.translator.core

sealed class Route {
    data class Translate(val from: String, val to: String) : Route()
    data class Unsupported(val language: String) : Route()
    object Nothing : Route()
}

/**
 * Decides the translation direction. Thai always goes into the other person's
 * most recently detected language, everything else goes into Thai.
 */
class TurnRouter(initialPartner: String = Languages.DEFAULT_PARTNER) {
    @Volatile
    var partner: String = initialPartner
        private set

    /** True once a non-Thai language was really heard, not just the default. */
    @Volatile
    var partnerDetected: Boolean = false
        private set

    fun route(detectedLanguage: String, text: String): Route {
        if (text.isBlank()) return Route.Nothing
        if (TextRules.isMostlyThaiScript(text)) return Route.Translate(Languages.THAI, partner)
        val code = Languages.toMlKit(detectedLanguage) ?: return Route.Unsupported(detectedLanguage)
        if (code == Languages.THAI) return Route.Translate(Languages.THAI, partner)
        partner = code
        partnerDetected = true
        return Route.Translate(code, Languages.THAI)
    }

    /**
     * Language detection is unreliable on a single short word. Once the other
     * language is known, very short utterances may only be Thai or that language.
     */
    fun candidatesFor(speechMs: Long): List<String> =
        if (partnerDetected && speechMs < SHORT_UTTERANCE_MS) listOf(Languages.THAI, partner)
        else emptyList()

    companion object {
        const val SHORT_UTTERANCE_MS = 1000L
    }
}
