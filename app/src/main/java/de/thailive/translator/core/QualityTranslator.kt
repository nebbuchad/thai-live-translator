package de.thailive.translator.core

import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** A language model on the phone. */
interface LocalModel {
    /** Blocks until the whole answer is there. */
    fun complete(prompt: String): String

    /** Makes a running [complete] return soon. */
    fun cancel()
}

/** Prompt and answer checks for the translation model (Hy-MT3 format). */
object TranslationPrompt {
    fun build(text: String, to: String): String =
        "Translate the following text into ${Languages.name(to, Locale.ENGLISH)}. Note that you should " +
            "**only output the translated result without any additional explanation**:\n\n$text"

    /** The usable translation, or null if the answer does not look like one. */
    fun check(answer: String, source: String, to: String): String? {
        val text = answer.trim().removeSurrounding("\"").removeSurrounding("„", "“").trim()
        if (text.isEmpty() || text.contains("<|") || text.contains("**")) return null
        if (text.length > 60 + source.length * 5) return null
        if (TextRules.collapseLoops(text).length < text.length) return null
        val thai = TextRules.isMostlyThaiScript(text)
        val letters = text.any { it.isLetter() }
        if (letters && (to == Languages.THAI) != thai) return null
        return text
    }
}

/**
 * Uses the better model while it is fast enough and gives usable answers,
 * otherwise the fast baseline. After [maxFailures] failures in a row the better
 * model is left alone until the next start.
 */
class QualityTranslator(
    private val model: LocalModel,
    private val baseline: TextTranslator,
    private val timeoutMs: Long = 8_000,
    private val maxFailures: Int = 2,
    private val onGivenUp: () -> Unit = {},
) : TextTranslator {
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "translation-model").apply { isDaemon = true } }
    private var failures = 0

    val active: Boolean get() = failures < maxFailures

    override fun translate(text: String, from: String, to: String): String {
        if (active) {
            val better = ask(text, to)
            if (better != null) { failures = 0; return better }
            failures++
            if (!active) onGivenUp()
        }
        return baseline.translate(text, from, to)
    }

    private fun ask(text: String, to: String): String? {
        val answer = executor.submit(Callable { model.complete(TranslationPrompt.build(text, to)) })
        return try {
            TranslationPrompt.check(answer.get(timeoutMs, TimeUnit.MILLISECONDS), text, to)
        } catch (e: TimeoutException) {
            model.cancel()
            null
        } catch (e: ExecutionException) {
            null
        }
    }

    fun close() {
        model.cancel()
        executor.shutdown()
    }
}
