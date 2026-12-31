package com.rotalex.videostudio.core.engine.factory

/**
 * Deterministic civil-date math on epoch seconds (UTC). The factory never
 * reads a wall clock; callers pass "now" and offsets explicitly. Algorithms
 * are the well known days-from-civil conversions (Howard Hinnant), which are
 * exact for the whole proleptic Gregorian calendar.
 */
object FactoryTime {
    const val SECONDS_PER_DAY: Long = 86_400L
    const val SECONDS_PER_HOUR: Long = 3_600L
    const val SECONDS_PER_MINUTE: Long = 60L

    data class CivilDate(
        val year: Int,
        val month: Int,
        val day: Int,
    ) {
        init {
            require(month in 1..12) { "month out of range" }
            require(day in 1..daysInMonth(year, month)) { "day out of range for $year-$month" }
        }

        fun toEpochDay(): Long = daysFromCivil(year, month, day)

        fun plusDays(days: Long): CivilDate = civilFromDays(toEpochDay() + days)

        fun plusMonths(months: Int): CivilDate {
            val total = (year * 12 + (month - 1)) + months
            val newYear = Math.floorDiv(total, 12)
            val newMonth = Math.floorMod(total, 12) + 1
            val newDay = minOf(day, daysInMonth(newYear, newMonth))
            return CivilDate(newYear, newMonth, newDay)
        }

        fun plusYears(years: Int): CivilDate = plusMonths(years * 12)

        /** 0 = Monday .. 6 = Sunday. Epoch day 0 (1970-01-01) was Thursday. */
        fun dayOfWeek(): Int = Math.floorMod(toEpochDay() + 3, 7L).toInt()

        fun isWeekend(): Boolean = dayOfWeek() >= 5

        fun iso(): String = "%04d-%02d-%02d".format(year, month, day)

        override fun toString(): String = iso()
    }

    data class CivilDateTime(
        val date: CivilDate,
        val hour: Int,
        val minute: Int,
        val second: Int,
    ) {
        init {
            require(hour in 0..23 && minute in 0..59 && second in 0..59) { "time of day out of range" }
        }

        fun toEpochSec(): Long = date.toEpochDay() * SECONDS_PER_DAY + hour * SECONDS_PER_HOUR + minute * 60 + second

        fun iso(): String = "${date.iso()}T%02d:%02d:%02dZ".format(hour, minute, second)

        override fun toString(): String = iso()
    }

    fun isLeapYear(year: Int): Boolean = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0

    fun daysInMonth(
        year: Int,
        month: Int,
    ): Int =
        when (month) {
            1, 3, 5, 7, 8, 10, 12 -> 31
            4, 6, 9, 11 -> 30
            2 -> if (isLeapYear(year)) 29 else 28
            else -> throw IllegalArgumentException("month out of range: $month")
        }

    fun daysInYear(year: Int): Int = if (isLeapYear(year)) 366 else 365

    fun daysFromCivil(
        yearIn: Int,
        month: Int,
        day: Int,
    ): Long {
        val year = if (month <= 2) yearIn - 1 else yearIn
        val era = Math.floorDiv(year, 400)
        val yearOfEra = year - era * 400
        val monthPrime = if (month > 2) month - 3 else month + 9
        val dayOfYear = (153 * monthPrime + 2) / 5 + day - 1
        val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        return era * 146_097L + dayOfEra - 719_468L
    }

