package com.rotalex.videostudio.core.engine.design

/**
 * Orchestration: run declared rules, run measured rules when snapshots
 * exist, apply waivers, compute the score and decide the exit code. The
 * pipeline gate reads the same report, so authoring, CI and delivery can
 * never disagree about what was checked.
 */

/** Checker configuration; defaults are the spec defaults. */
public data class CheckerConfig(
    public val thresholds: DesignThresholds = DesignThresholds.DEFAULT,
    public val staleWaiverPolicy: StaleWaiverPolicy = StaleWaiverPolicy.FAIL,
    public val strictWarnings: Boolean = false,
    public val requireMeasurements: Boolean = false,
)

/**
 * The full result of one check run. [exitCode] follows the detector
 * convention: 0 clean, 1 findings, 2 could not check. [problems] holds the
 * structural reasons behind exit 2; rule findings live in [ruleResults].
 */
public data class DesignReport(
    public val videoId: String,
    public val accountId: String,
    public val exitCode: Int,
    public val ruleResults: List<RuleResult>,
    public val score: ScoreCard?,
    public val waiverOutcome: WaiverOutcome?,
    public val context: AccountContext,
    public val problems: List<String> = emptyList(),
    public val measurementsUsed: Boolean = false,
) {
    /** Every finding across rules, post-waiver, in rule order. */
    public val findings: List<Finding> get() = ruleResults.flatMap { it.findings }

    public val activeFindings: List<Finding>
        get() = findings.filter { it.status == FindingStatus.FAIL || it.status == FindingStatus.WARN }

    public val failures: List<Finding>
        get() = findings.filter { it.status == FindingStatus.FAIL }

    public val warnings: List<Finding>
        get() = findings.filter { it.status == FindingStatus.WARN }

    public fun resultFor(rule: RuleId): RuleResult? = ruleResults.firstOrNull { it.rule == rule }

    public val isClean: Boolean get() = exitCode == 0 && activeFindings.isEmpty()
}

/**
 * The design checker. Stateless and deterministic: same design, context and
 * measurements always produce the same report, which is what makes the
 * score comparable across runs.
 */
public class DesignChecker(
    public val config: CheckerConfig = CheckerConfig(),
) {
    /**
     * Checks [design] against [context]. Pass [measurements] when snapshots
     * exist; without them measured rules report SKIP (or fail the run with
     * exit 2 when the config requires measurements).
     */
    public fun check(
        design: VideoDesign,
        context: AccountContext,
        measurements: FrameMeasurements? = null,
    ): DesignReport {
        val thresholds = context.thresholds(config.thresholds)
        val problems = validateDesign(design).toMutableList()
        if (config.requireMeasurements && (measurements == null || measurements.snapshots.isEmpty())) {
            problems += "measurements are required but no snapshots were supplied"
        }
        if (problems.isNotEmpty()) {
            return DesignReport(
                videoId = design.id,
                accountId = design.accountId,
                exitCode = 2,
                ruleResults = RuleId.entries.map { aggregateRule(it, emptyList(), skipped = true) },
                score = null,
                waiverOutcome = null,
                context = context,
                problems = problems,
                measurementsUsed = measurements != null,
            )
        }

        val declared = runDeclaredRules(design, context, thresholds)
        val hasMeasurements = measurements != null && measurements.snapshots.isNotEmpty()
        val measured =
            if (hasMeasurements) {
                runMeasuredRules(design, measurements, thresholds)
            } else {
                // Declared halves of D-11/D-12 still run without snapshots.
                mapOf(
                    RuleId.D11 to checkCaptions(design, FrameMeasurements.EMPTY, thresholds),
                    RuleId.D12 to checkFrameZero(design, FrameMeasurements.EMPTY, thresholds),
                )
            }

        val rawByRule = linkedMapOf<RuleId, MutableList<Finding>>()
        RuleId.entries.forEach { rawByRule[it] = mutableListOf() }
        declared.forEach { (rule, findings) -> rawByRule.getValue(rule) += findings }
        measured.forEach { (rule, findings) -> rawByRule.getValue(rule) += findings }

        val waiverOutcome =
            applyWaivers(
                findings = rawByRule.values.flatten(),
                waivers = design.waivers,
                stalePolicy = config.staleWaiverPolicy,
            )
        val finalByRule = linkedMapOf<RuleId, MutableList<Finding>>()
        RuleId.entries.forEach { finalByRule[it] = mutableListOf() }
        waiverOutcome.findings.forEach { finalByRule.getValue(it.rule) += it }
        waiverOutcome.metaFindings.forEach { finalByRule.getValue(it.rule) += it }

        val skippedRules =
            if (hasMeasurements) {
                emptySet()
            } else {
                setOf(RuleId.D10, RuleId.D13)
            }
        val ruleResults =
            RuleId.entries.map { rule ->
                aggregateRule(
                    rule = rule,
                    findings = finalByRule.getValue(rule),
                    skipped = rule in skippedRules,
                    measuredSummary = measuredSummaryFor(rule, design, measurements, thresholds),
                    thresholdSummary = thresholdSummaryFor(rule, thresholds),
                )
            }

        val allFindings = ruleResults.flatMap { it.findings }
        val score =
            computeScore(
                findings = allFindings,
                rulesChecked = RuleId.entries.size - skippedRules.size,
                rulesSkipped = skippedRules.size,
            )
        val hasFailures = allFindings.any { it.status == FindingStatus.FAIL }
        val hasWarnings = allFindings.any { it.status == FindingStatus.WARN }
        val exitCode =
            when {
                hasFailures -> 1
                hasWarnings && config.strictWarnings -> 1
                else -> 0
            }
        return DesignReport(
            videoId = design.id,
            accountId = design.accountId,
            exitCode = exitCode,
            ruleResults = ruleResults,
            score = score,
            waiverOutcome = waiverOutcome,
            context = context,
            measurementsUsed = hasMeasurements,
        )
    }

    private fun measuredSummaryFor(
        rule: RuleId,
        design: VideoDesign,
        measurements: FrameMeasurements?,
        thresholds: DesignThresholds,
    ): String? =
        when (rule) {
            RuleId.D10 -> measurements?.let { worstContrast(it) }?.let { "worst ${formatRatio(it)}" }
            RuleId.D11 ->
                design.scenes
                    .mapNotNull { it.captions?.sizePx }
                    .minOrNull()
                    ?.let { "smallest declared caption ${it}px" }
            RuleId.D12 ->
                measurements?.firstFrame()?.let {
                    "frame0 hook visible=${it.hookVisible} alpha=${formatDecimal(it.hookAlpha)}"
                }
            RuleId.D13 ->
                measurements?.let {
                    val longest =
                        findFrozenRuns(it.effectiveLumaSeries(), thresholds)
                            .maxOfOrNull { run -> run.durationMs } ?: 0
                    "longest frozen ${longest}ms, flicker ${findFlickerEvents(it.effectiveLumaSeries(), thresholds).size}"
                }
            RuleId.D02 ->
                design.scenes
                    .maxOfOrNull { it.effectivePalette(design).accents().size }
                    ?.let { "max $it accent(s) per scene" }
            RuleId.D04 ->
                design.scenes
                    .maxOfOrNull { it.containers.maxCardDepth() }
                    ?.let { "max card depth $it" }
            else -> null
        }

    private fun thresholdSummaryFor(
        rule: RuleId,
        thresholds: DesignThresholds,
    ): String? =
        when (rule) {
            RuleId.D02 -> "<= ${thresholds.maxAccentsPerScene} accent"
            RuleId.D04 -> "<= ${thresholds.maxCardDepth} card depth"
            RuleId.D08 -> "<= ${thresholds.maxAuthoredMomentsPerScene} authored moment"
            RuleId.D09 ->
                "<= ${thresholds.maxDisplayPhrasesPerScene} display, " +
                    "<= ${thresholds.maxSupportLinesPerScene} support"
            RuleId.D10 ->
                ">= ${formatRatio(thresholds.contrastNormal)} " +
                    "(large >= ${formatRatio(thresholds.contrastLarge)})"
            RuleId.D11 -> ">= ${thresholds.captionMinPx}px in safe zone"
            RuleId.D12 -> "hook alpha >= ${formatDecimal(thresholds.frame0MinHookAlpha)} at 0ms"
            RuleId.D13 -> "frozen <= ${thresholds.frozenMaxMs}ms, no flicker"
            else -> null
        }
}

