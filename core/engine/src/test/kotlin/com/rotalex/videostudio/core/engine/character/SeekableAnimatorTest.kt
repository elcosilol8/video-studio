package com.rotalex.videostudio.core.engine.character

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SeekableAnimatorTest {
    private fun animator(): SeekableAnimator =
        SeekableAnimator(
            states =
                mapOf(
                    "idle" to HumanoidPoses.idleClip(),
                    "wave" to HumanoidPoses.waveClip(),
                ),
            initial = "idle",
            events =
                listOf(
                    AnimatorEvent(atSeconds = 1.0, state = "wave", fadeSeconds = 0.3),
                    AnimatorEvent(atSeconds = 3.0, state = "idle", fadeSeconds = 0.3),
                ),
        )

    @Test fun sampleIsPureInAnyOrder() {
        val animator = animator()
        val times = listOf(0.0, 0.9, 1.15, 1.6, 2.9, 3.15, 4.0)
        val forward = times.map { animator.sample(it) }
        val reversed = times.reversed().map { animator.sample(it) }.reversed()
        assertEquals(forward, reversed)
    }

    @Test fun seekMatchesImperativeMachine() {
        val seekable = animator()
        val machine =
            AnimatorStateMachine(
                mapOf(
                    "idle" to HumanoidPoses.idleClip(),
                    "wave" to HumanoidPoses.waveClip(),
                ),
                "idle",
            )
        machine.goTo("wave", at = 1.0, fade = 0.3)
        machine.goTo("idle", at = 3.0, fade = 0.3)
        for (t in listOf(3.15, 3.5, 5.0)) {
            assertEquals(machine.sample(t), seekable.sample(t), "t=$t")
        }
        assertEquals("idle", seekable.stateAt(0.5))
        assertEquals("wave", seekable.stateAt(2.0))
        assertEquals("idle", seekable.stateAt(3.5))
        assertTrue(seekable.isTransitioning(1.15))
    }

    @Test fun unknownEventStateRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            SeekableAnimator(
                states = mapOf("idle" to HumanoidPoses.idleClip()),
                initial = "idle",
                events = listOf(AnimatorEvent(1.0, "dance")),
            )
        }
    }

    @Test fun evaluatorWithPoseSourceSeeksPurely() {
        val animator = animator()
        val evaluator =
            CharacterEvaluator(
                rig = Rig.humanoid(),
                poseConfig =
                    CharacterPoseConfig(poseSource = { t -> animator.sample(t) }),
            )
        val late = evaluator.evaluate(2.0)
        val early = evaluator.evaluate(0.5)
        val lateAgain = evaluator.evaluate(2.0)
        assertEquals(late.pose, lateAgain.pose)
        assertEquals(late.joints, lateAgain.joints)
        assertTrue(early.pose != late.pose)
    }
}
