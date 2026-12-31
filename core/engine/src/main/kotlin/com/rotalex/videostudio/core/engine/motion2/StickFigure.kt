package com.rotalex.videostudio.core.engine.motion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sin

/**
 * Idea 42: stick-figure line art. Skeleton with 2-bone IK and FABRIK
 * chains, procedural locomotion (walk/run/jump/idle), verlet ragdoll by
 * deterministic re-simulation, pencil-boil stroke rendering, and a line
 * environment (ground, tree, house, sun, clouds) drawn in the same hand.
 */

/** Analytic two-bone IK: returns elbow/knee position. */
fun twoBoneIk(
    root: Vec2,
    target: Vec2,
    lengthA: Double,
    lengthB: Double,
    bendSign: Double = 1.0,
): Vec2 {
    val toTarget = target - root
    val dist = clamp(toTarget.length(), abs(lengthA - lengthB) + 1e-6, lengthA + lengthB - 1e-6)
    val dir = if (toTarget.length() < 1e-9) Vec2.RIGHT else toTarget.normalized()
    val cosAngle =
        clamp(
            (lengthA * lengthA + dist * dist - lengthB * lengthB) / (2.0 * lengthA * dist),
            -1.0,
            1.0,
        )
    val angle = acos(cosAngle) * bendSign
    return root + dir.rotate(angle) * lengthA
}

/** FABRIK chain solver: joints from root to end effector target. */
fun fabrik(
    joints: List<Vec2>,
    target: Vec2,
    iterations: Int = 12,
    tolerance: Double = 0.01,
): List<Vec2> {
    require(joints.size >= 2) { "chain needs 2+ joints" }
    val lengths = joints.zipWithNext().map { (a, b) -> a.distanceTo(b) }
    val totalLength = lengths.sum()
    val root = joints.first()
    val result = joints.toMutableList()
    if (root.distanceTo(target) >= totalLength) {
        // Fully extended toward target.
        val dir = (target - root).normalized()
        var pos = root
        result[0] = root
        for (i in lengths.indices) {
            pos += dir * lengths[i]
            result[i + 1] = pos
        }
        return result
    }
    repeat(iterations) {
        if (result.last().distanceTo(target) < tolerance) return result
        // Backward pass.
        result[result.size - 1] = target
        for (i in result.size - 2 downTo 0) {
            val dir = (result[i] - result[i + 1]).normalized()
            result[i] = result[i + 1] + dir * lengths[i]
        }
        // Forward pass.
        result[0] = root
        for (i in 0 until result.size - 1) {
            val dir = (result[i + 1] - result[i]).normalized()
            result[i + 1] = result[i] + dir * lengths[i]
        }
    }
    return result
}

data class StickSkeleton(
    val headCenter: Vec2,
    val headRadius: Double,
    val neck: Vec2,
    val hip: Vec2,
    val shoulderL: Vec2,
    val shoulderR: Vec2,
    val elbowL: Vec2,
    val elbowR: Vec2,
    val handL: Vec2,
    val handR: Vec2,
    val kneeL: Vec2,
    val kneeR: Vec2,
    val footL: Vec2,
    val footR: Vec2,
) {
    fun bones(): List<Pair<Vec2, Vec2>> =
        listOf(
            neck to hip,
            shoulderL to elbowL,
            elbowL to handL,
            shoulderR to elbowR,
            elbowR to handR,
            hip to kneeL,
            kneeL to footL,
            hip to kneeR,
            kneeR to footR,
            neck to headCenter,
        )

    fun joints(): List<Vec2> =
        listOf(
            headCenter,
            neck,
            hip,
            shoulderL,
            shoulderR,
            elbowL,
            elbowR,
            handL,
            handR,
            kneeL,
            kneeR,
            footL,
            footR,
        )
}

enum class Locomotion { IDLE, WALK, RUN, JUMP, WAVE, SIT, FALL }

data class StickParams(
    val height: Double = 150.0,
    val lineWidth: Double = 4.2,
    val color: Rgba = Rgba.fromHex("#14161F"),
    val boilAmount: Double = 1.1,
    val boilFps: Double = 9.0,
    val seed: Long = 5L,
)

