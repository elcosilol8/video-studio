package com.rotalex.videostudio.core.engine.design

/**
 * Waiver engine. A waiver silences one rule at one scope, but only with a
 * recorded reason, and only while it still covers a real finding. A waiver
 * that covers nothing is stale and fails, so nobody can switch a rule off
 * in silence and leave the switch buried in the recipe.
 */

/** How stale waivers are treated; CI fails them, authoring only warns. */
public enum class StaleWaiverPolicy { FAIL, WARN, IGNORE }

/** One waiver and the findings it covered during a run. */
public data class AppliedWaiver(
    public val waiver: Waiver,
    public val coveredFindings: List<Finding>,
) {
    public val isStale: Boolean get() = coveredFindings.isEmpty()
}

/**
 * Outcome of applying a design's waivers to raw findings: the findings with
 * covered ones marked WAIVED, plus meta-findings for reasonless, unknown,
 * duplicate and stale waivers. Meta-findings are never waivable.
 */
public data class WaiverOutcome(
    public val findings: List<Finding>,
    public val applied: List<AppliedWaiver>,
    public val metaFindings: List<Finding>,
) {
    public val staleWaivers: List<Waiver>
        get() = applied.filter { it.isStale }.map { it.waiver }

    public val activeWaivers: List<Waiver>
        get() = applied.filter { !it.isStale }.map { it.waiver }
}

/** True when [waiver]'s scope covers [finding]'s location. */
public fun waiverCovers(
    waiver: Waiver,
    finding: Finding,
): Boolean {
    if (!finding.waivable) return false
    val rule = RuleId.fromCode(waiver.ruleId) ?: return false
    if (rule != finding.rule) return false
    return when (val scope = waiver.scope) {
        WaiverScope.Video -> true
        is WaiverScope.SceneScope -> finding.sceneId == scope.sceneId
        is WaiverScope.ElementScope ->
            finding.sceneId == scope.sceneId && finding.elementId == scope.elementId
    }
}

/** Human label for a waiver scope, used in reports and stale messages. */
public fun waiverScopeLabel(scope: WaiverScope): String =
    when (scope) {
        WaiverScope.Video -> "video"
        is WaiverScope.SceneScope -> "scene ${scope.sceneId}"
        is WaiverScope.ElementScope -> "${scope.sceneId}/${scope.elementId}"
    }

/**
 * Applies [waivers] to [findings]. Rules of the engine, in order:
 * unknown rule codes fail; a waiver without a reason fails and covers
 * nothing; exact duplicates warn; a reasoned waiver marks every covered
 * finding WAIVED and records the reason on it; a reasoned waiver covering
 * nothing is stale per [stalePolicy].
 */
public fun applyWaivers(
    findings: List<Finding>,
    waivers: List<Waiver>,
    stalePolicy: StaleWaiverPolicy = StaleWaiverPolicy.FAIL,
): WaiverOutcome {
    val meta = mutableListOf<Finding>()
    val seen = mutableSetOf<Waiver>()
    val usable = mutableListOf<Waiver>()
    for (waiver in waivers) {
        val rule = RuleId.fromCode(waiver.ruleId)
        when {
            rule == null ->
                meta +=
                    Finding(
                        rule = RuleId.D01,
                        status = FindingStatus.FAIL,
                        severity = Severity.P1,
                        detail =
                            "waiver cites unknown rule '${waiver.ruleId}' at ${waiverScopeLabel(waiver.scope)}; " +
                                "known rules are ${RuleId.entries.joinToString(", ") { it.code }}",
                        measured = waiver.ruleId,
                        threshold = "known rule code",
                        waivable = false,
                    )
            !waiver.hasReason ->
                meta +=
                    Finding(
                        rule = rule,
                        status = FindingStatus.FAIL,
                        severity = Severity.P0,
                        sceneId =
                            (waiver.scope as? WaiverScope.SceneScope)?.sceneId
                                ?: (waiver.scope as? WaiverScope.ElementScope)?.sceneId,
                        elementId = (waiver.scope as? WaiverScope.ElementScope)?.elementId,
                        detail =
                            "waiver for ${rule.code} at ${waiverScopeLabel(waiver.scope)} has no reason; " +
                                "a waiver without a reason is just a switched-off rule",
                        measured = "empty reason",
                        threshold = "recorded reason",
                        waivable = false,
                    )
            waiver in seen ->
                meta +=
                    Finding(
                        rule = rule,
                        status = FindingStatus.WARN,
                        severity = Severity.P3,
                        detail = "duplicate waiver for ${rule.code} at ${waiverScopeLabel(waiver.scope)}",
                        measured = "duplicate",
                        threshold = "one waiver per rule and scope",
                        waivable = false,
                    )
            else -> {
                seen += waiver
                usable += waiver
            }
        }
    }

    val coveredByWaiver = linkedMapOf<Waiver, MutableList<Finding>>()
    usable.forEach { coveredByWaiver[it] = mutableListOf() }
    val resultFindings =
        findings.map { finding ->
            val covering = usable.firstOrNull { waiverCovers(it, finding) }
            if (covering == null) {
                finding
            } else {
                coveredByWaiver.getValue(covering) += finding
                finding.copy(status = FindingStatus.WAIVED, waiverReason = covering.reason)
            }
        }

    val applied =
        usable.map { waiver ->
            AppliedWaiver(waiver = waiver, coveredFindings = coveredByWaiver.getValue(waiver).toList())
        }
    for (entry in applied.filter { it.isStale }) {
        val rule = RuleId.fromCode(entry.waiver.ruleId) ?: continue
        when (stalePolicy) {
            StaleWaiverPolicy.IGNORE -> Unit
            StaleWaiverPolicy.WARN, StaleWaiverPolicy.FAIL ->
                meta +=
                    Finding(
                        rule = rule,
                        status =
                            if (stalePolicy == StaleWaiverPolicy.FAIL) {
                                FindingStatus.FAIL
                            } else {
                                FindingStatus.WARN
                            },
                        severity = if (stalePolicy == StaleWaiverPolicy.FAIL) Severity.P1 else Severity.P2,
                        sceneId =
                            (entry.waiver.scope as? WaiverScope.SceneScope)?.sceneId
                                ?: (entry.waiver.scope as? WaiverScope.ElementScope)?.sceneId,
                        elementId = (entry.waiver.scope as? WaiverScope.ElementScope)?.elementId,
                        detail =
                            "stale waiver for ${rule.code} at ${waiverScopeLabel(entry.waiver.scope)} " +
                                "(\"${entry.waiver.reason}\") covers no finding; remove it so the rule guards again",
                        measured = "0 findings covered",
                        threshold = ">= 1 finding covered",
                        waivable = false,
                    )
        }
    }

    return WaiverOutcome(
        findings = resultFindings,
        applied = applied,
        metaFindings = meta,
    )
}
