package com.rotalex.videostudio.core.engine.storyboard

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BreakdownShotsTest {
    @Test
    fun `breakdown produces beats for every scene`() {
        val breakdown = Fixtures.sampleBreakdown()
        assertEquals(3, breakdown.scenes.size)
        assertTrue(breakdown.totalBeats >= 5)
        for (scene in breakdown.scenes) {
            assertTrue(scene.beats.isNotEmpty())
            assertEquals(
                scene.beats.indices.map { it + 1 },
                scene.beats.map { it.indexInScene },
            )
        }
    }

    @Test
    fun `opening beat classifies as hook from cue or position`() {
        val breakdown = Fixtures.sampleBreakdown()
        val first = breakdown.allBeats().first()
        // First beat is action; the hook cue is in Ana's first line.
        val kinds = breakdown.allBeats().map { it.kind }
        assertTrue(BeatKind.HOOK in kinds || first.intensity >= 4)
    }

    @Test
    fun `classifier recognizes cta only near the end`() {
        val early =
            BeatBreakdown.classify(
                "Suscríbete a mi canal de cocina",
                isFirstBeatOfScript = false,
                isLastBeatOfScene = false,
                positionRatio = 0.1,
                hasDialogue = true,
            )
        assertTrue(early != BeatKind.CALL_TO_ACTION)
        val late =
            BeatBreakdown.classify(
                "Suscríbete y guarda este video",
                isFirstBeatOfScript = false,
                isLastBeatOfScene = true,
                positionRatio = 0.95,
                hasDialogue = true,
            )
        assertEquals(BeatKind.CALL_TO_ACTION, late)
    }

    @Test
    fun `classifier recognizes reveal and conflict cues`() {
        assertEquals(
            BeatKind.REVEAL,
            BeatBreakdown.classify(
                "La verdad es que nunca fue suerte",
                false,
                false,
                0.5,
                true,
            ),
        )
        assertEquals(
            BeatKind.CONFLICT,
            BeatBreakdown.classify(
                "El problema es que no funciona",
                false,
                false,
                0.5,
                true,
            ),
        )
    }

    @Test
    fun `speaker change splits beats`() {
        val scene =
            Fixtures.scene(
                1,
                elements =
                    listOf(
                        Fixtures.action("ANA y LUIS en la cocina."),
                        Fixtures.dialogue("ANA", "Primera línea de Ana aquí."),
                        Fixtures.dialogue("LUIS", "Respuesta de Luis ahora."),
                        Fixtures.dialogue("ANA", "Ana cierra la conversación."),
                    ),
            )
        val breakdown = BeatBreakdown.breakdownScene(scene)
        assertTrue(breakdown.beats.size >= 3)
        val speakers = breakdown.beats.flatMap { it.characters }.toSet()
        assertEquals(setOf("ANA", "LUIS"), speakers)
    }

    @Test
    fun `empty scene still gets a placeholder beat`() {
        val scene = Fixtures.scene(4, elements = emptyList())
        val breakdown = BeatBreakdown.breakdownScene(scene)
        assertEquals(1, breakdown.beats.size)
        assertEquals("sc004-b01", breakdown.beats[0].id)
    }

    @Test
    fun `act boundaries snap inside the script`() {
        val breakdown = Fixtures.sampleBreakdown()
        val acts = breakdown.actBoundaries
        assertTrue(acts.act1EndScene in 1..3)
        assertTrue(acts.act2EndScene >= acts.act1EndScene)
        assertEquals(3, acts.act3EndScene)
        assertEquals(1, acts.actOf(1))
        assertEquals(3, acts.actOf(3))
    }

    @Test
    fun `pacing findings flag weak opening and dead zones`() {
        fun beat(
            id: Int,
            kind: BeatKind,
            intensity: Int,
        ) = Beat(
            id = StoryboardIds.beatId(1, id),
            sceneNumber = 1,
            indexInScene = id,
            kind = kind,
            summary = "beat $id",
            elementRange = id..id,
            intensity = intensity,
            estimatedSeconds = 4.0,
        )
        val breakdown =
            ScriptBreakdown(
                scenes =
                    listOf(
                        SceneBreakdown(
                            sceneNumber = 1,
                            beats =
                                listOf(
                                    beat(1, BeatKind.EXPOSITION, 3),
                                    beat(2, BeatKind.TRANSITION_BEAT, 2),
                                    beat(3, BeatKind.TRANSITION_BEAT, 2),
                                    beat(4, BeatKind.TRANSITION_BEAT, 3),
                                    beat(5, BeatKind.ESCALATION, 6),
                                    beat(6, BeatKind.PAYOFF, 6),
                                ),
                            estimatedSeconds = 24.0,
                            dialogueRatio = 0.5,
                        ),
                    ),
                totalBeats = 6,
                totalSeconds = 24.0,
                actBoundaries = ActBoundaries(1, 1, 1),
            )
        val codes = BeatBreakdown.pacingFindings(breakdown).map { it.code }
        assertTrue("weak-opening" in codes)
        assertTrue("pacing-dead-zone" in codes)
        assertTrue("missing-cta" in codes)
    }

    @Test
    fun `override kinds and merge beats`() {
        val breakdown = Fixtures.sampleBreakdown()
        val firstId = breakdown.allBeats().first().id
        val overridden =
            BeatBreakdown.overrideKinds(
                breakdown,
                mapOf(firstId to BeatKind.CLIMAX),
            )
        assertEquals(BeatKind.CLIMAX, overridden.allBeats().first().kind)

        val scene = breakdown.scenes.first()
        if (scene.beats.size >= 2) {
            val merged =
                BeatBreakdown.mergeBeats(
                    scene,
                    scene.beats[0].id,
                    scene.beats[1].id,
                )
            assertEquals(scene.beats.size - 1, merged.beats.size)
            assertEquals(
                merged.beats.indices.map { it + 1 },
                merged.beats.map { it.indexInScene },
            )
        }
    }

    @Test
    fun `beat stats and kind shares are consistent`() {
        val breakdown = Fixtures.sampleBreakdown()
        val stats = BeatBreakdown.beatStats(breakdown)
        assertEquals(breakdown.totalBeats, stats.beatCount)
        assertTrue(stats.beatsPerMinute > 0)
        val shares = BeatBreakdown.kindTimeShares(breakdown)
        val total = shares.sumOf { it.second }
        assertEquals(1.0, total, 0.01)
    }

    // ---- Shot list ----

    @Test
    fun `shot generation covers every scene with establishing shots`() {
        val shots = Fixtures.sampleShots()
        assertTrue(shots.shots.isNotEmpty())
        for (sceneNumber in 1..3) {
            assertTrue(shots.shotsInScene(sceneNumber).isNotEmpty())
        }
        val first = shots.shots.first()
        assertTrue(first.size.isWide)
        assertTrue(first.description.startsWith("Establishing"))
    }

    @Test
    fun `continuation scene skips establishing shot`() {
        val shots = Fixtures.sampleShots()
        val scene2 = shots.shotsInScene(2)
        assertTrue(
            scene2.none { it.description.startsWith("Establishing") },
        )
    }

    @Test
    fun `dialogue is covered by shots`() {
        val script = Fixtures.sampleScript()
        val shots = Fixtures.sampleShots()
        val covered = shots.shots.sumOf { it.dialogueWordCount }
        assertEquals(script.dialogueWordCount, covered)
    }

    @Test
    fun `shot durations respect min and max`() {
        val options =
            ShotListOptions(
                minShotSeconds = 1.0,
                maxShotSeconds = 6.0,
            )
        val shots =
            ShotListGenerator.generate(
                Fixtures.sampleScript(),
                Fixtures.sampleBreakdown(),
                options,
            )
        for (shot in shots.shots) {
            assertTrue(shot.durationSeconds >= 1.0, shot.id)
            assertTrue(shot.durationSeconds <= 6.0, shot.id)
        }
    }

    @Test
    fun `long dialogue splits into multiple shots`() {
        val longLine = (1..60).joinToString(" ") { "palabra$it" }
        val chunks = ShotListGenerator.splitDialogueForShots(longLine)
        assertTrue(chunks.size >= 2)
        assertEquals(
            TextMetrics.wordCount(longLine),
            chunks.sumOf { TextMetrics.wordCount(it) },
        )
    }

    @Test
    fun `lens follows shot size`() {
        assertEquals(24, ShotListGenerator.lensFor(ShotSize.WIDE))
        assertEquals(35, ShotListGenerator.lensFor(ShotSize.MEDIUM))
        assertEquals(85, ShotListGenerator.lensFor(ShotSize.EXTREME_CLOSE_UP))
    }

    @Test
    fun `fit to target scales durations`() {
        val shots = Fixtures.sampleShots()
        val fitted = ShotListGenerator.fitToTarget(shots, 30.0)
        assertEquals(30.0, fitted.totalSeconds, 0.05)
        val tiny = ShotListGenerator.fitToTarget(shots, 1.0, minSeconds = 0.8)
        assertTrue(tiny.shots.all { it.durationSeconds >= 0.8 })
    }

    @Test
    fun `coverage findings detect jump cut risk`() {
        val script =
            Script(
                title = "T",
                scenes =
                    listOf(
                        Fixtures.scene(
                            1,
                            elements =
                                listOf(
                                    Fixtures.dialogue("ANA", "Una línea larga de prueba."),
                                ),
                        ),
                    ),
            )
        val shots =
            ShotList(
                shots =
                    listOf(
                        Fixtures.shot(
                            id = "sc001-s01",
                            index = 1,
                            size = ShotSize.CLOSE_UP,
                            dialogue = "Una línea",
                        ),
                        Fixtures.shot(
                            id = "sc001-s02",
                            index = 2,
                            size = ShotSize.CLOSE_UP,
                            dialogue = "larga de prueba",
                        ),
                        Fixtures.shot(
                            id = "sc001-s03",
                            index = 3,
                            size = ShotSize.CLOSE_UP,
                            dialogue = "cierre",
                        ),
                    ),
                totalSeconds = 9.0,
            )
        val codes =
            ShotListGenerator
                .coverageFindings(script, shots)
                .map { it.code }
        assertTrue("jump-cut-risk" in codes)
        assertTrue("no-wide-coverage" in codes)
    }

    @Test
    fun `renumber keeps order and fixes ids`() {
        val shots =
            listOf(
                Fixtures.shot(id = "sc001-s05", index = 5),
                Fixtures.shot(id = "sc001-s09", index = 9),
                Fixtures.shot(id = "sc002-s03", sceneNumber = 2, index = 3),
            )
        val renumbered = ShotListGenerator.renumber(shots)
        assertEquals(
            listOf("sc001-s01", "sc001-s02", "sc002-s01"),
            renumbered.map { it.id },
        )
    }

    @Test
    fun `setup cost counts lens and location changes`() {
        val same =
            listOf(
                Fixtures.shot(id = "sc001-s01", index = 1),
                Fixtures.shot(id = "sc001-s02", index = 2),
            )
        val changed =
            listOf(
                Fixtures.shot(id = "sc001-s01", index = 1),
                Fixtures.shot(
                    id = "sc002-s01",
                    sceneNumber = 2,
                    index = 1,
                    lensMm = 85,
                    location = "CALLE",
                ),
            )
        assertTrue(
            ShotListGenerator.totalSetupCost(changed) >
                ShotListGenerator.totalSetupCost(same),
        )
    }

    @Test
    fun `histograms and start times`() {
        val shots = Fixtures.sampleShots()
        val sizes = shots.sizeHistogram()
        assertEquals(shots.shots.size, sizes.sumOf { it.second })
        val starts = shots.startTimes()
        assertEquals(0.0, starts[shots.shots.first().id]!!, 1e-9)
        assertTrue(shots.averageShotLength > 0)
    }
}