/** Pipeline gate policy: how a report maps to a delivery decision. */
public enum class GatePolicy {
    /** Any failure blocks; warnings ship but are declared. */
    STANDARD,

    /** Warnings block too; for accounts that treat advisories as debt. */
    STRICT,

    /** Nothing blocks; the report is advisory only. Never the default. */
    ADVISORY_ONLY,
}

/** The gate verdict for one report. */
public enum class GateDecision { PASS, ADVISORY, FAIL, CANNOT_CHECK }

/** Gate outcome with the reasons a human or a log needs. */
public data class GateResult(
    public val decision: GateDecision,
    public val reasons: List<String>,
    public val exitCode: Int,
) {
    public val mayShip: Boolean
        get() = decision == GateDecision.PASS || decision == GateDecision.ADVISORY
}

/**
 * Decides whether a video may ship given its [DesignReport]. PASS is clean,
 * ADVISORY ships with declared warnings, FAIL blocks delivery, and
 * CANNOT_CHECK blocks because an unchecked video is not a passed video.
 */
public fun evaluateGate(
    report: DesignReport,
    policy: GatePolicy = GatePolicy.STANDARD,
): GateResult {
    if (report.exitCode == 2) {
        return GateResult(
            decision = GateDecision.CANNOT_CHECK,
            reasons = report.problems.ifEmpty { listOf("design could not be checked") },
            exitCode = 2,
        )
    }
    val failures = report.failures
    val warnings = report.warnings
    return when (policy) {
        GatePolicy.ADVISORY_ONLY ->
            GateResult(
                decision =
                    if (failures.isEmpty() && warnings.isEmpty()) {
                        GateDecision.PASS
                    } else {
                        GateDecision.ADVISORY
                    },
                reasons = (failures + warnings).map { "${it.rule.code} ${it.location()}: ${it.detail}" },
                exitCode = 0,
            )
        GatePolicy.STRICT ->
            when {
                failures.isNotEmpty() || warnings.isNotEmpty() ->
                    GateResult(
                        decision = GateDecision.FAIL,
                        reasons = (failures + warnings).map { "${it.rule.code} ${it.location()}: ${it.detail}" },
                        exitCode = 1,
                    )
                else -> GateResult(GateDecision.PASS, listOf("no findings"), 0)
            }
        GatePolicy.STANDARD ->
            when {
                failures.isNotEmpty() ->
                    GateResult(
                        decision = GateDecision.FAIL,
                        reasons = failures.map { "${it.rule.code} ${it.location()}: ${it.detail}" },
                        exitCode = 1,
                    )
                warnings.isNotEmpty() ->
                    GateResult(
                        decision = GateDecision.ADVISORY,
                        reasons = warnings.map { "${it.rule.code} ${it.location()}: ${it.detail}" },
                        exitCode = 0,
                    )
                else -> GateResult(GateDecision.PASS, listOf("no findings"), 0)
            }
    }
}
