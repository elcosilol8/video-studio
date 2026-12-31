package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.MeasurementInvalid
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.Stats
import kotlin.math.abs

/**
 * Regression decisions on top of valid measurements.
 *
 * A decision requires: both measurements valid (swap-free etc.), comparable
 * environments, a median shift beyond the noise threshold, AND statistical
 * evidence (Mann-Whitney z + Cliff's delta). A single faster run proves
 * nothing; that discipline is the point of the no-swap fix.
 */

enum class Verdict { IMPROVEMENT, REGRESSION, NO_CHANGE, INCONCLUSIVE }

data class ComparisonPolicy(
    val minMedianShiftFraction: Double = 0.03,
    val minAbsZ: Double = 1.96,
    val minAbsCliffsDelta: Double = 0.33,
) {
    init {
        require(minMedianShiftFraction >= 0.0)
        require(minAbsZ > 0.0)
        require(minAbsCliffsDelta in 0.0..1.0)
    }
}

data class Comparison(
    val baselineName: String,
    val candidateName: String,
    val baselineMedianMillis: Double,
    val candidateMedianMillis: Double,
    val medianShiftFraction: Double,
    val speedup: Double,
    val zScore: Double,
    val cliffsDelta: Double,
    val verdict: Verdict,
    val explanation: String,
) {
    fun render(): String =
        "$candidateName vs $baselineName: median ${"%.3f".format(baselineMedianMillis)}ms -> " +
            "${"%.3f".format(candidateMedianMillis)}ms speedup=${"%.3f".format(speedup)}x " +
            "shift=${"%.1f".format(medianShiftFraction * 100)}% z=${"%.2f".format(zScore)} " +
            "delta=${"%.2f".format(cliffsDelta)} verdict=$verdict ($explanation)"
}

object Regression {
    fun compare(
        baseline: Measurement,
        candidate: Measurement,
        policy: ComparisonPolicy = ComparisonPolicy(),
    ): Outcome<Comparison> {
        if (!baseline.isValid) {
            return Outcome.err(
                MeasurementInvalid(
                    "baseline '${baseline.name}' invalid: ${baseline.invalidReasons()}",
                    mapOf("side" to "baseline"),
                ),
            )
        }
        if (!candidate.isValid) {
            return Outcome.err(
                MeasurementInvalid(
                    "candidate '${candidate.name}' invalid: ${candidate.invalidReasons()}",
                    mapOf("side" to "candidate"),
                ),
            )
        }
        val diffs = baseline.fingerprint.comparabilityDiff(candidate.fingerprint)
        if (diffs.isNotEmpty()) {
            return Outcome.err(
                MeasurementInvalid(
                    "environments not comparable: ${diffs.joinToString("; ")}",
                    mapOf("diffs" to diffs.joinToString("|")),
                ),
            )
        }
        val baseDurations = baseline.measured.map { it.durationMillis }
        val candDurations = candidate.measured.map { it.durationMillis }
        val baseMedian = Stats.median(baseDurations)
        val candMedian = Stats.median(candDurations)
        val shift = (candMedian - baseMedian) / baseMedian
        val speedup = baseMedian / candMedian
        // z > 0 means candidate durations tend to be larger (slower).
        val z = Stats.mannWhitneyZ(candDurations, baseDurations)
        val delta = Stats.cliffsDelta(candDurations, baseDurations)
        val significant = abs(z) >= policy.minAbsZ && abs(delta) >= policy.minAbsCliffsDelta
        val material = abs(shift) >= policy.minMedianShiftFraction
        val (verdict, explanation) =
            when {
                !material && !significant ->
                    Verdict.NO_CHANGE to "shift below noise threshold and not significant"
                !material && significant ->
                    Verdict.NO_CHANGE to "statistically detectable but below materiality threshold"
                material && !significant ->
                    Verdict.INCONCLUSIVE to "median shift is material but evidence is weak; collect more samples"
                shift < 0 -> Verdict.IMPROVEMENT to "material and significant improvement"
                else -> Verdict.REGRESSION to "material and significant regression"
            }
        return Outcome.ok(
            Comparison(
                baselineName = baseline.name,
                candidateName = candidate.name,
                baselineMedianMillis = baseMedian,
                candidateMedianMillis = candMedian,
                medianShiftFraction = shift,
                speedup = speedup,
                zScore = z,
                cliffsDelta = delta,
                verdict = verdict,
                explanation = explanation,
            ),
        )
    }
}

