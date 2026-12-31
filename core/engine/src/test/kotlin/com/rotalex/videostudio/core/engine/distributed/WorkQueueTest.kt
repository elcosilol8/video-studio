package com.rotalex.videostudio.core.engine.distributed
import com.rotalex.videostudio.core.engine.segments.CasKey
import com.rotalex.videostudio.core.engine.segments.CasKeys
import com.rotalex.videostudio.core.engine.segments.CasObjectKind
import com.rotalex.videostudio.core.engine.segments.FrameRange
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class WorkQueueTest {
    private fun key(index: Int): CasKey = CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, "segment-$index".encodeToByteArray())

    private fun task(
        index: Int,
        priority: Int = 0,
    ): SegmentTask = SegmentTask("segment-$index", index, FrameRange(index * 300L, index * 300L + 300L), key(index), priority)

    private fun queueWith(
        count: Int,
        maxAttempts: Int = 3,
    ): WorkQueue {
        val queue = WorkQueue(maxAttempts = maxAttempts, leaseDurationCounters = 10L)
        for (i in 0 until count) assertTrue(queue.enqueue(task(i)))
        return queue
    }

    @Test fun leaseCompleteHappyPath() {
        val queue = queueWith(3)
        val (leased, lease) = queue.lease("w1", LamportTimestamp(1L, "coord"))!!
        val result = queue.complete(leased.taskId, lease.fencingToken, leased.expectedKey)
        assertTrue(result is CompletionResult.Accepted)
        assertEquals(TaskState.COMPLETED, queue.stateOf(leased.taskId))
        assertEquals(1, queue.stats().completed)
    }

    @Test fun duplicateEnqueueRejected() {
        val queue = queueWith(1)
        assertFalse(queue.enqueue(task(0)))
    }

    @Test fun priorityOrdering() {
        val queue = WorkQueue()
        queue.enqueue(task(0, priority = 1))
        queue.enqueue(task(1, priority = 9))
        queue.enqueue(task(2, priority = 5))
        val (first, _) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        assertEquals(1, first.segmentIndex)
    }

    @Test fun fencingRejectsStaleWorker() {
        val queue = queueWith(1)
        val (_, firstLease) = queue.lease("slow", LamportTimestamp(1L, "c"))!!
        // Lease expires (duration 10), another worker takes over.
        val (taskAgain, secondLease) = queue.lease("fast", LamportTimestamp(100L, "c"))!!
        assertTrue(secondLease.fencingToken > firstLease.fencingToken)
        val stale = queue.complete(taskAgain.taskId, firstLease.fencingToken, taskAgain.expectedKey)
        assertTrue(stale is CompletionResult.StaleFencingToken)
        val fresh = queue.complete(taskAgain.taskId, secondLease.fencingToken, taskAgain.expectedKey)
        assertTrue(fresh is CompletionResult.Accepted)
    }

    @Test fun wrongResultKeyRejected() {
        val queue = queueWith(2)
        val (leased, lease) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        val result = queue.complete(leased.taskId, lease.fencingToken, key(99))
        assertTrue(result is CompletionResult.WrongResultKey)
        assertEquals(TaskState.LEASED, queue.stateOf(leased.taskId))
    }

    @Test fun duplicateCompletionIdempotent() {
        val queue = queueWith(1)
        val (leased, lease) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        queue.complete(leased.taskId, lease.fencingToken, leased.expectedKey)
        val again = queue.complete(leased.taskId, lease.fencingToken, leased.expectedKey)
        assertTrue(again is CompletionResult.AlreadyCompleted)
        assertTrue(queue.isDone())
    }

    @Test fun heartbeatExtendsLease() {
        val queue = queueWith(1)
        val (leased, lease) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        assertTrue(queue.heartbeat(leased.taskId, lease.fencingToken, LamportTimestamp(5L, "c")))
        assertFalse(queue.heartbeat(leased.taskId, lease.fencingToken + 99L, LamportTimestamp(5L, "c")))
        // Still leased at counter 14 thanks to heartbeat extension to 15.
        assertNull(queue.lease("w2", LamportTimestamp(14L, "c")))
    }

    @Test fun failureRequeuesThenDies() {
        val queue = queueWith(1, maxAttempts = 2)
        val (t1, l1) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        assertEquals(TaskState.QUEUED, queue.fail(t1.taskId, l1.fencingToken, "boom"))
        val (t2, l2) = queue.lease("w2", LamportTimestamp(2L, "c"))!!
        assertEquals(TaskState.DEAD, queue.fail(t2.taskId, l2.fencingToken, "boom again"))
        assertEquals(1, queue.deadTasks().size)
        assertNull(queue.lease("w3", LamportTimestamp(3L, "c")))
    }

    @Test fun expiredLeaseReclaimed() {
        val queue = queueWith(1, maxAttempts = 3)
        queue.lease("w1", LamportTimestamp(1L, "c"))
        val reclaimed = queue.reclaimExpired(100L)
        assertEquals(listOf("segment-0"), reclaimed)
        assertEquals(TaskState.QUEUED, queue.stateOf("segment-0"))
    }

    @Test fun unknownTaskHandling() {
        val queue = queueWith(1)
        assertTrue(queue.complete("nope", 1L, key(0)) is CompletionResult.UnknownTask)
        assertNull(queue.stateOf("nope"))
        assertNull(queue.fail("nope", 1L, "x"))
    }

    @Test fun statsMath() {
        val queue = queueWith(4)
        val (leased, lease) = queue.lease("w1", LamportTimestamp(1L, "c"))!!
        queue.complete(leased.taskId, lease.fencingToken, leased.expectedKey)
        val stats = queue.stats()
        assertEquals(4, stats.total)
        assertEquals(0.25, stats.completionFraction, 1e-9)
    }
}
