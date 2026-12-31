package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocaleModelTest {
    @Test
    fun `parses and canonicalizes tags`() {
        assertEquals("es-AR", LanguageTag.parse("ES_ar").toString())
        assertEquals("zh-Hans-CN", LanguageTag.parse("zh-hans-cn").toString())
        assertEquals("sr-Latn", LanguageTag.parse("SR-LATN").toString())
        assertEquals("es-419", LanguageTag.parse("es-419").toString())
        assertEquals("de-CH-1901", LanguageTag.parse("de-CH-1901").toString())
        assertEquals("en", LanguageTag.parse(" en ").toString())
    }

    @Test
    fun `maps legacy aliases`() {
        assertEquals("he", LanguageTag.parse("iw").toString())
        assertEquals("id", LanguageTag.parse("in").toString())
        assertEquals("sr-Latn", LanguageTag.parse("sh").toString())
        assertEquals("he-IL", LanguageTag.parse("iw-IL").toString())
    }

    @Test
    fun `rejects malformed tags`() {
        for (bad in listOf("", "e", "es-", "-es", "es--AR", "x-private", "en-US-u-ca-buddhist", "123")) {
            assertNull(LanguageTag.parseOrNull(bad), "expected null for '$bad'")
        }
        assertThrows(IllegalArgumentException::class.java) { LanguageTag.parse("en--US") }
    }

    @Test
    fun `fallback chain drops variant then region then script`() {
        assertEquals(
            listOf("zh-Hans-CN", "zh-Hans", "zh"),
            LanguageTag.parse("zh-Hans-CN").fallbackChain().map { it.toString() },
        )
        assertEquals(
            listOf("de-CH-1901", "de-CH", "de"),
            LanguageTag.parse("de-CH-1901").fallbackChain().map { it.toString() },
        )
        assertEquals(listOf("es"), Locales.ES.fallbackChain().map { it.toString() })
        assertNull(Locales.ES.parent())
    }

    @Test
    fun `direction from language and script`() {
        assertTrue(Locales.AR.isRtl)
        assertTrue(Locales.HE.isRtl)
        assertFalse(Locales.ES_AR.isRtl)
        assertTrue(LanguageTag.parse("ur-PK").isRtl)
        assertTrue(LanguageTag.parse("az-Arab").isRtl)
        assertFalse(LanguageTag.parse("az-Latn").isRtl)
        assertFalse(LanguageTag.parse("ar-Latn").isRtl)
        assertEquals(TextDirection.LTR, TextDirection.RTL.opposite())
    }

    @Test
    fun `basic filtering matches ranges`() {
        val tag = LanguageTag.parse("es-AR")
        assertTrue(tag.matchesRange("es"))
        assertTrue(tag.matchesRange("es-AR"))
        assertTrue(tag.matchesRange("*"))
        assertFalse(tag.matchesRange("es-MX"))
        assertFalse(tag.matchesRange("en"))
        assertFalse(LanguageTag.parse("es").matchesRange("es-AR"))
        assertTrue(LanguageTag.parse("zh-Hans-CN").matchesRange("zh-Hans"))
        assertFalse(LanguageTag.parse("zh-Hant-TW").matchesRange("zh-Hans"))
    }

    @Test
    fun `match score prefers exact then region then language`() {
        val requested = LanguageTag.parse("es-AR")
        val exact = LanguageTag.parse("es-AR").matchScore(requested)
        val generic = LanguageTag.parse("es").matchScore(requested)
        val otherRegion = LanguageTag.parse("es-MX").matchScore(requested)
        val otherLanguage = LanguageTag.parse("en").matchScore(requested)
        assertTrue(exact > generic)
        assertTrue(generic > otherRegion)
        assertEquals(-1, otherLanguage)
    }

    @Test
    fun `negotiation honours quality and refusals`() {
        val available = listOf(Locales.EN_US, Locales.ES_ES, Locales.PT_BR)
        assertEquals(
            Locales.ES_ES,
            LocaleNegotiator.negotiate("es-AR,es;q=0.9,en;q=0.8", available),
        )
        assertEquals(
            Locales.EN_US,
            LocaleNegotiator.negotiate("fr;q=0.9,en;q=0.5", available),
        )
        // Refused Spanish must not come back through the wildcard.
        assertEquals(
            Locales.EN_US,
            LocaleNegotiator.negotiate("es;q=0,*;q=0.5", available),
        )
        assertEquals(
            Locales.PT_BR,
            LocaleNegotiator.negotiate("pt-PT", available),
        )
    }

    @Test
    fun `accept language parsing skips garbage`() {
        val prefs = LocaleNegotiator.parseAcceptLanguage("es-AR, bogus!!, en;q=2, fr;q=0.7")
        assertEquals(listOf("es-AR", "fr"), prefs.map { it.range })
        assertEquals(1.0, prefs[0].quality)
        assertEquals(0.7, prefs[1].quality)
        assertTrue(LocaleNegotiator.parseAcceptLanguage("").isEmpty())
    }

    @Test
    fun `rank orders by score stable`() {
        val ranked =
            LocaleNegotiator.rank(
                LanguageTag.parse("es-AR"),
                listOf(Locales.EN, Locales.ES_MX, Locales.ES, Locales.ES_AR),
            )
        assertEquals(
            listOf("es-AR", "es", "es-MX"),
            ranked.map { it.toString() },
        )
    }

    @Test
    fun `fallback order expands parents without duplicates`() {
        val order =
            LocaleNegotiator.fallbackOrder(
                listOf(LanguageTag.parse("es-AR"), LanguageTag.parse("es")),
                Locales.EN,
            )
        assertEquals(listOf("es-AR", "es", "en"), order.map { it.toString() })
    }

    @Test
    fun `display names`() {
        assertEquals("Spanish (Argentina)", LocaleNames.displayName(Locales.ES_AR))
        assertEquals(
            "Chinese (Simplified, China)",
            LocaleNames.displayName(
                LanguageTag.parse("zh-Hans-CN"),
            ),
        )
        assertEquals("English", LocaleNames.displayName(Locales.EN))
        assertEquals("español (Argentina)", LocaleNames.displayNameNative(Locales.ES_AR))
        assertEquals("xx", LocaleNames.languageEnglish("xx"))
        assertTrue(LocaleNames.knowsLanguage("es"))
        assertFalse(LocaleNames.knowsLanguage("xx"))
    }

    @Test
    fun `profiles resolve with fallback`() {
        assertEquals("ARS", LocaleProfiles.resolve(Locales.ES_AR).currencyCode)
        // Unknown region falls back to the language profile.
        assertEquals(
            LocaleProfiles.resolve(Locales.ES).tag,
            LocaleProfiles.resolve(LanguageTag.parse("es-CO")).tag,
        )
        // Unknown language falls back to English, never null.
        assertEquals(Locales.EN, LocaleProfiles.resolve(LanguageTag.parse("tlh")).tag)
        assertNull(LocaleProfiles.find(LanguageTag.parse("tlh")))
        assertTrue(LocaleProfiles.supports(Locales.JA))
        assertTrue(LocaleProfiles.rtlProfiles().isNotEmpty())
        assertTrue(LocaleProfiles.rtlProfiles().all { it.isRtl })
    }

    @Test
    fun `profile conventions differ by locale`() {
        val ar = LocaleProfiles.resolve(Locales.ES_AR)
        val us = LocaleProfiles.resolve(Locales.EN_US)
        val jp = LocaleProfiles.resolve(Locales.JA)
        assertEquals(",", ar.decimalSeparator)
        assertEquals(".", us.decimalSeparator)
        assertTrue(jp.subtitleMaxCps < us.subtitleMaxCps)
        assertTrue(jp.estimatesByChars)
        assertFalse(us.estimatesByChars)
        assertEquals("«hola»", ar.quote("hola"))
    }
}

