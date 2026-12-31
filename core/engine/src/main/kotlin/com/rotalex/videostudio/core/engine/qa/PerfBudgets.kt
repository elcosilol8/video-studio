package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Performance budgets and regression detection (number 97).
 *
 * A budget is a named ceiling on a statistic of a sample set (p95 frame
 * time, peak heap, encoded size…). Regression detection compares a candidate
 * sample set against a baseline with a Mann-Whitney U test plus an effect
 * size, because a statistically significant 0.1% slowdown is not a
 * regression worth blocking a merge, and a noisy 20% one might be.
 * All resampling is seeded: same samples in, same verdict out.
 */

public enum class BudgetStatistic { MEAN, MEDIAN, P90, P95, P99, MAX, MIN }

public data class PerfBudget(
    val name: String,
    val unit: String,
    val statistic: BudgetStatistic,
    val ceiling: Double,
    /** Warn when the statistic is within this fraction of the ceiling. */
    val warnFraction: Double = 0.9,
    val severity: Severity = Severity.HIGH,
) {
    init {
        require(name.isNotBlank()) { "budget name must not be blank" }
        require(warnFraction in 0.0..1.0) { "warnFraction out of range" }
    }

    public fun statisticOf(samples: DoubleArray): Double {
        require(samples.isNotEmpty()) { "no samples for budget '$name'" }
        return when (statistic) {
            BudgetStatistic.MEAN -> QaMath.mean(samples)
            BudgetStatistic.MEDIAN -> QaMath.median(samples)
            BudgetStatistic.P90 -> QaMath.percentile(samples, 90.0)
            BudgetStatistic.P95 -> QaMath.percentile(samples, 95.0)
            BudgetStatistic.P99 -> QaMath.percentile(samples, 99.0)
            BudgetStatistic.MAX -> samples.max()
            BudgetStatistic.MIN -> samples.min()
        }
    }

    public fun evaluate(samples: DoubleArray): CheckResult {
        val value = statisticOf(samples)
        val measurement =
            Measurement(
                name,
                value,
                unit,
                "${statistic.name.lowercase()} <= $ceiling",
                value <= ceiling,
            )
        return when {
            value > ceiling ->
                CheckResult.fail(
                    "budget:$name",
                    "perf budget $name",
                    "${statistic.name.lowercase()} ${QaMath.formatFixed(value, 3)}$unit exceeds " +
                        "ceiling $ceiling$unit by ${QaMath.formatFixed((value / ceiling - 1) * 100, 1)}%",
                    severity,
                    listOf(measurement),
                )
            value > ceiling * warnFraction ->
                CheckResult(
                    "budget:$name",
                    "perf budget $name",
                    QaVerdict.WARN,
                    Severity.MEDIUM,
                    "${statistic.name.lowercase()} ${QaMath.formatFixed(value, 3)}$unit within " +
                        "${QaMath.formatFixed((1 - warnFraction) * 100, 0)}% of ceiling $ceiling$unit",
                    listOf(measurement),
                )
            else -> CheckResult.pass("budget:$name", "perf budget $name", listOf(measurement))
        }
    }
}

/** Descriptive statistics bundle for one benchmark's samples. */
public data class SampleStats(
    val count: Int,
    val mean: Double,
    val median: Double,
    val stdDev: Double,
    val min: Double,
    val max: Double,
    val p90: Double,
    val p95: Double,
    val p99: Double,
    val coefficientOfVariation: Double,
) {
    public companion object {
        public fun of(samples: DoubleArray): SampleStats {
            require(samples.isNotEmpty()) { "no samples" }
            val mean = QaMath.mean(samples)
            val std = QaMath.stdDev(samples, population = false)
            return SampleStats(
                count = samples.size,
                mean = mean,
                median = QaMath.median(samples),
                stdDev = std,
                min = samples.min(),
                max = samples.max(),
                p90 = QaMath.percentile(samples, 90.0),
                p95 = QaMath.percentile(samples, 95.0),
                p99 = QaMath.percentile(samples, 99.0),
                coefficientOfVariation = if (mean == 0.0) 0.0 else std / abs(mean),
            )
        }
    }

    public fun render(unit: String = ""): String =
        "n=$count mean=${QaMath.formatFixed(mean, 3)}$unit median=${QaMath.formatFixed(median, 3)}$unit " +
            "p95=${QaMath.formatFixed(p95, 3)}$unit max=${QaMath.formatFixed(max, 3)}$unit " +
            "cv=${QaMath.formatFixed(coefficientOfVariation, 3)}"
}

