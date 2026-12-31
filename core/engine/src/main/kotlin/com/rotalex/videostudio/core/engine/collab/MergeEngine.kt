package com.rotalex.videostudio.core.engine.collab

/**
 * Three-way merge of review state edited offline on two replicas. Comments
 * union by id, scalar fields merge against the common base, and anything
 * genuinely ambiguous is reported instead of guessed.
 */

data class MergeConflict(
    val entityId: String,
    val field: String,
    val base: String,
    val local: String,
    val remote: String,
)

data class MergeResult<T>(
    val merged: T,
    val conflicts: List<MergeConflict>,
) {
    val clean: Boolean get() = conflicts.isEmpty()
}

object MergeEngine {
    fun mergeThread(
        base: CommentThread,
        local: CommentThread,
        remote: CommentThread,
    ): MergeResult<CommentThread> {
        require(base.id == local.id && base.id == remote.id) { "thread id mismatch" }
        val conflicts = mutableListOf<MergeConflict>()

        fun field(
            name: String,
            b: String,
            l: String,
            r: String,
        ): String {
            val merge = ConflictDetector.mergeField(b, l, r)
            if (merge.needsManual) conflicts.add(MergeConflict(base.id.value, name, b, l, r))
            return merge.value
        }

        val title = field("title", base.title, local.title, remote.title)
        val statusName = field("status", base.status.name, local.status.name, remote.status.name)
        val status = ThreadStatus.entries.first { it.name == statusName }
        val assigneeName =
            field(
                "assigneeId",
                base.assigneeId?.value ?: "",
                local.assigneeId?.value ?: "",
                remote.assigneeId?.value ?: "",
            )
        val priorityName = field("priority", base.priority.name, local.priority.name, remote.priority.name)
        val anchorText =
            field(
                "anchor",
                AnchorCodec.encodeToString(base.anchor),
                AnchorCodec.encodeToString(local.anchor),
                AnchorCodec.encodeToString(remote.anchor),
            )
        val anchor = AnchorCodec.decodeFromString(anchorText) ?: base.anchor

        val comments = mergeComments(base.comments, local.comments, remote.comments, conflicts, base.id.value)
        val tags = ConflictDetector.mergeSets(base.tags, local.tags, remote.tags)

        // Resolution metadata follows whichever side resolved.
        val resolvedSource =
            when {
                status != ThreadStatus.RESOLVED -> null
                local.status == ThreadStatus.RESOLVED -> local
                remote.status == ThreadStatus.RESOLVED -> remote
                else -> base
            }

        val merged =
            base.copy(
                title = title,
                status = status,
                anchor = anchor,
                priority = Priority.parse(priorityName) ?: base.priority,
                assigneeId = assigneeName.takeIf { it.isNotEmpty() }?.let { UserId(it) },
                tags = tags,
                comments = comments,
                resolvedBy = resolvedSource?.resolvedBy,
                resolvedAtMicros = resolvedSource?.resolvedAtMicros,
                orphaned = local.orphaned || remote.orphaned,
                version = maxOf(local.version, remote.version) + 1,
            )
        return MergeResult(merged, conflicts)
    }

    /**
     * Comment union: new comments from both sides survive; edits to the same
     * comment merge by version (higher wins, tie with different body is a
     * conflict); deletions win over no-change but conflict with edits.
     */
    fun mergeComments(
        base: List<Comment>,
        local: List<Comment>,
        remote: List<Comment>,
        conflicts: MutableList<MergeConflict> = mutableListOf(),
        entityId: String = "",
    ): List<Comment> {
        val baseById = base.associateBy { it.id }
        val localById = local.associateBy { it.id }
        val remoteById = remote.associateBy { it.id }
        val allIds = baseById.keys + localById.keys + remoteById.keys
        val merged = mutableListOf<Comment>()
        for (id in allIds) {
            val b = baseById[id]
            val l = localById[id]
            val r = remoteById[id]
            when {
                l == null && r == null -> Unit // deleted on both sides
                b == null && l != null && r == null -> merged.add(l)
                b == null && l == null && r != null -> merged.add(r)
                b == null && l != null && r != null -> {
                    if (l.body == r.body) {
                        merged.add(mergeReactions(l, r))
                    } else {
                        conflicts.add(MergeConflict(entityId, "comment:${id.value}", "", l.body, r.body))
                        merged.add(mergeReactions(l, r))
                    }
                }
                b != null && l == null && r != null -> {
                    if (r == b) {
                        Unit // deleted locally, untouched remotely
                    } else {
                        conflicts.add(MergeConflict(entityId, "comment:${id.value}", b.body, "<deleted>", r.body))
                        merged.add(r)
                    }
                }
                b != null && l != null && r == null -> {
                    if (l == b) {
                        Unit
                    } else {
                        conflicts.add(MergeConflict(entityId, "comment:${id.value}", b.body, l.body, "<deleted>"))
                        merged.add(l)
                    }
                }
                b != null && l != null && r != null -> {
                    val winner =
                        when {
                            l.body == r.body -> mergeReactions(l, r)
                            l.body == b.body -> mergeReactions(r, l)
                            r.body == b.body -> mergeReactions(l, r)
                            l.version != r.version ->
                                if (l.version > r.version) mergeReactions(l, r) else mergeReactions(r, l)
                            else -> {
                                conflicts.add(MergeConflict(entityId, "comment:${id.value}", b.body, l.body, r.body))
                                mergeReactions(l, r)
                            }
                        }
                    merged.add(winner.copy(deleted = l.deleted || r.deleted))
                }
            }
        }
        return merged.sortedWith(compareBy({ it.createdAtMicros }, { it.id.value }))
    }

