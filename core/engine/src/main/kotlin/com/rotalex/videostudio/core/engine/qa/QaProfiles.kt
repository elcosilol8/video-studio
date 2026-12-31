package com.rotalex.videostudio.core.engine.qa

/**
 * Integrated QA profiles (number 97): the checks above composed into the
 * gates a render actually passes through — pre-publish Reel gate, preset
 * acceptance matrix, and change-impact test selection so CI runs the checks
 * a diff can affect instead of everything or nothing.
 */

/** Everything known about one rendered deliverable, for gate evaluation. */
public data class RenderArtifact(
    val id: String,
    val media: MediaInfo,
    val frames: List<ArgbFrame> = emptyList(),
    val frameSummaries: List<FrameSummary> = emptyList(),
    val audio: PcmAudio? = null,
    val captions: List<CaptionCue> = emptyList(),
    val palette: List<Int> = emptyList(),
    val renderTimeMsSamples: DoubleArray = DoubleArray(0),
    val encodeTimeSecondsSamples: DoubleArray = DoubleArray(0),
) {
    override fun equals(other: Any?): Boolean = other is RenderArtifact && id == other.id && media == other.media

    override fun hashCode(): Int = 31 * id.hashCode() + media.hashCode()
}

public data class QaProfile(
    val name: String,
    val mediaSpec: MediaSpec,
    val captionRules: CaptionRules = CaptionRules.KARAOKE_REEL,
    val lufsRange: DoubleRange = DoubleRange(-15.5, -13.5),
    val maxTruePeakDbfs: Double = -1.0,
    val safeZone: SafeZoneSpec = SafeZoneSpec.REELS,
    val frameBudget: PerfBudget = PerfBudgetPresets.frameTime30Fps(),
    val minSharpnessVariance: Double = 40.0,
    val requireLoopSeam: Boolean = false,
) {
    public companion object {
        public val REEL: QaProfile = QaProfile("reel", MediaSpec.REEL_1080x1920)
        public val REEL_LOOP: QaProfile = REEL.copy(name = "reel-loop", requireLoopSeam = true)
        public val SHORTS: QaProfile =
            QaProfile(
                "shorts",
                MediaSpec.SHORTS_1080x1920,
                safeZone = SafeZoneSpec.SHORTS,
            )
    }
}

public object RenderGate {
    /**
     * Builds the gate suite for one artifact. Checks whose inputs are absent
     * are SKIPPED with the reason — a gate that silently passes because
     * nobody wired the audio is worse than no gate.
     */
    public fun suiteFor(
        artifact: RenderArtifact,
        profile: QaProfile,
    ): QaSuite {
        val suite = QaSuite("render-gate:${artifact.id}:${profile.name}")
        suite.check("media-spec", "media spec", tags = setOf("media", "fast")) {
            MediaQa.validate(artifact.media, profile.mediaSpec)
        }
        suite.check("frame0", "frame 0 complete", tags = setOf("visual", "fast")) {
            val first =
                artifact.frames.firstOrNull()
                    ?: return@check CheckResult.skipped("frame0", "frame 0 complete", "no frames supplied")
            FrameSequenceQa.firstFrameComplete(first)
        }
        suite.check("sequence", "sequence defects", tags = setOf("visual")) {
            val summaries =
                artifact.frameSummaries.ifEmpty {
                    artifact.frames.mapIndexed { index, frame ->
                        FrameSummary.of(index, index * 33L, frame)
                    }
                }
            if (summaries.size < 2) {
                CheckResult.skipped("sequence", "sequence defects", "fewer than 2 frames")
            } else {
                FrameSequenceQa.sequenceCheck("sequence", "sequence defects", summaries)
            }
        }
        suite.check("sharpness", "mid-frame sharpness", tags = setOf("visual")) {
            val mid =
                artifact.frames.getOrNull(artifact.frames.size / 2)
                    ?: return@check CheckResult.skipped("sharpness", "sharpness", "no frames supplied")
            SharpnessQa.sharpnessCheck(mid, profile.minSharpnessVariance)
        }
        suite.check("palette", "palette compliance", tags = setOf("visual", "brand")) {
            val mid = artifact.frames.getOrNull(artifact.frames.size / 2)
            if (mid == null || artifact.palette.isEmpty()) {
                CheckResult.skipped("palette", "palette compliance", "no frame or palette supplied")
            } else {
                ColorQa.paletteCompliance(mid, artifact.palette)
            }
        }
        suite.check("loop-seam", "loop seam", tags = setOf("visual")) {
            if (!profile.requireLoopSeam) {
                CheckResult.skipped("loop-seam", "loop seam", "profile does not require looping")
            } else if (artifact.frames.size < 2) {
                CheckResult.skipped("loop-seam", "loop seam", "fewer than 2 frames")
            } else {
                FrameSequenceQa.loopSeam(artifact.frames)
            }
        }
        suite.check("audio", "audio gate", tags = setOf("audio")) {
            val audio =
                artifact.audio
                    ?: return@check CheckResult.skipped("audio", "audio gate", "no audio supplied")
            AudioQa.audioGate(audio, profile.lufsRange, profile.maxTruePeakDbfs)
        }
        suite.check("captions", "captions", tags = setOf("captions", "a11y")) {
            if (artifact.captions.isEmpty()) {
                CheckResult.skipped("captions", "captions", "no captions supplied")
            } else {
                CaptionQa.validate(artifact.captions, profile.captionRules)
            }
        }
        suite.check("frame-budget", "frame time budget", tags = setOf("perf")) {
            if (artifact.renderTimeMsSamples.isEmpty()) {
                CheckResult.skipped("frame-budget", "frame time budget", "no timing samples")
            } else {
                profile.frameBudget.evaluate(artifact.renderTimeMsSamples)
            }
        }
        suite.check("encode-budget", "encode time budget", tags = setOf("perf")) {
            if (artifact.encodeTimeSecondsSamples.isEmpty()) {
                CheckResult.skipped("encode-budget", "encode time budget", "no timing samples")
            } else {
                PerfBudgetPresets.encode45s().evaluate(artifact.encodeTimeSecondsSamples)
            }
        }
        return suite
    }

