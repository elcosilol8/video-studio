package com.rotalex.videostudio.core.engine.render

import com.rotalex.videostudio.core.domain.Beat
import com.rotalex.videostudio.core.domain.CardParamValue
import com.rotalex.videostudio.core.domain.FrameChunk
import com.rotalex.videostudio.core.domain.FramePlan
import com.rotalex.videostudio.core.domain.FrameSpec
import com.rotalex.videostudio.core.domain.Script
import com.rotalex.videostudio.core.engine.character2.CharacterAsset
import com.rotalex.videostudio.core.engine.character2.CharacterAssetKind
import com.rotalex.videostudio.core.engine.character2.CharacterAssetLibrary
import com.rotalex.videostudio.core.engine.character2.CharacterPresets
import com.rotalex.videostudio.core.engine.character2.CharacterSkin
import com.rotalex.videostudio.core.engine.character2.EmotionState
import com.rotalex.videostudio.core.engine.character2.SlotAttachment
import com.rotalex.videostudio.core.engine.character2.Stage
import com.rotalex.videostudio.core.engine.character2.StandardPoses
import com.rotalex.videostudio.core.engine.character2.VectorShapeSource
import com.rotalex.videostudio.core.engine.character2.characterKindNodeFn
import com.rotalex.videostudio.core.engine.character2.characterScene
import com.rotalex.videostudio.core.engine.character2.dispatchNodeFn
import com.rotalex.videostudio.core.engine.character2.multiCharacterNodeFn
import com.rotalex.videostudio.core.engine.engine2.core.Outcome
import com.rotalex.videostudio.core.engine.engine2.engine.PresetContract
import com.rotalex.videostudio.core.engine.engine2.engine.PresetRegistry
import com.rotalex.videostudio.core.engine.scene.pull.EvalContext
import com.rotalex.videostudio.core.engine.scene.pull.Graph
import com.rotalex.videostudio.core.engine.scene.pull.ImageBuffer
import com.rotalex.videostudio.core.engine.scene.pull.MemoryImageCache
import com.rotalex.videostudio.core.engine.scene.pull.NodeDef
import com.rotalex.videostudio.core.engine.scene.pull.NodeFn
import com.rotalex.videostudio.core.engine.scene.pull.NodeId
import com.rotalex.videostudio.core.engine.scene.pull.PullEvaluator
import com.rotalex.videostudio.core.engine.scene.pull.Roi
import com.rotalex.videostudio.core.engine.scene.pull.imageCas
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

/**
 * Character cards: the script-facing surface of the character pull
 * kinds (numbers 64-67). A beat whose `onScreen` is one of these ids
 * renders through the character engine in the production path (see
 * [CharacterCardRenderer]); the fast-compose card of the same id only
 * draws the empty stage, because the character rasterizer lives in
 * this module and cannot run inside the card interpreter. The engine
 * overwrites those chunk frames before resume metadata, the content
 * cache and assembly, so every downstream artifact carries the real
 * character pixels.
 */
object CharacterCards {
    const val TALKING_HEAD: String = "character/talking-head"
    const val WAVE_INTRO: String = "character/wave-intro"
    const val TWO_SHOT_DIALOGUE: String = "character/two-shot-dialogue"

    const val KIND_CHARACTER: String = "character"
    const val KIND_CHARACTER_SCENE: String = "character_scene"

    private val presetByCard: Map<String, String> =
        mapOf(
            TALKING_HEAD to CharacterPresets.TALKING_HEAD,
            WAVE_INTRO to CharacterPresets.WAVE_INTRO,
            TWO_SHOT_DIALOGUE to CharacterPresets.TWO_SHOT_DIALOGUE,
        )

    fun isCharacterCard(cardId: String?): Boolean = cardId in presetByCard

    /** Strict-engine preset id behind [cardId], or null for non-character cards. */
    fun presetIdFor(cardId: String?): String? = presetByCard[cardId]

    /** Pull node kind a character card executes; null for non-character cards. */
    fun kindFor(cardId: String?): String? =
        when (cardId) {
            TALKING_HEAD, WAVE_INTRO -> KIND_CHARACTER
            TWO_SHOT_DIALOGUE -> KIND_CHARACTER_SCENE
            else -> null
        }
}

