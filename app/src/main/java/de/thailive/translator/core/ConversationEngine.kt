package de.thailive.translator.core

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

data class Transcript(val text: String, val language: String)

interface Transcriber {
    /**
     * @param candidates if not empty, only these languages may be detected
     * @param language if not null, detection is skipped
     */
    fun transcribe(samples: FloatArray, candidates: List<String>, language: String?): Transcript
}

fun interface TextTranslator {
    /** @throws MissingPackException if a language pack is not on the phone */
    fun translate(text: String, from: String, to: String): String
}

class MissingPackException(val language: String) : Exception("Missing language pack: $language")

enum class SpeechResult { SPOKEN, VOICE_MISSING, FAILED, INTERRUPTED }

fun interface VoiceOutput {
    /**
     * Speaks and returns only when the sound has finished. Must return
     * INTERRUPTED soon after [stopped] becomes true.
     */
    fun speak(text: String, language: String, stopped: () -> Boolean): SpeechResult
}

enum class Phase { LISTENING, HEARING, TRANSCRIBING, TRANSLATING, SPEAKING }

sealed class Problem {
    data class UnsupportedLanguage(val language: String) : Problem()
    data class MissingPack(val language: String) : Problem()
    data class MissingVoice(val language: String) : Problem()
    data class VoiceFailed(val language: String) : Problem()
    data class Failure(val message: String) : Problem()
}

data class Turn(val original: String, val from: String, val translation: String, val to: String)

interface ConversationListener {
    fun onPhase(phase: Phase)
    fun onOriginal(text: String, language: String)
    fun onTurn(turn: Turn)
    fun onProblem(problem: Problem)
}

/**
 * The hands-free loop. The microphone thread calls [onWindow] all the time; a
 * worker thread recognises, translates and speaks. Speech heard while a
 * previous turn is being computed is kept and handled next. While the app
 * itself speaks, [acceptsAudio] is false and the audio is thrown away.
 */
class ConversationEngine(
    private val transcriber: Transcriber,
    private val translator: TextTranslator,
    private val voice: VoiceOutput,
    private val listener: ConversationListener,
    private val router: TurnRouter = TurnRouter(),
    silenceMs: Int = UtteranceSegmenter.DEFAULT_SILENCE_MS,
    /** How long to stay deaf after playback, because Bluetooth audio arrives late. */
    private val echoTailMs: () -> Long = { 800 },
    private val maxWaitForSpeakerMs: Long = 20_000,
) {
    private val segmenter = UtteranceSegmenter(silenceMs)
    private val queue = LinkedBlockingQueue<Utterance>()
    private val lock = Any()
    private val phaseLock = Any()
    private var worker: Thread? = null
    private var phase: Phase? = null

    @Volatile private var running = false
    @Volatile private var muted = false
    @Volatile private var busy = false
    @Volatile private var paused = false

    val acceptsAudio: Boolean get() = running && !muted && !paused

    fun start() {
        check(worker == null) { "Engine can only be started once" }
        running = true
        setPhase(Phase.LISTENING)
        worker = Thread({ loop() }, "translation").apply { start() }
    }

    fun stop() {
        running = false
        worker?.interrupt()
        synchronized(lock) { segmenter.reset() }
        queue.clear()
    }

    /** Phone call, lost connection and the like. What was heard so far is kept. */
    fun pause() {
        synchronized(lock) {
            if (paused) return
            paused = true
            if (!muted) segmenter.flush()?.let { queue.put(it) }
            segmenter.reset()
        }
    }

    /** A sentence that was interrupted by [pause] is spoken again from the start. */
    fun resume() { paused = false }

    /** For tests and orderly shutdown. */
    fun join(timeoutMs: Long) { worker?.join(timeoutMs) }

    /** Called by the microphone thread for every window of audio. */
    fun onWindow(window: FloatArray, probability: Float) {
        val hearing: Boolean
        synchronized(lock) {
            if (!acceptsAudio) return
            segmenter.push(window, probability)?.let { queue.put(it) }
            hearing = segmenter.isSpeaking
        }
        if (!busy && queue.isEmpty()) setPhase(if (hearing) Phase.HEARING else Phase.LISTENING)
    }

    private fun loop() {
        while (running) {
            try {
                val utterance = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                busy = true
                handle(utterance)
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                report(Problem.Failure(e.message ?: e.javaClass.simpleName))
            } finally {
                busy = false
            }
            if (queue.isEmpty()) setPhase(Phase.LISTENING)
        }
    }

    private fun handle(utterance: Utterance) {
        setPhase(Phase.TRANSCRIBING)
        val transcript = transcribe(utterance)
        if (!running) return
        when (val route = router.route(transcript.language, transcript.text)) {
            is Route.Nothing -> return
            is Route.Unsupported -> {
                listener.onOriginal(transcript.text, transcript.language)
                report(Problem.UnsupportedLanguage(route.language))
            }
            is Route.Translate -> translateAndSpeak(transcript.text, route)
        }
    }

    private fun transcribe(utterance: Utterance): Transcript {
        val parts = ArrayList<String>()
        var language: String? = null
        for (chunk in SpeechChunker.split(utterance)) {
            if (!running) break
            var t = transcriber.transcribe(chunk, router.candidatesFor(utterance.speechMs), language)
            // Lao is close to Thai and not translatable here. Since one side always
            // speaks Thai, a "Lao" result is read again as Thai.
            if (language == null && t.language == LAO) {
                t = transcriber.transcribe(chunk, emptyList(), Languages.THAI)
            }
            language = language ?: t.language
            TextRules.clean(t.text).takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        }
        return Transcript(parts.joinToString(" "), language ?: "")
    }

    private fun translateAndSpeak(text: String, route: Route.Translate) {
        listener.onOriginal(text, route.from)
        setPhase(Phase.TRANSLATING)
        val translated = try {
            translator.translate(text, route.from, route.to)
        } catch (e: MissingPackException) {
            report(Problem.MissingPack(e.language))
            return
        }
        if (!running) return
        listener.onTurn(Turn(text, route.from, translated, route.to))
        if (translated.isBlank()) return

        waitUntilNobodySpeaks()
        mute()
        try {
            var result = SpeechResult.INTERRUPTED
            while (running && result == SpeechResult.INTERRUPTED) {
                while (running && paused) Thread.sleep(30)
                if (!running) return
                setPhase(Phase.SPEAKING)
                result = voice.speak(translated, route.to) { !running || paused }
            }
            when (result) {
                SpeechResult.SPOKEN -> Thread.sleep(echoTailMs())
                SpeechResult.VOICE_MISSING -> report(Problem.MissingVoice(route.to))
                SpeechResult.FAILED -> report(Problem.VoiceFailed(route.to))
                SpeechResult.INTERRUPTED -> Unit
            }
        } finally {
            muted = false
        }
    }

    private fun waitUntilNobodySpeaks() {
        val end = System.nanoTime() + maxWaitForSpeakerMs * 1_000_000
        while (running && System.nanoTime() < end) {
            if (!synchronized(lock) { segmenter.isSpeaking }) return
            Thread.sleep(30)
        }
    }

    private fun mute() = synchronized(lock) {
        muted = true
        segmenter.flush()?.let { queue.put(it) }
        segmenter.reset()
    }

    private fun report(problem: Problem) { if (running) listener.onProblem(problem) }

    private fun setPhase(next: Phase) {
        synchronized(phaseLock) {
            if (phase == next || !running) return
            phase = next
        }
        listener.onPhase(next)
    }

    private companion object { const val LAO = "lo" }
}
