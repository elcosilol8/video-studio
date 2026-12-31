package com.rotalex.videostudio.core.engine.collab

/**
 * Concurrent-edit conflict detection. Version vectors decide causality;
 * field-level operations decide whether concurrent edits actually collide;
 * a small operational-transform handles concurrent text edits in a comment.
 */

/** Per-actor logical counters. Immutable; merge is element-wise max. */
data class VersionVector(
    val counters: Map<UserId, Long> = emptyMap(),
) {
    init {
        require(counters.values.all { it >= 0 }) { "counters must not be negative" }
    }

    operator fun get(userId: UserId): Long = counters[userId] ?: 0L

    val totalEvents: Long get() = counters.values.sum()
    val actors: Set<UserId> get() = counters.keys

    fun increment(userId: UserId): VersionVector = VersionVector(counters + (userId to (this[userId] + 1)))

    fun merge(other: VersionVector): VersionVector {
        val keys = counters.keys + other.counters.keys
        return VersionVector(
            keys
                .associateWith { maxOf(this[it], other[it]) }
                .filterValues { it > 0 },
        )
    }

    /** True when every event in [other] is known here. */
    fun dominatesOrEquals(other: VersionVector): Boolean = other.counters.all { (user, count) -> this[user] >= count }

    fun dominates(other: VersionVector): Boolean = dominatesOrEquals(other) && this != other

    /** Neither side knows all of the other's events: truly concurrent. */
    fun isConcurrentWith(other: VersionVector): Boolean = !dominatesOrEquals(other) && !other.dominatesOrEquals(this)

    /** Events in [other] not yet seen here, per actor. */
    fun missingFrom(other: VersionVector): Map<UserId, Long> =
        other.counters
            .mapValues { (user, count) -> count - this[user] }
            .filterValues { it > 0 }

    fun encode(): String =
        counters.entries
            .sortedBy { it.key.value }
            .joinToString(",") { "${it.key.value}:${it.value}" }

    companion object {
        fun decode(text: String): VersionVector? {
            if (text.isBlank()) return VersionVector()
            val map = mutableMapOf<UserId, Long>()
            for (part in text.split(",")) {
                val pieces = part.split(":")
                if (pieces.size != 2) return null
                val count = pieces[1].toLongOrNull() ?: return null
                if (count < 0) return null
                map[UserId(pieces[0])] = count
            }
            return VersionVector(map)
        }
    }
}

enum class EntityKind { THREAD, COMMENT, ROUND, GATE, CHANGE_REQUEST, TIMELINE }

sealed interface EditOperation {
    val entityId: String
    val entityKind: EntityKind
    val actorId: UserId
    val atMicros: Long
    val baseVersion: VersionVector

    data class SetField(
        override val entityId: String,
        override val entityKind: EntityKind,
        val field: String,
        val value: String,
        override val actorId: UserId,
        override val atMicros: Long,
        override val baseVersion: VersionVector,
    ) : EditOperation

    data class AddComment(
        override val entityId: String,
        val commentId: CommentId,
        val body: String,
        override val actorId: UserId,
        override val atMicros: Long,
        override val baseVersion: VersionVector,
    ) : EditOperation {
        override val entityKind = EntityKind.THREAD
    }

    data class DeleteEntity(
        override val entityId: String,
        override val entityKind: EntityKind,
        override val actorId: UserId,
        override val atMicros: Long,
        override val baseVersion: VersionVector,
    ) : EditOperation

    data class MoveAnchor(
        override val entityId: String,
        val newAnchorDescription: String,
        override val actorId: UserId,
        override val atMicros: Long,
        override val baseVersion: VersionVector,
    ) : EditOperation {
        override val entityKind = EntityKind.THREAD
    }
}

enum class ConflictKind {
    SAME_FIELD,
    DELETE_VS_EDIT,
    STATUS_RACE,
    ANCHOR_RACE,
    ASSIGNEE_RACE,
}

enum class ResolutionStrategy { LAST_WRITER_WINS, FIRST_WRITER_WINS, MANUAL, MERGE_BOTH }

data class EditConflict(
    val id: String,
    val entityId: String,
    val entityKind: EntityKind,
    val field: String,
    val kind: ConflictKind,
    val local: EditOperation,
    val remote: EditOperation,
    val suggested: ResolutionStrategy,
) {
    /** Deterministic winner under last-writer-wins (time, then actor id). */
    fun lwwWinner(): EditOperation =
        when {
            local.atMicros != remote.atMicros ->
                if (local.atMicros > remote.atMicros) local else remote
            local.actorId.value != remote.actorId.value ->
                if (local.actorId.value > remote.actorId.value) local else remote
            else -> local
        }
}

