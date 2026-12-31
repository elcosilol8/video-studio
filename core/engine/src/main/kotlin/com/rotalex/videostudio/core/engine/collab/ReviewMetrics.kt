package com.rotalex.videostudio.core.engine.collab

/**
 * Review analytics: resolution times, responsiveness, density heatmaps,
 * stale work and per-reviewer load. Percentiles are nearest-rank and
 * documented as such; nothing here invents precision it does not have.
 */

object Percentiles {
    /** Nearest-rank percentile; [permille] 500 = median, 900 = p90. */
    fun of(
        values: List<Long>,
        permille: Int,
    ): Long? {
        if (values.isEmpty()) return null
        require(permille in 1..1000) { "permille outside 1..1000" }
        val sorted = values.sorted()
        val rank = ((permille.toLong() * sorted.size + 999) / 1000).toInt().coerceIn(1, sorted.size)
        return sorted[rank - 1]
    }

    fun median(values: List<Long>): Long? = of(values, 500)

    fun p90(values: List<Long>): Long? = of(values, 900)

    fun mean(values: List<Long>): Long? = if (values.isEmpty()) null else values.sum() / values.size
}

data class ResolutionStats(
    val resolvedCount: Int,
    val medianMicros: Long?,
    val p90Micros: Long?,
    val meanMicros: Long?,
    val fastestMicros: Long?,
    val slowestMicros: Long?,
    val reopenRatePermille: Int,
)

data class ReviewerStats(
    val userId: UserId,
    val threadsCreated: Int,
    val commentsPosted: Int,
    val threadsResolved: Int,
    val assignedOpen: Int,
    val medianFirstResponseMicros: Long?,
    val approvalsGiven: Int,
    val changeRequestsRaised: Int,
)

data class HeatBucket(
    val startFrame: Long,
    val endFrame: Long,
    val threadCount: Int,
    val blockerCount: Int,
)

object ReviewMetrics {
    fun resolutionStats(threads: List<CommentThread>): ResolutionStats {
        val durations = threads.mapNotNull { it.resolutionMicros() }
        val everResolved =
            threads.count {
                it.status == ThreadStatus.RESOLVED || it.status == ThreadStatus.REOPENED
            }
        val reopened = threads.count { it.status == ThreadStatus.REOPENED }
        return ResolutionStats(
            resolvedCount = durations.size,
            medianMicros = Percentiles.median(durations),
            p90Micros = Percentiles.p90(durations),
            meanMicros = Percentiles.mean(durations),
            fastestMicros = durations.minOrNull(),
            slowestMicros = durations.maxOrNull(),
            reopenRatePermille = if (everResolved == 0) 0 else reopened * 1000 / everResolved,
        )
    }

    /** Time from thread creation to the first reply by someone else. */
    fun firstResponseMicros(thread: CommentThread): Long? {
        val first =
            thread.visibleComments
                .filter { it.authorId != thread.createdBy }
                .minByOrNull { it.createdAtMicros } ?: return null
        return first.createdAtMicros - thread.createdAtMicros
    }

    fun reviewerStats(
        threads: List<CommentThread>,
        rounds: List<ReviewRound>,
        changeRequests: List<ChangeRequest>,
    ): List<ReviewerStats> {
        val users = mutableSetOf<UserId>()
        threads.forEach { thread ->
            users.add(thread.createdBy)
            thread.visibleComments.forEach { users.add(it.authorId) }
            thread.assigneeId?.let { users.add(it) }
            thread.resolvedBy?.let { users.add(it) }
        }
        rounds.forEach { round -> round.participants.forEach { users.add(it.userId) } }
        return users
            .map { user ->
                val responses =
                    threads
                        .filter { it.createdBy != user }
                        .mapNotNull { thread ->
                            val first =
                                thread.visibleComments
                                    .filter { it.authorId == user }
                                    .minByOrNull { it.createdAtMicros } ?: return@mapNotNull null
                            first.createdAtMicros - thread.createdAtMicros
                        }
                ReviewerStats(
                    userId = user,
                    threadsCreated = threads.count { it.createdBy == user },
                    commentsPosted = threads.sumOf { t -> t.visibleComments.count { it.authorId == user } },
                    threadsResolved = threads.count { it.resolvedBy == user },
                    assignedOpen = threads.count { it.assigneeId == user && it.status.isActive },
                    medianFirstResponseMicros = Percentiles.median(responses),
                    approvalsGiven =
                        rounds.count { round ->
                            round.participant(user)?.decision == ParticipantDecision.APPROVED
                        },
                    changeRequestsRaised = changeRequests.count { it.reporterId == user },
                )
            }.sortedBy { it.userId.value }
    }

