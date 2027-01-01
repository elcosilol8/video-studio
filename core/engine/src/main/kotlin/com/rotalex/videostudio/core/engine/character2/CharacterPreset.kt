package com.rotalex.videostudio.core.engine.character2

/**
 * Character as a preset category (ideas 64-67 wiring): a
 * declarative preset — identity, skin stack, slots, dialogue,
 * lip-sync — evaluated as a pure `seek(frame)` function into a
 * draw list any renderer (Compose/Skia today, HTML backend
 * later) can consume. Rig/IK (64), assets/skins (65), lip-sync
 * (66) and behaviours (67) stay in their modules; this is the
 * contract that makes them one usable preset.
 *
 * [CharacterDrawCommand] is one draw instruction of a resolved
 * character frame.
 */
public sealed interface CharacterDrawCommand {
    public val drawOrder: Int

    /** A resolved skin part (vector/PNG-alpha/video-alpha asset). */
    public data class Part(
        override val drawOrder: Int,
        val slotName: String,
        val assetId: String,
        val kind: CharacterAssetKind,
        val bounds: Rect2,
        val opacity: Double,
        val flipX: Boolean,
    ) : CharacterDrawCommand

    /** Procedural face parameters for the frame. */
    public data class Face(
        override val drawOrder: Int,
        val blinkClosure: Double,
        val gazeDirection: Point2,
        val headTiltDegrees: Double,
        val headBobPixels: Double,
    ) : CharacterDrawCommand

    /** Mouth shape from lip-sync viseme weights. */
    public data class Mouth(
        override val drawOrder: Int,
        val shape: MouthShape,
        val speaking: Boolean,
    ) : CharacterDrawCommand
}

/** Resolved character frame: state plus renderer-ready draw list. */
public data class CharacterPresetFrame(
    val frameIndex: Int,
    val timeSeconds: Double,
    val state: CharacterFrameState,
    val drawList: List<CharacterDrawCommand>,
)

/**
 * A complete character preset. [seek] is deterministic: the
 * same frame always resolves identically, because evaluation
 * replays behaviour stepping from frame 0 at the preset fps
 * instead of depending on call order.
 */
@Suppress("LongParameterList") // declarative preset config, built through the DSL
public class CharacterPreset(
    public val id: String,
    public val displayName: String,
    public val stage: Stage = Stage.VERTICAL,
    public val designHeight: Double = DEFAULT_DESIGN_HEIGHT,
    public val slots: List<CharacterSlot>,
    public val library: CharacterAssetLibrary,
    public val skinStack: SkinStack,
    public val placement: CharacterPlacement,
    public val dialogue: List<DialogueTurn> = emptyList(),
    public val lipSync: LipSyncTimeline? = null,
    public val seed: Long = 1L,
) {
    init {
        require(id.isNotBlank()) { "preset id must not be blank" }
        require(placement.characterId == id) { "placement must target the preset character" }
    }

    /** Resolved frame at [frameIndex] and [fps]; pure in (frame, fps). */
    public fun seek(
        frameIndex: Int,
        fps: Int = DEFAULT_FPS,
    ): CharacterPresetFrame {
        require(frameIndex >= 0) { "frameIndex must not be negative" }
        require(fps > 0) { "fps must be positive" }
        val director = newDirector()
        var state = director.evaluateAt(0.0)
        for (frame in 1..frameIndex) {
            state = director.evaluateAt(frame.toDouble() / fps)
        }
        val character = state.characters.single { it.characterId == id }
        return CharacterPresetFrame(
            frameIndex = frameIndex,
            timeSeconds = frameIndex.toDouble() / fps,
            state = character,
            drawList = drawList(character),
        )
    }

    /** Preset-contract parameters naming this preset in a scene cue. */
    public fun toCardParams(): Map<String, String> =
        mapOf(
            "character" to id,
            "characterSkin" to
                skinStack
                    .resolve()
                    .keys
                    .sorted()
                    .joinToString(","),
            "characterSeed" to seed.toString(),
        )

    private fun newDirector(): SceneDirector {
        val character =
            SceneCharacter(
                id = id,
                displayName = displayName,
                designHeight = designHeight,
                skinStack = skinStack,
                behavior = StandardBehaviors.machine(seed),
                face = ProceduralFace(idleSeed = seed),
            )
        val director = SceneDirector(stage, listOf(character), seed)
        director.place(placement)
        if (dialogue.isNotEmpty()) director.setDialogue(dialogue)
        lipSync?.let { director.setLipSync(id, it) }
        return director
    }

    private fun drawList(state: CharacterFrameState): List<CharacterDrawCommand> {
        val parts =
            resolveSkinParts(skinStack, slots, library).map { part ->
                CharacterDrawCommand.Part(
                    drawOrder = part.slot.drawOrder,
                    slotName = part.slot.name,
                    assetId = part.asset.id,
                    kind = part.asset.kind,
                    bounds =
                        partBounds(
                            part,
                            Point2(
                                state.bounds.x + state.bounds.width / 2,
                                state.bounds.y + state.bounds.height / 2,
                            ),
                        ),
                    opacity = part.attachment.opacity,
                    flipX = part.attachment.flipX,
                )
            }
        val face =
            CharacterDrawCommand.Face(
                drawOrder = FACE_DRAW_ORDER,
                blinkClosure = state.face.blinkClosure,
                gazeDirection = state.face.gazeDirection,
                headTiltDegrees = state.face.headTiltDegrees,
                headBobPixels = state.face.headBobPixels,
            )
        val mouth =
            CharacterDrawCommand.Mouth(
                drawOrder = MOUTH_DRAW_ORDER,
                shape = state.mouth,
                speaking = state.speaking,
            )
        return (parts + face + mouth).sortedBy { it.drawOrder }
    }

    public companion object {
        public const val DEFAULT_FPS: Int = 30
        public const val DEFAULT_DESIGN_HEIGHT: Double = 900.0
        private const val FACE_DRAW_ORDER: Int = 90
        private const val MOUTH_DRAW_ORDER: Int = 91
    }
}

