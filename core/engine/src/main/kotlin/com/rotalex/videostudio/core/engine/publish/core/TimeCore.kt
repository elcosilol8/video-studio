package com.rotalex.videostudio.core.engine.publish.core

import kotlin.math.abs

/**
 * Deterministic civil-time core for the publish package.
 *
 * The factory schedules posts in the account's local civil time but stores and
 * compares instants as epoch seconds. This file is the only place that converts
 * between the two, so every calendar, retry and analytics rule above it stays a
 * pure function of explicit parameters: no wall clock is ever read here.
 *
 * The intended production binding is kotlinx-datetime behind [CivilClock]
 * (see the adapters package and docs/numero-95.md); this dependency-free
 * implementation is the tested fallback and the reference semantics.
 */

/** Days of the week, Monday first, matching ISO-8601 numbering minus one. */
enum class Weekday {
    MONDAY,
    TUESDAY,
    WEDNESDAY,
    THURSDAY,
    FRIDAY,
    SATURDAY,
    SUNDAY,
    ;

    /** ISO-8601 day number: Monday is 1, Sunday is 7. */
    val isoNumber: Int get() = ordinal + 1

    val isWeekend: Boolean get() = this == SATURDAY || this == SUNDAY

    fun plus(days: Int): Weekday = entries[Math.floorMod(ordinal + days, 7)]

    companion object {
        fun fromIso(number: Int): Weekday {
            require(number in 1..7) { "ISO weekday out of range: $number" }
            return entries[number - 1]
        }

        /** Parses "MO", "MON", "MONDAY" and the Spanish equivalents, any case. */
        fun parse(text: String): Weekday? =
            when (text.trim().uppercase()) {
                "MO", "MON", "MONDAY", "LU", "LUN", "LUNES" -> MONDAY
                "TU", "TUE", "TUESDAY", "MA", "MAR", "MARTES" -> TUESDAY
                "WE", "WED", "WEDNESDAY", "MI", "MIE", "MIERCOLES", "MIÉRCOLES" -> WEDNESDAY
                "TH", "THU", "THURSDAY", "JU", "JUE", "JUEVES" -> THURSDAY
                "FR", "FRI", "FRIDAY", "VI", "VIE", "VIERNES" -> FRIDAY
                "SA", "SAT", "SATURDAY", "SAB", "SÁBADO", "SABADO" -> SATURDAY
                "SU", "SUN", "SUNDAY", "DO", "DOM", "DOMINGO" -> SUNDAY
                else -> null
            }
    }
}

