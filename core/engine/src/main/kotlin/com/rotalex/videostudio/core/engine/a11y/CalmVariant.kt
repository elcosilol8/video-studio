package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Motion intensity of one scene segment, as authored or measured. */
data class MotionSegment(
    val sceneId: String,
    val range: TimeRange,
    val peakVelocityPxPerSec: Double,
    val peakAccelerationPxPerSec2: Double,
    val rotationDegPerSec: Double = 0.0,
    val scaleChangePerSec: Double = 0.0,
    val flashCount: Int = 0,
    val cameraShakeAmplitudePx: Double = 0.0,
    val essential: Boolean = false,
)

/** Reduced-motion ("calm") profile limits. */
data class CalmProfile(
    val maxVelocityPxPerSec: Double = 240.0,
    val maxAccelerationPxPerSec2: Double = 900.0,
    val maxRotationDegPerSec: Double = 12.0,
    val maxScaleChangePerSec: Double = 0.25,
    val maxFlashesPerSecond: Int = 0,
    val removeCameraShake: Boolean = true,
    val crossfadeInsteadOfCut: Boolean = true,
    val crossfadeMs: Long = 240L,
    val parallaxFactor: Double = 0.0,
) {
    init {
        require(maxVelocityPxPerSec > 0) { "velocity limit must be positive" }
        require(parallaxFactor in 0.0..1.0) { "parallaxFactor must be in 0..1" }
    }
}

/** One transformation the calm variant applies to a segment. */
data class CalmAdjustment(
    val sceneId: String,
    val field: String,
    val from: Double,
    val to: Double,
    val reason: String,
)

/** A segment after calm transformation. */
data class CalmSegment(
    val original: MotionSegment,
    val velocityPxPerSec: Double,
    val accelerationPxPerSec2: Double,
    val rotationDegPerSec: Double,
    val scaleChangePerSec: Double,
    val flashCount: Int,
    val cameraShakeAmplitudePx: Double,
    val transitionMs: Long,
    val timeStretchFactor: Double,
)

/** Full calm-variant plan for a video. */
data class CalmPlan(
    val segments: List<CalmSegment>,
    val adjustments: List<CalmAdjustment>,
    val profile: CalmProfile,
) {
    /** True when nothing had to change: the original is already calm. */
    val alreadyCalm: Boolean get() = adjustments.isEmpty()

    /** Worst remaining velocity across segments. */
    val peakVelocity: Double get() = segments.maxOfOrNull { it.velocityPxPerSec } ?: 0.0
}

/**
 * Builds the reduced-motion variant of a video from measured motion.
 *
 * The transformation is a pure function of the motion segments and profile:
 * velocities/accelerations are clamped, rotation and zoom rates capped,
 * flashes removed, camera shake zeroed, hard cuts become crossfades and
 * parallax flattened. Essential motion (e.g. a progress indicator whose
 * movement carries meaning) is clamped less aggressively and flagged,
 * mirroring WCAG 2.3.3 / prefers-reduced-motion practice: reduce, do not
 * silently delete meaning.
 */
object CalmVariant {
    /** Transforms [segments] under [profile]. */
    fun plan(
        segments: List<MotionSegment>,
        profile: CalmProfile = CalmProfile(),
    ): CalmPlan {
        val adjustments = mutableListOf<CalmAdjustment>()
        val calm =
            segments.map { segment ->
                val relax = if (segment.essential) 1.5 else 1.0

                fun clampField(
                    field: String,
                    value: Double,
                    limit: Double,
                    reason: String,
                ): Double {
                    val capped = min(abs(value), limit * relax)
                    val result = if (value < 0) -capped else capped
                    if (result != value) {
                        adjustments += CalmAdjustment(segment.sceneId, field, value, result, reason)
                    }
                    return result
                }
                val velocity =
                    clampField(
                        "velocity",
                        segment.peakVelocityPxPerSec,
                        profile.maxVelocityPxPerSec,
                        "peak velocity above calm limit",
                    )
                val acceleration =
                    clampField(
                        "acceleration",
                        segment.peakAccelerationPxPerSec2,
                        profile.maxAccelerationPxPerSec2,
                        "peak acceleration above calm limit",
                    )
                val rotation =
                    clampField(
                        "rotation",
                        segment.rotationDegPerSec,
                        profile.maxRotationDegPerSec,
                        "rotation rate above calm limit",
                    )
                val scale =
                    clampField(
                        "scaleChange",
                        segment.scaleChangePerSec,
                        profile.maxScaleChangePerSec,
                        "zoom rate above calm limit",
                    )
                val durationSec = max(0.001, segment.range.durationMs / 1000.0)
                val allowedFlashes = (profile.maxFlashesPerSecond * durationSec).toInt()
                val flashes = min(segment.flashCount, allowedFlashes)
                if (flashes != segment.flashCount) {
                    adjustments +=
                        CalmAdjustment(
                            segment.sceneId,
                            "flashCount",
                            segment.flashCount.toDouble(),
                            flashes.toDouble(),
                            "flashes removed for photosensitivity safety",
                        )
                }
                val shake = if (profile.removeCameraShake) 0.0 else segment.cameraShakeAmplitudePx
                if (shake != segment.cameraShakeAmplitudePx) {
                    adjustments +=
                        CalmAdjustment(
                            segment.sceneId,
                            "cameraShake",
                            segment.cameraShakeAmplitudePx,
                            shake,
                            "camera shake removed",
                        )
                }
                // If velocity had to drop, the same travel takes longer: report
                // the stretch so timing/voice can be re-planned honestly.
                val stretch =
                    if (velocity > 0 && segment.peakVelocityPxPerSec > velocity) {
                        segment.peakVelocityPxPerSec / velocity
                    } else {
                        1.0
                    }
                CalmSegment(
                    original = segment,
                    velocityPxPerSec = velocity,
                    accelerationPxPerSec2 = acceleration,
                    rotationDegPerSec = rotation,
                    scaleChangePerSec = scale,
                    flashCount = flashes,
                    cameraShakeAmplitudePx = shake,
                    transitionMs = if (profile.crossfadeInsteadOfCut) profile.crossfadeMs else 0L,
                    timeStretchFactor = stretch,
                )
            }
        return CalmPlan(calm, adjustments, profile)
    }

