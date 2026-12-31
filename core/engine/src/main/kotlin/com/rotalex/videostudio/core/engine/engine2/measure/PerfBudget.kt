package com.rotalex.videostudio.core.engine.engine2.measure

/**
 * Performance budgets: declared ceilings a render must stay under
 * (wall time per frame, memory, encode time, cache hit rate). Budgets are
 * checked against valid measurements only — a budget "pass" measured
 * while swapping is not a pass.
 */

enum class BudgetKind { FRAME_MILLIS, RENDER_MILLIS, ENCODE_MILLIS, PEAK_MEMORY_BYTES, CACHE_HIT_RATE_MIN }

data class PerfBudget(
    val name: String,
    val kind: BudgetKind,
    val limit: Double,
    val warnFraction: Double = 0.85,
) {
    init {
        require(name.isNotBlank())
        require(limit > 0.0)
        require(warnFraction in 0.0..1.0)
    }
}

enum class BudgetStatus { PASS, WARN, FAIL, UNMEASURABLE }

data class BudgetResult(
    val budget: PerfBudget,
    val observed: Double?,
    val status: BudgetStatus,
    val detail: String,
) {
    fun render(): String =
        "budget ${budget.name} kind=${budget.kind} limit=${budget.limit} " +
            "observed=${observed ?: "n/a"} status=$status ($detail)"
}

data class BudgetReport(
    val results: List<BudgetResult>,
) {
    val allPass: Boolean get() = results.all { it.status == BudgetStatus.PASS || it.status == BudgetStatus.WARN }
    val failures: List<BudgetResult> get() = results.filter { it.status == BudgetStatus.FAIL }

    fun render(): String =
        buildString {
            appendLine("perf budgets allPass=$allPass failures=${failures.size}")
            results.forEach { appendLine("  ${it.render()}") }
        }
}

object PerfBudgets {
    fun checkMeasurement(
        budget: PerfBudget,
        measurement: Measurement,
    ): BudgetResult {
        if (!measurement.isValid) {
            return BudgetResult(
                budget,
                null,
                BudgetStatus.UNMEASURABLE,
                "measurement invalid: ${measurement.invalidReasons()}",
            )
        }
        val summary =
            measurement.summary().valueOrNull()
                ?: return BudgetResult(budget, null, BudgetStatus.UNMEASURABLE, "no summary")
        // p95, not median: budgets protect the tail users feel.
        return evaluate(budget, summary.p95Millis, "p95 of ${summary.count} samples")
    }

    fun checkValue(
        budget: PerfBudget,
        observed: Double,
        detail: String,
    ): BudgetResult = evaluate(budget, observed, detail)

    private fun evaluate(
        budget: PerfBudget,
        observed: Double,
        detail: String,
    ): BudgetResult {
        val isMinimum = budget.kind == BudgetKind.CACHE_HIT_RATE_MIN
        val status =
            if (isMinimum) {
                when {
                    observed >= budget.limit -> BudgetStatus.PASS
                    observed >= budget.limit * budget.warnFraction -> BudgetStatus.WARN
                    else -> BudgetStatus.FAIL
                }
            } else {
                when {
                    observed <= budget.limit * budget.warnFraction -> BudgetStatus.PASS
                    observed <= budget.limit -> BudgetStatus.WARN
                    else -> BudgetStatus.FAIL
                }
            }
        return BudgetResult(budget, observed, status, detail)
    }

    fun report(results: List<BudgetResult>): BudgetReport = BudgetReport(results)

    /** Default budgets for a 60 s vertical reel on the factory node. */
    fun reelBudgets(): List<PerfBudget> =
        listOf(
            PerfBudget("frame-render", BudgetKind.FRAME_MILLIS, limit = 33.0),
            PerfBudget("full-render", BudgetKind.RENDER_MILLIS, limit = 120_000.0),
            PerfBudget("encode", BudgetKind.ENCODE_MILLIS, limit = 30_000.0),
            PerfBudget("peak-memory", BudgetKind.PEAK_MEMORY_BYTES, limit = 2.0 * 1024 * 1024 * 1024),
            PerfBudget("cache-hit-rate", BudgetKind.CACHE_HIT_RATE_MIN, limit = 0.5),
        )
}

/**
 * Throughput model: frames/second as a function of workers and chunk
 * imbalance, used to size the pool and predict render completion.
 */
object ThroughputModel {
    fun predictedMillis(
        totalFrames: Long,
        millisPerFrameSingleWorker: Double,
        workers: Int,
        imbalance: Double = 1.0,
        encodeMillis: Double = 0.0,
    ): Double {
        require(totalFrames >= 0 && workers >= 1 && millisPerFrameSingleWorker >= 0.0)
        val renderMillis = totalFrames * millisPerFrameSingleWorker / workers * imbalance
        return renderMillis + encodeMillis
    }

    /** Workers needed to hit a deadline; null if even maxWorkers cannot. */
    fun workersForDeadline(
        totalFrames: Long,
        millisPerFrameSingleWorker: Double,
        deadlineMillis: Double,
        maxWorkers: Int,
        imbalance: Double = 1.0,
        encodeMillis: Double = 0.0,
    ): Int? {
        for (workers in 1..maxWorkers) {
            if (predictedMillis(totalFrames, millisPerFrameSingleWorker, workers, imbalance, encodeMillis) <= deadlineMillis) {
                return workers
            }
        }
        return null
    }

    /** Amdahl speedup with a serial fraction. */
    fun amdahlSpeedup(
        workers: Int,
        serialFraction: Double,
    ): Double {
        require(workers >= 1 && serialFraction in 0.0..1.0)
        return 1.0 / (serialFraction + (1.0 - serialFraction) / workers)
    }

    fun efficiency(
        workers: Int,
        serialFraction: Double,
    ): Double = amdahlSpeedup(workers, serialFraction) / workers
}
