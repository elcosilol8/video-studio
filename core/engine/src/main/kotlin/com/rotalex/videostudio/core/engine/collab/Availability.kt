package com.rotalex.videostudio.core.engine.collab

/**
 * Reviewer availability and business-time deadline math. Days are modelled
 * as epoch-day integers plus a fixed UTC offset (host resolves DST), which
 * keeps the arithmetic deterministic and testable.
 */

enum class Weekday {
    MONDAY,
    TUESDAY,
    WEDNESDAY,
    THURSDAY,
    FRIDAY,
    SATURDAY,
    SUNDAY,
    ;

    val isWeekend: Boolean get() = this == SATURDAY || this == SUNDAY

    companion object {
        /** Epoch day 0 (1970-01-01) was a Thursday. */
        fun ofEpochDay(epochDay: Long): Weekday {
            val index = ((epochDay + 3) % 7 + 7) % 7 // Mon=0 .. Thu=3
            return entries[index.toInt()]
        }
    }
}

data class WorkingHours(
    val startMinute: Int = 9 * 60,
    val endMinute: Int = 18 * 60,
    val workdays: Set<Weekday> =
        setOf(
            Weekday.MONDAY,
            Weekday.TUESDAY,
            Weekday.WEDNESDAY,
            Weekday.THURSDAY,
            Weekday.FRIDAY,
        ),
    val utcOffsetMinutes: Int = 0,
) {
    init {
        require(startMinute in 0..1439 && endMinute in 1..1440) { "invalid working hours" }
        require(endMinute > startMinute) { "end must be after start" }
        require(workdays.isNotEmpty()) { "need at least one workday" }
    }

    val minutesPerDay: Int get() = endMinute - startMinute

    private fun localMicros(nowMicros: Long): Long = nowMicros + utcOffsetMinutes * TimeUnits.MICROS_PER_MINUTE

    fun epochDay(nowMicros: Long): Long = Math.floorDiv(localMicros(nowMicros), TimeUnits.MICROS_PER_DAY)

    fun minuteOfDay(nowMicros: Long): Int {
        val local = localMicros(nowMicros)
        val within = Math.floorMod(local, TimeUnits.MICROS_PER_DAY)
        return (within / TimeUnits.MICROS_PER_MINUTE).toInt()
    }

    fun isWorkingTime(nowMicros: Long): Boolean {
        val day = Weekday.ofEpochDay(epochDay(nowMicros))
        if (day !in workdays) return false
        return minuteOfDay(nowMicros) in startMinute until endMinute
    }

    /** Start of the next working period at or after [nowMicros]. */
    fun nextWorkingStart(nowMicros: Long): Long {
        var candidate = nowMicros
        repeat(14) {
            val day = Weekday.ofEpochDay(epochDay(candidate))
            val minute = minuteOfDay(candidate)
            if (day in workdays) {
                if (minute < startMinute) {
                    return candidate + (startMinute - minute) * TimeUnits.MICROS_PER_MINUTE -
                        (candidate % TimeUnits.MICROS_PER_MINUTE)
                }
                if (minute < endMinute) return candidate
            }
            // Jump to next local midnight.
            val local = localMicros(candidate)
            val nextMidnightLocal =
                (Math.floorDiv(local, TimeUnits.MICROS_PER_DAY) + 1) *
                    TimeUnits.MICROS_PER_DAY
            candidate = nextMidnightLocal - utcOffsetMinutes * TimeUnits.MICROS_PER_MINUTE
        }
        return candidate
    }

    /**
     * Adds [workingMinutes] of working time to [startMicros], skipping
     * nights and non-workdays. Used for SLA/deadline promises.
     */
    fun addWorkingMinutes(
        startMicros: Long,
        workingMinutes: Long,
    ): Long {
        require(workingMinutes >= 0) { "workingMinutes must not be negative" }
        var cursor = nextWorkingStart(startMicros)
        var remaining = workingMinutes
        while (remaining > 0) {
            val minute = minuteOfDay(cursor)
            val availableToday = (endMinute - minute).toLong()
            if (remaining <= availableToday) {
                return cursor + remaining * TimeUnits.MICROS_PER_MINUTE
            }
            remaining -= availableToday
            cursor = nextWorkingStart(cursor + availableToday * TimeUnits.MICROS_PER_MINUTE)
        }
        return cursor
    }

    /** Working minutes between two instants (0 when end <= start). */
    fun workingMinutesBetween(
        startMicros: Long,
        endMicros: Long,
    ): Long {
        if (endMicros <= startMicros) return 0
        var cursor = nextWorkingStart(startMicros)
        var total = 0L
        var guard = 0
        while (cursor < endMicros && guard < 10_000) {
            val minute = minuteOfDay(cursor)
            val dayEnd = cursor + (endMinute - minute) * TimeUnits.MICROS_PER_MINUTE
            val segmentEnd = minOf(dayEnd, endMicros)
            total += (segmentEnd - cursor) / TimeUnits.MICROS_PER_MINUTE
            if (segmentEnd >= endMicros) break
            cursor = nextWorkingStart(dayEnd)
            guard++
        }
        return total
    }
}

