package com.rotalex.videostudio.core.engine.qa

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Sequence-level visual QA (number 97): the defects a single golden frame
 * cannot see — frozen stretches, flicker, black frames, letterbox mistakes,
 * caption contrast, safe-zone violations, unintended hard cuts.
 *
 * Inputs are decoded frames or per-frame luma summaries, so the checks run
 * identically on renders produced by any backend (Compose/Skia, HTML, .so).
 */

/** Cheap per-frame summary; enough for most sequence checks. */
public data class FrameSummary(
    val index: Int,
    val timeMs: Long,
    val meanLuma: Double,
    val minLuma: Int,
    val maxLuma: Int,
    val perceptualHash: Long,
    val contentHash: Long,
) {
    public companion object {
        public fun of(
            index: Int,
            timeMs: Long,
            frame: ArgbFrame,
        ): FrameSummary {
            var min = 255
            var max = 0
            var acc = 0L
            val pixels = frame.pixelsCopy()
            for (p in pixels) {
                val l = ArgbFrame.lumaOf(p)
                if (l < min) min = l
                if (l > max) max = l
                acc += l
            }
            return FrameSummary(
                index,
                timeMs,
                acc.toDouble() / pixels.size,
                min,
                max,
                PerceptualHash.dHash(frame),
                ContentHash.fnv1a64(pixels),
            )
        }
    }
}

public data class SequenceIssue(
    val kind: String,
    val startFrame: Int,
    val endFrame: Int,
    val severity: Severity,
    val detail: String,
) {
    public val lengthFrames: Int get() = endFrame - startFrame + 1
}

public object FrameSequenceQa {
    /** Runs of bit-identical frames longer than [minRun] (frozen render). */
    public fun frozenRuns(
        frames: List<FrameSummary>,
        minRun: Int = 15,
    ): List<SequenceIssue> {
        require(minRun >= 2) { "minRun must be >= 2" }
        val issues = mutableListOf<SequenceIssue>()
        var runStart = 0
        for (i in 1..frames.size) {
            val continues = i < frames.size && frames[i].contentHash == frames[runStart].contentHash
            if (!continues) {
                val length = i - runStart
                if (length >= minRun) {
                    issues +=
                        SequenceIssue(
                            "frozen",
                            frames[runStart].index,
                            frames[i - 1].index,
                            Severity.HIGH,
                            "$length identical frames (${frames[i - 1].timeMs - frames[runStart].timeMs}ms)",
                        )
                }
                runStart = i
            }
        }
        return issues
    }

    /** Near-black / near-white stretches (mean luma beyond thresholds). */
    public fun blankRuns(
        frames: List<FrameSummary>,
        blackThreshold: Double = 4.0,
        whiteThreshold: Double = 251.0,
        minRun: Int = 3,
    ): List<SequenceIssue> {
        val issues = mutableListOf<SequenceIssue>()

        fun scan(
            kind: String,
            predicate: (FrameSummary) -> Boolean,
        ) {
            var start = -1
            for (i in frames.indices) {
                if (predicate(frames[i])) {
                    if (start < 0) start = i
                } else {
                    if (start >= 0 && i - start >= minRun) {
                        issues +=
                            SequenceIssue(
                                kind,
                                frames[start].index,
                                frames[i - 1].index,
                                Severity.MEDIUM,
                                "${i - start} frames, mean luma ${QaMath.formatFixed(frames[start].meanLuma, 1)}",
                            )
                    }
                    start = -1
                }
            }
            if (start >= 0 && frames.size - start >= minRun) {
                issues +=
                    SequenceIssue(
                        kind,
                        frames[start].index,
                        frames.last().index,
                        Severity.MEDIUM,
                        "${frames.size - start} frames at sequence end",
                    )
            }
        }
        scan("black") { it.meanLuma <= blackThreshold }
        scan("white") { it.meanLuma >= whiteThreshold }
        return issues.sortedBy { it.startFrame }
    }

