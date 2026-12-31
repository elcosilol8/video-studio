package com.rotalex.videostudio.core.engine.collab

/**
 * Weekly review digest: one deterministic summary per video combining
 * activity, burndown, gates, escalations and top topics. Rendered as
 * text lines for email/Threads/CLI, structured data for UI.
 */

data class WeeklyDigest(
    val videoId: VideoId,
    val generatedAtMicros: Long,
    val windowDays: Int,
    val threadsCreated: Int,
    val threadsResolved: Int,
    val openThreads: Int,
    val blockersOpen: Int,
    val commentsPosted: Int,
    val roundsCompleted: Int,
    val gatesPassed: Int,
    val gatesBlocked: Int,
    val escalations: Int,
    val topTopics: List<String>,
    val busiestReviewers: List<Pair<UserId, Int>>,
    val readinessPermille: Int,
    val projectedDaysToClear: Int?,
) {
    fun render(videoTitle: String): String =
        buildString {
            appendLine("Weekly review digest: $videoTitle (last $windowDays days)")
            appendLine("- Threads: $threadsCreated created, $threadsResolved resolved, $openThreads open ($blockersOpen blockers)")
            appendLine("- Comments posted: $commentsPosted")
            appendLine("- Rounds completed: $roundsCompleted; gates passed: $gatesPassed, blocked: $gatesBlocked")
            if (escalations > 0) appendLine("- Escalations needing attention: $escalations")
            if (topTopics.isNotEmpty()) appendLine("- Top topics: ${topTopics.joinToString(", ")}")
            if (busiestReviewers.isNotEmpty()) {
                appendLine(
                    "- Most active: " + busiestReviewers.joinToString(", ") { "${it.first} (${it.second})" },
                )
            }
            appendLine("- Approval readiness: ${readinessPermille / 10}%")
            projectedDaysToClear?.let {
                appendLine("- At current pace, open threads clear in ~$it day(s)")
            }
        }.trimEnd()
}

object WeeklyDigestBuilder {
    fun build(
        videoId: VideoId,
        threads: List<CommentThread>,
        rounds: List<ReviewRound>,
        gates: List<ApprovalGate>,
        crs: List<ChangeRequest>,
        activity: List<ActivityEvent>,
        nowMicros: Long,
        windowDays: Int = 7,
        versionHash: String = "",
    ): WeeklyDigest {
        val windowStart = nowMicros - windowDays * TimeUnits.MICROS_PER_DAY
        val stats = ThreadStats.of(threads, nowMicros)
        val gateStats =
            ReviewMetrics.gateStats(
                gates,
                GateContext(
                    versionHash,
                    nowMicros,
                    openBlockers = stats.blockersOpen,
                    openChangeRequests = crs.count { it.status.isOpen },
                ),
            )
        val escalations =
            EscalationEngine
                .sweep(
                    rounds,
                    crs,
                    threads,
                    EscalationPolicy(),
                    nowMicros,
                ).size
        val reviewerActivity =
            activity
                .filter { it.videoId == videoId && it.atMicros >= windowStart }
                .groupingBy { it.actorId }
                .eachCount()
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<UserId, Int>> { it.value }
                        .thenBy { it.key.value },
                ).take(3)
                .map { it.key to it.value }
        val burndown = ReviewReports.burndown(threads, nowMicros, windowDays)
        return WeeklyDigest(
            videoId = videoId,
            generatedAtMicros = nowMicros,
            windowDays = windowDays,
            threadsCreated = threads.count { it.createdAtMicros >= windowStart },
            threadsResolved =
                threads.count {
                    it.resolvedAtMicros != null && it.resolvedAtMicros >= windowStart
                },
            openThreads = stats.open + stats.reopened,
            blockersOpen = stats.blockersOpen,
            commentsPosted =
                threads.sumOf { thread ->
                    thread.visibleComments.count { it.createdAtMicros >= windowStart }
                },
            roundsCompleted =
                rounds.count {
                    it.closedAtMicros != null && it.closedAtMicros >= windowStart
                },
            gatesPassed = gateStats.passed,
            gatesBlocked = gateStats.blocked,
            escalations = escalations,
            topTopics = TopicExtractor.topics(threads).map { it.term },
            busiestReviewers = reviewerActivity,
            readinessPermille = VersionDiffer.readinessPermille(threads, crs),
            projectedDaysToClear = ReviewReports.projectedDaysToClear(burndown),
        )
    }
}
