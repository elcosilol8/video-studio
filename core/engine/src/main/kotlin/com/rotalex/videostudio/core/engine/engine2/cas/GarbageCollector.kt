package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * CAS garbage collection, wired (residue fix): previously GC existed as a
 * design note but nothing called it, so the cache grew without bound and
 * stale identities accumulated. This collector is a pure planner plus an
 * executor over [CasStore]:
 *
 *  1. Mark: roots are pinned entries, referenced entries, entries named by
 *     live manifests, and entries younger than the grace period.
 *  2. Sweep candidates: everything unmarked, oldest-idle first.
 *  3. Quota pressure: if the store is still above its byte budget after
 *     sweeping garbage, evict least-recently-used unmarked entries until
 *     under budget — but never pinned/referenced/manifest entries.
 *
 * Planning is deterministic: same snapshot + same roots + same clock =>
 * same plan, byte for byte. Dry-run is the default in the CLI; execution
 * re-checks pins/refs at removal time through the store contract.
 */

data class GcPolicy(
    val graceMillis: Long,
    val byteBudget: Long,
    val maxEvictionsPerRun: Int = Int.MAX_VALUE,
    val perAccountByteBudget: Map<String, Long> = emptyMap(),
) {
    init {
        require(graceMillis >= 0)
        require(byteBudget >= 0)
        require(maxEvictionsPerRun > 0)
        require(perAccountByteBudget.values.all { it >= 0 })
    }

    companion object {
        /** One day grace, 20 GiB global budget: the factory default. */
        val DEFAULT = GcPolicy(graceMillis = 86_400_000L, byteBudget = 20L * 1024 * 1024 * 1024)
    }
}

/** A named set of keys that must survive: a published video, a template, a job. */
data class GcRoot(
    val name: String,
    val keys: Set<String>,
) {
    init {
        require(name.isNotBlank())
    }
}

enum class KeepReason { PINNED, REFERENCED, MANIFEST, GRACE_PERIOD }

enum class EvictReason { UNREACHABLE, QUOTA_PRESSURE, ACCOUNT_QUOTA }

data class GcDecision(
    val digest: String,
    val shortRef: String,
    val sizeBytes: Long,
    val keepReason: KeepReason?,
    val evictReason: EvictReason?,
) {
    val evict: Boolean get() = evictReason != null
}

data class GcPlan(
    val plannedAt: LogicalTime,
    val decisions: List<GcDecision>,
    val totalBytesBefore: Long,
    val totalBytesAfter: Long,
    val stillOverBudgetBy: Long,
) {
    val evictions: List<GcDecision> get() = decisions.filter { it.evict }
    val bytesReclaimed: Long get() = evictions.sumOf { it.sizeBytes }
    val kept: List<GcDecision> get() = decisions.filter { !it.evict }

    fun render(): String =
        buildString {
            appendLine("gc plan at=${plannedAt.millis} entries=${decisions.size}")
            appendLine("bytes before=$totalBytesBefore after=$totalBytesAfter reclaimed=$bytesReclaimed")
            if (stillOverBudgetBy > 0) appendLine("WARNING still over budget by $stillOverBudgetBy bytes (roots protected)")
            for (d in evictions) appendLine("evict ${d.shortRef} size=${d.sizeBytes} reason=${d.evictReason}")
            val keepCounts = kept.groupingBy { it.keepReason }.eachCount()
            for ((reason, count) in keepCounts.entries.sortedBy { it.key?.name }) {
                appendLine("keep reason=$reason count=$count")
            }
        }
}

data class GcReport(
    val plan: GcPlan,
    val removedDigests: List<String>,
    val failedDigests: List<String>,
    val bytesReclaimed: Long,
    val dryRun: Boolean,
) {
    fun render(): String =
        buildString {
            append(plan.render())
            appendLine(
                "executed dryRun=$dryRun removed=${removedDigests.size} " +
                    "failed=${failedDigests.size} bytes=$bytesReclaimed",
            )
        }
}

