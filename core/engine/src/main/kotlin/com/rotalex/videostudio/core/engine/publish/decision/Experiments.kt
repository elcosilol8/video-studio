package com.rotalex.videostudio.core.engine.publish.decision

import com.rotalex.videostudio.core.engine.publish.core.SeededRandom
import com.rotalex.videostudio.core.engine.publish.core.StableHash
import com.rotalex.videostudio.core.engine.publish.core.clampDouble
import com.rotalex.videostudio.core.engine.publish.core.safeRatio
import com.rotalex.videostudio.core.engine.publish.metrics.Stats
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Experimentation for the decision loop: deterministic variant assignment,
 * sample-size planning, sequential evaluation with honest stopping rules, and
 * multi-armed bandits for recurring choices (hook style, posting hour, CTA).
 *
 * The guardrail throughout: small accounts produce small numbers, so every
 * verdict carries its evidence size and "not enough data yet" is a first-class
 * outcome, never dressed up as a winner.
 */

data class ExperimentVariant(
    val id: String,
    val weight: Double = 1.0,
) {
    init {
        require(id.isNotBlank()) { "variant id must not be blank" }
        require(weight > 0.0) { "variant weight must be positive" }
    }
}

data class Experiment(
    val id: String,
    val hypothesis: String,
    val variants: List<ExperimentVariant>,
    val primaryMetricId: String,
    val minimumViewsPerVariant: Long = 1000,
    val startedAtEpochSecond: Long,
) {
    init {
        require(variants.size >= 2) { "an experiment needs at least two variants" }
        require(variants.map { it.id }.distinct().size == variants.size) {
            "variant ids must be distinct"
        }
        require(hypothesis.isNotBlank()) { "state the hypothesis before running" }
    }

    /**
     * Deterministic assignment: the same unit (video, account-day, viewer
     * bucket) always lands in the same variant, across processes and retries.
     */
    fun assign(unitKey: String): ExperimentVariant {
        val totalWeight = variants.sumOf { it.weight }
        val draw = StableHash.unitInterval("$id|$unitKey") * totalWeight
        var cumulative = 0.0
        for (variant in variants) {
            cumulative += variant.weight
            if (draw < cumulative) return variant
        }
        return variants.last()
    }

    /** Expected share of units per variant under the weights. */
    fun expectedShares(): Map<String, Double> {
        val total = variants.sumOf { it.weight }
        return variants.associate { it.id to it.weight / total }
    }
}

/** Observed outcome for one variant. */
data class VariantOutcome(
    val variantId: String,
    val posts: Int,
    val views: Long,
    val successes: Long,
    val metricSum: Double = 0.0,
    val metricValues: List<Double> = emptyList(),
) {
    val conversionRate: Double get() = safeRatio(successes.toDouble(), views.toDouble())
    val meanMetric: Double
        get() =
            if (metricValues.isNotEmpty()) {
                Stats.mean(metricValues)
            } else {
                safeRatio(metricSum, posts.toDouble())
            }
}

enum class ExperimentVerdict {
    INSUFFICIENT_DATA,
    NO_DIFFERENCE,
    VARIANT_WINS,
    CONTROL_WINS,
}

data class ExperimentEvaluation(
    val experimentId: String,
    val verdict: ExperimentVerdict,
    val winningVariantId: String?,
    val pValue: Double,
    val relativeLift: Double,
    val explanation: String,
)

