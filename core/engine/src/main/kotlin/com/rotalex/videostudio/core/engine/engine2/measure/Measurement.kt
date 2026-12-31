package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.CanonicalWriter
import com.rotalex.videostudio.core.engine.engine2.core.Hashing
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.MeasurementInvalid
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.core.Stats

/**
 * Measurement without swap (phase-4 deviation fix).
 *
 * Phase 4 timings were taken while the machine was swapping: numbers were
 * recorded, compared, and used to close phases, but they measured the swap
 * file, not the engine. This module makes a measurement carry its own
 * validity evidence:
 *
 *  - every sample records swap-in/swap-out deltas observed during it;
 *  - a run with any swap activity, excessive variance, too few samples or
 *    a changed environment fingerprint is INVALID and cannot be used for
 *    regression decisions or gate decisions;
 *  - statistics are robust (median/MAD/percentiles), never a bare mean.
 */

data class EnvFingerprint(
    val cpuModel: String,
    val cores: Int,
    val totalRamBytes: Long,
    val osName: String,
    val osVersion: String,
    val jvmVersion: String,
    val engineVersion: String,
    val storageKind: String,
) {
    fun canonical(): String =
        CanonicalWriter()
            .field("cpu", cpuModel)
            .field("cores", cores)
            .field("ram", totalRamBytes)
            .field("os", osName)
            .field("os_v", osVersion)
            .field("jvm", jvmVersion)
            .field("engine", engineVersion)
            .field("storage", storageKind)
            .build()

    fun digest(): String = Hashing.sha256Hex(canonical())

    /** Fields that must match for two measurements to be comparable. */
    fun comparabilityDiff(other: EnvFingerprint): List<String> {
        val diffs = mutableListOf<String>()
        if (cpuModel != other.cpuModel) diffs += "cpuModel: $cpuModel vs ${other.cpuModel}"
        if (cores != other.cores) diffs += "cores: $cores vs ${other.cores}"
        if (totalRamBytes != other.totalRamBytes) diffs += "totalRamBytes: $totalRamBytes vs ${other.totalRamBytes}"
        if (osName != other.osName) diffs += "osName: $osName vs ${other.osName}"
        if (jvmVersion != other.jvmVersion) diffs += "jvmVersion: $jvmVersion vs ${other.jvmVersion}"
        if (storageKind != other.storageKind) diffs += "storageKind: $storageKind vs ${other.storageKind}"
        return diffs
    }

    fun comparableWith(other: EnvFingerprint): Boolean = comparabilityDiff(other).isEmpty()
}

data class Sample(
    val durationNanos: Long,
    val swapInPages: Long,
    val swapOutPages: Long,
    val majorFaults: Long,
    val gcMillis: Long,
    val at: LogicalTime,
    val warmup: Boolean = false,
) {
    init {
        require(durationNanos > 0)
        require(swapInPages >= 0 && swapOutPages >= 0 && majorFaults >= 0 && gcMillis >= 0)
    }

    val swapContaminated: Boolean get() = swapInPages > 0 || swapOutPages > 0
    val durationMillis: Double get() = durationNanos / 1_000_000.0
}

enum class InvalidReason {
    SWAP_ACTIVITY,
    TOO_FEW_SAMPLES,
    EXCESSIVE_VARIANCE,
    GC_DOMINATED,
    MAJOR_FAULTS,
    NON_POSITIVE,
    ENVIRONMENT_CHANGED,
}

data class MeasurementPolicy(
    val minSamples: Int = 7,
    val maxCoefficientOfVariation: Double = 0.15,
    val maxGcFraction: Double = 0.25,
    val maxMajorFaultsPerSample: Long = 0,
    val allowSwap: Boolean = false,
) {
    init {
        require(minSamples >= 3)
        require(maxCoefficientOfVariation > 0.0)
        require(maxGcFraction in 0.0..1.0)
    }

    companion object {
        val STRICT = MeasurementPolicy()
        val RELAXED = MeasurementPolicy(minSamples = 5, maxCoefficientOfVariation = 0.30, maxGcFraction = 0.5)
    }
}

data class MeasurementSummary(
    val count: Int,
    val medianMillis: Double,
    val meanMillis: Double,
    val p95Millis: Double,
    val minMillis: Double,
    val maxMillis: Double,
    val stdDevMillis: Double,
    val madMillis: Double,
    val coefficientOfVariation: Double,
    val trimmedMeanMillis: Double,
)

