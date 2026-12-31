package com.rotalex.videostudio.core.engine.engine2.diag

import com.rotalex.videostudio.core.engine.engine2.cas.CasStats
import com.rotalex.videostudio.core.engine.engine2.cas.GcReport
import com.rotalex.videostudio.core.engine.engine2.core.JsonValue
import com.rotalex.videostudio.core.engine.engine2.kernel.GateDecision
import com.rotalex.videostudio.core.engine.engine2.measure.BudgetReport
import com.rotalex.videostudio.core.engine.engine2.measure.Comparison
import com.rotalex.videostudio.core.engine.engine2.measure.Measurement

/**
 * Machine-readable (JSON) rendering of engine reports for CLI --json and
 * MCP surfaces. Same data as the text renders, canonical key order.
 */
object ReportJson {
    fun casStats(stats: CasStats): JsonValue =
        JsonValue.obj(
            "entries" to JsonValue.num(stats.entries.toLong()),
            "totalBytes" to JsonValue.num(stats.totalBytes),
            "byAccount" to longMap(stats.byAccount),
            "byDensityBucket" to longMap(stats.byDensityBucket),
            "byKind" to longMap(stats.byKind),
            "pinnedEntries" to JsonValue.num(stats.pinnedEntries.toLong()),
            "referencedEntries" to JsonValue.num(stats.referencedEntries.toLong()),
        )

    fun gcReport(report: GcReport): JsonValue =
        JsonValue.obj(
            "dryRun" to JsonValue.bool(report.dryRun),
            "removed" to JsonValue.num(report.removedDigests.size.toLong()),
            "failed" to JsonValue.num(report.failedDigests.size.toLong()),
            "bytesReclaimed" to JsonValue.num(report.bytesReclaimed),
            "bytesBefore" to JsonValue.num(report.plan.totalBytesBefore),
            "bytesAfter" to JsonValue.num(report.plan.totalBytesAfter),
            "stillOverBudgetBy" to JsonValue.num(report.plan.stillOverBudgetBy),
            "evictions" to
                JsonValue.arr(
                    report.plan.evictions.map { decision ->
                        JsonValue.obj(
                            "digest" to JsonValue.str(decision.digest),
                            "ref" to JsonValue.str(decision.shortRef),
                            "sizeBytes" to JsonValue.num(decision.sizeBytes),
                            "reason" to JsonValue.str(decision.evictReason?.name ?: ""),
                        )
                    },
                ),
        )

    fun measurement(measurement: Measurement): JsonValue {
        val summary = measurement.diagnosticSummary()
        val fields =
            mutableListOf<Pair<String, JsonValue>>(
                "name" to JsonValue.str(measurement.name),
                "valid" to JsonValue.bool(measurement.isValid),
                "invalidReasons" to
                    JsonValue.arr(
                        measurement.invalidReasons().map { JsonValue.str(it.name) },
                    ),
                "samples" to JsonValue.num(measurement.measured.size.toLong()),
                "warmup" to JsonValue.num(measurement.warmupCount.toLong()),
                "envDigest" to JsonValue.str(measurement.fingerprint.digest()),
            )
        if (summary != null) {
            fields += "medianMillis" to JsonValue.num(summary.medianMillis)
            fields += "p95Millis" to JsonValue.num(summary.p95Millis)
            fields += "coefficientOfVariation" to JsonValue.num(summary.coefficientOfVariation)
        }
        return JsonValue.Obj(mapOf(*fields.toTypedArray()))
    }

    fun comparison(comparison: Comparison): JsonValue =
        JsonValue.obj(
            "baseline" to JsonValue.str(comparison.baselineName),
            "candidate" to JsonValue.str(comparison.candidateName),
            "baselineMedianMillis" to JsonValue.num(comparison.baselineMedianMillis),
            "candidateMedianMillis" to JsonValue.num(comparison.candidateMedianMillis),
            "speedup" to JsonValue.num(comparison.speedup),
            "medianShiftFraction" to JsonValue.num(comparison.medianShiftFraction),
            "zScore" to JsonValue.num(comparison.zScore),
            "cliffsDelta" to JsonValue.num(comparison.cliffsDelta),
            "verdict" to JsonValue.str(comparison.verdict.name),
            "explanation" to JsonValue.str(comparison.explanation),
        )

    fun gateDecision(decision: GateDecision): JsonValue {
        val fields =
            mutableListOf<Pair<String, JsonValue>>(
                "kernel" to JsonValue.str(decision.kernelId),
                "backend" to JsonValue.str(decision.backend.name),
                "adopted" to JsonValue.bool(decision.adopted),
                "failures" to JsonValue.arr(decision.failures.map { JsonValue.str(it.name) }),
                "explanation" to JsonValue.str(decision.explanation),
            )
        decision.speedup?.let { fields += "speedup" to JsonValue.num(it) }
        decision.breakEvenCalls?.let { fields += "breakEvenCalls" to JsonValue.num(it) }
        return JsonValue.Obj(mapOf(*fields.toTypedArray()))
    }

    fun budgetReport(report: BudgetReport): JsonValue =
        JsonValue.obj(
            "allPass" to JsonValue.bool(report.allPass),
            "results" to
                JsonValue.arr(
                    report.results.map { result ->
                        val fields =
                            mutableListOf<Pair<String, JsonValue>>(
                                "name" to JsonValue.str(result.budget.name),
                                "kind" to JsonValue.str(result.budget.kind.name),
                                "limit" to JsonValue.num(result.budget.limit),
                                "status" to JsonValue.str(result.status.name),
                                "detail" to JsonValue.str(result.detail),
                            )
                        result.observed?.let { fields += "observed" to JsonValue.num(it) }
                        JsonValue.Obj(mapOf(*fields.toTypedArray()))
                    },
                ),
        )

    fun healthReport(report: HealthReport): JsonValue =
        JsonValue.obj(
            "at" to JsonValue.num(report.at.millis),
            "healthy" to JsonValue.bool(report.healthy),
            "invariants" to
                JsonValue.arr(
                    report.invariants.map { invariant ->
                        JsonValue.obj(
                            "name" to JsonValue.str(invariant.name),
                            "ok" to JsonValue.bool(invariant.ok),
                            "detail" to JsonValue.str(invariant.detail),
                        )
                    },
                ),
        )

    private fun longMap(map: Map<String, Long>): JsonValue = JsonValue.Obj(map.mapValues { JsonValue.num(it.value) })
}
