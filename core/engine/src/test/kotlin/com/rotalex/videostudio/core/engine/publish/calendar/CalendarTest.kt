package com.rotalex.videostudio.core.engine.publish.calendar

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.CivilTime
import com.rotalex.videostudio.core.engine.publish.core.EpochWindow
import com.rotalex.videostudio.core.engine.publish.core.Weekday
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CalendarTest {
    private val zone = ZoneRules.BUENOS_AIRES

    private fun weekdayRule(
        start: CivilDate = CivilDate(2026, 12, 28),
        exceptions: Set<CivilDate> = emptySet(),
        count: Int? = null,
    ) = CalendarSlotRule(
        id = "weekday-19",
        accountId = "acc-1",
        platforms = setOf(Platform.INSTAGRAM_REELS, Platform.THREADS),
        startDate = start,
        localTime = CivilTime(19, 0),
        rule = RecurrenceRule.weekdays(count = count),
        exceptions = exceptions,
    )

    @Test
    fun `weekly rule materialises weekdays only`() {
        val dates = weekdayRule().occurrenceDates(CivilDate(2026, 12, 28), CivilDate(2027, 1, 10))
        assertEquals(
            listOf(
                CivilDate(2026, 12, 28),
                CivilDate(2026, 12, 29),
                CivilDate(2026, 12, 30),
                CivilDate(2026, 12, 31),
                CivilDate(2027, 1, 1),
                CivilDate(2027, 1, 4),
                CivilDate(2027, 1, 5),
                CivilDate(2027, 1, 6),
                CivilDate(2027, 1, 7),
                CivilDate(2027, 1, 8),
            ),
            dates,
        )
    }

    @Test
    fun `exceptions remove occurrences and count caps from the start`() {
        val withException =
            weekdayRule(exceptions = setOf(CivilDate(2027, 1, 1)))
                .occurrenceDates(CivilDate(2026, 12, 28), CivilDate(2027, 1, 4))
        assertFalse(CivilDate(2027, 1, 1) in withException)
        val counted =
            weekdayRule(count = 3)
                .occurrenceDates(CivilDate(2026, 12, 28), CivilDate(2027, 3, 1))
        assertEquals(3, counted.size)
        // Paging later must not resurrect counted occurrences.
        val laterPage =
            weekdayRule(count = 3)
                .occurrenceDates(CivilDate(2027, 2, 1), CivilDate(2027, 3, 1))
        assertTrue(laterPage.isEmpty())
    }

    @Test
    fun `daily interval and monthly clamping`() {
        val everyOtherDay =
            CalendarSlotRule(
                id = "alt",
                accountId = "acc",
                platforms = setOf(Platform.TIKTOK),
                startDate = CivilDate(2026, 12, 30),
                localTime = CivilTime(12, 0),
                rule = RecurrenceRule.daily(interval = 2),
            )
        assertEquals(
            listOf(CivilDate(2026, 12, 30), CivilDate(2027, 1, 1), CivilDate(2027, 1, 3)),
            everyOtherDay.occurrenceDates(CivilDate(2026, 12, 30), CivilDate(2027, 1, 4)),
        )
        val monthly31 =
            CalendarSlotRule(
                id = "m31",
                accountId = "acc",
                platforms = setOf(Platform.TIKTOK),
                startDate = CivilDate(2026, 1, 31),
                localTime = CivilTime(12, 0),
                rule = RecurrenceRule.monthly(31),
            )
        assertEquals(
            listOf(CivilDate(2026, 1, 31), CivilDate(2026, 2, 28), CivilDate(2026, 3, 31)),
            monthly31.occurrenceDates(CivilDate(2026, 1, 1), CivilDate(2026, 3, 31)),
        )
    }

    @Test
    fun `rrule round trip`() {
        val rule =
            RecurrenceRule.weekly(
                setOf(Weekday.MONDAY, Weekday.WEDNESDAY, Weekday.FRIDAY),
                interval = 2,
                count = 12,
            )
        assertEquals("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR;COUNT=12", rule.toRrule())
        assertEquals(rule, RecurrenceRule.parse(rule.toRrule()))
        val monthly = RecurrenceRule.monthly(15, until = CivilDate(2026, 12, 31))
        assertEquals(monthly, RecurrenceRule.parse(monthly.toRrule()))
        assertNull(RecurrenceRule.parse("FREQ=YEARLY"))
        assertNull(RecurrenceRule.parse("garbage"))
    }

    @Test
    fun `occurrences carry instants in the account zone`() {
        val window = EpochWindow.civilWeek(CivilDate(2026, 12, 30), zone)
        val occurrences = weekdayRule().occurrences(window, zone)
        assertEquals(5, occurrences.size)
        for (occurrence in occurrences) {
            assertEquals(CivilTime(19, 0), zone.toCivil(occurrence.epochSecond).time)
            assertEquals(occurrence.civil, zone.toCivil(occurrence.epochSecond))
        }
    }

    private fun post(
        id: String,
        epoch: Long,
        platforms: Set<Platform> = setOf(Platform.INSTAGRAM_REELS),
        slotKey: String? = null,
    ) = PlannedPost(id, "acc-1", "video-$id", platforms, epoch, slotKey)

    @Test
    fun `conflict detector finds spacing blackout and caps`() {
        val base =
            zone.toEpochSecond(
                com.rotalex.videostudio.core.engine.publish.core.CivilDateTime(
                    CivilDate(2026, 12, 30),
                    CivilTime(19, 0),
                ),
            )!!
        val posts =
            listOf(
                post("a", base),
                post("b", base + 1800),
                post("c", base + 7200),
                post("d", base + 14400),
            )
        val blackout =
            BlackoutWindow(
                id = "holiday",
                accountId = "acc-1",
                platforms = emptySet(),
                window = EpochWindow(base + 7000, base + 8000),
                reason = "holiday",
            )
        val conflicts = ConflictDetector.detect(posts, listOf(blackout), CadencePolicy(), zone)
        assertTrue(conflicts.any { it.kind == ConflictKind.SAME_PLATFORM_TOO_CLOSE })
        assertTrue(conflicts.any { it.kind == ConflictKind.BLACKOUT })
        assertTrue(conflicts.any { it.kind == ConflictKind.DAILY_CAP_EXCEEDED })
        val clean =
            ConflictDetector.detect(
                listOf(post("a", base), post("b", base + 86400)),
                emptyList(),
                CadencePolicy(),
                zone,
            )
        assertTrue(clean.isEmpty(), clean.toString())
    }

    @Test
    fun `duplicate slot detection`() {
        val base = 1_800_000_000L
        val posts =
            listOf(
                post("a", base, slotKey = "slot-1"),
                post("b", base + 86400, slotKey = "slot-1"),
            )
        val conflicts = ConflictDetector.detect(posts, emptyList(), CadencePolicy(), zone)
        assertTrue(conflicts.any { it.kind == ConflictKind.DUPLICATE_SLOT })
    }

    @Test
    fun `planner places queue into slots skipping blackouts`() {
        val window = EpochWindow.civilWeek(CivilDate(2026, 12, 30), zone)
        val slots = weekdayRule().occurrences(window, zone)
        val blackout =
            BlackoutWindow(
                id = "pause",
                accountId = null,
                platforms = emptySet(),
                window = EpochWindow(slots[0].epochSecond - 60, slots[0].epochSecond + 60),
                reason = "pause",
            )
        val result =
            CalendarPlanner.place(
                videoIdsInOrder = listOf("v1", "v2", "v3"),
                targetPlatforms =
                    mapOf(
                        "v1" to setOf(Platform.INSTAGRAM_REELS),
                        "v2" to setOf(Platform.THREADS),
                        "v3" to setOf(Platform.TIKTOK),
                    ),
                slots = slots,
                existing = emptyList(),
                blackouts = listOf(blackout),
                policy = CadencePolicy(),
                zone = zone,
                accountId = "acc-1",
            )
        // v1 and v2 placed (first slot blacked out), v3 has no TikTok slot.
        assertEquals(listOf("v1", "v2"), result.placed.map { it.videoId })
        assertEquals(listOf("v3"), result.unplacedVideoIds)
        assertTrue(result.skippedSlots.isNotEmpty())
    }

    @Test
    fun `shift streak gaps and series order`() {
        val day = 86400L
        val base =
            zone.toEpochSecond(
                com.rotalex.videostudio.core.engine.publish.core.CivilDateTime(
                    CivilDate(2026, 12, 28),
                    CivilTime(19, 0),
                ),
            )!!
        val posts =
            listOf(
                post("a", base),
                post("b", base + day),
                post("c", base + 2 * day),
                post("d", base + 5 * day),
            )
        assertEquals(3, CalendarPlanner.longestStreakDays(posts, zone))
        val shifted = CalendarPlanner.shiftFrom(posts, base + 2 * day, 7 * day)
        assertEquals(base, shifted[0].epochSecond)
        assertEquals(base + 9 * day, shifted[2].epochSecond)
        val gaps =
            CalendarPlanner.emptyDates(
                posts,
                Platform.INSTAGRAM_REELS,
                CivilDate(2026, 12, 28),
                CivilDate(2027, 1, 2),
                zone,
            )
        assertEquals(listOf(CivilDate(2026, 12, 31), CivilDate(2027, 1, 1)), gaps)

        val series =
            listOf(
                PlannedPost("p2", "acc", "v2", setOf(Platform.TIKTOK), base, seriesId = "s", seriesPart = 2),
                PlannedPost("p1", "acc", "v1", setOf(Platform.TIKTOK), base + day, seriesId = "s", seriesPart = 1),
            )
        assertEquals(listOf("p2"), CalendarPlanner.seriesOrderViolations(series))
    }

    @Test
    fun `posting time prior peaks in the evening`() {
        val best = PostingTimePrior.bestHours(Weekday.WEDNESDAY, 3)
        assertTrue(best.all { it in 17..22 }, "best hours were $best")
        assertTrue(
            PostingTimePrior.score(Weekday.WEDNESDAY, 19) >
                PostingTimePrior.score(Weekday.WEDNESDAY, 3),
        )
        val (day, hour) = PostingTimePrior.bestSlotOfWeek()
        assertTrue(hour in 17..22, "best slot $day $hour")
    }

    @Test
    fun `learned surface blends prior with evidence`() {
        val surface = LearnedPostingSurface(Platform.INSTAGRAM_REELS)
        // No evidence: blended score follows the prior shape.
        assertTrue(
            surface.blendedScore(Weekday.MONDAY, 19) > surface.blendedScore(Weekday.MONDAY, 3),
        )
        // Strong repeated evidence at 07:00 lifts that cell.
        val monday7am =
            zone.toEpochSecond(
                com.rotalex.videostudio.core.engine.publish.core.CivilDateTime(
                    CivilDate(2026, 12, 28),
                    CivilTime(7, 0),
                ),
            )!!
        repeat(30) { week ->
            surface.observe(
                HistoricalPostOutcome(
                    platform = Platform.INSTAGRAM_REELS,
                    publishedEpochSecond = monday7am + week * 7 * 86400L,
                    views = 5000,
                    interactions = 500,
                    followersAtPublish = 1000,
                ),
                zone,
            )
        }
        assertEquals(30, surface.observationCount)
        assertEquals(30, surface.cellCount(Weekday.MONDAY, 7))
        assertTrue(surface.blendedScore(Weekday.MONDAY, 7) >= 0.9)
        assertTrue(surface.underexploredHours(Weekday.MONDAY).isNotEmpty())
    }

    @Test
    fun `slot optimizer respects spacing and occupancy`() {
        val surface = LearnedPostingSurface(Platform.TIKTOK)
        val recommendations =
            SlotOptimizer.recommend(
                surface = surface,
                zone = zone,
                windowStartDate = CivilDate(2026, 12, 28),
                windowEndDate = CivilDate(2027, 1, 3),
                count = 5,
                minSpacingMinutes = 720,
            )
        assertEquals(5, recommendations.size)
        val epochs = recommendations.map { it.epochSecond }
        assertEquals(epochs.sorted(), epochs)
        for ((a, b) in epochs.zipWithNext()) {
            assertTrue(b - a >= 720 * 60L, "spacing violated: ${b - a}")
        }
        assertTrue(recommendations.all { it.rationale.isNotBlank() })
    }
}
