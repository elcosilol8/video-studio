package com.rotalex.videostudio.core.engine.platform

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import kotlin.math.abs

class CharacterTest {
    @Test
    fun vec2Math() {
        val a = Vec2(3.0, 4.0)
        assertEquals(5.0, a.length(), 1e-9)
        assertEquals(Vec2(4.0, 6.0), a + Vec2(1.0, 2.0))
        assertEquals(11.0, a.dot(Vec2(1.0, 2.0)), 1e-9)
        assertEquals(90.0, Vec2(1.0, 0.0).rotated(90.0).angleDegrees(), 1e-9)
        assertEquals(Vec2.ZERO, Vec2.ZERO.normalized())
    }

    @Test
    fun angleHelpers() {
        assertEquals(-170.0, normalizeAngleDegrees(190.0), 1e-9)
        assertEquals(20.0, angleDeltaDegrees(170.0, -170.0), 1e-9)
        assertEquals(-180.0, lerpAngleDegrees(170.0, -170.0, 0.5).let { if (it == 180.0) -180.0 else it }, 1e-9)
        assertEquals(120.0, clampJointAngle(170.0, 90.0, -30.0, 30.0), 1e-9)
    }

    @Test
    fun forwardKinematicsRestPose() {
        val skeleton = HumanoidRig.skeleton()
        val transforms = forwardKinematics(skeleton, HumanoidRig.restPose())
        assertEquals(HumanoidRig.bones.size, transforms.size)
        val head = transforms.getValue("head")
        assertTrue(head.end.y > head.start.y)
        val bounds = poseBounds(skeleton, HumanoidRig.restPose())
        assertTrue(bounds.height > 1.2)
        assertTrue(bounds.width > 0.3)
    }

    @Test
    fun forwardKinematicsJointLimits() {
        val skeleton = HumanoidRig.skeleton()
        val extreme = Pose(mapOf("head" to 90.0 + 500.0))
        val transforms = forwardKinematics(skeleton, extreme)
        val headBone = skeleton.bone("head")
        val local = headBone.clampAngle(590.0)
        assertTrue(abs(angleDeltaDegrees(headBone.restAngleDegrees, local)) <= headBone.maxOffsetDegrees + 1e-9)
        assertNotNull(transforms["head"])
    }

    @Test
    fun twoBoneIkReachesTarget() {
        val origin = Vec2(0.0, 0.0)
        val target = Vec2(0.4, 0.3)
        val result = solveTwoBoneIk(origin, 0.3, 0.3, target, bendSign = -1)
        assertTrue(result.reachedTarget)
        assertEquals(0.0, result.endEffector.distanceTo(target), 1e-6)
        val far = solveTwoBoneIk(origin, 0.3, 0.3, Vec2(2.0, 0.0), bendSign = 1)
        assertFalse(far.reachedTarget)
        assertEquals(0.6, far.endEffector.length(), 1e-6)
    }

    @Test
    fun fabrikChain() {
        val lengths = listOf(0.3, 0.3, 0.3)
        val initial = listOf(Vec2(0.0, 0.0), Vec2(0.3, 0.0), Vec2(0.6, 0.0), Vec2(0.9, 0.0))
        val solved = solveFabrik(Vec2.ZERO, lengths, initial, Vec2(0.4, 0.4))
        assertEquals(Vec2.ZERO, solved.first())
        assertTrue(solved.last().distanceTo(Vec2(0.4, 0.4)) < 0.01)
        for (i in lengths.indices) {
            assertEquals(lengths[i], solved[i].distanceTo(solved[i + 1]), 1e-6)
        }
    }

