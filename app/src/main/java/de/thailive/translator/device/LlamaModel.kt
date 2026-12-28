package de.thailive.translator.device

import de.thailive.translator.core.LocalModel
import java.io.File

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
                if (!processorFits()) false
                else { System.loadLibrary("better_translation"); true }
            } catch (e: UnsatisfiedLinkError) {
                false
            }
        }

        /** The native part uses dot product instructions, which some older phones lack. */
        private fun processorFits(): Boolean = try {
            File("/proc/cpuinfo").readLines().filter { it.startsWith("Features") }
                .let { cores -> cores.isNotEmpty() && cores.all { "asimddp" in it.split(' ') } }
        } catch (e: Exception) {
            false
        }

        @JvmStatic private external fun nativeLoad(path: ByteArray, threads: Int): Long
        @JvmStatic private external fun nativeComplete(handle: Long, prompt: ByteArray, maxTokens: Int): ByteArray
        @JvmStatic private external fun nativeCancel(handle: Long)
    }
}