/** A calendar date in the proleptic Gregorian calendar. */
data class CivilDate(
    val year: Int,
    val month: Int,
    val day: Int,
) : Comparable<CivilDate> {
    init {
        require(month in 1..12) { "month out of range: $month" }
        require(day in 1..daysInMonth(year, month)) { "day out of range: $year-$month-$day" }
    }

    /** Days since 1970-01-01 (which is day 0, a Thursday). */
    val epochDay: Long get() = daysFromCivil(year, month, day)

    val weekday: Weekday get() = Weekday.entries[Math.floorMod(epochDay + 3, 7).toInt()]

    val dayOfYear: Int get() = (epochDay - daysFromCivil(year, 1, 1) + 1).toInt()

    val isLeapYear: Boolean get() = isLeap(year)

    fun plusDays(days: Long): CivilDate = fromEpochDay(epochDay + days)

    fun plusWeeks(weeks: Long): CivilDate = plusDays(weeks * 7)

    /** Month arithmetic clamps the day: Jan 31 plus one month is Feb 28/29. */
    fun plusMonths(months: Long): CivilDate {
        val total = (year.toLong() * 12 + (month - 1)) + months
        val newYear = Math.floorDiv(total, 12).toInt()
        val newMonth = Math.floorMod(total, 12).toInt() + 1
        val newDay = minOf(day, daysInMonth(newYear, newMonth))
        return CivilDate(newYear, newMonth, newDay)
    }

    fun plusYears(years: Long): CivilDate = plusMonths(years * 12)

    fun daysUntil(other: CivilDate): Long = other.epochDay - epochDay

    /** Monday of the ISO week containing this date. */
    fun startOfWeek(): CivilDate = plusDays(-weekday.ordinal.toLong())

    fun endOfWeek(): CivilDate = startOfWeek().plusDays(6)

    fun startOfMonth(): CivilDate = CivilDate(year, month, 1)

    fun endOfMonth(): CivilDate = CivilDate(year, month, daysInMonth(year, month))

    /** ISO week-based year and week number, e.g. 2026-W01. */
    fun isoWeek(): IsoWeek {
        val thursday = plusDays((Weekday.THURSDAY.ordinal - weekday.ordinal).toLong())
        val weekYear = thursday.year
        val firstThursday =
            CivilDate(weekYear, 1, 4)
                .plusDays((Weekday.THURSDAY.ordinal - CivilDate(weekYear, 1, 4).weekday.ordinal).toLong())
        val week = ((thursday.epochDay - firstThursday.epochDay) / 7 + 1).toInt()
        return IsoWeek(weekYear, week)
    }

    override fun compareTo(other: CivilDate): Int = epochDay.compareTo(other.epochDay)

    override fun toString(): String =
        "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    companion object {
        fun isLeap(year: Int): Boolean = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)

        fun daysInMonth(
            year: Int,
            month: Int,
        ): Int =
            when (month) {
                1, 3, 5, 7, 8, 10, 12 -> 31
                4, 6, 9, 11 -> 30
                2 -> if (isLeap(year)) 29 else 28
                else -> throw IllegalArgumentException("month out of range: $month")
            }

        fun daysInYear(year: Int): Int = if (isLeap(year)) 366 else 365

        /** Howard Hinnant's days_from_civil; exact for all Int years. */
        fun daysFromCivil(
            yearIn: Int,
            month: Int,
            day: Int,
        ): Long {
            var y = yearIn.toLong()
            if (month <= 2) y -= 1
            val era = Math.floorDiv(y, 400)
            val yoe = y - era * 400
            val mp = Math.floorMod(month + 9L, 12)
            val doy = (153 * mp + 2) / 5 + day - 1
            val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
            return era * 146097 + doe - 719468
        }

        fun fromEpochDay(epochDay: Long): CivilDate {
            val z = epochDay + 719468
            val era = Math.floorDiv(z, 146097)
            val doe = z - era * 146097
            val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
            val y = yoe + era * 400
            val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
            val mp = (5 * doy + 2) / 153
            val day = (doy - (153 * mp + 2) / 5 + 1).toInt()
            val month = (if (mp < 10) mp + 3 else mp - 9).toInt()
            val year = (if (month <= 2) y + 1 else y).toInt()
            return CivilDate(year, month, day)
        }

        /** Strict ISO parser: exactly YYYY-MM-DD, no silent repairs. */
        fun parse(text: String): CivilDate? {
            val parts = text.trim().split('-')
            if (parts.size != 3) return null
            val y = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val d = parts[2].toIntOrNull() ?: return null
            if (parts[0].length != 4 || parts[1].length != 2 || parts[2].length != 2) return null
            return runCatching { CivilDate(y, m, d) }.getOrNull()
        }
    }
}

data class IsoWeek(
    val weekYear: Int,
    val week: Int,
) : Comparable<IsoWeek> {
    override fun compareTo(other: IsoWeek): Int = compareValuesBy(this, other, { it.weekYear }, { it.week })

    override fun toString(): String = "$weekYear-W${week.toString().padStart(2, '0')}"
}

/** A wall-clock time of day, second precision (scheduling never needs finer). */
data class CivilTime(
    val hour: Int,
    val minute: Int,
    val second: Int = 0,
) : Comparable<CivilTime> {
    init {
        require(hour in 0..23) { "hour out of range: $hour" }
        require(minute in 0..59) { "minute out of range: $minute" }
        require(second in 0..59) { "second out of range: $second" }
    }

    val secondOfDay: Int get() = hour * 3600 + minute * 60 + second
    val minuteOfDay: Int get() = hour * 60 + minute

    fun plusSeconds(seconds: Long): CivilTime = fromSecondOfDay(Math.floorMod(secondOfDay + seconds, 86400L).toInt())

    fun plusMinutes(minutes: Long): CivilTime = plusSeconds(minutes * 60)

    /** Signed minutes from this time to [other] on the same day. */
    fun minutesUntil(other: CivilTime): Int = other.minuteOfDay - minuteOfDay

    override fun compareTo(other: CivilTime): Int = secondOfDay.compareTo(other.secondOfDay)

    override fun toString(): String =
        "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}:${second.toString().padStart(2, '0')}"

    fun toShortString(): String = "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

    companion object {
        val MIDNIGHT = CivilTime(0, 0)

        fun fromSecondOfDay(secondOfDay: Int): CivilTime {
            require(secondOfDay in 0 until 86400) { "secondOfDay out of range: $secondOfDay" }
            return CivilTime(secondOfDay / 3600, (secondOfDay % 3600) / 60, secondOfDay % 60)
        }

        fun fromMinuteOfDay(minuteOfDay: Int): CivilTime {
            require(minuteOfDay in 0 until 1440) { "minuteOfDay out of range: $minuteOfDay" }
            return CivilTime(minuteOfDay / 60, minuteOfDay % 60)
        }

        /** Accepts HH:MM and HH:MM:SS, strict ranges. */
        fun parse(text: String): CivilTime? {
            val parts = text.trim().split(':')
            if (parts.size !in 2..3) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            val s = if (parts.size == 3) parts[2].toIntOrNull() ?: return null else 0
            return runCatching { CivilTime(h, m, s) }.getOrNull()
        }
    }
}

