package com.rotalex.videostudio.core.engine.i18n

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NumberFormatTest {
    private val esAr = LocaleProfiles.resolve(Locales.ES_AR)
    private val enUs = LocaleProfiles.resolve(Locales.EN_US)
    private val de = LocaleProfiles.resolve(Locales.DE)
    private val hi = LocaleProfiles.resolve(LanguageTag.parse("hi-IN"))

    @Test
    fun `decimal formatting per locale`() {
        assertEquals("1.234,5", NumberFormats.formatDecimal(1234.5, esAr))
        assertEquals("1,234.5", NumberFormats.formatDecimal(1234.5, enUs))
        assertEquals("1.234,50", NumberFormats.formatDecimal(1234.5, esAr, 2, 2))
        assertEquals("-1.234,5", NumberFormats.formatDecimal(-1234.5, esAr))
        assertEquals("0", NumberFormats.formatDecimal(0.0, esAr))
        assertEquals("0", NumberFormats.formatDecimal(-0.0001, esAr, 0, 0))
        assertEquals("1234567", NumberFormats.formatDecimal(1234567.0, enUs, 0, 0, false))
        assertEquals("1.000.000", NumberFormats.formatInteger(1_000_000, esAr))
    }

    @Test
    fun `rounding half up`() {
        assertEquals("3", NumberFormats.formatDecimal(2.5, enUs, 0, 0))
        assertEquals("2", NumberFormats.formatDecimal(2.4, enUs, 0, 0))
        assertEquals("1.00", NumberFormats.formatDecimal(0.999, enUs, 2, 2))
        assertEquals("10", NumberFormats.formatDecimal(9.99, enUs, 0, 0))
    }

    @Test
    fun `indian grouping`() {
        assertEquals("12,34,567", NumberFormats.formatInteger(1_234_567, hi))
        assertEquals("1,00,000", NumberFormats.formatInteger(100_000, hi))
        assertEquals("1,000", NumberFormats.formatInteger(1_000, hi))
    }

    @Test
    fun `decimal parsing`() {
        assertEquals(1234.5, NumberFormats.parseDecimal("1.234,5", esAr))
        assertEquals(1234.5, NumberFormats.parseDecimal("1,234.5", enUs))
        assertEquals(1234.0, NumberFormats.parseDecimal("1.234", esAr))
        assertEquals(1.5, NumberFormats.parseDecimal("1,5", esAr))
        assertEquals(-42.0, NumberFormats.parseDecimal("-42", enUs))
        assertNull(NumberFormats.parseDecimal("abc", enUs))
        assertNull(NumberFormats.parseDecimal("", enUs))
        assertNull(NumberFormats.parseDecimal("1.2.3", enUs))
    }

    @Test
    fun `percent per locale`() {
        assertEquals("12,5 %", NumberFormats.formatPercent(0.125, esAr))
        assertEquals("12.5%", NumberFormats.formatPercent(0.125, enUs))
        assertEquals("100%", NumberFormats.formatPercent(1.0, enUs))
        val tr = LocaleProfiles.resolve(Locales.TR)
        assertEquals("%50", NumberFormats.formatPercent(0.5, tr))
    }

    @Test
    fun `currency per locale and digits`() {
        assertEquals("$1,234.50", NumberFormats.formatCurrency(1234.5, "USD", enUs))
        assertEquals("1.234,50 €", NumberFormats.formatCurrency(1234.5, "EUR", esAr))
        // JPY has no minor unit.
        assertEquals("1.235 ¥", NumberFormats.formatCurrency(1234.5, "JPY", esAr))
        assertEquals("-$5.00", NumberFormats.formatCurrency(-5.0, "USD", enUs))
        assertEquals(2, NumberFormats.currencyInfo("eur").fractionDigits)
        assertEquals("XXX", NumberFormats.currencyInfo("XXX").symbol)
    }

    @Test
    fun `compact counters`() {
        assertEquals("999", NumberFormats.formatCompact(999.0, enUs))
        assertEquals("1.2K", NumberFormats.formatCompact(1234.0, enUs))
        assertEquals("1,2 mil", NumberFormats.formatCompact(1234.0, esAr))
        assertEquals("1.2M", NumberFormats.formatCompact(1_234_567.0, enUs))
        assertEquals("1,2 M", NumberFormats.formatCompact(1_234_567.0, esAr))
        assertEquals("1.5B", NumberFormats.formatCompact(1_500_000_000.0, enUs))
    }

    @Test
    fun `ordinals per locale`() {
        assertEquals("1st", NumberFormats.formatOrdinal(1, enUs))
        assertEquals("2nd", NumberFormats.formatOrdinal(2, enUs))
        assertEquals("3rd", NumberFormats.formatOrdinal(3, enUs))
        assertEquals("4th", NumberFormats.formatOrdinal(4, enUs))
        assertEquals("11th", NumberFormats.formatOrdinal(11, enUs))
        assertEquals("21st", NumberFormats.formatOrdinal(21, enUs))
        assertEquals("1.º", NumberFormats.formatOrdinal(1, esAr))
        assertEquals("1.", NumberFormats.formatOrdinal(1, de))
        val fr = LocaleProfiles.resolve(Locales.FR)
        assertEquals("1er", NumberFormats.formatOrdinal(1, fr))
        assertEquals("2e", NumberFormats.formatOrdinal(2, fr))
    }
}

