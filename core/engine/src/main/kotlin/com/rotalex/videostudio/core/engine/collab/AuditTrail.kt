package com.rotalex.videostudio.core.engine.collab

import java.security.MessageDigest

/**
 * Append-only audit trail with a SHA-256 hash chain. Any tampering with a
 * past entry breaks verification of every later entry. Canonical encoding is
 * sorted-key and locale-free so hashes are stable across machines.
 */

enum class AuditAction {
    THREAD_CREATED,
    THREAD_RESOLVED,
    THREAD_REOPENED,
    THREAD_ARCHIVED,
    COMMENT_POSTED,
    COMMENT_EDITED,
    COMMENT_DELETED,
    THREAD_ASSIGNED,
    ROUND_CREATED,
    ROUND_OPENED,
    ROUND_CLOSED,
    DECISION_RECORDED,
    GATE_APPROVED,
    GATE_REJECTED,
    GATE_PASSED,
    GATE_BLOCKED,
    CHANGE_REQUEST_CREATED,
    CHANGE_REQUEST_TRANSITION,
    PARTICIPANT_INVITED,
    PARTICIPANT_REMOVED,
    ROLE_CHANGED,
    ANCHOR_REMAPPED,
    CONFLICT_DETECTED,
    CONFLICT_RESOLVED,
    EXPORT_GENERATED,
    NOTIFICATION_SENT,
    DIGEST_SENT,
}

data class AuditEntry(
    val seq: Long,
    val id: String,
    val atMicros: Long,
    val actorId: UserId,
    val action: AuditAction,
    val entityKind: EntityKind,
    val entityId: String,
    val videoId: VideoId? = null,
    val details: Map<String, String> = emptyMap(),
    val prevHash: String,
    val hash: String,
) {
    /** Canonical string that [hash] commits to (hash field excluded). */
    fun canonical(): String =
        listOf(
            seq.toString(),
            id,
            atMicros.toString(),
            actorId.value,
            action.name,
            entityKind.name,
            entityId,
            videoId?.value ?: "-",
            details.entries.sortedBy { it.key }.joinToString(";") { "${escape(it.key)}=${escape(it.value)}" },
            prevHash,
        ).joinToString("|")

    fun verifyHash(): Boolean = AuditHash.sha256Hex(canonical()) == hash

    companion object {
        internal fun escape(raw: String): String =
            raw
                .replace("\\", "\\\\")
                .replace("|", "\\p")
                .replace(";", "\\s")
                .replace("=", "\\e")
                .replace("\n", "\\n")
    }
}

