package de.thailive.translator.core

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class ConversationEngineTest {
    private val heard = LinkedBlockingQueue<Transcript>()
    private val spoken = CopyOnWriteArrayList<String>()
    private val turns = CopyOnWriteArrayList<Turn>()
    private val problems = CopyOnWriteArrayList<Problem>()
    private val phases = CopyOnWriteArrayList<Phase>()
    private val forced = CopyOnWriteArrayList<String?>()
    private var speak: VoiceOutput = VoiceOutput { t, l, _ -> spoken.add("$l:$t"); SpeechResult.SPOKEN }
    private var translate = TextTranslator { t, f, to -> "$f>$to $t" }

    private val listener = object : ConversationListener {
        override fun onPhase(phase: Phase) { phases.add(phase) }
        override fun onOriginal(text: String, language: String) {}
        override fun onTurn(turn: Turn) { turns.add(turn) }
        override fun onProblem(problem: Problem) { problems.add(problem) }
    }
    private val transcriber = object : Transcriber {
        override fun transcribe(samples: FloatArray, candidates: List<String>, language: String?): Transcript {
            forced.add(language)
            return heard.take()
        }
    }
    private val engine = ConversationEngine(
        transcriber, { t, f, to -> translate.translate(t, f, to) }, { t, l, s -> speak.speak(t, l, s) },
        listener, echoTailMs = { 100 },
    )

    @After fun end() { engine.stop(); engine.join(2000) }

    private fun say(text: String, language: String) { heard.add(Transcript(text, language)); talk(); silence() }
    private fun talk() = repeat(30) { engine.onWindow(FloatArray(512), 0.9f) }
    private fun silence() = repeat(48) { engine.onWindow(FloatArray(512), 0f) }
    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!ok()) { if (System.nanoTime() > end) fail("Timed out: $what"); Thread.sleep(5) }
    }

    @Test fun conversationInBothDirections() {
        engine.start()
        say("Guten Tag", "de")
        waitFor("first") { spoken.size == 1 && engine.acceptsAudio }
        say("สวัสดีครับ", "th")
        waitFor("second") { spoken.size == 2 && engine.acceptsAudio }
        say("Hello", "en")
        waitFor("third") { spoken.size == 3 && engine.acceptsAudio }
        say("ขอบคุณครับ", "th")
        waitFor("fourth") { spoken.size == 4 }
        assertEquals(listOf("th:de>th Guten Tag", "de:th>de สวัสดีครับ", "th:en>th Hello", "en:th>en ขอบคุณครับ"), spoken.toList())
        assertTrue(phases.containsAll(Phase.values().toList()))
    }

    @Test fun doesNotListenWhileSpeakingNorDuringTheTail() {
        val go = CountDownLatch(1); val inside = CountDownLatch(1); val ended = longArrayOf(0)
        speak = VoiceOutput { _, _, _ -> inside.countDown(); go.await(); ended[0] = System.nanoTime(); SpeechResult.SPOKEN }
        engine.start()
        say("Guten Tag", "de")
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertFalse(engine.acceptsAudio)
        talk(); silence() // the app's own voice in the microphone
        go.countDown()
        waitFor("listening") { engine.acceptsAudio }
        assertTrue(System.nanoTime() - ended[0] >= 95_000_000)
        Thread.sleep(300)
        assertEquals(1, forced.size)
    }

    @Test fun waitsUntilTheOtherPersonHasFinished() {
        engine.start()
        say("Guten Tag", "de")
        talk() // somebody starts before the translation is spoken (may race, then it is simply spoken first)
        heard.add(Transcript("สวัสดีครับ", "th"))
        silence()
        waitFor("a result") { spoken.isNotEmpty() }
        assertEquals("th:de>th Guten Tag", spoken[0])
    }

    @Test fun callInterruptsAndTheSentenceIsRepeated() {
        val inside = CountDownLatch(1)
        speak = VoiceOutput { t, _, stopped ->
            inside.countDown()
            if (spoken.isEmpty()) { spoken.add("cut"); while (!stopped()) Thread.sleep(5); SpeechResult.INTERRUPTED }
            else { spoken.add(t); SpeechResult.SPOKEN }
        }
        engine.start()
        say("Guten Tag", "de")
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        engine.pause()
        Thread.sleep(200)
        assertEquals(listOf("cut"), spoken.toList())
        engine.resume()
        waitFor("repeat") { spoken.size == 2 }
        assertEquals("de>th Guten Tag", spoken[1])
        waitFor("listening") { engine.acceptsAudio }
    }

    @Test fun pauseIgnoresAudioAndKeepsWhatWasSaid() {
        engine.start()
        heard.add(Transcript("Guten Tag", "de"))
        talk()
        engine.pause()
        assertFalse(engine.acceptsAudio)
        talk(); silence()
        waitFor("translated") { turns.size == 1 }
        assertTrue(spoken.isEmpty())
        engine.resume()
        waitFor("spoken") { spoken.size == 1 }
        assertEquals(1, forced.size)
    }

    @Test fun laoIsReadAgainAsThai() {
        engine.start()
        heard.add(Transcript("ສະບາຍດີ", "lo"))
        say("สบายดี", "th")
        waitFor("turn") { turns.size == 1 }
        assertEquals(listOf(null, "th"), forced.toList())
        assertEquals("th", turns[0].from)
    }

    @Test fun problemsAreReportedAndListeningContinues() {
        engine.start()
        say("សួស្តី", "km")
        waitFor("unsupported") { problems.contains(Problem.UnsupportedLanguage("km")) }
        translate = TextTranslator { _, _, _ -> throw MissingPackException("fr") }
        say("Bonjour", "fr")
        waitFor("missing pack") { problems.contains(Problem.MissingPack("fr")) }
        translate = TextTranslator { _, _, _ -> throw IllegalStateException("kaputt") }
        say("Hallo", "de")
        waitFor("failure") { problems.contains(Problem.Failure("kaputt")) }
        translate = TextTranslator { t, _, _ -> t }
        speak = VoiceOutput { _, _, _ -> SpeechResult.VOICE_MISSING }
        say("Hallo", "de")
        waitFor("voice") { problems.contains(Problem.MissingVoice("th")) }
        waitFor("listening") { engine.acceptsAudio }
    }
}