class StickFigureEngine(
    private val params: StickParams = StickParams(),
) {
    private val h: Double get() = params.height
    private val headR: Double get() = h * 0.115
    private val torso: Double get() = h * 0.30
    private val upperArm: Double get() = h * 0.17
    private val foreArm: Double get() = h * 0.16
    private val thigh: Double get() = h * 0.24
    private val shin: Double get() = h * 0.24

    /**
     * Pose at time t standing on [groundY] at horizontal [x].
     * Feet are planted by gait phase; knees/elbows solved with IK so
     * limbs never stretch.
     */
    fun poseAt(
        t: Double,
        x: Double,
        groundY: Double,
        mode: Locomotion = Locomotion.WALK,
        facing: Double = 1.0,
        speed: Double = 1.0,
    ): StickSkeleton {
        val hipHeight = thigh + shin - h * 0.035
        return when (mode) {
            Locomotion.IDLE -> idlePose(t, x, groundY, hipHeight, facing)
            Locomotion.WALK -> gaitPose(t, x, groundY, hipHeight, facing, speed, run = false)
            Locomotion.RUN -> gaitPose(t, x, groundY, hipHeight, facing, speed, run = true)
            Locomotion.JUMP -> jumpPose(t, x, groundY, hipHeight, facing)
            Locomotion.WAVE -> wavePose(t, x, groundY, hipHeight, facing)
            Locomotion.SIT -> sitPose(t, x, groundY, facing)
            Locomotion.FALL -> fallPose(t, x, groundY, facing)
        }
    }

    private fun assemble(
        hip: Vec2,
        lean: Double,
        footL: Vec2,
        footR: Vec2,
        handL: Vec2,
        handR: Vec2,
        facing: Double,
    ): StickSkeleton {
        val neck = hip + Vec2(sin(lean) * torso * facing, -cos(lean) * torso)
        val headCenter = neck + Vec2(sin(lean) * headR * 1.15 * facing, -headR * 1.18)
        val shoulderOffset = Vec2(cos(lean) * h * 0.045, sin(lean) * h * 0.045)
        val shoulderL = neck - shoulderOffset
        val shoulderR = neck + shoulderOffset
        return StickSkeleton(
            headCenter = headCenter,
            headRadius = headR,
            neck = neck,
            hip = hip,
            shoulderL = shoulderL,
            shoulderR = shoulderR,
            elbowL = twoBoneIk(shoulderL, handL, upperArm, foreArm, bendSign = -facing),
            elbowR = twoBoneIk(shoulderR, handR, upperArm, foreArm, bendSign = -facing),
            handL = clampReach(shoulderL, handL, upperArm + foreArm),
            handR = clampReach(shoulderR, handR, upperArm + foreArm),
            kneeL = twoBoneIk(hip, footL, thigh, shin, bendSign = facing),
            kneeR = twoBoneIk(hip, footR, thigh, shin, bendSign = facing),
            footL = clampReach(hip, footL, thigh + shin),
            footR = clampReach(hip, footR, thigh + shin),
        )
    }

    private fun clampReach(
        root: Vec2,
        target: Vec2,
        maxReach: Double,
    ): Vec2 {
        val offset = target - root
        val dist = offset.length()
        return if (dist <= maxReach) target else root + offset * (maxReach / dist)
    }

    private fun idlePose(
        t: Double,
        x: Double,
        groundY: Double,
        hipHeight: Double,
        facing: Double,
    ): StickSkeleton {
        val breathe = sin(t * 1.6) * h * 0.006
        val sway = sin(t * 0.9) * h * 0.008
        val hip = Vec2(x + sway, groundY - hipHeight + breathe)
        val footL = Vec2(x - h * 0.085, groundY)
        val footR = Vec2(x + h * 0.095, groundY)
        val armSway = sin(t * 1.6 + 0.4) * h * 0.012
        val handL = Vec2(x - h * 0.16, groundY - hipHeight + torso * 0.72 + armSway)
        val handR = Vec2(x + h * 0.17, groundY - hipHeight + torso * 0.72 - armSway)
        return assemble(hip, lean = 0.02 * sin(t * 0.9), footL, footR, handL, handR, facing)
    }

    private fun gaitPose(
        t: Double,
        x: Double,
        groundY: Double,
        hipHeight: Double,
        facing: Double,
        speed: Double,
        run: Boolean,
    ): StickSkeleton {
        val strideFreq = if (run) 2.55 else 1.55
        val phase = t * strideFreq * speed * TAU
        val strideLength = h * if (run) 0.46 else 0.30
        val stepHeight = h * if (run) 0.17 else 0.075
        val bobAmp = h * if (run) 0.045 else 0.018
        val bob = -abs(sin(phase)) * bobAmp + if (run) h * 0.02 else 0.0
        val hip = Vec2(x, groundY - hipHeight + bob)

        fun foot(phaseOffset: Double): Vec2 {
            val p = wrap01((phase + phaseOffset) / TAU)
            // Stance: foot moves backward along ground; swing: lifts forward.
            val stanceFraction = if (run) 0.38 else 0.58
            return if (p < stanceFraction) {
                val f = p / stanceFraction
                Vec2(
                    x + facing * strideLength * (0.5 - f),
                    groundY,
                )
            } else {
                val f = (p - stanceFraction) / (1.0 - stanceFraction)
                Vec2(
                    x + facing * strideLength * (-0.5 + f),
                    groundY - sin(f * PI) * stepHeight,
                )
            }
        }
        val footL = foot(0.0)
        val footR = foot(PI)
        // Arms counter-swing against same-side legs.
        val armSwing = sin(phase) * h * if (run) 0.20 else 0.13
        val shoulderY = groundY - hipHeight - torso + bob
        val handL =
            Vec2(
                x + facing * armSwing,
                shoulderY + (upperArm + foreArm) * if (run) 0.62 else 0.86,
            )
        val handR =
            Vec2(
                x - facing * armSwing,
                shoulderY + (upperArm + foreArm) * if (run) 0.62 else 0.86,
            )
        val lean = if (run) 0.24 else 0.07
        return assemble(hip, lean, footL, footR, handL, handR, facing)
    }

    private fun jumpPose(
        t: Double,
        x: Double,
        groundY: Double,
        hipHeight: Double,
        facing: Double,
    ): StickSkeleton {
        // 1.15s cycle: crouch, launch, air, land, recover.
        val cycle = wrap01(t / 1.15)
        val (heightFrac, crouch) =
            when {
                cycle < 0.22 -> {
                    val f = cycle / 0.22
                    0.0 to sin(f * PI / 2.0)
                }
                cycle < 0.72 -> {
                    val f = (cycle - 0.22) / 0.50
                    sin(f * PI) to 0.0
                }
                cycle < 0.88 -> {
                    val f = (cycle - 0.72) / 0.16
                    0.0 to sin(f * PI)
                }
                else -> 0.0 to 0.0
            }
        val jumpHeight = h * 0.52 * heightFrac
        val hipY = groundY - hipHeight - jumpHeight + crouch * h * 0.13
        val hip = Vec2(x, hipY)
        val tuck = heightFrac
        val footL =
            Vec2(
                x - h * 0.09 + facing * tuck * h * 0.05,
                groundY - jumpHeight + tuck * h * 0.16 + crouch * h * 0.02,
            )
        val footR =
            Vec2(
                x + h * 0.10 - facing * tuck * h * 0.03,
                groundY - jumpHeight + tuck * h * 0.22 + crouch * h * 0.02,
            )
        val armRaise = max(crouch * -0.4, heightFrac)
        val shoulderY = hipY - torso
        val handL =
            Vec2(
                x - h * (0.17 + armRaise * 0.05),
                shoulderY + (upperArm + foreArm) * (0.85 - armRaise * 1.55),
            )
        val handR =
            Vec2(
                x + h * (0.18 + armRaise * 0.05),
                shoulderY + (upperArm + foreArm) * (0.85 - armRaise * 1.55),
            )
        return assemble(hip, lean = 0.10 * crouch - 0.05 * heightFrac, footL, footR, handL, handR, facing)
    }

    private fun wavePose(
        t: Double,
        x: Double,
        groundY: Double,
        hipHeight: Double,
        facing: Double,
    ): StickSkeleton {
        val base = idlePose(t, x, groundY, hipHeight, facing)
        val shoulder = if (facing >= 0) base.shoulderR else base.shoulderL
        val waveAngle = -PI / 2.0 + sin(t * 8.5) * 0.5
        val hand =
            shoulder +
                Vec2.fromPolar(
                    waveAngle + facing * 0.35,
                    (upperArm + foreArm) * 0.94,
                )
        return if (facing >= 0) {
            base.copy(
                handR = hand,
                elbowR = twoBoneIk(base.shoulderR, hand, upperArm, foreArm, -facing),
            )
        } else {
            base.copy(
                handL = hand,
                elbowL = twoBoneIk(base.shoulderL, hand, upperArm, foreArm, -facing),
            )
        }
    }

    private fun sitPose(
        t: Double,
        x: Double,
        groundY: Double,
        facing: Double,
    ): StickSkeleton {
        val seatY = groundY - h * 0.30
        val hip = Vec2(x, seatY + sin(t * 1.4) * h * 0.004)
        val footL = Vec2(x + facing * h * 0.26, groundY)
        val footR = Vec2(x + facing * h * 0.30, groundY)
        val handL = Vec2(x - facing * h * 0.06, seatY + h * 0.02)
        val handR = Vec2(x + facing * h * 0.20, seatY - h * 0.06 + sin(t * 2.2) * h * 0.01)
        return assemble(hip, lean = 0.06, footL, footR, handL, handR, facing)
    }

    private fun fallPose(
        t: Double,
        x: Double,
        groundY: Double,
        facing: Double,
    ): StickSkeleton {
        // Trip cycle: lean grows, arms windmill, recovery hop.
        val cycle = wrap01(t / 1.7)
        val lean =
            when {
                cycle < 0.55 -> Easing.IN_CUBIC.apply(cycle / 0.55) * 0.62
                cycle < 0.75 -> 0.62 - (cycle - 0.55) / 0.20 * 0.30
                else -> (1.0 - (cycle - 0.75) / 0.25) * 0.32
            }
        val hipHeight = thigh + shin - h * 0.05 - lean * h * 0.10
        val hip = Vec2(x + facing * lean * h * 0.16, groundY - hipHeight)
        val windmill = t * 13.0
        val shoulderY = hip.y - torso
        val handL =
            Vec2(
                x + cos(windmill) * h * 0.26,
                shoulderY + sin(windmill) * h * 0.26,
            )
        val handR =
            Vec2(
                x + cos(windmill + PI) * h * 0.26,
                shoulderY + sin(windmill + PI) * h * 0.26,
            )
        val footL = Vec2(x - h * 0.16, groundY)
        val footR = Vec2(x + facing * h * (0.10 + lean * 0.30), groundY - lean * h * 0.05)
        return assemble(hip, lean, footL, footR, handL, handR, facing)
    }

    /**
     * Pencil-boil stroke: resample bone, displace by seeded noise that
     * re-rolls at boilFps, draw 2 passes with varying width/alpha.
     */
    fun boilStroke(
        a: Vec2,
        b: Vec2,
        t: Double,
        boneIndex: Int,
    ): List<DrawCommand> {
        val frame = floor(t * params.boilFps).toLong()
        val length = a.distanceTo(b)
        val samples = max(3, (length / 9.0).toInt())
        val out = ArrayList<DrawCommand>()
        for (pass in 0 until 2) {
            val noise = Noise2D(params.seed + boneIndex * 131L + pass * 17L + frame * 1009L)
            val points =
                (0..samples).map { i ->
                    val f = i.toDouble() / samples
                    val base = a.lerpTo(b, f)
                    val taper = sin(f * PI)
                    val offset =
                        Vec2(
                            noise.value(i * 0.55, pass * 9.0),
                            noise.value(pass * 7.0, i * 0.55),
                        ) * params.boilAmount * taper
                    base + offset
                }
            out.add(
                DrawCommand.Polyline(
                    points,
                    false,
                    Paint(
                        params.color.scaleAlpha(if (pass == 0) 0.92 else 0.38),
                        strokeWidth = params.lineWidth * if (pass == 0) 1.0 else 0.55,
                        filled = false,
                    ),
                ),
            )
        }
        return out
    }

    fun frameAt(
        t: Double,
        x: Double,
        groundY: Double,
        mode: Locomotion = Locomotion.WALK,
        facing: Double = 1.0,
        expression: Expression = Expression.NEUTRAL,
    ): MotionFrame {
        val pose = poseAt(t, x, groundY, mode, facing)
        return renderPose(pose, t, facing, expression)
    }

    fun renderPose(
        pose: StickSkeleton,
        t: Double,
        facing: Double = 1.0,
        expression: Expression = Expression.NEUTRAL,
    ): MotionFrame {
        val b = FrameBuilder()
        pose.bones().forEachIndexed { i, (a, bb) ->
            if (i == pose.bones().size - 1) return@forEachIndexed // neck-head inside circle
            b.addAll(boilStroke(a, bb, t, i))
        }
        // Hands/feet ticks.
        for (hand in listOf(pose.handL, pose.handR)) {
            b.circle(hand, params.lineWidth * 0.62, Paint(params.color))
        }
        for (foot in listOf(pose.footL, pose.footR)) {
            b.addAll(
                boilStroke(
                    foot,
                    foot + Vec2(facing * h * 0.055, 0.0),
                    t,
                    40,
                ),
            )
        }
        // Head circle with boil.
        val headPoints = PathMath.circlePoints(pose.headCenter, pose.headRadius, 36)
        val frame = floor(t * params.boilFps).toLong()
        val noise = Noise2D(params.seed + frame * 1009L)
        val boiledHead =
            headPoints.mapIndexed { i, p ->
                p + Vec2(noise.value(i * 0.4, 3.0), noise.value(5.0, i * 0.4)) *
                    params.boilAmount * 0.8
            }
        b.polyline(
            boiledHead,
            Paint(params.color, strokeWidth = params.lineWidth, filled = false),
            closed = true,
        )
        drawFace(b, pose, facing, expression)
        return b.build(t, "stick-figure")
    }

    private fun drawFace(
        b: FrameBuilder,
        pose: StickSkeleton,
        facing: Double,
        expression: Expression,
    ) {
        val c = pose.headCenter
        val r = pose.headRadius
        val eyeY = c.y - r * 0.08
        val eyeDx = r * 0.36
        for (sign in listOf(-1.0, 1.0)) {
            val eye = Vec2(c.x + sign * eyeDx + facing * r * 0.10, eyeY)
            when (expression) {
                Expression.HAPPY, Expression.EXCITED -> {
                    val arc =
                        (0..10).map { i ->
                            val a = PI + i / 10.0 * PI
                            eye + Vec2(cos(a) * r * 0.16, sin(a) * r * 0.13)
                        }
                    b.polyline(arc, Paint(params.color, params.lineWidth * 0.7, false))
                }
                Expression.SLEEPY -> {
                    b.line(
                        eye - Vec2(r * 0.14, 0.0),
                        eye + Vec2(r * 0.14, 0.0),
                        Paint(params.color, params.lineWidth * 0.7, false),
                    )
                }
                Expression.SURPRISED -> b.circle(eye, r * 0.13, Paint(params.color))
                else -> b.circle(eye, r * 0.085, Paint(params.color))
            }
        }
        val mouthCenter = c + Vec2(facing * r * 0.10, r * 0.38)
        when (expression) {
            Expression.HAPPY, Expression.EXCITED, Expression.WINK -> {
                val smile =
                    (0..14).map { i ->
                        val a = PI * 0.15 + i / 14.0 * PI * 0.7
                        mouthCenter + Vec2(cos(a) * r * 0.42, sin(a) * r * 0.34) -
                            Vec2(0.0, r * 0.18)
                    }
                b.polyline(smile, Paint(params.color, params.lineWidth * 0.75, false))
            }
            Expression.SURPRISED ->
                b.circle(
                    mouthCenter,
                    r * 0.17,
                    Paint(params.color, params.lineWidth * 0.7, false),
                )
            Expression.THINKING ->
                b.line(
                    mouthCenter - Vec2(r * 0.22, 0.0),
                    mouthCenter + Vec2(r * 0.22, -r * 0.06),
                    Paint(params.color, params.lineWidth * 0.7, false),
                )
            Expression.SLEEPY ->
                b.circle(
                    mouthCenter,
                    r * 0.10,
                    Paint(params.color, params.lineWidth * 0.6, false),
                )
            else -> {
                val smile =
                    (0..12).map { i ->
                        val a = PI * 0.25 + i / 12.0 * PI * 0.5
                        mouthCenter + Vec2(cos(a) * r * 0.34, sin(a) * r * 0.28) -
                            Vec2(0.0, r * 0.15)
                    }
                b.polyline(smile, Paint(params.color, params.lineWidth * 0.7, false))
            }
        }
    }
}

