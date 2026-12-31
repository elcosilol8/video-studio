package com.rotalex.videostudio.core.engine.character2

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Slot transform in a pose: offset, rotation, scale relative to the
 * slot's rest placement. Poses are the interface between behaviour
 * (which pose) and the rig lane (how bones realise it): a pose names
 * slot transforms, never bone internals.
 */
public data class SlotPose(
    public val offset: Point2 = Point2.ZERO,
    public val rotationDegrees: Double = 0.0,
    public val scaleX: Double = 1.0,
    public val scaleY: Double = 1.0,
    public val opacity: Double = 1.0,
) {
    public fun lerp(
        other: SlotPose,
        t: Double,
    ): SlotPose =
        SlotPose(
            offset = offset.lerp(other.offset, t),
            rotationDegrees =
                rotationDegrees +
                    shortestAngleDelta(rotationDegrees, other.rotationDegrees) * t,
            scaleX = scaleX + (other.scaleX - scaleX) * t,
            scaleY = scaleY + (other.scaleY - scaleY) * t,
            opacity = opacity + (other.opacity - opacity) * t,
        )

    /** Adds another pose's offsets (additive layering, e.g. gestures). */
    public fun plus(other: SlotPose): SlotPose =
        SlotPose(
            offset = offset + other.offset,
            rotationDegrees = rotationDegrees + other.rotationDegrees,
            scaleX = scaleX * other.scaleX,
            scaleY = scaleY * other.scaleY,
            opacity = opacity * other.opacity,
        )

    public companion object {
        public val IDENTITY: SlotPose = SlotPose()
    }
}

/** Shortest signed delta from [fromDegrees] to [toDegrees], in (-180, 180]. */
public fun shortestAngleDelta(
    fromDegrees: Double,
    toDegrees: Double,
): Double {
    var delta = (toDegrees - fromDegrees) % 360.0
    if (delta > 180.0) delta -= 360.0
    if (delta <= -180.0) delta += 360.0
    return delta
}

/** A named pose: slot name -> slot pose. Missing slots stay at rest. */
public data class CharacterPose(
    public val id: String,
    public val slots: Map<String, SlotPose> = emptyMap(),
) {
    public fun slot(name: String): SlotPose = slots[name] ?: SlotPose.IDENTITY

    public fun lerp(
        other: CharacterPose,
        t: Double,
    ): CharacterPose {
        val keys = slots.keys + other.slots.keys
        return CharacterPose(
            id = "$id->$other.id",
            slots = keys.associateWith { name -> slot(name).lerp(other.slot(name), t) },
        )
    }

    /** Additive overlay of [other] scaled by [weight] (gesture layer). */
    public fun overlay(
        other: CharacterPose,
        weight: Double,
    ): CharacterPose {
        val keys = slots.keys + other.slots.keys
        return CharacterPose(
            id = "$id+${other.id}",
            slots =
                keys.associateWith { name ->
                    val base = slot(name)
                    val added = other.slot(name)
                    base.plus(
                        SlotPose(
                            offset = added.offset * weight,
                            rotationDegrees = added.rotationDegrees * weight,
                            scaleX = 1.0 + (added.scaleX - 1.0) * weight,
                            scaleY = 1.0 + (added.scaleY - 1.0) * weight,
                            opacity = added.opacity,
                        ),
                    )
                },
        )
    }
}

/** Keyframe of a pose animation clip. */
public data class PoseKeyframe(
    public val timeSeconds: Double,
    public val pose: CharacterPose,
    public val easing: PoseEasing = PoseEasing.EASE_IN_OUT,
)

public enum class PoseEasing {
    LINEAR,
    EASE_IN,
    EASE_OUT,
    EASE_IN_OUT,
    HOLD,
    ;

    public fun apply(t: Double): Double {
        val clamped = t.coerceIn(0.0, 1.0)
        return when (this) {
            LINEAR -> clamped
            EASE_IN -> clamped * clamped
            EASE_OUT -> 1.0 - (1.0 - clamped) * (1.0 - clamped)
            EASE_IN_OUT -> clamped * clamped * (3.0 - 2.0 * clamped)
            HOLD -> if (clamped < 1.0) 0.0 else 1.0
        }
    }
}

/**
 * Pose animation clip: keyframed poses, looped or one-shot, evaluated as
 * a pure function of local time.
 */
public class PoseClip(
    public val id: String,
    keyframes: List<PoseKeyframe>,
    public val loop: Boolean = true,
) {
    public val keyframes: List<PoseKeyframe> = keyframes.sortedBy { it.timeSeconds }

    init {
        require(this.keyframes.isNotEmpty()) { "clip needs keyframes" }
        require(this.keyframes.zipWithNext().all { (a, b) -> b.timeSeconds > a.timeSeconds }) {
            "keyframe times must increase"
        }
    }

    public val durationSeconds: Double
        get() = keyframes.last().timeSeconds - keyframes.first().timeSeconds

    /** Pose at [localTimeSeconds] (wrapped when looping). */
    public fun poseAt(localTimeSeconds: Double): CharacterPose {
        val start = keyframes.first().timeSeconds
        val duration = durationSeconds
        var time = localTimeSeconds
        if (loop && duration > 0.0) {
            time = start + ((time - start) % duration + duration) % duration
        }
        if (time <= start) return keyframes.first().pose
        if (time >= keyframes.last().timeSeconds) return keyframes.last().pose
        var index = 0
        while (index < keyframes.size - 2 && keyframes[index + 1].timeSeconds <= time) {
            index++
        }
        val from = keyframes[index]
        val to = keyframes[index + 1]
        val span = to.timeSeconds - from.timeSeconds
        val t = if (span <= 0.0) 0.0 else (time - from.timeSeconds) / span
        return from.pose.lerp(to.pose, from.easing.apply(t))
    }
}

