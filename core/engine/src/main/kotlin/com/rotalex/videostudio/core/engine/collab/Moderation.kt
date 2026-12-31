package com.rotalex.videostudio.core.engine.collab

/**
 * Moderation for public/guest review links: reports, hiding content,
 * and slow-mode. Decisions are recorded; hiding never deletes, so audit
 * and appeals keep the original.
 */

enum class ReportReason { SPAM, ABUSE, OFF_TOPIC, COPYRIGHT, OTHER }

enum class ModerationState { VISIBLE, HIDDEN, REMOVED }

data class ContentReport(
    val id: String,
    val reporterId: UserId,
    val threadId: ThreadId,
    val commentId: CommentId? = null,
    val reason: ReportReason,
    val note: String = "",
    val createdAtMicros: Long,
    val resolvedBy: UserId? = null,
    val resolvedAtMicros: Long? = null,
    val resolution: String? = null,
) {
    val isOpen: Boolean get() = resolvedAtMicros == null
}

class ModerationQueue {
    private val reports = LinkedHashMap<String, ContentReport>()
    private val states = mutableMapOf<String, ModerationState>() // comment/thread id -> state
    private val slowModeUntil = mutableMapOf<UserId, Long>()

    fun report(report: ContentReport): Outcome<ContentReport> {
        if (reports.containsKey(report.id)) {
            return err(CollabError.Duplicate("report", report.id))
        }
        val duplicate =
            reports.values.any {
                it.isOpen &&
                    it.reporterId == report.reporterId &&
                    it.threadId == report.threadId &&
                    it.commentId == report.commentId
            }
        if (duplicate) {
            return err(CollabError.Duplicate("report", "same reporter and target"))
        }
        reports[report.id] = report
        return ok(report)
    }

    fun openReports(): List<ContentReport> = reports.values.filter { it.isOpen }.sortedBy { it.createdAtMicros }

    fun reportsFor(threadId: ThreadId): List<ContentReport> = reports.values.filter { it.threadId == threadId }

    /** Auto-hide threshold: distinct reporters needed to hide pending review. */
    fun shouldAutoHide(
        threadId: ThreadId,
        threshold: Int = 3,
    ): Boolean {
        require(threshold > 0) { "threshold must be positive" }
        val reporters =
            reports.values
                .filter { it.isOpen && it.threadId == threadId }
                .map { it.reporterId }
                .toSet()
        return reporters.size >= threshold
    }

    fun setState(
        targetId: String,
        state: ModerationState,
    ) {
        states[targetId] = state
    }

    fun stateOf(targetId: String): ModerationState = states[targetId] ?: ModerationState.VISIBLE

    fun isVisible(targetId: String): Boolean = stateOf(targetId) == ModerationState.VISIBLE

    fun resolveReport(
        reportId: String,
        moderator: UserId,
        nowMicros: Long,
        resolution: String,
    ): Outcome<ContentReport> {
        val report =
            reports[reportId]
                ?: return err(CollabError.NotFound("report", reportId))
        if (!report.isOpen) {
            return err(CollabError.InvalidTransition("report", "resolved", "resolve"))
        }
        val resolved =
            report.copy(
                resolvedBy = moderator,
                resolvedAtMicros = nowMicros,
                resolution = resolution,
            )
        reports[reportId] = resolved
        return ok(resolved)
    }

    /** Slow mode: user may post at most once per interval until expiry. */
    fun enableSlowMode(
        userId: UserId,
        untilMicros: Long,
    ) {
        slowModeUntil[userId] = untilMicros
    }

    fun slowModeWaitMicros(
        userId: UserId,
        lastPostMicros: Long?,
        nowMicros: Long,
        intervalMicros: Long = TimeUnits.minutes(5),
    ): Long {
        val until = slowModeUntil[userId] ?: return 0
        if (nowMicros >= until || lastPostMicros == null) return 0
        val nextAllowed = lastPostMicros + intervalMicros
        return (nextAllowed - nowMicros).coerceAtLeast(0)
    }

    fun countsByReason(): Map<ReportReason, Int> =
        reports.values
            .filter { it.isOpen }
            .groupingBy { it.reason }
            .eachCount()
}

/** Filters moderated content out of thread views for non-moderators. */
object ModerationFilter {
    fun visibleThread(
        thread: CommentThread,
        queue: ModerationQueue,
        viewerIsModerator: Boolean,
    ): CommentThread? {
        if (!viewerIsModerator && !queue.isVisible(thread.id.value)) return null
        if (viewerIsModerator) return thread
        return thread.copy(
            comments =
                thread.comments.filter {
                    queue.isVisible(it.id.value)
                },
        )
    }

    fun visibleThreads(
        threads: List<CommentThread>,
        queue: ModerationQueue,
        viewerIsModerator: Boolean,
    ): List<CommentThread> = threads.mapNotNull { visibleThread(it, queue, viewerIsModerator) }
}
