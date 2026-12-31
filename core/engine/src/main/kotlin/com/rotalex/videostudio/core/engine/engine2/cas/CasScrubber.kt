package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * CAS integrity scrubbing and migration planning.
 *
 * Scrubbing re-verifies stored bytes against their recorded digests on a
 * schedule, so bit-rot is found by the engine instead of by a customer.
 * Migration planning turns a legacy inventory into a re-render plan:
 * legacy entries are never converted in place (their identity is
 * unprovable — that is why v2 exists), they are scheduled for re-render
 * under v2 keys and then purged.
 */

data class ScrubFinding(
    val digest: String,
    val shortRef: String,
    val status: Status,
    val detail: String,
) {
    enum class Status { OK, CORRUPT, MISSING, SIZE_MISMATCH }
}

data class ScrubReport(
    val at: LogicalTime,
    val findings: List<ScrubFinding>,
    val bytesChecked: Long,
) {
    val okCount: Int get() = findings.count { it.status == ScrubFinding.Status.OK }
    val corrupt: List<ScrubFinding> get() = findings.filter { it.status == ScrubFinding.Status.CORRUPT }
    val missing: List<ScrubFinding> get() = findings.filter { it.status == ScrubFinding.Status.MISSING }
    val healthy: Boolean get() =
        corrupt.isEmpty() &&
            missing.isEmpty() &&
            findings.none { it.status == ScrubFinding.Status.SIZE_MISMATCH }

    fun render(): String =
        buildString {
            appendLine("scrub at=${at.millis} checked=${findings.size} ok=$okCount bytes=$bytesChecked healthy=$healthy")
            findings
                .filter { it.status != ScrubFinding.Status.OK }
                .forEach { appendLine("  ${it.status} ${it.shortRef} ${it.detail}") }
        }
}

class CasScrubber(
    private val store: CasStore,
) {
    /**
     * Verify up to [maxEntries] entries, oldest-accessed first (they are
     * the ones nobody would notice rotting). [now] is used for access
     * bookkeeping; verification reads through the store so integrity
     * failures surface as typed errors.
     */
    fun scrub(
        now: LogicalTime,
        maxEntries: Int = Int.MAX_VALUE,
    ): ScrubReport {
        val metas =
            store
                .list()
                .sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest }))
                .take(maxEntries)
        val findings = mutableListOf<ScrubFinding>()
        var bytesChecked = 0L
        for (meta in metas) {
            when (val outcome = store.get(meta.key, now)) {
                is com.rotalex.videostudio.core.engine.engine2.core.Outcome.Ok -> {
                    bytesChecked += outcome.value.size
                    if (outcome.value.size.toLong() != meta.sizeBytes) {
                        findings +=
                            ScrubFinding(
                                meta.key.digest,
                                meta.key.shortRef(),
                                ScrubFinding.Status.SIZE_MISMATCH,
                                "expected ${meta.sizeBytes} bytes, got ${outcome.value.size}",
                            )
                    } else {
                        findings += ScrubFinding(meta.key.digest, meta.key.shortRef(), ScrubFinding.Status.OK, "")
                    }
                }
                is com.rotalex.videostudio.core.engine.engine2.core.Outcome.Err -> {
                    val status =
                        when (outcome.error.code) {
                            "cas_corrupt" -> ScrubFinding.Status.CORRUPT
                            "cas_miss" -> ScrubFinding.Status.MISSING
                            else -> ScrubFinding.Status.CORRUPT
                        }
                    findings += ScrubFinding(meta.key.digest, meta.key.shortRef(), status, outcome.error.message)
                }
            }
        }
        return ScrubReport(now, findings, bytesChecked)
    }
}

/** One legacy entry that must be re-rendered under a v2 identity. */
data class MigrationItem(
    val legacyKey: String,
    val shape: LegacyShape,
    val sizeBytes: Long,
    val targetKey: CasKeyV2?,
    val action: Action,
) {
    enum class Action { RERENDER, PURGE_ONLY, NEEDS_IDENTITY }
}