/**
 * Verlet ragdoll by deterministic re-simulation: points + distance
 * constraints + ground collision, fixed timestep from a seeded drop.
 */
class RagdollEngine(
    private val groundY: Double,
    private val height: Double = 150.0,
    private val seed: Long = 9L,
) {
    private val dt = 1.0 / 120.0
    private val gravity = 1500.0

    private data class Point(
        var pos: Vec2,
        var prev: Vec2,
        val radius: Double,
    )

    private data class Constraint(
        val a: Int,
        val b: Int,
        val length: Double,
    )

    // Indices: 0 head, 1 neck, 2 hip, 3 elbowL, 4 handL, 5 elbowR, 6 handR,
    // 7 kneeL, 8 footL, 9 kneeR, 10 footR
    private fun initialPoints(
        dropX: Double,
        dropY: Double,
    ): MutableList<Point> {
        val h = height
        val rng = Rng(seed)

        fun p(
            x: Double,
            y: Double,
            r: Double = 3.0,
        ): Point {
            val pos = Vec2(dropX + x + (rng.nextDouble() - 0.5) * 6.0, dropY + y)
            return Point(pos, pos, r)
        }
        return mutableListOf(
            p(0.0, -h * 0.42, h * 0.115),
            p(0.0, -h * 0.30),
            p(0.0, 0.0),
            p(-h * 0.17, -h * 0.16),
            p(-h * 0.30, -h * 0.02),
            p(h * 0.17, -h * 0.16),
            p(h * 0.30, -h * 0.02),
            p(-h * 0.08, h * 0.24),
            p(-h * 0.10, h * 0.48),
            p(h * 0.08, h * 0.24),
            p(h * 0.10, h * 0.48),
        )
    }

    private fun constraints(): List<Constraint> {
        val h = height
        return listOf(
            Constraint(0, 1, h * 0.14),
            Constraint(1, 2, h * 0.30),
            Constraint(1, 3, h * 0.17),
            Constraint(3, 4, h * 0.16),
            Constraint(1, 5, h * 0.17),
            Constraint(5, 6, h * 0.16),
            Constraint(2, 7, h * 0.24),
            Constraint(7, 8, h * 0.24),
            Constraint(2, 9, h * 0.24),
            Constraint(9, 10, h * 0.24),
            // Stiffness braces keep torso/head from folding fully.
            Constraint(0, 2, h * 0.43),
            Constraint(3, 5, h * 0.30),
            Constraint(7, 9, h * 0.16),
        )
    }

    fun pointsAt(
        t: Double,
        dropX: Double,
        dropY: Double,
    ): List<Vec2> {
        val points = initialPoints(dropX, dropY)
        val cons = constraints()
        val steps = max(0, floor(max(0.0, t) / dt).toInt())
        repeat(steps) {
            for (point in points) {
                val velocity = (point.pos - point.prev) * 0.985
                point.prev = point.pos
                point.pos += velocity + Vec2(0.0, gravity * dt * dt)
            }
            repeat(6) {
                for (constraint in cons) {
                    val a = points[constraint.a]
                    val b = points[constraint.b]
                    val delta = b.pos - a.pos
                    val dist = max(1e-9, delta.length())
                    val diff = (dist - constraint.length) / dist * 0.5
                    a.pos += delta * diff
                    b.pos -= delta * diff
                }
                for (point in points) {
                    if (point.pos.y > groundY - point.radius) {
                        point.pos = Vec2(point.pos.x, groundY - point.radius)
                        // Ground friction.
                        point.prev =
                            Vec2(
                                point.prev.x + (point.pos.x - point.prev.x) * 0.45,
                                point.prev.y,
                            )
                    }
                }
            }
        }
        return points.map { it.pos }
    }

    fun frameAt(
        t: Double,
        dropX: Double,
        dropY: Double,
    ): MotionFrame {
        val pts = pointsAt(t, dropX, dropY)
        val engine = StickFigureEngine(StickParams(height = height, seed = seed))
        val skeleton =
            StickSkeleton(
                headCenter = pts[0],
                headRadius = height * 0.115,
                neck = pts[1],
                hip = pts[2],
                shoulderL = pts[1],
                shoulderR = pts[1],
                elbowL = pts[3],
                elbowR = pts[5],
                handL = pts[4],
                handR = pts[6],
                kneeL = pts[7],
                kneeR = pts[9],
                footL = pts[8],
                footR = pts[10],
            )
        return engine.renderPose(skeleton, t, expression = Expression.SURPRISED)
    }
}

