package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.engine.PresetRegistry
import com.rotalex.videostudio.core.engine.scene.pull.EvalContext
import com.rotalex.videostudio.core.engine.scene.pull.Graph
import com.rotalex.videostudio.core.engine.scene.pull.MemoryImageCache
import com.rotalex.videostudio.core.engine.scene.pull.NodeDef
import com.rotalex.videostudio.core.engine.scene.pull.NodeId
import com.rotalex.videostudio.core.engine.scene.pull.PullEvaluator
import com.rotalex.videostudio.core.engine.scene.pull.Roi
import com.rotalex.videostudio.core.engine.scene.pull.imageCas
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun vectorLibrary(): CharacterAssetLibrary {
    val library = CharacterAssetLibrary()
    for (slot in StandardPoses.standardSlots()) {
        library.register(
            CharacterAsset(
                id = "part-${slot.name}",
                kind = CharacterAssetKind.VECTOR,
                sourcePath = "vector://${slot.name}",
                designWidth = 180.0,
                designHeight = 260.0,
            ),
        )
    }
    return library
}

private fun baseSkin(): CharacterSkin =
    CharacterSkin(
        id = "base",
        displayName = "Base",
        attachments =
            StandardPoses.standardSlots().associate { slot ->
                slot.name to SlotAttachment(slot.name, "part-${slot.name}")
            },
    )

private fun twoShotSpec(): CharacterSceneSpec {
    val library = vectorLibrary()
    return characterScene {
        stage = Stage(640.0, 480.0, 420.0)
        character("ana") {
            seed = 7
            designHeight = 360.0
            skin(baseSkin())
            assets(library)
            pixels = VectorShapeSource()
        }
        character("beto") {
            seed = 9
            designHeight = 360.0
            skin(baseSkin())
            assets(library)
            pixels = VectorShapeSource()
        }
        dialogue {
            turn("ana", 0.0, 2.0, "Hola", EmotionState.HAPPY)
            turn("beto", 2.2, 4.0, "Hola Ana", EmotionState.NEUTRAL)
        }
    }
}

class SeekableBehaviorTest {
    @Test fun seekOrderDoesNotChangeActing() {
        val timeline =
            BehaviorTimeline(
                listOf(
                    SituationSegment(0.0, Situation.IDLE),
                    SituationSegment(1.0, Situation.TALKING, EmotionState.HAPPY, speaking = true),
                    SituationSegment(3.0, Situation.LISTENING),
                    SituationSegment(4.5, Situation.LAUGHING, EmotionState.EXCITED),
                ),
            )
        val seekable =
            SeekableBehavior({ StandardBehaviors.machine(seed = 11) }, timeline)
        val forward = listOf(0.5, 1.5, 3.5, 5.0).map { seekable.stepAt(it) }
        val reversed = listOf(5.0, 3.5, 1.5, 0.5).map { seekable.stepAt(it) }.reversed()
        assertEquals(forward, reversed)
        assertEquals(Situation.TALKING, forward[1].step.state.situation)
        assertEquals(Situation.LISTENING, forward[2].step.state.situation)
    }

    @Test fun everySituationHasAStandardStateAndPose() {
        val states = StandardBehaviors.states()
        val covered = states.map { it.situation }.toSet()
        assertEquals(Situation.entries.toSet(), covered)
        assertTrue(StandardPoses.unknownIds(states).isEmpty())
    }

    @Test fun walkingAndSittingAreReachable() {
        val timeline =
            BehaviorTimeline(
                listOf(
                    SituationSegment(0.0, Situation.WALKING),
                    SituationSegment(2.0, Situation.SITTING),
                ),
            )
        val seekable =
            SeekableBehavior({ StandardBehaviors.machine(seed = 3) }, timeline)
        assertEquals(
            Situation.WALKING,
            seekable
                .stepAt(1.0)
                .step.state.situation,
        )
        assertEquals(
            Situation.SITTING,
            seekable
                .stepAt(3.0)
                .step.state.situation,
        )
    }
}

