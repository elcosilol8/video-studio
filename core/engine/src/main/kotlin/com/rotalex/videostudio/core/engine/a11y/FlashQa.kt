package com.rotalex.videostudio.core.engine.a11y

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** sRGB colour with components in 0..1. */
data class Rgb(
    val r: Double,
    val g: Double,
    val b: Double,
) {
    init {
        require(r in 0.0..1.0 && g in 0.0..1.0 && b in 0.0..1.0) { "components must be in 0..1" }
    }

    /** WCAG relative luminance (linearised sRGB). */
    val luminance: Double get() {
        fun lin(c: Double): Double = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    /** Saturated-red measure used by the WCAG red-flash rule. */
    val redRatio: Double get() {
        val sum = r + g + b
        return if (sum == 0.0) 0.0 else r / sum
    }

    /** True when this colour counts as saturated red (R/(R+G+B) >= 0.8). */
    val isSaturatedRed: Boolean get() = redRatio >= 0.8

    companion object {
        /** Builds from 0..255 integer components. */
        fun of255(
            r: Int,
            g: Int,
            b: Int,
        ): Rgb = Rgb(r / 255.0, g / 255.0, b / 255.0)

        /** Builds from a 0xRRGGBB integer. */
        fun ofHex(hex: Int): Rgb = of255((hex shr 16) and 0xFF, (hex shr 8) and 0xFF, hex and 0xFF)

        /** Black. */
        val BLACK: Rgb = Rgb(0.0, 0.0, 0.0)

        /** White. */
        val WHITE: Rgb = Rgb(1.0, 1.0, 1.0)
    }
}

/** One sampled video frame reduced to what flash analysis needs. */
data class FrameSample(
    val timeMs: Long,
    val meanColor: Rgb,
    val flashingAreaRatio: Double = 1.0,
    val brightestRegion: Rgb = meanColor,
    val darkestRegion: Rgb = meanColor,
) {
    init {
        require(flashingAreaRatio in 0.0..1.0) { "flashingAreaRatio must be in 0..1" }
    }
}

/** A detected flash: a pair of opposing luminance transitions. */
data class FlashEvent(
    val startMs: Long,
    val endMs: Long,
    val peakLuminanceDelta: Double,
    val redFlash: Boolean,
    val areaRatio: Double,
)

/** WCAG flash-threshold verdict for a sequence. */
data class FlashReport(
    val flashes: List<FlashEvent>,
    val maxFlashesInOneSecond: Int,
    val generalFlashViolation: Boolean,
    val redFlashViolation: Boolean,
    val worstWindowStartMs: Long?,
) {
    /** True when the sequence passes WCAG 2.3.1 (three flashes or below). */
    val passes: Boolean get() = !generalFlashViolation && !redFlashViolation
}

/** Contrast verdict for text over a background (WCAG 1.4.3 / 1.4.6). */
data class ContrastReport(
    val ratio: Double,
    val passesAA: Boolean,
    val passesAAA: Boolean,
    val largeText: Boolean,
)

/**
 * Photosensitivity and contrast QA implementing the WCAG definitions:
 * a general flash is a pair of opposing relative-luminance changes of at
 * least 0.10 where the darker image is below 0.80 luminance; a red flash
 * involves saturated red. More than three flashes in any one-second window
 * (over a large enough area) fails. This is a pre-check on sampled frames,
 * not a substitute for a certified analyser on final pixels.
 */
object FlashQa {
    /** Minimum luminance change that counts toward a flash. */
    const val MIN_LUMINANCE_DELTA: Double = 0.10

    /** Darker-image luminance ceiling for a general flash. */
    const val MAX_DARKER_LUMINANCE: Double = 0.80

    /** Flashes allowed in any one-second window. */
    const val MAX_FLASHES_PER_SECOND: Int = 3

    /** Area ratio above which flashes are evaluated (WCAG reference area). */
    const val MIN_AREA_RATIO: Double = 0.25

    /**
     * Detects flashes in [frames] (any order; sorted internally). Transitions
     * are extracted from the luminance series, then opposing pairs counted.
     */
    fun analyze(frames: List<FrameSample>): FlashReport {
        if (frames.size < 3) return FlashReport(emptyList(), 0, false, false, null)
        val sorted = frames.sortedBy { it.timeMs }
        val transitions = extractTransitions(sorted)
        val flashes = pairTransitions(transitions, sorted)
        val evaluated = flashes.filter { it.areaRatio >= MIN_AREA_RATIO }
        var worst = 0
        var worstStart: Long? = null
        for (flash in evaluated) {
            val inWindow = evaluated.count { it.startMs in flash.startMs until flash.startMs + 1_000L }
            if (inWindow > worst) {
                worst = inWindow
                worstStart = flash.startMs
            }
        }
        val redInWindow =
            evaluated.filter { it.redFlash }.let { reds ->
                reds.maxOfOrNull { flash -> reds.count { it.startMs in flash.startMs until flash.startMs + 1_000L } } ?: 0
            }
        return FlashReport(
            flashes = flashes,
            maxFlashesInOneSecond = worst,
            generalFlashViolation = worst > MAX_FLASHES_PER_SECOND,
            redFlashViolation = redInWindow > MAX_FLASHES_PER_SECOND,
            worstWindowStartMs = if (worst > MAX_FLASHES_PER_SECOND) worstStart else null,
        )
    }

    private data class Transition(
        val timeMs: Long,
        val fromLuminance: Double,
        val toLuminance: Double,
        val redInvolved: Boolean,
        val areaRatio: Double,
    ) {
        val delta: Double get() = toLuminance - fromLuminance
        val darker: Double get() = min(fromLuminance, toLuminance)
    }

    private fun extractTransitions(frames: List<FrameSample>): List<Transition> {
        val out = mutableListOf<Transition>()
        var anchor = frames.first()
        for (frame in frames.drop(1)) {
            val delta = frame.meanColor.luminance - anchor.meanColor.luminance
            if (abs(delta) >= MIN_LUMINANCE_DELTA) {
                out +=
                    Transition(
                        timeMs = frame.timeMs,
                        fromLuminance = anchor.meanColor.luminance,
                        toLuminance = frame.meanColor.luminance,
                        redInvolved = anchor.meanColor.isSaturatedRed || frame.meanColor.isSaturatedRed,
                        areaRatio = max(anchor.flashingAreaRatio, frame.flashingAreaRatio),
                    )
                anchor = frame
            } else if ((delta > 0 && frame.meanColor.luminance > anchor.meanColor.luminance) ||
                (delta < 0 && frame.meanColor.luminance < anchor.meanColor.luminance)
            ) {
                // Track the extreme so slow ramps still register once.
                if (abs(frame.meanColor.luminance - anchor.meanColor.luminance) >=
                    abs(delta) &&
                    sign(frame.meanColor.luminance - anchor.meanColor.luminance) == sign(delta)
                ) {
                    // keep anchor: transition measured from the turning point
                }
            }
        }
        return out
    }

    private fun sign(value: Double): Int =
        when {
            value > 0 -> 1
            value < 0 -> -1
            else -> 0
        }

    private fun pairTransitions(
        transitions: List<Transition>,
        frames: List<FrameSample>,
    ): List<FlashEvent> {
        val flashes = mutableListOf<FlashEvent>()
        var i = 0
        while (i + 1 < transitions.size) {
            val first = transitions[i]
            val second = transitions[i + 1]
            val opposing = sign(first.delta) != 0 && sign(first.delta) == -sign(second.delta)
            val qualifies =
                opposing &&
                    (
                        first.darker < MAX_DARKER_LUMINANCE ||
                            second.darker < MAX_DARKER_LUMINANCE ||
                            first.redInvolved ||
                            second.redInvolved
                    )
            if (qualifies) {
                flashes +=
                    FlashEvent(
                        startMs = first.timeMs,
                        endMs = second.timeMs,
                        peakLuminanceDelta = max(abs(first.delta), abs(second.delta)),
                        redFlash = first.redInvolved || second.redInvolved,
                        areaRatio = max(first.areaRatio, second.areaRatio),
                    )
                i += 2
            } else {
                i += 1
            }
        }
        return flashes
    }

    /** WCAG contrast ratio between two colours, 1..21. */
    fun contrastRatio(
        foreground: Rgb,
        background: Rgb,
    ): Double {
        val lighter = max(foreground.luminance, background.luminance)
        val darker = min(foreground.luminance, background.luminance)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Contrast verdict; large text (>= 18pt, or 14pt bold) has lower bars. */
    fun contrast(
        foreground: Rgb,
        background: Rgb,
        largeText: Boolean = false,
    ): ContrastReport {
        val ratio = contrastRatio(foreground, background)
        val aaBar = if (largeText) 3.0 else 4.5
        val aaaBar = if (largeText) 4.5 else 7.0
        return ContrastReport(ratio, ratio >= aaBar, ratio >= aaaBar, largeText)
    }

    /**
     * Finds the closest compliant foreground by moving [foreground] toward
     * black or white (whichever direction reaches [targetRatio] first).
     * Returns null when neither extreme can reach the target.
     */
    fun repairContrast(
        foreground: Rgb,
        background: Rgb,
        targetRatio: Double = 4.5,
    ): Rgb? {
        if (contrastRatio(foreground, background) >= targetRatio) return foreground

        fun blend(
            to: Rgb,
            t: Double,
        ): Rgb =
            Rgb(
                foreground.r + (to.r - foreground.r) * t,
                foreground.g + (to.g - foreground.g) * t,
                foreground.b + (to.b - foreground.b) * t,
            )
        var best: Rgb? = null
        var bestT = Double.POSITIVE_INFINITY
        for (extreme in listOf(Rgb.BLACK, Rgb.WHITE)) {
            if (contrastRatio(extreme, background) < targetRatio) continue
            var lo = 0.0
            var hi = 1.0
            repeat(40) {
                val mid = (lo + hi) / 2
                if (contrastRatio(blend(extreme, mid), background) >= targetRatio) hi = mid else lo = mid
            }
            if (hi < bestT) {
                bestT = hi
                best = blend(extreme, hi)
            }
        }
        return best
    }

    /**
     * Maximum safe flash rate advice: given measured flashes, how much the
     * sequence must slow down (factor > 1) to satisfy three-per-second.
     */
    fun slowdownFactor(report: FlashReport): Double =
        if (report.maxFlashesInOneSecond <= MAX_FLASHES_PER_SECOND) {
            1.0
        } else {
            report.maxFlashesInOneSecond.toDouble() / MAX_FLASHES_PER_SECOND
        }

    /** Luminance series of [frames], for plotting or downstream analysis. */
    fun luminanceSeries(frames: List<FrameSample>): List<Pair<Long, Double>> =
        frames.sortedBy { it.timeMs }.map { it.timeMs to it.meanColor.luminance }
}