    fun civilFromDays(epochDay: Long): CivilDate {
        val shifted = epochDay + 719_468L
        val era = Math.floorDiv(shifted, 146_097L)
        val dayOfEra = shifted - era * 146_097L
        val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36_524 - dayOfEra / 146_096) / 365
        val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
        val monthPrime = (5 * dayOfYear + 2) / 153
        val day = (dayOfYear - (153 * monthPrime + 2) / 5 + 1).toInt()
        val month = if (monthPrime < 10) monthPrime + 3 else monthPrime - 9
        val year = yearOfEra + era * 400 + if (month <= 2) 1 else 0
        return CivilDate(year.toInt(), month.toInt(), day)
    }

    fun fromEpochSec(epochSec: Long): CivilDateTime {
        val day = Math.floorDiv(epochSec, SECONDS_PER_DAY)
        val secs = Math.floorMod(epochSec, SECONDS_PER_DAY)
        return CivilDateTime(
            civilFromDays(day),
            (secs / SECONDS_PER_HOUR).toInt(),
            ((secs % SECONDS_PER_HOUR) / 60).toInt(),
            (secs % 60).toInt(),
        )
    }

    fun startOfDay(epochSec: Long): Long = Math.floorDiv(epochSec, SECONDS_PER_DAY) * SECONDS_PER_DAY

    fun startOfMonth(epochSec: Long): Long {
        val date = fromEpochSec(epochSec).date
        return CivilDate(date.year, date.month, 1).toEpochDay() * SECONDS_PER_DAY
    }

    fun startOfNextMonth(epochSec: Long): Long {
        val date = fromEpochSec(epochSec).date.plusMonths(1)
        return CivilDate(date.year, date.month, 1).toEpochDay() * SECONDS_PER_DAY
    }

    /** Billing period anchored on a day of month, clamped for short months. */
    fun anchoredPeriodStart(
        epochSec: Long,
        anchorDay: Int,
    ): Long {
        require(anchorDay in 1..31) { "anchor day out of range" }
        val date = fromEpochSec(epochSec).date
        val thisMonthDay = minOf(anchorDay, daysInMonth(date.year, date.month))
        val candidate = CivilDate(date.year, date.month, thisMonthDay)
        val chosen =
            if (date.day >= thisMonthDay) {
                candidate
            } else {
                val prev = date.plusMonths(-1)
                CivilDate(prev.year, prev.month, minOf(anchorDay, daysInMonth(prev.year, prev.month)))
            }
        return chosen.toEpochDay() * SECONDS_PER_DAY
    }

    fun anchoredPeriod(
        epochSec: Long,
        anchorDay: Int,
    ): TimeWindow {
        val start = anchoredPeriodStart(epochSec, anchorDay)
        val startDate = fromEpochSec(start).date
        val next = startDate.plusMonths(1)
        val nextDay = minOf(anchorDay, daysInMonth(next.year, next.month))
        val end = CivilDate(next.year, next.month, nextDay).toEpochDay() * SECONDS_PER_DAY
        return TimeWindow(start, end)
    }

    /** ISO-8601 week date parts: (weekYear, week 1..53, weekday 1..7 Mon..Sun). */
    fun isoWeek(date: CivilDate): Triple<Int, Int, Int> {
        val weekday = date.dayOfWeek() + 1
        val thursday = date.plusDays((4 - weekday).toLong())
        val weekYear = thursday.year
        val jan1 = CivilDate(weekYear, 1, 1)
        val firstThursdayOffset = Math.floorMod(4 - (jan1.dayOfWeek() + 1), 7)
        val firstThursday = jan1.plusDays(firstThursdayOffset.toLong())
        val week = ((thursday.toEpochDay() - firstThursday.toEpochDay()) / 7 + 1).toInt()
        return Triple(weekYear, week, weekday)
    }

    fun addBusinessDays(
        date: CivilDate,
        businessDays: Int,
    ): CivilDate {
        if (businessDays == 0) return date
        val step = if (businessDays > 0) 1L else -1L
        var remaining = kotlin.math.abs(businessDays)
        var current = date
        while (remaining > 0) {
            current = current.plusDays(step)
            if (!current.isWeekend()) remaining -= 1
        }
        return current
    }

    fun businessDaysBetween(
        from: CivilDate,
        until: CivilDate,
    ): Int {
        if (from == until) return 0
        val sign = if (until.toEpochDay() > from.toEpochDay()) 1 else -1
        var count = 0
        var current = from
        while (current != until) {
            current = current.plusDays(sign.toLong())
            if (!current.isWeekend()) count += sign
        }
        return count
    }

    /** Relative label such as "3d ago" / "in 2h"; deterministic given now. */
    fun relativeLabel(
        epochSec: Long,
        nowEpochSec: Long,
    ): String {
        val delta = nowEpochSec - epochSec
        val abs = kotlin.math.abs(delta)
        val amount =
            when {
                abs < 60 -> return if (delta >= 0) "just now" else "in <1m"
                abs < 3_600 -> "${abs / 60}m"
                abs < 86_400 -> "${abs / 3_600}h"
                abs < 86_400L * 30 -> "${abs / 86_400}d"
                abs < 86_400L * 365 -> "${abs / (86_400L * 30)}mo"
                else -> "${abs / (86_400L * 365)}y"
            }
        return if (delta >= 0) "$amount ago" else "in $amount"
    }

    fun parseIsoDate(text: String): CivilDate? {
        val parts = text.trim().split('-')
        if (parts.size != 3) return null
        val year = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val day = parts[2].toIntOrNull() ?: return null
        return runCatching { CivilDate(year, month, day) }.getOrNull()
    }

    /** Parses "2026-12-30T02:22:24Z" (seconds optional). */
    fun parseIsoDateTime(text: String): Long? {
        val trimmed = text.trim().removeSuffix("Z")
        val halves = trimmed.split('T')
        if (halves.size != 2) return null
        val date = parseIsoDate(halves[0]) ?: return null
        val timeParts = halves[1].split(':')
        if (timeParts.size !in 2..3) return null
        val hour = timeParts[0].toIntOrNull() ?: return null
        val minute = timeParts[1].toIntOrNull() ?: return null
        val second = if (timeParts.size == 3) timeParts[2].toIntOrNull() ?: return null else 0
        return runCatching { CivilDateTime(date, hour, minute, second).toEpochSec() }.getOrNull()
    }

    fun formatEpochSec(epochSec: Long): String = fromEpochSec(epochSec).iso()

    /** Fixed offset zones used for scheduling; DST is a presentation concern. */
    data class FixedOffset(
        val name: String,
        val offsetMinutes: Int,
    ) {
        fun localDateTime(epochSec: Long): CivilDateTime = fromEpochSec(epochSec + offsetMinutes * 60L)

        fun toEpochSec(local: CivilDateTime): Long = local.toEpochSec() - offsetMinutes * 60L

        fun label(): String {
            val sign = if (offsetMinutes < 0) "-" else "+"
            val abs = kotlin.math.abs(offsetMinutes)
            return "UTC$sign${(abs / 60).toString().padStart(2, '0')}:${(abs % 60).toString().padStart(2, '0')}"
        }
    }

    /** Next local occurrence of hour:minute strictly after now. */
    fun nextLocalTime(
        nowEpochSec: Long,
        offset: FixedOffset,
        hour: Int,
        minute: Int,
    ): Long {
        require(hour in 0..23 && minute in 0..59) { "time of day out of range" }
        val localNow = offset.localDateTime(nowEpochSec)
        var candidate = CivilDateTime(localNow.date, hour, minute, 0)
        if (offset.toEpochSec(candidate) <= nowEpochSec) {
            candidate = CivilDateTime(localNow.date.plusDays(1), hour, minute, 0)
        }
        return offset.toEpochSec(candidate)
    }
}
