package com.rotalex.videostudio.core.engine.platform

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Number 102 — character rig: 2D skeleton, forward/inverse kinematics,
 * pose blending and deterministic animation clips (deepens ideas 65-67
 * without touching the design package's character2 code).
 *
 * Library-first note (docs/numero-102.md): Spine runtimes require an editor
 * license for distribution; Rive runtimes are MIT but need .riv files from
 * their editor and a native core. Neither gives a pure-Kotlin seek(t)
 * skeleton the deterministic renderer can sample, so the rig math lives
 * here behind plain data types; a Rive/Spine importer can target the same
 * [Skeleton]/[AnimationClip] shapes later.
 *
 * Coordinates: x right, y up, angles in degrees counter-clockwise from +x.
 * A pose is a pure function of time; sampling never mutates the clip.
 */

/** Immutable 2D vector. */
public data class Vec2(
    public val x: Double,
    public val y: Double,
) {
    public operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    public operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    public operator fun times(scale: Double): Vec2 = Vec2(x * scale, y * scale)

    public operator fun div(scale: Double): Vec2 {
        platformRequire(scale != 0.0, "vec.div_zero", "division by zero")
        return Vec2(x / scale, y / scale)
    }

    public fun length(): Double = hypot(x, y)

    public fun lengthSquared(): Double = x * x + y * y

    public fun normalized(): Vec2 {
        val length = length()
        return if (length < 1e-12) ZERO else this / length
    }

    public fun dot(other: Vec2): Double = x * other.x + y * other.y

    public fun cross(other: Vec2): Double = x * other.y - y * other.x

    public fun angleDegrees(): Double = atan2(y, x) * 180.0 / PI

    public fun rotated(degrees: Double): Vec2 {
        val radians = degrees * PI / 180.0
        val c = cos(radians)
        val s = sin(radians)
        return Vec2(x * c - y * s, x * s + y * c)
    }

    public fun distanceTo(other: Vec2): Double = (this - other).length()

    public fun lerpTo(
        other: Vec2,
        t: Double,
    ): Vec2 = Vec2(lerp(x, other.x, t), lerp(y, other.y, t))

    public fun perpendicular(): Vec2 = Vec2(-y, x)

    public companion object {
        public val ZERO: Vec2 = Vec2(0.0, 0.0)

        public fun fromAngleDegrees(
            degrees: Double,
            length: Double,
        ): Vec2 {
            val radians = degrees * PI / 180.0
            return Vec2(cos(radians) * length, sin(radians) * length)
        }
    }
}

/** Normalizes an angle to (-180, 180]. */
public fun normalizeAngleDegrees(degrees: Double): Double {
    var result = degrees % 360.0
    if (result <= -180.0) result += 360.0
    if (result > 180.0) result -= 360.0
    return result
}

/** Shortest signed rotation from [fromDegrees] to [toDegrees], in (-180, 180]. */
public fun angleDeltaDegrees(
    fromDegrees: Double,
    toDegrees: Double,
): Double = normalizeAngleDegrees(toDegrees - fromDegrees)

/** Interpolates angles along the shortest arc. */
public fun lerpAngleDegrees(
    fromDegrees: Double,
    toDegrees: Double,
    t: Double,
): Double = normalizeAngleDegrees(fromDegrees + angleDeltaDegrees(fromDegrees, toDegrees) * clamp01(t))

/** Clamps [degrees] relative to [restDegrees] within [minOffset, maxOffset]. */
public fun clampJointAngle(
    degrees: Double,
    restDegrees: Double,
    minOffset: Double,
    maxOffset: Double,
): Double {
    platformRequire(minOffset <= maxOffset, "joint.limits", "min offset above max offset")
    val offset = angleDeltaDegrees(restDegrees, degrees)
    return normalizeAngleDegrees(restDegrees + clampDouble(offset, minOffset, maxOffset))
}

/** One bone: parent, length, rest angle and joint limits relative to rest. */
public data class Bone(
    public val id: String,
    public val parentId: String?,
    public val length: Double,
    public val restAngleDegrees: Double,
    public val minOffsetDegrees: Double,
    public val maxOffsetDegrees: Double,
    public val stiffness: Double,
) {
    init {
        PlatformIds.requireValid(id, "bone")
        platformRequire(length > 0, "bone.length", "bone '$id' length must be positive")
        platformRequire(minOffsetDegrees <= 0 && maxOffsetDegrees >= 0, "bone.limits", "bone '$id' limits must include rest")
        platformRequire(stiffness in 0.0..1.0, "bone.stiffness", "stiffness must be 0..1")
    }

    public fun clampAngle(degrees: Double): Double = clampJointAngle(degrees, restAngleDegrees, minOffsetDegrees, maxOffsetDegrees)
}

/** A skeleton: bones in parent-before-child order, validated as a tree. */
public class Skeleton(
    bones: List<Bone>,
    public val rootPosition: Vec2 = Vec2.ZERO,
) {
    public val bones: List<Bone> = bones.toList()
    private val byId: Map<String, Bone> = bones.associateBy { it.id }

    init {
        platformRequire(bones.isNotEmpty(), "skeleton.empty", "skeleton needs at least one bone")
        platformRequire(byId.size == bones.size, "skeleton.duplicate", "duplicate bone id")
        val seen = HashSet<String>()
        for (bone in bones) {
            if (bone.parentId != null) {
                platformRequire(bone.parentId in seen, "skeleton.order", "parent '${bone.parentId}' of '${bone.id}' must come first")
            }
            seen.add(bone.id)
        }
        platformRequire(bones.count { it.parentId == null } == 1, "skeleton.root", "skeleton needs exactly one root bone")
    }

    public fun bone(id: String): Bone = byId[id] ?: throw PlatformException("skeleton.unknown_bone", "unknown bone '$id'")

    public fun find(id: String): Bone? = byId[id]

    public fun childrenOf(id: String): List<Bone> = bones.filter { it.parentId == id }

    public fun root(): Bone = bones.first { it.parentId == null }

    /** Depth of a bone (root = 0). */
    public fun depthOf(id: String): Int {
        var depth = 0
        var current = bone(id)
        while (current.parentId != null) {
            depth++
            current = bone(current.parentId)
        }
        return depth
    }

    /** Ancestor chain from root to [id], inclusive. */
    public fun chainTo(id: String): List<Bone> {
        val chain = ArrayList<Bone>()
        var current: Bone? = bone(id)
        while (current != null) {
            chain.add(current)
            current = current.parentId?.let { bone(it) }
        }
        return chain.reversed()
    }

    /** Total reach from root to the tip of [id] when fully extended. */
    public fun reachTo(id: String): Double = chainTo(id).sumOf { it.length }
}

/** A pose: world-space joint angles per bone id (degrees). Missing = rest. */
public data class Pose(
    public val anglesDegrees: Map<String, Double>,
    public val rootOffset: Vec2 = Vec2.ZERO,
) {
    public fun angleOf(bone: Bone): Double = anglesDegrees[bone.id] ?: bone.restAngleDegrees

    public fun withAngle(
        boneId: String,
        degrees: Double,
    ): Pose = copy(anglesDegrees = anglesDegrees + (boneId to degrees))

    public fun withoutBone(boneId: String): Pose = copy(anglesDegrees = anglesDegrees - boneId)
}

/** Solved world transform of one bone: start point, end point, world angle. */
public data class BoneTransform(
    public val boneId: String,
    public val start: Vec2,
    public val end: Vec2,
    public val worldAngleDegrees: Double,
) {
    public fun midpoint(): Vec2 = start.lerpTo(end, 0.5)

    public fun pointAt(t: Double): Vec2 = start.lerpTo(end, clamp01(t))
}

/**
 * Forward kinematics. Pose angles are local (relative to the parent's world
 * angle) unless a bone has no parent; joint limits are enforced by clamping
 * each local angle against its rest offset before composing.
 */
public fun forwardKinematics(
    skeleton: Skeleton,
    pose: Pose,
): Map<String, BoneTransform> {
    val transforms = LinkedHashMap<String, BoneTransform>()
    for (bone in skeleton.bones) {
        val localAngle = bone.clampAngle(pose.angleOf(bone))
        val parent = bone.parentId?.let { transforms.getValue(it) }
        val worldAngle =
            if (parent == null) {
                localAngle
            } else {
                normalizeAngleDegrees(
                    parent.worldAngleDegrees + angleDeltaDegrees(bone.restAngleDegrees, localAngle) + restRelativeOffset(skeleton, bone),
                )
            }
        val start = parent?.end ?: (skeleton.rootPosition + pose.rootOffset)
        val end = start + Vec2.fromAngleDegrees(worldAngle, bone.length)
        transforms[bone.id] = BoneTransform(bone.id, start, end, worldAngle)
    }
    return transforms
}

private fun restRelativeOffset(
    skeleton: Skeleton,
    bone: Bone,
): Double {
    val parent = bone.parentId?.let { skeleton.bone(it) } ?: return 0.0
    return angleDeltaDegrees(parent.restAngleDegrees, bone.restAngleDegrees)
}

/** World position of a bone tip under [pose]. */
public fun jointPosition(
    skeleton: Skeleton,
    pose: Pose,
    boneId: String,
): Vec2 = forwardKinematics(skeleton, pose).getValue(boneId).end

/** Bounding box of all bone endpoints under [pose]. */
public data class Bounds2(
    public val min: Vec2,
    public val max: Vec2,
) {
    public val width: Double get() = max.x - min.x
    public val height: Double get() = max.y - min.y
    public val center: Vec2 get() = Vec2((min.x + max.x) / 2, (min.y + max.y) / 2)

    public fun contains(point: Vec2): Boolean = point.x in min.x..max.x && point.y in min.y..max.y

    public fun expandedBy(margin: Double): Bounds2 = Bounds2(Vec2(min.x - margin, min.y - margin), Vec2(max.x + margin, max.y + margin))

    public fun union(other: Bounds2): Bounds2 =
        Bounds2(
            Vec2(minOf(min.x, other.min.x), minOf(min.y, other.min.y)),
            Vec2(maxOf(max.x, other.max.x), maxOf(max.y, other.max.y)),
        )
}

public fun poseBounds(
    skeleton: Skeleton,
    pose: Pose,
): Bounds2 {
    val transforms = forwardKinematics(skeleton, pose).values
    val points = transforms.flatMap { listOf(it.start, it.end) }
    return Bounds2(
        Vec2(points.minOf { it.x }, points.minOf { it.y }),
        Vec2(points.maxOf { it.x }, points.maxOf { it.y }),
    )
}

/** Result of two-bone IK: local angles for the two bones and reach status. */
public data class TwoBoneIkResult(
    public val firstAngleDegrees: Double,
    public val secondAngleDegrees: Double,
    public val reachedTarget: Boolean,
    public val endEffector: Vec2,
)

/**
 * Analytic two-bone IK (law of cosines). [bendSign] picks elbow direction
 * (+1 counter-clockwise, -1 clockwise). Unreachable targets clamp to full
 * extension toward the target; targets inside the dead zone clamp to the
 * closest folded position. Angles returned are world angles for the first
 * bone and local-rest-relative for the second, matching [Pose] semantics
 * when the first bone's parent is the root chain already solved by caller.
 */
public fun solveTwoBoneIk(
    origin: Vec2,
    firstLength: Double,
    secondLength: Double,
    target: Vec2,
    bendSign: Int,
): TwoBoneIkResult {
    platformRequire(firstLength > 0 && secondLength > 0, "ik.length", "bone lengths must be positive")
    platformRequire(bendSign == 1 || bendSign == -1, "ik.bend", "bend sign must be +1 or -1")
    val toTarget = target - origin
    val distance = toTarget.length()
    val maxReach = firstLength + secondLength
    val minReach = abs(firstLength - secondLength)
    val clampedDistance = clampDouble(distance, minReach + 1e-9, maxReach - 1e-9)
    val targetAngle = if (distance < 1e-12) 0.0 else toTarget.angleDegrees()
    val cosElbow =
        clampDouble(
            (firstLength * firstLength + secondLength * secondLength - clampedDistance * clampedDistance) /
                (2 * firstLength * secondLength),
            -1.0,
            1.0,
        )
    val elbowInterior = acos(cosElbow) * 180.0 / PI
    val cosShoulder =
        clampDouble(
            (firstLength * firstLength + clampedDistance * clampedDistance - secondLength * secondLength) /
                (2 * firstLength * clampedDistance),
            -1.0,
            1.0,
        )
    val shoulderOffset = acos(cosShoulder) * 180.0 / PI
    val firstAngle = normalizeAngleDegrees(targetAngle + bendSign * shoulderOffset)
    val elbowPoint = origin + Vec2.fromAngleDegrees(firstAngle, firstLength)
    val clampedTarget = origin + Vec2.fromAngleDegrees(targetAngle, clampedDistance)
    val secondWorldAngle = (clampedTarget - elbowPoint).angleDegrees()
    val secondAngle = normalizeAngleDegrees(secondWorldAngle)
    val endEffector = elbowPoint + Vec2.fromAngleDegrees(secondWorldAngle, secondLength)
    return TwoBoneIkResult(
        firstAngleDegrees = firstAngle,
        secondAngleDegrees = secondAngle,
        reachedTarget = distance in minReach..maxReach,
        endEffector = endEffector,
    )
}

/**
 * FABRIK iteration for chains of any length. Deterministic: fixed iteration
 * cap, no randomness. Returns joint positions from base to tip.
 */
public fun solveFabrik(
    base: Vec2,
    lengths: List<Double>,
    initialJoints: List<Vec2>,
    target: Vec2,
    maxIterations: Int = 32,
    tolerance: Double = 0.001,
): List<Vec2> {
    platformRequire(lengths.isNotEmpty(), "fabrik.lengths", "chain needs at least one segment")
    platformRequire(initialJoints.size == lengths.size + 1, "fabrik.joints", "joints must be lengths+1")
    platformRequire(lengths.all { it > 0 }, "fabrik.lengths", "segment lengths must be positive")
    val joints = initialJoints.toMutableList()
    val totalReach = lengths.sum()
    if (base.distanceTo(target) >= totalReach) {
        val direction = (target - base).normalized()
        var cursor = base
        joints[0] = base
        for (i in lengths.indices) {
            cursor += direction * lengths[i]
            joints[i + 1] = cursor
        }
        return joints
    }
    repeat(maxIterations) {
        if (joints.last().distanceTo(target) <= tolerance) return joints
        joints[joints.lastIndex] = target
        for (i in lengths.lastIndex downTo 0) {
            val direction = (joints[i] - joints[i + 1]).normalized()
            joints[i] = joints[i + 1] + direction * lengths[i]
        }
        joints[0] = base
        for (i in lengths.indices) {
            val direction = (joints[i + 1] - joints[i]).normalized()
            joints[i + 1] = joints[i] + direction * lengths[i]
        }
    }
    return joints
}

/** Blends two poses bone by bone along the shortest arc. */
public fun blendPoses(
    a: Pose,
    b: Pose,
    t: Double,
): Pose {
    val ids = a.anglesDegrees.keys + b.anglesDegrees.keys
    val blended = HashMap<String, Double>()
    for (id in ids) {
        val from = a.anglesDegrees[id]
        val to = b.anglesDegrees[id]
        blended[id] =
            when {
                from != null && to != null -> lerpAngleDegrees(from, to, t)
                from != null -> from
                else -> to!!
            }
    }
    return Pose(blended, a.rootOffset.lerpTo(b.rootOffset, t))
}

/** Weighted blend of several poses; weights are normalized. */
public fun blendPosesWeighted(poses: List<Pair<Pose, Double>>): Pose {
    platformRequire(poses.isNotEmpty(), "pose.blend", "at least one pose is required")
    platformRequire(poses.all { it.second >= 0 && it.second.isFinite() }, "pose.blend", "weights must be finite and >= 0")
    val totalWeight = poses.sumOf { it.second }
    platformRequire(totalWeight > 0, "pose.blend", "at least one weight must be positive")
    var result = poses.first().first
    var accumulated = poses.first().second
    for ((pose, weight) in poses.drop(1)) {
        val t = weight / (accumulated + weight)
        result = blendPoses(result, pose, t)
        accumulated += weight
    }
    return result
}

/** Mirrors a pose left-right using a bone id mapping (left-arm <-> right-arm). */
public fun mirrorPose(
    pose: Pose,
    mirrorMap: Map<String, String>,
): Pose {
    val mirrored = HashMap<String, Double>()
    for ((id, angle) in pose.anglesDegrees) {
        val targetId = mirrorMap[id] ?: id
        mirrored[targetId] = normalizeAngleDegrees(180.0 - angle)
    }
    return Pose(mirrored, Vec2(-pose.rootOffset.x, pose.rootOffset.y))
}

/** Easing curves for keyframe interpolation. */
public enum class Easing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    EASE_OUT_BACK,
    EASE_OUT_BOUNCE,
    STEP,
    ;

    public fun apply(t: Double): Double {
        val x = clamp01(t)
        return when (this) {
            LINEAR -> x
            EASE_IN -> x * x * x
            EASE_OUT -> 1.0 - (1.0 - x) * (1.0 - x) * (1.0 - x)
            EASE_IN_OUT -> smootherStep(x)
            EASE_OUT_BACK -> {
                val c1 = 1.70158
                val c3 = c1 + 1.0
                1.0 + c3 * (x - 1) * (x - 1) * (x - 1) + c1 * (x - 1) * (x - 1)
            }
            EASE_OUT_BOUNCE -> easeOutBounce(x)
            STEP -> if (x < 1.0) 0.0 else 1.0
        }
    }
}