    /**
     * Flicker: mean-luma oscillation with period 2 (A,B,A,B…) above
     * [amplitude]. Alternating-sign deltas distinguish flicker from a ramp.
     */
    public fun flicker(
        frames: List<FrameSummary>,
        amplitude: Double = 6.0,
        minOscillations: Int = 4,
    ): List<SequenceIssue> {
        if (frames.size < 4) return emptyList()
        val deltas = DoubleArray(frames.size - 1) { frames[it + 1].meanLuma - frames[it].meanLuma }
        val issues = mutableListOf<SequenceIssue>()
        var runStart = 0
        var oscillations = 0
        for (i in 1 until deltas.size) {
            val alternating =
                deltas[i] * deltas[i - 1] < 0 &&
                    abs(deltas[i]) >= amplitude &&
                    abs(deltas[i - 1]) >= amplitude
            if (alternating) {
                oscillations++
            } else {
                if (oscillations >= minOscillations) {
                    issues +=
                        SequenceIssue(
                            "flicker",
                            frames[runStart].index,
                            frames[i].index,
                            Severity.HIGH,
                            "$oscillations luma oscillations >= $amplitude",
                        )
                }
                runStart = i
                oscillations = 0
            }
        }
        if (oscillations >= minOscillations) {
            issues +=
                SequenceIssue(
                    "flicker",
                    frames[runStart].index,
                    frames.last().index,
                    Severity.HIGH,
                    "$oscillations luma oscillations >= $amplitude",
                )
        }
        return issues
    }

    /** Hard cuts: perceptual-hash jump beyond [hashDistance] between neighbours. */
    public fun hardCuts(
        frames: List<FrameSummary>,
        hashDistance: Int = 28,
    ): List<SequenceIssue> {
        val issues = mutableListOf<SequenceIssue>()
        for (i in 1 until frames.size) {
            val d = PerceptualHash.hammingDistance(frames[i - 1].perceptualHash, frames[i].perceptualHash)
            if (d >= hashDistance) {
                issues +=
                    SequenceIssue(
                        "cut",
                        frames[i].index,
                        frames[i].index,
                        Severity.INFO,
                        "perceptual distance $d from previous frame",
                    )
            }
        }
        return issues
    }

    /**
     * Motion magnitude between consecutive frames (mean absolute luma delta).
     * Returns per-transition values; index i is frame i -> i+1.
     */
    public fun motionMagnitudes(frames: List<ArgbFrame>): DoubleArray {
        if (frames.size < 2) return DoubleArray(0)
        val out = DoubleArray(frames.size - 1)
        for (i in 0 until frames.size - 1) {
            val a = frames[i]
            val b = frames[i + 1]
            require(a.width == b.width && a.height == b.height) { "frame sizes differ at $i" }
            val pa = a.pixelsCopy()
            val pb = b.pixelsCopy()
            var acc = 0L
            for (j in pa.indices) acc += abs(ArgbFrame.lumaOf(pa[j]) - ArgbFrame.lumaOf(pb[j]))
            out[i] = acc.toDouble() / pa.size
        }
        return out
    }

    /** Stutter: motion that alternates between ~0 and a spike (dropped-frame pattern). */
    public fun stutter(
        frames: List<ArgbFrame>,
        stillThreshold: Double = 0.05,
        spikeThreshold: Double = 2.0,
    ): List<SequenceIssue> {
        val motion = motionMagnitudes(frames)
        val issues = mutableListOf<SequenceIssue>()
        var i = 0
        while (i < motion.size - 1) {
            if (motion[i] <= stillThreshold && motion[i + 1] >= spikeThreshold) {
                var end = i + 1
                while (end + 1 < motion.size &&
                    motion[end + 1] <= stillThreshold &&
                    end + 2 < motion.size &&
                    motion[end + 2] >= spikeThreshold
                ) {
                    end += 2
                }
                issues +=
                    SequenceIssue(
                        "stutter",
                        i,
                        end + 1,
                        Severity.MEDIUM,
                        "still/spike motion alternation over ${end + 2 - i} frames",
                    )
                i = end + 2
            } else {
                i++
            }
        }
        return issues
    }

    /**
     * Letterbox/pillarbox detection: rows/columns at the edges whose luma
     * variance is ~0 and mean is near black. Returns the content rect.
     */
    public fun contentRect(
        frame: ArgbFrame,
        blackThreshold: Int = 16,
    ): PixelRect {
        val w = frame.width
        val h = frame.height

        fun rowIsBlack(y: Int): Boolean {
            for (x in 0 until w) if (frame.lumaAt(x, y) > blackThreshold) return false
            return true
        }

        fun colIsBlack(x: Int): Boolean {
            for (y in 0 until h) if (frame.lumaAt(x, y) > blackThreshold) return false
            return true
        }
        var top = 0
        while (top < h && rowIsBlack(top)) top++
        var bottom = h - 1
        while (bottom > top && rowIsBlack(bottom)) bottom--
        var left = 0
        while (left < w && colIsBlack(left)) left++
        var right = w - 1
        while (right > left && colIsBlack(right)) right--
        if (top >= h) return PixelRect(0, 0, 0, 0)
        return PixelRect(left, top, right - left + 1, bottom - top + 1)
    }

