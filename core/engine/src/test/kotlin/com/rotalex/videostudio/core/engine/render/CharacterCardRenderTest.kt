package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.Beat
import com.rotalex.videostudio.core.domain.CardParamValue
import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.FrameSpec
import com.rotalex.videostudio.core.domain.Scene
import com.rotalex.videostudio.core.domain.SceneCue
import com.rotalex.videostudio.core.domain.Script
import com.rotalex.videostudio.core.engine.character2.CharacterPresets
import com.rotalex.videostudio.core.engine.engine2.engine.PresetContract
import com.rotalex.videostudio.core.engine.scene.pull.EvalContext
import com.rotalex.videostudio.core.engine.scene.pull.NodeDef
import com.rotalex.videostudio.core.engine.scene.pull.NodeId
import com.rotalex.videostudio.core.engine.scene.pull.Roi
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CharacterCardRenderTest {
    @TempDir
    lateinit var temp: Path

    private val renderer = CharacterCardRenderer()

    private fun scriptWith(beat: Beat): Script =
        Script(style = "concept-drop", account = "riqueza_mental", duration = 4.0, beats = listOf(beat))

    private fun characterBeat(
        cardId: String = CharacterCards.TALKING_HEAD,
        params: Map<String, CardParamValue> = mapOf("rig" to CardParamValue.Text("humanoid")),
    ): Beat =
        Beat(
            id = "hero",
            role = "Definición",
            tIn = 0.0,
            tOut = 2.0,
            onScreen = cardId,
            onText = "",
            voice = "hola",
            cardParams = params,
        )

    private fun plan(
        cardId: String,
        params: Map<String, CardParamValue>,
        cueStart: Int = 0,
        frameCount: Int = 60,
    ): FramePlan =
        FramePlan(
            slug = "character-test",
            durationS = frameCount / 30.0,
            fps = 30,
            totalFrames = cueStart + frameCount,
            hookFrames = 0,
            frames =
                (0 until frameCount).map { offset ->
                    FrameSpec(
                        index = cueStart + offset,
                        t = (cueStart + offset) / 30.0,
                        beatId = "hero",
                        onScreen = cardId,
                        onText = "",
                        cueStartFrame = cueStart,
                        cueEndFrame = cueStart + frameCount - 1,
                        cardParams = params,
                    )
                },
        )

    private fun stubChunk(
        dir: Path,
        frameCount: Int,
    ): List<String> {
        Files.createDirectories(dir)
        return (0 until frameCount).map { index ->
            val name = "frame-%03d.png".format(index)
            Files.write(dir.resolve(name), byteArrayOf(1, 2, 3))
            name
        }
    }

    private fun nonBackgroundPixels(path: Path): Int {
        val image = ImageIO.read(path.toFile())
        assertEquals(270, image.width)
        assertEquals(480, image.height)
        val background = image.getRGB(0, 0)
        var count = 0
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                if (image.getRGB(x, y) != background) count++
            }
        }
        return count
    }

    @Test
    fun `valid character beat passes preset validation`() {
        val issues = renderer.validateScript(scriptWith(characterBeat()))
        assertTrue(issues.isEmpty(), "$issues")
    }

    @Test
    fun `missing rig is a hard validation error naming the beat`() {
        val beat =
            characterBeat(
                params = mapOf("expression" to CardParamValue.Text("happy")),
            )
        val issues = renderer.validateScript(scriptWith(beat))
        assertEquals(1, issues.size, "$issues")
        assertEquals(Severity.ERROR, issues.single().severity)
        assertTrue(issues.single().message.contains("hero"), issues.single().message)
        assertTrue(issues.single().message.contains("rig"), issues.single().message)
    }

    @Test
    fun `unknown rig and unknown param are hard validation errors`() {
        val badRig =
            renderer.validateScript(
                scriptWith(
                    characterBeat(params = mapOf("rig" to CardParamValue.Text("mech"))),
                ),
            )
        assertTrue(badRig.any { it.severity == Severity.ERROR }, "$badRig")

        val badParam =
            renderer.validateScript(
                scriptWith(
                    characterBeat(
                        params =
                            mapOf(
                                "rig" to CardParamValue.Text("humanoid"),
                                "hat" to CardParamValue.Text("cap"),
                            ),
                    ),
                ),
            )
        assertTrue(badParam.any { it.severity == Severity.ERROR }, "$badParam")
    }

    @Test
    fun `two-shot cast must name at least two distinct characters`() {
        val single =
            renderer.validateScript(
                scriptWith(
                    characterBeat(
                        cardId = CharacterCards.TWO_SHOT_DIALOGUE,
                        params = mapOf("cast" to CardParamValue.Text("ana")),
                    ),
                ),
            )
        assertTrue(single.any { it.severity == Severity.ERROR }, "$single")

        val pair =
            renderer.validateScript(
                scriptWith(
                    characterBeat(
                        cardId = CharacterCards.TWO_SHOT_DIALOGUE,
                        params = mapOf("cast" to CardParamValue.Text("ana,beto")),
                    ),
                ),
            )
        assertTrue(pair.isEmpty(), "$pair")
    }

    @Test
    fun `character card in stack is a cue validation error`() {
        val scene =
            Scene(
                slug = "s",
                account = "a",
                themeAccount = "a",
                cues =
                    listOf(
                        SceneCue(
                            beatId = "hero",
                            onScreen = "text/keyword-pop",
                            onText = "HOLA",
                            stack = listOf(CharacterCards.TALKING_HEAD),
                            startFrame = 0,
                            endFrame = 59,
                        ),
                    ),
            )
        val errors =
            CardRegistry
                .validateSceneStructured(scene)
                .filter { it.severity == Severity.ERROR }
        assertTrue(errors.any { it.message.contains("stack") }, "$errors")
    }

    @Test
    fun `card specs mirror preset contracts except plan-owned fps`() {
        for (cardId in listOf(
            CharacterCards.TALKING_HEAD,
            CharacterCards.WAVE_INTRO,
            CharacterCards.TWO_SHOT_DIALOGUE,
        )) {
            val spec = CardRegistry.find(cardId)
            assertTrue(spec != null, cardId)
            val presetId = CharacterCards.presetIdFor(cardId)
            val contract =
                CharacterPresets.contracts().single { it.presetId == presetId }
            assertEquals(
                contract.params.map { it.name }.toSet() - "fps",
                spec.params.map { it.name }.toSet(),
                cardId,
            )
        }
    }

    @Test
    fun `dispatch rejects unregistered kind hard`() {
        val validated =
            PresetContract.Validated(
                values = mapOf("rig" to "humanoid"),
                digest = "test",
                appliedDefaults = emptyList(),
            )
        val fn = renderer.dispatchFor(validated, width = 270, height = 480, cueDurationS = 2.0)
        val error =
            assertFailsWith<IllegalArgumentException> {
                fn(
                    NodeDef(NodeId("x"), "metaballs"),
                    emptyMap(),
                    0,
                    Roi(0, 0, 270, 480),
                    EvalContext(accountId = "test"),
                )
            }
        assertTrue(error.message.orEmpty().contains("metaballs"), error.message)
    }

    @Test
    fun `chunk frames are overwritten with real character pixels`() {
        val framePlan =
            plan(
                CharacterCards.TALKING_HEAD,
                mapOf(
                    "rig" to CardParamValue.Text("humanoid"),
                    "expression" to CardParamValue.Text("happy"),
                ),
            )
        val chunkDir = temp.resolve("chunk-000")
        val names = stubChunk(chunkDir, 60)
        val replaced =
            renderer.overwriteChunkFrames(
                CharacterChunkRequest(
                    plan = framePlan,
                    chunk = FrameChunk(index = 0, startFrame = 0, frameCount = 60),
                    chunkDir = chunkDir,
                    pngNames = names,
                    width = 270,
                    height = 480,
                    account = "riqueza_mental",
                ),
            )
        assertEquals(60, replaced)
        assertTrue(nonBackgroundPixels(chunkDir.resolve(names[30])) > 100)
    }

    @Test
    fun `character frame time is cue-local across chunk partitions`() {
        val params = mapOf("rig" to CardParamValue.Text("humanoid"))
        val wholePlan = plan(CharacterCards.WAVE_INTRO, params, cueStart = 0, frameCount = 90)
        val wholeDir = temp.resolve("whole")
        val wholeNames = stubChunk(wholeDir, 90)
        renderer.overwriteChunkFrames(
            CharacterChunkRequest(
                plan = wholePlan,
                chunk = FrameChunk(index = 0, startFrame = 0, frameCount = 90),
                chunkDir = wholeDir,
                pngNames = wholeNames,
                width = 270,
                height = 480,
                account = "riqueza_mental",
            ),
        )

        val splitDir = temp.resolve("split")
        val splitNames = stubChunk(splitDir, 30)
        renderer.overwriteChunkFrames(
            CharacterChunkRequest(
                plan = wholePlan,
                chunk = FrameChunk(index = 1, startFrame = 60, frameCount = 30),
                chunkDir = splitDir,
                pngNames = splitNames,
                width = 270,
                height = 480,
                account = "riqueza_mental",
            ),
        )

        val wholeBytes = Files.readAllBytes(wholeDir.resolve(wholeNames[75]))
        val splitBytes = Files.readAllBytes(splitDir.resolve(splitNames[15]))
        assertTrue(wholeBytes.contentEquals(splitBytes))
    }

    @Test
    fun `two-shot chunk frames render the cast`() {
        val framePlan =
            plan(
                CharacterCards.TWO_SHOT_DIALOGUE,
                mapOf("cast" to CardParamValue.Text("ana,beto")),
            )
        val chunkDir = temp.resolve("chunk-000")
        val names = stubChunk(chunkDir, 60)
        val replaced =
            renderer.overwriteChunkFrames(
                CharacterChunkRequest(
                    plan = framePlan,
                    chunk = FrameChunk(index = 0, startFrame = 0, frameCount = 60),
                    chunkDir = chunkDir,
                    pngNames = names,
                    width = 270,
                    height = 480,
                    account = "riqueza_mental",
                ),
            )
        assertEquals(60, replaced)
        assertTrue(nonBackgroundPixels(chunkDir.resolve(names[30])) > 100)
    }

    @Test
    fun `non-character chunk is untouched`() {
        val framePlan = plan("text/keyword-pop", emptyMap())
        val chunkDir = temp.resolve("chunk-000")
        val names = stubChunk(chunkDir, 60)
        val replaced =
            renderer.overwriteChunkFrames(
                CharacterChunkRequest(
                    plan = framePlan,
                    chunk = FrameChunk(index = 0, startFrame = 0, frameCount = 60),
                    chunkDir = chunkDir,
                    pngNames = names,
                    width = 270,
                    height = 480,
                    account = "riqueza_mental",
                ),
            )
        assertEquals(0, replaced)
        assertTrue(Files.readAllBytes(chunkDir.resolve(names[0])).contentEquals(byteArrayOf(1, 2, 3)))
    }
}
