package com.rotalex.videostudio.core.engine.collab

/**
 * Bulk operations over thread selections (multi-select in review UI):
 * resolve, assign, tag, archive, reprioritise. Each item reports its own
 * outcome; a failure on one never aborts the batch.
 */

data class BulkResult(
    val updated: List<CommentThread>,
    val failures: List<Pair<ThreadId, CollabError>>,
) {
    val successCount: Int get() = updated.size
    val failureCount: Int get() = failures.size
    val allSucceeded: Boolean get() = failures.isEmpty()
}

object BulkOperations {
    private fun apply(
        threads: List<CommentThread>,
        operation: (CommentThread) -> Outcome<CommentThread>,
    ): BulkResult {
        val updated = mutableListOf<CommentThread>()
        val failures = mutableListOf<Pair<ThreadId, CollabError>>()
        for (thread in threads) {
            when (val result = operation(thread)) {
                is Outcome.Ok -> updated.add(result.value)
                is Outcome.Err -> failures.add(thread.id to result.error)
            }
        }
        return BulkResult(updated, failures)
    }

    fun resolveAll(
        threads: List<CommentThread>,
        by: UserId,
        nowMicros: Long,
    ): BulkResult = apply(threads) { it.resolve(by, nowMicros) }

    fun reopenAll(threads: List<CommentThread>): BulkResult = apply(threads) { it.reopen() }

    fun archiveAll(threads: List<CommentThread>): BulkResult = apply(threads) { it.archive() }

    fun assignAll(
        threads: List<CommentThread>,
        assignee: UserId?,
    ): BulkResult =
        apply(threads) { thread ->
            if (thread.status.isTerminal) {
                err(CollabError.InvalidTransition("thread", thread.status.name, "assign"))
            } else {
                ok(thread.assign(assignee))
            }
        }

    fun tagAll(
        threads: List<CommentThread>,
        tag: String,
    ): BulkResult = apply(threads) { ok(it.withTag(tag)) }

    fun untagAll(
        threads: List<CommentThread>,
        tag: String,
    ): BulkResult = apply(threads) { ok(it.withoutTag(tag)) }

    fun reprioritiseAll(
        threads: List<CommentThread>,
        priority: Priority,
    ): BulkResult = apply(threads) { ok(it.copy(priority = priority, version = it.version + 1)) }

    fun setDueAll(
        threads: List<CommentThread>,
        dueAtMicros: Long?,
    ): BulkResult = apply(threads) { ok(it.copy(dueAtMicros = dueAtMicros, version = it.version + 1)) }

    /** Selection helpers mirroring review-UI filters. */
    fun selectOpen(threads: List<CommentThread>): List<CommentThread> = threads.filter { it.status.isActive }

    fun selectByAssignee(
        threads: List<CommentThread>,
        assignee: UserId?,
    ): List<CommentThread> = threads.filter { it.assigneeId == assignee }

    fun selectInRange(
        threads: List<CommentThread>,
        range: FrameRange,
    ): List<CommentThread> = threads.filter { it.anchor.range?.overlaps(range) == true }

    fun selectStale(
        threads: List<CommentThread>,
        nowMicros: Long,
        staleAfterMicros: Long,
    ): List<CommentThread> = ReviewMetrics.staleThreads(threads, nowMicros, staleAfterMicros)
}