    /** Loop-seam quality: last frame should flow into the first for looped Reels. */
    public fun loopSeam(
        frames: List<ArgbFrame>,
        tolerance: GoldenTolerance = GoldenTolerance.PERCEPTUAL,
    ): CheckResult {
        require(frames.size >= 2) { "need at least 2 frames" }
        val diff = GoldenCompare.compare(frames.first(), frames.last(), tolerance)
        return CheckResult(
            "loop-seam",
            "loop seam (last -> first)",
            if (diff.verdict == QaVerdict.PASS) QaVerdict.PASS else QaVerdict.WARN,
            Severity.MEDIUM,
            if (diff.verdict == QaVerdict.PASS) "" else "visible loop jump: ${diff.reasons.joinToString("; ")}",
            listOf(
                Measurement("seamMismatchFraction", diff.mismatchFraction),
                Measurement("seamPsnrDb", if (diff.psnrDb.isInfinite()) 999.0 else diff.psnrDb, "dB"),
            ),
        )
    }

    /** First frame must be complete (frame-0 rule): not blank, not a fade-in start. */
    public fun firstFrameComplete(
        frame: ArgbFrame,
        minDistinctColors: Int = 8,
    ): CheckResult {
        val distinct = frame.distinctColors(cap = minDistinctColors + 1)
        val mean = frame.meanLuma()
        val problems = mutableListOf<String>()
        if (distinct < minDistinctColors) problems += "only $distinct distinct colours"
        if (mean <= 4.0) problems += "mean luma ${QaMath.formatFixed(mean, 1)} (near black)"
        if (mean >= 251.0) problems += "mean luma ${QaMath.formatFixed(mean, 1)} (near white)"
        return if (problems.isEmpty()) {
            CheckResult.pass(
                "frame0-complete",
                "frame 0 complete",
                listOf(Measurement("distinctColors", distinct.toDouble()), Measurement("meanLuma", mean)),
            )
        } else {
            CheckResult.fail(
                "frame0-complete",
                "frame 0 complete",
                problems.joinToString("; "),
                Severity.HIGH,
            )
        }
    }

    /** Aggregates sequence issues into one check result. */
    public fun sequenceCheck(
        id: String,
        title: String,
        frames: List<FrameSummary>,
    ): CheckResult {
        val issues = frozenRuns(frames) + blankRuns(frames) + flicker(frames)
        val worst = issues.maxByOrNull { it.severity.ordinal }
        val measurements =
            listOf(
                Measurement("framesChecked", frames.size.toDouble()),
                Measurement("issueCount", issues.size.toDouble(), "", "== 0", issues.isEmpty()),
            )
        return when {
            issues.isEmpty() -> CheckResult.pass(id, title, measurements)
            worst != null && worst.severity.atLeast(Severity.HIGH) ->
                CheckResult.fail(
                    id,
                    title,
                    issues.joinToString("; ") { "${it.kind}@${it.startFrame}-${it.endFrame}: ${it.detail}" },
                    worst.severity,
                    measurements,
                )
            else ->
                CheckResult(
                    id,
                    title,
                    QaVerdict.WARN,
                    worst?.severity ?: Severity.LOW,
                    issues.joinToString("; ") { "${it.kind}@${it.startFrame}-${it.endFrame}" },
                    measurements,
                )
        }
    }
}

/**
 * Safe zones for vertical video: platform UI (caption, buttons, progress)
 * occludes known bands. Content that must be read belongs inside the safe
 * rect; this checker verifies a declared content rect and, optionally, that
 * no high-contrast detail sits in the occluded bands.
 */