class PluralRulesTest {
    private fun category(
        language: String,
        value: Double,
    ) = PluralRules.category(language, value)

    @Test
    fun `english one other`() {
        assertEquals(PluralCategory.ONE, category("en", 1.0))
        assertEquals(PluralCategory.OTHER, category("en", 0.0))
        assertEquals(PluralCategory.OTHER, category("en", 2.0))
        assertEquals(PluralCategory.OTHER, PluralRules.category("en", "1.0"))
    }

    @Test
    fun `spanish one other many for millions`() {
        assertEquals(PluralCategory.ONE, category("es", 1.0))
        assertEquals(PluralCategory.OTHER, category("es", 0.0))
        assertEquals(PluralCategory.OTHER, category("es", 2.0))
        assertEquals(PluralCategory.MANY, category("es", 1_000_000.0))
        assertEquals(PluralCategory.OTHER, PluralRules.category("es", "1.5"))
    }

    @Test
    fun `french zero and one are one`() {
        assertEquals(PluralCategory.ONE, category("fr", 0.0))
        assertEquals(PluralCategory.ONE, category("fr", 1.0))
        assertEquals(PluralCategory.ONE, category("fr", 1.5))
        assertEquals(PluralCategory.OTHER, category("fr", 2.0))
        assertEquals(PluralCategory.ONE, category("pt", 0.0))
    }