/** DSL builder for [CharacterPreset]; the final Kotlin DSL surface. */
public class CharacterPresetBuilder(
    private val id: String,
    private val displayName: String,
) {
    public var stage: Stage = Stage.VERTICAL
    public var designHeight: Double = CharacterPreset.DEFAULT_DESIGN_HEIGHT
    public var seed: Long = 1L
    private val slots = mutableListOf<CharacterSlot>()
    private val library = CharacterAssetLibrary()
    private var skinStack: SkinStack? = null
    private var placement: CharacterPlacement? = null
    private val dialogue = mutableListOf<DialogueTurn>()
    private var lipSync: LipSyncTimeline? = null

    public fun slot(
        name: String,
        defaultAssetId: String? = null,
        drawOrder: Int = 0,
        required: Boolean = false,
    ) {
        slots += CharacterSlot(name, defaultAssetId, required, drawOrder)
    }

    public fun asset(asset: CharacterAsset) {
        library.register(asset)
    }

    public fun skin(stack: SkinStack) {
        skinStack = stack
    }

    public fun place(
        position: Point2,
        scale: Double = 1.0,
        facing: Facing = Facing.FRONT,
    ) {
        placement = CharacterPlacement(id, position, scale, facing)
    }

    public fun says(
        startSeconds: Double,
        endSeconds: Double,
        text: String,
        emotion: EmotionState = EmotionState.NEUTRAL,
    ) {
        dialogue += DialogueTurn(id, startSeconds, endSeconds, text, emotion)
    }

    public fun lipSync(timeline: LipSyncTimeline) {
        lipSync = timeline
    }

    public fun build(): CharacterPreset =
        CharacterPreset(
            id = id,
            displayName = displayName,
            stage = stage,
            designHeight = designHeight,
            slots = slots.toList(),
            library = library,
            skinStack = requireNotNull(skinStack) { "character preset '$id' needs a skin" },
            placement =
                placement ?: CharacterPlacement(
                    characterId = id,
                    position = Point2(stage.width / 2, stage.floorY),
                ),
            dialogue = dialogue.toList(),
            lipSync = lipSync,
            seed = seed,
        )
}

/** Builds a [CharacterPreset] with the DSL. */
public fun characterPreset(
    id: String,
    displayName: String,
    block: CharacterPresetBuilder.() -> Unit,
): CharacterPreset = CharacterPresetBuilder(id, displayName).apply(block).build()