public object RegressionDetection {
    public data class Comparison(
        val baselineMedian: Double,
        val candidateMedian: Double,
        /** candidate/baseline - 1; positive = slower (for time-like metrics). */
        val relativeChange: Double,
        val mannWhitneyU: Double,
        /** Two-sided p-value, normal approximation with tie correction. */
        val pValue: Double,
        /** Rank-biserial correlation in [-1, 1]; |r| >= 0.3 is a medium effect. */
        val effectSize: Double,
        val verdict: QaVerdict,
        val explanation: String,
    )

    /**
     * Decides regression / improvement / noise. A change counts only when it
     * is both statistically supported (p < [alpha]) and practically large
     * (|relative change| > [minRelativeChange] and |effect| > [minEffect]).
     */
    public fun compare(
        baseline: DoubleArray,
        candidate: DoubleArray,
        alpha: Double = 0.05,
        minRelativeChange: Double = 0.05,
        minEffect: Double = 0.2,
        lowerIsBetter: Boolean = true,
    ): Comparison {
        require(baseline.size >= 3 && candidate.size >= 3) {
            "need at least 3 samples per side for a meaningful comparison"
        }
        val (u, p) = mannWhitneyU(baseline, candidate)
        val baseMedian = QaMath.median(baseline)
        val candMedian = QaMath.median(candidate)
        val relative =
            if (baseMedian == 0.0) {
                if (candMedian == 0.0) 0.0 else Double.POSITIVE_INFINITY
            } else {
                candMedian / baseMedian - 1.0
            }
        val effect = 1.0 - 2.0 * u / (baseline.size.toDouble() * candidate.size)
        val significant = p < alpha
        val practical = abs(relative) > minRelativeChange && abs(effect) > minEffect
        val worse = if (lowerIsBetter) relative > 0 else relative < 0
        val (verdict, explanation) =
            when {
                significant && practical && worse ->
                    QaVerdict.FAIL to
                        "regression: median ${QaMath.formatFixed(relative * 100, 1)}% worse " +
                        "(p=${QaMath.formatFixed(p, 4)}, effect=${QaMath.formatFixed(effect, 2)})"
                significant && practical && !worse ->
                    QaVerdict.PASS to
                        "improvement: median ${QaMath.formatFixed(relative * 100, 1)}% " +
                        "(p=${QaMath.formatFixed(p, 4)}, effect=${QaMath.formatFixed(effect, 2)})"
                significant && !practical ->
                    QaVerdict.PASS to
                        "statistically detectable but below practical threshold " +
                        "(${QaMath.formatFixed(relative * 100, 1)}% median change)"
                !significant && abs(relative) > minRelativeChange ->
                    QaVerdict.WARN to
                        "median moved ${QaMath.formatFixed(relative * 100, 1)}% but samples are too " +
                        "noisy to conclude (p=${QaMath.formatFixed(p, 4)}); collect more samples"
                else ->
                    QaVerdict.PASS to
                        "no significant change (p=${QaMath.formatFixed(p, 4)})"
            }
        return Comparison(baseMedian, candMedian, relative, u, p, effect, verdict, explanation)
    }