object ExperimentEvaluator {
    /**
     * Evaluates a two-variant conversion experiment. The minimum-views gate
     * fires before any statistics: below it the verdict is always
     * INSUFFICIENT_DATA, however dramatic the rates look.
     */
    fun evaluateConversion(
        experiment: Experiment,
        control: VariantOutcome,
        challenger: VariantOutcome,
        alpha: Double = 0.05,
    ): ExperimentEvaluation {
        require(alpha in 0.0..1.0) { "alpha out of range" }
        if (control.views < experiment.minimumViewsPerVariant ||
            challenger.views < experiment.minimumViewsPerVariant
        ) {
            return ExperimentEvaluation(
                experimentId = experiment.id,
                verdict = ExperimentVerdict.INSUFFICIENT_DATA,
                winningVariantId = null,
                pValue = 1.0,
                relativeLift = 0.0,
                explanation =
                    "views per variant (${control.views}/${challenger.views}) " +
                        "below the ${experiment.minimumViewsPerVariant} minimum",
            )
        }
        val pValue =
            Stats.twoProportionPValue(
                control.successes,
                control.views,
                challenger.successes,
                challenger.views,
            )
        val lift =
            if (control.conversionRate == 0.0) {
                0.0
            } else {
                (challenger.conversionRate - control.conversionRate) / control.conversionRate
            }
        return when {
            pValue > alpha ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.NO_DIFFERENCE,
                    null,
                    pValue,
                    lift,
                    "p=${formatP(pValue)} above alpha=$alpha; keep collecting or stop as a tie",
                )
            challenger.conversionRate > control.conversionRate ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.VARIANT_WINS,
                    challenger.variantId,
                    pValue,
                    lift,
                    "${challenger.variantId} converts better (p=${formatP(pValue)}, lift ${percent(lift)})",
                )
            else ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.CONTROL_WINS,
                    control.variantId,
                    pValue,
                    lift,
                    "${control.variantId} converts better (p=${formatP(pValue)}, lift ${percent(lift)})",
                )
        }
    }

    /** Mean-metric variant (e.g. completion rate per post) via Welch's test. */
    fun evaluateMeanMetric(
        experiment: Experiment,
        control: VariantOutcome,
        challenger: VariantOutcome,
        alpha: Double = 0.05,
        minimumPostsPerVariant: Int = 8,
    ): ExperimentEvaluation {
        if (control.metricValues.size < minimumPostsPerVariant ||
            challenger.metricValues.size < minimumPostsPerVariant
        ) {
            return ExperimentEvaluation(
                experiment.id,
                ExperimentVerdict.INSUFFICIENT_DATA,
                null,
                1.0,
                0.0,
                "posts per variant (${control.metricValues.size}/${challenger.metricValues.size}) " +
                    "below the $minimumPostsPerVariant minimum",
            )
        }
        val pValue = Stats.welchPValue(control.metricValues, challenger.metricValues)
        val lift =
            if (control.meanMetric == 0.0) {
                0.0
            } else {
                (challenger.meanMetric - control.meanMetric) / abs(control.meanMetric)
            }
        return when {
            pValue > alpha ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.NO_DIFFERENCE,
                    null,
                    pValue,
                    lift,
                    "p=${formatP(pValue)} above alpha=$alpha",
                )
            challenger.meanMetric > control.meanMetric ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.VARIANT_WINS,
                    challenger.variantId,
                    pValue,
                    lift,
                    "${challenger.variantId} mean is higher (p=${formatP(pValue)})",
                )
            else ->
                ExperimentEvaluation(
                    experiment.id,
                    ExperimentVerdict.CONTROL_WINS,
                    control.variantId,
                    pValue,
                    lift,
                    "${control.variantId} mean is higher (p=${formatP(pValue)})",
                )
        }
    }

    private fun formatP(pValue: Double): String = if (pValue < 0.001) "<0.001" else ((pValue * 1000).toInt() / 1000.0).toString()

    private fun percent(ratio: Double): String = "${(ratio * 1000).toInt() / 10.0}%"
}

object SampleSizePlanner {
    /**
     * Views per variant to detect a relative lift on a baseline conversion
     * rate with the given power (normal approximation, two-sided alpha).
     */
    fun viewsPerVariant(
        baselineRate: Double,
        relativeLift: Double,
        alpha: Double = 0.05,
        power: Double = 0.8,
    ): Long {
        require(baselineRate in 0.0..1.0 && baselineRate > 0.0) { "baselineRate out of range" }
        require(relativeLift > 0.0) { "relativeLift must be positive" }
        val challengerRate = clampDouble(baselineRate * (1 + relativeLift), 0.0, 0.999)
        val zAlpha = inverseNormalCdf(1 - alpha / 2)
        val zPower = inverseNormalCdf(power)
        val pooled = (baselineRate + challengerRate) / 2
        val numerator = (zAlpha + zPower) * (zAlpha + zPower) * 2 * pooled * (1 - pooled)
        val denominator = (challengerRate - baselineRate) * (challengerRate - baselineRate)
        return kotlin.math.ceil(numerator / denominator).toLong()
    }

    /** Days to reach the sample at the account's current views per day. */
    fun daysToSample(
        viewsPerVariant: Long,
        variants: Int,
        viewsPerDay: Double,
    ): Double {
        require(viewsPerDay > 0) { "viewsPerDay must be positive" }
        return viewsPerVariant * variants / viewsPerDay
    }