class DateFormatTest {
    private val esAr = LocaleProfiles.resolve(Locales.ES_AR)
    private val enUs = LocaleProfiles.resolve(Locales.EN_US)
    private val date = CivilDateTime(2026, 12, 30, 15, 4, 5)

    @Test
    fun `civil date math`() {
        assertEquals(3, CivilDateTime(2026, 12, 30).dayOfWeek) // Wednesday
        assertEquals(7, CivilDateTime(2023, 1, 1).dayOfWeek) // Sunday
        assertEquals(1, CivilDateTime(2024, 1, 1).dayOfWeek) // Monday
        assertTrue(CivilDateTime.isLeap(2024))
        assertFalse(CivilDateTime.isLeap(2026))
        assertFalse(CivilDateTime.isLeap(1900))
        assertTrue(CivilDateTime.isLeap(2000))
        assertEquals(29, CivilDateTime.daysInMonth(2024, 2))
        assertEquals(28, CivilDateTime.daysInMonth(2026, 2))
        assertEquals(364, CivilDateTime(2026, 12, 30).dayOfYear)
    }

    @Test
    fun `epoch round trip`() {
        assertEquals(0L, CivilDateTime.daysSinceEpoch(1970, 1, 1))
        val roundTrip =
            CivilDateTime.fromDaysSinceEpoch(
                CivilDateTime.daysSinceEpoch(2026, 12, 30),
            )
        assertEquals(CivilDateTime(2026, 12, 30), roundTrip)
        assertEquals(
            CivilDateTime(2027, 1, 1),
            CivilDateTime(2026, 12, 31).plusDays(1),
        )
        assertEquals(
            365L,
            CivilDateTime(2026, 1, 1).daysUntil(CivilDateTime(2027, 1, 1)),
        )
    }

    @Test
    fun `iso parse and render`() {
        assertEquals(date, CivilDateTime.parseIso("2026-12-30T15:04:05"))
        assertEquals(CivilDateTime(2026, 12, 30), CivilDateTime.parseIso("2026-12-30"))
        assertEquals("2026-12-30T15:04:05", date.toIso())
        assertThrows(IllegalArgumentException::class.java) {
            CivilDateTime(2026, 2, 30)
        }
    }

    @Test
    fun `pattern formatting`() {
        assertEquals("30/12/2026", NumberFormats.formatDate(date, esAr))
        assertEquals("12/30/2026", NumberFormats.formatDate(date, enUs))
        assertEquals("15:04", NumberFormats.formatTime(date, esAr))
        assertEquals("3:04 PM", NumberFormats.formatTime(date, enUs))
        assertEquals(
            "miércoles 30 de diciembre",
            NumberFormats.formatDate(date, "EEEE d 'de' MMMM", esAr),
        )
        assertEquals(
            "Wed, Dec 30",
            NumberFormats.formatDate(date, "EEE, MMM d", enUs),
        )
        assertEquals("26", NumberFormats.formatDate(date, "yy", enUs))
    }

    @Test
    fun `long dates`() {
        assertEquals(
            "30 de diciembre de 2026",
            NumberFormats.formatDateLong(date, esAr),
        )
        assertEquals(
            "December 30, 2026",
            NumberFormats.formatDateLong(date, enUs),
        )
        val ja = LocaleProfiles.resolve(Locales.JA)
        assertEquals("2026年12月30日", NumberFormats.formatDateLong(date, ja))
    }

