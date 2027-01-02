package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.character.BlinkConfig
import com.rotalex.videostudio.core.engine.character.CharacterEvaluator
import com.rotalex.videostudio.core.engine.character.CharacterFaceConfig
import com.rotalex.videostudio.core.engine.character.CharacterPoseConfig
import com.rotalex.videostudio.core.engine.character.CharacterRenderer
import com.rotalex.videostudio.core.engine.character.Expression
import com.rotalex.videostudio.core.engine.character.ExpressionKey
import com.rotalex.videostudio.core.engine.character.ExpressionTrack
import com.rotalex.videostudio.core.engine.character.GazeTarget
import com.rotalex.videostudio.core.engine.character.GazeTrack
import com.rotalex.videostudio.core.engine.character.HumanoidPoses
import com.rotalex.videostudio.core.engine.character.PoseClip
import com.rotalex.videostudio.core.engine.character.Rig
import com.rotalex.videostudio.core.engine.character.SeekableAnimator
import com.rotalex.videostudio.core.engine.character.Vec2
import com.rotalex.videostudio.core.engine.scene.pull.ImageBuffer
import com.rotalex.videostudio.core.engine.scene.pull.NodeDef
import com.rotalex.videostudio.core.engine.scene.pull.NodeFn

/** Node-param defaults for the `character` and `character_scene` kinds. */
private const val DEFAULT_SEED: Long = 42L
private const val DEFAULT_FPS: Double = 30.0
private const val DEFAULT_SCALE: Double = 90.0
private const val DEFAULT_ORIGIN_X: Double = 128.0
private const val DEFAULT_ORIGIN_Y: Double = 220.0
private val DEFAULT_BACKGROUND_ARGB: Int = 0xFF0A1128.toInt()

/** Idle gaze pattern: glance right, glance left, return to centre. */
private const val GAZE_FIRST_GLANCE_AT_SECONDS: Double = 2.4
private const val GAZE_SECOND_GLANCE_AT_SECONDS: Double = 4.8
private const val GAZE_RETURN_AT_SECONDS: Double = 7.2
private const val GAZE_RIGHT_YAW: Double = 0.35
private const val GAZE_RIGHT_PITCH: Double = -0.05
private const val GAZE_LEFT_YAW: Double = -0.3
private const val GAZE_LEFT_PITCH: Double = 0.08

private const val RGB_HEX_LENGTH: Int = 6
private const val ARGB_HEX_LENGTH: Int = 8
private const val HEX_RADIX: Int = 16
private const val OPAQUE_ALPHA_MASK: Long = 0xFF000000L

/*
 * Pull-graph wiring for characters (numbers 64-67).
 *
 * Before this file the character packages were unreachable: the scene DSL
 * declared a `character` layer kind with `rig`/`expression` params, but no
 * node function executed it, and the multi-character director produced
 * frame state nothing drew. Here:
 *
 * - [characterKindNodeFn] executes the DSL `character` kind from node
 *   params alone (rig, clip, expression, seed, scale, origin), seek-pure
 *   via [SeekableAnimator].
 * - [multiCharacterNodeFn] executes a whole cast: [SeekableDirector]
 *   acting + [StandardPoses] pose resolution + [CharacterRasterizer]
 *   skin compositing.
 * - [dispatchNodeFn] is the kind registry [com.rotalex.videostudio.core
 *   .engine.scene.pull.PullEvaluator] was missing: it routes by
 *   `node.kind` and fails loudly on an unregistered kind instead of
 *   rendering a placeholder that would be cached as truth.
 *
 * Every value that can change pixels comes from node params (captured by
 * the CAS key) or from immutable factory configuration.
 */

/** Routes pull evaluation by node kind; unknown kinds are hard errors. */
public fun dispatchNodeFn(byKind: Map<String, NodeFn>): NodeFn {
    require(byKind.isNotEmpty()) { "dispatch needs at least one kind" }
    val registry = byKind.toMap()
    return { node, inputs, frame, roi, ctx ->
        val fn =
            registry[node.kind]
                ?: throw IllegalArgumentException(
                    "no node function registered for kind '${node.kind}' " +
                        "(registered: ${registry.keys.sorted()})",
                )
        fn(node, inputs, frame, roi, ctx)
    }
}

