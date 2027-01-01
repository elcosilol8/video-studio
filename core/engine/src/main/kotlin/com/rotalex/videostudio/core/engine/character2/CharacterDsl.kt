package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.scene.pull.NodeFn

/** Slot rest offsets as fractions of design height (y down, floor origin). */
private const val HEAD_Y_FRACTION: Double = -0.88
private const val TORSO_Y_FRACTION: Double = -0.62
private const val HIPS_Y_FRACTION: Double = -0.46
private const val ARM_X_FRACTION: Double = 0.17
private const val ARM_Y_FRACTION: Double = -0.66
private const val LEG_X_FRACTION: Double = 0.09
private const val LEG_Y_FRACTION: Double = -0.24
private const val DEFAULT_DESIGN_HEIGHT: Double = 900.0

/**
 * Declarative DSL for a multi-character scene (number 67 surface).
 *
 * The scene compiler DSL could declare a `character` layer but had no way
 * to declare a cast, skins, dialogue or acting; those lived only as
 * imperative setup code, which cannot be replayed for seek-pure rendering.
 * This DSL produces an immutable [CharacterSceneSpec] that can build a
 * fresh [SceneDirector] on demand — the factory shape [SeekableDirector]
 * needs — plus the render cast and pull node function.
 *
 * ```kotlin
 * val spec = characterScene {
 *     stage = Stage.VERTICAL
 *     character("ana") {
 *         seed = 7
 *         skin(baseSkin, outfitSkin)
 *         assets(library)
 *         slotPositions = standardSlotPositions(900.0)
 *         pixels = VectorShapeSource()
 *     }
 *     character("beto") { seed = 9; skin(baseSkin); assets(library)
 *         slotPositions = standardSlotPositions(900.0)
 *         pixels = VectorShapeSource() }
 *     dialogue {
 *         turn("ana", 0.0, 2.0, "Hola", EmotionState.HAPPY)
 *         turn("beto", 2.2, 4.0, "Hola Ana")
 *     }
 * }
 * val nodeFn = spec.nodeFn()
 * ```
 */

/** Immutable declaration of one cast member. */
public data class CharacterMemberSpec(
    public val id: String,
    public val displayName: String,
    public val designHeight: Double,
    public val seed: Long,
    public val situation: Situation,
    public val emotion: EmotionState,
    public val render: MemberRenderSpec,
    public val placement: CharacterPlacement?,
    public val lipSync: LipSyncTimeline?,
)

/** Immutable multi-character scene declaration. */
public class CharacterSceneSpec(
    public val stage: Stage,
    public val members: List<CharacterMemberSpec>,
    public val dialogue: List<DialogueTurn>,
    public val directorSeed: Long = 1L,
) {
    init {
        require(members.isNotEmpty()) { "scene needs at least one character" }
        require(members.distinctBy { it.id }.size == members.size) {
            "duplicate character ids: ${members.map { it.id }}"
        }
        val unknown = StandardPoses.unknownIds(StandardBehaviors.states())
        require(unknown.isEmpty()) { "standard poses missing for: $unknown" }
    }

    /**
     * Fresh director with fresh behaviour machines/faces. Safe to call per
     * seek; that is exactly what [seekableDirector] does.
     */
    public fun buildDirector(): SceneDirector {
        val characters =
            members.map { member ->
                SceneCharacter(
                    id = member.id,
                    displayName = member.displayName,
                    designHeight = member.designHeight,
                    skinStack = member.render.skinStack,
                    behavior = StandardBehaviors.machine(member.seed),
                    face =
                        ProceduralFace(
                            blinkSettings = BlinkSettings(seed = member.seed),
                            gazeSettings = GazeSettings(seed = member.seed),
                            breathingSettings = BreathingSettings(seed = member.seed),
                        ),
                    emotion = member.emotion,
                    situation = member.situation,
                )
            }
        val director = SceneDirector(stage, characters, seed = directorSeed)
        val placed = members.mapNotNull { it.placement }
        if (placed.size == members.size) {
            placed.forEach { director.place(it) }
        } else {
            director.autoBlock(members.map { it.id })
            placed.forEach { director.place(it) }
        }
        if (dialogue.isNotEmpty()) director.setDialogue(dialogue)
        for (member in members) {
            member.lipSync?.let { director.setLipSync(member.id, it) }
        }
        return director
    }

    public fun seekableDirector(
        quantumSeconds: Double = SeekableBehavior.DEFAULT_QUANTUM_SECONDS,
    ): SeekableDirector = SeekableDirector({ buildDirector() }, quantumSeconds)

    public fun cast(): Map<String, MemberRenderSpec> =
        members.associate { it.id to it.render }

    /** Pull node function rendering this scene, seek-pure. */
    public fun nodeFn(): NodeFn =
        multiCharacterNodeFn(seekableDirector(), cast(), stage)

    /** Dialogue/script problems, empty when the scene is well formed. */
    public fun validate(): List<String> =
        validateDialogue(dialogue, members.map { it.id }.toSet())
}