object AuditHash {
    fun sha256Hex(text: String): String {
        val digest =
            MessageDigest
                .getInstance("SHA-256")
                .digest(text.encodeToByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    const val GENESIS: String = "genesis"
}

class AuditLog {
    private val entries = mutableListOf<AuditEntry>()

    val size: Int get() = entries.size

    fun all(): List<AuditEntry> = entries.toList()

    fun lastHash(): String = entries.lastOrNull()?.hash ?: AuditHash.GENESIS

    fun headSeq(): Long = entries.lastOrNull()?.seq ?: 0L

    fun append(
        id: String,
        atMicros: Long,
        actorId: UserId,
        action: AuditAction,
        entityKind: EntityKind,
        entityId: String,
        videoId: VideoId? = null,
        details: Map<String, String> = emptyMap(),
    ): AuditEntry {
        require(id.isNotBlank()) { "audit id must not be blank" }
        val prev = lastHash()
        val draft =
            AuditEntry(
                seq = headSeq() + 1,
                id = id,
                atMicros = atMicros,
                actorId = actorId,
                action = action,
                entityKind = entityKind,
                entityId = entityId,
                videoId = videoId,
                details = details,
                prevHash = prev,
                hash = "",
            )
        val sealed = draft.copy(hash = AuditHash.sha256Hex(draft.canonical()))
        entries.add(sealed)
        return sealed
    }

    /** Restores persisted entries after verifying the whole chain. */
    fun restore(persisted: List<AuditEntry>): Outcome<Int> {
        val check = verifyChain(persisted)
        if (!check.valid) return err(CollabError.Validation("audit", check.problem ?: "invalid chain"))
        entries.clear()
        entries.addAll(persisted)
        return ok(persisted.size)
    }

    data class ChainCheck(
        val valid: Boolean,
        val problem: String?,
        val brokenAtSeq: Long?,
    )

    fun verify(): ChainCheck = verifyChain(entries)

    companion object {
        fun verifyChain(chain: List<AuditEntry>): ChainCheck {
            var prevHash = AuditHash.GENESIS
            var prevSeq = 0L
            for (entry in chain) {
                if (entry.seq != prevSeq + 1) {
                    return ChainCheck(false, "seq gap at ${entry.seq}", entry.seq)
                }
                if (entry.prevHash != prevHash) {
                    return ChainCheck(false, "prevHash mismatch at seq ${entry.seq}", entry.seq)
                }
                if (!entry.verifyHash()) {
                    return ChainCheck(false, "hash mismatch at seq ${entry.seq}", entry.seq)
                }
                prevHash = entry.hash
                prevSeq = entry.seq
            }
            return ChainCheck(true, null, null)
        }
    }

    data class AuditQuery(
        val actorId: UserId? = null,
        val action: AuditAction? = null,
        val entityKind: EntityKind? = null,
        val entityId: String? = null,
        val videoId: VideoId? = null,
        val fromMicros: Long? = null,
        val toMicros: Long? = null,
        val limit: Int = 200,
    )

    fun query(query: AuditQuery): List<AuditEntry> =
        entries
            .filter { entry ->
                (query.actorId == null || entry.actorId == query.actorId) &&
                    (query.action == null || entry.action == query.action) &&
                    (query.entityKind == null || entry.entityKind == query.entityKind) &&
                    (query.entityId == null || entry.entityId == query.entityId) &&
                    (query.videoId == null || entry.videoId == query.videoId) &&
                    (query.fromMicros == null || entry.atMicros >= query.fromMicros) &&
                    (query.toMicros == null || entry.atMicros <= query.toMicros)
            }.takeLast(query.limit.coerceAtLeast(0))

    fun historyOf(entityId: String): List<AuditEntry> = entries.filter { it.entityId == entityId }

    fun countsByAction(): Map<AuditAction, Int> = entries.groupingBy { it.action }.eachCount()

    fun countsByActor(): Map<UserId, Int> = entries.groupingBy { it.actorId }.eachCount()

    /** One line per entry, stable format for export/diff. */
    fun exportLines(): List<String> =
        entries.map { entry ->
            listOf(
                entry.seq.toString(),
                entry.atMicros.toString(),
                entry.actorId.value,
                entry.action.name,
                entry.entityKind.name,
                entry.entityId,
                entry.videoId?.value ?: "-",
                entry.hash.take(12),
            ).joinToString("\t")
        }

    /**
     * Splits the log into archive segments of [segmentSize]; each segment
     * records the hash it ends at so segments chain together.
     */
    data class Segment(
        val index: Int,
        val fromSeq: Long,
        val toSeq: Long,
        val endHash: String,
        val entries: List<AuditEntry>,
    )

    fun segments(segmentSize: Int): List<Segment> {
        require(segmentSize > 0) { "segmentSize must be positive" }
        return entries.chunked(segmentSize).mapIndexed { index, chunk ->
            Segment(index, chunk.first().seq, chunk.last().seq, chunk.last().hash, chunk)
        }
    }

    /** Snapshot fingerprint of the whole log for cheap equality checks. */
    fun fingerprint(): String = AuditHash.sha256Hex("${entries.size}|${lastHash()}")
}

/** Retention: audit is never silently dropped; old segments archive whole. */
object AuditRetention {
    data class Plan(
        val archiveSegments: List<Int>,
        val keepFromSeq: Long,
    )

    fun plan(
        log: AuditLog,
        segmentSize: Int,
        keepLastSegments: Int,
    ): Plan {
        require(keepLastSegments >= 1) { "must keep at least one segment live" }
        val segments = log.segments(segmentSize)
        if (segments.size <= keepLastSegments) return Plan(emptyList(), 1L)
        val archive = segments.dropLast(keepLastSegments)
        return Plan(archive.map { it.index }, segments[segments.size - keepLastSegments].fromSeq)
    }
}
