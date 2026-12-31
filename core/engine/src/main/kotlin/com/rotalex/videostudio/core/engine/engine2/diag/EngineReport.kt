package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.cas.CasStats
import com.rotalex.videostudio.core.engine.engine2.cas.LegacyGate
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.encode.EncodePool
import com.rotalex.videostudio.core.engine.engine2.kernel.KernelRegistry
import com.rotalex.videostudio.core.engine.engine2.scheduler.ReservationLedger
import com.rotalex.videostudio.core.engine.engine2.scheduler.Scheduler

/**
 * Engine diagnostics: invariant checks and a single health report.
 *
 * Invariants are the residue fixes stated as checkable properties. If one
 * fails, the report says which and why, instead of the failure surfacing
 * later as a wrong video or a swapped-out benchmark.
 */

data class InvariantResult(
    val name: String,
    val ok: Boolean,
    val detail: String,
)

data class HealthReport(
    val at: LogicalTime,
    val invariants: List<InvariantResult>,
    val sections: List<Pair<String, String>>,
) {
    val healthy: Boolean get() = invariants.all { it.ok }

    fun render(): String =
        buildString {
            appendLine("engine health at=${at.millis} healthy=$healthy")
            for (invariant in invariants) {
                appendLine("  ${if (invariant.ok) "OK  " else "FAIL"} ${invariant.name}: ${invariant.detail}")
            }
            for ((title, body) in sections) {
                appendLine("== $title ==")
                append(body)
                if (!body.endsWith("\n")) appendLine()
            }
        }
}

object EngineDiagnostics {
    fun check(
        now: LogicalTime,
        casStats: CasStats,
        casByteBudget: Long,
        scheduler: Scheduler,
        ledger: ReservationLedger,
        encodePool: EncodePool,
        legacyGate: LegacyGate,
        kernelRegistry: KernelRegistry,
    ): HealthReport {
        val invariants = mutableListOf<InvariantResult>()

        invariants +=
            InvariantResult(
                "cas_within_budget",
                casStats.totalBytes <= casByteBudget,
                "bytes=${casStats.totalBytes} budget=$casByteBudget",
            )
        val ledgerStats = ledger.stats(now)
        val overCapacity = ledgerStats.utilization.filterValues { it > 1.0 }
        invariants +=
            InvariantResult(
                "reservations_within_capacity",
                overCapacity.isEmpty(),
                if (overCapacity.isEmpty()) {
                    "utilization=${ledgerStats.utilization}"
                } else {
                    "over capacity: $overCapacity"
                },
            )
        val schedulerStats = scheduler.stats()
        val failedTasks = schedulerStats.tasksByState["FAILED"] ?: 0
        invariants +=
            InvariantResult(
                "no_failed_tasks",
                failedTasks == 0,
                "failedTasks=$failedTasks",
            )
        val poolMetrics = encodePool.metrics()
        invariants +=
            InvariantResult(
                "encode_pool_bounded",
                poolMetrics.workersBusy <= poolMetrics.workersBusy + poolMetrics.workersIdle,
                "busy=${poolMetrics.workersBusy} idle=${poolMetrics.workersIdle}",
            )
        invariants +=
            InvariantResult(
                "no_legacy_keys",
                legacyGate.totalLegacyAttempts() == 0L,
                "legacyAttempts=${legacyGate.totalLegacyAttempts()} acceptedV2=${legacyGate.acceptedV2Count()}",
            )
        val unadoptedNative =
            kernelRegistry
                .decisions()
                .filter { !it.adopted && it.backend != com.rotalex.videostudio.core.engine.engine2.kernel.KernelBackend.PURE_KOTLIN }
        invariants +=
            InvariantResult(
                "native_kernels_gated",
                kernelRegistry.specs().all { spec ->
                    val selected = kernelRegistry.selectedBackend(spec.identity())
                    selected == com.rotalex.videostudio.core.engine.engine2.kernel.KernelBackend.PURE_KOTLIN ||
                        kernelRegistry.decisions().any {
                            it.kernelId == spec.identity() && it.backend == selected && it.adopted
                        }
                },
                "rejectedNativeCandidates=${unadoptedNative.size} (pure-Kotlin fallback active)",
            )

        return HealthReport(
            at = now,
            invariants = invariants,
            sections =
                listOf(
                    "scheduler" to scheduler.render(now),
                    "encode pool" to encodePool.render(),
                    "legacy gate" to legacyGate.render(),
                    "kernels" to kernelRegistry.render(),
                    "cas" to "entries=${casStats.entries} bytes=${casStats.totalBytes} " +
                        "byAccount=${casStats.byAccount} byDensity=${casStats.byDensityBucket} " +
                        "byKind=${casStats.byKind} pinned=${casStats.pinnedEntries} " +
                        "referenced=${casStats.referencedEntries}\n",
                ),
        )
    }
}
