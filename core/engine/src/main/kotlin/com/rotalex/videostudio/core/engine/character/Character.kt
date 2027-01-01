package com.rotalex.videostudio.core.engine.character

import kotlin.math.PI

/**
 * Evaluador de personaje completo: clip/estado + capas + constraints +
 * look-at + cara (visemas, expresión, blink, gaze) + respiración/idle.
 * Determinista: [evaluate] es función pura de t y de la configuración.
 */

data class CharacterFrame(
    val time: Double,
    val pose: Pose,
    val joints: Map<String, Joint>,
    val mouth: MouthShape,
    val expression: ExpressionParams,
    /** Apertura final del ojo: expresión * parpadeo, 0..1. */
    val eyeOpen: Double,
    val gazeYaw: Double,
    val gazePitch: Double,
    val idle: IdleMotion,
)

/**
 * Pose inputs for [CharacterEvaluator]: where the base pose comes from,
 * plus the layers and constraints applied on top of it.
 */
data class CharacterPoseConfig(
    val animator: AnimatorStateMachine? = null,
    val basePose: Pose = Pose.REST,
    val layers: List<PoseLayer> = emptyList(),
    val constraints: List<Constraint> = emptyList(),
    /**
     * Pure pose source (e.g. [SeekableAnimator.sample]). When present it
     * wins over [animator], whose imperative goTo history is not seekable;
     * with it, [CharacterEvaluator.evaluate] is a pure function of t in
     * any call order.
     */
    val poseSource: ((Double) -> Pose)? = null,
)

/** Face inputs for [CharacterEvaluator]: mouth, expression, gaze, blink. */
data class CharacterFaceConfig(
    val visemes: VisemeTrack? = null,
    val expressions: ExpressionTrack? = null,
    val gaze: GazeTrack? = null,
    val blink: BlinkConfig = BlinkConfig(),
    val lookAtTarget: Vec2? = null,
)

/** Idle inputs for [CharacterEvaluator]: breathing rate and depth. */
data class CharacterIdleConfig(
    val breathsPerMinute: Double = 13.0,
    val idleDepth: Double = 0.02,
)

class CharacterEvaluator(
    val rig: Rig,
    private val poseConfig: CharacterPoseConfig = CharacterPoseConfig(),
    private val faceConfig: CharacterFaceConfig = CharacterFaceConfig(),
    private val idleConfig: CharacterIdleConfig = CharacterIdleConfig(),
) {
    fun evaluate(t: Double): CharacterFrame {
        var pose =
            poseConfig.poseSource?.invoke(t) ?: poseConfig.animator?.sample(t)
                ?: poseConfig.basePose
        pose = applyLayers(pose, poseConfig.layers)

        val idle = idleAt(t, idleConfig.breathsPerMinute, idleConfig.idleDepth)
        // Respiración como capa aditiva sobre pecho/hombros si existen.
        val breathDelta = HashMap<String, Double>()
        if (rig.contains("chest")) breathDelta["chest"] = (idle.chestScale - 1.0) * 0.8
        if (rig.contains("spine")) breathDelta["spine"] = (idle.chestScale - 1.0) * 0.4
        pose = additivePose(pose, Pose(breathDelta, root = Vec2(idle.swayX, idle.headBob)))
        pose = pose.copy(rootAngle = pose.rootAngle + idle.swayAngle)

        val expr = faceConfig.expressions?.at(t) ?: Expression.NEUTRAL.params
        // Inclinación de cabeza de la expresión.
        if (rig.contains("head") && expr.headTilt != 0.0) {
            val cur = pose.angle("head", rig.bone("head").restAngle)
            pose = pose.withAngle("head", cur + expr.headTilt)
        }

        // Gaze: la cabeza sigue con retardo si no hay look-at explícito.
        var gazeYaw = 0.0
        var gazePitch = 0.0
        val gaze = faceConfig.gaze
        if (gaze != null) {
            val (gy, gp) = gaze.at(t)
            gazeYaw = gy
            gazePitch = gp
            if (faceConfig.lookAtTarget == null && rig.contains("head")) {
                val (hy, _) = gaze.headAt(t)
                val cur = pose.angle("head", rig.bone("head").restAngle)
                pose = pose.withAngle("head", cur + hy * 0.5)
            }
        }

        val lookAtTarget = faceConfig.lookAtTarget
        if (lookAtTarget != null && rig.contains("head")) {
            val r = rig.lookAt(pose, lookAtTarget)
            pose = r.pose
            gazeYaw = r.eyeYaw
            gazePitch = r.eyePitch
        }

        pose = rig.applyConstraints(pose, poseConfig.constraints)

        val eyeOpen =
            (expr.eyeOpen * blinkOpenAt(t, faceConfig.blink)).coerceIn(0.0, 1.0)
        return CharacterFrame(
            time = t,
            pose = pose,
            joints = rig.fk(pose),
            mouth = faceConfig.visemes?.mouthAt(t) ?: Viseme.REST.shape,
            expression = expr,
            eyeOpen = eyeOpen,
            gazeYaw = gazeYaw,
            gazePitch = gazePitch,
            idle = idle,
        )
    }
}

/** Poses preset para el humanoide de ejemplo (ángulos locales, radianes). */
object HumanoidPoses {
    private val d = PI / 180.0
    val idle: Pose =
        Pose(
            mapOf(
                "upperArmL" to -155 * d,
                "foreArmL" to -20 * d,
                "upperArmR" to -155 * d,
                "foreArmR" to -20 * d,
            ),
        )
    val wave: Pose =
        Pose(
            mapOf(
                "upperArmL" to -20 * d,
                "foreArmL" to -140 * d,
                "handL" to 20 * d,
                "head" to 8 * d,
            ),
        )
    val point: Pose =
        Pose(
            mapOf(
                "upperArmL" to -70 * d,
                "foreArmL" to -5 * d,
                "head" to -5 * d,
                "chest" to -6 * d,
            ),
        )
    val crouch: Pose =
        Pose(
            mapOf(
                "hips" to 60 * d,
                "thighL" to -120 * d,
                "shinL" to 110 * d,
                "thighR" to -120 * d,
                "shinR" to 110 * d,
                "spine" to 25 * d,
            ),
            root = Vec2(0.0, -0.55),
        )

    fun idleClip(): PoseClip =
        PoseClip(
            "idle",
            listOf(
                PoseKey(0.0, idle),
                PoseKey(1.4, idle.withAngles(mapOf("chest" to 2.5 * d, "head" to -3 * d))),
                PoseKey(2.8, idle),
            ),
            LoopMode.LOOP,
        )

    fun waveClip(): PoseClip =
        PoseClip(
            "wave",
            listOf(
                PoseKey(0.0, idle),
                PoseKey(0.35, wave),
                PoseKey(0.6, wave.withAngle("foreArmL", -115 * d)),
                PoseKey(0.85, wave),
                PoseKey(1.1, wave.withAngle("foreArmL", -115 * d)),
                PoseKey(1.5, idle),
            ),
            LoopMode.ONCE,
        )
}
