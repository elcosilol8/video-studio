package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import kotlin.math.max

/**
 * Chunk cost estimation from scene analysis: layer counts, effects,
 * particles and text per frame feed the canonical splitter's cost model
 * and the scheduler's fairness accounting. Estimates are deterministic
 * functions of the analysis, calibrated by measured per-op costs.
 */

data class FrameAnalysis(
    val frame: Long,
    val layerCount: Int,
    val effectCount: Int,
    val particleCount: Int,
    val textGlyphs: Int,
    val hasBlur: Boolean,
    val has3d: Boolean,
)

data class OpCosts(
    val basePerFrame: Double = 1.0,
    val perLayer: Double = 0.35,
    val perEffect: Double = 0.8,
    val perThousandParticles: Double = 0.5,
    val perHundredGlyphs: Double = 0.2,
    val blurMultiplier: Double = 2.5,
    val threeDMultiplier: Double = 4.0,
) {
    fun costOf(analysis: FrameAnalysis): Double {
        var cost =
            basePerFrame +
                perLayer * analysis.layerCount +
                perEffect * analysis.effectCount +
                perThousandParticles * analysis.particleCount / 1000.0 +
                perHundredGlyphs * analysis.textGlyphs / 100.0
        if (analysis.hasBlur) cost *= blurMultiplier
        if (analysis.has3d) cost *= threeDMultiplier
        return cost
    }

    companion object {
        /** Calibrate from measured millis-per-frame by op name. */
        fun fromCalibration(millisPerFrameByOp: Map<String, Double>): OpCosts {
            val base = millisPerFrameByOp["composite"] ?: 1.0
            return OpCosts(
                basePerFrame = base,
                perLayer = base * 0.35,
                perEffect = millisPerFrameByOp["effect"] ?: base * 0.8,
                perThousandParticles = millisPerFrameByOp["particles"] ?: base * 0.5,
                perHundredGlyphs = millisPerFrameByOp["text"] ?: base * 0.2,
                blurMultiplier =
                    if (base > 0) {
                        max(1.0, (millisPerFrameByOp["blur"] ?: base * 2.5) / base)
                    } else {
                        2.5
                    },
                threeDMultiplier =
                    if (base > 0) {
                        max(1.0, (millisPerFrameByOp["3d"] ?: base * 4.0) / base)
                    } else {
                        4.0
                    },
            )
        }
    }
}

class CostEstimator(
    private val analysis: Map<Long, FrameAnalysis>,
    private val costs: OpCosts = OpCosts(),
    private val defaultAnalysis: FrameAnalysis = FrameAnalysis(0, 1, 0, 0, 0, false, false),
) {
    fun costOf(frame: Long): Double = costs.costOf(analysis[frame] ?: defaultAnalysis)

    fun asFrameCostModel(): FrameCostModel = FrameCostModel { frame -> costOf(frame) }

    fun totalCost(range: FrameRange): Double {
        var sum = 0.0
        var frame = range.start
        while (frame < range.endExclusive) {
            sum += costOf(frame)
            frame++
        }
        return sum
    }

    /** Most expensive frames: where optimization or splitting matters. */
    fun hotFrames(
        range: FrameRange,
        topN: Int,
    ): List<Pair<Long, Double>> {
        val scored = mutableListOf<Pair<Long, Double>>()
        var frame = range.start
        while (frame < range.endExclusive) {
            scored += frame to costOf(frame)
            frame++
        }
        return scored
            .sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenBy { it.first })
            .take(topN)
    }

    companion object {
        /** Uniform analysis for a scene with constant complexity. */
        fun uniform(
            range: FrameRange,
            layers: Int,
            effects: Int,
            particles: Int,
            glyphs: Int,
            blur: Boolean = false,
            threeD: Boolean = false,
            costs: OpCosts = OpCosts(),
        ): CostEstimator {
            val analysis =
                (range.start until range.endExclusive).associateWith { frame ->
                    FrameAnalysis(frame, layers, effects, particles, glyphs, blur, threeD)
                }
            return CostEstimator(analysis, costs)
        }

        /** Scene-cut spikes: cut frames cost [cutMultiplier]x. */
        fun withSceneCuts(
            range: FrameRange,
            cuts: Set<Long>,
            base: FrameAnalysis,
            cutMultiplier: Double = 4.0,
        ): CostEstimator {
            val spiked =
                cuts.associateWith { frame ->
                    base.copy(
                        frame = frame,
                        layerCount = (base.layerCount * cutMultiplier).toInt().coerceAtLeast(base.layerCount + 1),
                    )
                }
            return CostEstimator(spiked, OpCosts(), base)
        }
    }
}
