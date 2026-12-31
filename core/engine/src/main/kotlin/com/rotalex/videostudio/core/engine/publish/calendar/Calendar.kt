package com.rotalex.videostudio.core.engine.publish.calendar

import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.CivilDateTime
import com.rotalex.videostudio.core.engine.publish.core.CivilTime
import com.rotalex.videostudio.core.engine.publish.core.EpochWindow
import com.rotalex.videostudio.core.engine.publish.core.GapOverlapPolicy
import com.rotalex.videostudio.core.engine.publish.core.Weekday
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Editorial calendar: recurring slots, blackout windows, conflict detection
 * and cadence planning. Slots are defined in account-local civil time (a
 * creator thinks "19:00 every weekday", not in epoch seconds) and materialised
 * to instants through the zone rules, so DST transitions move the instant but
 * never the wall-clock intent.
 */

enum class RecurrenceFrequency {
    DAILY,
    WEEKLY,
    MONTHLY,
}

/**
 * A recurrence rule in the spirit of RFC 5545, reduced to what an editorial
 * calendar needs: frequency, interval, weekday set for weekly rules, monthly
 * day (with last-day clamping), and an end condition (count or until date).
 */
data class RecurrenceRule(
    val frequency: RecurrenceFrequency,
    val interval: Int = 1,
    val weekdays: Set<Weekday> = emptySet(),
    val monthlyDay: Int? = null,
    val count: Int? = null,
    val until: CivilDate? = null,
) {
    init {
        require(interval >= 1) { "interval must be at least 1" }
        require(count == null || count >= 1) { "count must be positive" }
        require(monthlyDay == null || monthlyDay in 1..31) { "monthlyDay out of range" }
        require(frequency != RecurrenceFrequency.WEEKLY || weekdays.isNotEmpty()) {
            "weekly rules need at least one weekday"
        }
    }

    companion object {
        fun daily(
            interval: Int = 1,
            count: Int? = null,
            until: CivilDate? = null,
        ) = RecurrenceRule(RecurrenceFrequency.DAILY, interval, count = count, until = until)

        fun weekly(
            weekdays: Set<Weekday>,
            interval: Int = 1,
            count: Int? = null,
            until: CivilDate? = null,
        ) = RecurrenceRule(RecurrenceFrequency.WEEKLY, interval, weekdays, count = count, until = until)

        fun weekdays(
            count: Int? = null,
            until: CivilDate? = null,
        ) = weekly(
            setOf(
                Weekday.MONDAY,
                Weekday.TUESDAY,
                Weekday.WEDNESDAY,
                Weekday.THURSDAY,
                Weekday.FRIDAY,
            ),
            count = count,
            until = until,
        )

        fun everyDay(
            count: Int? = null,
            until: CivilDate? = null,
        ) = weekly(Weekday.entries.toSet(), count = count, until = until)

        fun monthly(
            day: Int,
            interval: Int = 1,
            count: Int? = null,
            until: CivilDate? = null,
        ) = RecurrenceRule(
            RecurrenceFrequency.MONTHLY,
            interval,
            monthlyDay = day,
            count = count,
            until = until,
        )

        /**
         * Parses the RRULE subset the factory emits, e.g.
         * "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE,FR;COUNT=12" or
         * "FREQ=MONTHLY;BYMONTHDAY=15;UNTIL=20261231".
         */
        fun parse(text: String): RecurrenceRule? {
            var frequency: RecurrenceFrequency? = null
            var interval = 1
            var weekdays = emptySet<Weekday>()
            var monthlyDay: Int? = null
            var count: Int? = null
            var until: CivilDate? = null
            for (part in text.trim().split(';')) {
                if (part.isBlank()) continue
                val pieces = part.split('=', limit = 2)
                if (pieces.size != 2) return null
                val key = pieces[0].trim().uppercase()
                val value = pieces[1].trim()
                when (key) {
                    "FREQ" ->
                        frequency = runCatching {
                            RecurrenceFrequency.valueOf(value.uppercase())
                        }.getOrNull() ?: return null
                    "INTERVAL" -> interval = value.toIntOrNull() ?: return null
                    "BYDAY" -> {
                        val parsed = value.split(',').map { Weekday.parse(it) }
                        if (parsed.any { it == null }) return null
                        weekdays = parsed.filterNotNull().toSet()
                    }
                    "BYMONTHDAY" -> monthlyDay = value.toIntOrNull() ?: return null
                    "COUNT" -> count = value.toIntOrNull() ?: return null
                    "UNTIL" -> until = parseUntil(value) ?: return null
                    else -> return null
                }
            }
            val freq = frequency ?: return null
            return runCatching {
                RecurrenceRule(freq, interval, weekdays, monthlyDay, count, until)
            }.getOrNull()
        }

        private fun parseUntil(value: String): CivilDate? {
            val digits = value.take(8)
            if (digits.length != 8 || digits.any { !it.isDigit() }) return CivilDate.parse(value)
            return runCatching {
                CivilDate(
                    digits.substring(0, 4).toInt(),
                    digits.substring(4, 6).toInt(),
                    digits.substring(6, 8).toInt(),
                )
            }.getOrNull()
        }
    }

    /** Serialises back to the RRULE subset [parse] accepts. */
    fun toRrule(): String {
        val parts = mutableListOf("FREQ=${frequency.name}")
        if (interval != 1) parts += "INTERVAL=$interval"
        if (weekdays.isNotEmpty()) {
            parts += "BYDAY=" +
                weekdays
                    .sortedBy { it.ordinal }
                    .joinToString(",") { it.name.take(2) }
        }
        if (monthlyDay != null) parts += "BYMONTHDAY=$monthlyDay"
        if (count != null) parts += "COUNT=$count"
        if (until != null) {
            parts += "UNTIL=" + until.year.toString().padStart(4, '0') +
                until.month.toString().padStart(2, '0') +
                until.day.toString().padStart(2, '0')
        }
        return parts.joinToString(";")
    }
}