class GarbageCollector(
    private val policy: GcPolicy,
) {
    fun plan(
        metas: List<CasEntryMeta>,
        roots: List<GcRoot>,
        now: LogicalTime,
    ): GcPlan {
        val manifestKeys = roots.flatMap { it.keys }.toSet()
        val decisions = LinkedHashMap<String, GcDecision>()
        var remainingBytes = metas.sumOf { it.sizeBytes }
        val totalBefore = remainingBytes

        fun keepReason(meta: CasEntryMeta): KeepReason? =
            when {
                meta.isPinned -> KeepReason.PINNED
                meta.isReferenced -> KeepReason.REFERENCED
                meta.key.digest in manifestKeys -> KeepReason.MANIFEST
                meta.ageMillis(now) <= policy.graceMillis -> KeepReason.GRACE_PERIOD
                else -> null
            }

        // Pass 1: unreachable entries are cache, retained for reuse until
        // the byte budget forces eviction; then oldest idle first
        // (digest tie-break). Sweeping all unreachable would destroy CAS
        // reuse between renders.
        val garbage =
            metas
                .filter { keepReason(it) == null }
                .sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest }))
        var evictionBudget = policy.maxEvictionsPerRun
        val evicted = mutableSetOf<String>()
        for (meta in garbage) {
            if (evictionBudget <= 0 || remainingBytes <= policy.byteBudget) break
            decisions[meta.key.digest] =
                GcDecision(
                    meta.key.digest,
                    meta.key.shortRef(),
                    meta.sizeBytes,
                    null,
                    EvictReason.UNREACHABLE,
                )
            evicted += meta.key.digest
            remainingBytes -= meta.sizeBytes
            evictionBudget--
        }

        // Pass 2: per-account quota pressure. Only entries that survived
        // pass 1 and are not protected may be evicted; LRU order.
        val survivors = metas.filter { it.key.digest !in evicted }
        val byAccount = survivors.groupBy { it.key.components.account.value }
        for ((account, entries) in byAccount.entries.sortedBy { it.key }) {
            val budget = policy.perAccountByteBudget[account] ?: continue
            var accountBytes = entries.sumOf { it.sizeBytes }
            if (accountBytes <= budget) continue
            val candidates =
                entries
                    .filter { keepReason(it) == null || keepReason(it) == KeepReason.GRACE_PERIOD }
                    .filter { !it.isPinned && !it.isReferenced && it.key.digest !in manifestKeys }
                    .sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest }))
            for (meta in candidates) {
                if (accountBytes <= budget || evictionBudget <= 0) break
                decisions[meta.key.digest] =
                    GcDecision(
                        meta.key.digest,
                        meta.key.shortRef(),
                        meta.sizeBytes,
                        null,
                        EvictReason.ACCOUNT_QUOTA,
                    )
                evicted += meta.key.digest
                accountBytes -= meta.sizeBytes
                remainingBytes -= meta.sizeBytes
                evictionBudget--
            }
        }

        // Pass 3: global quota pressure, same protection rules.
        if (remainingBytes > policy.byteBudget) {
            val candidates =
                metas
                    .filter { it.key.digest !in evicted }
                    .filter { !it.isPinned && !it.isReferenced && it.key.digest !in manifestKeys }
                    .sortedWith(compareBy({ it.lastAccessAt.millis }, { it.key.digest }))
            for (meta in candidates) {
                if (remainingBytes <= policy.byteBudget || evictionBudget <= 0) break
                decisions[meta.key.digest] =
                    GcDecision(
                        meta.key.digest,
                        meta.key.shortRef(),
                        meta.sizeBytes,
                        null,
                        EvictReason.QUOTA_PRESSURE,
                    )
                evicted += meta.key.digest
                remainingBytes -= meta.sizeBytes
                evictionBudget--
            }
        }

        // Everything not evicted is kept, with its strongest reason recorded.
        for (meta in metas) {
            if (meta.key.digest !in decisions) {
                decisions[meta.key.digest] =
                    GcDecision(
                        meta.key.digest,
                        meta.key.shortRef(),
                        meta.sizeBytes,
                        keepReason(meta) ?: KeepReason.GRACE_PERIOD,
                        null,
                    )
            }
        }

        val ordered =
            decisions.values.sortedWith(
                compareByDescending<GcDecision> { it.evict }.thenBy { it.digest },
            )
        return GcPlan(
            plannedAt = now,
            decisions = ordered,
            totalBytesBefore = totalBefore,
            totalBytesAfter = remainingBytes,
            stillOverBudgetBy = maxOf(0L, remainingBytes - policy.byteBudget),
        )
    }

    /**
     * Execute a plan against a store. Removal goes through the store, which
     * re-validates pins/refs; a race that pinned an entry after planning
     * turns into a recorded failure, never a forced delete.
     */
    fun execute(
        store: CasStore,
        plan: GcPlan,
        dryRun: Boolean,
    ): GcReport {
        if (dryRun) return GcReport(plan, emptyList(), emptyList(), 0L, dryRun = true)
        val byDigest = store.list().associateBy { it.key.digest }
        val removed = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var reclaimed = 0L
        for (decision in plan.evictions) {
            val meta = byDigest[decision.digest]
            if (meta == null) {
                failed += decision.digest
                continue
            }
            val outcome = store.remove(meta.key)
            if (outcome.isOk) {
                removed += decision.digest
                reclaimed += decision.sizeBytes
            } else {
                failed += decision.digest
            }
        }
        return GcReport(plan, removed, failed, reclaimed, dryRun = false)
    }

    fun run(
        store: CasStore,
        roots: List<GcRoot>,
        now: LogicalTime,
        dryRun: Boolean,
    ): GcReport = execute(store, plan(store.list(), roots, now), dryRun)
}

