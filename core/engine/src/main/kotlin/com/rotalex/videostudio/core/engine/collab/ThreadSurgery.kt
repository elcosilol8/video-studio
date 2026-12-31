package com.rotalex.videostudio.core.engine.collab

/**
 * Thread surgery: splitting a thread that drifted into two topics, and
 * merging duplicate threads into a canonical one. Original ids and
 * timestamps are preserved; links record provenance.
 */

object ThreadSurgery {
    data class SplitResult(
        val original: CommentThread,
        val splitOff: CommentThread,
    )

    /**
     * Moves comments from [fromCommentId] onwards into a new thread.
     * The original keeps earlier comments; both keep anchor/tags unless
     * overridden. Splitting at the first comment is rejected.
     */
    fun split(
        thread: CommentThread,
        fromCommentId: CommentId,
        newThreadId: ThreadId,
        newTitle: String,
        actor: UserId,
        nowMicros: Long,
    ): Outcome<SplitResult> {
        val index = thread.comments.indexOfFirst { it.id == fromCommentId }
        if (index < 0) return err(CollabError.NotFound("comment", fromCommentId.value))
        if (index == 0) {
            return err(CollabError.Validation("split", "cannot split at the first comment"))
        }
        if (newTitle.isBlank()) {
            return err(CollabError.Validation("title", "new title required"))
        }
        val kept = thread.comments.take(index)
        val moved = thread.comments.drop(index).map { it.copy(threadId = newThreadId) }
        val original = thread.copy(comments = kept, version = thread.version + 1)
        val splitOff =
            thread.copy(
                id = newThreadId,
                title = newTitle,
                comments = moved,
                createdBy = actor,
                createdAtMicros = nowMicros,
                status = ThreadStatus.OPEN,
                resolvedBy = null,
                resolvedAtMicros = null,
                version = 1,
            )
        return ok(SplitResult(original, splitOff))
    }

    /**
     * Merges [duplicate] into [canonical]: comments union in time order,
     * tags union, earliest due date, highest priority, blocker kind wins.
     * The duplicate is returned archived for the caller to persist.
     */
    data class MergeThreadsResult(
        val canonical: CommentThread,
        val archivedDuplicate: CommentThread,
    )

    fun mergeThreads(
        canonical: CommentThread,
        duplicate: CommentThread,
        nowMicros: Long,
    ): Outcome<MergeThreadsResult> {
        if (canonical.id == duplicate.id) {
            return err(CollabError.Validation("merge", "cannot merge a thread into itself"))
        }
        if (canonical.videoId != duplicate.videoId) {
            return err(CollabError.Validation("merge", "threads belong to different videos"))
        }
        val comments =
            (
                canonical.comments +
                    duplicate.comments.map {
                        it.copy(threadId = canonical.id)
                    }
            ).distinctBy { it.id }
                .sortedWith(compareBy({ it.createdAtMicros }, { it.id.value }))
        val kind =
            when {
                canonical.kind == CommentKind.BLOCKER || duplicate.kind == CommentKind.BLOCKER ->
                    CommentKind.BLOCKER
                canonical.kind.blocksApproval || duplicate.kind.blocksApproval -> CommentKind.ISSUE
                else -> canonical.kind
            }
        val merged =
            canonical.copy(
                comments = comments,
                tags = canonical.tags + duplicate.tags,
                kind = kind,
                priority =
                    if (duplicate.priority.rank > canonical.priority.rank) {
                        duplicate.priority
                    } else {
                        canonical.priority
                    },
                dueAtMicros =
                    listOfNotNull(canonical.dueAtMicros, duplicate.dueAtMicros)
                        .minOrNull(),
                assigneeId = canonical.assigneeId ?: duplicate.assigneeId,
                status =
                    if (canonical.status.isActive || duplicate.status.isActive) {
                        ThreadStatus.OPEN
                    } else {
                        canonical.status
                    },
                resolvedBy =
                    if (canonical.status.isActive || duplicate.status.isActive) {
                        null
                    } else {
                        canonical.resolvedBy
                    },
                resolvedAtMicros =
                    if (canonical.status.isActive || duplicate.status.isActive) {
                        null
                    } else {
                        canonical.resolvedAtMicros
                    },
                version = canonical.version + 1,
            )
        val archived =
            duplicate.copy(
                status = ThreadStatus.ARCHIVED,
                version = duplicate.version + 1,
            )
        return ok(MergeThreadsResult(merged, archived))
    }
}
