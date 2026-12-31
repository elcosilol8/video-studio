package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SchedulerEdgeTest {
    private fun ledger(
        cpu: Int = 4,
        quotaCpu: Int? = null,
    ): ReservationLedger =
        ReservationLedger(
            capacity = ResourceVector(cpu, 8_000_000_000, cpu, ioSlots = 4),
            defaultAccountQuota = quotaCpu?.let { ResourceVector(it, 8_000_000_000, it, ioSlots = 4) },
        )

    @Test
    fun resourceVectorMath() {
        val a = ResourceVector(2, 100, 1, 1, 0)
        val b = ResourceVector(1, 50, 1, 0, 1)
        assertEquals(ResourceVector(3, 150, 2, 1, 1), a + b)
        assertEquals(ResourceVector(1, 50, 0, 1, -1), a - b)
        assertTrue(a.covers(ResourceVector(2, 100, 1, 1, 0)))
        assertFalse(a.covers(b))
        assertEquals("gpu_slots", a.firstShortfall(b)?.first)
        assertEquals(ResourceVector(4, 200, 2, 2, 0), a.scaled(2))
        val utilization = a.utilizationOf(ResourceVector(4, 200, 2, 2, 1))
        assertEquals(0.5, utilization["cpu_slots"]!!, 1e-9)
    }

    @Test
    fun fairnessWeightedShares() {
        val tracker = FairnessTracker()
        tracker.setWeight(AccountId("paid"), 2.0)
        tracker.setWeight(AccountId("free"), 1.0)
        // Same virtual service target: paid does 2x work for same charge.
        tracker.recordWork(AccountId("paid"), 200.0)
        tracker.recordWork(AccountId("free"), 100.0)
        assertEquals(
            tracker.virtualServiceOf(AccountId("paid")),
            tracker.virtualServiceOf(AccountId("free")),
            1e-9,
        )
        val shares = tracker.workShares()
        assertEquals(2.0 / 3.0, shares["paid"]!!, 1e-9)
    }

    @Test
    fun fairnessNewAccountDoesNotMonopolize() {
        val tracker = FairnessTracker()
        repeat(20) { tracker.recordWork(AccountId("veteran"), 10.0) }
        val finishNew = tracker.virtualFinish(AccountId("newcomer"), 10.0)
        val finishVeteran = tracker.virtualFinish(AccountId("veteran"), 10.0)
        // Newcomer starts at current virtual time, not zero: its finish tag
        // is not dramatically below the veteran's.
        assertTrue(finishNew >= finishVeteran - 10.0)
    }

    @Test
    fun schedulerFairAcrossAccounts() {
        val scheduler = Scheduler(ledger(cpu = 1, quotaCpu = 4))

        fun spec(account: String) =
            JobSpec(
                AccountId(account),
                ProjectId("p1"),
                FrameRange(0, 60),
                resourcesPerChunk = ResourceVector(1, 100_000_000, 1),
            )
        // Heavy account submits many jobs first; light account must still
        // get dispatched early once fairness accounting charges heavy.
        val heavyJobs = (1..6).map { scheduler.submit(spec("heavy"), LogicalTime(0)).valueOrNull()!! }
        val lightJob = scheduler.submit(spec("light"), LogicalTime(0)).valueOrNull()!!
        val dispatchedOrder = mutableListOf<String>()
        var now = LogicalTime(0)
        repeat(7) {
            val dispatched = scheduler.dispatch(1, now)
            assertEquals(1, dispatched.size)
            dispatchedOrder +=
                dispatched
                    .first()
                    .task.account.value
            scheduler.completeTask(dispatched.first().task.id, now)
            now += 1000
        }
        // Light appears within the first half, not last.
        assertTrue(dispatchedOrder.indexOf("light") <= 3, "order=$dispatchedOrder")
        assertTrue(heavyJobs.isNotEmpty() && lightJob.id.isNotEmpty())
    }

    @Test
    fun impossibleJobFailsLoudlyAtDispatch() {
        val scheduler = Scheduler(ledger(cpu = 1))
        val job =
            scheduler
                .submit(
                    JobSpec(
                        AccountId("cuenta-a"),
                        ProjectId("p1"),
                        FrameRange(0, 60),
                        resourcesPerChunk = ResourceVector(cpuSlots = 99, memoryBytes = 1, encodeSlots = 1),
                    ),
                    LogicalTime(0),
                ).valueOrNull()!!
        val dispatched = scheduler.dispatch(1, LogicalTime(0))
        assertTrue(dispatched.isEmpty())
        assertEquals(JobState.FAILED, scheduler.job(job.id)?.state)
        val task = scheduler.tasksOf(job.id).first()
        assertEquals(TaskState.FAILED, task.state)
        assertTrue(task.lastError?.contains("capacity") == true)
    }

    @Test
    fun splitPolicyBoundsRespected() {
        val policy =
            SplitPolicy(
                targetChunkFrames = 100,
                minChunkFrames = 50,
                maxChunkFrames = 150,
                maxChunks = 10,
                gopSize = 50,
            )
        val plan = CanonicalSplitter.split(FrameRange(0, 1000), policy)
        assertEquals(emptyList<String>(), plan.validate())
        assertTrue(plan.chunks.size <= 10)
        assertTrue(plan.chunks.all { it.frames in 1..150 })
        // maxChunks binding: huge range, few chunks allowed.
        val capped =
            CanonicalSplitter.split(
                FrameRange(0, 100_000),
                SplitPolicy(60, 15, 240, maxChunks = 100, gopSize = 60),
            )
        assertTrue(capped.chunks.size <= 100)
        assertEquals(100_000L, capped.chunks.sumOf { it.frames })
    }

    @Test
    fun deadlineLaxityOrdering() {
        val jobs =
            listOf(
                DeadlineJob("relaxed", AccountId("a"), 10.0, LogicalTime(0), LogicalTime(100_000), JobPriority.NORMAL),
                DeadlineJob("urgent", AccountId("a"), 90.0, LogicalTime(0), LogicalTime(100), JobPriority.NORMAL),
            )
        val ordered = DeadlinePolicy.orderByLaxity(jobs, LogicalTime(0), throughputUnitsPerMillis = 1.0)
        assertEquals("urgent", ordered.first().id)
        assertTrue(jobs[1].isFeasible(LogicalTime(0), 1.0))
        assertFalse(jobs[1].isFeasible(LogicalTime(50), 1.0))
    }

    @Test
    fun quotaPerAccountLimits() {
        val quotas =
            QuotaWindows(
                limits = listOf(QuotaLimit(QuotaKind.RENDERS, 60_000, 2)),
                perAccountLimits =
                    mapOf(
                        "paid" to listOf(QuotaLimit(QuotaKind.RENDERS, 60_000, 100)),
                    ),
            )
        repeat(2) {
            assertTrue(quotas.consume(AccountId("free"), QuotaKind.RENDERS, 1, LogicalTime(0)).isOk)
        }
        assertFalse(quotas.consume(AccountId("free"), QuotaKind.RENDERS, 1, LogicalTime(0)).isOk)
        repeat(10) {
            assertTrue(quotas.consume(AccountId("paid"), QuotaKind.RENDERS, 1, LogicalTime(0)).isOk)
        }
    }
}