/** A civil date-time: meaningful only together with a zone. */
data class CivilDateTime(
    val date: CivilDate,
    val time: CivilTime,
) : Comparable<CivilDateTime> {
    val weekday: Weekday get() = date.weekday

    fun plusSeconds(seconds: Long): CivilDateTime {
        val total = date.epochDay * 86400 + time.secondOfDay + seconds
        return CivilDateTime(
            CivilDate.fromEpochDay(Math.floorDiv(total, 86400)),
            CivilTime.fromSecondOfDay(Math.floorMod(total, 86400).toInt()),
        )
    }

    fun plusMinutes(minutes: Long): CivilDateTime = plusSeconds(minutes * 60)

    fun plusHours(hours: Long): CivilDateTime = plusSeconds(hours * 3600)

    fun plusDays(days: Long): CivilDateTime = copy(date = date.plusDays(days))

    fun withTime(newTime: CivilTime): CivilDateTime = copy(time = newTime)

    override fun compareTo(other: CivilDateTime): Int = compareValuesBy(this, other, { it.date }, { it.time })

    override fun toString(): String = "${date}T$time"

    companion object {
        fun parse(text: String): CivilDateTime? {
            val trimmed = text.trim()
            val sep = trimmed.indexOf('T').takeIf { it >= 0 } ?: trimmed.indexOf(' ')
            if (sep < 0) return null
            val date = CivilDate.parse(trimmed.substring(0, sep)) ?: return null
            val time = CivilTime.parse(trimmed.substring(sep + 1)) ?: return null
            return CivilDateTime(date, time)
        }
    }
}

/**
 * One offset change in a zone: from [fromEpochSecond] (inclusive) the zone uses
 * [offsetSeconds] east of UTC. Zones are supplied as data (from the platform tz
 * database through the adapter) instead of being baked in, so tests can pin
 * exact DST behaviour and the factory can refresh rules without a code change.
 */
data class ZoneTransition(
    val fromEpochSecond: Long,
    val offsetSeconds: Int,
    val abbreviation: String = "",
)

/** How to resolve a civil time that does not exist or exists twice. */
enum class GapOverlapPolicy {
    /** Gap: shift forward by the gap length. Overlap: take the earlier offset. */
    SHIFT_FORWARD_EARLIER,

    /** Gap: shift backward by the gap length. Overlap: take the later offset. */
    SHIFT_BACKWARD_LATER,

    /** Refuse to guess; the caller must surface the ambiguity to the user. */
    REJECT,
}

sealed interface CivilResolution {
    data class Exact(
        val epochSecond: Long,
        val offsetSeconds: Int,
    ) : CivilResolution

    data class GapShifted(
        val epochSecond: Long,
        val offsetSeconds: Int,
        val gapSeconds: Long,
    ) : CivilResolution

    data class OverlapChosen(
        val epochSecond: Long,
        val offsetSeconds: Int,
        val otherEpochSecond: Long,
    ) : CivilResolution

    data class Rejected(
        val reason: String,
    ) : CivilResolution
}

/**
 * A time zone as an ordered list of transitions plus the offset in force before
 * the first one. Fixed-offset zones are the degenerate single-offset case.
 */
