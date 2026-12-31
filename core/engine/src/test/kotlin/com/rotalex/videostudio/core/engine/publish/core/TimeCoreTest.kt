package com.rotalex.videostudio.core.engine.publish.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimeCoreTest {
    @Test
    fun `epoch day zero is 1970-01-01 a Thursday`() {
        val date = CivilDate(1970, 1, 1)
        assertEquals(0L, date.epochDay)
        assertEquals(Weekday.THURSDAY, date.weekday)
        assertEquals(date, CivilDate.fromEpochDay(0))
    }

    @Test
    fun `civil conversion round trips across centuries`() {
        var epochDay = -100_000L
        while (epochDay < 100_000L) {
            val date = CivilDate.fromEpochDay(epochDay)
            assertEquals(epochDay, date.epochDay, "round trip failed at $epochDay -> $date")
            epochDay += 137
        }
    }

    @Test
    fun `leap years follow the Gregorian rule`() {
        assertTrue(CivilDate.isLeap(2000))
        assertFalse(CivilDate.isLeap(1900))
        assertTrue(CivilDate.isLeap(2024))
        assertFalse(CivilDate.isLeap(2026))
        assertEquals(29, CivilDate.daysInMonth(2024, 2))
        assertEquals(28, CivilDate.daysInMonth(2026, 2))
    }

    @Test
    fun `invalid dates are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { CivilDate(2026, 2, 30) }
        assertThrows(IllegalArgumentException::class.java) { CivilDate(2026, 13, 1) }
        assertThrows(IllegalArgumentException::class.java) { CivilTime(24, 0) }
        assertNull(CivilDate.parse("2026-2-3"))
        assertNull(CivilDate.parse("not-a-date"))
        assertEquals(CivilDate(2026, 12, 30), CivilDate.parse("2026-12-30"))
    }

    @Test
    fun `month arithmetic clamps the day`() {
        assertEquals(CivilDate(2026, 2, 28), CivilDate(2026, 1, 31).plusMonths(1))
        assertEquals(CivilDate(2024, 2, 29), CivilDate(2024, 1, 31).plusMonths(1))
        assertEquals(CivilDate(2027, 1, 31), CivilDate(2026, 1, 31).plusYears(1))
        assertEquals(CivilDate(2025, 12, 31), CivilDate(2026, 1, 31).plusMonths(-1))
    }

    @Test
    fun `week boundaries and iso week`() {
        val wednesday = CivilDate(2026, 12, 30)
        assertEquals(Weekday.WEDNESDAY, wednesday.weekday)
        assertEquals(CivilDate(2026, 12, 28), wednesday.startOfWeek())
        assertEquals(CivilDate(2027, 1, 3), wednesday.endOfWeek())
        // 2026-12-30 belongs to ISO week 2026-W53.
        assertEquals(IsoWeek(2026, 53), wednesday.isoWeek())
        assertEquals(IsoWeek(2026, 1), CivilDate(2025, 12, 29).isoWeek())
    }

    @Test
    fun `weekday parsing accepts english and spanish`() {
        assertEquals(Weekday.MONDAY, Weekday.parse("MO"))
        assertEquals(Weekday.WEDNESDAY, Weekday.parse("miércoles"))
        assertEquals(Weekday.SATURDAY, Weekday.parse("SAB"))
        assertNull(Weekday.parse("XX"))
        assertTrue(Weekday.SUNDAY.isWeekend)
        assertFalse(Weekday.FRIDAY.isWeekend)
    }

    @Test
    fun `fixed offset zone converts both ways`() {
        val zone = ZoneRules.BUENOS_AIRES
        val civil = CivilDateTime(CivilDate(2026, 12, 30), CivilTime(7, 0))
        val epoch = zone.toEpochSecond(civil)!!
        assertEquals(civil, zone.toCivil(epoch))
        assertEquals("2026-12-30T07:00:00-03:00", formatIsoInstant(epoch, zone))
        assertEquals("2026-12-30T10:00:00Z", formatIsoUtc(epoch))
        assertEquals(epoch, parseIsoInstant("2026-12-30T07:00:00-03:00"))
        assertEquals(epoch, parseIsoInstant("2026-12-30T10:00:00Z"))
        assertNull(parseIsoInstant("2026-12-30T07:00:00"))
    }

    @Test
    fun `dst gap shifts forward and overlap picks earlier by default`() {
        // Spring forward 2026-03-29 02:00 -> 03:00 (+01 -> +02), fall back
        // 2026-10-25 03:00 -> 02:00 (+02 -> +01), Europe-style rules.
        val springForward = CivilDateTime(CivilDate(2026, 3, 29), CivilTime(1, 0))
        val fallBack = CivilDateTime(CivilDate(2026, 10, 25), CivilTime(1, 0))
        val zone =
            ZoneRules(
                id = "Test/Europe",
                initialOffsetSeconds = 3600,
                transitions =
                    listOf(
                        ZoneTransition(
                            fromEpochSecond = springForward.date.epochDay * 86400 + 3600,
                            offsetSeconds = 7200,
                        ),
                        ZoneTransition(
                            fromEpochSecond = fallBack.date.epochDay * 86400 + 3600,
                            offsetSeconds = 3600,
                        ),
                    ),
            )
        val gapCivil = CivilDateTime(CivilDate(2026, 3, 29), CivilTime(2, 30))
        val gap = zone.resolve(gapCivil)
        assertTrue(gap is CivilResolution.GapShifted, "expected gap, got $gap")
        assertEquals(CivilTime(3, 30), zone.toCivil((gap as CivilResolution.GapShifted).epochSecond).time)
        assertTrue(zone.resolve(gapCivil, GapOverlapPolicy.REJECT) is CivilResolution.Rejected)

        val overlapCivil = CivilDateTime(CivilDate(2026, 10, 25), CivilTime(2, 30))
        val overlap = zone.resolve(overlapCivil)
        assertTrue(overlap is CivilResolution.OverlapChosen, "expected overlap, got $overlap")
        val chosen = overlap as CivilResolution.OverlapChosen
        assertEquals(3600L, chosen.otherEpochSecond - chosen.epochSecond)
        assertEquals(23 * 3600L, zone.dayLengthSeconds(zone.toEpochSecond(gapCivil)!!))
        assertEquals(25 * 3600L, zone.dayLengthSeconds(zone.toEpochSecond(overlapCivil)!!))
        assertEquals(
            24 * 3600L,
            zone.dayLengthSeconds(
                zone.toEpochSecond(
                    CivilDateTime(CivilDate(2026, 6, 1), CivilTime(12, 0)),
                )!!,
            ),
        )
    }

    @Test
    fun `epoch window operations`() {
        val window = EpochWindow(100, 200)
        assertTrue(window.contains(100))
        assertFalse(window.contains(200))
        assertTrue(window.overlaps(EpochWindow(199, 300)))
        assertFalse(window.overlaps(EpochWindow(200, 300)))
        assertEquals(EpochWindow(150, 200), window.intersection(EpochWindow(150, 300)))
        assertNull(window.intersection(EpochWindow(200, 300)))
        assertEquals(4, EpochWindow(0, 100).buckets(30).size)
        assertEquals(EpochWindow(110, 210), window.shift(10))
    }

    @Test
    fun `duration formatting`() {
        assertEquals("45s", formatDurationSeconds(45))
        assertEquals("12m05s", formatDurationSeconds(725))
        assertEquals("3h05m", formatDurationSeconds(11100))
        assertEquals("2d4h", formatDurationSeconds(187200))
        assertEquals("-45s", formatDurationSeconds(-45))
    }

    @Test
    fun `fallback clock refuses unknown zones`() {
        val clock = FallbackCivilClock()
        assertNull(clock.zone("Mars/Olympus"))
        assertEquals(ZoneRules.BUENOS_AIRES, clock.zone("America/Argentina/Buenos_Aires"))
        assertEquals(-3 * 3600, clock.zone("-03:00")?.initialOffsetSeconds)
        assertEquals(19800, ZoneRules.parseFixedOffset("+05:30")?.initialOffsetSeconds)
        assertNull(ZoneRules.parseFixedOffset("+99:00"))
    }
}

class DeterministicTest {
    @Test
    fun `seeded random is reproducible`() {
        val first = SeededRandom(42)
        val second = SeededRandom(42)
        repeat(100) { assertEquals(first.nextLong(), second.nextLong()) }
        val other = SeededRandom(43)
        assertNotEquals(SeededRandom(42).nextLong(), other.nextLong())
    }

    @Test
    fun `nextInt respects bounds and covers the range`() {
        val random = SeededRandom(7)
        val seen = mutableSetOf<Int>()
        repeat(5000) {
            val value = random.nextInt(6)
            assertTrue(value in 0..5)
            seen += value
        }
        assertEquals(6, seen.size)
        assertThrows(IllegalArgumentException::class.java) { random.nextInt(0) }
    }

    @Test
    fun `nextDouble stays in unit interval with sane mean`() {
        val random = SeededRandom(99)
        val values = List(10000) { random.nextDouble() }
        assertTrue(values.all { it in 0.0..1.0 })
        val mean = values.average()
        assertTrue(mean in 0.48..0.52, "mean was $mean")
    }

    @Test
    fun `gaussian and beta samples are sane`() {
        val random = SeededRandom(123)
        val gaussians = List(5000) { random.nextGaussian(10.0, 2.0) }
        assertTrue(gaussians.average() in 9.8..10.2)
        val betas = List(5000) { random.nextBeta(8.0, 2.0) }
        assertTrue(betas.all { it in 0.0..1.0 })
        assertTrue(betas.average() in 0.75..0.85, "beta mean was ${betas.average()}")
    }

    @Test
    fun `shuffle is a permutation and deterministic`() {
        val items = (1..20).toList()
        val shuffled = SeededRandom(5).shuffled(items)
        assertEquals(items.toSet(), shuffled.toSet())
        assertEquals(shuffled, SeededRandom(5).shuffled(items))
        assertEquals(items, (1..20).toList())
    }

    @Test
    fun `weighted index honours zero weights`() {
        val random = SeededRandom(3)
        repeat(200) {
            assertEquals(1, random.weightedIndex(listOf(0.0, 1.0, 0.0)))
        }
    }

    @Test
    fun `stable hash buckets are uniform enough`() {
        val counts = IntArray(10)
        repeat(10000) { index -> counts[StableHash.bucket("unit-$index", 10)]++ }
        for (count in counts) assertTrue(count in 800..1200, "bucket count $count")
        assertEquals(
            StableHash.bucket("same", 100),
            StableHash.bucket("same", 100),
        )
    }

    @Test
    fun `slugify folds diacritics and respects length`() {
        assertEquals("como-dejar-de-postergar", slugify("¿Cómo dejar de postergar?"))
        assertEquals("nino", slugify("niño"))
        assertEquals("", slugify("!!!"))
        val long = slugify("una frase muy larga que supera el limite establecido", 20)
        assertTrue(long.length <= 20)
        assertFalse(long.endsWith("-"))
    }

    @Test
    fun `grapheme counting handles emoji clusters`() {
        assertEquals(5, graphemeCount("hola!"))
        assertEquals(1, graphemeCount("👍"))
        assertEquals(1, graphemeCount("👍🏽"))
        assertEquals(1, graphemeCount("🇦🇷"))
        assertEquals(2, graphemeCount("🇦🇷🇧🇷"))
        assertEquals(1, graphemeCount("é"))
        assertEquals(3, graphemeCount("a👨‍👩‍👧b"))
    }

    @Test
    fun `takeGraphemes never splits a cluster`() {
        assertEquals("a👍🏽", takeGraphemes("a👍🏽b", 2))
        assertEquals("", takeGraphemes("abc", 0))
        assertEquals("abc", takeGraphemes("abc", 10))
    }

    @Test
    fun `idempotency key changes with caption and slot only`() {
        val base = idempotencyKey("acc", "instagram_reels", "vid", 1000, textDigest("hola"))
        assertEquals(base, idempotencyKey("acc", "instagram_reels", "vid", 1000, textDigest("hola")))
        assertNotEquals(base, idempotencyKey("acc", "instagram_reels", "vid", 1000, textDigest("chau")))
        assertNotEquals(base, idempotencyKey("acc", "tiktok", "vid", 1000, textDigest("hola")))
        assertNotEquals(base, idempotencyKey("acc", "instagram_reels", "vid", 2000, textDigest("hola")))
        assertTrue(base.startsWith("pub_"))
    }

    @Test
    fun `number formatting is locale independent`() {
        assertEquals("1.20", formatDecimal(1.2, 2))
        assertEquals("-0.5", formatDecimal(-0.5, 1))
        assertEquals("999", formatCompactCount(999))
        assertEquals("1.2k", formatCompactCount(1234))
        assertEquals("3.4M", formatCompactCount(3_400_000))
        assertEquals("12.3%", formatPercent(0.1234))
        assertEquals(0.0, safeRatio(1.0, 0.0))
        assertEquals(0.25, relativeChange(100.0, 125.0))
    }
}