object ConflictDetector {
    /**
     * Pairwise detection between two operation batches that were produced
     * concurrently (neither batch's base version includes the other).
     * Causally-ordered pairs never conflict.
     */
    fun detect(
        local: List<EditOperation>,
        remote: List<EditOperation>,
    ): List<EditConflict> {
        val conflicts = mutableListOf<EditConflict>()
        for (a in local) {
            for (b in remote) {
                if (a.entityId != b.entityId || a.entityKind != b.entityKind) continue
                if (a.actorId == b.actorId) continue
                // If one side already saw the other's edit, it is not concurrent.
                // Approximation: base versions that dominate the other's actor
                // counter at its timestamp ordering are treated as causal when
                // the later op's base includes the earlier actor.
                if (isCausallyAfter(a, b) || isCausallyAfter(b, a)) continue
                classify(a, b)?.let { conflicts.add(it) }
            }
        }
        return conflicts.sortedWith(compareBy({ it.entityId }, { it.field }, { it.id }))
    }

    private fun isCausallyAfter(
        op: EditOperation,
        other: EditOperation,
    ): Boolean =
        op.baseVersion[other.actorId] > 0 &&
            op.atMicros > other.atMicros &&
            op.baseVersion.dominatesOrEquals(other.baseVersion.increment(other.actorId))

    private fun classify(
        a: EditOperation,
        b: EditOperation,
    ): EditConflict? {
        fun conflict(
            field: String,
            kind: ConflictKind,
            strategy: ResolutionStrategy,
        ) = EditConflict(
            id = "conflict-" + StableHash.hex("${a.entityId}|$field|${a.actorId}|${b.actorId}|${a.atMicros}|${b.atMicros}").take(12),
            entityId = a.entityId,
            entityKind = a.entityKind,
            field = field,
            kind = kind,
            local = a,
            remote = b,
            suggested = strategy,
        )
        return when {
            a is EditOperation.DeleteEntity && b !is EditOperation.DeleteEntity ->
                conflict("*", ConflictKind.DELETE_VS_EDIT, ResolutionStrategy.MANUAL)
            b is EditOperation.DeleteEntity && a !is EditOperation.DeleteEntity ->
                conflict("*", ConflictKind.DELETE_VS_EDIT, ResolutionStrategy.MANUAL)
            a is EditOperation.SetField && b is EditOperation.SetField && a.field == b.field -> {
                if (a.value == b.value) {
                    null // same write, no conflict
                } else {
                    when (a.field) {
                        "status" -> conflict(a.field, ConflictKind.STATUS_RACE, ResolutionStrategy.MANUAL)
                        "assigneeId" -> conflict(a.field, ConflictKind.ASSIGNEE_RACE, ResolutionStrategy.LAST_WRITER_WINS)
                        "tags" -> conflict(a.field, ConflictKind.SAME_FIELD, ResolutionStrategy.MERGE_BOTH)
                        else -> conflict(a.field, ConflictKind.SAME_FIELD, ResolutionStrategy.LAST_WRITER_WINS)
                    }
                }
            }
            a is EditOperation.MoveAnchor && b is EditOperation.MoveAnchor ->
                if (a.newAnchorDescription == b.newAnchorDescription) {
                    null
                } else {
                    conflict("anchor", ConflictKind.ANCHOR_RACE, ResolutionStrategy.MANUAL)
                }
            // AddComment vs AddComment / SetField on other fields merges cleanly.
            else -> null
        }
    }

    /** Applies a resolution strategy, returning the winning operation(s). */
    fun resolve(
        conflict: EditConflict,
        strategy: ResolutionStrategy,
    ): List<EditOperation> =
        when (strategy) {
            ResolutionStrategy.LAST_WRITER_WINS -> listOf(conflict.lwwWinner())
            ResolutionStrategy.FIRST_WRITER_WINS ->
                listOf(if (conflict.lwwWinner() == conflict.local) conflict.remote else conflict.local)
            ResolutionStrategy.MERGE_BOTH -> listOf(conflict.local, conflict.remote)
            ResolutionStrategy.MANUAL -> emptyList()
        }

