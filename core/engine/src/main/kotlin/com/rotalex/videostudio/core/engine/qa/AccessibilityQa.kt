package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs

/**
 * Accessibility QA for motion content (number 97): photosensitivity flash
 * limits (WCAG 2.3.1 shape), saturated-red flash, vestibular motion load,
 * and minimum text size estimation. These run on frame summaries/frames so
 * a strobing preset fails in CI, not in front of a viewer.
 */
public object FlashQa {
    /**
     * Counts general flashes: pairs of opposing relative-luminance changes
     * of at least 0.10 (10% of full scale) where the darker state is below
     * 0.80, per WCAG's general flash definition simplified to mean luma.
     * Returns flash timestamps (ms) of each completed flash.
     */
    public fun generalFlashes(frames: List<FrameSummary>): List<Long> {
        if (frames.size < 3) return emptyList()
        val luminance = frames.map { it.meanLuma / 255.0 }
        val flashes = mutableListOf<Long>()
        var pendingDirection = 0 // +1 rising leg, -1 falling leg
        var legStartValue = luminance.first()
        var extremeValue = luminance.first()
        for (i in 1 until frames.size) {
            val value = luminance[i]
            if (pendingDirection == 0) {
                if (abs(value - legStartValue) >= 0.10) {
                    pendingDirection = if (value > legStartValue) 1 else -1
                    extremeValue = value
                }
            } else if (pendingDirection > 0) {
                if (value > extremeValue) {
                    extremeValue = value
                } else if (extremeValue - value >= 0.10) {
                    // Completed up-down flash if the darker state qualifies.
                    if (minOf(legStartValue, value) < 0.80) {
                        flashes += frames[i].timeMs
                    }
                    legStartValue = extremeValue
                    pendingDirection = -1
                    extremeValue = value
                }
            } else {
                if (value < extremeValue) {
                    extremeValue = value
                } else if (value - extremeValue >= 0.10) {
                    if (minOf(legStartValue, value) < 0.80) {
                        flashes += frames[i].timeMs
                    }
                    legStartValue = extremeValue
                    pendingDirection = 1
                    extremeValue = value
                }
            }
        }
        return flashes
    }

    /** Maximum flashes inside any sliding 1-second window. */
    public fun maxFlashesPerSecond(flashTimesMs: List<Long>): Int {
        if (flashTimesMs.isEmpty()) return 0
        val sorted = flashTimesMs.sorted()
        var best = 1
        var start = 0
        for (end in sorted.indices) {
            while (sorted[end] - sorted[start] >= 1000L) start++
            best = maxOf(best, end - start + 1)
        }
        return best
    }

    /** WCAG 2.3.1: no more than three flashes in any one-second period. */
    public fun flashCheck(
        frames: List<FrameSummary>,
        maxPerSecond: Int = 3,
    ): CheckResult {
        val flashes = generalFlashes(frames)
        val worst = maxFlashesPerSecond(flashes)
        val measurement =
            Measurement(
                "maxFlashesPerSecond",
                worst.toDouble(),
                "",
                "<= $maxPerSecond",
                worst <= maxPerSecond,
            )
        return if (worst <= maxPerSecond) {
            CheckResult.pass("flash-safety", "photosensitivity flash limit", listOf(measurement))
        } else {
            CheckResult.fail(
                "flash-safety",
                "photosensitivity flash limit",
                "$worst flashes in one second (limit $maxPerSecond); seizure risk",
                Severity.CRITICAL,
                listOf(measurement),
                mapOf("flashTimesMs" to flashes.joinToString(",")),
            )
        }
    }

    /**
     * Saturated red flash: opposing transitions involving a saturated red
     * (R/(R+G+B) >= 0.8) state. Stricter than general flash in WCAG.
     */
    public fun redFlashCheck(
        frames: List<ArgbFrame>,
        frameTimesMs: List<Long>,
    ): CheckResult {
        require(frames.size == frameTimesMs.size) { "frames/times size mismatch" }

        fun saturatedRedFraction(frame: ArgbFrame): Double {
            var red = 0L
            var total = 0L
            var y = 0
            while (y < frame.height) {
                var x = 0
                while (x < frame.width) {
                    val p = frame[x, y]
                    val r = ArgbFrame.redOf(p)
                    val g = ArgbFrame.greenOf(p)
                    val b = ArgbFrame.blueOf(p)
                    val sum = r + g + b
                    if (sum > 0 && r.toDouble() / sum >= 0.8 && r >= 128) red++
                    total++
                    x += 4
                }
                y += 4
            }
            return if (total == 0L) 0.0 else red.toDouble() / total
        }
        val fractions = frames.map { saturatedRedFraction(it) }
        val flashTimes = mutableListOf<Long>()
        var wasRed = fractions.firstOrNull()?.let { it >= 0.25 } ?: false
        var transitions = 0
        for (i in 1 until fractions.size) {
            val isRed = fractions[i] >= 0.25
            if (isRed != wasRed) {
                transitions++
                if (transitions % 2 == 0) flashTimes += frameTimesMs[i]
                wasRed = isRed
            }
        }
        val worst = maxFlashesPerSecond(flashTimes)
        val measurement =
            Measurement(
                "maxRedFlashesPerSecond",
                worst.toDouble(),
                "",
                "<= 3",
                worst <= 3,
            )
        return if (worst <= 3) {
            CheckResult.pass("red-flash", "saturated red flash limit", listOf(measurement))
        } else {
            CheckResult.fail(
                "red-flash",
                "saturated red flash limit",
                "$worst saturated-red flashes in one second",
                Severity.CRITICAL,
                listOf(measurement),
            )
        }
    }
}

