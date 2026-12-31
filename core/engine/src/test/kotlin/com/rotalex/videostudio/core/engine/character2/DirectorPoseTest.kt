package com.rotalex.videostudio.core.engine.character2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class SceneDirectorTest {
    private fun character(
        id: String,
        seed: Long,
    ): SceneCharacter =
        SceneCharacter(
            id = id,
            displayName = id,
            designHeight = 900.0,
            skinStack = SkinStack(listOf(CharacterSkin("base-$id", "Base"))),
            behavior = StandardBehaviors.machine(seed),
            face =
                ProceduralFace(
                    blinkSettings = BlinkSettings(seed = seed),
                    gazeSettings = GazeSettings(seed = seed),
                    breathingSettings = BreathingSettings(seed = seed),
                ),
        )

    private fun director(): SceneDirector {
        val director =
            SceneDirector(
                Stage.VERTICAL,
                listOf(character("ana", 1), character("beto", 2), character("cora", 3)),
                seed = 5,
            )
        director.autoBlock()
        director.setDialogue(
            listOf(
                DialogueTurn("ana", 0.0, 2.0, "Hola", EmotionState.HAPPY),
                DialogueTurn("beto", 2.2, 4.0, "Hola Ana", EmotionState.NEUTRAL),
            ),
        )
        return director
    }

    @Test fun autoBlockPlacesEveryoneOnStage() {
        val director = director()
        for (id in listOf("ana", "beto", "cora")) {
            val placement = director.placement(id)
            assertNotNull(placement)
            val bounds = director.boundsOf(placement!!)
            assertTrue(bounds.left >= 0.0 && bounds.right <= Stage.VERTICAL.width + 1.0)
            assertTrue(abs(bounds.bottom - placement.position.y) < 1e-9)
        }
        val remaining = director.resolveOverlaps()
        assertTrue(remaining.isEmpty(), "overlaps remain: $remaining")
    }

    @Test fun speakerAndListenersResolve() {
        val director = director()
        val frame = director.evaluateAt(1.0)
        assertEquals("ana", frame.activeSpeakerId)
        val ana = frame.characters.first { it.characterId == "ana" }
        val beto = frame.characters.first { it.characterId == "beto" }
        assertTrue(ana.speaking)
        assertEquals(Situation.TALKING, ana.behavior.state.situation)
        assertEquals("ana", beto.gazeTargetId)
        assertEquals(Situation.LISTENING, beto.behavior.state.situation)
    }

    @Test fun pauseHasNoSpeaker() {
        val director = director()
        director.evaluateAt(1.0)
        val frame = director.evaluateAt(2.1)
        assertNull(frame.activeSpeakerId)
        assertTrue(frame.characters.none { it.speaking })
    }

    @Test fun drawOrderIsBackToFront() {
        val director = director()
        val frame = director.evaluateAt(0.5)
        val orders = frame.characters.map { it.placement.drawOrder }
        assertEquals(orders.sorted(), orders)
    }

    @Test fun framingFitsGroup() {
        val director = director()
        val (scale, offset) = director.framingTransform()
        assertTrue(scale > 0.0)
        assertTrue(offset.x.isFinite() && offset.y.isFinite())
    }

    @Test fun dialogueValidation() {
        val problems =
            validateDialogue(
                listOf(
                    DialogueTurn("ana", 0.0, 2.0),
                    DialogueTurn("beto", 1.0, 3.0),
                    DialogueTurn("ghost", 4.0, 4.05),
                ),
                setOf("ana", "beto"),
            )
        assertTrue(problems.any { it.contains("overlapping") })
        assertTrue(problems.any { it.contains("unknown") })
        assertTrue(problems.any { it.contains("shorter") })
    }

    @Test fun lipSyncFeedsMouth() {
        val director = director()
        director.setLipSync(
            "ana",
            LipSyncBuilder.fromArpabet(
                listOf(PhonemeEvent("AA1", 0.0, 1.0)),
            ),
        )
        val frame = director.evaluateAt(0.5)
        val ana = frame.characters.first { it.characterId == "ana" }
        assertTrue(ana.mouth.jawOpen > 0.7)
    }
}

class CharacterPoseTest {
    @Test fun slotPoseLerpUsesShortestAngle() {
        val a = SlotPose(rotationDegrees = 350.0)
        val b = SlotPose(rotationDegrees = 10.0)
        val middle = a.lerp(b, 0.5)
        assertEquals(360.0, middle.rotationDegrees, 1e-9)
        assertEquals(20.0, shortestAngleDelta(350.0, 10.0), 1e-9)
        assertEquals(-20.0, shortestAngleDelta(10.0, 350.0), 1e-9)
    }

    @Test fun poseClipLoopsAndInterpolates() {
        val clip =
            PoseClip(
                "wave",
                listOf(
                    PoseKeyframe(
                        0.0,
                        CharacterPose("a", mapOf("arm" to SlotPose(rotationDegrees = 0.0))),
                    ),
                    PoseKeyframe(
                        1.0,
                        CharacterPose("b", mapOf("arm" to SlotPose(rotationDegrees = 90.0))),
                    ),
                ),
                loop = true,
            )
        assertEquals(45.0, clip.poseAt(0.5).slot("arm").rotationDegrees, 1.0)
        assertEquals(
            clip.poseAt(0.25).slot("arm").rotationDegrees,
            clip.poseAt(1.25).slot("arm").rotationDegrees,
            1e-9,
        )
    }

    @Test fun blenderOverlaysGestureAndProcedural() {
        val blender = PoseBlender()
        val base =
            CharacterPose(
                "idle",
                mapOf("head" to SlotPose(rotationDegrees = 0.0)),
            )
        val gesture =
            PoseClip(
                "nod",
                listOf(
                    PoseKeyframe(0.0, CharacterPose("g0")),
                    PoseKeyframe(
                        0.4,
                        CharacterPose(
                            "g1",
                            mapOf("head" to SlotPose(rotationDegrees = 12.0)),
                        ),
                    ),
                    PoseKeyframe(0.8, CharacterPose("g2")),
                ),
                loop = false,
            )
        blender.triggerGesture(gesture, 1.0)
        assertTrue(blender.gestureWeightAt(1.2) > 0.0)
        assertEquals(0.0, blender.gestureWeightAt(3.0), 1e-9)
        val face =
            ProceduralFaceState(
                blinkClosure = 0.0,
                gazeDirection = Point2.ZERO,
                breathRise = 0.5,
                brow = BrowState.NEUTRAL,
                headTiltDegrees = 2.0,
                headBobPixels = -1.0,
            )
        val pose = blender.evaluate(base, null, 1.0, face, 1.4)
        assertTrue(pose.isSane())
        assertTrue(pose.slot("head").rotationDegrees > 2.0)
    }

    @Test fun squashStretchPreservesArea() {
        val (scaleX, scaleY) = squashStretch(0.44)
        assertEquals(1.44, scaleY, 1e-9)
        assertTrue(abs(scaleX * scaleX * scaleY - 1.0) < 1e-9)
    }

    @Test fun poseDistanceMetric() {
        val a = CharacterPose("a", mapOf("head" to SlotPose()))
        val b =
            CharacterPose(
                "b",
                mapOf("head" to SlotPose(offset = Point2(10.0, 0.0), rotationDegrees = 20.0)),
            )
        assertEquals(0.0, poseDistance(a, a), 1e-9)
        assertTrue(poseDistance(a, b) > 10.0)
    }
}