    /**
     * Comment density over the timeline: [bucketCount] equal buckets across
     * [timelineFrames]. A thread counts in the bucket of its anchor start;
     * global/orphaned-without-range threads are reported separately by caller.
     */
    fun heatmap(
        threads: List<CommentThread>,
        timelineFrames: Long,
        bucketCount: Int,
    ): List<HeatBucket> {
        require(timelineFrames > 0) { "timelineFrames must be positive" }
        require(bucketCount in 1..1000) { "bucketCount outside 1..1000" }
        val bucketSize = (timelineFrames + bucketCount - 1) / bucketCount
        val counts = IntArray(bucketCount)
        val blockers = IntArray(bucketCount)
        for (thread in threads) {
            val start = thread.anchor.range?.start ?: continue
            val index = (start / bucketSize).toInt().coerceIn(0, bucketCount - 1)
            counts[index]++
            if (thread.kind == CommentKind.BLOCKER && thread.status.isActive) blockers[index]++
        }
        return (0 until bucketCount).map { i ->
            HeatBucket(
                startFrame = i * bucketSize,
                endFrame = minOf(timelineFrames - 1, (i + 1) * bucketSize - 1),
                threadCount = counts[i],
                blockerCount = blockers[i],
            )
        }
    }

    /** Hottest bucket index, or null when there are no timed threads. */
    fun hottestBucket(
        threads: List<CommentThread>,
        timelineFrames: Long,
        bucketCount: Int,
    ): Int? {
        val buckets = heatmap(threads, timelineFrames, bucketCount)
        if (buckets.all { it.threadCount == 0 }) return null
        return buckets.indices.maxByOrNull { buckets[it].threadCount }
    }

    /** Active threads untouched for longer than [staleAfterMicros]. */
    fun staleThreads(
        threads: List<CommentThread>,
        nowMicros: Long,
        staleAfterMicros: Long,
    ): List<CommentThread> =
        threads
            .filter { it.status.isActive && nowMicros - it.lastActivityMicros > staleAfterMicros }
            .sortedBy { it.lastActivityMicros }

    /** Comments per minute of video: review density, permille-scaled x1000. */
    fun commentsPerMinuteMilli(
        threads: List<CommentThread>,
        durationMicros: Long,
    ): Long {
        require(durationMicros > 0) { "duration must be positive" }
        val comments = threads.sumOf { it.visibleComments.size }
        return comments * TimeUnits.MICROS_PER_MINUTE * 1000 / durationMicros
    }

    data class GateStats(
        val total: Int,
        val passed: Int,
        val blocked: Int,
        val pending: Int,
        val passRatePermille: Int,
    )

    fun gateStats(
        gates: List<ApprovalGate>,
        context: GateContext,
    ): GateStats {
        val outcomes = gates.map { GateEvaluator.evaluate(it, context) }
        val passed = outcomes.count { it.status == GateStatus.PASSED }
        return GateStats(
            total = gates.size,
            passed = passed,
            blocked = outcomes.count { it.status == GateStatus.BLOCKED },
            pending = outcomes.count { it.status == GateStatus.PENDING },
            passRatePermille = if (gates.isEmpty()) 1000 else passed * 1000 / gates.size,
        )
    }

    data class RoundStats(
        val totalRounds: Int,
        val approvedRounds: Int,
        val avgCompletionPermille: Int,
        val medianRoundDurationMicros: Long?,
        val overdueRounds: Int,
    )

    fun roundStats(
        rounds: List<ReviewRound>,
        nowMicros: Long,
    ): RoundStats {
        val durations =
            rounds.mapNotNull { round ->
                val opened = round.openedAtMicros ?: return@mapNotNull null
                val closed = round.closedAtMicros ?: return@mapNotNull null
                closed - opened
            }
        return RoundStats(
            totalRounds = rounds.size,
            approvedRounds = rounds.count { it.status == RoundStatus.APPROVED || it.status == RoundStatus.CLOSED },
            avgCompletionPermille =
                if (rounds.isEmpty()) {
                    1000
                } else {
                    rounds.sumOf { it.completionPermille() } / rounds.size
                },
            medianRoundDurationMicros = Percentiles.median(durations),
            overdueRounds = rounds.count { it.isOverdueAt(nowMicros) },
        )
    }

    /** SLA breaches across change requests, worst first. */
    fun slaBreaches(
        crs: List<ChangeRequest>,
        nowMicros: Long,
    ): List<Pair<ChangeRequest, Long>> =
        crs
            .filter { it.isOverdueAt(nowMicros) }
            .map { it to (nowMicros - it.effectiveDueMicros) }
            .sortedByDescending { it.second }

    /** Weekly activity counts (7 buckets ending at [nowMicros], oldest first). */
    fun weeklyActivity(
        events: List<ActivityEvent>,
        nowMicros: Long,
    ): List<Int> {
        val dayMicros = TimeUnits.MICROS_PER_DAY
        val counts = IntArray(7)
        for (event in events) {
            val ageDays = (nowMicros - event.atMicros) / dayMicros
            if (ageDays in 0..6) counts[6 - ageDays.toInt()]++
        }
        return counts.toList()
    }
}
