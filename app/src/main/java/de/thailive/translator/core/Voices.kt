package de.thailive.translator.core

import java.util.Locale

/** What the phone's text-to-speech says about one voice. */
data class VoiceInfo(
    val id: String,
    val language: String,
    val region: String,
    val needsNetwork: Boolean,
    val installed: Boolean,
    val quality: Int,
)

enum class VoiceState { READY, LOADABLE, NONE }

/**
 * Finds the voice for a language. Thai is always needed; the other language is
 * only known once somebody speaks, so every partner language gets a voice.
 */
object Voices {
    /** Thai first, then the most likely partners, then the rest. */
    val WANTED: List<String> =
        listOf(Languages.THAI, Languages.DEFAULT_PARTNER, "en").let { first -> first + (Languages.PARTNERS - first.toSet()).sorted() }

    private val ALIASES = mapOf("iw" to "he", "in" to "id", "nb" to "no", "nn" to "no", "fil" to "tl", "cmn" to "zh")

    /** Some phones report three-letter codes such as "deu". */
    private val THREE_LETTERS: Map<String, String> = WANTED.associateBy { Locale.forLanguageTag(it).isO3Language }

    private fun code(language: String): String {
        val l = language.lowercase(Locale.ROOT)
        return ALIASES[l] ?: THREE_LETTERS[l] ?: l
    }

    private fun matching(voices: List<VoiceInfo>, language: String): List<VoiceInfo> {
        val region = Locale.forLanguageTag(Languages.speechTag(language)).country.ifEmpty { language.uppercase(Locale.ROOT) }
        return voices.filter { code(it.language) == language }
            .sortedWith(compareByDescending<VoiceInfo> { it.region.equals(region, ignoreCase = true) }.thenByDescending { it.quality })
    }

    /** Works without internet right now. */
    fun ready(voices: List<VoiceInfo>, language: String): VoiceInfo? =
        matching(voices, language).firstOrNull { it.installed && !it.needsNetwork }

    /** Would work without internet, but has to be downloaded first. */
    fun loadable(voices: List<VoiceInfo>, language: String): VoiceInfo? =
        matching(voices, language).firstOrNull { !it.installed && !it.needsNetwork }

    fun online(voices: List<VoiceInfo>, language: String): VoiceInfo? =
        matching(voices, language).firstOrNull { it.needsNetwork }

    fun known(voices: List<VoiceInfo>, language: String): Boolean = matching(voices, language).isNotEmpty()

    fun state(voices: List<VoiceInfo>, language: String): VoiceState = when {
        ready(voices, language) != null -> VoiceState.READY
        loadable(voices, language) != null -> VoiceState.LOADABLE
        else -> VoiceState.NONE
    }
}
