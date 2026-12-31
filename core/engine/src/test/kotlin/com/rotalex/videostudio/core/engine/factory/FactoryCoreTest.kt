package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FactoryCoreTest {
    @Test
    fun `slugify normalizes accents and punctuation`() {
        assertEquals("hola-mundo", TextRules.slugify("¡Hola, Mundo!"))
        assertEquals("nandu-y-cafe", TextRules.slugify("Ñandú y café"))
        assertEquals("untitled", TextRules.slugify("!!!"))
        assertEquals("a-b", TextRules.slugify("a---b"))
        assertTrue(TextRules.slugify("x".repeat(200)).length <= 64)
    }

    @Test
    fun `slug validation`() {
        assertTrue(TextRules.isSlug("hazlo-ahora"))
        assertFalse(TextRules.isSlug("-hazlo"))
        assertFalse(TextRules.isSlug("Hazlo"))
        assertFalse(TextRules.isSlug("a"))
    }

    @Test
    fun `email validation`() {
        assertTrue(TextRules.isEmail("jessica@example.com"))
        assertTrue(TextRules.isEmail("a.b+tag@sub.example.co"))
        assertFalse(TextRules.isEmail("no-at.example.com"))
        assertFalse(TextRules.isEmail("a@@example.com"))
        assertFalse(TextRules.isEmail(".a@example.com"))
        assertFalse(TextRules.isEmail("a@example"))
        assertFalse(TextRules.isEmail("a b@example.com"))
        assertEquals("example.com", TextRules.emailDomain("A@Example.COM"))
        assertNull(TextRules.emailDomain("not-an-email"))
    }

    @Test
    fun `hex colors and contrast`() {
        assertTrue(TextRules.isHexColor("#FFC300"))
        assertTrue(TextRules.isHexColor("#FFC30080"))
        assertFalse(TextRules.isHexColor("FFC300"))
        assertEquals("#FFC300", TextRules.normalizeHexColor("#ffc30080"))
        val ratio = TextRules.contrastRatio("#FFFFFF", "#000000")
        assertTrue(ratio > 20.9 && ratio < 21.1, "ratio was $ratio")
        assertEquals(1.0, TextRules.contrastRatio("#123456", "#123456"), 0.001)
    }

    @Test
    fun `levenshtein and similarity`() {
        assertEquals(0, TextRules.levenshtein("abc", "abc"))
        assertEquals(1, TextRules.levenshtein("abc", "abd"))
        assertEquals(3, TextRules.levenshtein("", "abc"))
        assertEquals(1.0, TextRules.similarity("Hola", "hola"), 0.001)
        assertTrue(TextRules.similarity("procrastinar", "procrastinacion") > 0.6)
        assertTrue(TextRules.similarity("gato", "perro") < 0.5)
    }

    @Test
    fun `escaping helpers`() {
        assertEquals("a\\\"b\\\\c\\n", TextRules.escapeJson("a\"b\\c\n"))
        assertEquals("\"a,b\"", TextRules.escapeCsv("a,b"))
        assertEquals("plain", TextRules.escapeCsv("plain"))
        assertEquals("a\\|b", TextRules.escapeMarkdown("a|b"))
    }

    @Test
    fun `human formatting`() {
        assertEquals("512 B", TextRules.humanBytes(512))
        assertEquals("1.00 KiB", TextRules.humanBytes(1024))
        assertEquals("1.50 MiB", TextRules.humanBytes(1_572_864))
        assertEquals("45s", TextRules.humanDuration(45))
        assertEquals("2m 5s", TextRules.humanDuration(125))
        assertEquals("1h 1m", TextRules.humanDuration(3660))
        assertEquals("je***@example.com", TextRules.maskEmail("jessica@example.com"))
    }

    @Test
    fun `id factory is deterministic and typed`() {
        val first = IdFactory(42L)
        val second = IdFactory(42L)
        val a = first.next(IdKind.ACCOUNT)
        val b = second.next(IdKind.ACCOUNT)
        assertEquals(a, b)
        assertTrue(IdFactory.isWellFormed(a, IdKind.ACCOUNT))
        assertFalse(IdFactory.isWellFormed(a, IdKind.USER))
        assertEquals(IdKind.ACCOUNT, IdFactory.kindOf(a))
        assertNotEquals(a, first.next(IdKind.ACCOUNT))
        assertEquals(2L, first.issued())
    }

    @Test
    fun `seeded random is reproducible`() {
        val a = SeededRandom(7L)
        val b = SeededRandom(7L)
        repeat(20) { assertEquals(a.nextInt(1000), b.nextInt(1000)) }
        val shuffled = SeededRandom(1L).shuffled((1..20).toList())
        assertEquals((1..20).toSet(), shuffled.toSet())
        assertEquals(16, SeededRandom(3L).token(16).length)
    }

    @Test
    fun `result type branches`() {
        val ok = fOk(2).map { it * 3 }.flatMap { fOk(it + 1) }
        assertEquals(7, ok.valueOrNull())
        val err = fErr<Int>(FactoryErrorCode.NOT_FOUND, "gone")
        assertFalse(err.isOk)
        assertEquals(9, err.getOrElse { 9 })
        assertThrows(FactoryException::class.java) { err.getOrThrow() }
    }

    @Test
    fun `validation report collects problems`() {
        val report = ValidationReport()
        report.check(false, "name", "required")
        report.check(true, "email", "invalid")
        report.check(false, "slug", "taken")
        assertFalse(report.isValid)
        assertEquals(2, report.problems().size)
        val error =
            assertThrows(FactoryException::class.java) {
                report.throwIfInvalid()
            }
        assertEquals(FactoryErrorCode.VALIDATION, error.code)
        assertTrue(error.message!!.contains("name"))
    }

    @Test
    fun `money math never uses floats`() {
        val price = Money(3900, "USD")
        assertEquals("USD 39.00", price.format())
        assertEquals(Money(4290, "USD"), price + Money(390, "USD"))
        assertEquals(Money(819, "USD"), price.percent(21))
        assertEquals(Money(1, "USD"), Money(50, "USD").percent(1))
        assertThrows(IllegalArgumentException::class.java) {
            price + Money(1, "EUR")
        }
    }

    @Test
    fun `time window algebra`() {
        val a = TimeWindow(100, 200)
        val b = TimeWindow(150, 300)
        assertTrue(a.contains(150))
        assertFalse(a.contains(200))
        assertTrue(a.overlaps(b))
        assertEquals(TimeWindow(150, 200), a.intersection(b))
        assertNull(a.intersection(TimeWindow(200, 300)))
        assertEquals(TimeWindow(110, 210), a.shift(10))
    }
}