public data class SafeZoneSpec(
    val topFraction: Double = 0.08,
    val bottomFraction: Double = 0.22,
    val leftFraction: Double = 0.04,
    val rightFraction: Double = 0.16,
) {
    init {
        require(topFraction + bottomFraction < 1.0) { "vertical safe zone is empty" }
        require(leftFraction + rightFraction < 1.0) { "horizontal safe zone is empty" }
    }

    public fun safeRect(
        frameWidth: Int,
        frameHeight: Int,
    ): PixelRect {
        val left = (frameWidth * leftFraction).toInt()
        val right = frameWidth - (frameWidth * rightFraction).toInt()
        val top = (frameHeight * topFraction).toInt()
        val bottom = frameHeight - (frameHeight * bottomFraction).toInt()
        return PixelRect(left, top, right - left, bottom - top)
    }

    public companion object {
        /** Instagram Reels occlusion approximation (caption + action rail). */
        public val REELS: SafeZoneSpec = SafeZoneSpec(0.08, 0.22, 0.04, 0.16)

        /** YouTube Shorts approximation. */
        public val SHORTS: SafeZoneSpec = SafeZoneSpec(0.06, 0.18, 0.04, 0.14)

        /** TikTok approximation (heavier bottom band). */
        public val TIKTOK: SafeZoneSpec = SafeZoneSpec(0.08, 0.26, 0.04, 0.16)
    }
}

public object SafeZoneQa {
    public fun contentInsideSafeZone(
        frameWidth: Int,
        frameHeight: Int,
        content: PixelRect,
        spec: SafeZoneSpec = SafeZoneSpec.REELS,
    ): CheckResult {
        val safe = spec.safeRect(frameWidth, frameHeight)
        val inside =
            content.x >= safe.x &&
                content.y >= safe.y &&
                content.right <= safe.right &&
                content.bottom <= safe.bottom
        return if (inside) {
            CheckResult.pass("safe-zone", "content inside safe zone")
        } else {
            CheckResult.fail(
                "safe-zone",
                "content inside safe zone",
                "content ${content.x},${content.y},${content.width}x${content.height} escapes " +
                    "safe rect ${safe.x},${safe.y},${safe.width}x${safe.height}",
                Severity.MEDIUM,
            )
        }
    }

    /**
     * Edge-density in occluded bands: strong gradients there usually mean
     * text/artwork the platform UI will cover. Returns density 0..1 per band.
     */
    public fun occludedBandEdgeDensity(
        frame: ArgbFrame,
        spec: SafeZoneSpec = SafeZoneSpec.REELS,
    ): Map<String, Double> {
        val safe = spec.safeRect(frame.width, frame.height)

        fun density(rect: PixelRect): Double {
            val r = rect.intersect(PixelRect.fullFrame(frame.width, frame.height))
            if (r.width < 2 || r.height < 1) return 0.0
            var edges = 0L
            var total = 0L
            for (y in r.y until r.bottom) {
                for (x in r.x until r.right - 1) {
                    total++
                    if (abs(frame.lumaAt(x + 1, y) - frame.lumaAt(x, y)) >= 48) edges++
                }
            }
            return if (total == 0L) 0.0 else edges.toDouble() / total
        }
        return mapOf(
            "top" to density(PixelRect(0, 0, frame.width, safe.y)),
            "bottom" to density(PixelRect(0, safe.bottom, frame.width, frame.height - safe.bottom)),
            "right" to density(PixelRect(safe.right, 0, frame.width - safe.right, frame.height)),
            "left" to density(PixelRect(0, 0, safe.x, frame.height)),
        )
    }
}

/** WCAG contrast math for burned captions and on-screen text. */
public object ContrastQa {
    /** Relative luminance per WCAG 2.x (sRGB). */
    public fun relativeLuminance(argb: Int): Double {
        fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(ArgbFrame.redOf(argb)) +
            0.7152 * linear(ArgbFrame.greenOf(argb)) +
            0.0722 * linear(ArgbFrame.blueOf(argb))
    }