data class Measurement(
    val name: String,
    val fingerprint: EnvFingerprint,
    val samples: List<Sample>,
    val policy: MeasurementPolicy,
) {
    val measured: List<Sample> get() = samples.filter { !it.warmup }
    val warmupCount: Int get() = samples.count { it.warmup }

    fun invalidReasons(): List<InvalidReason> {
        val reasons = mutableListOf<InvalidReason>()
        val data = measured
        if (data.size < policy.minSamples) reasons += InvalidReason.TOO_FEW_SAMPLES
        if (!policy.allowSwap && data.any { it.swapContaminated }) reasons += InvalidReason.SWAP_ACTIVITY
        if (data.any { it.majorFaults > policy.maxMajorFaultsPerSample }) reasons += InvalidReason.MAJOR_FAULTS
        if (data.isNotEmpty()) {
            val durations = data.map { it.durationMillis }
            if (Stats.coefficientOfVariation(durations) > policy.maxCoefficientOfVariation) {
                reasons += InvalidReason.EXCESSIVE_VARIANCE
            }
            val totalMillis = durations.sum()
            val gcMillis = data.sumOf { it.gcMillis }.toDouble()
            if (totalMillis > 0 && gcMillis / totalMillis > policy.maxGcFraction) {
                reasons += InvalidReason.GC_DOMINATED
            }
        }
        return reasons
    }

    val isValid: Boolean get() = invalidReasons().isEmpty()

    fun summary(): Outcome<MeasurementSummary> {
        val reasons = invalidReasons()
        if (reasons.isNotEmpty()) {
            return Outcome.err(
                MeasurementInvalid(
                    "measurement '$name' invalid: ${reasons.joinToString(",")}",
                    mapOf("name" to name, "reasons" to reasons.joinToString(",")),
                ),
            )
        }
        val durations = measured.map { it.durationMillis }
        return Outcome.ok(
            MeasurementSummary(
                count = durations.size,
                medianMillis = Stats.median(durations),
                meanMillis = Stats.mean(durations),
                p95Millis = Stats.percentile(durations, 95.0),
                minMillis = durations.min(),
                maxMillis = durations.max(),
                stdDevMillis = Stats.stdDev(durations),
                madMillis = Stats.mad(durations),
                coefficientOfVariation = Stats.coefficientOfVariation(durations),
                trimmedMeanMillis = Stats.trimmedMean(durations, 0.1),
            ),
        )
    }

    /** Summary even when invalid, for diagnostics only. Never for decisions. */
    fun diagnosticSummary(): MeasurementSummary? {
        val durations = measured.map { it.durationMillis }
        if (durations.isEmpty()) return null
        return MeasurementSummary(
            count = durations.size,
            medianMillis = Stats.median(durations),
            meanMillis = Stats.mean(durations),
            p95Millis = Stats.percentile(durations, 95.0),
            minMillis = durations.min(),
            maxMillis = durations.max(),
            stdDevMillis = Stats.stdDev(durations),
            madMillis = Stats.mad(durations),
            coefficientOfVariation = Stats.coefficientOfVariation(durations),
            trimmedMeanMillis = Stats.trimmedMean(durations, 0.1),
        )
    }

    fun render(): String =
        buildString {
            appendLine("measurement $name samples=${measured.size} warmup=$warmupCount valid=$isValid")
            val reasons = invalidReasons()
            if (reasons.isNotEmpty()) appendLine("  invalid: ${reasons.joinToString(",")}")
            diagnosticSummary()?.let { s ->
                appendLine(
                    "  median=${"%.3f".format(s.medianMillis)}ms p95=${"%.3f".format(s.p95Millis)}ms " +
                        "min=${"%.3f".format(s.minMillis)}ms max=${"%.3f".format(s.maxMillis)}ms " +
                        "cv=${"%.3f".format(s.coefficientOfVariation)}",
                )
            }
            val swap = measured.sumOf { it.swapInPages + it.swapOutPages }
            appendLine("  swapPages=$swap gcMillis=${measured.sumOf { it.gcMillis }} env=${fingerprint.digest().substring(0, 8)}")
        }
}

/** Builder that keeps warmup and measured samples separate by construction. */
class MeasurementBuilder(
    private val name: String,
    private val fingerprint: EnvFingerprint,
    private val policy: MeasurementPolicy = MeasurementPolicy.STRICT,
) {
    private val samples = mutableListOf<Sample>()

    fun warmup(sample: Sample): MeasurementBuilder = apply { samples += sample.copy(warmup = true) }

    fun sample(sample: Sample): MeasurementBuilder = apply { samples += sample.copy(warmup = false) }

    fun sampleMillis(
        durationMillis: Double,
        at: LogicalTime,
        swapInPages: Long = 0,
        swapOutPages: Long = 0,
        majorFaults: Long = 0,
        gcMillis: Long = 0,
        warmup: Boolean = false,
    ): MeasurementBuilder {
        val sample =
            Sample(
                durationNanos = (durationMillis * 1_000_000).toLong().coerceAtLeast(1),
                swapInPages = swapInPages,
                swapOutPages = swapOutPages,
                majorFaults = majorFaults,
                gcMillis = gcMillis,
                at = at,
                warmup = warmup,
            )
        samples += sample
        return this
    }

    fun build(): Measurement = Measurement(name, fingerprint, samples.toList(), policy)
}