    public fun evaluate(
        artifact: RenderArtifact,
        profile: QaProfile = QaProfile.REEL,
        tagFilter: Set<String>? = null,
    ): QaReport = suiteFor(artifact, profile).run(tagFilter = tagFilter)

    /**
     * Publish decision: blocking failures stop publication; warnings publish
     * with the report attached; skipped checks publish only when the caller
     * accepts incomplete evidence explicitly.
     */
    public fun publishDecision(
        report: QaReport,
        acceptSkipped: Boolean = false,
        acceptWarnings: Boolean = true,
    ): PublishDecision {
        val blocking = report.blockingFailures()
        return when {
            blocking.isNotEmpty() ->
                PublishDecision(
                    allowed = false,
                    reason = "blocking QA failures: ${blocking.joinToString(", ") { it.id }}",
                    report = report,
                )
            report.skippedCount > 0 && !acceptSkipped ->
                PublishDecision(
                    allowed = false,
                    reason = "${report.skippedCount} checks skipped; evidence incomplete",
                    report = report,
                )
            report.warnCount > 0 && !acceptWarnings ->
                PublishDecision(
                    allowed = false,
                    reason = "${report.warnCount} QA warnings not accepted",
                    report = report,
                )
            else -> PublishDecision(allowed = true, reason = "QA gate passed", report = report)
        }
    }

    public data class PublishDecision(
        val allowed: Boolean,
        val reason: String,
        val report: QaReport,
    )
}

/**
 * Preset acceptance matrix: every preset renders a probe set (frame 0, mid,
 * end, loop seam) at probe resolution and must pass determinism + visual
 * sanity before it joins the catalogue. This is the gate the 500-preset
 * expansion runs through, one preset at a time.
 */
public data class PresetProbe(
    val presetId: String,
    val frames: List<ArgbFrame>,
    val renderHashes: List<Long>,
    val frameTimeMsSamples: DoubleArray = DoubleArray(0),
) {
    override fun equals(other: Any?): Boolean = other is PresetProbe && presetId == other.presetId && renderHashes == other.renderHashes

    override fun hashCode(): Int = 31 * presetId.hashCode() + renderHashes.hashCode()
}