data class ReviewerAvailability(
    val userId: UserId,
    val workingHours: WorkingHours,
    /** Epoch days the reviewer is away (vacation, etc.). */
    val awayEpochDays: Set<Long> = emptySet(),
    val maxConcurrentRounds: Int = 3,
) {
    init {
        require(maxConcurrentRounds > 0) { "maxConcurrentRounds must be positive" }
    }

    fun isAvailableAt(nowMicros: Long): Boolean =
        workingHours.isWorkingTime(nowMicros) &&
            workingHours.epochDay(nowMicros) !in awayEpochDays

    fun nextAvailable(nowMicros: Long): Long {
        var candidate = workingHours.nextWorkingStart(nowMicros)
        var guard = 0
        while (workingHours.epochDay(candidate) in awayEpochDays && guard < 60) {
            candidate = workingHours.nextWorkingStart(candidate + TimeUnits.MICROS_PER_DAY)
            guard++
        }
        return candidate
    }
}

object DeadlinePlanner {
    /**
     * Suggests a deadline giving every required reviewer at least
     * [workingMinutesEach] of working time, based on the slowest calendar.
     */
    fun suggestDeadline(
        reviewers: List<ReviewerAvailability>,
        startMicros: Long,
        workingMinutesEach: Long,
    ): Long {
        require(reviewers.isNotEmpty()) { "need reviewers" }
        return reviewers.maxOf { reviewer ->
            var cursor = reviewer.nextAvailable(startMicros)
            var remaining = workingMinutesEach
            var guard = 0
            while (remaining > 0 && guard < 60) {
                val day = reviewer.workingHours.epochDay(cursor)
                if (day in reviewer.awayEpochDays) {
                    cursor = reviewer.nextAvailable(cursor + TimeUnits.MICROS_PER_DAY)
                    guard++
                    continue
                }
                val minute = reviewer.workingHours.minuteOfDay(cursor)
                val availableToday = (reviewer.workingHours.endMinute - minute).toLong()
                if (remaining <= availableToday) {
                    cursor += remaining * TimeUnits.MICROS_PER_MINUTE
                    remaining = 0
                } else {
                    remaining -= availableToday
                    cursor =
                        reviewer.nextAvailable(
                            cursor + availableToday * TimeUnits.MICROS_PER_MINUTE,
                        )
                }
                guard++
            }
            cursor
        }
    }

    /** Reviewers over their concurrent-round capacity. */
    fun overloaded(
        rounds: List<ReviewRound>,
        availability: List<ReviewerAvailability>,
    ): List<UserId> {
        val activeCounts = mutableMapOf<UserId, Int>()
        for (round in rounds.filter { it.status.isActive }) {
            for (participant in round.pendingRequired) {
                activeCounts[participant.userId] = (activeCounts[participant.userId] ?: 0) + 1
            }
        }
        return availability
            .filter { reviewer ->
                (activeCounts[reviewer.userId] ?: 0) > reviewer.maxConcurrentRounds
            }.map { it.userId }
            .sortedBy { it.value }
    }
}