/** One chunk's character-frame overwrite request; see [CharacterCardRenderer.overwriteChunkFrames]. */
data class CharacterChunkRequest(
    val plan: FramePlan,
    val chunk: FrameChunk,
    val chunkDir: Path,
    val pngNames: List<String>,
    val width: Int,
    val height: Int,
    val account: String,
)

/**
 * Production wiring for character cards: validates character beats
 * against the strict-engine preset contracts and renders their frames
 * through the pull graph ([PullEvaluator] + kind dispatch) inside
 * [RenderVideoService]'s chunk loop.
 *
 * Frame time is cue-local (`frameIndex - cueStartFrame`), so chunk
 * partitioning, resume and the content cache cannot change pixels:
 * the same cue frame renders identically in any chunk. Character
 * params ride in the generated `Frames.kt` cue literals, so the
 * resume/CAS identity already captures every value that can change
 * pixels; the character renderer code itself is covered by the
 * engine-version component of the chunk key.
 *
 * The preset `fps` param is not part of the card surface: node time
 * always follows the frame plan fps, because frame indices are plan
 * frames. The preset `scale` is design pixels per world unit at the
 * 270x480 design size and is scaled to the actual canvas height.
 */
class CharacterCardRenderer {
    /**
     * Pre-render validation of every character beat in [script]:
     * preset-contract validation (required params, allowed values,
     * ranges, unknown params). The main-card-only rule is cue
     * validation's (see CueValidator). Issues
     * are ERRORs naming the beat, in the same shape as cue
     * validation, so [RenderVideoService] fails before writing
     * anything.
     */
    fun validateScript(script: Script): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        val firstBeatId =
            script.beats
                .firstOrNull()
                ?.id
                .orEmpty()
        val registry = presetRegistry(issues, firstBeatId)
        for (beat in script.beats) {
            val presetId = CharacterCards.presetIdFor(beat.onScreen) ?: continue
            validateBeat(beat, presetId, registry, issues)
        }
        return issues
    }

    private fun validateBeat(
        beat: Beat,
        presetId: String,
        registry: PresetRegistry,
        issues: MutableList<ValidationIssue>,
    ) {
        val contract = registry.latest(presetId)
        if (contract == null) {
            issues +=
                ValidationIssue(
                    beatId = beat.id,
                    message = "cue ${beat.id}: no preset contract registered for $presetId",
                    severity = Severity.ERROR,
                )
            return
        }
        val raw = rawParams(beat, issues) ?: return
        when (val validated = contract.validate(raw)) {
            is Outcome.Err -> {
                issues +=
                    ValidationIssue(
                        beatId = beat.id,
                        message = "cue ${beat.id}: ${validated.error.message}",
                        severity = Severity.ERROR,
                    )
            }

            is Outcome.Ok -> {
                if (presetId == CharacterPresets.TWO_SHOT_DIALOGUE) {
                    val cast = parseCast(validated.value.values["cast"].orEmpty())
                    if (cast.size < MIN_CAST_SIZE || cast.distinct().size != cast.size) {
                        issues +=
                            ValidationIssue(
                                beatId = beat.id,
                                message =
                                    "cue ${beat.id}: cast must name at least $MIN_CAST_SIZE distinct " +
                                        "characters, comma-separated: '${validated.value.values["cast"]}'",
                                severity = Severity.ERROR,
                            )
                    }
                }
            }
        }
    }

    /**
     * Overwrites the character-cue PNGs of one rendered chunk with
     * pull-rendered character frames. The request's PNG names are the chunk PNG
     * file names in frame order (the sorted order assembly and
     * resume metadata use). Returns how many frames were replaced;
     * zero when the chunk holds no character cue.
     */
    fun overwriteChunkFrames(request: CharacterChunkRequest): Int {
        val plan = request.plan
        val chunk = request.chunk
        val endExclusive = minOf(chunk.startFrame + chunk.frameCount, plan.totalFrames)
        val characterFrames =
            plan.frames.filter { frame ->
                frame.index in chunk.startFrame until endExclusive &&
                    CharacterCards.isCharacterCard(frame.onScreen)
            }
        if (characterFrames.isEmpty()) return 0
        require(request.pngNames.size >= chunk.frameCount) {
            "chunk ${chunk.index}: expected ${chunk.frameCount} PNGs, found ${request.pngNames.size}"
        }
        val registry = presetRegistry(mutableListOf(), "")
        var replaced = 0
        val cues = characterFrames.groupBy { it.beatId to it.cueStartFrame }
        for ((_, cueFrames) in cues) {
            replaced += renderCueFrames(request, registry, cueFrames)
        }
        return replaced
    }

    private fun renderCueFrames(
        request: CharacterChunkRequest,
        registry: PresetRegistry,
        cueFrames: List<FrameSpec>,
    ): Int {
        val plan = request.plan
        val chunk = request.chunk
        val width = request.width
        val height = request.height
        var replaced = 0
        val first = cueFrames.first()
        val kind = requireNotNull(CharacterCards.kindFor(first.onScreen))
        val validated = validatedCueParams(registry, first)
        val cueStart = if (first.cueStartFrame >= 0) first.cueStartFrame else first.index
        val cueEnd = if (first.cueEndFrame >= 0) first.cueEndFrame else cueFrames.last().index
        val cueDurationS = (cueEnd - cueStart + 1).toDouble() / plan.fps.toDouble()
        val evaluator =
            PullEvaluator(
                graph =
                    Graph(
                        listOf(
                            NodeDef(
                                id = NodeId(first.beatId),
                                kind = kind,
                                params = nodeParams(validated, plan.fps, width, height),
                            ),
                        ),
                    ),
                cache = MemoryImageCache(imageCas(CACHE_QUOTA_BYTES)),
                canvas = Roi(0, 0, width, height),
                fn = dispatchFor(validated, width, height, cueDurationS),
            )
        val ctx =
            EvalContext(
                accountId = request.account.ifBlank { DEFAULT_ACCOUNT },
                density = height.toDouble() / DESIGN_HEIGHT_PX,
            )
        for (frame in cueFrames) {
            val image =
                evaluator.pull(
                    NodeId(frame.beatId),
                    frame.index - cueStart,
                    Roi(0, 0, width, height),
                    ctx,
                )
            val target = request.chunkDir.resolve(request.pngNames[frame.index - chunk.startFrame])
            writePng(image, target)
            replaced++
        }
        return replaced
    }

    private fun validatedCueParams(
        registry: PresetRegistry,
        first: FrameSpec,
    ): PresetContract.Validated {
        val presetId = requireNotNull(CharacterCards.presetIdFor(first.onScreen))
        val contract =
            requireNotNull(registry.latest(presetId)) {
                "no preset contract registered for $presetId"
            }
        val raw =
            first.cardParams.mapValues { (name, value) ->
                paramText(first.beatId, name, value)
            }
        return when (val outcome = contract.validate(raw)) {
            is Outcome.Ok -> outcome.value
            is Outcome.Err -> throw IllegalArgumentException(
                "cue ${first.beatId}: ${outcome.error.message}",
            )
        }
    }

    /**
     * Kind dispatch for one validated character cue. Both character
     * kinds are registered; an unregistered kind is a hard error
     * from [dispatchNodeFn], never a placeholder frame. The
     * multi-character function is built from the validated cast, so
     * a `character_scene` node without a cast also fails hard.
     */
    internal fun dispatchFor(
        validated: PresetContract.Validated,
        width: Int,
        height: Int,
        cueDurationS: Double,
    ): NodeFn {
        val cast = parseCast(validated.values["cast"].orEmpty())
        val sceneFn: NodeFn =
            if (cast.size >= MIN_CAST_SIZE) {
                val spec = twoShotSpec(validated, cast, width, height, cueDurationS)
                multiCharacterNodeFn(spec.seekableDirector(), spec.cast(), spec.stage)
            } else {
                { node, _, _, _, _ ->
                    throw IllegalArgumentException(
                        "character_scene node '${node.id}' has no cast: " +
                            "the two-shot preset requires a 'cast' param naming " +
                            "at least $MIN_CAST_SIZE characters",
                    )
                }
            }
        return dispatchNodeFn(
            mapOf(
                CharacterCards.KIND_CHARACTER to characterKindNodeFn(),
                CharacterCards.KIND_CHARACTER_SCENE to sceneFn,
            ),
        )
    }

    /** Pull node params for one validated cue at the actual canvas size. */
    internal fun nodeParams(
        validated: PresetContract.Validated,
        planFps: Int,
        width: Int,
        height: Int,
    ): Map<String, String> {
        val params = LinkedHashMap(CharacterPresets.nodeParams(validated))
        params["fps"] = planFps.toString()
        validated.values["background"]?.let { params["background"] = it }
        val designScale = validated.values["scale"]?.toDoubleOrNull()
        if (designScale != null) {
            val scale = designScale * height.toDouble() / DESIGN_HEIGHT_PX
            params["scale"] = scale.toString()
            params["originX"] = (width / 2.0).toString()
            params["originY"] = (height - FEET_BELOW_ORIGIN_UNITS * scale).toString()
        }
        return params
    }

    private fun twoShotSpec(
        validated: PresetContract.Validated,
        cast: List<String>,
        width: Int,
        height: Int,
        cueDurationS: Double,
    ) = characterScene {
        val template = CharacterPresets.stageFor(validated)
        stage =
            Stage(
                width = width.toDouble(),
                height = height.toDouble(),
                floorY = template.floorY / template.height * height.toDouble(),
                safeMargin = template.safeMargin / template.width * width.toDouble(),
            )
        val seed = validated.values["seed"]?.toLongOrNull() ?: DEFAULT_SEED
        directorSeed = seed
        val memberHeight =
            minOf(
                height * MEMBER_HEIGHT_FRACTION,
                width * MEMBER_WIDTH_FRACTION / cast.size / MEMBER_WIDTH_RATIO,
            )
        val library = vectorLibrary(memberHeight)
        val skin = baseSkin()
        cast.forEachIndexed { index, memberId ->
            character(memberId) {
                this.seed = seed + index
                designHeight = memberHeight
                skin(skin)
                assets(library)
                pixels = VectorShapeSource()
            }
        }
        dialogue {
            var turnStart = 0.0
            var speaker = 0
            while (turnStart < cueDurationS) {
                turn(
                    cast[speaker % cast.size],
                    turnStart,
                    minOf(turnStart + TURN_SECONDS, cueDurationS),
                    "",
                    EmotionState.HAPPY,
                )
                turnStart += TURN_SECONDS
                speaker++
            }
        }
    }

    private fun presetRegistry(
        issues: MutableList<ValidationIssue>,
        beatId: String,
    ): PresetRegistry {
        val registry = PresetRegistry()
        for (result in CharacterPresets.registerInto(registry)) {
            if (result is Outcome.Err) {
                issues +=
                    ValidationIssue(
                        beatId = beatId,
                        message = "cue $beatId: character preset registration failed: ${result.error.message}",
                        severity = Severity.ERROR,
                    )
            }
        }
        return registry
    }

    private fun rawParams(
        beat: Beat,
        issues: MutableList<ValidationIssue>,
    ): Map<String, String>? {
        val raw = LinkedHashMap<String, String>()
        for ((name, value) in beat.cardParams) {
            val text =
                when (value) {
                    is CardParamValue.Text -> value.value
                    is CardParamValue.IntValue -> value.value.toString()
                    is CardParamValue.FloatValue -> value.value.toString()
                    is CardParamValue.BoolValue -> value.value.toString()
                    is CardParamValue.TextList, is CardParamValue.IntList, is CardParamValue.Pairs -> null
                }
            if (text == null) {
                issues +=
                    ValidationIssue(
                        beatId = beat.id,
                        message = "cue ${beat.id}: param '$name' must be a scalar value for a character card",
                        severity = Severity.ERROR,
                    )
                return null
            }
            raw[name] = text
        }
        return raw
    }

    private companion object {
        const val MIN_CAST_SIZE: Int = 2
        const val DEFAULT_SEED: Long = 42L
        const val DEFAULT_ACCOUNT: String = "character"
        const val DESIGN_HEIGHT_PX: Double = 480.0
        const val FEET_BELOW_ORIGIN_UNITS: Double = 1.7
        const val MEMBER_HEIGHT_FRACTION: Double = 0.66
        const val MEMBER_WIDTH_FRACTION: Double = 0.92
        const val MEMBER_WIDTH_RATIO: Double = 0.42
        const val TURN_SECONDS: Double = 2.5
        const val CACHE_QUOTA_BYTES: Long = 256_000_000L
    }
}

