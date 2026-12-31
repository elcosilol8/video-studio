package com.rotalex.videostudio.core.engine.engine2.scheduler

import com.rotalex.videostudio.core.engine.engine2.cas.AccountId
import com.rotalex.videostudio.core.engine.engine2.cas.ProjectId
import com.rotalex.videostudio.core.engine.engine2.core.FrameRange
import com.rotalex.videostudio.core.engine.engine2.core.LogicalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SplittingTest {
    @Test
    fun canonicalSplitCoversRangeExactly() {
        val plan = CanonicalSplitter.split(FrameRange(0, 1800), SplitPolicy.DEFAULT)
        assertEquals(emptyList<String>(), plan.validate())
        assertTrue(plan.chunks.size in 20..40)
        assertTrue(plan.chunks.all { it.frames <= SplitPolicy.DEFAULT.maxChunkFrames })
    }

    @Test
    fun splitIsDeterministic() {
        val a = CanonicalSplitter.split(FrameRange(0, 1000), SplitPolicy.DEFAULT)
        val b = CanonicalSplitter.split(FrameRange(0, 1000), SplitPolicy.DEFAULT)
        assertEquals(a.chunks.map { it.range }, b.chunks.map { it.range })
    }

    @Test
    fun shortRangeSingleChunk() {
        val plan = CanonicalSplitter.split(FrameRange(0, 30), SplitPolicy.DEFAULT)
        assertEquals(1, plan.chunks.size)
        assertEquals(FrameRange(0, 30), plan.chunks.first().range)
    }

    @Test
    fun gopAlignmentPreferred() {
        val plan = CanonicalSplitter.split(FrameRange(0, 1800), SplitPolicy.DEFAULT)
        val aligned = plan.chunks.count { it.keyframeAlignedStart }
        assertTrue(aligned >= plan.chunks.size - 1, "aligned=$aligned of ${plan.chunks.size}")
    }

    @Test
    fun costModelBalancesChunks() {
        // First half is 4x more expensive: chunks there should be shorter.
        val cost = FrameCostModel { frame -> if (frame < 900) 4.0 else 1.0 }
        val plan = CanonicalSplitter.split(FrameRange(0, 1800), SplitPolicy.DEFAULT, cost)
        assertEquals(emptyList<String>(), plan.validate())
        assertTrue(plan.imbalance < 2.5, "imbalance=${plan.imbalance}")
        val firstHalfChunks = plan.chunks.count { it.range.start < 900 }
        val secondHalfChunks = plan.chunks.count { it.range.start >= 900 }
        assertTrue(firstHalfChunks > secondHalfChunks)
    }

    @Test
    fun splitMissingOnlyHoles() {
        val chunks =
            CanonicalSplitter.splitMissing(
                listOf(FrameRange(120, 300), FrameRange(600, 660)),
                SplitPolicy.DEFAULT,
            )
        assertTrue(chunks.all { it.range.start >= 120 })
        assertEquals(240L, chunks.sumOf { it.frames })
    }

    @Test
    fun assignToWorkersBalances() {
        val plan = CanonicalSplitter.split(FrameRange(0, 3600), SplitPolicy.DEFAULT)
        val assignment = CanonicalSplitter.assignToWorkers(plan.chunks, 4)
        assertEquals(plan.chunks.size, assignment.sumOf { it.size })
        val loads = assignment.map { worker -> worker.sumOf { it.estimatedCost } }
        val mean = loads.average()
        assertTrue(loads.all { it < mean * 1.3 }, "loads=$loads")
        assertTrue(CanonicalSplitter.makespan(assignment) < plan.totalCost / 2)
    }
}

class ReservationTest {
    private fun ledger(): ReservationLedger =
        ReservationLedger(
            capacity = ResourceVector(cpuSlots = 4, memoryBytes = 4_000_000_000, encodeSlots = 2),
            defaultAccountQuota = ResourceVector(cpuSlots = 2, memoryBytes = 2_000_000_000, encodeSlots = 1),
        )

