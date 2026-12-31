package com.rotalex.videostudio.core.engine.design

/**
 * Finding vocabulary shared by every rule, the waiver engine, the score and
 * both report formats. A rule never prints and never decides the exit code;
 * it emits [Finding]s and the engine aggregates them.
 */

/** Severity ladder for scoring; P0 blocks delivery, P3 is a nit. */
public enum class Severity(
    public val penaltyPoints: Int,
) {
    P0(40),
    P1(15),
    P2(5),
    P3(1),
}

/** Outcome of one finding or of a whole rule after aggregation. */
public enum class FindingStatus { PASS, FAIL, WARN, SKIP, WAIVED }

/**
 * The rule catalog. Ids are stable strings because waivers, recipes and
 * stored scores cite them across versions; never renumber a shipped rule.
 */
public enum class RuleId(
    public val code: String,
    public val title: String,
    public val defaultSeverity: Severity,
    public val measured: Boolean,
) {
    D01("D-01", "One idea per scene, declared with its proof beat", Severity.P0, measured = false),
    D02("D-02", "One accent per scene palette", Severity.P2, measured = false),
    D03("D-03", "No gradient text, no violet-blue gradient background", Severity.P1, measured = false),
    D04("D-04", "No nested cards, no icon tile above title", Severity.P1, measured = false),
    D05("D-05", "No decorative kicker or decorative numbering", Severity.P2, measured = false),
    D06("D-06", "Display typeface with character, declared per account", Severity.P2, measured = false),
    D07("D-07", "Mono type only for code and data", Severity.P2, measured = false),
    D08("D-08", "Exponential ease-out by default, one authored moment", Severity.P1, measured = false),
    D09("D-09", "Type budget: one display phrase, one support line", Severity.P2, measured = false),
    D10("D-10", "Text contrast at least 4.5:1, large display 3:1", Severity.P0, measured = true),
    D11("D-11", "Captions at least 48px inside the safe zone", Severity.P0, measured = true),
    D12("D-12", "Frame 0 complete: hook legible in the first frame", Severity.P0, measured = true),
    D13("D-13", "No frozen frame over 3s, no single-frame flicker", Severity.P1, measured = true),
    D14("D-14", "Background grid only when it measures something", Severity.P2, measured = false),
    ;

    public companion object {
        /** Looks a rule up by its stable code (`D-07`); null for unknown codes. */
        public fun fromCode(code: String): RuleId? = entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) }

        public val DECLARED: List<RuleId> = entries.filter { !it.measured }
        public val MEASURED: List<RuleId> = entries.filter { it.measured }
    }
}

/**
 * One rule violation or advisory. [measured] and [threshold] carry the
 * numbers behind the verdict so reports can show evidence, not just prose.
 * [waivable] is false for meta-findings (reasonless or stale waivers) so a
 * waiver can never waive the waiver system itself.
 */
public data class Finding(
    public val rule: RuleId,
    public val status: FindingStatus,
    public val severity: Severity,
    public val detail: String,
    public val sceneId: String? = null,
    public val elementId: String? = null,
    public val measured: String? = null,
    public val threshold: String? = null,
    public val waivable: Boolean = true,
    public val waiverReason: String? = null,
) {
    init {
        require(status == FindingStatus.FAIL || status == FindingStatus.WARN || status == FindingStatus.WAIVED) {
            "a finding is a failure, a warning or a waived failure, not $status"
        }
        require(detail.isNotBlank()) { "finding detail must not be blank" }
    }

    public val isBlocking: Boolean get() = status == FindingStatus.FAIL
    public val isAdvisory: Boolean get() = status == FindingStatus.WARN

    /** Location label for human reports: `scene/element`, `scene`, or `video`. */
    public fun location(): String =
        when {
            sceneId != null && elementId != null -> "$sceneId/$elementId"
            sceneId != null -> sceneId
            else -> "video"
        }
}

/**
 * Aggregated outcome of one rule across the whole video, in the same shape
 * editorial QA reports use: id, status, measured, threshold, detail.
 */
