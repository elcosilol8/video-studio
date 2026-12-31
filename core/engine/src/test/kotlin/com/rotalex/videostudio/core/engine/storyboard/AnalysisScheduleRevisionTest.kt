package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnalysisScheduleRevisionTest {
    @Test
    fun `analysis aggregates characters and locations`() {
        val analysis = ScriptAnalysisEngine.analyze(Fixtures.sampleScript())
        assertEquals(3, analysis.sceneCount)
        assertEquals(3, analysis.characterCount)
        assertEquals(2, analysis.locationCount)
        assertTrue(analysis.dialogueWords > 0)
        assertTrue(analysis.dialogueRatio in 0.0..1.0)
        assertTrue(analysis.estimatedSeconds > 0)
        val shares = analysis.characters.sumOf { it.shareOfDialogue }
        assertEquals(1.0, shares, 0.01)
        // Sorted by words descending.
        val words = analysis.characters.map { it.words }
        assertEquals(words.sortedDescending(), words)
    }

    @Test
    fun `character stats track scenes and lines`() {
        val stats =
            ScriptAnalysisEngine.characterStats(
                Fixtures.sampleScript(),
            )
        val ana = stats.first { it.name == "ANA" }
        assertEquals(listOf(1, 2), ana.scenes)
        assertEquals(2, ana.lines)
        assertTrue(ana.questions >= 1)
        val luis = stats.first { it.name == "LUIS" }
        assertEquals(listOf(2), luis.scenes)
    }

    @Test
    fun `location stats split day night interior exterior`() {
        val script = Fixtures.sampleScript()
        val timing = NarrationTiming.timeScript(script)
        val locations = ScriptAnalysisEngine.locationStats(script, timing)
        val cocina = locations.first { it.locationKey == "COCINA" }
        assertEquals(listOf(1, 2), cocina.scenes)
        assertEquals(2, cocina.interiorScenes)
        val calle = locations.first { it.locationKey == "CALLE" }
        assertEquals(1, calle.exteriorScenes)
        assertEquals(1, calle.nightScenes) // dusk counts as night-like
    }

    @Test
    fun `readability easier text scores higher`() {
        val easy = "El sol sale. Ana corre. Luis ríe. Todo va bien hoy."
        val hard =
            "La implementación de la arquitectura distribuida " +
                "contempla mecanismos de sincronización extraordinariamente " +
                "complejos que dificultan considerablemente su comprensión."
        val easyScore =
            ScriptAnalysisEngine.readability(
                easy,
                NarrationLanguage.SPANISH,
            )
        val hardScore =
            ScriptAnalysisEngine.readability(
                hard,
                NarrationLanguage.SPANISH,
            )
        assertTrue(easyScore > hardScore, "$easyScore vs $hardScore")
        assertEquals("muy fácil", ScriptAnalysisEngine.readabilityBand(95.0))
        assertEquals(0.0, ScriptAnalysisEngine.readability("", NarrationLanguage.SPANISH))
    }

    @Test
    fun `dialogue concentration single voice is one`() {
        val single =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements =
                                listOf(
                                    Fixtures.dialogue("ANA", "Solo hablo yo aquí."),
                                ),
                        ),
                    ),
            )
        assertEquals(
            1.0,
            ScriptAnalysisEngine.dialogueConcentration(single),
            1e-9,
        )
        val sample =
            ScriptAnalysisEngine.dialogueConcentration(
                Fixtures.sampleScript(),
            )
        assertTrue(sample in 0.0..1.0)
    }

    @Test
    fun `short form findings flag overlong pieces`() {
        val longText =
            (1..30).joinToString(" ") {
                "Esta frase larga se repite para inflar la duración total."
            }
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements = listOf(Fixtures.dialogue("ANA", longText)),
                        ),
                    ),
            )
        val findings =
            ScriptAnalysisEngine.shortFormFindings(
                script,
                targetSeconds = 30.0,
            )
        assertTrue(findings.any { it.code == "over-target-duration" })
    }

    @Test
    fun `word frequency removes stopwords`() {
        val freq =
            ScriptAnalysisEngine.spokenWordFrequency(
                Fixtures.sampleScript(),
            )
        assertTrue(freq.none { it.first == "que" })
        assertTrue(freq.isNotEmpty())
        val counts = freq.map { it.second }
        assertEquals(counts.sortedDescending(), counts)
    }

    @Test
    fun `scene length stats`() {
        val timing = NarrationTiming.timeScript(Fixtures.sampleScript())
        val stats = ScriptAnalysisEngine.sceneLengthStats(timing)
        assertTrue(stats.maxSeconds >= stats.medianSeconds)
        assertTrue(stats.medianSeconds >= stats.minSeconds)
        assertTrue(stats.p90Seconds >= stats.medianSeconds)
    }

    // ---- Schedule ----

    @Test
    fun `production order groups locations`() {
        val shots =
            listOf(
                Fixtures.shot(id = "sc001-s01", index = 1, location = "COCINA"),
                Fixtures.shot(
                    id = "sc002-s01",
                    sceneNumber = 2,
                    index = 1,
                    location = "CALLE",
                ),
                Fixtures.shot(id = "sc001-s02", index = 2, location = "COCINA"),
                Fixtures.shot(
                    id = "sc003-s01",
                    sceneNumber = 3,
                    index = 1,
                    location = "CALLE",
                ),
            )
        val ordered = ProductionScheduler.productionOrder(shots)
        assertEquals(1, ProductionScheduler.locationMoves(ordered))
        assertEquals(3, ProductionScheduler.locationMoves(shots))
        val schedule = ProductionScheduler.schedule(shots)
        assertTrue(schedule.savingRatio >= 0)
        assertTrue(
            schedule.locationMoves <= schedule.scriptOrderLocationMoves,
        )
    }

    @Test
    fun `schedule packs days within capacity`() {
        val shots = Fixtures.sampleShots().shots
        val costs = ScheduleCosts(dayCapacity = 12.0)
        val schedule =
            ProductionScheduler.schedule(
                shots,
                nightScenes =
                    ProductionScheduler.nightScenes(
                        Fixtures.sampleScript(),
                    ),
                costs = costs,
            )
        assertTrue(schedule.dayCount >= 1)
        val scheduledIds = schedule.days.flatMap { it.shotIds }
        assertEquals(shots.map { it.id }.sorted(), scheduledIds.sorted())
        for (day in schedule.days) {
            assertTrue(
                day.setupUnits <= costs.dayCapacity + 0.001 ||
                    day.shotIds.size == 1,
                "day ${day.day}: ${day.setupUnits}",
            )
        }
        assertTrue(
            ProductionScheduler.estimateDays(shots, costs = costs) >= 1,
        )
    }

    @Test
    fun `call sheet csv rows match days`() {
        val shots = Fixtures.sampleShots().shots
        val schedule = ProductionScheduler.schedule(shots)
        val csv = ProductionScheduler.callSheetCsv(schedule, shots)
        val rows = Csv.parse(csv)
        assertEquals(schedule.dayCount + 1, rows.size)
        assertEquals("day", rows[0][0])
    }

    @Test
    fun `setup units count moves and lighting`() {
        val day = Fixtures.shot(id = "sc001-s01", index = 1, location = "A")
        val night =
            Fixtures.shot(
                id = "sc002-s01",
                sceneNumber = 2,
                index = 1,
                location = "A",
            )
        val sameUnits =
            ProductionScheduler.setupUnits(
                listOf(day, night),
                nightScenes = emptySet(),
            )
        val lightingUnits =
            ProductionScheduler.setupUnits(
                listOf(day, night),
                nightScenes = setOf(2),
            )
        assertTrue(lightingUnits > sameUnits)
    }

    // ---- Revision ----

    @Test
    fun `identical drafts diff clean`() {
        val script = Fixtures.sampleScript()
        val diff = ScriptRevision.diff(script, script)
        assertTrue(diff.isIdentical)
        assertEquals(0.0, diff.durationDeltaSeconds, 1e-9)
        assertEquals(3, diff.unchangedScenes.size)
    }

    @Test
    fun `modified dialogue is detected`() {
        val old = Fixtures.sampleScript()
        val changedScene =
            old.scenes[0].copy(
                elements =
                    old.scenes[0].elements.map { element ->
                        if (element.character == "ANA") {
                            element.copy(text = "Un texto completamente distinto.")
                        } else {
                            element
                        }
                    },
            )
        val new =
            old.copy(
                scenes = listOf(changedScene) + old.scenes.drop(1),
            )
        val diff = ScriptRevision.diff(old, new)
        assertFalse(diff.isIdentical)
        assertEquals(1, diff.modifiedScenes.size)
        val sceneDiff = diff.modifiedScenes.first()
        assertTrue(sceneDiff.addedElements.isNotEmpty())
        assertTrue(sceneDiff.removedElements.isNotEmpty())
    }

    @Test
    fun `added and removed scenes are detected`() {
        val old = Fixtures.sampleScript()
        val extra =
            Fixtures.scene(
                4,
                location = "PARQUE",
                kind = SceneHeadingKind.EXT,
                elements = listOf(Fixtures.action("Ana llega al parque.")),
            )
        val new = old.copy(scenes = old.scenes + extra)
        val diff = ScriptRevision.diff(old, new)
        assertEquals(1, diff.addedScenes.size)
        assertEquals(4, diff.addedScenes.first().newNumber)
        val reverse = ScriptRevision.diff(new, old)
        assertEquals(1, reverse.removedScenes.size)
    }

    @Test
    fun `scene similarity is one for identical and lower for changed`() {
        val scene = Fixtures.sampleScript().scenes[0]
        assertEquals(1.0, ScriptRevision.sceneSimilarity(scene, scene), 1e-9)
        val changed =
            scene.copy(
                elements = listOf(Fixtures.action("Otra cosa distinta.")),
            )
        assertTrue(ScriptRevision.sceneSimilarity(scene, changed) < 0.5)
    }

    @Test
    fun `reorder scenes renumbers and keeps all`() {
        val script = Fixtures.sampleScript()
        val reordered = ScriptRevision.reorderScenes(script, listOf(3, 1))
        assertEquals(3, reordered.sceneCount)
        assertEquals(
            "CALLE",
            reordered.scenes[0].heading.location,
        )
        assertEquals(listOf(1, 2, 3), reordered.scenes.map { it.number })
    }

    @Test
    fun `renumber explicit returns mapping`() {
        val text =
            """
            INT. A - DAY #12#

            ANA
            Uno.

            INT. B - DAY #12A#

            ANA
            Dos.
            """.trimIndent()
        val script = ScriptParser.parse(text).script
        val (renumbered, mapping) = ScriptRevision.renumberExplicit(script)
        assertEquals("1", renumbered.scenes[0].explicitNumber)
        assertEquals("2", renumbered.scenes[1].explicitNumber)
        assertEquals("1", mapping["12"])
        assertEquals("2", mapping["12A"])
    }

    @Test
    fun `diff markdown summarizes`() {
        val script = Fixtures.sampleScript()
        val md =
            ScriptRevision.diffMarkdown(
                ScriptRevision.diff(script, script),
            )
        assertTrue(md.contains("Diferencias entre versiones"))
        assertTrue(md.contains("Sin cambios: 3"))
    }
}