    private fun request(
        account: String,
        cpu: Int = 1,
        lease: Long = 10_000,
    ): ReservationRequest =
        ReservationRequest(
            AccountId(account),
            "owner",
            ResourceVector(cpuSlots = cpu, memoryBytes = 100_000_000, encodeSlots = 1),
            lease,
        )

    @Test
    fun grantAndRelease() {
        val ledger = ledger()
        val granted = ledger.tryReserve(request("cuenta-a"), LogicalTime(0))
        assertTrue(granted is ReserveOutcome.Granted)
        val id = (granted as ReserveOutcome.Granted).reservation.id
        assertEquals(1, ledger.inUse(LogicalTime(0)).cpuSlots)
        assertTrue(ledger.release(id, LogicalTime(100)).isOk)
        assertEquals(0, ledger.inUse(LogicalTime(100)).cpuSlots)
        assertFalse(ledger.release(id, LogicalTime(200)).isOk)
    }

    @Test
    fun quotaDefersWhenFullAndRejectsOversizedAlone() {
        val ledger = ledger()
        // Quota is 2 cpu / 1 encode: a second encode slot for the same
        // account fits the quota alone, so it defers (not rejected) until
        // the first lease is released/expires.
        assertTrue(ledger.tryReserve(request("cuenta-a"), LogicalTime(0)) is ReserveOutcome.Granted)
        val second = ledger.tryReserve(request("cuenta-a"), LogicalTime(0))
        assertTrue(second is ReserveOutcome.Deferred)
        // Another account still fits.
        assertTrue(ledger.tryReserve(request("cuenta-b"), LogicalTime(0)) is ReserveOutcome.Granted)
        // A request that alone exceeds the account quota can never run:
        // rejected outright, not deferred forever.
        val oversized =
            ReservationRequest(
                AccountId("cuenta-c"),
                "owner",
                ResourceVector(cpuSlots = 1, memoryBytes = 100_000_000, encodeSlots = 2),
                10_000,
            )
        assertTrue(ledger.tryReserve(oversized, LogicalTime(0)) is ReserveOutcome.Rejected)
    }

    @Test
    fun impossibleRequestRejectedNotDeferred() {
        val ledger = ledger()
        val huge =
            ReservationRequest(
                AccountId("cuenta-a"),
                "owner",
                ResourceVector(cpuSlots = 100, memoryBytes = 1, encodeSlots = 1),
                1000,
            )
        assertTrue(ledger.tryReserve(huge, LogicalTime(0)) is ReserveOutcome.Rejected)
    }

    @Test
    fun capacityDefersThenExpires() {
        val ledger =
            ReservationLedger(
                capacity = ResourceVector(cpuSlots = 1, memoryBytes = 1_000_000, encodeSlots = 1),
            )
        val first =
            ledger.tryReserve(
                ReservationRequest(AccountId("a"), "o", ResourceVector(1, 1, 1), 5_000),
                LogicalTime(0),
            )
        assertTrue(first is ReserveOutcome.Granted)
        val deferred =
            ledger.tryReserve(
                ReservationRequest(AccountId("b"), "o", ResourceVector(1, 1, 1), 5_000),
                LogicalTime(1000),
            )
        assertTrue(deferred is ReserveOutcome.Deferred)
        assertEquals(4000L, (deferred as ReserveOutcome.Deferred).retryAfterMillis)
        // After lease expiry, capacity returns.
        val after =
            ledger.tryReserve(
                ReservationRequest(AccountId("b"), "o", ResourceVector(1, 1, 1), 5_000),
                LogicalTime(6000),
            )
        assertTrue(after is ReserveOutcome.Granted)
        assertEquals(1L, ledger.stats(LogicalTime(6000)).expired)
    }

    @Test
    fun renewExtendsLease() {
        val ledger = ledger()
        val granted =
            ledger.tryReserve(request("cuenta-a", lease = 1000), LogicalTime(0))
                as ReserveOutcome.Granted
        assertTrue(ledger.renew(granted.reservation.id, 5000, LogicalTime(500)).isOk)
        assertEquals(1, ledger.liveReservations(LogicalTime(3000)).size)
        assertEquals(0, ledger.liveReservations(LogicalTime(7000)).size)
    }

