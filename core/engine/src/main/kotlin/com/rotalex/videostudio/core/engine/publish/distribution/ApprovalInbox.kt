package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.platforms.Platform

/**
 * Approval inbox: the human side of the pipeline. Pending jobs grouped for
 * batch review, SLA escalation so approvals do not silently stall a calendar,
 * and a digest that fits one chat message.
 */

data class InboxGroup(
    val accountId: String,
    val platform: Platform,
    val jobs: List<PublishJob>,
) {
    val earliestScheduled: Long get() = jobs.minOf { it.scheduledEpochSecond }
}

data class InboxSummary(
    val pendingCount: Int,
    val overdueCount: Int,
    val dueWithin24hCount: Int,
    val groups: List<InboxGroup>,
    val oldestPendingAgeHours: Double,
)

object ApprovalInbox {
    fun summarize(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
    ): InboxSummary {
        val pending = jobs.filter { it.state == JobState.PENDING_APPROVAL }
        val groups =
            pending
                .groupBy { it.target.accountId to it.target.platform }
                .map { (key, groupJobs) ->
                    InboxGroup(key.first, key.second, groupJobs.sortedBy { it.scheduledEpochSecond })
                }.sortedBy { it.earliestScheduled }
        val oldest =
            pending.minOfOrNull { job ->
                job.history.lastOrNull { it.to == JobState.PENDING_APPROVAL }?.atEpochSecond
                    ?: job.scheduledEpochSecond
            }
        return InboxSummary(
            pendingCount = pending.size,
            overdueCount = pending.count { it.scheduledEpochSecond < nowEpochSecond },
            dueWithin24hCount =
                pending.count {
                    it.scheduledEpochSecond in nowEpochSecond..(nowEpochSecond + 86400)
                },
            groups = groups,
            oldestPendingAgeHours =
                if (oldest == null) {
                    0.0
                } else {
                    (nowEpochSecond - oldest) / 3600.0
                },
        )
    }

    /**
     * Jobs whose approval has waited longer than [slaHours] or whose slot is
     * about to pass unapproved: the escalation list.
     */
    fun escalations(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
        slaHours: Double = 12.0,
    ): List<PublishJob> =
        jobs
            .filter { it.state == JobState.PENDING_APPROVAL }
            .filter { job ->
                val submittedAt =
                    job.history
                        .lastOrNull { it.to == JobState.PENDING_APPROVAL }
                        ?.atEpochSecond
                val waitedHours =
                    if (submittedAt == null) {
                        0.0
                    } else {
                        (nowEpochSecond - submittedAt) / 3600.0
                    }
                waitedHours > slaHours || job.scheduledEpochSecond <= nowEpochSecond + 3600
            }.sortedBy { it.scheduledEpochSecond }

    /** One-message digest of what needs a human decision. */
    fun digest(
        jobs: List<PublishJob>,
        nowEpochSecond: Long,
    ): String {
        val summary = summarize(jobs, nowEpochSecond)
        if (summary.pendingCount == 0) return "Approval inbox empty."
        val builder = StringBuilder()
        builder.appendLine(
            "${summary.pendingCount} post(s) awaiting approval" +
                if (summary.overdueCount > 0) " (${summary.overdueCount} overdue)" else "",
        )
        for (group in summary.groups) {
            builder.appendLine(
                "- ${group.accountId} · ${group.platform.id}: ${group.jobs.size} post(s)",
            )
        }
        return builder.toString().trimEnd()
    }

    /**
     * Splits pending jobs into approval batches of at most [batchSize],
     * keeping one account+platform together so review stays coherent.
     */
    fun batches(
        jobs: List<PublishJob>,
        batchSize: Int,
    ): List<List<PublishJob>> {
        require(batchSize >= 1) { "batchSize must be positive" }
        val pending =
            jobs
                .filter { it.state == JobState.PENDING_APPROVAL }
                .sortedWith(
                    compareBy<PublishJob> { it.target.accountId }
                        .thenBy { it.target.platform.id }
                        .thenBy { it.scheduledEpochSecond },
                )
        return pending.chunked(batchSize)
    }
}
