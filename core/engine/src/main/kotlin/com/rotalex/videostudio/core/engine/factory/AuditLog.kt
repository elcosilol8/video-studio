package com.rotalex.videostudio.core.engine.factory

enum class AuditCategory {
    ACCOUNT,
    MEMBERSHIP,
    ROLE,
    BILLING,
    QUOTA,
    PROJECT,
    VIDEO,
    TEMPLATE,
    SHARING,
    API_KEY,
    AI,
    SECURITY,
    EXPORT,
    IMPORT,
    PUBLISH,
}

data class AuditEvent(
    val id: String,
    val accountId: String,
    val actorUserId: String?,
    val actorKind: String,
    val category: AuditCategory,
    val action: String,
    val resourceId: String?,
    val summary: String,
    val metadata: Map<String, String> = emptyMap(),
    val atEpochSec: Long,
    val previousHash: String,
    val hash: String,
) {
    fun canonical(): String =
        listOf(
            id,
            accountId,
            actorUserId ?: "-",
            actorKind,
            category.name,
            action,
            resourceId ?: "-",
            summary,
            atEpochSec.toString(),
            previousHash,
            metadata.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" },
        ).joinToString("|")

    fun verifyHash(): Boolean = fnv1a64Hex(canonical()) == hash

    fun renderLine(): String =
        "${FactoryTime.formatEpochSec(atEpochSec)} [$category] $action " +
            "by ${actorUserId ?: actorKind}: $summary"
}

/**
 * Append-only audit trail with a hash chain: each event commits to the
 * previous hash, so tampering with history breaks verification. The chain
 * is deterministic given the event sequence.
 */
class AuditLog(
    private val ids: IdFactory,
) {
    private val events = mutableListOf<AuditEvent>()

    fun record(
        accountId: String,
        actorUserId: String?,
        actorKind: String = "user",
        category: AuditCategory,
        action: String,
        resourceId: String?,
        summary: String,
        metadata: Map<String, String> = emptyMap(),
        atEpochSec: Long,
    ): AuditEvent {
        val previousHash = events.lastOrNull()?.hash ?: GENESIS_HASH
        val draft =
            AuditEvent(
                id = ids.next(IdKind.AUDIT),
                accountId = accountId,
                actorUserId = actorUserId,
                actorKind = actorKind,
                category = category,
                action = action,
                resourceId = resourceId,
                summary = summary,
                metadata = metadata,
                atEpochSec = atEpochSec,
                previousHash = previousHash,
                hash = "",
            )
        val sealed = draft.copy(hash = fnv1a64Hex(draft.canonical()))
        events += sealed
        return sealed
    }

    fun all(): List<AuditEvent> = events.toList()

    fun size(): Int = events.size

    /** Verifies hash chain integrity; returns index of first bad event. */
    fun verifyChain(): Int {
        var previousHash = GENESIS_HASH
        for ((index, event) in events.withIndex()) {
            if (event.previousHash != previousHash) return index
            if (!event.verifyHash()) return index
            previousHash = event.hash
        }
        return -1
    }

    data class AuditQuery(
        val accountId: String? = null,
        val actorUserId: String? = null,
        val category: AuditCategory? = null,
        val actionPrefix: String? = null,
        val resourceId: String? = null,
        val fromEpochSec: Long? = null,
        val untilEpochSec: Long? = null,
        val textContains: String? = null,
        val limit: Int = 100,
        val offset: Int = 0,
    ) {
        init {
            require(limit in 1..1000 && offset >= 0) { "invalid paging" }
        }
    }

    fun query(query: AuditQuery): List<AuditEvent> =
        events
            .filter { query.accountId == null || it.accountId == query.accountId }
            .filter { query.actorUserId == null || it.actorUserId == query.actorUserId }
            .filter { query.category == null || it.category == query.category }
            .filter { query.actionPrefix == null || it.action.startsWith(query.actionPrefix) }
            .filter { query.resourceId == null || it.resourceId == query.resourceId }
            .filter { query.fromEpochSec == null || it.atEpochSec >= query.fromEpochSec }
            .filter { query.untilEpochSec == null || it.atEpochSec < query.untilEpochSec }
            .filter {
                query.textContains == null ||
                    it.summary.contains(query.textContains, ignoreCase = true)
            }.sortedByDescending { it.atEpochSec }
            .drop(query.offset)
            .take(query.limit)

    fun countByCategory(accountId: String): Map<AuditCategory, Int> =
        events
            .filter { it.accountId == accountId }
            .groupingBy { it.category }
            .eachCount()

    fun countByActor(accountId: String): Map<String, Int> =
        events
            .filter { it.accountId == accountId }
            .groupingBy { it.actorUserId ?: it.actorKind }
            .eachCount()

    fun exportCsv(accountId: String): String =
        buildString {
            appendLine("at,category,action,actor,resource,summary")
            for (event in events.filter { it.accountId == accountId }) {
                appendLine(
                    listOf(
                        FactoryTime.formatEpochSec(event.atEpochSec),
                        event.category.name,
                        event.action,
                        event.actorUserId ?: event.actorKind,
                        event.resourceId ?: "",
                        event.summary,
                    ).joinToString(",") { TextRules.escapeCsv(it) },
                )
            }
        }

    /** Retention pruning keeps the chain verifiable via a checkpoint hash. */
    fun pruneBefore(cutoffEpochSec: Long): Pair<Int, String> {
        val kept = events.filter { it.atEpochSec >= cutoffEpochSec }
        val removed = events.size - kept.size
        val checkpoint =
            events.lastOrNull { it.atEpochSec < cutoffEpochSec }?.hash
                ?: GENESIS_HASH
        events.clear()
        events.addAll(kept)
        return removed to checkpoint
    }

    companion object {
        const val GENESIS_HASH: String = "0000000000000000"
    }
}