    @Test
    fun admissionEstimatorRespectsQuota() {
        val requests = listOf(request("cuenta-a"), request("cuenta-a"), request("cuenta-b"))
        val plan =
            AdmissionEstimator.plan(
                requests,
                ResourceVector(cpuSlots = 4, memoryBytes = 4_000_000_000, encodeSlots = 2),
            ) { ResourceVector(cpuSlots = 2, memoryBytes = 2_000_000_000, encodeSlots = 1) }
        assertEquals(2, plan.admitted.size)
        assertEquals(1, plan.deferred.size)
    }
}

class SchedulerTest {
    private fun scheduler(cpu: Int = 4): Scheduler {
        val ledger =
            ReservationLedger(
                capacity = ResourceVector(cpuSlots = cpu, memoryBytes = 8_000_000_000, encodeSlots = cpu),
            )
        return Scheduler(ledger)
    }

    private fun spec(
        account: String,
        frames: Long,
        priority: JobPriority = JobPriority.NORMAL,
    ): JobSpec =
        JobSpec(
            account = AccountId(account),
            project = ProjectId("p1"),
            range = FrameRange(0, frames),
            priority = priority,
            resourcesPerChunk = ResourceVector(cpuSlots = 1, memoryBytes = 100_000_000, encodeSlots = 1),
        )

    @Test
    fun submitSplitsCanonicallyAndCompletes() {
        val scheduler = scheduler()
        val job = scheduler.submit(spec("cuenta-a", 600), LogicalTime(0)).valueOrNull()!!
        assertTrue(job.taskIds.size > 1, "splitting must be canonical, not opt-in")
        var now = LogicalTime(0)
        var guard = 0
        while (scheduler.job(job.id)?.state != JobState.DONE && guard++ < 100) {
            val dispatched = scheduler.dispatch(4, now)
            assertTrue(dispatched.isNotEmpty())
            dispatched.forEach { scheduler.completeTask(it.task.id, now) }
            now += 1000
        }
        assertEquals(JobState.DONE, scheduler.job(job.id)?.state)
        assertEquals(1.0, scheduler.job(job.id)!!.progress(scheduler.tasksOf(job.id)), 1e-9)
    }

    @Test
    fun reservationLimitsParallelism() {
        val scheduler = scheduler(cpu = 2)
        scheduler.submit(spec("cuenta-a", 1800), LogicalTime(0))
        val dispatched = scheduler.dispatch(10, LogicalTime(0))
        assertEquals(2, dispatched.size)
    }

    @Test
    fun priorityAndAging() {
        val scheduler = scheduler(cpu = 1)
        val low = scheduler.submit(spec("cuenta-a", 60, JobPriority.BACKGROUND), LogicalTime(0)).valueOrNull()!!
        val high = scheduler.submit(spec("cuenta-b", 60, JobPriority.INTERACTIVE), LogicalTime(0)).valueOrNull()!!
        val dispatched = scheduler.dispatch(1, LogicalTime(0))
        assertEquals(high.id, dispatched.first().task.jobId)
        assertEquals(JobPriority.NORMAL, JobPriority.BACKGROUND.aged(60_000, 60_000))
        assertEquals(JobPriority.INTERACTIVE, JobPriority.BACKGROUND.aged(600_000, 60_000))
        assertNotNull(low)
    }