/** One recurring editorial slot: rule + local time + target platforms. */
data class CalendarSlotRule(
    val id: String,
    val accountId: String,
    val platforms: Set<Platform>,
    val startDate: CivilDate,
    val localTime: CivilTime,
    val rule: RecurrenceRule,
    val exceptions: Set<CivilDate> = emptySet(),
    val label: String = "",
    val enabled: Boolean = true,
) {
    init {
        require(id.isNotBlank()) { "slot rule id must not be blank" }
        require(accountId.isNotBlank()) { "accountId must not be blank" }
        require(platforms.isNotEmpty()) { "a slot must target at least one platform" }
    }

    /**
     * Materialises occurrence dates in [windowStart, windowEnd] (civil dates,
     * inclusive), honouring exceptions and the rule's count/until. Count is
     * measured from the rule start, not from the window, so paging a calendar
     * never resurrects occurrences that already fired.
     */
    fun occurrenceDates(
        windowStart: CivilDate,
        windowEnd: CivilDate,
    ): List<CivilDate> {
        if (!enabled || windowEnd < windowStart) return emptyList()
        val result = mutableListOf<CivilDate>()
        var emitted = 0
        var cursor = startDate
        // Hard iteration cap: a daily rule over a century is a bug, not a plan.
        var guard = 0
        while (guard++ < MAX_OCCURRENCE_SCAN) {
            val candidates = candidatesFrom(cursor)
            if (candidates.isEmpty()) break
            var advanced = false
            for (candidate in candidates) {
                if (candidate < startDate) continue
                if (rule.until != null && candidate > rule.until) return result
                if (candidate > windowEnd && candidate > cursor) {
                    // Beyond the window: still count for COUNT semantics only
                    // when the candidate precedes the window; past it we stop.
                    if (candidate > windowEnd) return result
                }
                emitted++
                if (rule.count != null && emitted > rule.count) return result
                if (candidate in windowStart..windowEnd && candidate !in exceptions) {
                    result += candidate
                }
                advanced = true
            }
            if (!advanced) break
            cursor = nextCursor(cursor)
            if (cursor > windowEnd && rule.count == null) break
            if (rule.until != null && cursor > rule.until && candidates.all { it > rule.until }) break
        }
        return result.distinct().sorted()
    }

    /** Candidate dates generated from the period containing [cursor]. */
    private fun candidatesFrom(cursor: CivilDate): List<CivilDate> =
        when (rule.frequency) {
            RecurrenceFrequency.DAILY -> listOf(cursor)
            RecurrenceFrequency.WEEKLY -> {
                val monday = cursor.startOfWeek()
                rule.weekdays.sortedBy { it.ordinal }.map { monday.plusDays(it.ordinal.toLong()) }
            }
            RecurrenceFrequency.MONTHLY -> {
                val day = minOf(rule.monthlyDay ?: startDate.day, CivilDate.daysInMonth(cursor.year, cursor.month))
                listOf(CivilDate(cursor.year, cursor.month, day))
            }
        }

    private fun nextCursor(cursor: CivilDate): CivilDate =
        when (rule.frequency) {
            RecurrenceFrequency.DAILY -> cursor.plusDays(rule.interval.toLong())
            RecurrenceFrequency.WEEKLY -> cursor.startOfWeek().plusWeeks(rule.interval.toLong())
            RecurrenceFrequency.MONTHLY -> cursor.startOfMonth().plusMonths(rule.interval.toLong())
        }

    /** Occurrences as instants in [zone] within an instant window. */
    fun occurrences(
        window: EpochWindow,
        zone: ZoneRules,
        policy: GapOverlapPolicy = GapOverlapPolicy.SHIFT_FORWARD_EARLIER,
    ): List<SlotOccurrence> {
        val firstDate = zone.toCivil(window.startEpochSecond).date.plusDays(-1)
        val lastDate = zone.toCivil(window.endEpochSecond).date.plusDays(1)
        return occurrenceDates(firstDate, lastDate)
            .mapNotNull { date ->
                val civil = CivilDateTime(date, localTime)
                val epoch = zone.toEpochSecond(civil, policy) ?: return@mapNotNull null
                if (epoch !in window.startEpochSecond until window.endEpochSecond) {
                    null
                } else {
                    SlotOccurrence(
                        ruleId = id,
                        accountId = accountId,
                        platforms = platforms,
                        civil = civil,
                        epochSecond = epoch,
                        label = label,
                    )
                }
            }.sortedBy { it.epochSecond }
    }

    companion object {
        const val MAX_OCCURRENCE_SCAN: Int = 20000
    }
}