private fun easeOutBounce(x: Double): Double {
    val n1 = 7.5625
    val d1 = 2.75
    return when {
        x < 1.0 / d1 -> n1 * x * x
        x < 2.0 / d1 -> {
            val y = x - 1.5 / d1
            n1 * y * y + 0.75
        }
        x < 2.5 / d1 -> {
            val y = x - 2.25 / d1
            n1 * y * y + 0.9375
        }
        else -> {
            val y = x - 2.625 / d1
            n1 * y * y + 0.984375
        }
    }
}

/** One keyframe: pose at a time, easing used to reach the next keyframe. */
public data class Keyframe(
    public val timeSeconds: Double,
    public val pose: Pose,
    public val easingToNext: Easing = Easing.EASE_IN_OUT,
) {
    init {
        platformRequire(timeSeconds >= 0 && timeSeconds.isFinite(), "keyframe.time", "time must be finite and >= 0")
    }
}

/** How a clip behaves outside its keyframed range. */
public enum class ClipLoopMode { ONCE, LOOP, PING_PONG }

/** A deterministic animation clip: keyframes sampled by pure seek(t). */
public class AnimationClip(
    public val id: String,
    keyframes: List<Keyframe>,
    public val loopMode: ClipLoopMode = ClipLoopMode.ONCE,
) {
    public val keyframes: List<Keyframe> = keyframes.sortedBy { it.timeSeconds }

    init {
        PlatformIds.requireValid(id, "clip")
        platformRequire(keyframes.isNotEmpty(), "clip.empty", "clip needs at least one keyframe")
        val times = this.keyframes.map { it.timeSeconds }
        platformRequire(times.size == times.toSet().size, "clip.duplicate_time", "duplicate keyframe time")
    }

    public val durationSeconds: Double get() = keyframes.last().timeSeconds

    /** Maps an absolute time into clip-local time according to the loop mode. */
    public fun localTime(timeSeconds: Double): Double {
        val duration = durationSeconds
        if (duration <= 0.0) return 0.0
        return when (loopMode) {
            ClipLoopMode.ONCE -> clampDouble(timeSeconds, 0.0, duration)
            ClipLoopMode.LOOP -> {
                val wrapped = timeSeconds % duration
                if (wrapped < 0) wrapped + duration else wrapped
            }
            ClipLoopMode.PING_PONG -> {
                val period = duration * 2
                var wrapped = timeSeconds % period
                if (wrapped < 0) wrapped += period
                if (wrapped <= duration) wrapped else period - wrapped
            }
        }
    }

    /** Samples the pose at [timeSeconds]. Pure: same t, same pose, always. */
    public fun sample(timeSeconds: Double): Pose {
        val t = localTime(timeSeconds)
        if (t <= keyframes.first().timeSeconds) return keyframes.first().pose
        if (t >= keyframes.last().timeSeconds) return keyframes.last().pose
        val index = keyframes.indexOfLast { it.timeSeconds <= t }
        val from = keyframes[index]
        val to = keyframes[index + 1]
        val span = to.timeSeconds - from.timeSeconds
        val fraction = if (span <= 0.0) 1.0 else (t - from.timeSeconds) / span
        return blendPoses(from.pose, to.pose, from.easingToNext.apply(fraction))
    }

    /** Samples [count] evenly spaced poses across the clip (for previews). */
    public fun sampleStrip(count: Int): List<Pose> {
        platformRequire(count > 0, "clip.strip", "count must be positive")
        if (count == 1) return listOf(sample(0.0))
        return (0 until count).map { sample(durationSeconds * it / (count - 1)) }
    }

    /** Time-scaled copy (speed > 1 plays faster). */
    public fun retimed(speed: Double): AnimationClip {
        platformRequire(speed > 0 && speed.isFinite(), "clip.speed", "speed must be positive")
        return AnimationClip(id, keyframes.map { it.copy(timeSeconds = it.timeSeconds / speed) }, loopMode)
    }

    /** Reversed copy. */
    public fun reversed(): AnimationClip {
        val duration = durationSeconds
        return AnimationClip(
            id,
            keyframes.map { Keyframe(duration - it.timeSeconds, it.pose, it.easingToNext) },
            loopMode,
        )
    }
}

