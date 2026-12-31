package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContinuityGraphTest {
    @Test
    fun `unintroduced speaker is flagged narrator is not`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements =
                                listOf(
                                    Fixtures.dialogue("MARA", "Hola, soy nueva aquí."),
                                    Fixtures.dialogue("NARRADOR", "Ella llegó ayer."),
                                ),
                        ),
                    ),
            )
        val findings = ContinuityChecker.checkCharacterIntroductions(script)
        assertEquals(1, findings.size)
        assertEquals("unintroduced-speaker", findings[0].code)
        assertTrue(findings[0].message.contains("MARA"))
    }

    @Test
    fun `introduced in action text passes`() {
        val script = Fixtures.sampleScript()
        val findings = ContinuityChecker.checkCharacterIntroductions(script)
        // ANA and LUIS are named in action before speaking; NARRADOR exempt.
        assertTrue(findings.isEmpty(), findings.toString())
    }

    @Test
    fun `similar names suggest a typo`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements =
                                listOf(
                                    Fixtures.action("MARIANA entra."),
                                    Fixtures.dialogue("MARIANA", "Hola."),
                                    Fixtures.dialogue("MARINA", "Hola también."),
                                ),
                        ),
                    ),
            )
        val findings = ContinuityChecker.checkSimilarNames(script)
        assertEquals(1, findings.size)
        assertEquals("similar-character-names", findings[0].code)
    }

    @Test
    fun `edit distance basics`() {
        assertEquals(0, ContinuityChecker.editDistance("ana", "ana"))
        assertEquals(1, ContinuityChecker.editDistance("mariana", "marina"))
        assertEquals(3, ContinuityChecker.editDistance("", "abc"))
        assertEquals(3, ContinuityChecker.editDistance("kitten", "sitting"))
    }

    @Test
    fun `prop used before introduction is an error`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements =
                                listOf(
                                    Fixtures.action("ANA guarda la libreta roja."),
                                ),
                        ),
                        Fixtures.scene(
                            2,
                            elements =
                                listOf(
                                    Fixtures.action("ANA muestra la libreta roja."),
                                ),
                        ),
                    ),
            )
        val data =
            ContinuityData(
                props = listOf(Prop("libreta roja", introducedInScene = 2)),
            )
        val findings = ContinuityChecker.checkProps(script, data)
        assertTrue(
            findings.any {
                it.code == "prop-before-introduction" &&
                    it.severity == Severity.ERROR
            },
        )
    }

    @Test
    fun `prop never mentioned is flagged`() {
        val script = Fixtures.sampleScript()
        val data =
            ContinuityData(
                props = listOf(Prop("telescopio", introducedInScene = 1)),
            )
        val findings = ContinuityChecker.checkProps(script, data)
        assertTrue(findings.any { it.code == "prop-never-mentioned" })
    }

    @Test
    fun `wardrobe change needs justification`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(1, location = "COCINA"),
                        Fixtures.scene(2, location = "COCINA"),
                        Fixtures.scene(
                            3,
                            location = "CALLE",
                            kind = SceneHeadingKind.EXT,
                            time = TimeOfDay.NIGHT,
                        ),
                    ),
            )
        val unjustified =
            ContinuityData(
                appearances =
                    listOf(
                        AppearanceState("ANA", 1, "pijama"),
                        AppearanceState("ANA", 2, "vestido de gala"),
                    ),
            )
        assertTrue(
            ContinuityChecker
                .checkWardrobe(script, unjustified)
                .any { it.code == "unjustified-wardrobe-change" },
        )
        val justified =
            ContinuityData(
                appearances =
                    listOf(
                        AppearanceState("ANA", 1, "pijama"),
                        AppearanceState("ANA", 3, "abrigo"),
                    ),
            )
        assertTrue(
            ContinuityChecker
                .checkWardrobe(script, justified)
                .none { it.code == "unjustified-wardrobe-change" },
        )
        assertEquals(
            "pijama",
            ContinuityChecker.wardrobeAt(justified, "ANA", 2),
        )
        assertEquals(
            "abrigo",
            ContinuityChecker.wardrobeAt(justified, "ana", 3),
        )
    }

    @Test
    fun `continuous scene with new location is flagged`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(1, location = "COCINA"),
                        Fixtures.scene(
                            2,
                            location = "OFICINA",
                            time = TimeOfDay.CONTINUOUS,
                        ),
                    ),
            )
        val findings = ContinuityChecker.checkTimeAndLocation(script)
        assertTrue(
            findings.any { it.code == "continuous-location-change" },
        )
    }

    @Test
    fun `screen direction flip without neutral shot is flagged`() {
        val shots =
            listOf(
                Fixtures.shot(
                    id = "sc001-s01",
                    index = 1,
                    direction = ScreenDirection.LEFT_TO_RIGHT,
                ),
                Fixtures.shot(
                    id = "sc001-s02",
                    index = 2,
                    direction = ScreenDirection.RIGHT_TO_LEFT,
                ),
            )
        val findings = ContinuityChecker.checkScreenDirection(shots)
        assertEquals(1, findings.size)
        assertEquals("screen-direction-flip", findings[0].code)

        val withNeutral =
            listOf(
                shots[0],
                Fixtures.shot(
                    id = "sc001-s02",
                    index = 2,
                    direction = ScreenDirection.TOWARD_CAMERA,
                ),
                Fixtures.shot(
                    id = "sc001-s03",
                    index = 3,
                    direction = ScreenDirection.RIGHT_TO_LEFT,
                ),
            )
        assertTrue(
            ContinuityChecker.checkScreenDirection(withNeutral).isEmpty(),
        )
    }

    @Test
    fun `eyeline mismatch in dialogue singles`() {
        val shots =
            listOf(
                Fixtures.shot(
                    id = "sc001-s01",
                    index = 1,
                    subject = "ANA",
                    dialogue = "Hola Luis",
                    direction = ScreenDirection.LEFT_TO_RIGHT,
                    characters = listOf("ANA"),
                ),
                Fixtures.shot(
                    id = "sc001-s02",
                    index = 2,
                    subject = "LUIS",
                    dialogue = "Hola Ana",
                    direction = ScreenDirection.LEFT_TO_RIGHT,
                    characters = listOf("LUIS"),
                ),
            )
        val findings = ContinuityChecker.checkEyelines(shots)
        assertEquals(1, findings.size)
        assertEquals("eyeline-mismatch", findings[0].code)
    }

    @Test
    fun `presence matrix tracks speaking and mentions`() {
        val script = Fixtures.sampleScript()
        val presence = ContinuityChecker.presenceMatrix(script)
        assertTrue(presence["ANA"]!!.containsAll(listOf(1, 2)))
        assertEquals(listOf(2), presence["LUIS"])
        val spans = ContinuityChecker.characterSpans(script)
        assertEquals(1, spans["ANA"]!!.first)
    }

    @Test
    fun `full check report sorts errors first`() {
        val report =
            ContinuityChecker.checkAll(
                Fixtures.sampleScript(),
                Fixtures.sampleShots().shots,
            )
        val severities = report.findings.map { it.severity.ordinal }
        assertEquals(severities.sortedDescending(), severities)
    }

    // ---- Scene graph ----

    @Test
    fun `linear graph validates clean`() {
        val graph = SceneGraph.linear(Fixtures.sampleScript())
        assertTrue(graph.isLinear)
        val report = SceneGraphValidator.validate(graph)
        assertTrue(report.isClean, report.findings.toString())
        assertEquals(
            listOf(1, 2, 3),
            SceneGraphValidator.topologicalOrder(graph),
        )
        assertEquals(
            listOf(1, 2, 3),
            SceneGraphValidator.shortestPath(graph, 1, 3),
        )
        assertNull(SceneGraphValidator.shortestPath(graph, 3, 1))
    }

    @Test
    fun `unreachable and dead end scenes are flagged`() {
        val graph =
            SceneGraph(
                sceneNumbers = listOf(1, 2, 3, 4),
                edges =
                    listOf(
                        SceneEdge(1, 2),
                        SceneEdge(3, 4),
                    ),
                entryScene = 1,
                endingScenes = setOf(2),
            )
        val codes =
            SceneGraphValidator
                .validate(graph)
                .findings
                .map { it.code }
        assertTrue("unreachable-scene" in codes)
        assertTrue("dead-end-scene" in codes)
    }

    @Test
    fun `dependency cycle is an error`() {
        val graph =
            SceneGraph(
                sceneNumbers = listOf(1, 2),
                edges =
                    listOf(
                        SceneEdge(1, 2, EdgeKind.DEPENDENCY, "libreta"),
                        SceneEdge(2, 1, EdgeKind.DEPENDENCY, "caja"),
                        SceneEdge(1, 2, EdgeKind.SEQUENCE),
                    ),
                entryScene = 1,
                endingScenes = setOf(2),
            )
        val report = SceneGraphValidator.validate(graph)
        assertTrue(
            report.errors.any { it.code == "dependency-cycle" },
        )
        assertNull(SceneGraphValidator.topologicalOrder(graph))
    }

    @Test
    fun `branching graph paths and duration range`() {
        val graph =
            SceneGraph(
                sceneNumbers = listOf(1, 2, 3, 4),
                edges =
                    listOf(
                        SceneEdge(1, 2, EdgeKind.CHOICE, "izquierda"),
                        SceneEdge(1, 3, EdgeKind.CHOICE, "derecha"),
                        SceneEdge(2, 4),
                        SceneEdge(3, 4),
                    ),
                entryScene = 1,
                endingScenes = setOf(4),
            )
        assertEquals(listOf(1), graph.branchPoints())
        assertEquals(listOf(4), graph.mergePoints())
        val paths = SceneGraphValidator.allPaths(graph)
        assertEquals(2, paths.size)
        val range =
            SceneGraphValidator.pathDurationRange(
                graph,
                mapOf(1 to 5.0, 2 to 10.0, 3 to 3.0, 4 to 2.0),
            )
        assertNotNull(range)
        assertEquals(10.0, range!!.first, 1e-9)
        assertEquals(17.0, range.second, 1e-9)
        assertTrue(SceneGraphValidator.validate(graph).isClean)
    }

    @Test
    fun `critical path picks the longest chain`() {
        val graph =
            SceneGraph(
                sceneNumbers = listOf(1, 2, 3, 4),
                edges =
                    listOf(
                        SceneEdge(1, 2, EdgeKind.DEPENDENCY),
                        SceneEdge(1, 3, EdgeKind.DEPENDENCY),
                        SceneEdge(2, 4, EdgeKind.DEPENDENCY),
                        SceneEdge(3, 4, EdgeKind.DEPENDENCY),
                    ),
                entryScene = 1,
                endingScenes = setOf(4),
            )
        val critical =
            SceneGraphValidator.criticalPath(
                graph,
                mapOf(1 to 2.0, 2 to 9.0, 3 to 1.0, 4 to 3.0),
            )
        assertNotNull(critical)
        assertEquals(listOf(1, 2, 4), critical!!.first)
        assertEquals(14.0, critical.second, 1e-9)
        assertEquals(
            setOf(1, 2, 3),
            SceneGraphValidator.prerequisites(graph, 4),
        )
    }

    @Test
    fun `single option choice and unknown endpoints`() {
        val graph =
            SceneGraph(
                sceneNumbers = listOf(1, 2),
                edges =
                    listOf(
                        SceneEdge(1, 2, EdgeKind.CHOICE),
                        SceneEdge(2, 99),
                    ),
                entryScene = 1,
                endingScenes = setOf(2),
            )
        val codes =
            SceneGraphValidator
                .validate(graph)
                .findings
                .map { it.code }
        assertTrue("single-option-choice" in codes)
        assertTrue("edge-to-unknown-scene" in codes)
    }

    @Test
    fun `prop dependencies build edges`() {
        val script = Fixtures.sampleScript()
        val data =
            ContinuityData(
                props = listOf(Prop("libreta roja", introducedInScene = 2)),
                propUsage = mapOf("LIBRETA ROJA" to listOf(2, 3)),
            )
        val graph = SceneGraph.withPropDependencies(script, data)
        assertTrue(
            graph.edges.any {
                it.kind == EdgeKind.DEPENDENCY && it.from == 2 && it.to == 3
            },
        )
        val dot = SceneGraphValidator.toDot(graph, "La cocina")
        assertTrue(dot.contains("digraph"))
        assertTrue(dot.contains("sc1 -> sc2"))
    }

    @Test
    fun `graph stats summarize`() {
        val graph = SceneGraph.linear(Fixtures.sampleScript())
        val stats = SceneGraphValidator.stats(graph)
        assertEquals(3, stats.sceneCount)
        assertEquals(2, stats.edgeCount)
        assertEquals(0, stats.unreachableCount)
        assertTrue(stats.isLinear)
    }
}