/** Line environment in the same pencil hand: ground, sun, cloud, tree, house. */
object StickEnvironment {
    fun groundLine(
        box: Rect2,
        groundY: Double,
        t: Double,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        val engine = StickFigureEngine(StickParams(seed = seed))
        out.addAll(engine.boilStroke(Vec2(box.left, groundY), Vec2(box.right, groundY), t, 90))
        // Grass tufts.
        val rng = Rng(seed)
        repeat(26) { i ->
            val x = box.left + rng.nextDouble() * box.width
            val sway = sin(t * 2.0 + i * 1.3) * 1.6
            for (blade in -1..1) {
                out.add(
                    DrawCommand.Line(
                        Vec2(x, groundY),
                        Vec2(x + blade * 3.4 + sway, groundY - 7.0 - rng.nextDouble() * 5.0),
                        Paint(Rgba.fromHex("#2E7D32").scaleAlpha(0.8), 1.7, false),
                    ),
                )
            }
        }
        // Path stones.
        repeat(9) {
            val x = box.left + rng.nextDouble() * box.width
            out.add(
                DrawCommand.Ellipse(
                    Vec2(x, groundY + 7.0 + rng.nextDouble() * 9.0),
                    7.0 + rng.nextDouble() * 8.0,
                    2.6,
                    0.0,
                    Paint(Rgba(0.0, 0.0, 0.0, 0.14)),
                ),
            )
        }
        return out
    }

