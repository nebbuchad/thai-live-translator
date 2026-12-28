package de.thailive.translator.core

/** Checks on recognised text. */
object TextRules {
    fun isMostlyThaiScript(text: String): Boolean {
        var thai = 0
        var letters = 0
        for (c in text) {
            if (c in '\u0E01'..'\u0E4E') { thai++; letters++ } else if (c.isLetter()) letters++
        }
        return letters > 0 && thai * 2 > letters
    }

    /**
     * Removes what Whisper invents on noise: pure sound descriptions such as
     * "[Musik]" or "(Applaus)", and text without a single letter or digit.
     */
    fun clean(raw: String): String {
        val text = raw.replace(Regex("\\s+"), " ").trim()
        val withoutNotes = text.replace(Regex("\\[[^\\]]*\\]|\\([^)]*\\)|♪[^♪]*♪?"), "").trim()
        if (withoutNotes.none { it.isLetterOrDigit() }) return ""
        return collapseLoops(withoutNotes)
    }

    /** Whisper can get stuck and repeat a phrase many times; keep it once. */
    internal fun collapseLoops(text: String): String =
        LOOP.replace(text) { it.groupValues[1] }.trim()

    // A phrase of 4 to 40 characters repeated five or more times in a row.
    private val LOOP = Regex("(.{4,40}?)\\1{4,}")
}