    @Test
    fun poseBlendingAndMirror() {
        val a = Pose(mapOf("head" to 80.0, "upper-arm-right" to -90.0))
        val b = Pose(mapOf("head" to 100.0, "upper-arm-right" to -30.0))
        val mid = blendPoses(a, b, 0.5)
        assertEquals(90.0, mid.anglesDegrees["head"]!!, 1e-9)
        assertEquals(-60.0, mid.anglesDegrees["upper-arm-right"]!!, 1e-9)
        val mirrored = mirrorPose(Pose(mapOf("upper-arm-right" to -30.0)), HumanoidRig.mirrorMap)
        assertEquals(210.0 - 360.0, mirrored.anglesDegrees["upper-arm-left"]!!, 1e-9)
        val weighted = blendPosesWeighted(listOf(a to 1.0, b to 1.0))
        assertEquals(90.0, weighted.anglesDegrees["head"]!!, 1e-9)
    }

    @Test
    fun animationClipSampling() {
        val clip =
            AnimationClip(
                "wave",
                listOf(
                    Keyframe(0.0, Pose(mapOf("head" to 80.0)), Easing.LINEAR),
                    Keyframe(1.0, Pose(mapOf("head" to 100.0)), Easing.LINEAR),
                    Keyframe(2.0, Pose(mapOf("head" to 80.0)), Easing.LINEAR),
                ),
                ClipLoopMode.LOOP,
            )
        assertEquals(90.0, clip.sample(0.5).anglesDegrees["head"]!!, 1e-9)
        assertEquals(clip.sample(0.5), clip.sample(2.5))
        assertEquals(3, clip.sampleStrip(3).size)
        assertEquals(1.0, clip.retimed(2.0).durationSeconds, 1e-9)
        val pingPong = AnimationClip("pp", clip.keyframes, ClipLoopMode.PING_PONG)
        assertEquals(pingPong.sample(0.5), pingPong.sample(3.5))
    }

    @Test
    fun easingCurves() {
        for (easing in Easing.entries) {
            assertEquals(0.0, easing.apply(0.0), 1e-9, easing.name)
            assertEquals(1.0, easing.apply(1.0), 1e-9, easing.name)
        }
        assertTrue(Easing.EASE_OUT.apply(0.5) > 0.5)
        assertTrue(Easing.EASE_IN.apply(0.5) < 0.5)
    }

    @Test
    fun springSettles() {
        val spring = SpringJoint(stiffness = 40.0, damping = 8.0)
        repeat(300) { spring.step(1.0, 1.0 / 60.0) }
        assertTrue(spring.settledAt(1.0, epsilon = 0.01))
        assertEquals(1.0, spring.current(), 0.01)
    }

    @Test
    fun lipSyncSampling() {
        val track =
            LipSyncTrack(
                listOf(
                    PhonemeEvent("a", 0.0, 0.2),
                    PhonemeEvent("p", 0.2, 0.1),
                    PhonemeEvent("o", 0.3, 0.2),
                ),
            )
        assertTrue(track.sample(0.1).jawOpen > 0.6)
        assertTrue(track.sample(0.25).lipPress > 0.8)
        assertTrue(track.sample(0.4).lipRound > 0.6)
        assertTrue(track.sample(2.0).jawOpen < 0.1)
        assertEquals(3, track.eventsIn(0.0, 1.0).size)
    }

    @Test
    fun approximatePhonemesSpanish() {
        val events =
            approximatePhonemes(
                listOf("hola" to TimeWindow(0, 400), "mundo" to TimeWindow(400, 900)),
            )
        assertTrue(events.isNotEmpty())
        assertTrue(events.any { it.phoneme == "o" })
        assertTrue(events.any { it.phoneme == "m" })
        assertTrue(events.all { it.durationSeconds > 0 })
    }

    @Test
    fun blinkAndGazeDeterministic() {
        val blinkA = BlinkTrack(42)
        val blinkB = BlinkTrack(42)
        for (t in listOf(0.0, 1.3, 2.7, 5.1, 9.9)) {
            assertEquals(blinkA.blinkAt(t), blinkB.blinkAt(t), 1e-12)
            assertTrue(blinkA.blinkAt(t) in 0.0..1.0)
        }
        assertTrue(blinkA.blinkCountUntil(60.0) in 5..40)
        val gaze = GazeTrack(42)
        assertEquals(gaze.gazeAt(3.3), GazeTrack(42).gazeAt(3.3))
        assertTrue(abs(gaze.gazeAt(3.3).x) <= 0.6)
    }