    fun sun(
        center: Vec2,
        radius: Double,
        t: Double,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        val color = Rgba.fromHex("#E8A100")
        out.add(
            DrawCommand.Circle(
                center,
                radius,
                Paint(color, strokeWidth = 3.6, filled = false),
            ),
        )
        for (i in 0 until 8) {
            val angle = i * PI / 4.0 + t * 0.12
            val inner = center + Vec2.fromPolar(angle, radius * 1.28)
            val outer =
                center +
                    Vec2.fromPolar(
                        angle,
                        radius * (1.62 + 0.10 * sin(t * 2.4 + i)),
                    )
            out.add(DrawCommand.Line(inner, outer, Paint(color, 3.2, false)))
        }
        // Smile.
        out.add(DrawCommand.Circle(center + Vec2(-radius * 0.34, -radius * 0.12), 2.6, Paint(color)))
        out.add(DrawCommand.Circle(center + Vec2(radius * 0.34, -radius * 0.12), 2.6, Paint(color)))
        val smile =
            (0..12).map { i ->
                val a = PI * 0.18 + i / 12.0 * PI * 0.64
                center + Vec2(cos(a) * radius * 0.46, sin(a) * radius * 0.38)
            }
        out.add(DrawCommand.Polyline(smile, false, Paint(color, 2.8, false)))
        return out
    }

