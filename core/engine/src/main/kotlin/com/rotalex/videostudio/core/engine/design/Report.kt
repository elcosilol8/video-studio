package com.rotalex.videostudio.core.engine.design

/**
 * Report rendering: one human format for terminals and review, one JSON
 * format with the same shape editorial QA emits (id, status, measured,
 * threshold, detail per rule). Both are pure functions of the report.
 */

/** Renders the human report: verdict first, then rules, then evidence. */
public fun renderHumanReport(report: DesignReport): String =
    buildString {
        appendLine("design-check ${report.videoId} (account ${report.accountId})")
        when (report.exitCode) {
            0 -> appendLine("verdict: OK${if (report.warnings.isNotEmpty()) " with advisories" else ""}")
            1 -> appendLine("verdict: FINDINGS (${report.failures.size} fail, ${report.warnings.size} warn)")
            else -> appendLine("verdict: COULD NOT CHECK")
        }
        report.score?.let { appendLine("score: ${it.summaryLine()}") }
        appendLine(
            "context: product=${report.context.productSource ?: "defaults"} " +
                "design=${report.context.designSource ?: "defaults"} " +
                "measurements=${if (report.measurementsUsed) "yes" else "no"}",
        )
        for (note in report.context.usedDefaults) {
            appendLine("  default: $note")
        }
        for (diagnostic in report.context.diagnostics) {
            appendLine("  context ${if (diagnostic.isError) "error" else "note"}: $diagnostic")
        }
        if (report.problems.isNotEmpty()) {
            appendLine()
            appendLine("problems:")
            report.problems.forEach { appendLine("  - $it") }
        }
        appendLine()
        appendLine("rules:")
        for (result in report.ruleResults) {
            val status =
                result.status.name
                    .lowercase()
                    .padEnd(6)
            val measured = result.measuredSummary?.let { " [$it]" } ?: ""
            appendLine("  ${result.rule.code} $status ${result.rule.title}$measured")
        }
        val active = report.activeFindings
        if (active.isNotEmpty()) {
            appendLine()
            appendLine("findings:")
            for (finding in active.sortedWith(compareBy({ it.severity.ordinal }, { it.rule.code }))) {
                appendLine(
                    "  [${finding.severity.name}] ${finding.rule.code} ${finding.location()}: ${finding.detail}",
                )
                val evidence =
                    listOfNotNull(
                        finding.measured?.let { "measured $it" },
                        finding.threshold?.let { "threshold $it" },
                    )
                if (evidence.isNotEmpty()) {
                    appendLine("      ${evidence.joinToString(", ")}")
                }
            }
        }
        val waived = report.findings.filter { it.status == FindingStatus.WAIVED }
        if (waived.isNotEmpty()) {
            appendLine()
            appendLine("waived:")
            for (finding in waived) {
                appendLine(
                    "  ${finding.rule.code} ${finding.location()}: ${finding.detail} " +
                        "(waived: ${finding.waiverReason})",
                )
            }
        }
        val stale = report.waiverOutcome?.staleWaivers.orEmpty()
        if (stale.isNotEmpty()) {
            appendLine()
            appendLine("stale waivers:")
            for (waiver in stale) {
                appendLine(
                    "  ${waiver.ruleId} at ${waiverScopeLabel(waiver.scope)}: \"${waiver.reason}\" covers nothing",
                )
            }
        }
        val byScene = findingsByScene(report.findings)
        if (byScene.size > 1) {
            appendLine()
            appendLine("findings by scene: " + byScene.entries.joinToString(", ") { "${it.key}=${it.value}" })
        }
    }.trimEnd()