/** Cross-fades between two clips over [fadeSeconds] starting at [fadeStartSeconds]. */
public fun crossFade(
    from: AnimationClip,
    to: AnimationClip,
    timeSeconds: Double,
    fadeStartSeconds: Double,
    fadeSeconds: Double,
): Pose {
    platformRequire(fadeSeconds > 0, "clip.fade", "fade duration must be positive")
    val t = clamp01((timeSeconds - fadeStartSeconds) / fadeSeconds)
    return blendPoses(from.sample(timeSeconds), to.sample(timeSeconds), smootherStep(t))
}

/** Spring-damper for secondary motion (hair, cloth, antennae), fixed-step. */
public class SpringJoint(
    public val stiffness: Double,
    public val damping: Double,
    initialValue: Double = 0.0,
) {
    private var value: Double = initialValue
    private var velocity: Double = 0.0

    init {
        platformRequire(stiffness > 0, "spring.stiffness", "stiffness must be positive")
        platformRequire(damping >= 0, "spring.damping", "damping must not be negative")
    }

    /** Advances the spring toward [target] by [dtSeconds] (semi-implicit Euler). */
    public fun step(
        target: Double,
        dtSeconds: Double,
    ): Double {
        platformRequire(dtSeconds > 0 && dtSeconds <= 0.1, "spring.dt", "dt must be in (0, 0.1] for stability")
        val acceleration = stiffness * (target - value) - damping * velocity
        velocity += acceleration * dtSeconds
        value += velocity * dtSeconds
        return value
    }

    public fun current(): Double = value

    public fun currentVelocity(): Double = velocity

    public fun reset(value: Double = 0.0) {
        this.value = value
        velocity = 0.0
    }

    /** True when the spring has effectively settled at [target]. */
    public fun settledAt(
        target: Double,
        epsilon: Double = 0.001,
    ): Boolean = abs(value - target) <= epsilon && abs(velocity) <= epsilon
}