public object PresetAcceptance {
    public fun evaluateProbe(
        probe: PresetProbe,
        frameBudget: PerfBudget = PerfBudgetPresets.frameTime30Fps(),
    ): QaReport {
        val suite = QaSuite("preset:${probe.presetId}")
        suite.check("probe-frames", "probe frames present", tags = setOf("fast")) {
            if (probe.frames.size >= 3) {
                CheckResult.pass(
                    "probe-frames",
                    "probe frames present",
                    listOf(Measurement("frames", probe.frames.size.toDouble())),
                )
            } else {
                CheckResult.fail(
                    "probe-frames",
                    "probe frames present",
                    "need at least 3 probe frames (start/mid/end), got ${probe.frames.size}",
                    Severity.HIGH,
                )
            }
        }
        suite.check("frame0", "frame 0 complete", dependsOn = setOf("probe-frames")) {
            FrameSequenceQa.firstFrameComplete(probe.frames.first())
        }
        suite.check("determinism", "repeat-render determinism", dependsOn = setOf("probe-frames")) {
            val distinct = probe.renderHashes.toSet().size
            if (probe.renderHashes.size < 2) {
                CheckResult.skipped("determinism", "determinism", "only one render hash supplied")
            } else if (distinct == 1) {
                CheckResult.pass("determinism", "repeat-render determinism")
            } else {
                CheckResult.fail(
                    "determinism",
                    "repeat-render determinism",
                    "$distinct distinct hashes over ${probe.renderHashes.size} renders",
                    Severity.CRITICAL,
                )
            }
        }
        suite.check("not-blank", "probe frames not blank", dependsOn = setOf("probe-frames")) {
            val blank = probe.frames.count { it.meanLuma() <= 4.0 || it.meanLuma() >= 251.0 }
            if (blank == 0) {
                CheckResult.pass("not-blank", "probe frames not blank")
            } else {
                CheckResult.fail(
                    "not-blank",
                    "probe frames not blank",
                    "$blank of ${probe.frames.size} probe frames are near-blank",
                    Severity.HIGH,
                )
            }
        }
        suite.check("motion", "preset actually moves", dependsOn = setOf("probe-frames")) {
            val motion = FrameSequenceQa.motionMagnitudes(probe.frames)
            val maxMotion = motion.maxOrNull() ?: 0.0
            val measurement =
                Measurement(
                    "maxMotion",
                    maxMotion,
                    "",
                    "> 0.1",
                    maxMotion > 0.1,
                )
            if (maxMotion > 0.1) {
                CheckResult.pass("motion", "preset actually moves", listOf(measurement))
            } else {
                CheckResult.fail(
                    "motion",
                    "preset actually moves",
                    "probe frames are visually static (max motion $maxMotion)",
                    Severity.MEDIUM,
                    listOf(measurement),
                )
            }
        }
        suite.check("perf", "frame time budget", tags = setOf("perf")) {
            if (probe.frameTimeMsSamples.isEmpty()) {
                CheckResult.skipped("perf", "frame time budget", "no timing samples")
            } else {
                frameBudget.evaluate(probe.frameTimeMsSamples)
            }
        }
        return suite.run()
    }

    /** Batch summary over many presets: pass rate + the failures to fix first. */
    public data class MatrixSummary(
        val total: Int,
        val passed: Int,
        val failedPresetIds: List<String>,
        val failureKindCounts: Map<String, Int>,
    ) {
        public val passRate: Double get() = if (total == 0) 1.0 else passed.toDouble() / total

        public fun render(): String =
            buildString {
                appendLine("presets: $passed/$total passed (${QaMath.formatFixed(passRate * 100, 1)}%)")
                if (failureKindCounts.isNotEmpty()) {
                    appendLine("failures by check:")
                    for ((check, count) in failureKindCounts.entries.sortedByDescending { it.value }) {
                        appendLine("  $check: $count")
                    }
                }
                if (failedPresetIds.isNotEmpty()) {
                    append("failed: ${failedPresetIds.joinToString(", ")}")
                }
            }.trimEnd()
    }

    public fun summarise(reports: Map<String, QaReport>): MatrixSummary {
        val failed = reports.filterValues { it.verdict.isBlocking }.keys.sorted()
        val kinds = mutableMapOf<String, Int>()
        for (report in reports.values) {
            for (result in report.results) {
                if (result.verdict.isBlocking) {
                    kinds[result.id] = (kinds[result.id] ?: 0) + 1
                }
            }
        }
        return MatrixSummary(
            total = reports.size,
            passed = reports.size - failed.size,
            failedPresetIds = failed,
            failureKindCounts = kinds,
        )
    }
}

/**
 * Change-impact test selection: given changed file paths and a mapping from
 * path prefixes to check tags, decide which QA lanes CI must run. Unknown
 * paths select everything (safe default), docs-only changes select nothing.
 */