    /** Inverse normal CDF (Acklam's approximation), accurate to ~1e-4. */
    fun inverseNormalCdf(p: Double): Double {
        require(p in 0.0..1.0 && p > 0.0 && p < 1.0) { "p out of range: $p" }
        val a =
            doubleArrayOf(
                -3.969683028665376e+01,
                2.209460984245205e+02,
                -2.759285984469534e+02,
                1.383577518672690e+02,
                -3.066479806614716e+01,
                2.506628277459239e+00,
            )
        val b =
            doubleArrayOf(
                -5.447609879822406e+01,
                1.615858368580409e+02,
                -1.556989798598866e+02,
                6.680131188771972e+01,
                -1.328068155288572e+01,
            )
        val c =
            doubleArrayOf(
                -7.784894002430293e-03,
                -3.223964580411365e-01,
                -2.400758277161838e+00,
                -2.549732539343734e+00,
                4.374664141464968e+00,
                2.938163982698783e+00,
            )
        val d = doubleArrayOf(7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00)
        val pLow = 0.02425
        val pHigh = 1 - pLow
        return when {
            p < pLow -> {
                val q = sqrt(-2 * ln(p))
                (((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) /
                    ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1)
            }
            p <= pHigh -> {
                val q = p - 0.5
                val r = q * q
                (((((a[0] * r + a[1]) * r + a[2]) * r + a[3]) * r + a[4]) * r + a[5]) * q /
                    (((((b[0] * r + b[1]) * r + b[2]) * r + b[3]) * r + b[4]) * r + 1)
            }
            else -> {
                val q = sqrt(-2 * ln(1 - p))
                -(((((c[0] * q + c[1]) * q + c[2]) * q + c[3]) * q + c[4]) * q + c[5]) /
                    ((((d[0] * q + d[1]) * q + d[2]) * q + d[3]) * q + 1)
            }
        }
    }
}

/** One arm of a bandit: a recurring choice with observed rewards. */
data class BanditArm(
    val id: String,
    val pulls: Long = 0,
    val totalReward: Double = 0.0,
    val successes: Long = 0,
    val failures: Long = 0,
) {
    val meanReward: Double get() = safeRatio(totalReward, pulls.toDouble())

    fun record(
        reward: Double,
        success: Boolean,
    ): BanditArm =
        copy(
            pulls = pulls + 1,
            totalReward = totalReward + reward,
            successes = successes + if (success) 1 else 0,
            failures = failures + if (success) 0 else 1,
        )
}

enum class BanditStrategy {
    EPSILON_GREEDY,
    UCB1,
    THOMPSON,
}

/**
 * Multi-armed bandit for recurring editorial choices. All randomness comes
 * from the caller's seeded generator, so a sequence of choices replays
 * exactly from the recorded seed and reward history.
 */
class Bandit(
    arms: List<BanditArm>,
    val strategy: BanditStrategy = BanditStrategy.UCB1,
    val epsilon: Double = 0.1,
) {
    private val state = arms.associateBy { it.id }.toMutableMap()

    init {
        require(arms.isNotEmpty()) { "a bandit needs at least one arm" }
        require(epsilon in 0.0..1.0) { "epsilon out of range" }
    }

    fun arms(): List<BanditArm> = state.values.sortedBy { it.id }

    fun arm(id: String): BanditArm = state.getValue(id)

    val totalPulls: Long get() = state.values.sumOf { it.pulls }

    fun choose(random: SeededRandom): BanditArm {
        val arms = arms()
        // Untried arms first: no strategy can rank what it has never seen.
        arms.firstOrNull { it.pulls == 0L }?.let { return it }
        return when (strategy) {
            BanditStrategy.EPSILON_GREEDY ->
                if (random.nextDouble() < epsilon) {
                    random.pick(arms)
                } else {
                    arms.maxWith(compareBy<BanditArm> { it.meanReward }.thenBy { it.id })
                }
            BanditStrategy.UCB1 ->
                arms.maxWith(
                    compareBy<BanditArm> { ucbScore(it) }.thenBy { it.id },
                )
            BanditStrategy.THOMPSON ->
                arms.maxWith(
                    compareBy<BanditArm> {
                        random.nextBeta(it.successes + 1.0, it.failures + 1.0)
                    }.thenBy { it.id },
                )
        }
    }

    /** UCB1 score: mean reward plus the exploration bonus. */
    fun ucbScore(arm: BanditArm): Double {
        if (arm.pulls == 0L) return Double.POSITIVE_INFINITY
        val bonus = sqrt(2.0 * ln(maxOf(totalPulls, 1L).toDouble()) / arm.pulls)
        return arm.meanReward + bonus
    }

    fun record(
        armId: String,
        reward: Double,
        success: Boolean,
    ) {
        val current = state[armId] ?: throw IllegalArgumentException("unknown arm: $armId")
        state[armId] = current.record(reward, success)
    }

    /** Best arm by observed mean, with its evidence size. */
    fun leader(): BanditArm = arms().maxWith(compareBy<BanditArm> { it.meanReward }.thenBy { it.pulls }.thenBy { it.id })

    /** Regret estimate against the leader for the pulls made so far. */
    fun estimatedRegret(): Double {
        val best = leader().meanReward
        return arms().sumOf { (best - it.meanReward) * it.pulls }
    }
}

/** A recorded decision: what was chosen, why, and on what evidence. */
data class DecisionRecord(
    val id: String,
    val decidedAtEpochSecond: Long,
    val subject: String,
    val choice: String,
    val rationale: String,
    val evidenceSummary: String,
    val experimentId: String? = null,
    val reviewAtEpochSecond: Long? = null,
)

class DecisionLog {
    private val records = mutableListOf<DecisionRecord>()

    fun record(decision: DecisionRecord): DecisionRecord {
        require(records.none { it.id == decision.id }) { "duplicate decision id: ${decision.id}" }
        records += decision
        return decision
    }

    fun all(): List<DecisionRecord> = records.sortedBy { it.decidedAtEpochSecond }

    fun dueForReview(nowEpochSecond: Long): List<DecisionRecord> =
        records
            .filter { it.reviewAtEpochSecond != null && it.reviewAtEpochSecond <= nowEpochSecond }
            .sortedBy { it.reviewAtEpochSecond }

    fun forSubject(subject: String): List<DecisionRecord> = records.filter { it.subject == subject }.sortedBy { it.decidedAtEpochSecond }

    fun latestForSubject(subject: String): DecisionRecord? = forSubject(subject).lastOrNull()
}