/** Rig ids the `character` kind can instantiate from params alone. */
public object CharacterRigCatalog {
    public fun rigIds(): List<String> = listOf("humanoid")

    public fun rig(rigId: String): Rig =
        when (rigId) {
            "humanoid" -> {
                Rig.humanoid()
            }

            else -> {
                throw IllegalArgumentException(
                    "unknown rig '$rigId' (known: ${rigIds()})",
                )
            }
        }

    /** Animation clips addressable by the `clip` param, per rig. */
    public fun clip(
        rigId: String,
        clipId: String,
    ): PoseClip? =
        when (rigId to clipId) {
            "humanoid" to "idle" -> {
                HumanoidPoses.idleClip()
            }

            "humanoid" to "wave" -> {
                HumanoidPoses.waveClip()
            }

            "humanoid" to "none" -> {
                null
            }

            else -> {
                throw IllegalArgumentException(
                    "unknown clip '$clipId' for rig '$rigId' (known: idle, wave, none)",
                )
            }
        }
}

/**
 * Node function for the DSL `character` kind. Params:
 * `rig` (required, see [CharacterRigCatalog]), `expression` (neutral,
 * happy, sad, angry, surprised, fear, disgust, thinking), `clip` (idle,
 * wave, none), `seed`, `fps`, `timeOffset`, `scale`, `originX`, `originY`,
 * `background` (ARGB hex). Unknown rig/clip/expression values throw: a
 * misspelled param must never render (and cache) the wrong character.
 */
public fun characterKindNodeFn(): NodeFn =
    { node, _, frame, roi, _ ->
        val config = CharacterNodeConfig.from(node)
        val evaluator = buildCharacterEvaluator(config)
        val renderer =
            CharacterRenderer(
                scale = config.scale,
                origin = config.origin,
                background = config.background,
            )
        renderer.render(evaluator.evaluate(frame / config.fps + config.timeOffset), roi)
    }

/** Parsed `character` node params, with defaults already applied. */
private data class CharacterNodeConfig(
    val rigId: String,
    val expression: Expression,
    val clip: PoseClip?,
    val seed: Long,
    val fps: Double,
    val timeOffset: Double,
    val scale: Double,
    val origin: Vec2,
    val background: Int,
) {
    companion object {
        fun from(node: NodeDef): CharacterNodeConfig {
            val params = node.params
            val rigId =
                params["rig"]
                    ?: throw IllegalArgumentException(
                        "character node '${node.id}' is missing required param 'rig'",
                    )
            val fps = params.doubleParam("fps", DEFAULT_FPS)
            require(fps > 0.0) { "fps must be positive: $fps" }
            return CharacterNodeConfig(
                rigId = rigId,
                expression = parseExpression(params),
                clip = CharacterRigCatalog.clip(rigId, params["clip"] ?: "idle"),
                seed = params["seed"]?.toLongOrNull() ?: DEFAULT_SEED,
                fps = fps,
                timeOffset = params.doubleParam("timeOffset", 0.0),
                scale = params.doubleParam("scale", DEFAULT_SCALE),
                origin =
                    Vec2(
                        params.doubleParam("originX", DEFAULT_ORIGIN_X),
                        params.doubleParam("originY", DEFAULT_ORIGIN_Y),
                    ),
                background =
                    params["background"]?.let { parseArgb(it) } ?: DEFAULT_BACKGROUND_ARGB,
            )
        }

        private fun parseExpression(params: Map<String, String>): Expression {
            val expressionName = (params["expression"] ?: "neutral").uppercase()
            return Expression.entries.firstOrNull { it.name == expressionName }
                ?: throw IllegalArgumentException(
                    "unknown expression '${params["expression"]}' " +
                        "(known: ${Expression.entries.map { it.name.lowercase() }})",
                )
        }
    }
}

/** Numeric node param, falling back to [default] when absent or unparsable. */
private fun Map<String, String>.doubleParam(
    name: String,
    default: Double,
): Double = this[name]?.toDoubleOrNull() ?: default