/** Builds the JSON value for a report; see [renderJsonReport]. */
public fun reportToJson(report: DesignReport): JsonValue.Obj =
    jsonObject(
        "video" to report.videoId.json(),
        "account" to report.accountId.json(),
        "exitCode" to report.exitCode.json(),
        "measurementsUsed" to report.measurementsUsed.json(),
        "context" to
            jsonObject(
                "productSource" to report.context.productSource?.json(),
                "designSource" to report.context.designSource?.json(),
                "usedDefaults" to jsonArray(report.context.usedDefaults.map { it.json() }),
                "diagnostics" to
                    jsonArray(
                        report.context.diagnostics.map { diagnostic ->
                            jsonObject(
                                "source" to diagnostic.source.json(),
                                "line" to diagnostic.line.json(),
                                "message" to diagnostic.message.json(),
                                "error" to diagnostic.isError.json(),
                            )
                        },
                    ),
            ),
        "problems" to jsonArray(report.problems.map { it.json() }),
        "score" to
            report.score?.let { score ->
                jsonObject(
                    "score" to score.score.json(),
                    "grade" to score.grade.name.json(),
                    "p0" to score.p0.json(),
                    "p1" to score.p1.json(),
                    "p2" to score.p2.json(),
                    "p3" to score.p3.json(),
                    "waived" to score.waivedCount.json(),
                    "rulesChecked" to score.rulesChecked.json(),
                    "rulesSkipped" to score.rulesSkipped.json(),
                    "scoringVersion" to score.scoringVersion.json(),
                )
            },
        "rules" to
            jsonArray(
                report.ruleResults.map { result ->
                    jsonObject(
                        "id" to result.rule.code.json(),
                        "title" to result.rule.title.json(),
                        "status" to
                            result.status.name
                                .lowercase()
                                .json(),
                        "measured" to result.measuredSummary?.json(),
                        "threshold" to result.thresholdSummary?.json(),
                        "detail" to result.detailSummary().json(),
                    )
                },
            ),
        "findings" to jsonArray(report.findings.map { findingToJson(it) }),
        "waivers" to
            report.waiverOutcome?.let { outcome ->
                jsonObject(
                    "applied" to
                        jsonArray(
                            outcome.applied.map { applied ->
                                jsonObject(
                                    "rule" to applied.waiver.ruleId.json(),
                                    "scope" to waiverScopeLabel(applied.waiver.scope).json(),
                                    "reason" to applied.waiver.reason.json(),
                                    "covered" to applied.coveredFindings.size.json(),
                                    "stale" to applied.isStale.json(),
                                )
                            },
                        ),
                    "stale" to
                        jsonArray(
                            outcome.staleWaivers.map { waiver ->
                                jsonObject(
                                    "rule" to waiver.ruleId.json(),
                                    "scope" to waiverScopeLabel(waiver.scope).json(),
                                    "reason" to waiver.reason.json(),
                                )
                            },
                        ),
                )
            },
    )

/** JSON for one finding, shared by the report and the gate log format. */
public fun findingToJson(finding: Finding): JsonValue.Obj =
    jsonObject(
        "rule" to finding.rule.code.json(),
        "status" to
            finding.status.name
                .lowercase()
                .json(),
        "severity" to finding.severity.name.json(),
        "scene" to finding.sceneId?.json(),
        "element" to finding.elementId?.json(),
        "measured" to finding.measured?.json(),
        "threshold" to finding.threshold?.json(),
        "detail" to finding.detail.json(),
        "waiverReason" to finding.waiverReason?.json(),
    )

/** Renders the JSON report; pretty by default, compact for log lines. */
public fun renderJsonReport(
    report: DesignReport,
    pretty: Boolean = true,
): String = writeJson(reportToJson(report), pretty)

/** JSON for a gate result, for pipeline logs. */
public fun gateToJson(
    result: GateResult,
    policy: GatePolicy,
): JsonValue.Obj =
    jsonObject(
        "decision" to
            result.decision.name
                .lowercase()
                .json(),
        "policy" to policy.name.lowercase().json(),
        "mayShip" to result.mayShip.json(),
        "exitCode" to result.exitCode.json(),
        "reasons" to jsonArray(result.reasons.map { it.json() }),
    )

/** One-line gate summary for terminal output. */
public fun renderGateLine(result: GateResult): String =
    "gate: ${result.decision.name.lowercase()} (${result.reasons.size} reason(s))" +
        if (result.reasons.isNotEmpty() && result.decision != GateDecision.PASS) {
            "\n" + result.reasons.joinToString("\n") { "  - $it" }
        } else {
            ""
        }
