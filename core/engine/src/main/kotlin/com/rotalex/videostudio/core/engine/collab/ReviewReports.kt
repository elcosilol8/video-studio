package com.rotalex.videostudio.core.engine.collab

/**
 * Time-series review reports: burndown of open threads, daily throughput,
 * and a plain-text status report a producer can paste anywhere.
 */

data class DayBucket(
    val epochDay: Long,
    val created: Int,
    val resolved: Int,
    val openAtEndOfDay: Int,
)

object ReviewReports {
    /**
     * Burndown over [days] ending at [nowMicros]. Open-at-end is computed
     * from creation/resolution timestamps; reopened threads count as open
     * again from their last activity (approximation, declared).
     */
    fun burndown(
        threads: List<CommentThread>,
        nowMicros: Long,
        days: Int,
    ): List<DayBucket> {
        require(days in 1..366) { "days outside 1..366" }
        val today = Math.floorDiv(nowMicros, TimeUnits.MICROS_PER_DAY)
        return (days - 1 downTo 0).map { offset ->
            val day = today - offset
            val dayStart = day * TimeUnits.MICROS_PER_DAY
            val dayEnd = dayStart + TimeUnits.MICROS_PER_DAY
            val created = threads.count { it.createdAtMicros in dayStart until dayEnd }
            val resolved =
                threads.count {
                    it.resolvedAtMicros != null && it.resolvedAtMicros in dayStart until dayEnd
                }
            val openAtEnd =
                threads.count { thread ->
                    thread.createdAtMicros < dayEnd &&
                        (
                            thread.resolvedAtMicros == null ||
                                thread.resolvedAtMicros >= dayEnd ||
                                thread.status == ThreadStatus.REOPENED
                        ) &&
                        thread.status != ThreadStatus.DELETED &&
                        thread.status != ThreadStatus.ARCHIVED
                }
            DayBucket(day, created, resolved, openAtEnd)
        }
    }

    /** Net flow per day: resolved - created. Positive means catching up. */
    fun netFlow(buckets: List<DayBucket>): List<Int> = buckets.map { it.resolved - it.created }

    /** Projected days to zero open at the recent resolution rate, or null. */
    fun projectedDaysToClear(buckets: List<DayBucket>): Int? {
        if (buckets.isEmpty()) return null
        val open = buckets.last().openAtEndOfDay
        if (open == 0) return 0
        val recent = buckets.takeLast(7)
        val avgResolved = recent.sumOf { it.resolved }.toDouble() / recent.size
        val avgCreated = recent.sumOf { it.created }.toDouble() / recent.size
        val net = avgResolved - avgCreated
        if (net <= 0) return null
        return kotlin.math.ceil(open / net).toInt()
    }

    fun statusReport(
        videoTitle: String,
        threads: List<CommentThread>,
        rounds: List<ReviewRound>,
        crs: List<ChangeRequest>,
        nowMicros: Long,
    ): String {
        val stats = ThreadStats.of(threads, nowMicros)
        val resolution = ReviewMetrics.resolutionStats(threads)
        val crSummary = ChangeRequestEngine.summarize(crs, nowMicros)
        return buildString {
            appendLine("Review status: $videoTitle")
            appendLine(
                "Threads: ${stats.total} total, ${stats.open + stats.reopened} open, " +
                    "${stats.resolved} resolved (${stats.resolutionRatePermille / 10}%)",
            )
            appendLine(
                "Blockers open: ${stats.blockersOpen}; issues open: ${stats.issuesOpen}; " +
                    "overdue: ${stats.overdue}; orphaned: ${stats.orphaned}",
            )
            resolution.medianMicros?.let {
                appendLine(
                    "Median resolution: ${TimeUnits.humanize(it)}" +
                        (resolution.p90Micros?.let { p90 -> ", p90 ${TimeUnits.humanize(p90)}" } ?: ""),
                )
            }
            appendLine(
                "Change requests: ${crSummary.open} open " +
                    "(${crSummary.blockersOpen} blockers, ${crSummary.overdue} overdue), " +
                    "${crSummary.doneAwaitingVerify} awaiting verification",
            )
            if (rounds.isNotEmpty()) {
                val latest = rounds.maxByOrNull { it.roundNumber }!!
                appendLine(
                    "Latest round: #${latest.roundNumber} ${latest.versionLabel} " +
                        "[${latest.status}] ${latest.completionPermille() / 10}% responded",
                )
                latest.deadlineMicros?.let { deadline ->
                    val remaining = deadline - nowMicros
                    appendLine(
                        "Deadline: " +
                            if (remaining >= 0) {
                                "in ${TimeUnits.humanize(remaining)}"
                            } else {
                                "overdue by ${TimeUnits.humanize(-remaining)}"
                            },
                    )
                }
            }
            val readiness = VersionDiffer.readinessPermille(threads, crs)
            appendLine("Approval readiness: ${readiness / 10}%")
        }.trimEnd()
    }
}