/** One concrete slot instance ready to receive a video. */
data class SlotOccurrence(
    val ruleId: String,
    val accountId: String,
    val platforms: Set<Platform>,
    val civil: CivilDateTime,
    val epochSecond: Long,
    val label: String = "",
) {
    val key: String get() = "$ruleId@${civil.date}T${civil.time}"
}

/** A period where nothing may publish (holidays, crises, account pauses). */
data class BlackoutWindow(
    val id: String,
    val accountId: String?,
    val platforms: Set<Platform>,
    val window: EpochWindow,
    val reason: String,
) {
    init {
        require(reason.isNotBlank()) { "a blackout needs a stated reason" }
    }

    fun appliesTo(
        accountId: String,
        platform: Platform,
        epochSecond: Long,
    ): Boolean =
        (this.accountId == null || this.accountId == accountId) &&
            (platforms.isEmpty() || platform in platforms) &&
            window.contains(epochSecond)
}

enum class ConflictKind {
    SAME_PLATFORM_TOO_CLOSE,
    BLACKOUT,
    DUPLICATE_SLOT,
    DAILY_CAP_EXCEEDED,
    WEEKLY_CAP_EXCEEDED,
}

data class CalendarConflict(
    val kind: ConflictKind,
    val platform: Platform?,
    val epochSecond: Long,
    val message: String,
    val involvedKeys: List<String>,
)

/** Cadence limits that keep an account from flooding or starving a platform. */
data class CadencePolicy(
    val minGapMinutesSamePlatform: Int = 120,
    val maxPostsPerDayPerPlatform: Int = 3,
    val maxPostsPerWeekPerPlatform: Int = 21,
    val maxPostsPerDayAllPlatforms: Int = 9,
) {
    init {
        require(minGapMinutesSamePlatform >= 0) { "min gap must not be negative" }
        require(maxPostsPerDayPerPlatform >= 1) { "daily cap must be positive" }
        require(maxPostsPerWeekPerPlatform >= 1) { "weekly cap must be positive" }
        require(maxPostsPerDayAllPlatforms >= 1) { "daily total cap must be positive" }
    }
}

/** A planned post placed on the calendar (before it becomes a publish job). */
data class PlannedPost(
    val id: String,
    val accountId: String,
    val videoId: String,
    val platforms: Set<Platform>,
    val epochSecond: Long,
    val slotKey: String? = null,
    val topic: String = "",
    val seriesId: String? = null,
    val seriesPart: Int? = null,
)