/**
 * Slot rest positions for the standard slot set at [designHeight],
 * origin at floor centre, y down (head above floor = negative y).
 */
public fun standardSlotPositions(designHeight: Double): Map<String, Point2> {
    require(designHeight > 0.0) { "design height must be positive" }
    val h = designHeight
    return mapOf(
        StandardPoses.SLOT_HEAD to Point2(0.0, HEAD_Y_FRACTION * h),
        StandardPoses.SLOT_TORSO to Point2(0.0, TORSO_Y_FRACTION * h),
        StandardPoses.SLOT_HIPS to Point2(0.0, HIPS_Y_FRACTION * h),
        StandardPoses.SLOT_ARM_L to Point2(-ARM_X_FRACTION * h, ARM_Y_FRACTION * h),
        StandardPoses.SLOT_ARM_R to Point2(ARM_X_FRACTION * h, ARM_Y_FRACTION * h),
        StandardPoses.SLOT_LEG_L to Point2(-LEG_X_FRACTION * h, LEG_Y_FRACTION * h),
        StandardPoses.SLOT_LEG_R to Point2(LEG_X_FRACTION * h, LEG_Y_FRACTION * h),
    )
}

@DslMarker
public annotation class CharacterSceneDsl

@CharacterSceneDsl
public class CharacterMemberBuilder(
    private val id: String,
) {
    public var displayName: String = id
    public var designHeight: Double = DEFAULT_DESIGN_HEIGHT
    public var seed: Long = 1L
    public var situation: Situation = Situation.IDLE
    public var emotion: EmotionState = EmotionState.NEUTRAL
    public var slots: List<CharacterSlot> = StandardPoses.standardSlots()
    public var slotPositions: Map<String, Point2> = emptyMap()
    public var pixels: CharacterPixelSource = VectorShapeSource()
    public var placement: CharacterPlacement? = null
    public var lipSync: LipSyncTimeline? = null

    private var skinStack: SkinStack? = null
    private var library: CharacterAssetLibrary? = null

    public fun skin(vararg layers: CharacterSkin) {
        require(layers.isNotEmpty()) { "skin needs at least one layer" }
        skinStack = SkinStack(layers.toList())
    }

    public fun assets(library: CharacterAssetLibrary) {
        this.library = library
    }

    public fun placeAt(
        x: Double,
        y: Double,
        scale: Double = 1.0,
        facing: Facing = Facing.FRONT,
        depth: Double = 0.0,
    ) {
        placement = CharacterPlacement(id, Point2(x, y), scale, facing, depth)
    }

    internal fun build(): CharacterMemberSpec {
        val stack = skinStack ?: error("character '$id' declares no skin")
        val assets = library ?: error("character '$id' declares no assets")
        val positions =
            slotPositions.ifEmpty { standardSlotPositions(designHeight) }
        return CharacterMemberSpec(
            id = id,
            displayName = displayName,
            designHeight = designHeight,
            seed = seed,
            situation = situation,
            emotion = emotion,
            render =
                MemberRenderSpec(
                    slots = slots,
                    library = assets,
                    skinStack = stack,
                    slotPositions = positions,
                    designHeight = designHeight,
                    pixelSource = pixels,
                ),
            placement = placement,
            lipSync = lipSync,
        )
    }
}

@CharacterSceneDsl
public class DialogueBuilder {
    private val turns = ArrayList<DialogueTurn>()

    /**
     * Adds a talking turn; use the [DialogueTurn] overload to declare a
     * non-talking [Situation] for the turn.
     */
    public fun turn(
        characterId: String,
        startSeconds: Double,
        endSeconds: Double,
        text: String = "",
        emotion: EmotionState = EmotionState.NEUTRAL,
    ) {
        turn(DialogueTurn(characterId, startSeconds, endSeconds, text, emotion))
    }

    /** Adds a fully declared turn, including its [Situation]. */
    public fun turn(turn: DialogueTurn) {
        turns.add(turn)
    }

    internal fun build(): List<DialogueTurn> = turns.toList()
}

@CharacterSceneDsl
public class CharacterSceneBuilder {
    public var stage: Stage = Stage.VERTICAL
    public var directorSeed: Long = 1L

    private val members = ArrayList<CharacterMemberSpec>()
    private var dialogue: List<DialogueTurn> = emptyList()

    public fun character(
        id: String,
        block: CharacterMemberBuilder.() -> Unit,
    ) {
        val builder = CharacterMemberBuilder(id)
        builder.block()
        members.add(builder.build())
    }

    public fun dialogue(block: DialogueBuilder.() -> Unit) {
        val builder = DialogueBuilder()
        builder.block()
        dialogue = builder.build()
    }

    internal fun build(): CharacterSceneSpec =
        CharacterSceneSpec(stage, members.toList(), dialogue, directorSeed)
}

/** Builds an immutable [CharacterSceneSpec] from the DSL. */
public fun characterScene(block: CharacterSceneBuilder.() -> Unit): CharacterSceneSpec {
    val builder = CharacterSceneBuilder()
    builder.block()
    return builder.build()
}
