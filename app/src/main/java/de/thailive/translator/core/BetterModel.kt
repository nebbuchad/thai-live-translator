package de.thailive.translator.core

data class RemoteFile(val path: String, val size: Long)

/** Tencent Hy-MT3-1.8B, a translation model under Apache-2.0, as GGUF for llama.cpp. */
object BetterModel {
    const val REPOSITORY = "tencent/Hy-MT3-1.8B-GGUF"
    const val FILE_LIST_URL = "https://huggingface.co/api/models/$REPOSITORY/tree/main"
    const val ESTIMATED_BYTES = 1_150_000_000L
    const val MIN_MEMORY_BYTES = 7_000_000_000L // phones sold with 8 GB report a bit less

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

    /** Smallest good quantisation first: it is faster and needs less memory. */
    fun choose(files: List<RemoteFile>): RemoteFile? {
        val single = files.filter { it.path.endsWith(".gguf", true) && !Regex("-\\d+-of-\\d+").containsMatchIn(it.path) }
        return PREFERRED.firstNotNullOfOrNull { q -> single.firstOrNull { it.path.contains(q, ignoreCase = true) } }
    }

    private val PREFERRED = listOf("Q4_K_M", "Q5_K_M", "Q6_K", "Q8_0")
    private val PATH = Regex("\"path\"\\s*:\\s*\"([^\"\\\\]+)\"")
    private val SIZE = Regex("\"size\"\\s*:\\s*(\\d+)")
}
