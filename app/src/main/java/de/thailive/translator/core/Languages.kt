package de.thailive.translator.core

import java.util.Locale

/**
 * Language codes. Speech recognition (Whisper) and translation (ML Kit) use
 * slightly different lists, this is the single place that connects them.
 */
object Languages {
    const val THAI = "th"
    const val DEFAULT_PARTNER = "de"

    /** Languages listed in the ML Kit translation documentation (59). */
    val ML_KIT: Set<String> = (
        "af ar be bg bn ca cs cy da de el en eo es et fa fi fr ga gl gu he hi hr ht hu id is it ja " +
            "ka kn ko lt lv mk mr ms mt nl no pl pt ro ru sk sl sq sv sw ta te th tl tr uk ur vi zh"
        ).split(" ").toSet()

    /** Languages in OpenAI's multilingual Whisper tokenizer (100). */
    val WHISPER: Set<String> = (
        "af am ar as az ba be bg bn bo br bs ca cs cy da de el en es et eu fa fi fo fr gl gu ha haw " +
            "he hi hr ht hu hy id is it ja jw ka kk km kn ko la lb ln lo lt lv mg mi mk ml mn mr ms " +
            "mt my ne nl nn no oc pa pl ps pt ro ru sa sd si sk sl sn so sq sr su sv sw ta te tg th " +
            "tk tl tr tt uk ur uz vi yi yo yue zh"
        ).split(" ").toSet()

    /** Close variants that Whisper names separately but ML Kit does not. */
    private val VARIANTS = mapOf("nn" to "no", "yue" to "zh", "bs" to "hr", "iw" to "he")

    /** ML Kit code for a detected language, or null if ML Kit cannot translate it. */
    fun toMlKit(whisperCode: String): String? {
        val code = whisperCode.trim().lowercase(Locale.ROOT)
        val mapped = VARIANTS[code] ?: code
        return mapped.takeIf { it in ML_KIT }
    }

    /** Languages (other than Thai) that can be both understood and translated. */
    val PARTNERS: Set<String> = ML_KIT.filter { it != THAI && it in WHISPER }.toSet()

    /** Display name for the user interface or a prompt. */
    fun name(code: String, inLanguage: Locale): String {
        val name = Locale.forLanguageTag(code).getDisplayLanguage(inLanguage)
        return if (name.isBlank()) code else name
    }

    /** BCP-47 tag for text to speech. */
    fun speechTag(code: String): String = when (code) {
        "th" -> "th-TH"
        "de" -> "de-DE"
        "en" -> "en-US"
        "zh" -> "zh-CN"
        "no" -> "nb-NO"
        "tl" -> "fil-PH"
        else -> code
    }
}