    public fun contrastRatio(
        foregroundArgb: Int,
        backgroundArgb: Int,
    ): Double {
        val lf = relativeLuminance(foregroundArgb)
        val lb = relativeLuminance(backgroundArgb)
        val lighter = maxOf(lf, lb)
        val darker = minOf(lf, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /**
     * Caption legibility over a real frame region: worst-case background is
     * sampled as the 10th/90th luma percentile inside [region], then the
     * caption colour must clear [minRatio] against both extremes (or carry a
     * stroke/shadow, which the caller declares via [hasOutline]).
     */
    public fun captionContrast(
        frame: ArgbFrame,
        region: PixelRect,
        captionArgb: Int,
        minRatio: Double = 4.5,
        hasOutline: Boolean = false,
    ): CheckResult {
        val r = region.intersect(PixelRect.fullFrame(frame.width, frame.height))
        require(!r.isEmpty) { "caption region is empty" }
        val lumas = DoubleArray(r.width * r.height)
        var i = 0
        for (y in r.y until r.bottom) for (x in r.x until r.right) lumas[i++] = frame.lumaAt(x, y).toDouble()
        val darkBg = QaMath.percentile(lumas, 10.0).toInt().coerceIn(0, 255)
        val lightBg = QaMath.percentile(lumas, 90.0).toInt().coerceIn(0, 255)

        fun gray(v: Int): Int = ArgbFrame.packArgb(255, v, v, v)
        val ratioDark = contrastRatio(captionArgb, gray(darkBg))
        val ratioLight = contrastRatio(captionArgb, gray(lightBg))
        val worst = minOf(ratioDark, ratioLight)
        val effectiveMin = if (hasOutline) minRatio * 0.7 else minRatio
        val measurements =
            listOf(
                Measurement("contrastVsDarkBg", ratioDark, ":1"),
                Measurement("contrastVsLightBg", ratioLight, ":1"),
                Measurement("worstContrast", worst, ":1", ">= $effectiveMin", worst >= effectiveMin),
            )
        return if (worst >= effectiveMin) {
            CheckResult.pass("caption-contrast", "caption contrast", measurements)
        } else {
            CheckResult.fail(
                "caption-contrast",
                "caption contrast",
                "worst contrast ${QaMath.formatFixed(worst, 2)}:1 < $effectiveMin:1 " +
                    "(bg luma range $darkBg..$lightBg)",
                Severity.HIGH,
                measurements,
            )
        }
    }

    /** Alpha-composites [fg] over [bg]; used to judge translucent caption plates. */
    public fun compositeOver(
        fgArgb: Int,
        bgArgb: Int,
    ): Int {
        val a = ArgbFrame.alphaOf(fgArgb) / 255.0

        fun mix(
            f: Int,
            b: Int,
        ): Int = (f * a + b * (1 - a)).toInt().coerceIn(0, 255)
        return ArgbFrame.packArgb(
            255,
            mix(ArgbFrame.redOf(fgArgb), ArgbFrame.redOf(bgArgb)),
            mix(ArgbFrame.greenOf(fgArgb), ArgbFrame.greenOf(bgArgb)),
            mix(ArgbFrame.blueOf(fgArgb), ArgbFrame.blueOf(bgArgb)),
        )
    }
}

/** Sharpness (variance of Laplacian) — catches accidental blur/upscale. */
public object SharpnessQa {
    public fun laplacianVariance(frame: ArgbFrame): Double {
        if (frame.width < 3 || frame.height < 3) return 0.0
        var acc = 0.0
        var accSq = 0.0
        var n = 0L
        for (y in 1 until frame.height - 1) {
            for (x in 1 until frame.width - 1) {
                val lap =
                    4.0 * frame.lumaAt(x, y) -
                        frame.lumaAt(x - 1, y) - frame.lumaAt(x + 1, y) -
                        frame.lumaAt(x, y - 1) - frame.lumaAt(x, y + 1)
                acc += lap
                accSq += lap * lap
                n++
            }
        }
        val mean = acc / n
        return accSq / n - mean * mean
    }

    public fun sharpnessCheck(
        frame: ArgbFrame,
        minVariance: Double,
    ): CheckResult {
        val variance = laplacianVariance(frame)
        val measurement =
            Measurement(
                "laplacianVariance",
                variance,
                "",
                ">= $minVariance",
                variance >= minVariance,
            )
        return if (variance >= minVariance) {
            CheckResult.pass("sharpness", "frame sharpness", listOf(measurement))
        } else {
            CheckResult.fail(
                "sharpness",
                "frame sharpness",
                "laplacian variance ${QaMath.formatFixed(variance, 1)} < $minVariance (blurry or upscaled)",
                Severity.MEDIUM,
                listOf(measurement),
            )
        }
    }

    /** Root-mean-square gradient magnitude; robust companion to laplacian variance. */
    public fun gradientEnergy(frame: ArgbFrame): Double {
        if (frame.width < 2 || frame.height < 2) return 0.0
        var acc = 0.0
        var n = 0L
        for (y in 0 until frame.height - 1) {
            for (x in 0 until frame.width - 1) {
                val dx = (frame.lumaAt(x + 1, y) - frame.lumaAt(x, y)).toDouble()
                val dy = (frame.lumaAt(x, y + 1) - frame.lumaAt(x, y)).toDouble()
                acc += dx * dx + dy * dy
                n++
            }
        }
        return sqrt(acc / n)
    }
}