data class ZoneRules(
    val id: String,
    val initialOffsetSeconds: Int,
    val transitions: List<ZoneTransition> = emptyList(),
) {
    init {
        require(id.isNotBlank()) { "zone id must not be blank" }
        require(initialOffsetSeconds in -64800..64800) { "offset out of range: $initialOffsetSeconds" }
        require(transitions.zipWithNext().all { (a, b) -> a.fromEpochSecond < b.fromEpochSecond }) {
            "transitions must be strictly increasing"
        }
        require(transitions.all { it.offsetSeconds in -64800..64800 }) { "transition offset out of range" }
    }

    val isFixedOffset: Boolean get() = transitions.isEmpty()

    fun offsetAt(epochSecond: Long): Int {
        var offset = initialOffsetSeconds
        for (transition in transitions) {
            if (epochSecond >= transition.fromEpochSecond) offset = transition.offsetSeconds else break
        }
        return offset
    }

    fun toCivil(epochSecond: Long): CivilDateTime {
        val local = epochSecond + offsetAt(epochSecond)
        return CivilDateTime(
            CivilDate.fromEpochDay(Math.floorDiv(local, 86400)),
            CivilTime.fromSecondOfDay(Math.floorMod(local, 86400).toInt()),
        )
    }

    /**
     * Converts civil time to an instant, detecting DST gaps and overlaps by
     * trying every offset this zone ever uses and keeping the candidates that
     * round-trip. Zero candidates is a gap, two is an overlap.
     */
    fun resolve(
        civil: CivilDateTime,
        policy: GapOverlapPolicy = GapOverlapPolicy.SHIFT_FORWARD_EARLIER,
    ): CivilResolution {
        val naive = civil.date.epochDay * 86400 + civil.time.secondOfDay
        val offsets = (listOf(initialOffsetSeconds) + transitions.map { it.offsetSeconds }).distinct()
        val candidates =
            offsets
                .map { offset -> (naive - offset) to offset }
                .filter { (epoch, offset) -> offsetAt(epoch) == offset }
                .sortedBy { it.first }
        return when (candidates.size) {
            1 -> CivilResolution.Exact(candidates[0].first, candidates[0].second)
            0 -> resolveGap(civil, naive, policy)
            else -> resolveOverlap(candidates, policy)
        }
    }

    private fun resolveGap(
        civil: CivilDateTime,
        naive: Long,
        policy: GapOverlapPolicy,
    ): CivilResolution {
        // Find the transition whose skipped interval contains the naive time.
        var previousOffset = initialOffsetSeconds
        for (transition in transitions) {
            val gapStartNaive = transition.fromEpochSecond + previousOffset
            val gapEndNaive = transition.fromEpochSecond + transition.offsetSeconds
            if (transition.offsetSeconds > previousOffset && naive in gapStartNaive until gapEndNaive) {
                val gap = (transition.offsetSeconds - previousOffset).toLong()
                return when (policy) {
                    GapOverlapPolicy.SHIFT_FORWARD_EARLIER ->
                        CivilResolution.GapShifted(
                            epochSecond = naive + gap - transition.offsetSeconds,
                            offsetSeconds = transition.offsetSeconds,
                            gapSeconds = gap,
                        )
                    GapOverlapPolicy.SHIFT_BACKWARD_LATER ->
                        CivilResolution.GapShifted(
                            epochSecond = naive - gap - previousOffset,
                            offsetSeconds = previousOffset,
                            gapSeconds = gap,
                        )
                    GapOverlapPolicy.REJECT ->
                        CivilResolution.Rejected(
                            "$civil does not exist in $id (clock jumps forward ${gap}s)",
                        )
                }
            }
            previousOffset = transition.offsetSeconds
        }
        return CivilResolution.Rejected("$civil cannot be resolved in $id")
    }

    private fun resolveOverlap(
        candidates: List<Pair<Long, Int>>,
        policy: GapOverlapPolicy,
    ): CivilResolution =
        when (policy) {
            GapOverlapPolicy.SHIFT_FORWARD_EARLIER ->
                CivilResolution.OverlapChosen(
                    candidates.first().first,
                    candidates.first().second,
                    candidates.last().first,
                )
            GapOverlapPolicy.SHIFT_BACKWARD_LATER ->
                CivilResolution.OverlapChosen(
                    candidates.last().first,
                    candidates.last().second,
                    candidates.first().first,
                )
            GapOverlapPolicy.REJECT ->
                CivilResolution.Rejected(
                    "civil time occurs twice in $id (${candidates.size} candidates)",
                )
        }

    /** Epoch second for a civil time, or null when [policy] rejects it. */
    fun toEpochSecond(
        civil: CivilDateTime,
        policy: GapOverlapPolicy = GapOverlapPolicy.SHIFT_FORWARD_EARLIER,
    ): Long? =
        when (val resolution = resolve(civil, policy)) {
            is CivilResolution.Exact -> resolution.epochSecond
            is CivilResolution.GapShifted -> resolution.epochSecond
            is CivilResolution.OverlapChosen -> resolution.epochSecond
            is CivilResolution.Rejected -> null
        }

    /** Start of the civil day containing [epochSecond], as an instant. */
    fun startOfDayEpoch(epochSecond: Long): Long {
        val date = toCivil(epochSecond).date
        return toEpochSecond(CivilDateTime(date, CivilTime.MIDNIGHT)) ?: epochSecond
    }

    /** Length of the civil day containing [epochSecond]: 23h, 24h or 25h on DST days. */
    fun dayLengthSeconds(epochSecond: Long): Long {
        val date = toCivil(epochSecond).date
        val start = toEpochSecond(CivilDateTime(date, CivilTime.MIDNIGHT)) ?: return 86400
        val next = toEpochSecond(CivilDateTime(date.plusDays(1), CivilTime.MIDNIGHT)) ?: return 86400
        return next - start
    }

    companion object {
        fun fixed(
            id: String,
            offsetSeconds: Int,
        ): ZoneRules = ZoneRules(id, offsetSeconds)

        val UTC: ZoneRules = fixed("UTC", 0)

        /** Argentina has observed UTC-3 year-round since 2009. */
        val BUENOS_AIRES: ZoneRules = fixed("America/Argentina/Buenos_Aires", -3 * 3600)

        /** Parses "+05:30", "-03:00", "UTC", "Z" into fixed-offset rules. */
        fun parseFixedOffset(text: String): ZoneRules? {
            val trimmed = text.trim().uppercase()
            if (trimmed == "UTC" || trimmed == "Z" || trimmed == "GMT") return UTC
            val match = Regex("""([+-])(\d{2}):?(\d{2})""").matchEntire(trimmed) ?: return null
            val sign = if (match.groupValues[1] == "-") -1 else 1
            val hours = match.groupValues[2].toInt()
            val minutes = match.groupValues[3].toInt()
            if (hours > 14 || minutes > 59) return null
            return fixed(trimmed, sign * (hours * 3600 + minutes * 60))
        }
    }
}