object ConflictDetector {
    /**
     * Finds every cadence/blackout violation in a plan. Deterministic order:
     * by instant, then kind, so reports diff cleanly between runs.
     */
    fun detect(
        posts: List<PlannedPost>,
        blackouts: List<BlackoutWindow>,
        policy: CadencePolicy,
        zone: ZoneRules,
    ): List<CalendarConflict> {
        val conflicts = mutableListOf<CalendarConflict>()
        val sorted = posts.sortedBy { it.epochSecond }

        for (post in sorted) {
            for (platform in post.platforms) {
                for (blackout in blackouts) {
                    if (blackout.appliesTo(post.accountId, platform, post.epochSecond)) {
                        conflicts +=
                            CalendarConflict(
                                kind = ConflictKind.BLACKOUT,
                                platform = platform,
                                epochSecond = post.epochSecond,
                                message = "post ${post.id} falls in blackout '${blackout.reason}'",
                                involvedKeys = listOf(post.id, blackout.id),
                            )
                    }
                }
            }
        }

        // Duplicate slot assignments.
        sorted
            .filter { it.slotKey != null }
            .groupBy { it.slotKey }
            .values
            .filter { it.size > 1 }
            .forEach { group ->
                conflicts +=
                    CalendarConflict(
                        kind = ConflictKind.DUPLICATE_SLOT,
                        platform = null,
                        epochSecond = group.first().epochSecond,
                        message = "slot ${group.first().slotKey} has ${group.size} posts",
                        involvedKeys = group.map { it.id },
                    )
            }

        // Same-platform spacing.
        val byPlatform = mutableMapOf<Platform, MutableList<PlannedPost>>()
        for (post in sorted) {
            for (platform in post.platforms) {
                byPlatform.getOrPut(platform) { mutableListOf() } += post
            }
        }
        for ((platform, platformPosts) in byPlatform) {
            for ((previous, next) in platformPosts.zipWithNext()) {
                val gapMinutes = (next.epochSecond - previous.epochSecond) / 60
                if (gapMinutes < policy.minGapMinutesSamePlatform) {
                    conflicts +=
                        CalendarConflict(
                            kind = ConflictKind.SAME_PLATFORM_TOO_CLOSE,
                            platform = platform,
                            epochSecond = next.epochSecond,
                            message =
                                "$platform posts ${previous.id} and ${next.id} are " +
                                    "${gapMinutes}m apart (minimum ${policy.minGapMinutesSamePlatform}m)",
                            involvedKeys = listOf(previous.id, next.id),
                        )
                }
            }
            // Daily and weekly caps per platform, in account-local civil time.
            val byDay = platformPosts.groupBy { zone.toCivil(it.epochSecond).date }
            for ((date, dayPosts) in byDay) {
                if (dayPosts.size > policy.maxPostsPerDayPerPlatform) {
                    conflicts +=
                        CalendarConflict(
                            kind = ConflictKind.DAILY_CAP_EXCEEDED,
                            platform = platform,
                            epochSecond = dayPosts.first().epochSecond,
                            message =
                                "$platform has ${dayPosts.size} posts on $date " +
                                    "(cap ${policy.maxPostsPerDayPerPlatform})",
                            involvedKeys = dayPosts.map { it.id },
                        )
                }
            }
            val byWeek = platformPosts.groupBy { zone.toCivil(it.epochSecond).date.isoWeek() }
            for ((week, weekPosts) in byWeek) {
                if (weekPosts.size > policy.maxPostsPerWeekPerPlatform) {
                    conflicts +=
                        CalendarConflict(
                            kind = ConflictKind.WEEKLY_CAP_EXCEEDED,
                            platform = platform,
                            epochSecond = weekPosts.first().epochSecond,
                            message =
                                "$platform has ${weekPosts.size} posts in $week " +
                                    "(cap ${policy.maxPostsPerWeekPerPlatform})",
                            involvedKeys = weekPosts.map { it.id },
                        )
                }
            }
        }

        // Total daily cap across platforms (per account).
        val byAccountDay = sorted.groupBy { it.accountId to zone.toCivil(it.epochSecond).date }
        for ((key, dayPosts) in byAccountDay) {
            if (dayPosts.size > policy.maxPostsPerDayAllPlatforms) {
                conflicts +=
                    CalendarConflict(
                        kind = ConflictKind.DAILY_CAP_EXCEEDED,
                        platform = null,
                        epochSecond = dayPosts.first().epochSecond,
                        message =
                            "account ${key.first} has ${dayPosts.size} posts on ${key.second} " +
                                "(cap ${policy.maxPostsPerDayAllPlatforms})",
                        involvedKeys = dayPosts.map { it.id },
                    )
            }
        }

        return conflicts.sortedWith(
            compareBy<CalendarConflict> { it.epochSecond }
                .thenBy { it.kind.ordinal }
                .thenBy { it.message },
        )
    }
}

/** Result of trying to place a queue of videos into upcoming slots. */
data class PlacementResult(
    val placed: List<PlannedPost>,
    val unplacedVideoIds: List<String>,
    val skippedSlots: List<SlotOccurrence>,
)

