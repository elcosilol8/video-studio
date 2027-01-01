package com.rotalex.videostudio.core.engine.character2

import com.rotalex.videostudio.core.engine.character.BlinkConfig
import com.rotalex.videostudio.core.engine.character.CharacterEvaluator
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
import com.rotalex.videostudio.core.engine.scene.pull.NodeFn

/**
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
            "humanoid" -> Rig.humanoid()
            else ->
                throw IllegalArgumentException(
                    "unknown rig '$rigId' (known: ${rigIds()})",
                )
        }

    /** Animation clips addressable by the `clip` param, per rig. */
    public fun clip(
        rigId: String,
        clipId: String,
    ): PoseClip? =
        when (rigId to clipId) {
            "humanoid" to "idle" -> HumanoidPoses.idleClip()
            "humanoid" to "wave" -> HumanoidPoses.waveClip()
            "humanoid" to "none" -> null
            else ->
                throw IllegalArgumentException(
                    "unknown clip '$clipId' for rig '$rigId' (known: idle, wave, none)",
                )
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
        val params = node.params
        val rigId =
            params["rig"]
                ?: throw IllegalArgumentException(
                    "character node '${node.id}' is missing required param 'rig'",
                )
        val expressionName = (params["expression"] ?: "neutral").uppercase()
        val expression =
            Expression.entries.firstOrNull { it.name == expressionName }
                ?: throw IllegalArgumentException(
                    "unknown expression '${params["expression"]}' " +
                        "(known: ${Expression.entries.map { it.name.lowercase() }})",
                )
        val clip = CharacterRigCatalog.clip(rigId, params["clip"] ?: "idle")
        val seed = params["seed"]?.toLongOrNull() ?: 42L
        val fps = params["fps"]?.toDoubleOrNull() ?: 30.0
        require(fps > 0.0) { "fps must be positive: $fps" }
        val timeOffset = params["timeOffset"]?.toDoubleOrNull() ?: 0.0
        val scale = params["scale"]?.toDoubleOrNull() ?: 90.0
        val origin =
            Vec2(
                params["originX"]?.toDoubleOrNull() ?: 128.0,
                params["originY"]?.toDoubleOrNull() ?: 220.0,
            )
        val background =
            params["background"]?.let { parseArgb(it) } ?: 0xFF0A1128.toInt()

        val animator =
            clip?.let {
                SeekableAnimator(
                    states = mapOf(it.name to it),
                    initial = it.name,
                )
            }
        val evaluator =
            CharacterEvaluator(
                rig = CharacterRigCatalog.rig(rigId),
                poseSource = animator?.let { a -> { t: Double -> a.sample(t) } },
                basePose = HumanoidPoses.idle,
                expressions =
                    ExpressionTrack(listOf(ExpressionKey(0.0, expression))),
                gaze =
                    GazeTrack(
                        targets =
                            listOf(
                                GazeTarget(0.0, 0.0, 0.0),
                                GazeTarget(2.4, 0.35, -0.05),
                                GazeTarget(4.8, -0.3, 0.08),
                                GazeTarget(7.2, 0.0, 0.0),
                            ),
                        seed = seed,
                    ),
                blink = BlinkConfig(seed = seed),
            )
        val renderer =
            CharacterRenderer(scale = scale, origin = origin, background = background)
        renderer.render(evaluator.evaluate(frame / fps + timeOffset), roi)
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
        val fps = node.params["fps"]?.toDoubleOrNull() ?: 30.0
        require(fps > 0.0) { "fps must be positive: $fps" }
        val timeOffset = node.params["timeOffset"]?.toDoubleOrNull() ?: 0.0
        val background =
            node.params["background"]?.let { parseArgb(it) } ?: 0xFF0A1128.toInt()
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
                members = orderedMembers,
                placements = placements,
                poses = poses,
                stage = stage,
                roi = roi,
                backgroundArgb = background,
                timeSeconds = timeSeconds,
            ).image
    }
}

/** Parses `AARRGGBB`, `#AARRGGBB` or `RRGGBB` (opaque) hex colours. */
public fun parseArgb(text: String): Int {
    val cleaned = text.trim().removePrefix("#")
    require(cleaned.length == 6 || cleaned.length == 8) {
        "colour must be RRGGBB or AARRGGBB hex: '$text'"
    }
    val value =
        cleaned.toLongOrNull(16)
            ?: throw IllegalArgumentException("colour is not hex: '$text'")
    return if (cleaned.length == 6) {
        (0xFF000000L or value).toInt()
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