    fun cloud(
        center: Vec2,
        size: Double,
        t: Double,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val drift = sin(t * 0.22 + seed) * 9.0
        val c = center + Vec2(drift, sin(t * 0.7 + seed) * 2.2)
        val puffs =
            listOf(
                Triple(-0.42, 0.08, 0.34),
                Triple(-0.12, -0.16, 0.46),
                Triple(0.24, -0.10, 0.40),
                Triple(0.48, 0.10, 0.30),
            )
        val out = ArrayList<DrawCommand>()
        for ((dx, dy, r) in puffs) {
            out.add(
                DrawCommand.Circle(
                    c + Vec2(dx * size, dy * size),
                    r * size,
                    Paint(Rgba.WHITE.scaleAlpha(0.92)),
                ),
            )
        }
        out.add(
            DrawCommand.RectCmd(
                Rect2(c.x - size * 0.62, c.y - size * 0.02, size * 1.24, size * 0.34),
                size * 0.16,
                Paint(Rgba.WHITE.scaleAlpha(0.92)),
            ),
        )
        val outline =
            PathMath.roundedRect(
                Rect2(c.x - size * 0.66, c.y - size * 0.52, size * 1.32, size * 0.92),
                size * 0.42,
            )
        out.add(
            DrawCommand.Polyline(
                outline,
                true,
                Paint(Rgba.fromHex("#14161F").scaleAlpha(0.55), 2.2, false),
            ),
        )
        return out
    }

