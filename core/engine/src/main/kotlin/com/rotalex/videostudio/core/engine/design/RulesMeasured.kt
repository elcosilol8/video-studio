package com.rotalex.videostudio.core.engine.design

import kotlin.math.abs

/**
 * Measured rules D-10..D-14. These run on snapshot data extracted from
 * rendered frames: sampled text colors, caption geometry, the first frame,
 * and a mean-luma series over time. The extraction itself belongs to the
 * render/QA lane; everything here is pure arithmetic over the samples, so
 * the same measurements always produce the same verdict.
 */

/** One sampled text region: foreground and the background actually behind it. */
public data class TextRegionSample(
    public val elementId: String,
    public val sceneId: String,
    public val foreground: RgbColor,
    public val background: RgbColor,
    public val sizePx: Int,
    public val bold: Boolean = false,
) {
    init {
        require(sizePx > 0) { "sample size must be positive: $sizePx" }
    }

    public fun contrast(): Double = foreground.contrastRatio(background)

    /** WCAG large text at video scale: display sizes, or bold at support sizes. */
    public fun isLargeText(thresholds: DesignThresholds): Boolean =
        sizePx >= thresholds.largeTextMinPx || (bold && sizePx >= thresholds.largeTextMinPx * 3 / 4)
}

/**
 * One sampled frame. [meanLuma] is `0.0..1.0`. [hookAlpha] is the opacity of
 * the hook text in this frame, which is how a fade-in-from-empty frame 0 is
 * caught numerically. [backgroundGridScore] is a periodicity score in
 * `0.0..1.0` from the snapshot extractor; high means a regular grid is
 * visibly present behind the content.
 */
public data class FrameSnapshot(
    public val timeMs: Int,
    public val sceneId: String,
    public val meanLuma: Double,
    public val textRegions: List<TextRegionSample> = emptyList(),
    public val hookVisible: Boolean = false,
    public val hookAlpha: Double = 1.0,
    public val hookContrast: Double? = null,
    public val captionBand: Rect? = null,
    public val captionSizePx: Int? = null,
    public val backgroundGridScore: Double = 0.0,
) {
    init {
        require(timeMs >= 0) { "snapshot time must be >= 0: $timeMs" }
        require(meanLuma in 0.0..1.0) { "mean luma is a fraction: $meanLuma" }
        require(hookAlpha in 0.0..1.0) { "hook alpha is a fraction: $hookAlpha" }
        require(backgroundGridScore in 0.0..1.0) { "grid score is a fraction: $backgroundGridScore" }
    }
}

/** One point of a mean-luma series, the input of the frozen/flicker checks. */
public data class LumaPoint(
    public val timeMs: Int,
    public val meanLuma: Double,
) {
    init {
        require(timeMs >= 0) { "luma time must be >= 0: $timeMs" }
        require(meanLuma in 0.0..1.0) { "mean luma is a fraction: $meanLuma" }
    }
}

/**
 * Everything the measured rules need. [snapshots] may be sparse (scene
 * keyframes) while [lumaSeries] is dense (per frame or per 100ms); when the
 * series is empty it is derived from the snapshots.
 */
public data class FrameMeasurements(
    public val snapshots: List<FrameSnapshot>,
    public val lumaSeries: List<LumaPoint> = emptyList(),
) {
    /** Dense luma series, derived from snapshots when not supplied directly. */
    public fun effectiveLumaSeries(): List<LumaPoint> =
        (lumaSeries.ifEmpty { snapshots.map { LumaPoint(it.timeMs, it.meanLuma) } })
            .sortedBy { it.timeMs }

    public fun firstFrame(): FrameSnapshot? = snapshots.minByOrNull { it.timeMs }

    public companion object {
        public val EMPTY: FrameMeasurements = FrameMeasurements(emptyList())
    }
}

/** Runs every measured rule; absent measurements yield SKIP upstream, not PASS. */
public fun runMeasuredRules(
    design: VideoDesign,
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): Map<RuleId, List<Finding>> =
    linkedMapOf(
        RuleId.D10 to checkContrast(measurements, thresholds),
        RuleId.D11 to checkCaptions(design, measurements, thresholds),
        RuleId.D12 to checkFrameZero(design, measurements, thresholds),
        RuleId.D13 to checkFrozenAndFlicker(measurements, thresholds),
        RuleId.D14 to checkBackgroundGridMeasured(design, measurements, thresholds),
    )

/**
 * D-10: sampled text contrast must reach 4.5:1, or 3:1 for large display
 * text. Each failing region is its own finding with the measured ratio, so
 * the fix (which color, by how much) is never guesswork. Repeated samples
 * of the same element keep only the worst ratio.
 */
