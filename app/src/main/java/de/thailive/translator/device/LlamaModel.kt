package de.thailive.translator.device

import de.thailive.translator.core.LocalModel

/** Translation model through llama.cpp. Loading takes several seconds. */
class LlamaModel(path: String, threads: Int) : LocalModel {
    private val handle: Long = nativeLoad(path.toByteArray(), threads)

    override fun complete(prompt: String): String =
        String(nativeComplete(handle, prompt.toByteArray(), MAX_ANSWER_TOKENS), Charsets.UTF_8)

    override fun cancel() = nativeCancel(handle)

    companion object {
        private const val MAX_ANSWER_TOKENS = 400

        /** False if this build of the app does not contain the native part for this phone. */
        val available: Boolean by lazy {
            try {
                System.loadLibrary("better_translation")
                true
            } catch (e: UnsatisfiedLinkError) {
                false
            }
        }

        @JvmStatic private external fun nativeLoad(path: ByteArray, threads: Int): Long
        @JvmStatic private external fun nativeComplete(handle: Long, prompt: ByteArray, maxTokens: Int): ByteArray
        @JvmStatic private external fun nativeCancel(handle: Long)
    }
}