private const val HEAD_WIDTH_FRACTION: Double = 0.30
private const val HEAD_HEIGHT_FRACTION: Double = 0.30
private const val TORSO_WIDTH_FRACTION: Double = 0.36
private const val TORSO_HEIGHT_FRACTION: Double = 0.34
private const val HIPS_WIDTH_FRACTION: Double = 0.32
private const val HIPS_HEIGHT_FRACTION: Double = 0.20
private const val ARM_WIDTH_FRACTION: Double = 0.13
private const val ARM_HEIGHT_FRACTION: Double = 0.42
private const val LEG_WIDTH_FRACTION: Double = 0.15
private const val LEG_HEIGHT_FRACTION: Double = 0.46
private const val PART_WIDTH_FRACTION: Double = 0.24
private const val PART_HEIGHT_FRACTION: Double = 0.30

private fun partSizeFraction(slotName: String): Pair<Double, Double> =
    when (slotName) {
        StandardPoses.SLOT_HEAD -> HEAD_WIDTH_FRACTION to HEAD_HEIGHT_FRACTION
        StandardPoses.SLOT_TORSO -> TORSO_WIDTH_FRACTION to TORSO_HEIGHT_FRACTION
        StandardPoses.SLOT_HIPS -> HIPS_WIDTH_FRACTION to HIPS_HEIGHT_FRACTION
        StandardPoses.SLOT_ARM_L, StandardPoses.SLOT_ARM_R ->
            ARM_WIDTH_FRACTION to ARM_HEIGHT_FRACTION
        StandardPoses.SLOT_LEG_L, StandardPoses.SLOT_LEG_R ->
            LEG_WIDTH_FRACTION to LEG_HEIGHT_FRACTION
        else -> PART_WIDTH_FRACTION to PART_HEIGHT_FRACTION
    }

