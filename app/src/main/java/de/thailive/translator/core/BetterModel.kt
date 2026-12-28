package de.thailive.translator.core

data class RemoteFile(val path: String, val size: Long)

/** Tencent Hy-MT2-1.8B in 1.25 bit: a pure translation model of about 440 MB, Apache-2.0. */
object BetterModel {
    const val REPOSITORY = "tencent/Hy-MT2-1.8B-1.25Bit-GGUF"
    const val FILE_LIST_URL = "https://huggingface.co/api/models/$REPOSITORY/tree/main"
    const val ESTIMATED_BYTES = 440_000_000L
    const val MIN_MEMORY_BYTES = 5_000_000_000L // phones sold with 6 GB report a bit less

    /** Languages of the model; all others stay with the baseline. */
    private val LANGUAGES = ("zh en fr pt es ja tr ru ar ko th it de vi ms id tl hi pl cs nl km my fa gu ur te mr he bn ta uk").split(' ').toSet()

    fun supports(from: String, to: String) = from in LANGUAGES && to in LANGUAGES

    fun runsOn(totalMemoryBytes: Long) = totalMemoryBytes >= MIN_MEMORY_BYTES

    fun url(path: String) = "https://huggingface.co/$REPOSITORY/resolve/main/$path"

    /** Reads the public file list of a Hugging Face repository. */
    fun parseFileList(json: String): List<RemoteFile> =
        PATH.findAll(json).map { m ->
            // The size of the same entry stands before or after the path; entries start with "type".
            val start = json.lastIndexOf("\"type\"", m.range.first).coerceAtLeast(0)
            val end = json.indexOf("\"type\"", m.range.last).let { if (it < 0) json.length else it }
            val size = SIZE.find(json.substring(start, end))?.groupValues?.get(1)?.toLongOrNull() ?: 0L
            RemoteFile(m.groupValues[1], size)
        }.toList()

    /** The app is made for the 1.25-bit file; other sizes would need more memory. */
    fun choose(files: List<RemoteFile>): RemoteFile? {
        val single = files.filter { it.path.endsWith(".gguf", true) && !Regex("-\\d+-of-\\d+").containsMatchIn(it.path) }
        return PREFERRED.firstNotNullOfOrNull { q -> single.firstOrNull { it.path.contains(q, ignoreCase = true) } }
    }

    private val PREFERRED = listOf("1.25bit", "STQ1_0")
    private val PATH = Regex("\"path\"\\s*:\\s*\"([^\"\\\\]+)\"")
    private val SIZE = Regex("\"size\"\\s*:\\s*(\\d+)")
}