    @Test
    fun `russian one few many`() {
        val cases =
            mapOf(
                1.0 to PluralCategory.ONE,
                2.0 to PluralCategory.FEW,
                4.0 to PluralCategory.FEW,
                5.0 to PluralCategory.MANY,
                11.0 to PluralCategory.MANY,
                21.0 to PluralCategory.ONE,
                22.0 to PluralCategory.FEW,
                25.0 to PluralCategory.MANY,
                101.0 to PluralCategory.ONE,
                111.0 to PluralCategory.MANY,
                0.0 to PluralCategory.MANY,
            )
        for ((value, expected) in cases) {
            assertEquals(expected, category("ru", value), "ru $value")
            assertEquals(expected, category("uk", value), "uk $value")
        }
        assertEquals(PluralCategory.OTHER, PluralRules.category("ru", "1.5"))
    }

    @Test
    fun `polish and czech`() {
        assertEquals(PluralCategory.ONE, category("pl", 1.0))
        assertEquals(PluralCategory.FEW, category("pl", 3.0))
        assertEquals(PluralCategory.MANY, category("pl", 5.0))
        assertEquals(PluralCategory.MANY, category("pl", 12.0))
        assertEquals(PluralCategory.FEW, category("pl", 22.0))
        assertEquals(PluralCategory.ONE, category("cs", 1.0))
        assertEquals(PluralCategory.FEW, category("cs", 3.0))
        assertEquals(PluralCategory.OTHER, category("cs", 5.0))
        assertEquals(PluralCategory.MANY, PluralRules.category("cs", "1.5"))
    }

    @Test
    fun `arabic six categories`() {
        assertEquals(PluralCategory.ZERO, category("ar", 0.0))
        assertEquals(PluralCategory.ONE, category("ar", 1.0))
        assertEquals(PluralCategory.TWO, category("ar", 2.0))
        assertEquals(PluralCategory.FEW, category("ar", 5.0))
        assertEquals(PluralCategory.FEW, category("ar", 103.0))
        assertEquals(PluralCategory.MANY, category("ar", 15.0))
        assertEquals(PluralCategory.MANY, category("ar", 99.0))
        assertEquals(PluralCategory.OTHER, category("ar", 100.0))
        assertEquals(PluralCategory.OTHER, category("ar", 102.0))
    }

    @Test
    fun `other only languages`() {
        for (language in listOf("ja", "zh", "ko", "th", "vi", "id")) {
            assertEquals(PluralCategory.OTHER, category(language, 1.0), language)
            assertEquals(PluralCategory.OTHER, category(language, 2.0), language)
        }
        // Unknown language: safe other-only fallback.
        assertEquals(PluralCategory.OTHER, category("tlh", 1.0))
        assertFalse(PluralRules.supports("tlh"))
        assertTrue(PluralRules.supports("es"))
    }

