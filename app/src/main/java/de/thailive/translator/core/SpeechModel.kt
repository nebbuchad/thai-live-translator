package de.thailive.translator.core

/** Multilingual Whisper models exported for sherpa-onnx. Sizes are estimates for planning only. */
enum class SpeechModel(val id: String, val estimatedBytes: Long) {
    ACCURATE("turbo", 1_050_000_000L),
    FAST("small", 380_000_000L);

    val encoder get() = "$id-encoder.int8.onnx"
    val decoder get() = "$id-decoder.int8.onnx"
    val tokens get() = "$id-tokens.txt"
    val files get() = listOf(tokens, encoder, decoder)

    fun url(file: String) =
        "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id/resolve/main/$file"

    companion object {
        /** The accurate model is meant for phones with 8 GB of memory (reported as a bit less). */
        fun recommendedFor(totalMemoryBytes: Long): SpeechModel =
            if (totalMemoryBytes >= 7_000_000_000L) ACCURATE else FAST

        fun byId(id: String?): SpeechModel? = values().firstOrNull { it.id == id }
    }
}
