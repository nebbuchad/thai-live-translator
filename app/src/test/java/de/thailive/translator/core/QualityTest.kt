package de.thailive.translator.core

import org.junit.Assert.*
import org.junit.Test

class QualityTest {
    private val whisper = object : Transcriber {
        var next = Transcript("", "")
        var calls = 0
        override fun transcribe(samples: FloatArray, candidates: List<String>, language: String?): Transcript { calls++; return next }
    }
    private val audio = FloatArray(512)

    @Test fun thaiIsReadByTheThaiModel() {
        val h = HybridTranscriber(whisper, { "ดีกว่า" })
        whisper.next = Transcript("แย่", "th")
        assertEquals(Transcript("ดีกว่า", "th"), h.transcribe(audio, emptyList(), null))
        whisper.next = Transcript("Guten Tag", "de")
        assertEquals(Transcript("Guten Tag", "de"), h.transcribe(audio, emptyList(), null))
        whisper.next = Transcript("[Musik]", "th")
        assertEquals("[Musik]", h.transcribe(audio, emptyList(), null).text)
        whisper.calls = 0
        assertEquals("ดีกว่า", h.transcribe(audio, emptyList(), "th").text)
        assertEquals(0, whisper.calls)
    }

    @Test fun generalModelRemainsIfTheThaiModelFails() {
        whisper.next = Transcript("สวัสดี", "th")
        assertEquals("สวัสดี", HybridTranscriber(whisper, null).transcribe(audio, emptyList(), null).text)
        assertEquals("สวัสดี", HybridTranscriber(whisper, { "" }).transcribe(audio, emptyList(), "th").text)
        assertEquals("สวัสดี", HybridTranscriber(whisper, { throw IllegalStateException() }).transcribe(audio, emptyList(), null).text)
    }

    @Test fun answerCheck() {
        assertEquals("สวัสดีครับ", TranslationPrompt.check(" \"สวัสดีครับ\"\n", "Guten Tag", "th"))
        assertNull(TranslationPrompt.check("Good day", "Guten Tag", "th"))
        assertNull(TranslationPrompt.check("สวัสดี", "สวัสดี", "de"))
        assertNull(TranslationPrompt.check("", "x", "de"))
        assertNull(TranslationPrompt.check("Hier ist eine lange Erklärung. ".repeat(3) + "x", "ดี", "de"))
        assertNull(TranslationPrompt.check("ja genau ".repeat(8), "ใช่ครับ ".repeat(10), "de"))
        assertEquals("500", TranslationPrompt.check("500", "ห้าร้อย", "th"))
        assertTrue(TranslationPrompt.build("Hallo", "th").contains("into Thai,"))
    }

    private class Model(var delay: Long = 0, var answer: String = "สวัสดี") : LocalModel {
        var calls = 0
        @Volatile var cancelled = false
        override fun complete(prompt: String): String {
            calls++; cancelled = false
            val end = System.nanoTime() + delay * 1_000_000
            while (System.nanoTime() < end && !cancelled) Thread.sleep(5)
            return answer
        }
        override fun cancel() { cancelled = true }
    }
    private val base = TextTranslator { _, _, _ -> "ML" }

    @Test fun betterModelIsUsed() = assertEquals("สวัสดี", QualityTranslator(Model(), base).translate("Hallo", "de", "th"))

    @Test fun slowModelIsReplacedAndThenLeftAlone() {
        val m = Model(delay = 5_000)
        var told = 0
        val q = QualityTranslator(m, base, timeoutMs = 100, onGivenUp = { told++ })
        repeat(4) { assertEquals("ML", q.translate("Hallo", "de", "th")) }
        assertEquals(2, m.calls); assertEquals(1, told); assertFalse(q.active)
    }

    @Test fun unknownLanguagesStayWithTheBaseline() {
        val m = Model()
        val q = QualityTranslator(m, base)
        assertEquals("ML", q.translate("Hei", "fi", "th"))
        assertEquals(0, m.calls); assertTrue(q.active)
    }

    @Test fun oneBadAnswerDoesNotEndIt() {
        val m = Model(answer = "Sorry")
        val q = QualityTranslator(m, base)
        assertEquals("ML", q.translate("Hallo", "de", "th"))
        m.answer = "สวัสดี"
        assertEquals("สวัสดี", q.translate("Hallo", "de", "th"))
        m.answer = "Sorry"
        assertEquals("ML", q.translate("Hallo", "de", "th"))
        assertTrue(q.active)
    }

    @Test fun picksAFileFromTheList() {
        val json = """[{"type":"file","oid":"a","size":1500,"path":"README.md"},
            {"type":"file","size":1900,"lfs":{"oid":"b","size":1900},"path":"m-Q8_0.gguf"},
            {"type":"file","path":"m-1.25Bit.gguf","size":1100},{"type":"file","size":9,"path":"m-1.25Bit-00001-of-00002.gguf"}]"""
        val files = BetterModel.parseFileList(json)
        assertEquals(listOf(1500L, 1900L, 1100L, 9L), files.map { it.size })
        assertEquals(RemoteFile("m-1.25Bit.gguf", 1100), BetterModel.choose(files))
        assertNull(BetterModel.choose(files.take(2)))
        assertNull(BetterModel.choose(files.take(1)))
    }
}