/**
 * Decides when GC should run so it is actually wired into the engine loop
 * instead of depending on an operator remembering. Pure state machine over
 * logical time and store size.
 */
class GcTrigger(
    private val intervalMillis: Long,
    private val byteThreshold: Long,
    private val entryThreshold: Int,
) {
    init {
        require(intervalMillis > 0 && byteThreshold >= 0 && entryThreshold > 0)
    }

    private var lastRunAt: LogicalTime? = null
    private var runs: Long = 0

    enum class Reason { FIRST_RUN, INTERVAL, BYTE_THRESHOLD, ENTRY_THRESHOLD, MANUAL }

    fun shouldRun(
        now: LogicalTime,
        totalBytes: Long,
        entries: Int,
        manual: Boolean = false,
    ): Reason? =
        when {
            manual -> Reason.MANUAL
            lastRunAt == null -> Reason.FIRST_RUN
            totalBytes >= byteThreshold -> Reason.BYTE_THRESHOLD
            entries >= entryThreshold -> Reason.ENTRY_THRESHOLD
            now - lastRunAt!! >= intervalMillis -> Reason.INTERVAL
            else -> null
        }

    fun recordRun(now: LogicalTime) {
        lastRunAt = now
        runs++
    }

    fun runCount(): Long = runs

    fun lastRun(): LogicalTime? = lastRunAt
}

/** Manifest of a finished render: the root set that keeps its chunks alive. */
data class RenderManifest(
    val id: String,
    val account: AccountId,
    val project: ProjectId,
    val chunkDigests: List<String>,
    val createdAt: LogicalTime,
) {
    init {
        require(id.isNotBlank())
        require(chunkDigests.all { it.length == 64 })
    }

    fun toRoot(): GcRoot = GcRoot("manifest:$id", chunkDigests.toSet())

    companion object {
        fun fromKeys(
            id: String,
            keys: List<CasKeyV2>,
            createdAt: LogicalTime,
        ): RenderManifest {
            require(keys.isNotEmpty())
            val account = keys.first().components.account
            val project = keys.first().components.project
            require(keys.all { it.components.account == account && it.components.project == project }) {
                "manifest chunks must share account/project"
            }
            return RenderManifest(id, account, project, keys.map { it.digest }.sorted(), createdAt)
        }
    }
}