public class ImpactSelector(
    private val prefixToTags: Map<String, Set<String>>,
    private val allTags: Set<String>,
    private val docsOnlySuffixes: Set<String> = setOf(".md", ".txt", ".gitignore"),
) {
    public data class Selection(
        val tags: Set<String>,
        val runAll: Boolean,
        val reasons: Map<String, String>,
    )

    public fun select(changedPaths: List<String>): Selection {
        if (changedPaths.isEmpty()) {
            return Selection(emptySet(), runAll = false, reasons = emptyMap())
        }
        val tags = mutableSetOf<String>()
        val reasons = mutableMapOf<String, String>()
        var runAll = false
        for (path in changedPaths) {
            val normalised = path.replace('\\', '/')
            if (docsOnlySuffixes.any { normalised.endsWith(it) }) {
                reasons[path] = "docs-only"
                continue
            }
            val matched =
                prefixToTags.entries
                    .filter { (prefix, _) -> normalised.contains(prefix) }
                    .maxByOrNull { it.key.length }
            if (matched == null) {
                runAll = true
                reasons[path] = "unknown path, selecting all lanes"
            } else {
                tags += matched.value
                reasons[path] = "matched '${matched.key}' -> ${matched.value}"
            }
        }
        return Selection(
            tags = if (runAll) allTags else tags,
            runAll = runAll,
            reasons = reasons,
        )
    }

    public companion object {
        /** Default lanes for this package's own areas. */
        public fun videoStudioDefault(): ImpactSelector =
            ImpactSelector(
                prefixToTags =
                    mapOf(
                        "/qa/" to setOf("visual", "audio", "captions", "perf", "media", "brand", "a11y", "fast"),
                        "/engine2/" to setOf("visual", "perf", "fast"),
                        "/motion2/" to setOf("visual", "fast"),
                        "/publish/" to setOf("captions", "media", "a11y"),
                        "/factory/" to setOf("fast"),
                        "/web/" to setOf("fast"),
                        "/androidapp/" to setOf("fast"),
                        "/cli2/" to setOf("fast"),
                        "/mcp2/" to setOf("fast"),
                        "/libs/" to setOf("visual", "audio", "fast"),
                        "/platform/" to setOf("fast"),
                        "goldens/" to setOf("visual", "brand"),
                        ".github/" to setOf("fast"),
                    ),
                allTags = setOf("visual", "audio", "captions", "perf", "media", "brand", "a11y", "fast"),
            )
    }
}

/**
 * Coverage accounting for QA checks themselves: which checks ran, which
 * never fail (suspicious), which always skip (dead). Keeps the gate honest.
 */
public class CheckCoverageTracker {
    private data class Stats(
        var runs: Int = 0,
        var passes: Int = 0,
        var failures: Int = 0,
        var skips: Int = 0,
        var warnings: Int = 0,
    )

    private val stats = mutableMapOf<String, Stats>()

    public fun record(report: QaReport) {
        for (result in report.results) {
            val entry = stats.getOrPut(result.id) { Stats() }
            entry.runs++
            when (result.verdict) {
                QaVerdict.PASS -> entry.passes++
                QaVerdict.FAIL, QaVerdict.ERROR -> entry.failures++
                QaVerdict.SKIPPED -> entry.skips++
                QaVerdict.WARN -> entry.warnings++
            }
        }
    }

    public fun checkIds(): Set<String> = stats.keys.toSet()

    public fun runs(checkId: String): Int = stats[checkId]?.runs ?: 0

    public fun failureRate(checkId: String): Double {
        val entry = stats[checkId] ?: return 0.0
        val decided = entry.passes + entry.failures
        return if (decided == 0) 0.0 else entry.failures.toDouble() / decided
    }

    /** Checks that always skip: wiring is missing, the gate is theatre. */
    public fun alwaysSkipped(minRuns: Int = 5): List<String> =
        stats.entries
            .filter { it.value.runs >= minRuns && it.value.skips == it.value.runs }
            .map { it.key }
            .sorted()

    /** Checks that never fail across many runs: candidates for review. */
    public fun neverFailing(minRuns: Int = 50): List<String> =
        stats.entries
            .filter { it.value.runs >= minRuns && it.value.failures == 0 && it.value.passes > 0 }
            .map { it.key }
            .sorted()

    public fun summary(): String =
        buildString {
            appendLine("check coverage (${stats.size} checks)")
            for ((id, entry) in stats.toSortedMap()) {
                appendLine(
                    "  $id runs=${entry.runs} pass=${entry.passes} fail=${entry.failures} " +
                        "warn=${entry.warnings} skip=${entry.skips}",
                )
            }
        }.trimEnd()
}