    public fun compareCheck(
        id: String,
        title: String,
        baseline: DoubleArray,
        candidate: DoubleArray,
        unit: String = "ms",
        lowerIsBetter: Boolean = true,
    ): CheckResult {
        val comparison = compare(baseline, candidate, lowerIsBetter = lowerIsBetter)
        return CheckResult(
            id,
            title,
            comparison.verdict,
            if (comparison.verdict == QaVerdict.FAIL) Severity.HIGH else Severity.INFO,
            comparison.explanation,
            listOf(
                Measurement("baselineMedian", comparison.baselineMedian, unit),
                Measurement("candidateMedian", comparison.candidateMedian, unit),
                Measurement("relativeChangePct", comparison.relativeChange * 100, "%"),
                Measurement("pValue", comparison.pValue),
                Measurement("effectSize", comparison.effectSize),
            ),
        )
    }

    /**
     * Mann-Whitney U for [candidate] vs [baseline] with tie-corrected normal
     * approximation. Returns (U_candidate, two-sided p).
     */
    public fun mannWhitneyU(
        baseline: DoubleArray,
        candidate: DoubleArray,
    ): Pair<Double, Double> {
        val n1 = baseline.size
        val n2 = candidate.size
        val combined = ArrayList<Pair<Double, Boolean>>(n1 + n2)
        for (v in baseline) combined += v to false
        for (v in candidate) combined += v to true
        combined.sortBy { it.first }
        // Assign average ranks, tracking tie group sizes.
        val ranks = DoubleArray(combined.size)
        val tieSizes = mutableListOf<Int>()
        var i = 0
        while (i < combined.size) {
            var j = i
            while (j + 1 < combined.size && combined[j + 1].first == combined[i].first) j++
            val averageRank = (i + j) / 2.0 + 1.0
            for (k in i..j) ranks[k] = averageRank
            if (j > i) tieSizes += (j - i + 1)
            i = j + 1
        }
        var rankSumCandidate = 0.0
        for (k in combined.indices) if (combined[k].second) rankSumCandidate += ranks[k]
        val uCandidate = rankSumCandidate - n2 * (n2 + 1) / 2.0
        val meanU = n1.toDouble() * n2 / 2.0
        val n = (n1 + n2).toDouble()
        var tieCorrection = 0.0
        for (t in tieSizes) tieCorrection += t.toDouble() * t * t - t
        val variance =
            n1.toDouble() * n2 / 12.0 *
                ((n + 1) - tieCorrection / (n * (n - 1)))
        if (variance <= 0.0) return uCandidate to 1.0
        val z = (abs(uCandidate - meanU) - 0.5) / sqrt(variance)
        val p = 2.0 * (1.0 - normalCdf(maxOf(0.0, z)))
        return uCandidate to p.coerceIn(0.0, 1.0)
    }

