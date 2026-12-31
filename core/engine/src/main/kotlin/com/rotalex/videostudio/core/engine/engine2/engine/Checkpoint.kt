package com.rotalex.videostudio.core.engine.engine2.engine

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalReader
import com.rotalex.videostudio.core.engine.engine2.core.CanonicalWriter
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * Render checkpoints and resume.
 *
 * A long render checkpoints which canonical chunks are done (by CAS
 * digest) so a crash, deploy or preemption resumes from proof, not from
 * memory. The checkpoint is canonical text with a self-digest: tampering
 * or truncation is detected, and a checkpoint whose identity template
 * changed (different params/assets/engine) is rejected instead of
 * resuming into a Franken-render.
 */

data class Checkpoint(
    val jobLabel: String,
    val account: AccountId,
    val project: ProjectId,
    val templateDigest: String,
    val totalRange: FrameRange,
    val completedChunks: Map<String, FrameRange>, // cas digest -> range
    val createdAt: LogicalTime,
    val updatedAt: LogicalTime,
) {
    init {
        require(Hashing.isHex(templateDigest, 64))
        require(completedChunks.keys.all { Hashing.isHex(it, 64) })
    }

    val completedFrames: Long
        get() = FrameRange.totalLength(completedChunks.values.toList())

    val progress: Double
        get() =
            if (totalRange.length == 0L) {
                1.0
            } else {
                completedFrames.toDouble() / totalRange.length.toDouble()
            }

    fun remainingRanges(): List<FrameRange> {
        val done = FrameRange.coalesce(completedChunks.values.toList())
        val remaining = mutableListOf<FrameRange>()
        var cursor = totalRange.start
        for (range in done) {
            val clipped = range.intersect(totalRange) ?: continue
            if (clipped.start > cursor) remaining += FrameRange(cursor, clipped.start)
            cursor = maxOf(cursor, clipped.endExclusive)
        }
        if (cursor < totalRange.endExclusive) remaining += FrameRange(cursor, totalRange.endExclusive)
        return remaining
    }

    val isComplete: Boolean get() = remainingRanges().isEmpty()

    fun withChunk(
        digest: String,
        range: FrameRange,
        now: LogicalTime,
    ): Checkpoint = copy(completedChunks = completedChunks + (digest to range), updatedAt = now)

    fun encode(): String {
        val w =
            CanonicalWriter()
                .field("label", jobLabel)
                .field("account", account.value)
                .field("project", project.value)
                .field("template", templateDigest)
                .field("range", "${totalRange.start}-${totalRange.endExclusive}")
                .field("created", createdAt.millis)
                .field("updated", updatedAt.millis)
        val sorted = completedChunks.entries.sortedBy { it.key }
        w.field("chunks_n", sorted.size)
        sorted.forEachIndexed { i, (digest, range) ->
            w.field("chunk_${i}_digest", digest)
            w.field("chunk_${i}_range", "${range.start}-${range.endExclusive}")
        }
        val body = w.build()
        return body + "digest=64:" + Hashing.sha256Hex(body) + ";"
    }

    companion object {
        fun decode(text: String): Checkpoint? {
            val parsed = CanonicalReader.parse(text.trim()) ?: return null
            val f = parsed.fields
            val digest = f["digest"] ?: return null
            val body = text.trim().removeSuffix("digest=64:$digest;")
            if (Hashing.sha256Hex(body) != digest) return null
            val label = f["label"] ?: return null
            val account = f["account"]?.let { AccountId.parse(it).valueOrNull() } ?: return null
            val project = f["project"]?.let { ProjectId.parse(it).valueOrNull() } ?: return null
            val template = f["template"]?.takeIf { Hashing.isHex(it, 64) } ?: return null
            val rangeParts = f["range"]?.split('-') ?: return null
            val start = rangeParts.getOrNull(0)?.toLongOrNull() ?: return null
            val end = rangeParts.getOrNull(1)?.toLongOrNull() ?: return null
            val created = f["created"]?.toLongOrNull() ?: return null
            val updated = f["updated"]?.toLongOrNull() ?: return null
            val count = f["chunks_n"]?.toIntOrNull() ?: return null
            val chunks = mutableMapOf<String, FrameRange>()
            for (i in 0 until count) {
                val chunkDigest = f["chunk_${i}_digest"] ?: return null
                val chunkRangeParts = f["chunk_${i}_range"]?.split('-') ?: return null
                val cs = chunkRangeParts.getOrNull(0)?.toLongOrNull() ?: return null
                val ce = chunkRangeParts.getOrNull(1)?.toLongOrNull() ?: return null
                if (!Hashing.isHex(chunkDigest, 64) || ce <= cs) return null
                chunks[chunkDigest] = FrameRange(cs, ce)
            }
            if (end <= start) return null
            return Checkpoint(
                label,
                account,
                project,
                template,
                FrameRange(start, end),
                chunks,
                LogicalTime(created),
                LogicalTime(updated),
            )
        }
    }
}