class FactoryTimeTest {
    @Test
    fun `civil date round trip`() {
        val date = FactoryTime.CivilDate(2026, 12, 30)
        assertEquals(date, FactoryTime.civilFromDays(date.toEpochDay()))
        val epoch = FactoryTime.CivilDate(1970, 1, 1)
        assertEquals(0L, epoch.toEpochDay())
        assertEquals(3, epoch.dayOfWeek()) // Thursday (Mon=0)
    }

    @Test
    fun `leap years and month lengths`() {
        assertTrue(FactoryTime.isLeapYear(2024))
        assertFalse(FactoryTime.isLeapYear(2026))
        assertTrue(FactoryTime.isLeapYear(2000))
        assertFalse(FactoryTime.isLeapYear(1900))
        assertEquals(29, FactoryTime.daysInMonth(2024, 2))
        assertEquals(28, FactoryTime.daysInMonth(2026, 2))
        assertThrows(IllegalArgumentException::class.java) {
            FactoryTime.CivilDate(2026, 2, 30)
        }
    }

    @Test
    fun `plus months clamps to short months`() {
        val jan31 = FactoryTime.CivilDate(2026, 1, 31)
        assertEquals(
            FactoryTime.CivilDate(2026, 2, 28),
            jan31.plusMonths(1),
        )
        assertEquals(
            FactoryTime.CivilDate(2027, 1, 31),
            jan31.plusYears(1),
        )
    }

    @Test
    fun `epoch seconds conversion and iso format`() {
        val dateTime =
            FactoryTime.CivilDateTime(
                FactoryTime.CivilDate(2026, 12, 30),
                2,
                22,
                24,
            )
        val epoch = dateTime.toEpochSec()
        assertEquals(dateTime, FactoryTime.fromEpochSec(epoch))
        assertEquals("2026-12-30T02:22:24Z", FactoryTime.formatEpochSec(epoch))
        assertEquals(epoch, FactoryTime.parseIsoDateTime("2026-12-30T02:22:24Z"))
        assertNull(FactoryTime.parseIsoDateTime("not a date"))
        assertEquals(
            FactoryTime.CivilDate(2026, 12, 30),
            FactoryTime.parseIsoDate("2026-12-30"),
        )
    }

    @Test
    fun `anchored billing period`() {
        val mid =
            FactoryTime
                .CivilDateTime(
                    FactoryTime.CivilDate(2026, 3, 20),
                    12,
                    0,
                    0,
                ).toEpochSec()
        val period = FactoryTime.anchoredPeriod(mid, anchorDay = 15)
        assertEquals(
            "2026-03-15",
            FactoryTime.fromEpochSec(period.startEpochSec).date.iso(),
        )
        assertEquals(
            "2026-04-15",
            FactoryTime.fromEpochSec(period.endEpochSec).date.iso(),
        )
        val early =
            FactoryTime
                .CivilDateTime(
                    FactoryTime.CivilDate(2026, 3, 10),
                    12,
                    0,
                    0,
                ).toEpochSec()
        assertEquals(
            "2026-02-15",
            FactoryTime
                .fromEpochSec(
                    FactoryTime.anchoredPeriod(early, 15).startEpochSec,
                ).date
                .iso(),
        )
    }

    @Test
    fun `iso week numbers`() {
        val (year, week, weekday) =
            FactoryTime.isoWeek(FactoryTime.CivilDate(2026, 12, 30))
        assertEquals(2026, year)
        assertEquals(53, week)
        assertEquals(3, weekday) // Wednesday
    }

    @Test
    fun `business days skip weekends`() {
        val friday = FactoryTime.CivilDate(2026, 12, 25)
        assertEquals(4, friday.dayOfWeek())
        assertEquals(
            FactoryTime.CivilDate(2026, 12, 28),
            FactoryTime.addBusinessDays(friday, 1),
        )
        assertEquals(
            1,
            FactoryTime.businessDaysBetween(
                friday,
                FactoryTime.CivilDate(2026, 12, 28),
            ),
        )
    }

    @Test
    fun `relative labels and fixed offsets`() {
        val now = TestFixtures.NOW
        assertEquals("just now", FactoryTime.relativeLabel(now - 10, now))
        assertEquals("5m ago", FactoryTime.relativeLabel(now - 300, now))
        assertEquals("in 2h", FactoryTime.relativeLabel(now + 7200, now))
        val buenosAires = FactoryTime.FixedOffset("es-AR", -180)
        assertEquals("UTC-03:00", buenosAires.label())
        val nextNine = FactoryTime.nextLocalTime(now, buenosAires, 9, 0)
        assertTrue(nextNine > now)
        assertEquals(9, buenosAires.localDateTime(nextNine).hour)
    }
}