    @Test
    fun failureRetriesWithBackoffThenFails() {
        val scheduler = scheduler(cpu = 1)
        val job =
            scheduler
                .submit(
                    spec("cuenta-a", 60).copy(maxAttempts = 2),
                    LogicalTime(0),
                ).valueOrNull()!!
        val first = scheduler.dispatch(1, LogicalTime(0)).first()
        scheduler.failTask(first.task.id, "boom", LogicalTime(0))
        assertEquals(TaskState.RETRY_WAIT, scheduler.task(first.task.id)?.state)
        // Not dispatchable until backoff passes.
        assertTrue(scheduler.dispatch(1, LogicalTime(10)).isEmpty())
        val second = scheduler.dispatch(1, LogicalTime(120_000)).first()
        scheduler.failTask(second.task.id, "boom again", LogicalTime(120_000))
        assertEquals(TaskState.FAILED, scheduler.task(first.task.id)?.state)
        assertEquals(JobState.FAILED, scheduler.job(job.id)?.state)
    }

    @Test
    fun cancelReleasesReservations() {
        val scheduler = scheduler(cpu = 1)
        val job = scheduler.submit(spec("cuenta-a", 600), LogicalTime(0)).valueOrNull()!!
        scheduler.dispatch(1, LogicalTime(0))
        assertTrue(scheduler.cancelJob(job.id, LogicalTime(100)).isOk)
        assertEquals(JobState.CANCELLED, scheduler.job(job.id)?.state)
        // Capacity is back: a new job can dispatch.
        scheduler.submit(spec("cuenta-b", 60), LogicalTime(200))
        assertEquals(1, scheduler.dispatch(1, LogicalTime(200)).size)
    }

    @Test
    fun expiredLeaseRequeues() {
        val scheduler = scheduler(cpu = 1)
        val job =
            scheduler
                .submit(
                    spec("cuenta-a", 60).copy(leaseMillis = 1000, maxAttempts = 3),
                    LogicalTime(0),
                ).valueOrNull()!!
        scheduler.dispatch(1, LogicalTime(0))
        val reaped = scheduler.reapExpiredLeases(LogicalTime(5000))
        assertEquals(1, reaped.size)
        assertEquals(TaskState.RETRY_WAIT, reaped.first().state)
        assertNotNull(scheduler.job(job.id))
    }

    @Test
    fun backpressureOnSubmit() {
        val ledger = ReservationLedger(ResourceVector(4, 8_000_000_000, 4))
        val scheduler = Scheduler(ledger, config = SchedulerConfig(maxQueuedTasks = 5))
        assertTrue(scheduler.submit(spec("cuenta-a", 300), LogicalTime(0)).isOk)
        val overflow = scheduler.submit(spec("cuenta-a", 3600), LogicalTime(0))
        assertFalse(overflow.isOk)
        assertEquals("backpressure", overflow.errorOrNull()?.code)
    }

    @Test
    fun fairnessPreventsStarvation() {
        val tracker = FairnessTracker()
        val heavy = AccountId("heavy")
        val light = AccountId("light")
        tracker.recordWork(light, 10.0)
        repeat(10) { tracker.recordWork(heavy, 100.0) }
        val items = listOf(heavy, light)
        val ordered = tracker.orderFairly(items, { it }, { 10.0 }, { items.indexOf(it).toLong() })
        assertEquals(light, ordered.first())
        assertTrue(tracker.deviation() > 1.0)
        assertEquals(1000.0, tracker.workDoneBy(heavy), 1e-9)
    }

    @Test
    fun tokenBucketRefills() {
        val bucket = TokenBucket(capacity = 10.0, refillPerMillis = 0.01, startAt = LogicalTime(0))
        assertTrue(bucket.tryAcquire(10.0, LogicalTime(0)))
        assertFalse(bucket.tryAcquire(1.0, LogicalTime(0)))
        assertEquals(100L, bucket.millisUntil(1.0, LogicalTime(0)))
        assertTrue(bucket.tryAcquire(1.0, LogicalTime(100)))
    }