class CharacterRasterTest {
    @Test fun skinPartsCompositeOntoStage() {
        val spec = twoShotSpec()
        val roi = Roi(0, 0, 640, 480)
        val result =
            CharacterRasterizer.render(
                CharacterRasterRequest(
                    members = spec.cast().entries.map { it.key to it.value },
                    placements =
                        mapOf(
                            "ana" to CharacterPlacement("ana", Point2(200.0, 420.0)),
                            "beto" to CharacterPlacement("beto", Point2(440.0, 420.0)),
                        ),
                    poses = mapOf("ana" to StandardPoses.pose("pose_wave")!!),
                    stage = spec.stage,
                    roi = roi,
                    backgroundArgb = 0xFF000000.toInt(),
                    timeSeconds = 0.0,
                ),
            )
        assertTrue(result.missingAssetIds.isEmpty())
        val drawn = result.image.argb.count { it != 0xFF000000.toInt() }
        assertTrue(drawn > 5_000, "expected character pixels, got $drawn")
    }

    @Test fun missingPixelsAreReportedNotDrawn() {
        val library = vectorLibrary()
        val member =
            MemberRenderSpec(
                slots = StandardPoses.standardSlots(),
                library = library,
                skinStack = SkinStack(listOf(baseSkin())),
                slotPositions = standardSlotPositions(360.0),
                designHeight = 360.0,
                pixelSource = MapPixelSource(emptyMap()),
            )
        val result =
            CharacterRasterizer.render(
                CharacterRasterRequest(
                    members = listOf("ana" to member),
                    placements = emptyMap(),
                    poses = emptyMap(),
                    stage = Stage(320.0, 480.0, 420.0),
                    roi = Roi(0, 0, 320, 480),
                    backgroundArgb = 0xFF101010.toInt(),
                    timeSeconds = 0.0,
                ),
            )
        assertEquals(7, result.missingAssetIds.size)
        assertTrue(result.image.argb.all { it == 0xFF101010.toInt() })
    }

    @Test fun videoAlphaFrameFollowsSeekTime() {
        val asset =
            CharacterAsset(
                id = "hair",
                kind = CharacterAssetKind.VIDEO_ALPHA,
                sourcePath = "hair.webm",
                designWidth = 10.0,
                designHeight = 10.0,
                frameCount = 4,
                frameRate = 2.0,
                loopMode = VideoLoopMode.LOOP,
            )
        val frames =
            (0..3).map { i ->
                AssetPixels(1, 1, intArrayOf((0xFF shl 24) or (i shl 16)))
            }
        val source = VideoPixelSource(mapOf("hair" to frames))
        assertEquals(frames[0].argb[0], source.pixels(asset, 0.0)!!.argb[0])
        assertEquals(frames[2].argb[0], source.pixels(asset, 1.0)!!.argb[0])
        assertEquals(frames[0].argb[0], source.pixels(asset, 2.0)!!.argb[0])
        assertEquals(frames[2].argb[0], source.pixels(asset, 1.0)!!.argb[0])
    }
}

class CharacterNodeWiringTest {
    private val ctx = EvalContext("cuenta-1")

    @Test fun characterKindExecutesFromParamsAlone() {
        val fn = characterKindNodeFn()
        val node =
            NodeDef(
                NodeId("hero"),
                "character",
                params = mapOf("rig" to "humanoid", "expression" to "happy"),
            )
        val roi = Roi(0, 0, 256, 256)
        val a = fn(node, emptyMap(), 30, roi, ctx)
        val b = fn(node, emptyMap(), 30, roi, ctx)
        assertTrue(a.argb.contentEquals(b.argb))
        val drawn = a.argb.count { it != 0xFF0A1128.toInt() }
        assertTrue(drawn > 100, "skeleton pixels expected, got $drawn")
    }

