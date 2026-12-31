package com.rotalex.videostudio.core.engine.data

/** One variant in an A/B (or A/B/C...) experiment. */
data class Variant(
    val id: String,
    val weight: Double = 1.0,
    val parameters: Map<String, String> = emptyMap(),
) {
    init {
        require(id.isNotBlank()) { "variant id must not be blank" }
        require(weight >= 0.0) { "weight must be >= 0" }
    }
}

/** Assignment of a subject to a variant, with the hash bucket used. */
data class VariantAssignment(
    val subjectId: String,
    val experimentId: String,
    val variantId: String,
    val bucket: Double,
)

/** Outcome counts for one variant. */
data class VariantOutcome(
    val variantId: String,
    val exposures: Int,
    val conversions: Int,
) {
    /** Conversion rate 0..1. */
    val rate: Double get() = if (exposures == 0) 0.0 else conversions.toDouble() / exposures
}

/** Statistical comparison of two variants. */
data class AbComparison(
    val control: VariantOutcome,
    val treatment: VariantOutcome,
    val absoluteLift: Double,
    val relativeLift: Double?,
    val zScore: Double,
    val pValue: Double,
    val significantAt95: Boolean,
    val requiredSamplePerVariant: Int,
)

/**
 * Deterministic A/B variant assignment and analysis.
 *
 * Assignment hashes (experimentId, subjectId) with FNV-1a + a finaliser
 * mix, so the same subject always lands in the same variant on every
 * machine and render, with no stored state. Changing weights only moves
 * subjects whose bucket crosses a boundary (consistent bucketing), and
 * experiments are independent because the experiment id salts the hash.
 */
object Variants {
    /** Stable 64-bit hash of a string (FNV-1a + splitmix finaliser). */
    fun stableHash(text: String): Long {
        var hash = -3750763034362895579L
        for (ch in text) {
            hash = hash xor ch.code.toLong()
            hash *= 1099511628211L
        }
        // Splitmix64 finaliser for avalanche quality.
        var z = hash + -7046029254386353131L
        z = (z xor (z ushr 30)) * -4658895280553007687L
        z = (z xor (z ushr 27)) * -7723592293110705685L
        return z xor (z ushr 31)
    }