    @Test
    fun `more language shapes`() {
        assertEquals(PluralCategory.TWO, category("sl", 2.0))
        assertEquals(PluralCategory.FEW, category("sl", 3.0))
        assertEquals(PluralCategory.ONE, category("sl", 101.0))
        assertEquals(PluralCategory.FEW, category("ro", 0.0))
        assertEquals(PluralCategory.FEW, category("ro", 19.0))
        assertEquals(PluralCategory.OTHER, category("ro", 20.0))
        assertEquals(PluralCategory.ONE, category("lt", 21.0))
        assertEquals(PluralCategory.FEW, category("lt", 22.0))
        assertEquals(PluralCategory.ZERO, category("lv", 0.0))
        assertEquals(PluralCategory.ONE, category("lv", 21.0))
        assertEquals(PluralCategory.TWO, category("ga", 2.0))
        assertEquals(PluralCategory.FEW, category("ga", 5.0))
        assertEquals(PluralCategory.MANY, category("ga", 8.0))
        assertEquals(PluralCategory.ZERO, category("cy", 0.0))
        assertEquals(PluralCategory.MANY, category("cy", 6.0))
        assertEquals(PluralCategory.TWO, category("he", 2.0))
        assertEquals(PluralCategory.MANY, category("he", 20.0))
        assertEquals(PluralCategory.ONE, category("hi", 0.0))
        assertEquals(PluralCategory.ONE, category("da", 1.0))
        assertEquals(PluralCategory.ONE, category("is", 21.0))
        assertEquals(PluralCategory.OTHER, category("is", 11.0))
        assertEquals(PluralCategory.FEW, category("mt", 5.0))
        assertEquals(PluralCategory.MANY, category("mt", 15.0))
    }

    @Test
    fun `operands from written form`() {
        val ops = PluralOperands.fromString("1.50")
        assertEquals(1.5, ops.n)
        assertEquals(1L, ops.i)
        assertEquals(2, ops.v)
        assertEquals(1, ops.w)
        assertEquals(50L, ops.f)
        assertEquals(5L, ops.t)
        assertFalse(ops.isInteger)
        assertTrue(PluralOperands.fromString("3").isInteger)
        assertEquals(3.0, PluralOperands.fromString("-3").n)
        assertThrows(IllegalArgumentException::class.java) {
            PluralOperands.fromString("abc")
        }
    }

    @Test
    fun `categories and examples per language`() {
        assertEquals(
            setOf(PluralCategory.ONE, PluralCategory.OTHER),
            PluralRules.categoriesFor("en"),
        )
        assertEquals(6, PluralRules.categoriesFor("ar").size)
        assertEquals(setOf(PluralCategory.OTHER), PluralRules.categoriesFor("ja"))
        val examples = PluralRules.examplesFor("ru")
        assertTrue(examples.getValue(PluralCategory.ONE).contains("1"))
        assertTrue(examples.getValue(PluralCategory.FEW).contains("2"))
        assertTrue(examples.getValue(PluralCategory.MANY).contains("5"))
    }

    @Test
    fun `ordinals`() {
        assertEquals(PluralCategory.ONE, PluralRules.ordinalCategory("en", 1))
        assertEquals(PluralCategory.TWO, PluralRules.ordinalCategory("en", 2))
        assertEquals(PluralCategory.FEW, PluralRules.ordinalCategory("en", 3))
        assertEquals(PluralCategory.OTHER, PluralRules.ordinalCategory("en", 4))
        assertEquals(PluralCategory.OTHER, PluralRules.ordinalCategory("en", 11))
        assertEquals(PluralCategory.ONE, PluralRules.ordinalCategory("en", 21))
        assertEquals(PluralCategory.ONE, PluralRules.ordinalCategory("fr", 1))
        assertEquals(PluralCategory.OTHER, PluralRules.ordinalCategory("es", 1))
        assertEquals(PluralCategory.FEW, PluralRules.ordinalCategory("uk", 3))
    }

    @Test
    fun `gender forms with fallback`() {
        assertEquals("el", GenderForms.ES_ARTICLE.form(GrammaticalGender.MASCULINE))
        assertEquals("la", GenderForms.ES_ARTICLE.form(GrammaticalGender.FEMININE))
        assertEquals("lo", GenderForms.ES_ARTICLE.form(GrammaticalGender.NEUTER))
        // Missing form falls back instead of crashing.
        assertEquals("el", GenderForms.ES_ARTICLE.form(GrammaticalGender.ANIMATE))
        assertEquals(
            GrammaticalGender.FEMININE,
            GrammaticalGender.fromKeyword("feminine"),
        )
        assertEquals(GrammaticalGender.OTHER, GrammaticalGender.fromKeyword("bogus"))
    }
}