    @Test
    fun deadlineAdmission() {
        val jobs =
            listOf(
                DeadlineJob("j1", AccountId("a"), 100.0, LogicalTime(0), LogicalTime(1000), JobPriority.NORMAL),
                DeadlineJob("j2", AccountId("a"), 100.0, LogicalTime(0), LogicalTime(150), JobPriority.NORMAL),
            )
        val report = DeadlinePolicy.admit(jobs, workers = 1, throughputPerWorker = 1.0, now = LogicalTime(0))
        // EDF: j2 first (deadline 150), then j1.
        assertEquals(2, report.admitted.size)
        assertEquals(100L, report.projectedFinishMillis["j2"])
        assertEquals(200L, report.projectedFinishMillis["j1"])
        val impossible =
            DeadlinePolicy.admit(
                listOf(DeadlineJob("jx", AccountId("a"), 1000.0, LogicalTime(0), LogicalTime(10), JobPriority.NORMAL)),
                workers = 1,
                throughputPerWorker = 1.0,
                now = LogicalTime(0),
            )
        assertEquals(1, impossible.infeasible.size)
    }

    @Test
    fun workStealingBalances() {
        val queues = WorkStealingQueues<Int>(workers = 2) { it.toDouble() }
        queues.enqueueAll(listOf(listOf(10, 10, 10), emptyList()))
        assertEquals(10, queues.next(1)) // steals
        assertEquals(1L, queues.stealCount())
        assertEquals(10, queues.next(0)) // local
        assertEquals(1L, queues.localPopCount())
    }

    @Test
    fun jobGraphCriticalPath() {
        val graph = JobGraph()
        graph.addNode("render", 10.0)
        graph.addNode("encode", 5.0)
        graph.addNode("thumb", 1.0)
        graph.addNode("publish", 1.0)
        assertTrue(graph.addDependency("encode", "render"))
        assertTrue(graph.addDependency("thumb", "render"))
        assertTrue(graph.addDependency("publish", "encode"))
        assertFalse(graph.addDependency("render", "publish")) // cycle
        assertEquals(listOf("render"), graph.ready(emptySet()))
        assertEquals(setOf("encode", "thumb"), graph.ready(setOf("render")).toSet())
        val lengths = graph.criticalPathLengths()
        assertEquals(16.0, lengths["render"]!!, 1e-9)
    }

    @Test
    fun quotaWindowsSliding() {
        val quotas = QuotaWindows(listOf(QuotaLimit(QuotaKind.RENDERS, 10_000, 3)))
        val account = AccountId("cuenta-a")
        repeat(3) { assertTrue(quotas.consume(account, QuotaKind.RENDERS, 1, LogicalTime(it * 1000L)).isOk) }
        assertFalse(quotas.consume(account, QuotaKind.RENDERS, 1, LogicalTime(3000)).isOk)
        assertEquals(0L, quotas.headroom(account, QuotaKind.RENDERS, LogicalTime(3000)))
        val wait = quotas.millisUntilFits(account, QuotaKind.RENDERS, 1, LogicalTime(3000))
        assertNotNull(wait)
        assertTrue(quotas.consume(account, QuotaKind.RENDERS, 1, LogicalTime(3000 + wait!!)).isOk)
        assertNull(quotas.millisUntilFits(account, QuotaKind.RENDERS, 99, LogicalTime(0)))
    }

    @Test
    fun adaptiveConcurrencyAndBreaker() {
        val adaptive = AdaptiveConcurrency(1, 10, 2, latencyThresholdMillis = 100)
        assertTrue(adaptive.tryAcquire())
        assertTrue(adaptive.tryAcquire())
        assertFalse(adaptive.tryAcquire())
        adaptive.onSuccess(50)
        adaptive.onFailure()
        assertEquals(1, adaptive.currentLimit())

        val breaker = CircuitBreaker(failureThreshold = 2, cooldownMillis = 1000)
        assertTrue(breaker.allowRequest(LogicalTime(0)))
        breaker.onFailure(LogicalTime(0))
        breaker.onFailure(LogicalTime(0))
        assertEquals(CircuitState.OPEN, breaker.state(LogicalTime(0)))
        assertFalse(breaker.allowRequest(LogicalTime(500)))
        assertTrue(breaker.allowRequest(LogicalTime(1500)))
        breaker.onSuccess(LogicalTime(1500))
        assertEquals(CircuitState.CLOSED, breaker.state(LogicalTime(1500)))
    }
}