object CalendarPlanner {
    /**
     * Greedy deterministic placement: videos in queue order take the earliest
     * free slot whose platforms intersect the video's targets, skipping
     * blackouts and slots that would break the cadence policy against posts
     * already placed (existing plan included).
     */
    fun place(
        videoIdsInOrder: List<String>,
        targetPlatforms: Map<String, Set<Platform>>,
        slots: List<SlotOccurrence>,
        existing: List<PlannedPost>,
        blackouts: List<BlackoutWindow>,
        policy: CadencePolicy,
        zone: ZoneRules,
        accountId: String,
    ): PlacementResult {
        val placed = mutableListOf<PlannedPost>()
        val skipped = mutableListOf<SlotOccurrence>()
        val usedSlotKeys = existing.mapNotNull { it.slotKey }.toMutableSet()
        val queue = ArrayDeque(videoIdsInOrder)
        for (slot in slots.sortedBy { it.epochSecond }) {
            if (queue.isEmpty()) break
            if (slot.key in usedSlotKeys) {
                skipped += slot
                continue
            }
            val videoId = queue.first()
            val targets = targetPlatforms[videoId].orEmpty()
            val platforms = slot.platforms intersect targets
            if (platforms.isEmpty()) {
                skipped += slot
                continue
            }
            val candidate =
                PlannedPost(
                    id = "plan-$videoId-${slot.key}",
                    accountId = accountId,
                    videoId = videoId,
                    platforms = platforms,
                    epochSecond = slot.epochSecond,
                    slotKey = slot.key,
                )
            val conflicts = ConflictDetector.detect(existing + placed + candidate, blackouts, policy, zone)
            val candidateConflicts = conflicts.filter { candidate.id in it.involvedKeys }
            if (candidateConflicts.isNotEmpty()) {
                skipped += slot
                continue
            }
            placed += candidate
            usedSlotKeys += slot.key
            queue.removeFirst()
        }
        return PlacementResult(placed, queue.toList(), skipped)
    }

    /**
     * Shifts every post at or after [fromEpochSecond] by [shiftSeconds],
     * preserving relative spacing (the "pause the calendar for a week" move).
     * Posts before the cut are untouched.
     */
    fun shiftFrom(
        posts: List<PlannedPost>,
        fromEpochSecond: Long,
        shiftSeconds: Long,
    ): List<PlannedPost> =
        posts.map { post ->
            if (post.epochSecond >= fromEpochSecond) {
                post.copy(epochSecond = post.epochSecond + shiftSeconds, slotKey = null)
            } else {
                post
            }
        }

    /** Next free slot at or after [afterEpochSecond] honouring blackouts. */
    fun nextFreeSlot(
        slots: List<SlotOccurrence>,
        afterEpochSecond: Long,
        occupiedKeys: Set<String>,
        blackouts: List<BlackoutWindow>,
        accountId: String,
    ): SlotOccurrence? =
        slots
            .filter { it.epochSecond >= afterEpochSecond && it.key !in occupiedKeys }
            .sortedBy { it.epochSecond }
            .firstOrNull { slot ->
                slot.platforms.none { platform ->
                    blackouts.any { it.appliesTo(accountId, platform, slot.epochSecond) }
                }
            }

    /** Gaps in a plan: civil dates in the window with no post for [platform]. */
    fun emptyDates(
        posts: List<PlannedPost>,
        platform: Platform,
        windowStart: CivilDate,
        windowEnd: CivilDate,
        zone: ZoneRules,
    ): List<CivilDate> {
        val covered =
            posts
                .filter { platform in it.platforms }
                .map { zone.toCivil(it.epochSecond).date }
                .toSet()
        val result = mutableListOf<CivilDate>()
        var cursor = windowStart
        while (cursor <= windowEnd) {
            if (cursor !in covered) result += cursor
            cursor = cursor.plusDays(1)
        }
        return result
    }

    /** Longest run of consecutive days with at least one post (streak). */
    fun longestStreakDays(
        posts: List<PlannedPost>,
        zone: ZoneRules,
    ): Int {
        val dates = posts.map { zone.toCivil(it.epochSecond).date }.distinct().sorted()
        if (dates.isEmpty()) return 0
        var best = 1
        var current = 1
        for ((previous, next) in dates.zipWithNext()) {
            current = if (previous.daysUntil(next) == 1L) current + 1 else 1
            if (current > best) best = current
        }
        return best
    }

    /** Series parts must publish in order; returns out-of-order part ids. */
    fun seriesOrderViolations(posts: List<PlannedPost>): List<String> {
        val violations = mutableListOf<String>()
        val bySeries =
            posts
                .filter { it.seriesId != null && it.seriesPart != null }
                .groupBy { it.seriesId }
        for ((_, parts) in bySeries) {
            val byPart = parts.sortedBy { it.seriesPart }
            for ((previous, next) in byPart.zipWithNext()) {
                if (next.epochSecond <= previous.epochSecond) violations += next.id
            }
        }
        return violations
    }
}