    private fun mergeReactions(
        primary: Comment,
        other: Comment,
    ): Comment {
        val union =
            (primary.reactions + other.reactions)
                .distinctBy { it.userId to it.emoji }
                .sortedWith(compareBy({ it.atMicros }, { it.userId.value }, { it.emoji }))
        val attachments = (primary.attachments + other.attachments).distinctBy { it.id }
        return primary.copy(reactions = union, attachments = attachments)
    }

    fun mergeRound(
        base: ReviewRound,
        local: ReviewRound,
        remote: ReviewRound,
    ): MergeResult<ReviewRound> {
        require(base.id == local.id && base.id == remote.id) { "round id mismatch" }
        val conflicts = mutableListOf<MergeConflict>()
        // Participant decisions: a decision beats pending; two different
        // decisions conflict and the later timestamp wins provisionally.
        val participants =
            (
                base.participants.map { it.userId } +
                    local.participants.map { it.userId } + remote.participants.map { it.userId }
            ).distinct()
                .mapNotNull { userId ->
                    val b = base.participant(userId)
                    val l = local.participant(userId)
                    val r = remote.participant(userId)
                    when {
                        l == null -> r
                        r == null -> l
                        l.decision == r.decision -> if ((l.respondedAtMicros ?: 0) >= (r.respondedAtMicros ?: 0)) l else r
                        l.decision == ParticipantDecision.PENDING -> r
                        r.decision == ParticipantDecision.PENDING -> l
                        else -> {
                            conflicts.add(
                                MergeConflict(
                                    base.id.value,
                                    "decision:${userId.value}",
                                    b?.decision?.name ?: "PENDING",
                                    l.decision.name,
                                    r.decision.name,
                                ),
                            )
                            if ((l.respondedAtMicros ?: 0) >= (r.respondedAtMicros ?: 0)) l else r
                        }
                    }
                }
        val statusMerge = ConflictDetector.mergeField(base.status.name, local.status.name, remote.status.name)
        if (statusMerge.needsManual) {
            conflicts.add(MergeConflict(base.id.value, "status", base.status.name, local.status.name, remote.status.name))
        }
        val merged =
            base.copy(
                status = RoundStatus.entries.first { it.name == statusMerge.value },
                participants = participants,
                threadIds = local.threadIds + remote.threadIds,
                deadlineMicros =
                    listOfNotNull(local.deadlineMicros, remote.deadlineMicros).minOrNull()
                        ?: base.deadlineMicros,
            )
        return MergeResult(merged, conflicts)
    }

    /** Gate approvals union; latest record per approver wins at evaluation. */
    fun mergeGate(
        base: ApprovalGate,
        local: ApprovalGate,
        remote: ApprovalGate,
    ): MergeResult<ApprovalGate> {
        require(base.id == local.id && base.id == remote.id) { "gate id mismatch" }
        val approvals =
            (local.approvals + remote.approvals)
                .distinctBy { Triple(it.userId, it.atMicros, it.decision) }
                .sortedWith(compareBy({ it.atMicros }, { it.userId.value }))
        val approvers = (local.approvers + remote.approvers).distinctBy { it.userId }
        return MergeResult(base.copy(approvals = approvals, approvers = approvers), emptyList())
    }

    data class ReplicaMerge(
        val threads: List<CommentThread>,
        val rounds: List<ReviewRound>,
        val conflicts: List<MergeConflict>,
    )

    /** Merges whole replica snapshots against their common base. */
    fun mergeReplicas(
        baseThreads: List<CommentThread>,
        localThreads: List<CommentThread>,
        remoteThreads: List<CommentThread>,
        baseRounds: List<ReviewRound>,
        localRounds: List<ReviewRound>,
        remoteRounds: List<ReviewRound>,
    ): ReplicaMerge {
        val conflicts = mutableListOf<MergeConflict>()
        val baseT = baseThreads.associateBy { it.id }
        val localT = localThreads.associateBy { it.id }
        val remoteT = remoteThreads.associateBy { it.id }
        val threads =
            (baseT.keys + localT.keys + remoteT.keys)
                .mapNotNull { id ->
                    val b = baseT[id]
                    val l = localT[id]
                    val r = remoteT[id]
                    when {
                        l == null -> r
                        r == null -> l
                        b == null -> {
                            val result = mergeThread(l, l, r)
                            conflicts.addAll(result.conflicts)
                            result.merged
                        }
                        else -> {
                            val result = mergeThread(b, l, r)
                            conflicts.addAll(result.conflicts)
                            result.merged
                        }
                    }
                }.sortedBy { it.id.value }

        val baseR = baseRounds.associateBy { it.id }
        val localR = localRounds.associateBy { it.id }
        val remoteR = remoteRounds.associateBy { it.id }
        val rounds =
            (baseR.keys + localR.keys + remoteR.keys)
                .mapNotNull { id ->
                    val b = baseR[id]
                    val l = localR[id]
                    val r = remoteR[id]
                    when {
                        l == null -> r
                        r == null -> l
                        b == null -> l
                        else -> {
                            val result = mergeRound(b, l, r)
                            conflicts.addAll(result.conflicts)
                            result.merged
                        }
                    }
                }.sortedBy { it.id.value }
        return ReplicaMerge(threads, rounds, conflicts)
    }
}
