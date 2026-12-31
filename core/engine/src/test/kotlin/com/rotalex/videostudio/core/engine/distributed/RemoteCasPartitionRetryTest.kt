package com.rotalex.videostudio.core.engine.distributed
import com.rotalex.videostudio.core.engine.segments.CasKeys
import com.rotalex.videostudio.core.engine.segments.CasObjectKind
import com.rotalex.videostudio.core.engine.segments.FrameRate
import com.rotalex.videostudio.core.engine.segments.SegmentPlanner
import com.rotalex.videostudio.core.engine.segments.Sha256
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RemoteCasPartitionRetryTest {
    private fun key(seed: String) = CasKeys.contentKey(CasObjectKind.ENCODED_SEGMENT, seed.encodeToByteArray())

    @Test fun casPutGetRoundTrip() {
        val cas = InMemoryRemoteCas()
        val bytes = "encoded-segment-bytes".encodeToByteArray()
        val result = cas.put(key("a"), bytes, Sha256.hex(bytes), "w1", 7L)
        assertTrue(result is CasPutResult.Stored)
        assertTrue(cas.contains(key("a")))
        assertArrayEquals(bytes, cas.get(key("a")))
        assertEquals(bytes.size.toLong(), cas.totalBytes())
    }

    @Test fun casPutIdempotentAndConflict() {
        val cas = InMemoryRemoteCas()
        val bytes = "bytes".encodeToByteArray()
        cas.put(key("a"), bytes, Sha256.hex(bytes), "w1", 1L)
        val again = cas.put(key("a"), bytes, Sha256.hex(bytes), "w2", 2L)
        assertTrue(again is CasPutResult.AlreadyPresent)
        val other = "other".encodeToByteArray()
        val conflict = cas.put(key("a"), other, Sha256.hex(other), "w2", 3L)
        assertTrue(conflict is CasPutResult.KeyConflict)
        assertArrayEquals(bytes, cas.get(key("a")))
    }

    @Test fun casRejectsDigestMismatch() {
        val cas = InMemoryRemoteCas()
        val bytes = "bytes".encodeToByteArray()
        val result = cas.put(key("a"), bytes, Sha256.hex("different"), "w1", 1L)
        assertTrue(result is CasPutResult.DigestMismatch)
        assertFalse(cas.contains(key("a")))
        assertNull(cas.get(key("a")))
    }

    @Test fun casPresentKeysBatch() {
        val cas = InMemoryRemoteCas()
        val bytes = "b".encodeToByteArray()
        cas.put(key("a"), bytes, Sha256.hex(bytes), "w1", 1L)
        assertEquals(setOf(key("a")), cas.presentKeys(listOf(key("a"), key("b"))))
    }

    @Test fun uploadChunkPlanning() {
        val ranges = UploadPlanner.chunkRanges(10L, 4)
        assertEquals(listOf(0L to 4L, 4L to 4L, 8L to 2L), ranges)
        assertTrue(UploadPlanner.isComplete(10L, ranges))
        val missing = UploadPlanner.missingRanges(10L, listOf(0L to 4L, 8L to 2L))
        assertEquals(listOf(4L to 4L), missing)
        assertFalse(UploadPlanner.isComplete(10L, listOf(0L to 4L)))
    }

    @Test fun partitionAssignsEverySegmentOnce() {
        val plan = SegmentPlanner.plan(3600L, FrameRate.FPS_30)
        val workers = listOf(WorkerCapacity("w1", 2), WorkerCapacity("w2", 2), WorkerCapacity("w3", 1))
        for (strategy in PartitionStrategy.entries) {
            val assignments = SegmentPartition.partition(plan, workers, strategy)
            val all = assignments.flatMap { it.segmentIndexes }.sorted()
            assertEquals(plan.segments.map { it.index }, all, strategy.name)
            assertTrue(SegmentPartition.makespanMillis(assignments) > 0L)
            assertTrue(SegmentPartition.imbalance(assignments) >= 1.0)
        }
    }

    @Test fun partitionRespectsSpeed() {
        val plan = SegmentPlanner.plan(3600L, FrameRate.FPS_30)
        val workers = listOf(WorkerCapacity("fast", 4, relativeSpeed = 4.0), WorkerCapacity("slow", 1, relativeSpeed = 1.0))
        val assignments = SegmentPartition.partition(plan, workers, PartitionStrategy.LONGEST_FIRST)
        val fast = assignments.first { it.workerId == "fast" }
        val slow = assignments.first { it.workerId == "slow" }
        assertTrue(fast.segmentCount >= slow.segmentCount)
    }

    @Test fun tasksForPlanPrioritized() {
        val plan = SegmentPlanner.plan(1800L, FrameRate.FPS_30)
        val keys = plan.segments.associate { it.index to key("s${it.index}") }
        val tasks = SegmentPartition.tasksFor(plan, keys)
        assertEquals(plan.segments.size, tasks.size)
        assertEquals(tasks.map { it.priority }.sortedDescending(), tasks.map { it.priority })
        assertThrows(IllegalArgumentException::class.java) {
            SegmentPartition.tasksFor(plan, emptyMap())
        }
    }

    @Test fun retryBackoffDeterministicAndBounded() {
        val policy = RetryPolicy(maxAttempts = 5, baseDelayMillis = 250L, maxDelayMillis = 5000L)
        val first = IdempotentRetry.delayMillis(policy, 1, "op:seg:abc")
        assertEquals(first, IdempotentRetry.delayMillis(policy, 1, "op:seg:abc"))
        assertTrue(first in 100L..500L)
        val later = IdempotentRetry.delayMillis(policy, 10, "op:seg:abc")
        assertTrue(later <= 5000L * 2L)
        assertTrue(IdempotentRetry.totalDelayBudgetMillis(policy, "op:seg:abc") > 0L)
    }

    @Test fun retryPolicyDecisions() {
        val policy = RetryPolicy(maxAttempts = 3)
        assertTrue(IdempotentRetry.shouldRetry(policy, 1, ErrorClass.TRANSIENT))
        assertFalse(IdempotentRetry.shouldRetry(policy, 3, ErrorClass.TRANSIENT))
        assertFalse(IdempotentRetry.shouldRetry(policy, 1, ErrorClass.PERMANENT))
        assertFalse(IdempotentRetry.shouldRetry(policy, 1, ErrorClass.LEASE_LOST))
        assertEquals("upload:seg:x", IdempotentRetry.idempotencyKey("upload", "seg:x"))
    }

    @Test fun deterministicUnitRange() {
        for (salt in 0 until 50) {
            val unit = IdempotentRetry.deterministicUnit("seed-$salt", salt)
            assertTrue(unit in 0.0..1.0)
        }
        assertEquals(IdempotentRetry.deterministicUnit("s", 1), IdempotentRetry.deterministicUnit("s", 1), 0.0)
    }

    @Test fun dedupLedgerSemantics() {
        val ledger = DedupLedger()
        val entry = LedgerEntry("op:1", Sha256.hex("result"), LamportTimestamp(1L, "w1"), "w1")
        assertTrue(ledger.record(entry) is DedupLedger.RecordResult.Recorded)
        assertTrue(ledger.record(entry) is DedupLedger.RecordResult.DuplicateIdentical)
        val conflict = ledger.record(entry.copy(resultDigestHex = Sha256.hex("other")))
        assertTrue(conflict is DedupLedger.RecordResult.Conflict)
        assertEquals(entry, ledger.entry("op:1"))
        assertEquals(1, ledger.size())
    }
}
