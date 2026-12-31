package com.rotalex.videostudio.core.engine.collab

/**
 * Version-to-version review diff: what feedback carried over, what was
 * resolved between versions, what is new, and whether the new version is
 * actually closer to approval than the previous one.
 */

data class VersionSnapshot(
    val versionLabel: String,
    val versionHash: String,
    val threads: List<CommentThread>,
    val changeRequests: List<ChangeRequest> = emptyList(),
    val capturedAtMicros: Long = 0L,
)

data class VersionDiff(
    val fromLabel: String,
    val toLabel: String,
    val carriedOpen: List<ThreadId>,
    val resolvedBetween: List<ThreadId>,
    val reopenedBetween: List<ThreadId>,
    val newThreads: List<ThreadId>,
    val removedThreads: List<ThreadId>,
    val blockersBefore: Int,
    val blockersAfter: Int,
    val openBefore: Int,
    val openAfter: Int,
    val crsVerifiedBetween: List<ChangeRequestId>,
    val crsNew: List<ChangeRequestId>,
) {
    val netOpenChange: Int get() = openAfter - openBefore
    val improved: Boolean get() =
        blockersAfter < blockersBefore ||
            (blockersAfter == blockersBefore && openAfter < openBefore)
    val regressed: Boolean get() =
        blockersAfter > blockersBefore ||
            reopenedBetween.isNotEmpty()

    fun summary(): String =
        buildString {
            append("$fromLabel -> $toLabel: ")
            append("open $openBefore->$openAfter, blockers $blockersBefore->$blockersAfter, ")
            append("${resolvedBetween.size} resolved, ${newThreads.size} new, ")
            append("${reopenedBetween.size} reopened, ${carriedOpen.size} carried")
        }
}

object VersionDiffer {
    fun diff(
        before: VersionSnapshot,
        after: VersionSnapshot,
    ): VersionDiff {
        val beforeById = before.threads.associateBy { it.id }
        val afterById = after.threads.associateBy { it.id }
        val carried = mutableListOf<ThreadId>()
        val resolved = mutableListOf<ThreadId>()
        val reopened = mutableListOf<ThreadId>()
        for ((id, afterThread) in afterById) {
            val beforeThread = beforeById[id] ?: continue
            when {
                beforeThread.status.isActive && afterThread.status == ThreadStatus.RESOLVED ->
                    resolved.add(id)
                beforeThread.status == ThreadStatus.RESOLVED && afterThread.status.isActive ->
                    reopened.add(id)
                beforeThread.status.isActive && afterThread.status.isActive ->
                    carried.add(id)
            }
        }
        val beforeCrs = before.changeRequests.associateBy { it.id }
        return VersionDiff(
            fromLabel = before.versionLabel,
            toLabel = after.versionLabel,
            carriedOpen = carried.sortedBy { it.value },
            resolvedBetween = resolved.sortedBy { it.value },
            reopenedBetween = reopened.sortedBy { it.value },
            newThreads = (afterById.keys - beforeById.keys).sortedBy { it.value },
            removedThreads = (beforeById.keys - afterById.keys).sortedBy { it.value },
            blockersBefore = before.threads.count { it.status.isActive && it.kind == CommentKind.BLOCKER },
            blockersAfter = after.threads.count { it.status.isActive && it.kind == CommentKind.BLOCKER },
            openBefore = before.threads.count { it.status.isActive },
            openAfter = after.threads.count { it.status.isActive },
            crsVerifiedBetween =
                after.changeRequests
                    .filter { cr ->
                        cr.status == ChangeRequestStatus.VERIFIED &&
                            beforeCrs[cr.id]?.status != ChangeRequestStatus.VERIFIED
                    }.map { it.id }
                    .sortedBy { it.value },
            crsNew =
                after.changeRequests
                    .filter { it.id !in beforeCrs }
                    .map { it.id }
                    .sortedBy { it.value },
        )
    }

    /**
     * Threads to carry into a new round: still-active ones, optionally only
     * blocking kinds. Resolved threads stay behind as history.
     */
    fun carryOver(
        threads: List<CommentThread>,
        blockersOnly: Boolean = false,
    ): List<CommentThread> =
        threads
            .filter { thread ->
                thread.status.isActive && (!blockersOnly || thread.kind.blocksApproval)
            }.sortedWith(compareBy({ it.anchor.range?.start ?: Long.MAX_VALUE }, { it.id.value }))

    /** Approval readiness score 0..1000 combining blockers, issues, CRs. */
    fun readinessPermille(
        threads: List<CommentThread>,
        crs: List<ChangeRequest>,
    ): Int {
        val blockers = threads.count { it.status.isActive && it.kind == CommentKind.BLOCKER }
        val issues = threads.count { it.status.isActive && it.kind == CommentKind.ISSUE }
        val openCrs = crs.count { it.status.isOpen }
        var score = 1000
        score -= blockers * 250
        score -= issues * 60
        score -= openCrs * 40
        return score.coerceIn(0, 1000)
    }
}
