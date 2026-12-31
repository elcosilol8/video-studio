package com.rotalex.videostudio.core.engine.web

/** Collaborative editing operations (#91): a small operation log with
 *  last-writer-wins per clip property and version vectors, enough for the
 *  web editor's presence + optimistic model. The server remains the
 *  serializer (document version + If-Match); this resolves what the client
 *  shows while edits are in flight. */
sealed interface CollabOp {
    val opId: String
    val actorId: String
    val atMs: Long
    val baseVersion: Long

    data class MoveClip(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clipId: String,
        val toFrame: Long,
        val toTrackId: String?,
    ) : CollabOp

    data class TrimClip(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clipId: String,
        val edge: TimelineOps.Edge,
        val toFrame: Long,
    ) : CollabOp

    data class SetProperty(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clipId: String,
        val property: String,
        val value: Double,
    ) : CollabOp

    data class AddClip(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clip: Clip,
    ) : CollabOp

    data class RemoveClip(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clipId: String,
    ) : CollabOp

    data class RenameClip(
        override val opId: String,
        override val actorId: String,
        override val atMs: Long,
        override val baseVersion: Long,
        val clipId: String,
        val name: String,
    ) : CollabOp
}

object CollabOps {
    fun apply(
        doc: TimelineDocument,
        op: CollabOp,
    ): EditResult =
        when (op) {
            is CollabOp.MoveClip -> TimelineOps.moveClip(doc, op.clipId, op.toFrame, op.toTrackId)
            is CollabOp.TrimClip -> TimelineOps.trimClip(doc, op.clipId, op.edge, op.toFrame)
            is CollabOp.AddClip -> TimelineOps.addClip(doc, op.clip)
            is CollabOp.RemoveClip -> TimelineOps.removeClips(doc, setOf(op.clipId))
            is CollabOp.RenameClip -> {
                val clip = doc.clip(op.clipId)
                if (clip == null) {
                    EditResult.reject(doc, "unknown clip")
                } else {
                    EditResult.ok(
                        doc.copy(
                            clips =
                                doc.clips.map {
                                    if (it.id == op.clipId) it.copy(name = op.name) else it
                                },
                        ),
                        listOf(op.clipId),
                    )
                }
            }
            is CollabOp.SetProperty -> {
                val schema = PropertyCatalog.byId(op.property)
                val clip = doc.clip(op.clipId)
                when {
                    schema == null -> EditResult.reject(doc, "unknown property")
                    clip == null -> EditResult.reject(doc, "unknown clip")
                    else -> {
                        val updated =
                            InspectorModel
                                .applyValue(
                                    listOf(clip),
                                    schema,
                                    op.value,
                                    clip.startFrame,
                                    keyframeMode = false,
                                ).first()
                        EditResult.ok(
                            doc.copy(
                                clips =
                                    doc.clips.map {
                                        if (it.id == op.clipId) updated else it
                                    },
                            ),
                            listOf(op.clipId),
                        )
                    }
                }
            }
        }

    /** Which clip an op touches, for conflict detection. */
    fun targetClip(op: CollabOp): String =
        when (op) {
            is CollabOp.MoveClip -> op.clipId
            is CollabOp.TrimClip -> op.clipId
            is CollabOp.SetProperty -> op.clipId
            is CollabOp.AddClip -> op.clip.id
            is CollabOp.RemoveClip -> op.clipId
            is CollabOp.RenameClip -> op.clipId
        }

    fun kind(op: CollabOp): String =
        when (op) {
            is CollabOp.MoveClip -> "move"
            is CollabOp.TrimClip -> "trim"
            is CollabOp.SetProperty -> "property:${op.property}"
            is CollabOp.AddClip -> "add"
            is CollabOp.RemoveClip -> "remove"
            is CollabOp.RenameClip -> "rename"
        }

    /** Two ops conflict when they touch the same clip in incompatible ways.
     *  Property edits to different properties compose; geometry edits do not. */
    fun conflicts(
        a: CollabOp,
        b: CollabOp,
    ): Boolean {
        if (targetClip(a) != targetClip(b)) return false
        if (a is CollabOp.SetProperty && b is CollabOp.SetProperty) {
            return a.property == b.property
        }
        if (a is CollabOp.RenameClip && b is CollabOp.RenameClip) return true
        if (a is CollabOp.SetProperty || b is CollabOp.SetProperty) return false
        if (a is CollabOp.RenameClip || b is CollabOp.RenameClip) return false
        return true
    }

    /** Deterministic winner: later timestamp, then actor id, then op id. */
    fun winner(
        a: CollabOp,
        b: CollabOp,
    ): CollabOp =
        compareBy<CollabOp> { it.atMs }
            .thenBy { it.actorId }
            .thenBy { it.opId }
            .let { if (it.compare(a, b) >= 0) a else b }

    data class MergeResult(
        val document: TimelineDocument,
        val applied: List<CollabOp>,
        val dropped: List<CollabOp>,
        val rejected: List<CollabOp>,
    )

    /** Merges two op batches made against the same base version. */
    fun merge(
        base: TimelineDocument,
        local: List<CollabOp>,
        remote: List<CollabOp>,
    ): MergeResult {
        val dropped = mutableListOf<CollabOp>()
        val survivingLocal =
            local.filter { l ->
                val rival = remote.firstOrNull { conflicts(l, it) }
                when {
                    rival == null -> true
                    winner(l, rival) == l -> {
                        dropped += rival
                        true
                    }
                    else -> {
                        dropped += l
                        false
                    }
                }
            }
        val survivingRemote = remote.filter { it !in dropped }
        var doc = base
        val applied = mutableListOf<CollabOp>()
        val rejected = mutableListOf<CollabOp>()
        // Remote first (server order), then local survivors rebased on top.
        for (op in survivingRemote + survivingLocal) {
            val result = apply(doc, op)
            if (result.applied) {
                doc = result.document
                applied += op
            } else {
                rejected += op
            }
        }
        return MergeResult(doc, applied, dropped, rejected)
    }
}

class VersionVector {
    private val counters = mutableMapOf<String, Long>()

    fun increment(actorId: String): Long {
        val next = (counters[actorId] ?: 0) + 1
        counters[actorId] = next
        return next
    }

    fun get(actorId: String): Long = counters[actorId] ?: 0

    fun merge(other: VersionVector) {
        for ((actor, count) in other.counters) {
            counters[actor] = maxOf(counters[actor] ?: 0, count)
        }
    }

    fun dominates(other: VersionVector): Boolean =
        other.counters.all { (actor, count) -> get(actor) >= count } &&
            counters.any { (actor, count) -> count > other.get(actor) }

    fun concurrentWith(other: VersionVector): Boolean = !dominates(other) && !other.dominates(this) && counters != other.counters

    fun snapshot(): Map<String, Long> = counters.toMap()
}

class OpLog(
    val capacity: Int = 1000,
) {
    private val ops = ArrayDeque<CollabOp>()
    private val seen = mutableSetOf<String>()

    fun append(op: CollabOp): Boolean {
        if (op.opId in seen) return false
        seen += op.opId
        ops.addLast(op)
        while (ops.size > capacity) {
            val removed = ops.removeFirst()
            seen.remove(removed.opId)
        }
        return true
    }

    fun since(version: Long): List<CollabOp> = ops.filter { it.baseVersion >= version }

    fun byActor(actorId: String): List<CollabOp> = ops.filter { it.actorId == actorId }

    fun size() = ops.size
}