    fun tree(
        base: Vec2,
        height: Double,
        t: Double,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        val engine = StickFigureEngine(StickParams(seed = seed))
        val trunkColor = Rgba.fromHex("#6D4C2F")
        val sway = sin(t * 1.1 + seed) * height * 0.012
        val top = base + Vec2(sway, -height * 0.62)
        out.addAll(engine.boilStroke(base, top, t, 70))
        // Branches.
        for ((f, dir, len) in listOf(
            Triple(0.55, -1.0, 0.30),
            Triple(0.72, 1.0, 0.26),
            Triple(0.86, -1.0, 0.20),
        )) {
            val start = base.lerpTo(top, f)
            val end = start + Vec2(dir * height * len, -height * len * 0.72)
            out.addAll(engine.boilStroke(start, end, t, 71))
        }
        // Canopy scribble circles.
        val canopyCenter = top + Vec2(sway * 0.6, -height * 0.20)
        val rng = Rng(seed + 3)
        repeat(7) { i ->
            val offset =
                Vec2(
                    (rng.nextDouble() - 0.5) * height * 0.52,
                    (rng.nextDouble() - 0.5) * height * 0.34,
                )
            val radius = height * (0.15 + rng.nextDouble() * 0.10)
            out.add(
                DrawCommand.Circle(
                    canopyCenter + offset,
                    radius,
                    Paint(Rgba.fromHex("#2E7D32").scaleAlpha(0.30)),
                ),
            )
            out.add(
                DrawCommand.Circle(
                    canopyCenter + offset,
                    radius,
                    Paint(
                        Rgba.fromHex("#1B4D1F").scaleAlpha(0.75),
                        strokeWidth = 2.4,
                        filled = false,
                    ),
                ),
            )
        }
        // Apples.
        repeat(6) {
            val p =
                canopyCenter +
                    Vec2(
                        (rng.nextDouble() - 0.5) * height * 0.55,
                        (rng.nextDouble() - 0.5) * height * 0.36,
                    )
            out.add(DrawCommand.Circle(p, 3.6, Paint(Rgba.fromHex("#D32F2F"))))
        }
        return out
    }