    @Test
    fun `relative time`() {
        assertEquals("ahora", NumberFormats.formatRelative(2, esAr))
        assertEquals("hace 30 segundos", NumberFormats.formatRelative(-30, esAr))
        assertEquals("hace 1 minuto", NumberFormats.formatRelative(-60, esAr))
        assertEquals("hace 3 días", NumberFormats.formatRelative(-3 * 86400, esAr))
        assertEquals("en 2 horas", NumberFormats.formatRelative(2 * 3600, esAr))
        assertEquals("3 days ago", NumberFormats.formatRelative(-3 * 86400, enUs))
        assertEquals("in 1 hour", NumberFormats.formatRelative(3600, enUs))
        assertEquals("hace 2 semanas", NumberFormats.formatRelative(-14 * 86400, esAr))
        assertEquals("hace 1 año", NumberFormats.formatRelative(-400L * 86400, esAr))
    }

    @Test
    fun `durations and timecode`() {
        assertEquals("2:03", NumberFormats.formatDurationClock(123))
        assertEquals("1:02:03", NumberFormats.formatDurationClock(3723))
        assertEquals("0:00:05", NumberFormats.formatDurationClock(5, alwaysHours = true))
        assertEquals("01:02:03.456", NumberFormats.formatDurationMs(3_723_456))
        assertEquals("00:00:01:12", NumberFormats.formatTimecode(1500, 24.0))
        assertEquals(1500L, NumberFormats.parseTimecode("00:00:01:12", 24.0))
        assertNull(NumberFormats.parseTimecode("bogus", 24.0))
    }

    @Test
    fun `number words`() {
        assertEquals("zero", NumberWords.spell(0, "en"))
        assertEquals("forty-two", NumberWords.spell(42, "en"))
        assertEquals("one hundred fifteen", NumberWords.spell(115, "en"))
        assertEquals("two thousand twenty-six", NumberWords.spell(2026, "en"))
        assertEquals("cero", NumberWords.spell(0, "es"))
        assertEquals("dieciséis", NumberWords.spell(16, "es"))
        assertEquals("veintiuno", NumberWords.spell(21, "es"))
        assertEquals("veintiuna", NumberWords.spell(21, "es", feminine = true))
        assertEquals("treinta y uno", NumberWords.spell(31, "es"))
        assertEquals("cien", NumberWords.spell(100, "es"))
        assertEquals("ciento uno", NumberWords.spell(101, "es"))
        assertEquals("quinientos", NumberWords.spell(500, "es"))
        assertEquals("mil", NumberWords.spell(1000, "es"))
        assertEquals(
            "dos mil veintiséis",
            NumberWords.spell(2026, "es"),
        )
        assertNull(NumberWords.spell(5, "fr"))
        assertNull(NumberWords.spell(1_000_000, "en"))
    }
}

class MessageFormatTest {
    @Test
    fun `plain arguments`() {
        assertEquals(
            "Hola, Jessica",
            MessageFormatter.format("Hola, {name}", Locales.ES_AR, mapOf("name" to "Jessica")),
        )
        // Missing argument stays visible instead of crashing.
        assertEquals(
            "Hola, {name}",
            MessageFormatter.format("Hola, {name}", Locales.ES_AR, emptyMap()),
        )
        assertThrows(IllegalArgumentException::class.java) {
            MessageFormatter.formatStrict("Hola, {name}", Locales.ES_AR, emptyMap())
        }
    }

