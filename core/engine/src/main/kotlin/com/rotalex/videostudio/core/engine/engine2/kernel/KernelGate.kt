package com.rotalex.videostudio.core.engine.engine2.kernel

import com.rotalex.videostudio.core.engine.engine2.core.GateRejected
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.measure.Measurement
import com.rotalex.videostudio.core.engine.engine2.measure.Regression
import com.rotalex.videostudio.core.engine.engine2.measure.Verdict
import kotlin.math.abs

/**
 * Idea 60 — SkSL/JNI kernels, only behind a profiling gate.
 *
 * Native kernels (SkSL on GPU, or JNI/C) are adopted per-kernel, never
 * wholesale, and only when profiling proves all of:
 *  1. correctness parity with the pure-Kotlin reference (pixel tolerance);
 *  2. a material, statistically significant speedup on valid (swap-free)
 *     measurements in comparable environments;
 *  3. compile/load cost amortizes over the expected call count;
 *  4. memory footprint stays inside budget.
 *
 * Otherwise the pure-Kotlin implementation remains canonical. The gate
 * decision is data: it can be stored, diffed and re-run when hardware or
 * the kernel changes. No gate pass, no native code in production.
 */

enum class KernelBackend { PURE_KOTLIN, SKSL_GPU, JNI_NATIVE }

data class KernelSpec(
    val id: String,
    val version: Int,
    val description: String,
    val inputBytesPerCall: Long,
    val outputBytesPerCall: Long,
    val expectedCallsPerRender: Long,
) {
    init {
        require(id.isNotBlank() && version >= 1)
        require(inputBytesPerCall >= 0 && outputBytesPerCall >= 0 && expectedCallsPerRender > 0)
    }

    fun identity(): String = "$id-v$version"
}

data class ParityResult(
    val maxAbsDiff: Double,
    val meanAbsDiff: Double,
    val mismatchedPixels: Long,
    val totalPixels: Long,
    val tolerance: Double,
) {
    val mismatchFraction: Double
        get() = if (totalPixels == 0L) 0.0 else mismatchedPixels.toDouble() / totalPixels.toDouble()
    val withinTolerance: Boolean
        get() = maxAbsDiff <= tolerance && mismatchFraction <= 0.001

    companion object {
        /** Compare two RGBA float buffers (values in [0,1]). */
        fun compare(
            reference: FloatArray,
            candidate: FloatArray,
            tolerance: Double = 1.0 / 255.0,
        ): ParityResult {
            require(reference.size == candidate.size) { "buffer size mismatch" }
            require(reference.size % 4 == 0) { "RGBA buffers must be multiple of 4" }
            var maxDiff = 0.0
            var sumDiff = 0.0
            var mismatched = 0L
            var i = 0
            while (i < reference.size) {
                var pixelMismatch = false
                for (c in 0 until 4) {
                    val diff = abs(reference[i + c].toDouble() - candidate[i + c].toDouble())
                    if (diff > maxDiff) maxDiff = diff
                    sumDiff += diff
                    if (diff > tolerance) pixelMismatch = true
                }
                if (pixelMismatch) mismatched++
                i += 4
            }
            val pixels = (reference.size / 4).toLong()
            return ParityResult(
                maxAbsDiff = maxDiff,
                meanAbsDiff = if (reference.isEmpty()) 0.0 else sumDiff / reference.size,
                mismatchedPixels = mismatched,
                totalPixels = pixels,
                tolerance = tolerance,
            )
        }
    }
}

data class KernelCandidate(
    val spec: KernelSpec,
    val backend: KernelBackend,
    val parity: ParityResult,
    val compileMillis: Double,
    val residentMemoryBytes: Long,
    val measurement: Measurement,
) {
    init {
        require(compileMillis >= 0.0)
        require(residentMemoryBytes >= 0)
    }
}

data class GatePolicy(
    val minSpeedup: Double = 1.5,
    val maxAmortizationRenders: Double = 10.0,
    val maxResidentMemoryBytes: Long = 256L * 1024 * 1024,
    val requireSignificant: Boolean = true,
) {
    init {
        require(minSpeedup > 1.0)
        require(maxAmortizationRenders > 0.0)
        require(maxResidentMemoryBytes > 0)
    }
}

enum class GateFailure {
    PARITY,
    SPEEDUP_TOO_SMALL,
    NOT_SIGNIFICANT,
    AMORTIZATION,
    MEMORY_BUDGET,
    INVALID_MEASUREMENT,
    ENVIRONMENT_MISMATCH,
}

data class GateDecision(
    val kernelId: String,
    val backend: KernelBackend,
    val adopted: Boolean,
    val failures: List<GateFailure>,
    val speedup: Double?,
    val breakEvenCalls: Double?,
    val explanation: String,
) {
    fun render(): String =
        "kernel $kernelId backend=$backend adopted=$adopted " +
            "speedup=${speedup?.let { "%.3fx".format(it) } ?: "n/a"} " +
            "breakEvenCalls=${breakEvenCalls?.let { "%.0f".format(it) } ?: "n/a"} " +
            "failures=$failures ($explanation)"
}

