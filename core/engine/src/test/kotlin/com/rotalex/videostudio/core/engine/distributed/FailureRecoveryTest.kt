package com.rotalex.videostudio.core.engine.distributed
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FailureRecoveryTest {
    @Test fun healthClassification() {
        assertEquals(WorkerHealth.HEALTHY, FailureRecovery.classifyHealth(100L, 110L, 20L, 100L))
        assertEquals(WorkerHealth.SUSPECT, FailureRecovery.classifyHealth(100L, 150L, 20L, 100L))
        assertEquals(WorkerHealth.DEAD, FailureRecovery.classifyHealth(100L, 500L, 20L, 100L))
    }

    @Test fun drainDecisions() {
        val dead = WorkerLiveness("w1", WorkerHealth.DEAD, 0L, 10, 0)
        val flaky = WorkerLiveness("w2", WorkerHealth.SUSPECT, 0L, 1, 9)
        val healthy = WorkerLiveness("w3", WorkerHealth.HEALTHY, 0L, 10, 1)
        assertTrue(dead.shouldDrain)
        assertTrue(flaky.shouldDrain)
        assertFalse(healthy.shouldDrain)
        assertEquals(listOf("w1", "w2"), FailureRecovery.workersToDrain(listOf(dead, flaky, healthy)))
        assertEquals(0.9, flaky.failureRate, 1e-9)
    }

    @Test fun recoveryPlanStates() {
        val workers = listOf(WorkerLiveness("w1", WorkerHealth.HEALTHY, 100L, 5, 0))
        val continuing =
            FailureRecovery.plan(
                QueueStats(queued = 3, leased = 1, completed = 6, failed = 0, dead = 0),
                workers,
                listOf("segment-2"),
                emptyList(),
            )
        assertTrue(continuing.canFinish)
        assertEquals(listOf("segment-2"), continuing.requeueTaskIds)
        val stuck =
            FailureRecovery.plan(
                QueueStats(queued = 3, leased = 0, completed = 6, failed = 0, dead = 1),
                workers,
                emptyList(),
                listOf("segment-9"),
            )
        assertFalse(stuck.canFinish)
        assertTrue(stuck.reason.contains("dead"))
        val noWorkers =
            FailureRecovery.plan(
                QueueStats(queued = 3, leased = 0, completed = 6, failed = 0, dead = 0),
                emptyList(),
                emptyList(),
                emptyList(),
            )
        assertFalse(noWorkers.canFinish)
    }

    @Test fun deadlineFeasibility() {
        assertTrue(FailureRecovery.canMeetDeadline(0L, 0, 0L))
        assertFalse(FailureRecovery.canMeetDeadline(1000L, 0, 100000L))
        assertTrue(FailureRecovery.canMeetDeadline(4000L, 4, 10000L))
        assertFalse(FailureRecovery.canMeetDeadline(400000L, 4, 10000L))
    }
}