private fun vectorLibrary(memberDesignHeight: Double): CharacterAssetLibrary {
    val library = CharacterAssetLibrary()
    for (slot in StandardPoses.standardSlots()) {
        val (widthFraction, heightFraction) = partSizeFraction(slot.name)
        library.register(
            CharacterAsset(
                id = "part-${slot.name}",
                kind = CharacterAssetKind.VECTOR,
                sourcePath = "vector://${slot.name}",
                designWidth = memberDesignHeight * widthFraction,
                designHeight = memberDesignHeight * heightFraction,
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

private fun parseCast(raw: String): List<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun writePng(
    image: ImageBuffer,
    target: Path,
) {
    val buffered = BufferedImage(image.w, image.h, BufferedImage.TYPE_INT_ARGB)
    buffered.setRGB(0, 0, image.w, image.h, image.argb, 0, image.w)
    Files.createDirectories(target.parent)
    val written = ImageIO.write(buffered, "png", target.toFile())
    require(written) { "no PNG writer available for $target" }
}

private fun paramText(
    beatId: String,
    name: String,
    value: CardParamValue,
): String =
    when (value) {
        is CardParamValue.Text -> value.value
        is CardParamValue.IntValue -> value.value.toString()
        is CardParamValue.FloatValue -> value.value.toString()
        is CardParamValue.BoolValue -> value.value.toString()
        is CardParamValue.TextList, is CardParamValue.IntList, is CardParamValue.Pairs ->
            throw IllegalArgumentException(
                "cue $beatId: param '$name' must be a scalar value for a character card",
            )
    }