    @Test
    fun `plural with exact and pound`() {
        val pattern = "{count, plural, =0 {Sin videos} one {# video} other {# videos}}"
        assertEquals(
            "Sin videos",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("count" to 0)),
        )
        assertEquals(
            "1 video",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("count" to 1)),
        )
        assertEquals(
            "1.234 videos",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("count" to 1234)),
        )
    }

    @Test
    fun `plural offset`() {
        val pattern =
            "{count, plural, offset:1 =0 {Nadie} =1 {Solo vos} " +
                "one {Vos y # más} other {Vos y # más}}"
        assertEquals(
            "Nadie",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("count" to 0)),
        )
        assertEquals(
            "Vos y 4 más",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("count" to 5)),
        )
    }

    @Test
    fun `select gender`() {
        val pattern = "{gender, select, feminine {Ella} masculine {Él} other {Elle}} publicó"
        assertEquals(
            "Ella publicó",
            MessageFormatter.format(
                pattern,
                Locales.ES_AR,
                mapOf("gender" to GrammaticalGender.FEMININE),
            ),
        )
        assertEquals(
            "Él publicó",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("gender" to "masculine")),
        )
        assertEquals(
            "Elle publicó",
            MessageFormatter.format(pattern, Locales.ES_AR, mapOf("gender" to "other")),
        )
    }

    @Test
    fun `nested plural inside select`() {
        val pattern =
            "{gender, select, " +
                "feminine {{count, plural, one {Ella tiene # video} other {Ella tiene # videos}}} " +
                "other {{count, plural, one {Tiene # video} other {Tiene # videos}}}}"
        assertEquals(
            "Ella tiene 3 videos",
            MessageFormatter.format(
                pattern,
                Locales.ES_AR,
                mapOf("gender" to "feminine", "count" to 3),
            ),
        )
        assertEquals(
            "Tiene 1 video",
            MessageFormatter.format(
                pattern,
                Locales.ES_AR,
                mapOf("gender" to "other", "count" to 1),
            ),
        )
    }

    @Test
    fun `number and date subformats`() {
        assertEquals(
            "1.234,50 €",
            MessageFormatter.format(
                "{price, number, currency:EUR}",
                Locales.ES_AR,
                mapOf("price" to 1234.5),
            ),
        )
        assertEquals(
            "50 %",
            MessageFormatter.format(
                "{ratio, number, percent}",
                Locales.ES_AR,
                mapOf("ratio" to 0.5),
            ),
        )
        assertEquals(
            "30/12/2026",
            MessageFormatter.format(
                "{day, date, short}",
                Locales.ES_AR,
                mapOf("day" to CivilDateTime(2026, 12, 30)),
            ),
        )
        assertEquals(
            "1st",
            MessageFormatter.format(
                "{n, selectordinal, one {#st} two {#nd} few {#rd} other {#th}}",
                Locales.EN_US,
                mapOf("n" to 1),
            ),
        )
    }

    @Test
    fun `apostrophe quoting`() {
        assertEquals(
            "l'video {count}",
            MessageFormatter.format(
                "l''video '{count}'",
                Locales.FR,
                mapOf("count" to 3),
            ),
        )
        assertEquals(
            "don't",
            MessageFormatter.format("don't", Locales.EN_US, emptyMap()),
        )
    }

    @Test
    fun `parse errors are reported`() {
        assertFalse(MessageFormatter.isValid("{count, plural, one {x}}"))
        assertFalse(MessageFormatter.isValid("{count, bogus, x}"))
        assertFalse(MessageFormatter.isValid("Hola {name"))
        assertFalse(MessageFormatter.isValid("Hola }"))
        assertTrue(MessageFormatter.isValid("Hola {name}"))
        val error =
            assertThrows(MessageFormatException::class.java) {
                MessageFormatter.parse("{count, plural, one {x}}")
            }
        assertTrue(error.position >= 0)
    }

    @Test
    fun `placeholder and branch extraction`() {
        val pattern =
            "{gender, select, feminine {{count, plural, one {#} other {#}}} " +
                "other {{count, plural, one {#} other {#}}}} {name}"
        assertEquals(setOf("count", "gender", "name"), MessageFormatter.placeholders(pattern))
        assertEquals(
            setOf(PluralCategory.ONE, PluralCategory.OTHER),
            MessageFormatter.pluralBranches(pattern).getValue("count"),
        )
        assertEquals(
            setOf("feminine", "other"),
            MessageFormatter.selectBranches(pattern).getValue("gender"),
        )
    }
}

class StringCatalogTest {
    private fun catalog(): StringCatalog =
        StringCatalog
            .Builder(Locales.ES_AR)
            .entry(
                "home.title",
                "es-AR" to "Inicio",
                "es" to "Inicio",
                "en" to "Home",
                "pt-BR" to "Início",
            ).entry(
                "videos.count",
                "es" to "{count, plural, one {# video} other {# videos}}",
                "en" to "{count, plural, one {# video} other {# videos}}",
                "ru" to "{count, plural, one {# видео} few {# видео} " +
                    "many {# видео} other {# видео}}",
            ).entry("only.spanish", "es" to "Solo en español")
            .build()

    @Test
    fun `resolution with fallback to default`() {
        val catalog = catalog()
        assertEquals("Home", catalog.format("home.title", Locales.EN_US))
        assertEquals("Inicio", catalog.format("home.title", LanguageTag.parse("es-MX")))
        // Missing in French: falls back to default locale es-AR.
        assertEquals("Inicio", catalog.format("home.title", Locales.FR))
        assertEquals("Solo en español", catalog.format("only.spanish", Locales.EN))
        // Unknown key renders as the key.
        assertEquals("no.such.key", catalog.format("no.such.key", Locales.EN))
        assertTrue(catalog.hasTranslation("home.title", Locales.EN_US))
        assertFalse(catalog.hasTranslation("only.spanish", Locales.EN))
    }