/**
 * A stored baseline: measurement summary plus the fingerprint it was taken
 * under. Baselines expire when the environment changes; comparing against a
 * stale baseline is rejected instead of silently misleading.
 */
data class Baseline(
    val name: String,
    val summary: MeasurementSummary,
    val fingerprint: EnvFingerprint,
    val engineVersion: String,
) {
    fun checkCandidate(candidate: Measurement): List<String> {
        val problems = mutableListOf<String>()
        if (!candidate.isValid) problems += "candidate invalid: ${candidate.invalidReasons()}"
        problems +=
            fingerprint
                .comparabilityDiff(candidate.fingerprint)
                .map { "environment changed: $it" }
        return problems
    }

    companion object {
        fun from(measurement: Measurement): Outcome<Baseline> =
            measurement.summary().map { summary ->
                Baseline(measurement.name, summary, measurement.fingerprint, measurement.fingerprint.engineVersion)
            }
    }
}

/**
 * Benchmark plan: warmup count, measured count, interleaving for A/B runs.
 * Interleaving (ABAB...) cancels slow drift (thermal, background load)
 * better than AAA...BBB..., and the order is deterministic.
 */
data class BenchPlan(
    val warmupRounds: Int,
    val measuredRounds: Int,
    val interleave: Boolean = true,
) {
    init {
        require(warmupRounds >= 0)
        require(measuredRounds >= 3)
    }

    enum class Side { A, B }

    data class Step(
        val round: Int,
        val side: Side,
        val warmup: Boolean,
    )

    fun steps(): List<Step> {
        val out = mutableListOf<Step>()

        fun addRounds(
            rounds: Int,
            warmup: Boolean,
            startRound: Int,
        ) {
            for (r in 0 until rounds) {
                if (interleave) {
                    // Alternate which side goes first each round (AB, BA, AB...)
                    // to cancel first-run advantage.
                    if (r % 2 == 0) {
                        out += Step(startRound + r, Side.A, warmup)
                        out += Step(startRound + r, Side.B, warmup)
                    } else {
                        out += Step(startRound + r, Side.B, warmup)
                        out += Step(startRound + r, Side.A, warmup)
                    }
                }
            }
            if (!interleave) {
                for (r in 0 until rounds) out += Step(startRound + r, Side.A, warmup)
                for (r in 0 until rounds) out += Step(startRound + r, Side.B, warmup)
            }
        }
        addRounds(warmupRounds, warmup = true, startRound = 0)
        addRounds(measuredRounds, warmup = false, startRound = warmupRounds)
        return out
    }

    companion object {
        val DEFAULT = BenchPlan(warmupRounds = 3, measuredRounds = 11)
        val QUICK = BenchPlan(warmupRounds = 2, measuredRounds = 7)
        val THOROUGH = BenchPlan(warmupRounds = 5, measuredRounds = 21)
    }
}

/**
 * Sequential stopping: keep sampling until the median estimate is stable
 * (relative MAD below target) or the sample cap is hit. Prevents both
 * under-sampling noisy code and wasting minutes on stable code.
 */
class StoppingRule(
    private val minSamples: Int,
    private val maxSamples: Int,
    private val targetRelativeMad: Double,
) {
    init {
        require(minSamples >= 3)
        require(maxSamples >= minSamples)
        require(targetRelativeMad > 0.0)
    }

    enum class Decision { CONTINUE, STOP_STABLE, STOP_CAP }

    fun decide(durationsMillis: List<Double>): Decision {
        if (durationsMillis.size >= maxSamples) return Decision.STOP_CAP
        if (durationsMillis.size < minSamples) return Decision.CONTINUE
        val median = Stats.median(durationsMillis)
        if (median == 0.0) return Decision.CONTINUE
        val relativeMad = Stats.mad(durationsMillis) / abs(median)
        return if (relativeMad <= targetRelativeMad) Decision.STOP_STABLE else Decision.CONTINUE
    }
}