    /**
     * Three-way field merge for a string field. Returns merged value plus
     * whether a human must decide.
     */
    data class FieldMerge(
        val value: String,
        val needsManual: Boolean,
        val source: String,
    )

    fun mergeField(
        base: String,
        local: String,
        remote: String,
    ): FieldMerge =
        when {
            local == remote -> FieldMerge(local, false, "both-same")
            local == base -> FieldMerge(remote, false, "remote-only")
            remote == base -> FieldMerge(local, false, "local-only")
            else -> FieldMerge(local, true, "both-changed")
        }

    /** Set merge (tags): additions from both sides, removals honoured. */
    fun mergeSets(
        base: Set<String>,
        local: Set<String>,
        remote: Set<String>,
    ): Set<String> {
        val added = (local - base) + (remote - base)
        val removed = (base - local) + (base - remote)
        return (base + added - removed).toSortedSet()
    }
}

/** Concurrent text edits inside one comment body (operational transform). */
sealed interface TextOp {
    val actorId: UserId

    data class Insert(
        val position: Int,
        val text: String,
        override val actorId: UserId,
    ) : TextOp {
        init {
            require(position >= 0 && text.isNotEmpty()) { "invalid insert" }
        }
    }

    data class Delete(
        val position: Int,
        val length: Int,
        override val actorId: UserId,
    ) : TextOp {
        // Length 0 is the transformed no-op (already deleted by the other side).
        init {
            require(position >= 0 && length >= 0) { "invalid delete" }
        }
    }
}

object TextTransform {
    fun apply(
        document: String,
        op: TextOp,
    ): String =
        when (op) {
            is TextOp.Insert -> {
                val pos = op.position.coerceIn(0, document.length)
                document.substring(0, pos) + op.text + document.substring(pos)
            }
            is TextOp.Delete -> {
                val start = op.position.coerceIn(0, document.length)
                val end = (op.position + op.length).coerceIn(start, document.length)
                document.removeRange(start, end)
            }
        }

    /**
     * Transforms [op] so it can apply after [against] has been applied.
     * Tie-break at equal insert positions: lower actor id goes first, which
     * makes both replicas converge to the same document.
     */
    fun transform(
        op: TextOp,
        against: TextOp,
    ): TextOp =
        when {
            op is TextOp.Insert && against is TextOp.Insert ->
                when {
                    against.position < op.position -> op.copy(position = op.position + against.text.length)
                    against.position == op.position && against.actorId.value < op.actorId.value ->
                        op.copy(position = op.position + against.text.length)
                    else -> op
                }
            op is TextOp.Insert && against is TextOp.Delete -> {
                val deleteEnd = against.position + against.length
                when {
                    op.position <= against.position -> op
                    op.position >= deleteEnd -> op.copy(position = op.position - against.length)
                    else -> op.copy(position = against.position) // inside deleted span: clamp
                }
            }
            op is TextOp.Delete && against is TextOp.Insert ->
                if (against.position <= op.position) {
                    op.copy(position = op.position + against.text.length)
                } else {
                    op
                }
            op is TextOp.Delete && against is TextOp.Delete -> {
                val aStart = op.position
                val aEnd = op.position + op.length
                val bStart = against.position
                val bEnd = against.position + against.length
                val overlap = (minOf(aEnd, bEnd) - maxOf(aStart, bStart)).coerceAtLeast(0)
                val newLength = (op.length - overlap).coerceAtLeast(0)
                // Remaining chars are [aStart,bStart) and [bEnd,aEnd); after the
                // other delete they become contiguous starting at:
                val newPosition =
                    when {
                        aEnd <= bStart -> aStart // entirely before
                        aStart >= bEnd -> aStart - against.length // entirely after
                        aStart < bStart -> aStart // straddles start
                        else -> bStart // starts inside other
                    }
                op.copy(position = newPosition.coerceAtLeast(0), length = newLength)
            }
            else -> op
        }

    /** True when a transformed delete has nothing left to delete in [document]. */
    fun isNoOp(
        op: TextOp,
        document: String,
    ): Boolean =
        when (op) {
            is TextOp.Insert -> op.text.isEmpty()
            is TextOp.Delete -> op.length == 0 || op.position >= document.length
        }

    /** Applies two concurrent ops in both orders; documents must converge. */
    fun converge(
        document: String,
        a: TextOp,
        b: TextOp,
    ): Pair<String, String> {
        val left = apply(apply(document, a), transform(b, a))
        val right = apply(apply(document, b), transform(a, b))
        return left to right
    }
}