public fun checkContrast(
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val worstByElement = linkedMapOf<Pair<String, String>, TextRegionSample>()
    for (snapshot in measurements.snapshots) {
        for (region in snapshot.textRegions) {
            val key = region.sceneId to region.elementId
            val current = worstByElement[key]
            if (current == null || region.contrast() < current.contrast()) {
                worstByElement[key] = region
            }
        }
    }
    val findings = mutableListOf<Finding>()
    for (region in worstByElement.values) {
        val required =
            if (region.isLargeText(thresholds)) {
                thresholds.contrastLarge
            } else {
                thresholds.contrastNormal
            }
        val ratio = region.contrast()
        if (ratio < required) {
            findings +=
                Finding(
                    rule = RuleId.D10,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = region.sceneId,
                    elementId = region.elementId,
                    detail =
                        "text ${region.foreground.toHex()} on ${region.background.toHex()} measures " +
                            "${formatRatio(ratio)} at ${region.sizePx}px; darken or lighten one side until it passes",
                    measured = formatRatio(ratio),
                    threshold = ">= ${formatRatio(required)}",
                )
        }
    }
    return findings
}

/** Worst sampled contrast ratio overall, for report summaries; null when unsampled. */
public fun worstContrast(measurements: FrameMeasurements): Double? =
    measurements.snapshots.flatMap { it.textRegions }.minOfOrNull { it.contrast() }

/**
 * D-11: captions are at least 48px and their band stays inside the safe
 * zone (top 220 / bottom 420 on the vertical canvas). The declared caption
 * spec is checked even without snapshots; measured bands are checked too,
 * because a renderer can drift from the declaration.
 */
public fun checkCaptions(
    design: VideoDesign,
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    val safe = design.canvas.safeRect()
    for (scene in design.scenes) {
        val captions = scene.captions ?: continue
        if (captions.sizePx < thresholds.captionMinPx) {
            findings +=
                Finding(
                    rule = RuleId.D11,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = scene.id,
                    detail = "declared caption size ${captions.sizePx}px is below the readable floor",
                    measured = "${captions.sizePx}px",
                    threshold = ">= ${thresholds.captionMinPx}px",
                )
        }
        if (!captions.band.isInside(safe)) {
            findings +=
                Finding(
                    rule = RuleId.D11,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = scene.id,
                    detail =
                        "caption band y=${captions.band.y}..${captions.band.bottom} leaves the safe zone " +
                            "y=${safe.y}..${safe.bottom}; platform chrome will cover it",
                    measured = "band ${captions.band.y}..${captions.band.bottom}",
                    threshold = "inside ${safe.y}..${safe.bottom}",
                )
        }
        if (captions.maxLines > 2) {
            findings +=
                Finding(
                    rule = RuleId.D11,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = scene.id,
                    detail = "captions may run ${captions.maxLines} lines; two lines is the readable budget",
                    measured = "${captions.maxLines} lines",
                    threshold = "<= 2 lines",
                )
        }
    }
    val measuredScenes = mutableSetOf<String>()
    for (snapshot in measurements.snapshots.sortedBy { it.timeMs }) {
        val size = snapshot.captionSizePx
        if (size != null && size < thresholds.captionMinPx && measuredScenes.add("size:${snapshot.sceneId}")) {
            findings +=
                Finding(
                    rule = RuleId.D11,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = snapshot.sceneId,
                    detail = "measured caption size ${size}px at ${snapshot.timeMs}ms is below the readable floor",
                    measured = "${size}px",
                    threshold = ">= ${thresholds.captionMinPx}px",
                )
        }
        val band = snapshot.captionBand
        if (band != null && !band.isInside(safe) && measuredScenes.add("band:${snapshot.sceneId}")) {
            findings +=
                Finding(
                    rule = RuleId.D11,
                    status = FindingStatus.FAIL,
                    severity = Severity.P0,
                    sceneId = snapshot.sceneId,
                    detail =
                        "measured caption band y=${band.y}..${band.bottom} at ${snapshot.timeMs}ms " +
                            "leaves the safe zone y=${safe.y}..${safe.bottom}",
                    measured = "band ${band.y}..${band.bottom}",
                    threshold = "inside ${safe.y}..${safe.bottom}",
                )
        }
    }
    return findings
}

/**
 * D-12: frame 0 is complete. The hook is visible, at full opacity and at
 * readable contrast in the very first frame; a fade-in from empty fails
 * because the thumbnail and the first swipe decision happen on frame 0.
 * The declared hook text is required even before snapshots exist.
 */
