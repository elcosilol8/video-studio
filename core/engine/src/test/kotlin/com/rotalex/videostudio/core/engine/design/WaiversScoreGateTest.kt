package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class WaiversScoreGateTest {
    private fun twoAccentDesign(waivers: List<Waiver>): VideoDesign {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        return Fixtures.design(palette = palette, waivers = waivers)
    }

    @Test
    public fun `reasoned waiver covers the finding and records the reason`() {
        val design =
            twoAccentDesign(
                listOf(Waiver("D-02", WaiverScope.Video, "second accent is the data series color")),
            )
        val report = Fixtures.check(design, measurements = null)
        val result = report.resultFor(RuleId.D02)!!
        assertEquals(FindingStatus.WAIVED, result.status)
        assertEquals(
            "second accent is the data series color",
            result.findings.single().waiverReason,
        )
        assertEquals(0, report.exitCode)
        assertEquals(1, report.score!!.waivedCount)
        assertEquals(100, report.score.score)
        assertTrue(report.waiverOutcome!!.staleWaivers.isEmpty())
    }

    @Test
    public fun `waiver without reason fails and covers nothing`() {
        val design = twoAccentDesign(listOf(Waiver("D-02", WaiverScope.Video, reason = "")))
        val report = Fixtures.check(design, measurements = null)
        assertEquals(1, report.exitCode)
        val findings = report.resultFor(RuleId.D02)!!.findings
        assertTrue(findings.any { it.status == FindingStatus.FAIL && !it.waivable })
        assertTrue(findings.any { it.status == FindingStatus.WARN })
        assertTrue(findings.none { it.status == FindingStatus.WAIVED })
    }

    @Test
    public fun `stale waiver fails in ci policy`() {
        val design =
            Fixtures.design(
                waivers = listOf(Waiver("D-02", WaiverScope.Video, "was needed last month")),
            )
        val report = Fixtures.check(design, measurements = null)
        assertEquals(1, report.exitCode)
        assertEquals(1, report.waiverOutcome!!.staleWaivers.size)
        assertTrue(
            report
                .resultFor(RuleId.D02)!!
                .findings
                .any { it.detail.contains("stale waiver") && it.status == FindingStatus.FAIL },
        )
    }

    @Test
    public fun `stale waiver only warns under warn policy`() {
        val design =
            Fixtures.design(
                waivers = listOf(Waiver("D-02", WaiverScope.Video, "was needed last month")),
            )
        val report =
            Fixtures.check(
                design,
                measurements = null,
                config = CheckerConfig(staleWaiverPolicy = StaleWaiverPolicy.WARN),
            )
        assertEquals(0, report.exitCode)
        assertTrue(report.warnings.any { it.detail.contains("stale waiver") })
    }

    @Test
    public fun `stale waiver ignored under ignore policy`() {
        val design =
            Fixtures.design(
                waivers = listOf(Waiver("D-02", WaiverScope.Video, "was needed last month")),
            )
        val report =
            Fixtures.check(
                design,
                measurements = null,
                config = CheckerConfig(staleWaiverPolicy = StaleWaiverPolicy.IGNORE),
            )
        assertEquals(0, report.exitCode)
        assertTrue(report.activeFindings.isEmpty())
        assertEquals(1, report.waiverOutcome!!.staleWaivers.size)
    }

    @Test
    public fun `scene scoped waiver does not cover other scenes`() {
        val palette =
            Palette(
                Fixtures.palette().colors +
                    PaletteColor(
                        "accent-2",
                        RgbColor.parse("#4CC9F0"),
                        ColorRole.ACCENT,
                    ),
            )
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(id = "s1"), Fixtures.scene(id = "s2")),
                palette = palette,
                waivers = listOf(Waiver("D-02", WaiverScope.SceneScope("s1"), "only scene one needs it")),
            )
        val report = Fixtures.check(design, measurements = null)
        val findings = report.resultFor(RuleId.D02)!!.findings
        assertTrue(findings.any { it.sceneId == "s1" && it.status == FindingStatus.WAIVED })
        assertTrue(findings.any { it.sceneId == "s2" && it.status == FindingStatus.WARN })
    }

    @Test
    public fun `element scoped waiver covers one element only`() {
        val monoA =
            TextElement(
                id = "label-a",
                role = TextRole.LABEL,
                text = "A",
                fontFamily = "JetBrains Mono",
                sizePx = 26,
                color = Fixtures.supportInk,
            )
        val monoB = monoA.copy(id = "label-b", text = "B")
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            texts = listOf(monoA, monoB, Fixtures.displayText(), Fixtures.supportText()),
                        ),
                    ),
                waivers =
                    listOf(
                        Waiver("D-07", WaiverScope.ElementScope("s1", "label-a"), "terminal readout is the joke"),
                    ),
            )
        val report = Fixtures.check(design, measurements = null)
        val findings = report.resultFor(RuleId.D07)!!.findings
        assertTrue(findings.any { it.elementId == "label-a" && it.status == FindingStatus.WAIVED })
        assertTrue(findings.any { it.elementId == "label-b" && it.status == FindingStatus.WARN })
    }

    @Test
    public fun `unknown rule waiver fails`() {
        val design =
            Fixtures.design(
                waivers = listOf(Waiver("D-99", WaiverScope.Video, "trust me")),
            )
        val report = Fixtures.check(design, measurements = null)
        assertEquals(1, report.exitCode)
        assertTrue(report.activeFindings.any { it.detail.contains("unknown rule 'D-99'") })
    }

    @Test
    public fun `duplicate waiver warns`() {
        val waiver = Waiver("D-02", WaiverScope.Video, "data series color")
        val report = Fixtures.check(twoAccentDesign(listOf(waiver, waiver)), measurements = null)
        assertTrue(report.warnings.any { it.detail.contains("duplicate waiver") })
    }

    @Test
    public fun `waiver cannot waive waiver meta findings`() {
        val design =
            Fixtures.design(
                waivers =
                    listOf(
                        Waiver("D-02", WaiverScope.Video, reason = ""),
                        Waiver("D-02", WaiverScope.Video, reason = "waiving the reasonless waiver"),
                    ),
            )
        val report = Fixtures.check(design, measurements = null)
        assertEquals(1, report.exitCode)
        assertTrue(
            report
                .resultFor(RuleId.D02)!!
                .findings
                .any { it.status == FindingStatus.FAIL && !it.waivable },
        )
    }

    // Score ----------------------------------------------------------------

    @Test
    public fun `score penalties follow severity weights`() {
        val findings =
            listOf(
                Finding(RuleId.D01, FindingStatus.FAIL, Severity.P0, "x"),
                Finding(RuleId.D03, FindingStatus.FAIL, Severity.P1, "x"),
                Finding(RuleId.D02, FindingStatus.WARN, Severity.P2, "x"),
                Finding(RuleId.D05, FindingStatus.WARN, Severity.P3, "x"),
                Finding(RuleId.D07, FindingStatus.WAIVED, Severity.P2, "x", waiverReason = "ok"),
            )
        val score = computeScore(findings, rulesChecked = 14, rulesSkipped = 0)
        assertEquals(100 - 40 - 15 - 5 - 1, score.score)
        assertEquals(1, score.p0)
        assertEquals(1, score.p1)
        assertEquals(1, score.p2)
        assertEquals(1, score.p3)
        assertEquals(1, score.waivedCount)
        assertEquals(ScoreGrade.F, score.grade) // 39 points; the P0 cap never raises a grade
    }

    @Test
    public fun `grade bands and p0 cap`() {
        assertEquals(ScoreGrade.A, gradeFor(100, 0))
        assertEquals(ScoreGrade.A, gradeFor(95, 0))
        assertEquals(ScoreGrade.B, gradeFor(94, 0))
        assertEquals(ScoreGrade.B, gradeFor(85, 0))
        assertEquals(ScoreGrade.C, gradeFor(70, 0))
        assertEquals(ScoreGrade.D, gradeFor(50, 0))
        assertEquals(ScoreGrade.F, gradeFor(49, 0))
        assertEquals(ScoreGrade.D, gradeFor(96, p0Count = 1))
    }

    @Test
    public fun `score floors at zero`() {
        val findings = List(5) { Finding(RuleId.D01, FindingStatus.FAIL, Severity.P0, "x") }
        assertEquals(0, computeScore(findings, 14, 0).score)
    }

    @Test
    public fun `score delta requires same scoring version`() {
        val before = computeScore(emptyList(), 14, 0)
        val after =
            computeScore(
                listOf(Finding(RuleId.D02, FindingStatus.WARN, Severity.P2, "x")),
                14,
                0,
            )
        assertEquals(-5, scoreDelta(before, after))
        assertNull(scoreDelta(before, after.copy(scoringVersion = 99)))
    }

    @Test
    public fun `findings by scene ranks worst scene first`() {
        val findings =
            listOf(
                Finding(RuleId.D01, FindingStatus.FAIL, Severity.P0, "x", sceneId = "s2"),
                Finding(RuleId.D03, FindingStatus.FAIL, Severity.P1, "x", sceneId = "s2"),
                Finding(RuleId.D02, FindingStatus.WARN, Severity.P2, "x", sceneId = "s1"),
                Finding(RuleId.D07, FindingStatus.WAIVED, Severity.P2, "x", sceneId = "s1"),
            )
        val byScene = findingsByScene(findings)
        assertEquals(listOf("s2", "s1"), byScene.keys.toList())
        assertEquals(2, byScene["s2"])
    }

    // Gate and engine ------------------------------------------------------

    @Test
    public fun `gate passes clean design`() {
        val gate = evaluateGate(Fixtures.check())
        assertEquals(GateDecision.PASS, gate.decision)
        assertTrue(gate.mayShip)
        assertEquals(0, gate.exitCode)
    }

    @Test
    public fun `gate ships advisories but declares them`() {
        val report = Fixtures.check(twoAccentDesign(emptyList()), measurements = null)
        val gate = evaluateGate(report)
        assertEquals(GateDecision.ADVISORY, gate.decision)
        assertTrue(gate.mayShip)
        assertEquals(0, gate.exitCode)
        assertTrue(gate.reasons.single().contains("D-02"))
    }

    @Test
    public fun `gate strict policy blocks advisories`() {
        val report = Fixtures.check(twoAccentDesign(emptyList()), measurements = null)
        val gate = evaluateGate(report, GatePolicy.STRICT)
        assertEquals(GateDecision.FAIL, gate.decision)
        assertFalse(gate.mayShip)
        assertEquals(1, gate.exitCode)
    }

    @Test
    public fun `gate blocks failures under standard policy`() {
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(idea = null)))
        val gate = evaluateGate(Fixtures.check(design, measurements = null))
        assertEquals(GateDecision.FAIL, gate.decision)
        assertEquals(1, gate.exitCode)
    }

    @Test
    public fun `gate advisory only never blocks but reports`() {
        val design = Fixtures.design(scenes = listOf(Fixtures.scene(idea = null)))
        val gate = evaluateGate(Fixtures.check(design, measurements = null), GatePolicy.ADVISORY_ONLY)
        assertEquals(GateDecision.ADVISORY, gate.decision)
        assertTrue(gate.mayShip)
        assertTrue(gate.reasons.isNotEmpty())
    }

    @Test
    public fun `uncheckable design exits 2 and gate cannot check`() {
        val design = Fixtures.design(scenes = emptyList())
        val report = Fixtures.check(design, measurements = null)
        assertEquals(2, report.exitCode)
        assertNull(report.score)
        assertTrue(report.problems.any { it.contains("no scenes") })
        val gate = evaluateGate(report)
        assertEquals(GateDecision.CANNOT_CHECK, gate.decision)
        assertFalse(gate.mayShip)
        assertEquals(2, gate.exitCode)
    }

    @Test
    public fun `duplicate scene ids are structural problems`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(id = "s1"), Fixtures.scene(id = "s1")),
            )
        val report = Fixtures.check(design, measurements = null)
        assertEquals(2, report.exitCode)
        assertTrue(report.problems.any { it.contains("duplicate scene ids") })
    }

    @Test
    public fun `required measurements missing exits 2`() {
        val report =
            Fixtures.check(
                measurements = null,
                config = CheckerConfig(requireMeasurements = true),
            )
        assertEquals(2, report.exitCode)
        assertTrue(report.problems.any { it.contains("measurements are required") })
    }

    @Test
    public fun `strict warnings turn advisories into exit 1`() {
        val report =
            Fixtures.check(
                twoAccentDesign(emptyList()),
                measurements = null,
                config = CheckerConfig(strictWarnings = true),
            )
        assertEquals(1, report.exitCode)
        assertTrue(report.failures.isEmpty())
    }

    @Test
    public fun `checker is deterministic`() {
        val design = twoAccentDesign(emptyList())
        val first = Fixtures.check(design)
        val second = Fixtures.check(design)
        assertEquals(renderJsonReport(first), renderJsonReport(second))
    }
}
