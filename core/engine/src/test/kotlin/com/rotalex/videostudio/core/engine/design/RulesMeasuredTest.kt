package com.rotalex.videostudio.core.engine.design

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class RulesMeasuredTest {
    private fun findings(
        rule: RuleId,
        design: VideoDesign = Fixtures.design(),
        measurements: FrameMeasurements? = Fixtures.measurements(),
    ): List<Finding> = Fixtures.findingsFor(rule, design, measurements = measurements)

    @Test
    public fun `clean measurements pass every measured rule`() {
        val report = Fixtures.check()
        for (rule in RuleId.MEASURED) {
            val result = report.resultFor(rule)!!
            assertEquals(FindingStatus.PASS, result.status, "${rule.code}: ${result.detailSummary()}")
        }
        assertEquals(0, report.exitCode)
        assertEquals(100, report.score!!.score)
        assertEquals(ScoreGrade.A, report.score.grade)
    }

    @Test
    public fun `without measurements d10 and d13 skip instead of passing`() {
        val report = Fixtures.check(measurements = null)
        assertEquals(FindingStatus.SKIP, report.resultFor(RuleId.D10)!!.status)
        assertEquals(FindingStatus.SKIP, report.resultFor(RuleId.D13)!!.status)
        assertEquals(2, report.score!!.rulesSkipped)
        assertEquals(12, report.score.rulesChecked)
    }

    // D-10 -----------------------------------------------------------------

    @Test
    public fun `d10 low contrast support text fails with measured ratio`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            textRegions =
                                listOf(
                                    TextRegionSample(
                                        elementId = "support",
                                        sceneId = "s1",
                                        foreground = RgbColor.parse("#5A6B8C"),
                                        background = Fixtures.background,
                                        sizePx = 40,
                                    ),
                                ),
                            hookVisible = true,
                            hookContrast = 12.0,
                        ),
                    ),
            )
        val findings = findings(RuleId.D10, measurements = measurements)
        assertEquals(1, findings.size)
        assertEquals(FindingStatus.FAIL, findings.single().status)
        assertEquals(Severity.P0, findings.single().severity)
        assertTrue(findings.single().measured!!.endsWith(":1"))
        assertEquals(">= 4.50:1", findings.single().threshold)
    }

    @Test
    public fun `d10 large display text uses the 3 to 1 floor`() {
        // #5A6B8C on the navy ground measures about 3.49:1, between the two floors.
        val foreground = RgbColor.parse("#5A6B8C")
        val ratio = foreground.contrastRatio(Fixtures.background)
        assertTrue(ratio in 3.0..4.5, "fixture ratio was $ratio")
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            textRegions =
                                listOf(
                                    TextRegionSample("title", "s1", foreground, Fixtures.background, sizePx = 100, bold = true),
                                ),
                            hookVisible = true,
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D10, measurements = measurements).isEmpty())

        val smallMeasurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            textRegions =
                                listOf(
                                    TextRegionSample("support", "s1", foreground, Fixtures.background, sizePx = 40),
                                ),
                            hookVisible = true,
                        ),
                    ),
            )
        assertEquals(1, findings(RuleId.D10, measurements = smallMeasurements).size)
    }

    @Test
    public fun `d10 keeps only the worst sample per element`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            textRegions =
                                listOf(
                                    TextRegionSample("support", "s1", RgbColor.WHITE, Fixtures.background, sizePx = 40),
                                ),
                            hookVisible = true,
                        ),
                        FrameSnapshot(
                            timeMs = 2000,
                            sceneId = "s1",
                            meanLuma = 0.4,
                            textRegions =
                                listOf(
                                    TextRegionSample(
                                        "support",
                                        "s1",
                                        RgbColor.parse("#5A6B8C"),
                                        Fixtures.background,
                                        sizePx = 40,
                                    ),
                                ),
                        ),
                    ),
            )
        val findings = findings(RuleId.D10, measurements = measurements)
        assertEquals(1, findings.size)
    }

    // D-11 -----------------------------------------------------------------

    @Test
    public fun `d11 declared caption below 48px fails`() {
        val design =
            Fixtures.design(
                scenes = listOf(Fixtures.scene(captions = Fixtures.captions(sizePx = 36))),
            )
        val findings = findings(RuleId.D11, design, measurements = null)
        assertTrue(findings.any { it.status == FindingStatus.FAIL && it.measured == "36px" })
    }

    @Test
    public fun `d11 caption band in bottom chrome fails`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(captions = Fixtures.captions(band = Rect(80, 1560, 920, 180))),
                    ),
            )
        val findings = findings(RuleId.D11, design, measurements = null)
        assertTrue(findings.any { it.detail.contains("safe zone") })
    }

    @Test
    public fun `d11 caption band in top chrome fails`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(captions = Fixtures.captions(band = Rect(80, 60, 920, 180))),
                    ),
            )
        assertTrue(findings(RuleId.D11, design, measurements = null).isNotEmpty())
    }

    @Test
    public fun `d11 measured caption drift fails even when declared clean`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            hookVisible = true,
                            captionBand = Rect(80, 1600, 920, 180),
                            captionSizePx = 40,
                        ),
                    ),
            )
        val findings = findings(RuleId.D11, measurements = measurements)
        assertEquals(2, findings.count { it.status == FindingStatus.FAIL })
    }

    @Test
    public fun `d11 three caption lines warn`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(captions = Fixtures.captions().copy(maxLines = 3)),
                    ),
            )
        assertTrue(
            findings(RuleId.D11, design, measurements = null)
                .any { it.status == FindingStatus.WARN },
        )
    }

    @Test
    public fun `d11 account caption override tightens the floor`() {
        val context =
            parseAccountContext(
                accountId = "hazlo-ahora",
                productMarkdown = null,
                designMarkdown = "caption-min-px: 56",
            )
        val report = Fixtures.check(context = context, measurements = null)
        val findings = report.resultFor(RuleId.D11)!!.findings
        assertTrue(findings.any { it.measured == "52px" && it.threshold == ">= 56px" })
    }

    // D-12 -----------------------------------------------------------------

    @Test
    public fun `d12 invisible hook in frame zero fails`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(timeMs = 0, sceneId = "s1", meanLuma = 0.05, hookVisible = false),
                    ),
            )
        assertTrue(
            findings(RuleId.D12, measurements = measurements)
                .any { it.status == FindingStatus.FAIL && it.detail.contains("not visible") },
        )
    }

    @Test
    public fun `d12 fade in from empty fails on alpha`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.05,
                            hookVisible = true,
                            hookAlpha = 0.25,
                            hookContrast = 12.0,
                        ),
                    ),
            )
        val findings = findings(RuleId.D12, measurements = measurements)
        assertTrue(findings.any { it.measured == "alpha 0.25" })
    }

    @Test
    public fun `d12 low hook contrast fails`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.05,
                            hookVisible = true,
                            hookAlpha = 1.0,
                            hookContrast = 1.8,
                        ),
                    ),
            )
        assertTrue(
            findings(RuleId.D12, measurements = measurements)
                .any { it.measured == "1.80:1" },
        )
    }

    @Test
    public fun `d12 missing declared hook fails before snapshots`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            hookText = null,
                            texts = listOf(Fixtures.supportText()),
                            containers = ContainerNode(id = "root", kind = ContainerKind.SCENE_ROOT),
                        ),
                    ),
            )
        assertTrue(
            findings(RuleId.D12, design, measurements = null)
                .any { it.status == FindingStatus.FAIL },
        )
    }

    @Test
    public fun `d12 late first snapshot warns frame zero unmeasured`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(timeMs = 500, sceneId = "s1", meanLuma = 0.1, hookVisible = true),
                    ),
            )
        assertTrue(
            findings(RuleId.D12, measurements = measurements)
                .any { it.status == FindingStatus.WARN },
        )
    }

    // D-13 -----------------------------------------------------------------

    @Test
    public fun `d13 frozen stretch over three seconds fails`() {
        val series =
            (0..50).map { step ->
                LumaPoint(timeMs = step * 100, meanLuma = if (step in 10..45) 0.20 else 0.10 + step * 0.002)
            }
        val measurements =
            FrameMeasurements(
                snapshots = listOf(FrameSnapshot(0, "s1", 0.1, hookVisible = true)),
                lumaSeries = series,
            )
        val findings = findings(RuleId.D13, measurements = measurements)
        assertTrue(findings.any { it.detail.contains("frozen") })
    }

    @Test
    public fun `d13 held beat under three seconds passes`() {
        val series =
            (0..40).map { step ->
                LumaPoint(timeMs = step * 100, meanLuma = if (step in 10..35) 0.20 else 0.10 + step * 0.002)
            }
        val measurements =
            FrameMeasurements(
                snapshots = listOf(FrameSnapshot(0, "s1", 0.1, hookVisible = true)),
                lumaSeries = series,
            )
        assertTrue(findings(RuleId.D13, measurements = measurements).isEmpty())
    }

    @Test
    public fun `d13 single frame flicker fails with timestamp`() {
        val series =
            (0..30).map { step ->
                LumaPoint(timeMs = step * 100, meanLuma = if (step == 15) 0.75 else 0.20)
            }
        val measurements =
            FrameMeasurements(
                snapshots = listOf(FrameSnapshot(0, "s1", 0.2, hookVisible = true)),
                lumaSeries = series,
            )
        val findings = findings(RuleId.D13, measurements = measurements)
        assertTrue(findings.any { it.detail.contains("flicker at 1500ms") })
    }

    @Test
    public fun `d13 genuine cut is not flicker`() {
        val series =
            (0..30).map { step ->
                LumaPoint(timeMs = step * 100, meanLuma = if (step < 15) 0.15 else 0.70)
            }
        val events = findFlickerEvents(series)
        assertTrue(events.isEmpty())
    }

    @Test
    public fun `frozen run detection spans timestamps not sample counts`() {
        val sparse =
            listOf(
                LumaPoint(0, 0.20),
                LumaPoint(2000, 0.20),
                LumaPoint(4000, 0.20),
                LumaPoint(4500, 0.60),
            )
        val runs = findFrozenRuns(sparse)
        assertEquals(1, runs.size)
        assertEquals(4000, runs.single().durationMs)
    }

    @Test
    public fun `luma series derives from snapshots when absent`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(0, "s1", 0.10, hookVisible = true),
                        FrameSnapshot(1000, "s1", 0.30),
                        FrameSnapshot(2000, "s1", 0.10),
                    ),
            )
        assertEquals(3, measurements.effectiveLumaSeries().size)
        assertEquals(0, measurements.firstFrame()!!.timeMs)
    }

    // D-14 measured --------------------------------------------------------

    @Test
    public fun `d14 undeclared grid in snapshots warns`() {
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            hookVisible = true,
                            backgroundGridScore = 0.9,
                        ),
                    ),
            )
        assertTrue(
            findings(RuleId.D14, measurements = measurements)
                .any { it.status == FindingStatus.WARN && it.detail.contains("background grid") },
        )
    }

    @Test
    public fun `d14 declared measurement grid tolerates grid score`() {
        val design =
            Fixtures.design(
                scenes =
                    listOf(
                        Fixtures.scene(
                            background =
                                BackgroundSpec(
                                    kind = BackgroundKind.GRID_MEASUREMENT,
                                    gridDeclaredAsMeasurement = true,
                                    gridCellPx = 48,
                                ),
                        ),
                    ),
            )
        val measurements =
            FrameMeasurements(
                snapshots =
                    listOf(
                        FrameSnapshot(
                            timeMs = 0,
                            sceneId = "s1",
                            meanLuma = 0.1,
                            hookVisible = true,
                            backgroundGridScore = 0.9,
                        ),
                    ),
            )
        assertTrue(findings(RuleId.D14, design, measurements).isEmpty())
    }
}