    fun house(
        base: Vec2,
        width: Double,
        t: Double,
        seed: Long = 5L,
    ): List<DrawCommand> {
        val out = ArrayList<DrawCommand>()
        val engine = StickFigureEngine(StickParams(seed = seed))
        val wallH = width * 0.72
        val left = base.x - width / 2.0
        val right = base.x + width / 2.0
        val topY = base.y - wallH
        val ink = Rgba.fromHex("#14161F")
        // Walls.
        out.addAll(engine.boilStroke(Vec2(left, base.y), Vec2(left, topY), t, 80))
        out.addAll(engine.boilStroke(Vec2(right, base.y), Vec2(right, topY), t, 81))
        out.addAll(engine.boilStroke(Vec2(left, topY), Vec2(right, topY), t, 82))
        // Roof.
        val peak = Vec2(base.x, topY - width * 0.42)
        out.addAll(engine.boilStroke(Vec2(left - width * 0.09, topY), peak, t, 83))
        out.addAll(engine.boilStroke(peak, Vec2(right + width * 0.09, topY), t, 84))
        // Chimney + smoke puffs rising.
        val chimneyX = base.x + width * 0.26
        out.addAll(
            engine.boilStroke(
                Vec2(chimneyX, topY - width * 0.30),
                Vec2(chimneyX, topY - width * 0.52),
                t,
                85,
            ),
        )
        out.addAll(
            engine.boilStroke(
                Vec2(chimneyX + width * 0.11, topY - width * 0.24),
                Vec2(chimneyX + width * 0.11, topY - width * 0.52),
                t,
                86,
            ),
        )
        for (i in 0 until 4) {
            val f = wrap01(t * 0.16 + i * 0.25)
            val smokePos =
                Vec2(
                    chimneyX + width * 0.055 + sin(t * 1.3 + i * 2.0) * 5.0 + f * 16.0,
                    topY - width * 0.56 - f * width * 0.55,
                )
            out.add(
                DrawCommand.Circle(
                    smokePos,
                    4.0 + f * 9.0,
                    Paint(Rgba(0.45, 0.47, 0.52, 0.34 * (1.0 - f))),
                ),
            )
        }
        // Door + knob.
        val doorW = width * 0.24
        val doorH = wallH * 0.62
        val door = Rect2(base.x - doorW / 2.0, base.y - doorH, doorW, doorH)
        out.add(DrawCommand.RectCmd(door, 3.0, Paint(Rgba.fromHex("#8B5E34").scaleAlpha(0.85))))
        out.add(
            DrawCommand.Polyline(
                door.corners(),
                true,
                Paint(ink, 2.6, false),
            ),
        )
        out.add(
            DrawCommand.Circle(
                Vec2(door.right - 6.0, door.center.y),
                2.8,
                Paint(Rgba.fromHex("#FFC300")),
            ),
        )
        // Windows with cross frames and warm light.
        for (sign in listOf(-1.0, 1.0)) {
            val winCenter = Vec2(base.x + sign * width * 0.31, topY + wallH * 0.34)
            val winSize = width * 0.20
            val win =
                Rect2(
                    winCenter.x - winSize / 2.0,
                    winCenter.y - winSize / 2.0,
                    winSize,
                    winSize,
                )
            out.add(
                DrawCommand.RectCmd(
                    win,
                    2.0,
                    Paint(Rgba.fromHex("#FFE082").scaleAlpha(0.92)),
                ),
            )
            out.add(DrawCommand.Polyline(win.corners(), true, Paint(ink, 2.6, false)))
            out.add(
                DrawCommand.Line(
                    Vec2(winCenter.x, win.top),
                    Vec2(winCenter.x, win.bottom),
                    Paint(ink, 2.0, false),
                ),
            )
            out.add(
                DrawCommand.Line(
                    Vec2(win.left, winCenter.y),
                    Vec2(win.right, winCenter.y),
                    Paint(ink, 2.0, false),
                ),
            )
        }
        return out
    }

    /** Full scene: sky elements, house, tree, ground, walking figure. */
    fun sceneFrame(
        box: Rect2,
        t: Double,
        seed: Long = 5L,
    ): MotionFrame {
        val b = FrameBuilder()
        val groundY = box.bottom - box.height * 0.16
        b.addAll(sun(Vec2(box.left + box.width * 0.16, box.top + box.height * 0.15), 30.0, t, seed))
        b.addAll(cloud(Vec2(box.left + box.width * 0.62, box.top + box.height * 0.13), 52.0, t, seed))
        b.addAll(cloud(Vec2(box.left + box.width * 0.86, box.top + box.height * 0.24), 38.0, t, seed + 2))
        b.addAll(house(Vec2(box.left + box.width * 0.74, groundY), box.width * 0.34, t, seed))
        b.addAll(tree(Vec2(box.left + box.width * 0.20, groundY), box.height * 0.34, t, seed))
        b.addAll(groundLine(box, groundY, t, seed))
        // Figure walks back and forth across the scene.
        val walkPeriod = 9.0
        val f = pingPong(t / walkPeriod)
        val x = box.left + box.width * (0.16 + f * 0.62)
        val facing = if (wrap01(t / walkPeriod) < 0.5) 1.0 else -1.0
        val figure = StickFigureEngine(StickParams(height = box.height * 0.30, seed = seed))
        b.addAll(
            figure.frameAt(t, x, groundY, Locomotion.WALK, facing, Expression.HAPPY).commands,
        )
        return b.build(t, "stick-scene")
    }
}