data class MigrationPlan(
    val items: List<MigrationItem>,
    val totalLegacyBytes: Long,
) {
    val rerenderCount: Int get() = items.count { it.action == MigrationItem.Action.RERENDER }
    val purgeCount: Int get() = items.count { it.action == MigrationItem.Action.PURGE_ONLY }
    val blockedCount: Int get() = items.count { it.action == MigrationItem.Action.NEEDS_IDENTITY }

    fun render(): String =
        buildString {
            appendLine(
                "migration plan items=${items.size} rerender=$rerenderCount purge=$purgeCount " +
                    "blocked=$blockedCount legacyBytes=$totalLegacyBytes",
            )
            for (item in items) {
                appendLine(
                    "  ${item.action} shape=${item.shape.code} size=${item.sizeBytes} " +
                        "legacy=${item.legacyKey.take(60)}" +
                        (item.targetKey?.let { " -> ${it.shortRef()}" } ?: ""),
                )
            }
        }
}

object MigrationPlanner {
    /**
     * Plan migration of a legacy inventory. [identityFor] supplies the v2
     * identity a legacy entry should be re-rendered under, when the caller
     * can prove it (e.g. from the project manifest). Without a proven
     * identity the item is blocked, never guessed: guessing account or
     * density is exactly the v1 bug.
     */
    fun plan(
        legacyEntries: List<Pair<String, Long>>,
        identityFor: (String) -> CasKeyV2?,
        purgeUnreferenced: Boolean,
    ): MigrationPlan {
        val items =
            legacyEntries
                .map { (rawKey, size) ->
                    val target = identityFor(rawKey)
                    val action =
                        when {
                            target != null -> MigrationItem.Action.RERENDER
                            purgeUnreferenced -> MigrationItem.Action.PURGE_ONLY
                            else -> MigrationItem.Action.NEEDS_IDENTITY
                        }
                    MigrationItem(rawKey, classifyLegacy(rawKey), size, target, action)
                }.sortedWith(compareBy({ it.action.ordinal }, { it.legacyKey }))
        return MigrationPlan(items, legacyEntries.sumOf { it.second })
    }
}

/**
 * Chunk manifest codec: the durable record of a render's chunks, in
 * canonical text form that diffs cleanly and verifies by digest.
 */
object ManifestCodec {
    fun encode(manifest: RenderManifest): String {
        val w =
            com.rotalex.videostudio.core.engine.engine2.core
                .CanonicalWriter()
                .field("id", manifest.id)
                .field("account", manifest.account.value)
                .field("project", manifest.project.value)
                .field("created", manifest.createdAt.millis)
                .list("chunk", manifest.chunkDigests)
        val body = w.build()
        val digest =
            com.rotalex.videostudio.core.engine.engine2.core.Hashing
                .sha256Hex(body)
        return body + "digest=64:" + digest + ";"
    }

    fun decode(text: String): RenderManifest? {
        val parsed =
            com.rotalex.videostudio.core.engine.engine2.core.CanonicalReader
                .parse(text.trim())
                ?: return null
        val f = parsed.fields
        val digest = f["digest"] ?: return null
        // Re-encode without digest and compare.
        val body = text.trim().removeSuffix("digest=64:$digest;")
        if (com.rotalex.videostudio.core.engine.engine2.core.Hashing
                .sha256Hex(body) != digest
        ) {
            return null
        }
        val id = f["id"] ?: return null
        val account = f["account"]?.let { AccountId.parse(it).valueOrNull() } ?: return null
        val project = f["project"]?.let { ProjectId.parse(it).valueOrNull() } ?: return null
        val created = f["created"]?.toLongOrNull() ?: return null
        val count = f["chunk_n"]?.toIntOrNull() ?: return null
        val chunks = (0 until count).map { f["chunk_$it"] ?: return null }
        if (chunks.any { it.length != 64 }) return null
        return RenderManifest(id, account, project, chunks, LogicalTime(created))
    }
}
