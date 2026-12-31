package com.rotalex.videostudio.core.engine.factory

enum class ReviewStatus { NOT_REQUESTED, PENDING, APPROVED, CHANGES_REQUESTED, OVERRIDDEN }

data class ReviewRequest(
    val id: String,
    val accountId: String,
    val videoId: String,
    val versionId: String,
    val requestedByUserId: String,
    val reviewerUserIds: Set<String>,
    val status: ReviewStatus = ReviewStatus.PENDING,
    val createdAtEpochSec: Long,
    val decidedAtEpochSec: Long? = null,
    val decidedByUserId: String? = null,
    val note: String = "",
    val approvals: Set<String> = emptySet(),
    val requiredApprovals: Int = 1,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.REVIEW)) { "malformed review id" }
        require(reviewerUserIds.isNotEmpty()) { "at least one reviewer" }
        require(requiredApprovals in 1..reviewerUserIds.size) {
            "required approvals out of range"
        }
        require(requestedByUserId !in reviewerUserIds) {
            "requester cannot review their own video"
        }
    }

    fun approve(
        userId: String,
        nowEpochSec: Long,
        note: String = "",
    ): ReviewRequest {
        check(status == ReviewStatus.PENDING) { "review is $status" }
        require(userId in reviewerUserIds) { "not an assigned reviewer" }
        val newApprovals = approvals + userId
        return if (newApprovals.size >= requiredApprovals) {
            copy(
                status = ReviewStatus.APPROVED,
                approvals = newApprovals,
                decidedAtEpochSec = nowEpochSec,
                decidedByUserId = userId,
                note = note,
            )
        } else {
            copy(approvals = newApprovals, note = note)
        }
    }

    fun requestChanges(
        userId: String,
        nowEpochSec: Long,
        note: String,
    ): ReviewRequest {
        check(status == ReviewStatus.PENDING) { "review is $status" }
        require(userId in reviewerUserIds) { "not an assigned reviewer" }
        require(note.isNotBlank()) { "changes request needs a note" }
        return copy(
            status = ReviewStatus.CHANGES_REQUESTED,
            decidedAtEpochSec = nowEpochSec,
            decidedByUserId = userId,
            note = note,
        )
    }

    fun overrideByAdmin(
        userId: String,
        nowEpochSec: Long,
        note: String,
    ): ReviewRequest {
        require(note.isNotBlank()) { "override needs a justification" }
        return copy(
            status = ReviewStatus.OVERRIDDEN,
            decidedAtEpochSec = nowEpochSec,
            decidedByUserId = userId,
            note = note,
        )
    }

    fun isStale(
        nowEpochSec: Long,
        thresholdDays: Long = 3,
    ): Boolean =
        status == ReviewStatus.PENDING &&
            nowEpochSec - createdAtEpochSec > thresholdDays * 86_400L

    fun approvalsRemaining(): Int = maxOf(0, requiredApprovals - approvals.size)
}

data class CatalogComment(
    val id: String,
    val accountId: String,
    val resourceKind: String,
    val resourceId: String,
    val authorUserId: String,
    val body: String,
    val createdAtEpochSec: Long,
    val editedAtEpochSec: Long? = null,
    val parentCommentId: String? = null,
    val atTimeMs: Long? = null,
    val resolved: Boolean = false,
    val resolvedByUserId: String? = null,
    val mentions: Set<String> = emptySet(),
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.COMMENT)) { "malformed comment id" }
        require(body.isNotBlank() && body.length <= 4000) { "invalid comment body" }
        require(atTimeMs == null || atTimeMs >= 0) { "timestamp must not be negative" }
    }

    fun edit(
        newBody: String,
        nowEpochSec: Long,
    ): CatalogComment {
        require(newBody.isNotBlank() && newBody.length <= 4000) { "invalid comment body" }
        return copy(body = newBody, editedAtEpochSec = nowEpochSec)
    }

    fun resolve(userId: String): CatalogComment = copy(resolved = true, resolvedByUserId = userId)

    fun reopen(): CatalogComment = copy(resolved = false, resolvedByUserId = null)

    companion object {
        /** Extracts @mentions (slugs) from a comment body. */
        fun extractMentions(body: String): Set<String> =
            Regex("@([a-z0-9]+(?:-[a-z0-9]+)*)")
                .findAll(body.lowercase())
                .map { it.groupValues[1] }
                .toSet()
    }
}

