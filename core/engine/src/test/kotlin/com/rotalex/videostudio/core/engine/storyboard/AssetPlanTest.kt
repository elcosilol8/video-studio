package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AssetPlanTest {
    @Test
    fun `cast is tagged from speakers and mentions`() {
        val plan = AssetPlanner.plan(Fixtures.sampleScript())
        val scene1 = plan.sheets.first { it.sceneNumber == 1 }
        assertTrue("ANA" in scene1.cast)
        val scene2 = plan.sheets.first { it.sceneNumber == 2 }
        assertTrue("LUIS" in scene2.cast)
        assertTrue("ANA" in scene2.cast)
    }

    @Test
    fun `props are extracted from action text`() {
        val plan = AssetPlanner.plan(Fixtures.sampleScript())
        val props = plan.inventory(BreakdownCategory.PROP)
        assertTrue("caja" in props, props.toString())
        assertTrue("libreta" in props, props.toString())
        val matrix = plan.matrix(BreakdownCategory.PROP)
        assertEquals(listOf(1, 2), matrix["caja"])
    }

    @Test
    fun `declared props and wardrobe merge as explicit`() {
        val data =
            ContinuityData(
                props = listOf(Prop("libreta roja", introducedInScene = 2)),
                appearances =
                    listOf(
                        AppearanceState("ANA", 1, "pijama"),
                        AppearanceState("ANA", 3, "abrigo"),
                    ),
            )
        val plan = AssetPlanner.plan(Fixtures.sampleScript(), data = data)
        val declared =
            plan.elements.filter {
                it.explicit && it.category == BreakdownCategory.PROP
            }
        assertTrue(declared.isNotEmpty())
        val wardrobe = plan.inventory(BreakdownCategory.WARDROBE)
        assertTrue("pijama" in wardrobe)
        assertTrue("abrigo" in wardrobe)
    }

    @Test
    fun `whole word matching avoids substrings`() {
        assertTrue(AssetPlanner.containsWord("La caja roja", "caja"))
        assertTrue(!AssetPlanner.containsWord("Encaja perfecto", "caja"))
        assertTrue(AssetPlanner.containsWord("suena el timbre", "timbre"))
    }

    @Test
    fun `sheets csv and matrix markdown`() {
        val script = Fixtures.sampleScript()
        val plan = AssetPlanner.plan(script)
        val csv = AssetPlanner.sheetsCsv(plan)
        val rows = Csv.parse(csv)
        assertEquals(plan.elements.size + 1, rows.size)
        assertEquals("scene", rows[0][0])
        val md =
            AssetPlanner.matrixMarkdown(
                plan,
                BreakdownCategory.CAST,
                listOf(1, 2, 3),
            )
        assertTrue(md.contains("ANA"))
        assertTrue(md.contains("●"))
    }

    @Test
    fun `single use elements and asset counts`() {
        val plan = AssetPlanner.plan(Fixtures.sampleScript())
        val counts = AssetPlanner.assetCounts(plan)
        assertTrue((counts[BreakdownCategory.CAST] ?: 0) >= 3)
        val single = plan.singleUseElements()
        assertTrue(single.none { it.category == BreakdownCategory.CAST })
    }

    @Test
    fun `scene without cast is noted`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            location = "CALLE",
                            kind = SceneHeadingKind.EXT,
                            elements =
                                listOf(
                                    Fixtures.action("La calle vacía al amanecer."),
                                ),
                        ),
                    ),
            )
        val plan = AssetPlanner.plan(script)
        val findings = AssetPlanner.planFindings(plan, script)
        assertTrue(findings.any { it.code == "scene-without-cast" })
    }

    @Test
    fun `explicit elements are included`() {
        val explicit =
            listOf(
                TaggedElement(
                    BreakdownCategory.VFX,
                    "partículas doradas",
                    3,
                    "manual",
                    explicit = true,
                ),
            )
        val plan =
            AssetPlanner.plan(
                Fixtures.sampleScript(),
                explicit = explicit,
            )
        assertTrue(
            "partículas doradas" in plan.inventory(BreakdownCategory.VFX),
        )
    }
}