/**
 * Vestibular load: large-area coherent motion (full-screen pans/zooms/
 * rotations) is the motion-sickness trigger. Estimated from frame-to-frame
 * motion magnitude sustained over time; declared an estimate, with the
 * budget configurable per account.
 */
public object MotionLoadQa {
    public data class MotionLoad(
        val meanMotion: Double,
        val p95Motion: Double,
        val sustainedHighMotionMs: Long,
        val directionReversals: Int,
    )

    public fun analyse(
        frames: List<ArgbFrame>,
        frameDurationMs: Long = 33L,
    ): MotionLoad {
        val motion = FrameSequenceQa.motionMagnitudes(frames)
        if (motion.isEmpty()) return MotionLoad(0.0, 0.0, 0L, 0)
        val highThreshold = 12.0
        var longestRun = 0
        var currentRun = 0
        for (value in motion) {
            if (value >= highThreshold) {
                currentRun++
                longestRun = maxOf(longestRun, currentRun)
            } else {
                currentRun = 0
            }
        }
        // Direction proxy: sign of mean-luma delta reversals.
        var reversals = 0
        var previousSign = 0
        for (i in 1 until frames.size) {
            val delta = frames[i].meanLuma() - frames[i - 1].meanLuma()
            val sign =
                when {
                    delta > 2.0 -> 1
                    delta < -2.0 -> -1
                    else -> 0
                }
            if (sign != 0 && previousSign != 0 && sign != previousSign) reversals++
            if (sign != 0) previousSign = sign
        }
        return MotionLoad(
            meanMotion = QaMath.mean(motion),
            p95Motion = QaMath.percentile(motion, 95.0),
            sustainedHighMotionMs = longestRun * frameDurationMs,
            directionReversals = reversals,
        )
    }

    public fun motionLoadCheck(
        frames: List<ArgbFrame>,
        maxSustainedHighMotionMs: Long = 3000L,
        frameDurationMs: Long = 33L,
    ): CheckResult {
        val load = analyse(frames, frameDurationMs)
        val measurement =
            Measurement(
                "sustainedHighMotionMs",
                load.sustainedHighMotionMs.toDouble(),
                "ms",
                "<= $maxSustainedHighMotionMs",
                load.sustainedHighMotionMs <= maxSustainedHighMotionMs,
            )
        return if (load.sustainedHighMotionMs <= maxSustainedHighMotionMs) {
            CheckResult.pass("motion-load", "vestibular motion load", listOf(measurement))
        } else {
            CheckResult(
                "motion-load",
                "vestibular motion load",
                QaVerdict.WARN,
                Severity.MEDIUM,
                "sustained high motion for ${load.sustainedHighMotionMs}ms; " +
                    "consider a reduced-motion variant",
                listOf(measurement),
            )
        }
    }
}

/** Minimum readable text size on a phone held at arm's length. */
public object TextSizeQa {
    /**
     * Estimates cap-height in millimetres on a typical phone (6.1" 19.5:9,
     * ~71 mm wide screen) for text rendered at [fontSizePx] on a
     * [frameWidthPx]-wide frame. WCAG-ish guidance: body text cap-height
     * should stay above roughly 1.2 mm; captions above 1.6 mm.
     */
    public fun capHeightMm(
        fontSizePx: Double,
        frameWidthPx: Int,
        screenWidthMm: Double = 71.0,
    ): Double {
        require(frameWidthPx > 0 && fontSizePx > 0) { "bad sizes" }
        val emMm = fontSizePx / frameWidthPx * screenWidthMm
        return emMm * 0.7 // typical cap-height / em ratio
    }

    public fun captionSizeCheck(
        fontSizePx: Double,
        frameWidthPx: Int = 1080,
        minCapHeightMm: Double = 1.6,
    ): CheckResult {
        val capHeight = capHeightMm(fontSizePx, frameWidthPx)
        val measurement =
            Measurement(
                "captionCapHeightMm",
                capHeight,
                "mm",
                ">= $minCapHeightMm",
                capHeight >= minCapHeightMm,
            )
        return if (capHeight >= minCapHeightMm) {
            CheckResult.pass("caption-size", "caption text size", listOf(measurement))
        } else {
            CheckResult.fail(
                "caption-size",
                "caption text size",
                "cap-height ${QaMath.formatFixed(capHeight, 2)}mm on a phone " +
                    "(min ${minCapHeightMm}mm); increase font size",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }

    /** Touch-target size for interactive overlays (44pt / 48dp guidance). */
    public fun touchTargetCheck(
        targetWidthPx: Int,
        targetHeightPx: Int,
        frameWidthPx: Int = 1080,
        minTargetMm: Double = 9.0,
        screenWidthMm: Double = 71.0,
    ): CheckResult {
        val widthMm = targetWidthPx.toDouble() / frameWidthPx * screenWidthMm
        val heightMm = targetHeightPx.toDouble() / frameWidthPx * screenWidthMm
        val smallest = minOf(widthMm, heightMm)
        val measurement =
            Measurement(
                "touchTargetMm",
                smallest,
                "mm",
                ">= $minTargetMm",
                smallest >= minTargetMm,
            )
        return if (smallest >= minTargetMm) {
            CheckResult.pass("touch-target", "touch target size", listOf(measurement))
        } else {
            CheckResult.fail(
                "touch-target",
                "touch target size",
                "smallest dimension ${QaMath.formatFixed(smallest, 1)}mm < ${minTargetMm}mm",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }
}