class TextMetricsTest {
    @Test
    fun `grapheme counting`() {
        assertEquals(4, TextMetrics.graphemeCount("hola"))
        assertEquals(1, TextMetrics.graphemeCount("á")) // precomposed
        assertEquals(1, TextMetrics.graphemeCount("á")) // combining
        assertEquals(1, TextMetrics.graphemeCount("🇦🇷")) // flag pair
        assertEquals(1, TextMetrics.graphemeCount("👨‍👩‍👧")) // ZWJ sequence
        assertEquals(1, TextMetrics.graphemeCount("👍🏽")) // skin tone
        assertEquals(3, TextMetrics.graphemeCount("a🇦🇷b"))
        assertEquals(0, TextMetrics.graphemeCount(""))
        assertEquals(listOf("h", "o", "l", "a"), TextMetrics.graphemes("hola"))
    }

    @Test
    fun `display width`() {
        assertEquals(4, TextMetrics.displayWidth("hola"))
        assertEquals(4, TextMetrics.displayWidth("中文"))
        assertEquals(6, TextMetrics.displayWidth("a中文b"))
        assertEquals(2, TextMetrics.displayWidth("あ"))
        assertEquals(1, TextMetrics.displayWidth("á"))
    }

    @Test
    fun `script detection`() {
        assertEquals(ScriptKind.LATIN, TextMetrics.dominantScript("Hola mundo"))
        assertEquals(ScriptKind.CYRILLIC, TextMetrics.dominantScript("Привет мир"))
        assertEquals(ScriptKind.ARABIC, TextMetrics.dominantScript("مرحبا بالعالم"))
        assertEquals(ScriptKind.HAN, TextMetrics.dominantScript("你好世界"))
        assertEquals(ScriptKind.HIRAGANA, TextMetrics.dominantScript("こんにちは"))
        assertEquals(ScriptKind.COMMON, TextMetrics.dominantScript("123 !?"))
        assertTrue(ScriptKind.HAN.isSpaceless)
        assertTrue(ScriptKind.ARABIC.isRtl)
    }

    @Test
    fun `bidi direction and isolation`() {
        assertEquals(TextDirection.LTR, TextMetrics.firstStrongDirection("Hola"))
        assertEquals(TextDirection.RTL, TextMetrics.firstStrongDirection("مرحبا"))
        assertEquals(TextDirection.RTL, TextMetrics.firstStrongDirection("123 مرحبا"))
        assertNull(TextMetrics.firstStrongDirection("123"))
        assertTrue(TextMetrics.isMixedDirection("Hola مرحبا"))
        assertFalse(TextMetrics.isMixedDirection("Hola mundo"))
        val isolated = TextMetrics.isolate("video-studio", TextDirection.RTL)
        assertTrue(isolated.startsWith(TextMetrics.LRI.toString()))
        assertTrue(isolated.endsWith(TextMetrics.PDI.toString()))
        assertEquals("hola", TextMetrics.isolate("hola", TextDirection.LTR))
        assertEquals(
            "hola",
            TextMetrics.stripBidiControls(TextMetrics.isolateFirstStrong("hola")),
        )
    }

    @Test
    fun `bracket mirroring`() {
        assertEquals(')', TextMetrics.mirrored('('))
        assertEquals('(', TextMetrics.mirrored(')'))
        assertEquals('a', TextMetrics.mirrored('a'))
        assertEquals(")hola(", TextMetrics.mirrorBrackets("(hola)"))
    }

    @Test
    fun `truncate never splits graphemes`() {
        assertEquals("hola", TextMetrics.truncate("hola", 10))
        assertEquals("hol…", TextMetrics.truncate("hola mundo", 4))
        assertEquals("", TextMetrics.truncate("hola", 0))
        assertEquals(
            "hola…",
            TextMetrics.truncateWords("hola mundo cruel", 9),
        )
    }

    @Test
    fun `words and word count`() {
        assertEquals(
            listOf("Hola", "mundo", "cruel"),
            TextMetrics.words("¡Hola, mundo cruel!"),
        )
        assertEquals(listOf("don't"), TextMetrics.words("don't"))
        assertEquals(3, TextMetrics.wordCount("uno dos tres"))
        assertEquals(0, TextMetrics.wordCount(""))
        assertEquals("a b c", TextMetrics.collapseWhitespace("  a \n b\tc "))
        assertTrue(TextMetrics.isPunctuationOnly("¡!?..."))
        assertFalse(TextMetrics.isPunctuationOnly("¡Hola!"))
    }
}
