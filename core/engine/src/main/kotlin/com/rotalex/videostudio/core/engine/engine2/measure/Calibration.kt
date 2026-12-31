package com.rotalex.videostudio.core.engine.engine2.measure

import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import com.rotalex.videostudio.core.engine.engine2.core.MeasurementInvalid
import com.rotalex.videostudio.core.engine.engine2.core.Outcome

/**
 * Machine calibration: turn raw probe measurements into the cost model
 * the scheduler and splitter use (millis per frame by operation, encode
 * throughput, memory per chunk). Calibration is only accepted from valid
 * (swap-free) measurements in a fingerprinted environment, and it expires
 * when the environment changes — the phase-4 lesson applied to planning.
 */

data class CostModel(
    val fingerprintDigest: String,
    val millisPerFrameByOp: Map<String, Double>,
    val encodeFramesPerSecond: Double,
    val memoryBytesPerChunk: Long,
    val calibratedAt: LogicalTime,
) {
    fun millisPerFrame(op: String): Double? = millisPerFrameByOp[op]

    fun predictedRenderMillis(
        frames: Long,
        ops: List<String>,
        workers: Int,
    ): Double {
        require(workers >= 1)
        val perFrame = ops.sumOf { millisPerFrameByOp[it] ?: 0.0 }
        return frames * perFrame / workers
    }

    fun predictedEncodeMillis(frames: Long): Double =
        if (encodeFramesPerSecond <= 0) {
            Double.POSITIVE_INFINITY
        } else {
            frames / encodeFramesPerSecond * 1000.0
        }

    fun render(): String =
        buildString {
            appendLine("cost model env=${fingerprintDigest.substring(0, 8)} at=${calibratedAt.millis}")
            for ((op, millis) in millisPerFrameByOp.entries.sortedBy { it.key }) {
                appendLine("  $op ${"%.3f".format(millis)} ms/frame")
            }
            appendLine("  encode ${"%.1f".format(encodeFramesPerSecond)} fps, memory/chunk $memoryBytesPerChunk B")
        }
}

object Calibrator {
    /**
     * Build a cost model from per-operation measurements. Each measurement
     * name is the op; its median is the per-frame cost (measurements are
     * taken over single frames or normalized by the caller).
     */
    fun calibrate(
        opMeasurements: Map<String, Measurement>,
        encodeMeasurement: Measurement?,
        encodeFramesMeasured: Long,
        memoryBytesPerChunk: Long,
        now: LogicalTime,
    ): Outcome<CostModel> {
        if (opMeasurements.isEmpty()) {
            return Outcome.err(MeasurementInvalid("no operation measurements supplied"))
        }
        val fingerprints =
            (opMeasurements.values + listOfNotNull(encodeMeasurement))
                .map { it.fingerprint }
        val reference = fingerprints.first()
        for (fingerprint in fingerprints.drop(1)) {
            val diffs = reference.comparabilityDiff(fingerprint)
            if (diffs.isNotEmpty()) {
                return Outcome.err(
                    MeasurementInvalid("calibration measurements from mixed environments: $diffs"),
                )
            }
        }
        val costs = mutableMapOf<String, Double>()
        for ((op, measurement) in opMeasurements) {
            val summary =
                measurement.summary().valueOrNull()
                    ?: return Outcome.err(
                        MeasurementInvalid(
                            "calibration measurement for '$op' invalid: ${measurement.invalidReasons()}",
                        ),
                    )
            costs[op] = summary.medianMillis
        }
        var encodeFps = 0.0
        if (encodeMeasurement != null) {
            val summary =
                encodeMeasurement.summary().valueOrNull()
                    ?: return Outcome.err(
                        MeasurementInvalid(
                            "encode calibration invalid: ${encodeMeasurement.invalidReasons()}",
                        ),
                    )
            require(encodeFramesMeasured > 0)
            encodeFps = encodeFramesMeasured / (summary.medianMillis / 1000.0)
        }
        return Outcome.ok(
            CostModel(
                fingerprintDigest = reference.digest(),
                millisPerFrameByOp = costs.toSortedMap(),
                encodeFramesPerSecond = encodeFps,
                memoryBytesPerChunk = memoryBytesPerChunk,
                calibratedAt = now,
            ),
        )
    }

    /** A cost model is stale when the environment fingerprint differs. */
    fun isStale(
        model: CostModel,
        current: EnvFingerprint,
    ): Boolean = model.fingerprintDigest != current.digest()

    /**
     * Compare predicted vs actual for a finished render; large error means
     * recalibration is due before the next capacity decision.
     */
    fun predictionErrorFraction(
        predictedMillis: Double,
        actualMillis: Double,
    ): Double {
        require(predictedMillis > 0.0 && actualMillis >= 0.0)
        return kotlin.math.abs(actualMillis - predictedMillis) / predictedMillis
    }
}