/** Formats an offset as +HH:MM / -HH:MM. */
fun formatOffset(offsetSeconds: Int): String {
    val sign = if (offsetSeconds < 0) "-" else "+"
    val total = abs(offsetSeconds)
    val hours = (total / 3600).toString().padStart(2, '0')
    val minutes = ((total % 3600) / 60).toString().padStart(2, '0')
    return "$sign$hours:$minutes"
}

/** ISO-8601 instant rendering, e.g. 2026-12-30T07:00:00-03:00. */
fun formatIsoInstant(
    epochSecond: Long,
    zone: ZoneRules,
): String {
    val civil = zone.toCivil(epochSecond)
    return "$civil${formatOffset(zone.offsetAt(epochSecond))}"
}

/** UTC rendering with the Z suffix, used in payloads and audit logs. */
fun formatIsoUtc(epochSecond: Long): String = "${ZoneRules.UTC.toCivil(epochSecond)}Z"

/**
 * Parses ISO-8601 instants: YYYY-MM-DDTHH:MM[:SS] with Z or ±HH:MM offset.
 * A missing offset is rejected rather than guessed, because a scheduled post
 * silently interpreted in the wrong zone publishes hours off.
 */
fun parseIsoInstant(text: String): Long? {
    val trimmed = text.trim()
    val offsetSeconds: Int
    val civilPart: String
    when {
        trimmed.endsWith("Z") || trimmed.endsWith("z") -> {
            offsetSeconds = 0
            civilPart = trimmed.dropLast(1)
        }
        else -> {
            val match = Regex("""^(.*)([+-]\d{2}:?\d{2})$""").matchEntire(trimmed) ?: return null
            civilPart = match.groupValues[1]
            offsetSeconds = ZoneRules.parseFixedOffset(match.groupValues[2])?.initialOffsetSeconds ?: return null
        }
    }
    val civil = CivilDateTime.parse(civilPart) ?: return null
    return civil.date.epochDay * 86400 + civil.time.secondOfDay - offsetSeconds
}

/** Human duration for reports: 45s, 12m, 3h05m, 2d4h. */
fun formatDurationSeconds(totalSeconds: Long): String {
    val sign = if (totalSeconds < 0) "-" else ""
    val total = abs(totalSeconds)
    return when {
        total < 60 -> "$sign${total}s"
        total < 3600 -> "$sign${total / 60}m${(total % 60).toString().padStart(2, '0')}s"
        total < 86400 -> "$sign${total / 3600}h${((total % 3600) / 60).toString().padStart(2, '0')}m"
        else -> "$sign${total / 86400}d${((total % 86400) / 3600)}h"
    }
}