    @Test
    fun expressionBlendingAndMood() {
        val mid = blendExpressions(Expressions.happy, Expressions.sad, 0.5)
        assertTrue(mid.valence in -0.2..0.2)
        assertEquals("joyful", expressionForMood(0.95, 0.85).id)
        assertEquals("neutral", expressionForMood(0.0, 0.0).id)
        val face = composeFace(Expressions.happy, 1.0, Visemes.a, blink = 0.0, gaze = Vec2.ZERO)
        assertTrue(face.weight("jaw-open") > 0.8)
        assertTrue(face.eyeOpenness() > 0.8)
        val closed = composeFace(Expressions.neutral, 1.0, Visemes.rest, blink = 1.0, gaze = Vec2.ZERO)
        assertTrue(closed.eyeOpenness() < 0.1)
    }

    @Test
    fun emotionTrackDecaysToBaseline() {
        val track =
            EmotionTrack(
                baseline = EmotionState.NEUTRAL,
                beats = listOf(EmotionBeat(1.0, EmotionState(0.9, 0.8, 0.5), 1.0, "payoff")),
            )
        assertTrue(track.sample(1.0).pleasure > 0.8)
        assertTrue(track.sample(30.0).pleasure < 0.05)
        assertEquals(Expressions.joyful.id, track.expressionAt(1.0).id)
    }

    @Test
    fun behaviorMachineTransitionsAndDwell() {
        val machine = BehaviorMachine()
        assertEquals(BehaviorState.IDLE, machine.state)
        assertTrue(machine.fire(BehaviorEvent.SPEECH_START, 0.0) is TransitionOutcome.Moved)
        assertEquals(BehaviorState.SPEAKING, machine.state)
        val tooSoon = machine.fire(BehaviorEvent.SPEECH_END, 0.1)
        assertTrue(tooSoon is TransitionOutcome.Stayed)
        assertTrue(machine.fire(BehaviorEvent.SPEECH_END, 1.0) is TransitionOutcome.Moved)
        assertEquals(BehaviorState.IDLE, machine.state)
        assertTrue(machine.fire(BehaviorEvent.SUCCESS, 2.0) is TransitionOutcome.Moved)
        assertEquals(BehaviorState.CELEBRATING, machine.state)
        machine.fire(BehaviorEvent.RESET, 2.1)
        assertEquals(BehaviorState.IDLE, machine.state)
    }

    @Test
    fun gestureTimelineAndPicking() {
        val timeline = GestureTimeline()
        val wave = Gestures.require("wave-hello")
        assertEquals(0.0, timeline.schedule(wave, 0.0))
        val second = timeline.schedule(Gestures.require("nod-greeting"), 0.2)
        assertNotNull(second)
        assertTrue(second!! >= wave.durationSeconds)
        assertNotNull(timeline.poseAt(0.5))
        assertNull(timeline.poseAt(100.0))
        val picked = pickGesture(GestureCategory.EMOTIONAL, EmotionState(0.9, 0.9, 0.5), SeededRandom(1))
        assertNotNull(picked)
        assertEquals(GestureCategory.EMOTIONAL, picked!!.category)
    }

    @Test
    fun idleAndBeatScheduling() {
        val idle = IdleScheduler(seed = 7)
        val planned = idle.plan(listOf(0.0 to 12.0), EmotionState.NEUTRAL)
        assertTrue(planned.isNotEmpty())
        assertTrue(planned.all { it.endSeconds <= 12.0 })
        val beats = (0 until 10).map { SpeechBeat(it * 1.0, 0.9, "palabra$it") }
        val scheduled = scheduleBeatGestures(beats, EmotionState(0.5, 0.6, 0.0), seed = 3)
        assertTrue(scheduled.isNotEmpty())
        assertTrue(scheduled.zipWithNext().all { (a, b) -> b.startSeconds >= a.endSeconds - 0.001 })
    }
}
