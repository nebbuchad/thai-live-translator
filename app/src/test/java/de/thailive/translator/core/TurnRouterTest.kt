package de.thailive.translator.core

import org.junit.Assert.*
import org.junit.Test

class TurnRouterTest {
    private val router = TurnRouter()

    @Test fun thaiGoesToGermanByDefault() =
        assertEquals(Route.Translate("th", "de"), router.route("th", "สวัสดีครับ"))

    @Test fun germanGoesToThai() =
        assertEquals(Route.Translate("de", "th"), router.route("de", "Guten Tag"))

    @Test fun thaiFollowsTheLastDetectedLanguage() {
        router.route("fr", "Bonjour")
        assertEquals(Route.Translate("th", "fr"), router.route("th", "สวัสดีครับ"))
        router.route("en", "Hello")
        assertEquals(Route.Translate("th", "en"), router.route("th", "ขอบคุณครับ"))
    }

    @Test fun unsupportedLanguageIsReportedAndDoesNotChangeThePartner() {
        router.route("en", "Hello")
        assertEquals(Route.Unsupported("km"), router.route("km", "សួស្តី"))
        assertEquals("en", router.partner)
    }

    @Test fun thaiScriptWinsOverAWrongDetection() {
        assertEquals(Route.Translate("th", "de"), router.route("en", "ไปไหนมา"))
        assertEquals("de", router.partner)
    }

    @Test fun emptyTextIsIgnored() = assertEquals(Route.Nothing, router.route("de", "  "))

    @Test fun shortUtterancesAreLimitedOnlyAfterDetection() {
        assertTrue(router.candidatesFor(500).isEmpty())
        router.route("it", "Buongiorno")
        assertEquals(listOf("th", "it"), router.candidatesFor(500))
        assertTrue(router.candidatesFor(3000).isEmpty())
    }

    @Test fun languageLists() {
        assertEquals(59, Languages.ML_KIT.size)
        assertEquals(100, Languages.WHISPER.size)
        assertEquals(56, Languages.PARTNERS.size)
        assertEquals("no", Languages.toMlKit("nn"))
        assertEquals("zh", Languages.toMlKit("yue"))
        assertNull(Languages.toMlKit("km"))
        assertEquals("Thailändisch", Languages.name("th", java.util.Locale.GERMAN))
    }

    @Test fun cleaning() {
        assertEquals("", TextRules.clean(" [Musik] "))
        assertEquals("", TextRules.clean("... !"))
        assertEquals("Hallo du", TextRules.clean(" Hallo   du "))
        assertEquals("ja genau ", TextRules.collapseLoops("ja genau ".repeat(9)) + " ")
        assertEquals("sehr sehr gut", TextRules.clean("sehr sehr gut"))
        assertEquals("ครับ", TextRules.clean("ครับ".repeat(20)))
    }
}