/** Seek-pure evaluator for one parsed `character` node. */
private fun buildCharacterEvaluator(config: CharacterNodeConfig): CharacterEvaluator {
    val animator =
        config.clip?.let {
            SeekableAnimator(
                states = mapOf(it.name to it),
                initial = it.name,
            )
        }
    return CharacterEvaluator(
        rig = CharacterRigCatalog.rig(config.rigId),
        poseConfig =
            CharacterPoseConfig(
                basePose = HumanoidPoses.idle,
                poseSource = animator?.let { a -> { t: Double -> a.sample(t) } },
            ),
        faceConfig =
            CharacterFaceConfig(
                expressions =
                    ExpressionTrack(listOf(ExpressionKey(0.0, config.expression))),
                gaze =
                    GazeTrack(
                        targets =
                            listOf(
                                GazeTarget(0.0, 0.0, 0.0),
                                GazeTarget(
                                    GAZE_FIRST_GLANCE_AT_SECONDS,
                                    GAZE_RIGHT_YAW,
                                    GAZE_RIGHT_PITCH,
                                ),
                                GazeTarget(
                                    GAZE_SECOND_GLANCE_AT_SECONDS,
                                    GAZE_LEFT_YAW,
                                    GAZE_LEFT_PITCH,
                                ),
                                GazeTarget(GAZE_RETURN_AT_SECONDS, 0.0, 0.0),
                            ),
                        seed = config.seed,
                    ),
                blink = BlinkConfig(seed = config.seed),
            ),
    )
}

/**
 * Node function for a multi-character scene. [director] must be seekable
 * (see [SeekableDirector]) so chunked/parallel rendering matches linear
 * rendering pixel for pixel. Params: `fps`, `timeOffset`, `background`
 * (ARGB hex). Cast render specs are immutable factory configuration; the
 * acting itself is a pure function of frame.
 */
public fun multiCharacterNodeFn(
    director: SeekableDirector,
    cast: Map<String, MemberRenderSpec>,
    stage: Stage,
): NodeFn {
    require(cast.isNotEmpty()) { "multi-character node needs a cast" }
    val castCopy = LinkedHashMap(cast)
    return { node, _, frame, roi, _ ->
        val fps = node.params.doubleParam("fps", DEFAULT_FPS)
        require(fps > 0.0) { "fps must be positive: $fps" }
        val timeOffset = node.params.doubleParam("timeOffset", 0.0)
        val background =
            node.params["background"]?.let { parseArgb(it) } ?: DEFAULT_BACKGROUND_ARGB
        val timeSeconds = frame / fps + timeOffset
        val sceneFrame = director.frameAt(timeSeconds)
        val placements = HashMap<String, CharacterPlacement>()
        val poses = HashMap<String, CharacterPose>()
        val orderedMembers = ArrayList<Pair<String, MemberRenderSpec>>()
        for (characterFrame in sceneFrame.characters) {
            val spec =
                castCopy[characterFrame.characterId]
                    ?: throw IllegalArgumentException(
                        "director character '${characterFrame.characterId}' " +
                            "has no render spec (cast: ${castCopy.keys.sorted()})",
                    )
            placements[characterFrame.characterId] = characterFrame.placement
            poses[characterFrame.characterId] =
                StandardPoses.resolveStep(characterFrame.behavior)
            orderedMembers.add(characterFrame.characterId to spec)
        }
        CharacterRasterizer
            .render(
                CharacterRasterRequest(
                    members = orderedMembers,
                    placements = placements,
                    poses = poses,
                    stage = stage,
                    roi = roi,
                    backgroundArgb = background,
                    timeSeconds = timeSeconds,
                ),
            ).image
    }
}

/** Parses `AARRGGBB`, `#AARRGGBB` or `RRGGBB` (opaque) hex colours. */
public fun parseArgb(text: String): Int {
    val cleaned = text.trim().removePrefix("#")
    require(cleaned.length == RGB_HEX_LENGTH || cleaned.length == ARGB_HEX_LENGTH) {
        "colour must be RRGGBB or AARRGGBB hex: '$text'"
    }
    val value =
        cleaned.toLongOrNull(HEX_RADIX)
            ?: throw IllegalArgumentException("colour is not hex: '$text'")
    return if (cleaned.length == RGB_HEX_LENGTH) {
        (OPAQUE_ALPHA_MASK or value).toInt()
    } else {
        value.toInt()
    }
}

/** Convenience: an all-background image, for empty-cast guards in tests. */
public fun solidImage(
    width: Int,
    height: Int,
    argb: Int,
): ImageBuffer = ImageBuffer(width, height, IntArray(width * height) { argb })