    /** Standard normal CDF via Abramowitz-Stegun erf approximation. */
    public fun normalCdf(z: Double): Double {
        val sign = if (z < 0) -1.0 else 1.0
        val x = abs(z) / sqrt(2.0)
        val t = 1.0 / (1.0 + 0.3275911 * x)
        val y =
            1.0 - (
                (
                    (((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t -
                        0.284496736
                ) * t + 0.254829592
            ) * t * exp(-x * x)
        return 0.5 * (1.0 + sign * y)
    }

    /**
     * Seeded bootstrap confidence interval for the median ratio
     * candidate/baseline. Deterministic for a given [seed].
     */
    public fun bootstrapMedianRatioCi(
        baseline: DoubleArray,
        candidate: DoubleArray,
        resamples: Int = 2000,
        seed: Long = 1234L,
        confidence: Double = 0.95,
    ): DoubleRange {
        require(baseline.isNotEmpty() && candidate.isNotEmpty()) { "empty samples" }
        require(resamples >= 100) { "too few resamples" }
        val rng = Xoshiro256StarStar(seed)
        val ratios = DoubleArray(resamples)
        val baseResample = DoubleArray(baseline.size)
        val candResample = DoubleArray(candidate.size)
        for (r in 0 until resamples) {
            for (i in baseResample.indices) baseResample[i] = baseline[rng.nextInt(baseline.size)]
            for (i in candResample.indices) candResample[i] = candidate[rng.nextInt(candidate.size)]
            val baseMedian = QaMath.median(baseResample)
            ratios[r] = if (baseMedian == 0.0) 1.0 else QaMath.median(candResample) / baseMedian
        }
        val tail = (1.0 - confidence) / 2.0 * 100.0
        return DoubleRange(
            QaMath.percentile(ratios, tail),
            QaMath.percentile(ratios, 100.0 - tail),
        )
    }

    /** Outlier trimming by MAD: drops samples beyond [k] MADs from the median. */
    public fun trimOutliers(
        samples: DoubleArray,
        k: Double = 5.0,
    ): DoubleArray {
        if (samples.size < 5) return samples.copyOf()
        val median = QaMath.median(samples)
        val mad = QaMath.mad(samples)
        if (mad == 0.0) return samples.copyOf()
        val scaledMad = 1.4826 * mad
        return samples.filter { abs(it - median) <= k * scaledMad }.toDoubleArray()
    }
}

/**
 * Benchmark harness model with an injected clock. Production wiring passes
 * `System::nanoTime`; tests pass a scripted clock, so harness behaviour
 * (warmup, trimming, adaptive rounds) is itself unit-testable.
 */
public class BenchmarkHarness(
    private val nanoClock: () -> Long,
    public val warmupRounds: Int = 3,
    public val measureRounds: Int = 15,
) {
    init {
        require(warmupRounds >= 0 && measureRounds >= 3) { "bad round counts" }
    }

    public data class Result(
        val name: String,
        val samplesMs: DoubleArray,
        val stats: SampleStats,
        val trimmedCount: Int,
    ) {
        public fun budgetCheck(budget: PerfBudget): CheckResult = budget.evaluate(samplesMs)
    }

    public fun <T> run(
        name: String,
        block: () -> T,
    ): Result {
        var sink: Any? = null
        repeat(warmupRounds) { sink = block() }
        val raw = DoubleArray(measureRounds)
        for (i in 0 until measureRounds) {
            val start = nanoClock()
            sink = block()
            val elapsed = nanoClock() - start
            raw[i] = elapsed / 1_000_000.0
        }
        // Keep the sink reachable so JIT cannot eliminate the work in real runs.
        check(sink != UNREACHABLE) { "unreachable" }
        val trimmed = RegressionDetection.trimOutliers(raw)
        val samples = if (trimmed.size >= 3) trimmed else raw
        return Result(name, samples, SampleStats.of(samples), raw.size - samples.size)
    }

    /**
     * Adaptive: keeps measuring (in batches) until the coefficient of
     * variation drops below [targetCv] or [maxRounds] is hit. Returns the
     * samples and whether the target was met — noisy CI machines declare
     * themselves instead of producing false regressions.
     */
    public fun <T> runAdaptive(
        name: String,
        targetCv: Double = 0.05,
        maxRounds: Int = 120,
        batchSize: Int = 10,
        block: () -> T,
    ): Pair<Result, Boolean> {
        require(maxRounds >= measureRounds) { "maxRounds below measureRounds" }
        var sink: Any? = null
        repeat(warmupRounds) { sink = block() }
        val samples = mutableListOf<Double>()
        var met = false
        while (samples.size < maxRounds) {
            repeat(minOf(batchSize, maxRounds - samples.size)) {
                val start = nanoClock()
                sink = block()
                samples += (nanoClock() - start) / 1_000_000.0
            }
            if (samples.size >= measureRounds) {
                val stats = SampleStats.of(samples.toDoubleArray())
                if (stats.coefficientOfVariation <= targetCv) {
                    met = true
                    break
                }
            }
        }
        check(sink != UNREACHABLE) { "unreachable" }
        val array = samples.toDoubleArray()
        return Result(name, array, SampleStats.of(array), 0) to met
    }

    private companion object {
        private val UNREACHABLE: Any = Any()
    }
}

/** Frame-time budget presets for the render paths that exist today. */
public object PerfBudgetPresets {
    /** 30 fps render: p95 frame time must stay under the frame interval. */
    public fun frameTime30Fps(): PerfBudget = PerfBudget("frame-time-30fps", "ms", BudgetStatistic.P95, 33.3)

    public fun frameTime60Fps(): PerfBudget = PerfBudget("frame-time-60fps", "ms", BudgetStatistic.P95, 16.7)

    /** 45 s Reel encode ceiling on the reference machine class. */
    public fun encode45s(): PerfBudget = PerfBudget("encode-45s", "s", BudgetStatistic.MEDIAN, 90.0)

    public fun peakHeapMb(ceilingMb: Double = 1536.0): PerfBudget = PerfBudget("peak-heap", "MB", BudgetStatistic.MAX, ceilingMb)

    public fun outputSizeMb(ceilingMb: Double = 25.0): PerfBudget = PerfBudget("output-size", "MB", BudgetStatistic.MAX, ceilingMb)

    public fun coldStartMs(ceilingMs: Double = 2500.0): PerfBudget = PerfBudget("cold-start", "ms", BudgetStatistic.P95, ceilingMs)
}

/**
 * Allocation/size accounting helpers: deterministic byte budgets for frames,
 * segments and caches, so size regressions are caught without a profiler.
 */
public object SizeBudgets {
    public fun frameBytes(
        width: Int,
        height: Int,
        bytesPerPixel: Int = 4,
    ): Long = width.toLong() * height * bytesPerPixel

    public fun sequenceBytes(
        width: Int,
        height: Int,
        frames: Int,
        bytesPerPixel: Int = 4,
    ): Long = frameBytes(width, height, bytesPerPixel) * frames

    /** Estimated bitrate in kbps for a file of [bytes] over [durationMs]. */
    public fun bitrateKbps(
        bytes: Long,
        durationMs: Long,
    ): Double {
        require(durationMs > 0) { "duration must be positive" }
        return bytes * 8.0 / durationMs
    }

    public fun sizeCheck(
        id: String,
        title: String,
        actualBytes: Long,
        ceilingBytes: Long,
    ): CheckResult {
        val measurement =
            Measurement(
                "sizeBytes",
                actualBytes.toDouble(),
                "B",
                "<= $ceilingBytes",
                actualBytes <= ceilingBytes,
            )
        return if (actualBytes <= ceilingBytes) {
            CheckResult.pass(id, title, listOf(measurement))
        } else {
            CheckResult.fail(
                id,
                title,
                "size $actualBytes B exceeds ceiling $ceilingBytes B by " +
                    "${QaMath.formatFixed((actualBytes.toDouble() / ceilingBytes - 1) * 100, 1)}%",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }

    /** Growth check between two size snapshots (cache/corpus creep). */
    public fun growthCheck(
        id: String,
        title: String,
        beforeBytes: Long,
        afterBytes: Long,
        maxGrowthFraction: Double = 0.10,
    ): CheckResult {
        require(beforeBytes > 0) { "before size must be positive" }
        val growth = afterBytes.toDouble() / beforeBytes - 1.0
        val measurement =
            Measurement(
                "growthPct",
                growth * 100,
                "%",
                "<= ${maxGrowthFraction * 100}",
                growth <= maxGrowthFraction,
            )
        return if (growth <= maxGrowthFraction) {
            CheckResult.pass(id, title, listOf(measurement))
        } else {
            CheckResult.fail(
                id,
                title,
                "grew ${QaMath.formatFixed(growth * 100, 1)}% ($beforeBytes -> $afterBytes B)",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }

    /** Log-scale sanity: orders of magnitude between two quantities. */
    public fun ordersOfMagnitude(
        a: Double,
        b: Double,
    ): Double {
        require(a > 0 && b > 0) { "values must be positive" }
        return abs(ln(a / b) / ln(10.0))
    }
}