    @Test fun unknownRigOrExpressionFailsLoudly() {
        val fn = characterKindNodeFn()
        val roi = Roi(0, 0, 64, 64)
        assertThrows(IllegalArgumentException::class.java) {
            fn(
                NodeDef(NodeId("x"), "character", params = mapOf("rig" to "nope")),
                emptyMap(),
                0,
                roi,
                ctx,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            fn(
                NodeDef(
                    NodeId("x"),
                    "character",
                    params = mapOf("rig" to "humanoid", "expression" to "meh"),
                ),
                emptyMap(),
                0,
                roi,
                ctx,
            )
        }
    }

    @Test fun multiCharacterNodeIsSeekPure() {
        val spec = twoShotSpec()
        val fn = spec.nodeFn()
        val node = NodeDef(NodeId("scene"), "character_scene")
        val roi = Roi(0, 0, 640, 480)
        val lateFirst = fn(node, emptyMap(), 150, roi, ctx)
        val early = fn(node, emptyMap(), 30, roi, ctx)
        val lateAgain = fn(node, emptyMap(), 150, roi, ctx)
        assertTrue(lateFirst.argb.contentEquals(lateAgain.argb))
        assertTrue(!early.argb.contentEquals(lateFirst.argb))
    }

    @Test fun dispatchRoutesByKindAndRejectsUnknown() {
        val spec = twoShotSpec()
        val fn =
            dispatchNodeFn(
                mapOf(
                    "character" to characterKindNodeFn(),
                    "character_scene" to spec.nodeFn(),
                ),
            )
        val roi = Roi(0, 0, 128, 128)
        val image =
            fn(
                NodeDef(
                    NodeId("hero"),
                    "character",
                    params = mapOf("rig" to "humanoid"),
                ),
                emptyMap(),
                0,
                roi,
                ctx,
            )
        assertEquals(128, image.w)
        assertThrows(IllegalArgumentException::class.java) {
            fn(NodeDef(NodeId("y"), "metaballs"), emptyMap(), 0, roi, ctx)
        }
    }

    @Test fun pullGraphCachesCharacterNode() {
        val graph =
            Graph(
                listOf(
                    NodeDef(
                        NodeId("hero"),
                        "character",
                        params = mapOf("rig" to "humanoid", "expression" to "happy"),
                    ),
                ),
            )
        val evaluator =
            PullEvaluator(
                graph,
                MemoryImageCache(imageCas(64_000_000)),
                Roi(0, 0, 256, 256),
                dispatchNodeFn(mapOf("character" to characterKindNodeFn())),
            )
        val roi = Roi(0, 0, 256, 256)
        val first = evaluator.pull(NodeId("hero"), 30, roi, ctx)
        val second = evaluator.pull(NodeId("hero"), 30, roi, ctx)
        assertTrue(first.argb.contentEquals(second.argb))
        assertTrue(evaluator.stats.casHits >= 1, "stats: ${evaluator.stats}")
        val otherFrame = evaluator.pull(NodeId("hero"), 90, roi, ctx)
        assertNotEquals(first.argb.toList(), otherFrame.argb.toList())
    }
}

class CharacterPresetTest {
    @Test fun presetsRegisterAndValidate() {
        val registry = PresetRegistry()
        val results = CharacterPresets.registerInto(registry)
        assertTrue(results.all { it is Outcome.Ok })
        assertEquals(3, registry.all().size)

        val contract = registry.latest(CharacterPresets.TALKING_HEAD)!!
        val validated =
            contract.validate(mapOf("rig" to "humanoid", "expression" to "happy"))
        assertTrue(validated is Outcome.Ok)
        val params = CharacterPresets.nodeParams((validated as Outcome.Ok).value)
        assertEquals("humanoid", params["rig"])
        assertEquals("happy", params["expression"])
        assertEquals("#0A1128", params["background"])

        val rejected = contract.validate(mapOf("rig" to "unknown-rig"))
        assertTrue(rejected is Outcome.Err)
        val unknownParam =
            contract.validate(mapOf("rig" to "humanoid", "surprise" to "1"))
        assertTrue(unknownParam is Outcome.Err)
    }

    @Test fun dslSpecValidatesDialogue() {
        assertTrue(twoShotSpec().validate().isEmpty())
    }
}