    /**
     * Easing remap for calm motion: replaces snappy ease-out curves with a
     * gentler symmetric curve. [t] in 0..1; result is monotonic, endpoints
     * exact, peak derivative bounded (no sudden starts).
     */
    fun calmEase(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        // Smoothstep derivative peaks at 1.5, versus 3+ for aggressive eases.
        return x * x * (3.0 - 2.0 * x)
    }

    /** Blends an authored easing sample toward [calmEase] by [strength]. */
    fun blendEase(
        authored: Double,
        t: Double,
        strength: Double = 1.0,
    ): Double {
        val s = strength.coerceIn(0.0, 1.0)
        return authored * (1.0 - s) + calmEase(t) * s
    }

    /**
     * Vestibular-risk score 0..100 for a segment: rotation, zoom, shake and
     * velocity contribute most, per reduced-motion research heuristics.
     * This is a triage score for authors, not a medical claim.
     */
    fun vestibularRisk(segment: MotionSegment): Double {
        fun norm(
            value: Double,
            reference: Double,
        ): Double = min(1.0, abs(value) / reference)
        val score =
            norm(segment.rotationDegPerSec, 90.0) * 30.0 +
                norm(segment.scaleChangePerSec, 1.0) * 25.0 +
                norm(segment.cameraShakeAmplitudePx, 24.0) * 20.0 +
                norm(segment.peakVelocityPxPerSec, 1600.0) * 15.0 +
                norm(segment.peakAccelerationPxPerSec2, 6000.0) * 10.0
        return min(100.0, score)
    }

    /** Segments sorted by descending vestibular risk, for author review. */
    fun riskiest(
        segments: List<MotionSegment>,
        limit: Int = 5,
    ): List<Pair<MotionSegment, Double>> = segments.map { it to vestibularRisk(it) }.sortedByDescending { it.second }.take(limit)

    /**
     * Applies the calm profile to caption timing too: calm viewers often
     * also get the child/slow reading profile, so cues are re-checked at a
     * lower CPS and extended into gaps where possible.
     */
    fun calmCaptions(
        cues: List<CaptionCue>,
        calmMaxCps: Double = 15.0,
    ): Pair<List<CaptionCue>, List<Int>> = SdhCaptions.repairTiming(cues, SdhOptions(maxCps = calmMaxCps))

    /** Human-readable summary lines for the variant manifest. */
    fun manifestLines(plan: CalmPlan): List<String> {
        val lines = mutableListOf<String>()
        lines += "calm variant: ${plan.segments.size} segments, ${plan.adjustments.size} adjustments"
        for (adjustment in plan.adjustments) {
            lines += "${adjustment.sceneId} ${adjustment.field}: " +
                "${formatNumber(adjustment.from)} -> ${formatNumber(adjustment.to)} (${adjustment.reason})"
        }
        val stretched = plan.segments.filter { it.timeStretchFactor > 1.01 }
        if (stretched.isNotEmpty()) {
            lines += "segments needing time stretch: " +
                stretched.joinToString(", ") { "${it.original.sceneId} x${formatNumber(it.timeStretchFactor)}" }
        }
        return lines
    }

    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) {
            value.toLong().toString()
        } else {
            String.format(java.util.Locale.ROOT, "%.2f", value)
        }
}