    /** Bucket in [0, 1) for a subject in an experiment. */
    fun bucket(
        experimentId: String,
        subjectId: String,
    ): Double {
        val hash = stableHash("$experimentId\u0000$subjectId")
        // Use top 53 bits for a uniform double.
        return (hash ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** Assigns [subjectId] to a variant of [experimentId] by weight. */
    fun assign(
        experimentId: String,
        subjectId: String,
        variants: List<Variant>,
    ): VariantAssignment {
        require(variants.isNotEmpty()) { "at least one variant required" }
        val totalWeight = variants.sumOf { it.weight }
        require(totalWeight > 0.0) { "variant weights must sum positive" }
        val bucket = bucket(experimentId, subjectId)
        var cumulative = 0.0
        for (variant in variants) {
            cumulative += variant.weight / totalWeight
            if (bucket < cumulative) {
                return VariantAssignment(subjectId, experimentId, variant.id, bucket)
            }
        }
        return VariantAssignment(subjectId, experimentId, variants.last().id, bucket)
    }

    /** Assigns many subjects; returns counts per variant id. */
    fun distribution(
        experimentId: String,
        subjectIds: List<String>,
        variants: List<Variant>,
    ): Map<String, Int> {
        val counts = variants.associate { it.id to 0 }.toMutableMap()
        for (subject in subjectIds) {
            val assignment = assign(experimentId, subject, variants)
            counts[assignment.variantId] = (counts[assignment.variantId] ?: 0) + 1
        }
        return counts
    }

    /**
     * Deterministic per-render variant for batch production: render index
     * seeds the bucket, so a batch of N renders splits by weight and is
     * reproducible from the batch seed alone.
     */
    fun variantForRender(
        experimentId: String,
        batchSeed: Long,
        renderIndex: Int,
        variants: List<Variant>,
    ): Variant {
        val assignment = assign(experimentId, "$batchSeed:$renderIndex", variants)
        return variants.first { it.id == assignment.variantId }
    }

    /**
     * Two-proportion z-test comparing treatment vs control, with the
     * sample size needed per variant to detect the observed lift at
     * 80% power / 5% alpha (normal approximation).
     */
    fun compare(
        control: VariantOutcome,
        treatment: VariantOutcome,
    ): AbComparison {
        val p1 = control.rate
        val p2 = treatment.rate
        val n1 = control.exposures
        val n2 = treatment.exposures
        val pooled =
            if (n1 + n2 == 0) {
                0.0
            } else {
                (control.conversions + treatment.conversions).toDouble() / (n1 + n2)
            }
        val standardError =
            if (n1 == 0 || n2 == 0 || pooled == 0.0 || pooled == 1.0) {
                0.0
            } else {
                kotlin.math.sqrt(pooled * (1.0 - pooled) * (1.0 / n1 + 1.0 / n2))
            }
        val z = if (standardError == 0.0) 0.0 else (p2 - p1) / standardError
        val pValue = 2.0 * (1.0 - normalCdf(kotlin.math.abs(z)))
        return AbComparison(
            control = control,
            treatment = treatment,
            absoluteLift = p2 - p1,
            relativeLift = if (p1 == 0.0) null else (p2 - p1) / p1,
            zScore = z,
            pValue = pValue.coerceIn(0.0, 1.0),
            significantAt95 = pValue < 0.05,
            requiredSamplePerVariant = requiredSampleSize(p1, p2),
        )
    }

    /** Sample size per variant to detect p1 -> p2 (alpha .05, power .8). */
    fun requiredSampleSize(
        p1: Double,
        p2: Double,
    ): Int {
        val delta = kotlin.math.abs(p2 - p1)
        if (delta == 0.0) return Int.MAX_VALUE
        val zAlpha = 1.959964
        val zBeta = 0.841621
        val pooled = (p1 + p2) / 2.0
        val numerator = (
            zAlpha * kotlin.math.sqrt(2.0 * pooled * (1.0 - pooled)) +
                zBeta * kotlin.math.sqrt(p1 * (1.0 - p1) + p2 * (1.0 - p2))
        )
        return kotlin.math.ceil(numerator * numerator / (delta * delta)).toInt()
    }

    /** Standard normal CDF via erf approximation. */
    fun normalCdf(x: Double): Double = 0.5 * (1.0 + erf(x / kotlin.math.sqrt(2.0)))

    /** Error function, Abramowitz-Stegun 7.1.26 approximation. */
    fun erf(x: Double): Double {
        val sign = if (x < 0) -1.0 else 1.0
        val ax = kotlin.math.abs(x)
        val t = 1.0 / (1.0 + 0.3275911 * ax)
        val polynomial =
            t * (
                0.254829592 + t * (
                    -0.284496736 + t * (
                        1.421413741 +
                            t * (-1.453152027 + t * 1.061405429)
                    )
                )
            )
        return sign * (1.0 - polynomial * kotlin.math.exp(-ax * ax))
    }

    /**
     * Wilson score interval for a proportion: honest uncertainty for
     * small samples, unlike the normal approximation.
     */
    fun wilsonInterval(
        conversions: Int,
        exposures: Int,
        z: Double = 1.959964,
    ): Pair<Double, Double> {
        if (exposures == 0) return 0.0 to 1.0
        val p = conversions.toDouble() / exposures
        val denominator = 1.0 + z * z / exposures
        val centre = (p + z * z / (2.0 * exposures)) / denominator
        val margin =
            z *
                kotlin.math.sqrt(
                    p * (1.0 - p) / exposures + z * z / (4.0 * exposures * exposures),
                ) / denominator
        return (centre - margin).coerceIn(0.0, 1.0) to (centre + margin).coerceIn(0.0, 1.0)
    }

    /**
     * Factorial variant generation: cartesian product of parameter axes,
     * capped, with stable ids. For thumbnail/title/hook matrices.
     */
    fun factorial(
        axes: Map<String, List<String>>,
        maxVariants: Int = 64,
    ): List<Variant> {
        require(axes.isNotEmpty()) { "at least one axis required" }
        var combinations = listOf<Map<String, String>>(emptyMap())
        for ((axis, values) in axes.toSortedMap()) {
            require(values.isNotEmpty()) { "axis $axis has no values" }
            combinations =
                combinations.flatMap { existing ->
                    values.map { value -> existing + (axis to value) }
                }
            require(combinations.size <= maxVariants) {
                "factorial exceeds $maxVariants variants (${combinations.size})"
            }
        }
        return combinations.mapIndexed { index, parameters ->
            Variant(
                id = "v${index + 1}",
                parameters = parameters,
            )
        }
    }
}
