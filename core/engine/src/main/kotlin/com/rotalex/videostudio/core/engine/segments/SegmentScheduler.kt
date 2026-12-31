package com.rotalex.videostudio.core.engine.segments

/**
 * Local parallel scheduling of segment encodes (idea 54): which segments
 * encode first on a bounded worker pool so preview becomes playable early
 * and the makespan stays near-optimal. Longest-first bounds makespan;
 * playhead-first makes the region the user is watching ready first.
 */

/** Scheduling priority policy. */
public enum class SchedulePolicy {
    /** Longest segment first: minimizes makespan tail. */
    LONGEST_FIRST,

    /** Segments nearest the playhead first: preview readiness. */
    PLAYHEAD_FIRST,

    /** Timeline order: predictable, simplest progress reporting. */
    TIMELINE_ORDER,

    /** Missing-from-CAS only, longest first among those. */
    MISSING_LONGEST_FIRST,
}

/** One scheduled encode job. */
public data class ScheduledSegment(
    public val segmentIndex: Int,
    public val workerSlot: Int,
    public val startOrder: Int,
    public val estimatedCostMillis: Long,
) {
    init {
        require(segmentIndex >= 0 && workerSlot >= 0 && startOrder >= 0) { "indexes must not be negative" }
        require(estimatedCostMillis >= 0L) { "estimatedCostMillis must not be negative" }
    }
}

/** A complete local schedule. */
public data class SegmentSchedule(
    public val jobs: List<ScheduledSegment>,
    public val workerCount: Int,
    public val estimatedMakespanMillis: Long,
    public val skippedIndexes: List<Int>,
) {
    /** Jobs in start order. */
    public val inStartOrder: List<ScheduledSegment> get() = jobs.sortedBy { it.startOrder }

    /** Estimated load per worker slot. */
    public fun loadByWorker(): Map<Int, Long> =
        jobs.groupBy { it.workerSlot }.mapValues { (_, slotJobs) -> slotJobs.sumOf { it.estimatedCostMillis } }
}

/** Pure scheduling. */
public object SegmentScheduler {
    /**
     * Schedules [plan] segments on [workerCount] slots. Segments in
     * [alreadyCached] are skipped (CAS hit) and reported. Cost defaults
     * to frame count; pass measured costs when available.
     */
    public fun schedule(
        plan: SegmentPlan,
        workerCount: Int,
        policy: SchedulePolicy = SchedulePolicy.LONGEST_FIRST,
        playheadFrame: Long = 0L,
        alreadyCached: Set<Int> = emptySet(),
        costMillisFor: (Int) -> Long = { index -> plan.segments[index].frameCount * 10L },
    ): SegmentSchedule {
        require(workerCount > 0) { "workerCount must be positive" }
        val pending = plan.segments.filter { it.index !in alreadyCached }
        val ordered =
            when (policy) {
                SchedulePolicy.LONGEST_FIRST, SchedulePolicy.MISSING_LONGEST_FIRST ->
                    pending.sortedByDescending { costMillisFor(it.index) }
                SchedulePolicy.TIMELINE_ORDER -> pending.sortedBy { it.index }
                SchedulePolicy.PLAYHEAD_FIRST ->
                    pending.sortedBy { segment ->
                        when {
                            playheadFrame < segment.range.startFrame -> segment.range.startFrame - playheadFrame
                            playheadFrame >= segment.range.endFrameExclusive -> playheadFrame - segment.range.endFrameExclusive + 1L
                            else -> 0L
                        }
                    }
            }
        val loads = LongArray(workerCount)
        val jobs = mutableListOf<ScheduledSegment>()
        for ((order, segment) in ordered.withIndex()) {
            var slot = 0
            for (candidate in 1 until workerCount) if (loads[candidate] < loads[slot]) slot = candidate
            val cost = costMillisFor(segment.index).coerceAtLeast(1L)
            jobs.add(ScheduledSegment(segment.index, slot, order, cost))
            loads[slot] += cost
        }
        return SegmentSchedule(
            jobs = jobs,
            workerCount = workerCount,
            estimatedMakespanMillis = loads.maxOrNull() ?: 0L,
            skippedIndexes =
                plan.segments
                    .map { it.index }
                    .filter { it in alreadyCached }
                    .sorted(),
        )
    }

    /** Speedup versus serial encoding of the same jobs. */
    public fun speedup(schedule: SegmentSchedule): Double {
        val serial = schedule.jobs.sumOf { it.estimatedCostMillis }
        return if (schedule.estimatedMakespanMillis == 0L) {
            1.0
        } else {
            serial.toDouble() / schedule.estimatedMakespanMillis.toDouble()
        }
    }

    /** Parallel efficiency: speedup / worker count, in (0,1]. */
    public fun efficiency(schedule: SegmentSchedule): Double = speedup(schedule) / schedule.workerCount
}