/** A half-open interval of instants [startEpochSecond, endEpochSecond). */
data class EpochWindow(
    val startEpochSecond: Long,
    val endEpochSecond: Long,
) {
    init {
        require(endEpochSecond >= startEpochSecond) { "window end before start" }
    }

    val lengthSeconds: Long get() = endEpochSecond - startEpochSecond
    val isEmpty: Boolean get() = lengthSeconds == 0L

    fun contains(epochSecond: Long): Boolean = epochSecond in startEpochSecond until endEpochSecond

    fun overlaps(other: EpochWindow): Boolean = startEpochSecond < other.endEpochSecond && other.startEpochSecond < endEpochSecond

    fun intersection(other: EpochWindow): EpochWindow? {
        val start = maxOf(startEpochSecond, other.startEpochSecond)
        val end = minOf(endEpochSecond, other.endEpochSecond)
        return if (end > start) EpochWindow(start, end) else null
    }

    fun shift(seconds: Long): EpochWindow = EpochWindow(startEpochSecond + seconds, endEpochSecond + seconds)

    fun expand(seconds: Long): EpochWindow = EpochWindow(startEpochSecond - seconds, endEpochSecond + seconds)

    /** Splits into consecutive buckets of [bucketSeconds]; the last may be short. */
    fun buckets(bucketSeconds: Long): List<EpochWindow> {
        require(bucketSeconds > 0) { "bucketSeconds must be positive" }
        val result = mutableListOf<EpochWindow>()
        var cursor = startEpochSecond
        while (cursor < endEpochSecond) {
            val end = minOf(cursor + bucketSeconds, endEpochSecond)
            result += EpochWindow(cursor, end)
            cursor = end
        }
        return result
    }

    companion object {
        fun ofDays(
            startEpochSecond: Long,
            days: Long,
        ): EpochWindow = EpochWindow(startEpochSecond, startEpochSecond + days * 86400)

        /** The civil day [date] in [zone] as an instant window (DST aware). */
        fun civilDay(
            date: CivilDate,
            zone: ZoneRules,
        ): EpochWindow {
            val start =
                zone.toEpochSecond(CivilDateTime(date, CivilTime.MIDNIGHT))
                    ?: date.epochDay * 86400
            val end =
                zone.toEpochSecond(CivilDateTime(date.plusDays(1), CivilTime.MIDNIGHT))
                    ?: start + 86400
            return EpochWindow(start, end)
        }

        fun civilWeek(
            containing: CivilDate,
            zone: ZoneRules,
        ): EpochWindow {
            val monday = containing.startOfWeek()
            val start =
                zone.toEpochSecond(CivilDateTime(monday, CivilTime.MIDNIGHT))
                    ?: monday.epochDay * 86400
            val end =
                zone.toEpochSecond(CivilDateTime(monday.plusDays(7), CivilTime.MIDNIGHT))
                    ?: start + 7 * 86400
            return EpochWindow(start, end)
        }
    }
}

/**
 * Port for civil-time services. Production binds kotlinx-datetime (IANA tz
 * database, maintained by JetBrains); [FallbackCivilClock] is the dependency
 * free implementation used in tests and as an offline safety net.
 */
interface CivilClock {
    fun zone(id: String): ZoneRules?

    fun toCivil(
        epochSecond: Long,
        zoneId: String,
    ): CivilDateTime?

    fun toEpochSecond(
        civil: CivilDateTime,
        zoneId: String,
        policy: GapOverlapPolicy,
    ): Long?
}

/** Registry-backed [CivilClock]; unknown zones return null instead of guessing. */
class FallbackCivilClock(
    zones: List<ZoneRules> = listOf(ZoneRules.UTC, ZoneRules.BUENOS_AIRES),
) : CivilClock {
    private val byId: Map<String, ZoneRules> = zones.associateBy { it.id }

    override fun zone(id: String): ZoneRules? = byId[id] ?: ZoneRules.parseFixedOffset(id)

    override fun toCivil(
        epochSecond: Long,
        zoneId: String,
    ): CivilDateTime? = zone(zoneId)?.toCivil(epochSecond)

    override fun toEpochSecond(
        civil: CivilDateTime,
        zoneId: String,
        policy: GapOverlapPolicy,
    ): Long? = zone(zoneId)?.toEpochSecond(civil, policy)

    fun knownZoneIds(): Set<String> = byId.keys
}