/**
 * Layered pose evaluation: base clip (behaviour state) + gesture overlay
 * with an envelope + procedural offsets (breathing bob, head tilt).
 * Mirrors how the renderer consumes it each frame.
 */
public class PoseBlender {
    private var gestureClip: PoseClip? = null
    private var gestureStartedAt: Double = 0.0
    private var gestureFadeSeconds: Double = 0.12

    /** Starts a one-shot gesture overlay at [timeSeconds]. */
    public fun triggerGesture(
        clip: PoseClip,
        timeSeconds: Double,
        fadeSeconds: Double = 0.12,
    ) {
        gestureClip = clip
        gestureStartedAt = timeSeconds
        gestureFadeSeconds = fadeSeconds
    }

    public fun clearGesture() {
        gestureClip = null
    }

    /** Gesture envelope weight at [timeSeconds] (fade in/out). */
    public fun gestureWeightAt(timeSeconds: Double): Double {
        val clip = gestureClip ?: return 0.0
        val local = timeSeconds - gestureStartedAt
        if (local < 0.0 || local > clip.durationSeconds) return 0.0
        val fadeIn =
            if (gestureFadeSeconds > 0) {
                (local / gestureFadeSeconds).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
        val remaining = clip.durationSeconds - local
        val fadeOut =
            if (gestureFadeSeconds > 0) {
                (remaining / gestureFadeSeconds).coerceIn(0.0, 1.0)
            } else {
                1.0
            }
        return min(fadeIn, fadeOut)
    }

    /**
     * Final pose: [base] blended toward [blendTarget] by [blendFactor],
     * gesture overlaid, procedural head/body offsets applied.
     */
    public fun evaluate(
        base: CharacterPose,
        blendTarget: CharacterPose?,
        blendFactor: Double,
        face: ProceduralFaceState?,
        timeSeconds: Double,
    ): CharacterPose {
        var pose =
            if (blendTarget != null && blendFactor < 1.0) {
                base.lerp(blendTarget, blendFactor)
            } else {
                blendTarget ?: base
            }
        val clip = gestureClip
        val weight = gestureWeightAt(timeSeconds)
        if (clip != null && weight > 0.0) {
            pose = pose.overlay(clip.poseAt(timeSeconds - gestureStartedAt), weight)
        }
        if (face != null) {
            pose = pose.overlay(proceduralOverlay(face), 1.0)
        }
        return pose
    }

    /** Procedural offsets as an overlay pose (head tilt/bob, chest). */
    public fun proceduralOverlay(face: ProceduralFaceState): CharacterPose =
        CharacterPose(
            id = "procedural",
            slots =
                mapOf(
                    "head" to
                        SlotPose(
                            offset = Point2(0.0, face.headBobPixels),
                            rotationDegrees = face.headTiltDegrees,
                        ),
                    "torso" to
                        SlotPose(
                            offset = Point2(0.0, face.headBobPixels * 0.45),
                            scaleY = 1.0 + face.breathRise * 0.012,
                        ),
                    "shoulders" to
                        SlotPose(
                            offset = Point2(0.0, -face.breathRise * 2.0),
                        ),
                ),
        )
}

/** Squash-and-stretch helper preserving area (scaleY = 1/scaleX). */
public fun squashStretch(amount: Double): Pair<Double, Double> {
    val scaleY = (1.0 + amount).coerceIn(0.4, 2.0)
    val scaleX = 1.0 / kotlin.math.sqrt(scaleY)
    return scaleX to scaleY
}

/** Anticipation/overshoot envelope for gesture timing. */
public fun anticipationCurve(t: Double): Double {
    val clamped = t.coerceIn(0.0, 1.0)
    // Back-out easing: slight anticipation dip then overshoot settle.
    val c1 = 1.70158
    val c3 = c1 + 1.0
    val shifted = clamped - 1.0
    return 1.0 + c3 * shifted * shifted * shifted + c1 * shifted * shifted
}

/** Checks pose slot values stay finite and bounded (sanity gate). */
public fun CharacterPose.isSane(maxOffset: Double = 2000.0): Boolean =
    slots.values.all { slot ->
        slot.offset.isFinite() &&
            abs(slot.offset.x) <= maxOffset &&
            abs(slot.offset.y) <= maxOffset &&
            slot.rotationDegrees.isFinite() &&
            slot.scaleX in 0.05..8.0 &&
            slot.scaleY in 0.05..8.0 &&
            slot.opacity in 0.0..1.0
    }

/** Largest slot offset magnitude in the pose (motion amount metric). */
public fun CharacterPose.motionAmount(): Double =
    slots.values.maxOfOrNull { slot ->
        slot.offset.distanceTo(Point2.ZERO) + abs(slot.rotationDegrees) * 0.5
    } ?: 0.0

/** Pose difference metric between two poses (for blend diagnostics). */
public fun poseDistance(
    a: CharacterPose,
    b: CharacterPose,
): Double {
    val keys = a.slots.keys + b.slots.keys
    if (keys.isEmpty()) return 0.0
    var sum = 0.0
    for (key in keys) {
        val slotA = a.slot(key)
        val slotB = b.slot(key)
        sum += slotA.offset.distanceTo(slotB.offset)
        sum += abs(shortestAngleDelta(slotA.rotationDegrees, slotB.rotationDegrees)) * 0.5
        sum += abs(slotA.scaleX - slotB.scaleX) * 40.0
        sum += abs(slotA.scaleY - slotB.scaleY) * 40.0
    }
    return sum / max(1, keys.size)
}