    @Test
    fun `formatted plural through catalog`() {
        val catalog = catalog()
        assertEquals(
            "3 videos",
            catalog.format("videos.count", Locales.ES_AR, "count" to 3),
        )
        assertEquals(
            "5 видео",
            catalog.format("videos.count", Locales.RU, "count" to 5),
        )
    }

    @Test
    fun `coverage`() {
        val catalog = catalog()
        val en = catalog.coverage(Locales.EN)
        assertEquals(2, en.translated)
        assertEquals(3, en.total)
        assertEquals(listOf("only.spanish"), en.missingKeys)
        assertEquals(66, en.percent)
        assertEquals(100, catalog.coverage(Locales.ES).percent)
    }

    @Test
    fun `validation catches defects`() {
        val broken =
            StringCatalog
                .Builder(Locales.ES)
                .entry(
                    "a.b",
                    "es" to "{count, plural, one {# cosa} other {# cosas}}",
                    // Russian missing few/many branches and placeholder renamed.
                    "ru" to "{total, plural, one {# вещь} other {# вещей}}",
                    "en" to "{count, plural, one {# thing} other {# things}}",
                ).entry("c.d", "en" to "Only English")
                .build()
        val issues = broken.validate(requiredLocales = listOf(Locales.RU))
        val codes = issues.map { it.code }
        assertTrue("plural-branches-missing" in codes, codes.toString())
        assertTrue("placeholder-mismatch" in codes, codes.toString())
        assertTrue("missing-default" in codes, codes.toString())
        assertTrue("missing-translation" in codes, codes.toString())
        assertFalse(broken.isValid(listOf(Locales.RU)))
        assertTrue(catalog().isValid(listOf(Locales.ES)))
    }

    @Test
    fun `identical to default is a warning`() {
        val catalog =
            StringCatalog
                .Builder(Locales.ES)
                .entry("brand.name", "es" to "video-studio", "en" to "video-studio")
                .build()
        assertEquals(listOf("brand.name"), catalog.identicalToDefault(Locales.EN))
        val issues = catalog.validate()
        assertTrue(issues.any { it.code == "identical-to-default" })
        assertTrue(catalog.isValid())
    }

    @Test
    fun `merge and subset`() {
        val base = catalog()
        val overlay =
            StringCatalog
                .Builder(Locales.ES_AR)
                .entry("home.title", "fr" to "Accueil")
                .entry("new.key", "es" to "Nuevo")
                .build()
        val merged = base.merge(overlay)
        assertEquals("Accueil", merged.format("home.title", Locales.FR))
        assertEquals("Home", merged.format("home.title", Locales.EN))
        assertEquals("Nuevo", merged.format("new.key", Locales.ES_AR))
        assertEquals(2, merged.subset("home.").size + merged.subset("new.").size)
    }

    @Test
    fun `properties round trip`() {
        val catalog = catalog()
        val text = catalog.toProperties(Locales.EN)
        assertTrue(text.contains("home.title=Home"))
        val parsed = StringCatalog.fromProperties(text, Locales.EN)
        assertTrue(parsed.skippedLines.isEmpty())
        assertEquals("Home", parsed.catalog.format("home.title", Locales.EN))
        val messy =
            StringCatalog.fromProperties(
                "# comment\ngood.key=Value\nbroken line\nBad Key=X\n",
                Locales.EN,
            )
        assertEquals(1, messy.catalog.size)
        assertEquals(2, messy.skippedLines.size)
    }

    @Test
    fun `pseudo localization expands and brackets`() {
        val pseudo = PseudoLocalizer.pseudo("Hola {name}", expansion = 1.4)
        assertTrue(pseudo.startsWith("["))
        assertTrue(pseudo.endsWith("]"))
        assertTrue(pseudo.contains("{name}"))
        assertTrue(pseudo.contains("Hólá"))
        val pseudoCatalog = PseudoLocalizer.pseudoCatalog(catalog())
        val rendered =
            pseudoCatalog.format(
                "home.title",
                LanguageTag.parse("qps-ploc"),
            )
        assertTrue(rendered.startsWith("["))
    }

    @Test
    fun `visible length uses longest branch`() {
        val catalog = catalog()
        val length =
            catalog.visibleLength(
                "{count, plural, one {# video} other {# videos publicados}}",
            )
        assertTrue(length >= " videos publicados".length)
    }
}