public fun checkFrameZero(
    design: VideoDesign,
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    val firstScene = design.scenes.firstOrNull()
    if (firstScene != null &&
        firstScene.hookText.isNullOrBlank() &&
        firstScene.textsByRole(TextRole.DISPLAY).isEmpty()
    ) {
        findings +=
            Finding(
                rule = RuleId.D12,
                status = FindingStatus.FAIL,
                severity = Severity.P0,
                sceneId = firstScene.id,
                detail = "first scene declares no hook text and no display phrase; frame 0 has nothing to read",
                measured = "no hook declared",
                threshold = "hook declared for frame 0",
            )
    }
    val first = measurements.firstFrame() ?: return findings
    if (first.timeMs > 0) {
        findings +=
            Finding(
                rule = RuleId.D12,
                status = FindingStatus.WARN,
                severity = Severity.P2,
                sceneId = first.sceneId,
                detail = "earliest snapshot is at ${first.timeMs}ms, so frame 0 itself was not measured",
                measured = "first snapshot ${first.timeMs}ms",
                threshold = "snapshot at 0ms",
            )
    }
    if (!first.hookVisible) {
        findings +=
            Finding(
                rule = RuleId.D12,
                status = FindingStatus.FAIL,
                severity = Severity.P0,
                sceneId = first.sceneId,
                detail = "hook is not visible in frame 0; the first frame must already carry the promise",
                measured = "hook invisible at ${first.timeMs}ms",
                threshold = "hook visible at 0ms",
            )
    }
    if (first.hookAlpha < thresholds.frame0MinHookAlpha) {
        findings +=
            Finding(
                rule = RuleId.D12,
                status = FindingStatus.FAIL,
                severity = Severity.P0,
                sceneId = first.sceneId,
                detail =
                    "hook opacity in frame 0 is ${formatDecimal(first.hookAlpha)}; " +
                        "a fade-in from empty wastes the frame that decides the swipe",
                measured = "alpha ${formatDecimal(first.hookAlpha)}",
                threshold = ">= ${formatDecimal(thresholds.frame0MinHookAlpha)}",
            )
    }
    val hookContrast = first.hookContrast
    if (hookContrast != null && hookContrast < thresholds.contrastLarge) {
        findings +=
            Finding(
                rule = RuleId.D12,
                status = FindingStatus.FAIL,
                severity = Severity.P0,
                sceneId = first.sceneId,
                detail = "hook contrast in frame 0 measures ${formatRatio(hookContrast)}",
                measured = formatRatio(hookContrast),
                threshold = ">= ${formatRatio(thresholds.contrastLarge)}",
            )
    }
    return findings
}

/** A maximal run of near-identical luma, with its span in milliseconds. */
public data class FrozenRun(
    public val startMs: Int,
    public val endMs: Int,
    public val meanLuma: Double,
) {
    public val durationMs: Int get() = endMs - startMs
}

/**
 * Finds frozen runs: consecutive samples whose luma stays within
 * [DesignThresholds.frozenLumaEpsilon] of the run's first sample. The run
 * duration is last minus first timestamp, so a 3s freeze needs samples
 * spanning more than 3000ms, matching how a viewer experiences it.
 */