/**
 * Default humanoid skeleton (units: meters, character ~1.7 tall standing).
 * Proportions follow a stylized presenter: readable silhouette at Reel size
 * matters more than anatomy. Mirror map pairs left/right bones.
 */
public object HumanoidRig {
    public val bones: List<Bone> =
        listOf(
            Bone(
                id = "hips",
                parentId = null,
                length = 0.18,
                restAngleDegrees = 90.0,
                minOffsetDegrees = -30.0,
                maxOffsetDegrees = 30.0,
                stiffness = 0.9,
            ),
            Bone(
                id = "spine",
                parentId = "hips",
                length = 0.22,
                restAngleDegrees = 90.0,
                minOffsetDegrees = -25.0,
                maxOffsetDegrees = 25.0,
                stiffness = 0.85,
            ),
            Bone(
                id = "chest",
                parentId = "spine",
                length = 0.22,
                restAngleDegrees = 90.0,
                minOffsetDegrees = -20.0,
                maxOffsetDegrees = 20.0,
                stiffness = 0.8,
            ),
            Bone(
                id = "neck",
                parentId = "chest",
                length = 0.1,
                restAngleDegrees = 90.0,
                minOffsetDegrees = -35.0,
                maxOffsetDegrees = 35.0,
                stiffness = 0.6,
            ),
            Bone(
                id = "head",
                parentId = "neck",
                length = 0.24,
                restAngleDegrees = 90.0,
                minOffsetDegrees = -45.0,
                maxOffsetDegrees = 45.0,
                stiffness = 0.5,
            ),
            Bone(
                id = "shoulder-left",
                parentId = "chest",
                length = 0.16,
                restAngleDegrees = 180.0,
                minOffsetDegrees = -60.0,
                maxOffsetDegrees = 60.0,
                stiffness = 0.7,
            ),
            Bone(
                id = "upper-arm-left",
                parentId = "shoulder-left",
                length = 0.28,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -170.0,
                maxOffsetDegrees = 170.0,
                stiffness = 0.55,
            ),
            Bone(
                id = "forearm-left",
                parentId = "upper-arm-left",
                length = 0.26,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -150.0,
                maxOffsetDegrees = 10.0,
                stiffness = 0.45,
            ),
            Bone(
                id = "hand-left",
                parentId = "forearm-left",
                length = 0.16,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -70.0,
                maxOffsetDegrees = 70.0,
                stiffness = 0.3,
            ),
            Bone(
                id = "shoulder-right",
                parentId = "chest",
                length = 0.16,
                restAngleDegrees = 0.0,
                minOffsetDegrees = -60.0,
                maxOffsetDegrees = 60.0,
                stiffness = 0.7,
            ),
            Bone(
                id = "upper-arm-right",
                parentId = "shoulder-right",
                length = 0.28,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -170.0,
                maxOffsetDegrees = 170.0,
                stiffness = 0.55,
            ),
            Bone(
                id = "forearm-right",
                parentId = "upper-arm-right",
                length = 0.26,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -10.0,
                maxOffsetDegrees = 150.0,
                stiffness = 0.45,
            ),
            Bone(
                id = "hand-right",
                parentId = "forearm-right",
                length = 0.16,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -70.0,
                maxOffsetDegrees = 70.0,
                stiffness = 0.3,
            ),
            Bone(
                id = "thigh-left",
                parentId = "hips",
                length = 0.42,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -120.0,
                maxOffsetDegrees = 60.0,
                stiffness = 0.75,
            ),
            Bone(
                id = "shin-left",
                parentId = "thigh-left",
                length = 0.42,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -5.0,
                maxOffsetDegrees = 140.0,
                stiffness = 0.6,
            ),
            Bone(
                id = "foot-left",
                parentId = "shin-left",
                length = 0.18,
                restAngleDegrees = 0.0,
                minOffsetDegrees = -45.0,
                maxOffsetDegrees = 45.0,
                stiffness = 0.4,
            ),
            Bone(
                id = "thigh-right",
                parentId = "hips",
                length = 0.42,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -120.0,
                maxOffsetDegrees = 60.0,
                stiffness = 0.75,
            ),
            Bone(
                id = "shin-right",
                parentId = "thigh-right",
                length = 0.42,
                restAngleDegrees = -90.0,
                minOffsetDegrees = -5.0,
                maxOffsetDegrees = 140.0,
                stiffness = 0.6,
            ),
            Bone(
                id = "foot-right",
                parentId = "shin-right",
                length = 0.18,
                restAngleDegrees = 0.0,
                minOffsetDegrees = -45.0,
                maxOffsetDegrees = 45.0,
                stiffness = 0.4,
            ),
        )