enum class ResumeDecision {
    RESUME,
    START_FRESH_NO_CHECKPOINT,
    REJECT_IDENTITY_CHANGED,
    REJECT_CORRUPT,
    ALREADY_COMPLETE,
}

data class ResumePlan(
    val decision: ResumeDecision,
    val remainingRanges: List<FrameRange>,
    val reusedFrames: Long,
    val explanation: String,
)

object ResumePlanner {
    /**
     * Decide resume vs restart. Identity is the template digest (account,
     * density, params, assets, engine — everything in the CAS key except
     * the frame range). Any change means the old chunks are a different
     * render and must not be reused.
     */
    fun plan(
        checkpointText: String?,
        expectedTemplateDigest: String,
        totalRange: FrameRange,
    ): ResumePlan {
        if (checkpointText == null) {
            return ResumePlan(
                ResumeDecision.START_FRESH_NO_CHECKPOINT,
                listOf(totalRange),
                0,
                "no checkpoint found",
            )
        }
        val checkpoint =
            Checkpoint.decode(checkpointText)
                ?: return ResumePlan(
                    ResumeDecision.REJECT_CORRUPT,
                    listOf(totalRange),
                    0,
                    "checkpoint failed integrity check; starting fresh",
                )
        if (checkpoint.templateDigest != expectedTemplateDigest) {
            return ResumePlan(
                ResumeDecision.REJECT_IDENTITY_CHANGED,
                listOf(totalRange),
                0,
                "render identity changed since checkpoint; old chunks are a different render",
            )
        }
        if (checkpoint.totalRange != totalRange) {
            return ResumePlan(
                ResumeDecision.REJECT_IDENTITY_CHANGED,
                listOf(totalRange),
                0,
                "frame range changed since checkpoint",
            )
        }
        if (checkpoint.isComplete) {
            return ResumePlan(
                ResumeDecision.ALREADY_COMPLETE,
                emptyList(),
                checkpoint.completedFrames,
                "checkpoint proves render complete",
            )
        }
        return ResumePlan(
            ResumeDecision.RESUME,
            checkpoint.remainingRanges(),
            checkpoint.completedFrames,
            "resuming: ${checkpoint.completedFrames}/${totalRange.length} frames proven done",
        )
    }
}

/**
 * Event log for engine operations: append-only, sequence-numbered,
 * canonical rendering. The audit trail behind diagnostics and MCP
 * operations; deterministic because time is logical.
 */
data class EngineEvent(
    val sequence: Long,
    val at: LogicalTime,
    val kind: String,
    val subject: String,
    val detail: Map<String, String>,
) {
    fun canonical(): String {
        val w =
            CanonicalWriter()
                .field("seq", sequence)
                .field("at", at.millis)
                .field("kind", kind)
                .field("subject", subject)
        detail.toSortedMap().forEach { (k, v) -> w.field("d_" + k, v) }
        return w.build()
    }
}

class EventLog(
    private val maxEvents: Int = 100_000,
) {
    init {
        require(maxEvents > 0)
    }

    private val events = ArrayDeque<EngineEvent>()
    private var sequence: Long = 0
    private var dropped: Long = 0

    fun append(
        at: LogicalTime,
        kind: String,
        subject: String,
        detail: Map<String, String> = emptyMap(),
    ): EngineEvent {
        sequence++
        val event = EngineEvent(sequence, at, kind, subject, detail)
        events.addLast(event)
        while (events.size > maxEvents) {
            events.removeFirst()
            dropped++
        }
        return event
    }

    fun all(): List<EngineEvent> = events.toList()

    fun byKind(kind: String): List<EngineEvent> = events.filter { it.kind == kind }

    fun bySubject(subject: String): List<EngineEvent> = events.filter { it.subject == subject }

    fun since(sequence: Long): List<EngineEvent> = events.filter { it.sequence > sequence }

    fun droppedCount(): Long = dropped

    fun lastSequence(): Long = sequence

    fun render(maxEventsToShow: Int = 100): String =
        buildString {
            appendLine("events total=$sequence retained=${events.size} dropped=$dropped")
            events.takeLast(maxEventsToShow).forEach { event ->
                appendLine("  #${event.sequence} at=${event.at.millis} ${event.kind} ${event.subject} ${event.detail}")
            }
        }
}
