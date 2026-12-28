package de.thailive.translator.core

import org.junit.Assert.*
import org.junit.Test

class UtteranceSegmenterTest {
    private fun UtteranceSegmenter.feed(ms: Int, p: Float): List<Utterance> =
        (0 until ms / 32).mapNotNull { push(FloatArray(512) { p }, p) }

    @Test fun shortPauseDoesNotEndTheUtterance() {
        val s = UtteranceSegmenter()
        assertTrue(s.feed(1000, 0.9f).isEmpty())
        assertTrue(s.feed(1400, 0.01f).isEmpty())
        assertTrue(s.isSpeaking)
        assertTrue(s.feed(1000, 0.9f).isEmpty())
        val done = s.feed(1600, 0.01f)
        assertEquals(1, done.size)
        // Both parts and the pause between them are in one recording.
        assertTrue(done[0].samples.size >= 16 * 3300)
        assertFalse(s.isSpeaking)
    }

    @Test fun neverEndsBeforeTheChosenSilence() {
        for (ms in listOf(1000, 1500, 2200, 3000)) {
            val s = UtteranceSegmenter(ms)
            s.feed(1000, 0.9f)
            var silent = 0
            while (s.push(FloatArray(512), 0f) == null) silent += 32
            silent += 32
            assertTrue("$ms ended after $silent", silent in ms..(ms + 32))
        }
    }

    @Test fun thresholdIsLimited() {
        assertEquals(1000, UtteranceSegmenter(200).silenceMs)
        assertEquals(3000, UtteranceSegmenter(9000).silenceMs)
        assertEquals(1500, UtteranceSegmenter().silenceMs)
    }

    @Test fun aClickIsNotAnUtterance() {
        val s = UtteranceSegmenter()
        s.feed(96, 0.9f)
        assertFalse(s.isSpeaking)
        assertTrue(s.feed(3000, 0f).isEmpty())
    }

    @Test fun keepsTheStartAndDropsTheLongSilence() {
        val s = UtteranceSegmenter()
        s.feed(2000, 0f)
        s.feed(960, 0.9f)
        val u = s.feed(2000, 0f).single()
        val ms = u.samples.size / 16
        assertEquals(960L, u.speechMs)
        assertTrue("$ms", ms in 1500..1700) // 0.32 s before, 0.96 s speech, 0.32 s after
        assertEquals(u.samples.size, u.probabilities.size * 512)
    }

    @Test fun flushReturnsWhatWasSaid() {
        val s = UtteranceSegmenter()
        s.feed(1000, 0.9f)
        assertNotNull(s.flush())
        assertNull(s.flush())
    }

    @Test fun longSpeechIsSplitAtPausesWithoutLosingSamples() {
        val s = UtteranceSegmenter()
        s.feed(18_000, 0.9f); s.feed(1000, 0f); s.feed(20_000, 0.9f); s.feed(800, 0f); s.feed(5000, 0.9f)
        val u = s.feed(2000, 0f).single()
        val parts = SpeechChunker.split(u)
        assertEquals(u.samples.size, parts.sumOf { it.size })
        assertTrue(parts.size >= 2)
        assertTrue(parts.all { it.size <= 25 * 16_000 })
        assertEquals(18.5, parts[0].size / 16_000.0, 0.4)
    }

    @Test fun shortSpeechIsNotSplit() {
        val s = UtteranceSegmenter()
        s.feed(5000, 0.9f)
        assertEquals(1, SpeechChunker.split(s.flush()!!).size)
    }
}