    public fun skeleton(rootPosition: Vec2 = Vec2(0.0, 0.95)): Skeleton = Skeleton(bones, rootPosition)

    public val mirrorMap: Map<String, String> =
        mapOf(
            "shoulder-left" to "shoulder-right",
            "shoulder-right" to "shoulder-left",
            "upper-arm-left" to "upper-arm-right",
            "upper-arm-right" to "upper-arm-left",
            "forearm-left" to "forearm-right",
            "forearm-right" to "forearm-left",
            "hand-left" to "hand-right",
            "hand-right" to "hand-left",
            "thigh-left" to "thigh-right",
            "thigh-right" to "thigh-left",
            "shin-left" to "shin-right",
            "shin-right" to "shin-left",
            "foot-left" to "foot-right",
            "foot-right" to "foot-left",
        )

    /** Neutral standing pose (all rest angles). */
    public fun restPose(): Pose = Pose(emptyMap())

    /** Presenter pose: one arm raised toward the content, head tilted. */
    public fun presenterPose(): Pose =
        Pose(
            mapOf(
                "head" to 84.0,
                "chest" to 92.0,
                "upper-arm-right" to -35.0,
                "forearm-right" to -70.0,
                "hand-right" to -80.0,
                "upper-arm-left" to -105.0,
                "forearm-left" to -95.0,
            ),
        )

    /** Thinking pose: hand toward chin, head down-tilted. */
    public fun thinkingPose(): Pose =
        Pose(
            mapOf(
                "head" to 72.0,
                "neck" to 80.0,
                "upper-arm-right" to -55.0,
                "forearm-right" to 35.0,
                "upper-arm-left" to -80.0,
                "forearm-left" to -40.0,
            ),
        )

    /** Celebration pose: both arms up. */
    public fun celebrationPose(): Pose =
        Pose(
            mapOf(
                "head" to 96.0,
                "upper-arm-left" to 135.0,
                "forearm-left" to 150.0,
                "upper-arm-right" to 45.0,
                "forearm-right" to 30.0,
                "root" to 0.0,
            ) - "root",
            rootOffset = Vec2(0.0, 0.04),
        )
}
