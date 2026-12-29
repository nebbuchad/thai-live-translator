package de.thailive.translator.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicesTest {
    private fun voice(id: String, language: String, region: String = "", net: Boolean = false, installed: Boolean = true, quality: Int = 300) =
        VoiceInfo(id, language, region, net, installed, quality)

    @Test fun thaiAndEveryPartnerLanguageGetAVoice() {
        assertEquals("th", Voices.WANTED.first())
        assertEquals(57, Voices.WANTED.size)
        assertEquals(Languages.PARTNERS + "th", Voices.WANTED.toSet())
    }

    @Test fun installedOfflineVoiceWins() {
        val list = listOf(
            voice("net", "fr", "FR", net = true, quality = 500),
            voice("missing", "fr", "FR", installed = false, quality = 400),
            voice("here", "fr", "CA"),
        )
        assertEquals("here", Voices.ready(list, "fr")?.id)
        assertEquals("missing", Voices.loadable(list, "fr")?.id)
        assertEquals("net", Voices.online(list, "fr")?.id)
        assertEquals(VoiceState.READY, Voices.state(list, "fr"))
    }

    @Test fun usualRegionBeforeQuality() {
        val list = listOf(voice("ca", "fr", "CA", quality = 500), voice("fr", "fr", "FR"), voice("in", "en", "IN", quality = 500), voice("us", "en", "US"))
        assertEquals("fr", Voices.ready(list, "fr")?.id)
        assertEquals("us", Voices.ready(list, "en")?.id)
    }

    @Test fun missingVoices() {
        val list = listOf(voice("a", "ru", "RU", installed = false), voice("b", "it", "IT", net = true))
        assertEquals(VoiceState.LOADABLE, Voices.state(list, "ru"))
        assertEquals(VoiceState.NONE, Voices.state(list, "it"))
        assertEquals(VoiceState.NONE, Voices.state(list, "ka"))
        assertNull(Voices.ready(list, "ru"))
    }

    @Test fun otherSpellingsOfLanguageCodes() {
        val list = listOf(voice("1", "iw"), voice("2", "in"), voice("3", "nb"), voice("4", "fil"), voice("5", "deu", "DEU"), voice("6", "tha", "THA"), voice("7", "yue", "HK"))
        for (code in listOf("he", "id", "no", "tl", "de", "th")) assertTrue(code, Voices.ready(list, code) != null)
        assertNull(Voices.ready(list, "zh"))
    }
}