public data class RuleResult(
    public val rule: RuleId,
    public val status: FindingStatus,
    public val findings: List<Finding>,
    public val measuredSummary: String? = null,
    public val thresholdSummary: String? = null,
) {
    public val activeFindings: List<Finding>
        get() = findings.filter { it.status != FindingStatus.WAIVED }

    public fun detailSummary(): String =
        when (status) {
            FindingStatus.PASS -> "ok"
            FindingStatus.SKIP -> "not checked"
            FindingStatus.WAIVED -> "${findings.size} waived"
            else -> activeFindings.joinToString("; ") { "${it.location()}: ${it.detail}" }
        }
}

/**
 * Every numeric threshold the rules enforce, in one place so an account can
 * tighten (never silently loosen in code) and tests can pin exact values.
 * Defaults come from the design-rules spec.
 */
public data class DesignThresholds(
    public val contrastNormal: Double = 4.5,
    public val contrastLarge: Double = 3.0,
    public val largeTextMinPx: Int = 64,
    public val captionMinPx: Int = 48,
    public val maxCardDepth: Int = 1,
    public val maxAccentsPerScene: Int = 1,
    public val maxDisplayPhrasesPerScene: Int = 1,
    public val maxSupportLinesPerScene: Int = 1,
    public val maxAuthoredMomentsPerScene: Int = 1,
    public val neutralSaturationMax: Double = RgbColor.DEFAULT_NEUTRAL_SATURATION,
    public val frozenMaxMs: Int = 3000,
    public val frozenLumaEpsilon: Double = 0.0015,
    public val flickerLumaDelta: Double = 0.18,
    public val frame0MinHookAlpha: Double = 0.95,
    public val gridScoreAdvisory: Double = 0.65,
    public val displayWordsAdvisory: Int = 9,
    public val supportWordsAdvisory: Int = 16,
) {
    init {
        require(contrastNormal >= contrastLarge) { "normal contrast floor must be >= large floor" }
        require(captionMinPx > 0) { "caption minimum must be positive" }
        require(frozenMaxMs > 0) { "frozen limit must be positive" }
        require(flickerLumaDelta in 0.0..1.0) { "flicker delta is a luma fraction" }
    }

    public companion object {
        public val DEFAULT: DesignThresholds = DesignThresholds()
    }
}

/**
 * Fonts that read as "no decision was made" when they show up as the display
 * face without a reason in DESIGN.md (rule D-06). Body use is fine.
 */
public val DEFAULT_LOOKING_FONTS: Set<String> =
    setOf(
        "inter",
        "roboto",
        "arial",
        "helvetica",
        "open sans",
        "system-ui",
        "sans-serif",
        "default",
    )

/** Normalizes a font family name for comparison: lowercase, trimmed, unquoted. */
public fun normalizeFontName(name: String): String =
    name
        .trim()
        .trim('"', '\'')
        .lowercase()
        .replace(Regex("\\s+"), " ")

/** True when [fontFamily] is a default-looking face per [DEFAULT_LOOKING_FONTS]. */
public fun isDefaultLookingFont(fontFamily: String): Boolean = normalizeFontName(fontFamily) in DEFAULT_LOOKING_FONTS

/**
 * Aggregates findings of one rule into a [RuleResult]. Precedence is
 * FAIL over WARN over WAIVED over PASS; a rule with no findings passes
 * unless [skipped] says it never ran (for example measured rules without
 * snapshots), which reports SKIP so silence is never mistaken for success.
 */
public fun aggregateRule(
    rule: RuleId,
    findings: List<Finding>,
    skipped: Boolean = false,
    measuredSummary: String? = null,
    thresholdSummary: String? = null,
): RuleResult {
    val status =
        when {
            findings.any { it.status == FindingStatus.FAIL } -> FindingStatus.FAIL
            findings.any { it.status == FindingStatus.WARN } -> FindingStatus.WARN
            findings.isNotEmpty() -> FindingStatus.WAIVED
            skipped -> FindingStatus.SKIP
            else -> FindingStatus.PASS
        }
    return RuleResult(
        rule = rule,
        status = status,
        findings = findings,
        measuredSummary = measuredSummary,
        thresholdSummary = thresholdSummary,
    )
}