object CommentThreads {
    data class Thread(
        val root: CatalogComment,
        val replies: List<CatalogComment>,
    ) {
        val isResolved: Boolean get() = root.resolved
        val lastActivityEpochSec: Long
            get() =
                maxOf(
                    root.createdAtEpochSec,
                    replies.maxOfOrNull { it.createdAtEpochSec } ?: 0L,
                )
    }

    fun build(comments: List<CatalogComment>): List<Thread> {
        val roots = comments.filter { it.parentCommentId == null }
        val repliesByParent =
            comments
                .filter { it.parentCommentId != null }
                .groupBy { it.parentCommentId!! }
        return roots
            .map { root ->
                Thread(
                    root,
                    (repliesByParent[root.id] ?: emptyList())
                        .sortedBy { it.createdAtEpochSec },
                )
            }.sortedByDescending { it.lastActivityEpochSec }
    }

    fun unresolvedCount(comments: List<CatalogComment>): Int = build(comments).count { !it.isResolved }

    fun timelineComments(comments: List<CatalogComment>): List<CatalogComment> =
        comments.filter { it.atTimeMs != null }.sortedBy { it.atTimeMs }
}

/** Trash / retention rules shared by projects, videos and templates. */
object RetentionPolicy {
    const val TRASH_GRACE_DAYS: Long = 30

    fun purgeDue(
        trashedAtEpochSec: Long?,
        nowEpochSec: Long,
    ): Boolean =
        trashedAtEpochSec != null &&
            nowEpochSec - trashedAtEpochSec >= TRASH_GRACE_DAYS * 86_400L

    fun daysUntilPurge(
        trashedAtEpochSec: Long,
        nowEpochSec: Long,
    ): Long =
        maxOf(
            0L,
            TRASH_GRACE_DAYS - (nowEpochSec - trashedAtEpochSec) / 86_400L,
        )

    data class RetentionCandidate(
        val resourceKind: String,
        val resourceId: String,
        val trashedAtEpochSec: Long,
        val storageBytes: Long,
    )

    fun purgePlan(
        candidates: List<RetentionCandidate>,
        nowEpochSec: Long,
        legalHoldResourceIds: Set<String> = emptySet(),
    ): List<RetentionCandidate> =
        candidates
            .filter { purgeDue(it.trashedAtEpochSec, nowEpochSec) }
            .filter { it.resourceId !in legalHoldResourceIds }
            .sortedBy { it.trashedAtEpochSec }

    fun reclaimableBytes(plan: List<RetentionCandidate>): Long = plan.sumOf { it.storageBytes }
}

/** Activity feed entries derived from catalog mutations. */
data class ActivityEntry(
    val accountId: String,
    val actorUserId: String?,
    val verb: String,
    val resourceKind: String,
    val resourceId: String,
    val summary: String,
    val atEpochSec: Long,
) {
    fun render(nowEpochSec: Long): String = "${FactoryTime.relativeLabel(atEpochSec, nowEpochSec)} · $summary"
}

class ActivityFeed(
    private val maxEntries: Int = 1000,
) {
    private val entries = ArrayDeque<ActivityEntry>()

    fun record(entry: ActivityEntry) {
        entries.addLast(entry)
        while (entries.size > maxEntries) entries.removeFirst()
    }

    fun recent(
        accountId: String,
        limit: Int = 50,
    ): List<ActivityEntry> =
        entries
            .filter { it.accountId == accountId }
            .sortedByDescending { it.atEpochSec }
            .take(limit)

    fun forResource(resourceId: String): List<ActivityEntry> =
        entries
            .filter { it.resourceId == resourceId }
            .sortedByDescending { it.atEpochSec }

    fun byActor(
        accountId: String,
        actorUserId: String,
    ): List<ActivityEntry> =
        entries
            .filter { it.accountId == accountId && it.actorUserId == actorUserId }
            .sortedByDescending { it.atEpochSec }
}