public fun findFrozenRuns(
    series: List<LumaPoint>,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<FrozenRun> {
    if (series.size < 2) return emptyList()
    val sorted = series.sortedBy { it.timeMs }
    val runs = mutableListOf<FrozenRun>()
    var runStart = 0
    for (index in 1..sorted.size) {
        val continues =
            index < sorted.size &&
                abs(sorted[index].meanLuma - sorted[runStart].meanLuma) <= thresholds.frozenLumaEpsilon
        if (!continues) {
            if (index - runStart >= 2) {
                runs +=
                    FrozenRun(
                        startMs = sorted[runStart].timeMs,
                        endMs = sorted[index - 1].timeMs,
                        meanLuma = sorted[runStart].meanLuma,
                    )
            }
            runStart = index
        }
    }
    return runs
}

/** A single-sample luma spike that returns to baseline on the next sample. */
public data class FlickerEvent(
    public val timeMs: Int,
    public val baselineLuma: Double,
    public val spikeLuma: Double,
) {
    public val delta: Double get() = abs(spikeLuma - baselineLuma)
}

/**
 * Finds single-frame flicker: a sample that jumps at least
 * [DesignThresholds.flickerLumaDelta] from both neighbors while the
 * neighbors agree with each other. A genuine cut (jump that stays) is not
 * flicker and is not reported.
 */
public fun findFlickerEvents(
    series: List<LumaPoint>,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<FlickerEvent> {
    if (series.size < 3) return emptyList()
    val sorted = series.sortedBy { it.timeMs }
    val events = mutableListOf<FlickerEvent>()
    for (index in 1 until sorted.size - 1) {
        val previous = sorted[index - 1]
        val current = sorted[index]
        val next = sorted[index + 1]
        val jumpIn = abs(current.meanLuma - previous.meanLuma)
        val jumpOut = abs(next.meanLuma - current.meanLuma)
        val neighborsAgree = abs(next.meanLuma - previous.meanLuma) <= thresholds.flickerLumaDelta / 2.0
        if (jumpIn >= thresholds.flickerLumaDelta && jumpOut >= thresholds.flickerLumaDelta && neighborsAgree) {
            events +=
                FlickerEvent(
                    timeMs = current.timeMs,
                    baselineLuma = (previous.meanLuma + next.meanLuma) / 2.0,
                    spikeLuma = current.meanLuma,
                )
        }
    }
    return events
}

/**
 * D-13: no frozen stretch over 3s and no single-frame flicker, measured on
 * the mean-luma series. Longest frozen run and flicker count are reported
 * with timestamps so the offending segment can be found in the timeline.
 */
public fun checkFrozenAndFlicker(
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val series = measurements.effectiveLumaSeries()
    val findings = mutableListOf<Finding>()
    for (run in findFrozenRuns(series, thresholds)) {
        if (run.durationMs > thresholds.frozenMaxMs) {
            findings +=
                Finding(
                    rule = RuleId.D13,
                    status = FindingStatus.FAIL,
                    severity = Severity.P1,
                    detail =
                        "frame is frozen from ${run.startMs}ms to ${run.endMs}ms " +
                            "(${run.durationMs}ms at luma ${formatDecimal(run.meanLuma)}); " +
                            "something must move, cut, or be declared as a held beat",
                    measured = "frozen ${run.durationMs}ms",
                    threshold = "<= ${thresholds.frozenMaxMs}ms",
                )
        }
    }
    for (event in findFlickerEvents(series, thresholds)) {
        findings +=
            Finding(
                rule = RuleId.D13,
                status = FindingStatus.FAIL,
                severity = Severity.P1,
                detail =
                    "single-frame flicker at ${event.timeMs}ms: luma jumps " +
                        "${formatDecimal(event.baselineLuma)} -> ${formatDecimal(event.spikeLuma)} -> back",
                measured = "luma delta ${formatDecimal(event.delta)}",
                threshold = "< ${formatDecimal(thresholds.flickerLumaDelta)} single-frame",
            )
    }
    return findings
}

/**
 * D-14 (measured half): a strong periodic grid in the snapshots of a scene
 * that did not declare a measurement grid warns. This catches grids that
 * arrive through a background image or procedural canvas rather than the
 * declaration, which is exactly how decorative grids sneak back in.
 */
public fun checkBackgroundGridMeasured(
    design: VideoDesign,
    measurements: FrameMeasurements,
    thresholds: DesignThresholds = DesignThresholds.DEFAULT,
): List<Finding> {
    val findings = mutableListOf<Finding>()
    val worstByScene = linkedMapOf<String, FrameSnapshot>()
    for (snapshot in measurements.snapshots) {
        val current = worstByScene[snapshot.sceneId]
        if (current == null || snapshot.backgroundGridScore > current.backgroundGridScore) {
            worstByScene[snapshot.sceneId] = snapshot
        }
    }
    for ((sceneId, snapshot) in worstByScene) {
        if (snapshot.backgroundGridScore < thresholds.gridScoreAdvisory) continue
        val scene = design.sceneById(sceneId)
        val declaredMeasurement =
            scene?.background?.let {
                it.kind == BackgroundKind.GRID_MEASUREMENT && it.gridDeclaredAsMeasurement
            } ?: false
        if (!declaredMeasurement) {
            findings +=
                Finding(
                    rule = RuleId.D14,
                    status = FindingStatus.WARN,
                    severity = Severity.P2,
                    sceneId = sceneId,
                    detail =
                        "snapshots show a background grid (score " +
                            "${formatDecimal(snapshot.backgroundGridScore)} at ${snapshot.timeMs}ms) that the scene " +
                            "did not declare as a measurement grid",
                    measured = "grid score ${formatDecimal(snapshot.backgroundGridScore)}",
                    threshold = "< ${formatDecimal(thresholds.gridScoreAdvisory)} or declared measurement",
                )
        }
    }
    return findings
}