object KernelGate {
    /**
     * Evaluate [candidate] against the pure-Kotlin [reference] measurement.
     * Every criterion is checked and reported; the decision lists all
     * failures, not just the first, so one profiling run is enough to act.
     */
    fun evaluate(
        reference: Measurement,
        candidate: KernelCandidate,
        policy: GatePolicy = GatePolicy(),
    ): GateDecision {
        val failures = mutableListOf<GateFailure>()
        if (!candidate.parity.withinTolerance) failures += GateFailure.PARITY
        if (candidate.residentMemoryBytes > policy.maxResidentMemoryBytes) {
            failures += GateFailure.MEMORY_BUDGET
        }
        if (!reference.isValid || !candidate.measurement.isValid) {
            failures += GateFailure.INVALID_MEASUREMENT
            return decision(
                candidate,
                failures,
                null,
                null,
                "measurements must be valid (swap-free) before any adoption decision",
            )
        }
        if (!reference.fingerprint.comparableWith(candidate.measurement.fingerprint)) {
            failures += GateFailure.ENVIRONMENT_MISMATCH
            return decision(
                candidate,
                failures,
                null,
                null,
                "reference and candidate measured in different environments",
            )
        }
        val comparison =
            Regression.compare(reference, candidate.measurement).valueOrNull()
                ?: return decision(
                    candidate,
                    failures + GateFailure.INVALID_MEASUREMENT,
                    null,
                    null,
                    "comparison rejected",
                )
        val speedup = comparison.speedup
        if (speedup < policy.minSpeedup) failures += GateFailure.SPEEDUP_TOO_SMALL
        if (policy.requireSignificant && comparison.verdict != Verdict.IMPROVEMENT) {
            failures += GateFailure.NOT_SIGNIFICANT
        }
        // Amortization: compile cost must be repaid by per-call savings
        // within maxAmortizationRenders renders.
        val refMedian = comparison.baselineMedianMillis
        val candMedian = comparison.candidateMedianMillis
        val savingPerCall = refMedian - candMedian
        val breakEvenCalls = if (savingPerCall > 0) candidate.compileMillis / savingPerCall else null
        if (breakEvenCalls == null) {
            failures += GateFailure.AMORTIZATION
        } else {
            val budgetCalls = policy.maxAmortizationRenders * candidate.spec.expectedCallsPerRender
            if (breakEvenCalls > budgetCalls) failures += GateFailure.AMORTIZATION
        }
        val explanation =
            if (failures.isEmpty()) {
                "parity ok, speedup ${"%.2fx".format(speedup)}, compile amortizes in " +
                    "${"%.0f".format(breakEvenCalls ?: 0.0)} calls"
            } else {
                "rejected: ${failures.joinToString(",")}; pure-Kotlin remains canonical"
            }
        return decision(candidate, failures, speedup, breakEvenCalls, explanation)
    }

    private fun decision(
        candidate: KernelCandidate,
        failures: List<GateFailure>,
        speedup: Double?,
        breakEvenCalls: Double?,
        explanation: String,
    ): GateDecision =
        GateDecision(
            kernelId = candidate.spec.identity(),
            backend = candidate.backend,
            adopted = failures.isEmpty(),
            failures = failures,
            speedup = speedup,
            breakEvenCalls = breakEvenCalls,
            explanation = explanation,
        )
}

/**
 * Registry of kernels and their gate decisions. Selection falls back to
 * pure Kotlin unless a decision adopted a native backend for the exact
 * kernel version — a version bump invalidates prior adoption.
 */
class KernelRegistry {
    private val specs = LinkedHashMap<String, KernelSpec>()
    private val decisions = LinkedHashMap<String, GateDecision>()

    fun register(spec: KernelSpec): Outcome<KernelSpec> {
        val existing = specs[spec.identity()]
        if (existing != null && existing != spec) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core.StateConflict(
                    spec.identity(),
                    "identical spec",
                    "different spec under same identity",
                ),
            )
        }
        specs[spec.identity()] = spec
        return Outcome.ok(spec)
    }

    fun recordDecision(decision: GateDecision): Outcome<GateDecision> {
        if (decision.kernelId !in specs) {
            return Outcome.err(
                com.rotalex.videostudio.core.engine.engine2.core
                    .UnknownEntity("kernel", decision.kernelId),
            )
        }
        decisions[decision.kernelId + "@" + decision.backend.name] = decision
        return Outcome.ok(decision)
    }

    /** Backend to actually run: adopted native if proven, else pure Kotlin. */
    fun selectedBackend(kernelIdentity: String): KernelBackend {
        val adopted =
            decisions.values
                .filter { it.kernelId == kernelIdentity && it.adopted && it.backend != KernelBackend.PURE_KOTLIN }
                .maxByOrNull { it.speedup ?: 0.0 }
        return adopted?.backend ?: KernelBackend.PURE_KOTLIN
    }

    fun requireAdopted(
        kernelIdentity: String,
        backend: KernelBackend,
    ): Outcome<Unit> {
        if (backend == KernelBackend.PURE_KOTLIN) return Outcome.ok(Unit)
        val decision = decisions[kernelIdentity + "@" + backend.name]
        return if (decision?.adopted == true) {
            Outcome.ok(Unit)
        } else {
            Outcome.err(
                GateRejected(
                    "kernel",
                    "$backend not adopted for $kernelIdentity",
                    mapOf("kernel" to kernelIdentity, "backend" to backend.name),
                ),
            )
        }
    }

    fun specs(): List<KernelSpec> = specs.values.sortedBy { it.identity() }

    fun decisions(): List<GateDecision> = decisions.values.sortedBy { it.kernelId + it.backend.name }

    fun render(): String =
        buildString {
            appendLine("kernels registered=${specs.size} decisions=${decisions.size}")
            for (spec in specs()) {
                appendLine("  ${spec.identity()} selected=${selectedBackend(spec.identity())} — ${spec.description}")
            }
            for (decision in decisions()) appendLine("  ${decision.render()}")
        }
}
