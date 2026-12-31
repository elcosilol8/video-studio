package com.rotalex.videostudio.core.engine.engine2.cas

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime

/**
 * CAS replication planning between nodes: given two inventories, compute
 * the minimal transfer set to converge them, respecting account scoping
 * (an entry only replicates where its account is allowed) and bandwidth
 * budgets. Planning only; transfer execution belongs to the node agent.
 */

data class NodeInventory(
    val nodeId: String,
    val digests: Set<String>,
    val allowedAccounts: Set<String>? = null, // null = all accounts
)

data class TransferItem(
    val digest: String,
    val shortRef: String,
    val account: String,
    val sizeBytes: Long,
    val fromNode: String,
    val toNode: String,
)

data class ReplicationPlan(
    val transfers: List<TransferItem>,
    val totalBytes: Long,
    val alreadyConverged: Boolean,
    val skippedByAccountScope: Int,
) {
    fun render(): String =
        buildString {
            appendLine(
                "replication transfers=${transfers.size} bytes=$totalBytes " +
                    "converged=$alreadyConverged skippedByScope=$skippedByAccountScope",
            )
            for (transfer in transfers) {
                appendLine(
                    "  ${transfer.shortRef} ${transfer.fromNode} -> ${transfer.toNode} " +
                        "size=${transfer.sizeBytes} account=${transfer.account}",
                )
            }
        }
}

object ReplicationPlanner {
    /**
     * Plan convergence of [target] toward [source] metadata: every entry
     * the source knows that the target lacks (and may hold) transfers.
     * Largest-first is avoided; order is by digest for determinism, with
     * an optional byte budget truncating the plan (resume next round).
     */
    fun plan(
        sourceMetas: List<CasEntryMeta>,
        source: NodeInventory,
        target: NodeInventory,
        byteBudget: Long = Long.MAX_VALUE,
    ): ReplicationPlan {
        require(byteBudget >= 0)
        var skipped = 0
        val candidates = mutableListOf<TransferItem>()
        for (meta in sourceMetas.sortedBy { it.key.digest }) {
            if (meta.key.digest in target.digests) continue
            val account = meta.key.components.account.value
            if (target.allowedAccounts != null && account !in target.allowedAccounts) {
                skipped++
                continue
            }
            candidates +=
                TransferItem(
                    digest = meta.key.digest,
                    shortRef = meta.key.shortRef(),
                    account = account,
                    sizeBytes = meta.sizeBytes,
                    fromNode = source.nodeId,
                    toNode = target.nodeId,
                )
        }
        val transfers = mutableListOf<TransferItem>()
        var total = 0L
        for (candidate in candidates) {
            if (total + candidate.sizeBytes > byteBudget && transfers.isNotEmpty()) break
            transfers += candidate
            total += candidate.sizeBytes
        }
        return ReplicationPlan(
            transfers = transfers,
            totalBytes = total,
            alreadyConverged = candidates.isEmpty(),
            skippedByAccountScope = skipped,
        )
    }

    /** Entries present on target but unknown to source (deletion candidates). */
    fun extraneous(
        source: NodeInventory,
        target: NodeInventory,
    ): Set<String> = target.digests - source.digests

    /**
     * Anti-entropy check: Merkle-style root over sorted digests so two
     * nodes can prove inventory equality with one hash exchange.
     */
    fun inventoryRoot(digests: Set<String>): String {
        if (digests.isEmpty()) {
            return com.rotalex.videostudio.core.engine.engine2.core.Hashing
                .sha256Hex("")
        }
        var level =
            digests.sorted().map {
                com.rotalex.videostudio.core.engine.engine2.core.Hashing
                    .sha256Hex(it)
            }
        while (level.size > 1) {
            val next = mutableListOf<String>()
            var i = 0
            while (i < level.size) {
                val left = level[i]
                val right = if (i + 1 < level.size) level[i + 1] else left
                next +=
                    com.rotalex.videostudio.core.engine.engine2.core.Hashing
                        .sha256Hex(left + right)
                i += 2
            }
            level = next
        }
        return level.first()
    }

    fun converged(
        a: NodeInventory,
        b: NodeInventory,
    ): Boolean = inventoryRoot(a.digests) == inventoryRoot(b.digests)
}

/**
 * Render queue ETA estimation from scheduler state and calibrated costs:
 * position in queue, fair-share throughput, and completion estimate per
 * job. Pure function of a snapshot.
 */
object QueueEta {
    data class JobEta(
        val jobId: String,
        val account: String,
        val framesRemaining: Long,
        val estimatedStartMillis: Long,
        val estimatedFinishMillis: Long,
    )

    fun estimate(
        jobsInOrder: List<Triple<String, String, Long>>, // jobId, account, frames
        millisPerFrame: Double,
        workers: Int,
        now: LogicalTime,
    ): List<JobEta> {
        require(workers >= 1 && millisPerFrame >= 0.0)
        val workerFreeAt = LongArray(workers) { now.millis }
        return jobsInOrder.map { (jobId, account, frames) ->
            var best = 0
            for (w in 1 until workers) if (workerFreeAt[w] < workerFreeAt[best]) best = w
            val start = workerFreeAt[best]
            val duration = (frames * millisPerFrame).toLong()
            val finish = start + duration
            workerFreeAt[best] = finish
            JobEta(jobId, account, frames, start, finish)
        }
    }
}
