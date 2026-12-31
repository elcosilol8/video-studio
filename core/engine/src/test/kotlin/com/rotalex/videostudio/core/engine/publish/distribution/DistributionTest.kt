package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DistributionTest {
    private fun caption(
        platform: Platform,
        text: String = "Hook\n\nGuardalo #habitos",
    ) = AdaptedCaption(platform, text, null, null, emptyList(), false, false)

    private fun job(
        id: String = "job-1",
        platform: Platform = Platform.INSTAGRAM_REELS,
        mode: ApprovalMode = ApprovalMode.PER_POST,
        scheduled: Long = 1_800_000_000L,
    ) = PublishJob(
        id = id,
        videoId = "video-1",
        target = PublishTarget("acc-1", platform, "@hazlo.ahora._"),
        caption = caption(platform),
        scheduledEpochSecond = scheduled,
        approvalMode = mode,
    )

    @Test
    fun `state machine rejects illegal transitions`() {
        val draft = job()
        assertTrue(draft.canTransitionTo(JobState.PENDING_APPROVAL))
        assertFalse(draft.canTransitionTo(JobState.PUBLISHED))
        assertThrows(IllegalArgumentException::class.java) {
            draft.transition(JobState.PUBLISHED, 0, "tester")
        }
        val pending = draft.transition(JobState.PENDING_APPROVAL, 10, "tester")
        assertEquals(1, pending.history.size)
        assertEquals(JobState.DRAFT, pending.history.first().from)
    }

    @Test
    fun `per post approval flow records the approver`() {
        val gates = GateReport(listOf(GateResult("media", true), GateResult("caption", true)))
        val pending = ApprovalGate.submit(job(), gates, 100, "creator")
        assertEquals(JobState.PENDING_APPROVAL, pending.state)
        val approved = ApprovalGate.approve(pending, "jessica", 200, note = "ok")
        assertEquals(JobState.APPROVED, approved.state)
        assertEquals("jessica", approved.approval?.approverId)
        assertTrue(approved.approval?.approved == true)
    }

    @Test
    fun `rejection needs a reason`() {
        val pending = ApprovalGate.submit(job(), GateReport(emptyList()), 100, "creator")
        assertThrows(IllegalArgumentException::class.java) {
            ApprovalGate.reject(pending, "jessica", 200, " ")
        }
        val rejected = ApprovalGate.reject(pending, "jessica", 200, "hook is weak")
        assertEquals(JobState.REJECTED, rejected.state)
        assertTrue(rejected.isTerminal)
    }

    @Test
    fun `auto approval only when gates pass`() {
        val auto = job(mode = ApprovalMode.AUTO_IF_GATES_PASS)
        val approved =
            ApprovalGate.submit(
                auto,
                GateReport(listOf(GateResult("media", true))),
                100,
                "creator",
            )
        assertEquals(JobState.APPROVED, approved.state)
        assertEquals("system:auto", approved.approval?.approverId)
        val parked =
            ApprovalGate.submit(
                auto,
                GateReport(listOf(GateResult("loudness", false, "-20 LUFS"))),
                100,
                "creator",
            )
        assertEquals(JobState.PENDING_APPROVAL, parked.state)
        assertTrue(
            parked.history
                .last()
                .reason
                .contains("loudness"),
        )
    }

    @Test
    fun `batch approval is atomic`() {
        val jobs =
            listOf(job("a"), job("b"))
                .map { ApprovalGate.submit(it, GateReport(emptyList()), 100, "creator") }
        val approved = ApprovalGate.approveBatch(jobs, "jessica", 200, "batch-1")
        assertTrue(approved.all { it.state == JobState.APPROVED })
        assertTrue(approved.all { it.approval?.batchId == "batch-1" })
        assertThrows(IllegalArgumentException::class.java) {
            ApprovalGate.approveBatch(listOf(job("draft")), "jessica", 200, "batch-2")
        }
    }

    @Test
    fun `retry backoff grows caps and is deterministic`() {
        val policy = RetryPolicy(maxAttempts = 5, baseDelaySeconds = 60, multiplier = 2.0)
        val first = policy.delaySeconds("job-1", 1)
        assertEquals(first, policy.delaySeconds("job-1", 1))
        assertTrue(first in 45..75, "first delay $first")
        val third = policy.delaySeconds("job-1", 3)
        assertTrue(third > first)
        val capped = RetryPolicy(baseDelaySeconds = 3600, maxDelaySeconds = 7200, jitterRatio = 0.0)
        assertEquals(7200L, capped.delaySeconds("job", 10))
        assertTrue(policy.shouldRetry(4, retryable = true))
        assertFalse(policy.shouldRetry(5, retryable = true))
        assertFalse(policy.shouldRetry(1, retryable = false))
    }

    @Test
    fun `token bucket refills over time`() {
        val bucket = TokenBucket(capacity = 2.0, refillPerSecond = 0.1, startEpochSecond = 0)
        assertTrue(bucket.tryAcquire(0))
        assertTrue(bucket.tryAcquire(0))
        assertFalse(bucket.tryAcquire(0))
        assertEquals(10L, bucket.secondsUntilAvailable(0))
        assertTrue(bucket.tryAcquire(10))
        // Time never moves backwards.
        assertFalse(bucket.tryAcquire(5))
    }

    @Test
    fun `daily quota rolls over by day key`() {
        var quota = DailyQuota(Platform.TIKTOK, maxPerDay = 2, dayKey = "2026-12-30")
        quota = quota.consume("2026-12-30")!!
        quota = quota.consume("2026-12-30")!!
        assertNull(quota.consume("2026-12-30"))
        val nextDay = quota.consume("2026-12-31")
        assertNotNull(nextDay)
        assertEquals(1, nextDay!!.usedToday)
    }

    @Test
    fun `fanout plan dedupes targets and staggers`() {
        val targets =
            listOf(
                PublishTarget("acc-1", Platform.INSTAGRAM_REELS, "@a"),
                PublishTarget("acc-1", Platform.INSTAGRAM_REELS, "@a"),
                PublishTarget("acc-1", Platform.THREADS, "@a"),
            )
        val captions =
            mapOf(
                Platform.INSTAGRAM_REELS to caption(Platform.INSTAGRAM_REELS),
                Platform.THREADS to caption(Platform.THREADS),
            )
        val plan =
            FanoutPlanner.plan(
                releaseId = "rel-1",
                videoId = "video-1",
                targets = targets,
                captions = captions,
                scheduledEpochSecond = 1000,
                staggerSeconds = 300,
            )
        assertEquals(2, plan.jobs.size)
        assertEquals(1000L, plan.jobs[0].scheduledEpochSecond)
        assertEquals(1300L, plan.jobs[1].scheduledEpochSecond)
        assertThrows(IllegalArgumentException::class.java) {
            FanoutPlanner.plan(
                "rel-2",
                "video-1",
                listOf(PublishTarget("acc", Platform.TIKTOK, "@a")),
                captions,
                1000,
            )
        }
    }

    @Test
    fun `primary first policy holds mirrors until primary verifies`() {
        val captions =
            mapOf(
                Platform.INSTAGRAM_REELS to caption(Platform.INSTAGRAM_REELS),
                Platform.THREADS to caption(Platform.THREADS),
            )
        val plan =
            FanoutPlanner.plan(
                releaseId = "rel-1",
                videoId = "video-1",
                targets =
                    listOf(
                        PublishTarget("acc", Platform.INSTAGRAM_REELS, "@a"),
                        PublishTarget("acc", Platform.THREADS, "@a"),
                    ),
                captions = captions,
                scheduledEpochSecond = 1000,
                policy = FanoutPolicy.PRIMARY_FIRST,
                primaryPlatform = Platform.INSTAGRAM_REELS,
            )
        val approved =
            plan.copy(
                jobs = plan.jobs.map { it.copy(state = JobState.APPROVED) },
            )
        val startable = approved.startableJobs(2000)
        assertEquals(1, startable.size)
        assertEquals(Platform.INSTAGRAM_REELS, startable.first().target.platform)
        val primaryVerified =
            approved.copy(
                jobs =
                    approved.jobs.map {
                        if (it.target.platform == Platform.INSTAGRAM_REELS) {
                            it.copy(state = JobState.VERIFIED)
                        } else {
                            it
                        }
                    },
            )
        assertEquals(1, primaryVerified.startableJobs(2000).size)
        assertEquals(
            Platform.THREADS,
            primaryVerified
                .startableJobs(2000)
                .first()
                .target.platform,
        )
    }

    @Test
    fun `executor publishes and verifies through the fake`() {
        val publisher = FakePlatformPublisher(Platform.INSTAGRAM_REELS)
        val approved = job().copy(state = JobState.APPROVED)
        val published = PublishExecutor.attempt(approved, publisher, "asset-1", 1_800_000_100)
        assertEquals(JobState.PUBLISHED, published.state)
        assertEquals("fake-job-1", published.remotePostId)
        publisher.registerSnapshot(
            RemotePostSnapshot(
                remotePostId = "fake-job-1",
                captionText = approved.caption.text,
                coverPresent = true,
                visibility = "public",
                publishedEpochSecond = 1_800_000_100,
            ),
        )
        val (verified, report) = PublishExecutor.verify(published, publisher, 1_800_000_200)
        assertTrue(report.isClean, report.findings.toString())
        assertEquals(JobState.VERIFIED, verified.state)
    }

    @Test
    fun `verification catches the missing caption case`() {
        val publisher = FakePlatformPublisher(Platform.INSTAGRAM_REELS)
        val approved = job().copy(state = JobState.APPROVED, coverAssetId = "cover-1")
        val published = PublishExecutor.attempt(approved, publisher, "asset-1", 1_800_000_100)
        publisher.registerSnapshot(
            RemotePostSnapshot("fake-job-1", null, coverPresent = false, "public", 1_800_000_100),
        )
        val (verifying, report) = PublishExecutor.verify(published, publisher, 1_800_000_200)
        assertEquals(JobState.VERIFYING, verifying.state)
        assertTrue(report.fixableFindings.any { it.code == "verify.caption.missing" })
        assertTrue(report.findings.any { it.code == "verify.cover.missing" })
        // Caption edit fixes the snapshot.
        assertTrue(publisher.editCaption("fake-job-1", approved.caption.text))
        assertEquals(
            approved.caption.text,
            publisher.fetchSnapshot("fake-job-1")?.captionText,
        )
    }

    @Test
    fun `executor retries retryable failures and stops at the cap`() {
        val publisher = FakePlatformPublisher(Platform.TIKTOK)
        val approved = job(platform = Platform.TIKTOK).copy(state = JobState.APPROVED)
        publisher.script(
            approved.id,
            PublishOutcome.Failed(PublishErrors.of("network.timeout"), "timeout"),
            PublishOutcome.Failed(PublishErrors.of("auth.expired"), "token expired"),
        )
        val first = PublishExecutor.attempt(approved, publisher, "asset", 2000)
        assertEquals(JobState.FAILED_RETRYABLE, first.state)
        assertNotNull(first.nextAttemptEpochSecond)
        val second = PublishExecutor.attempt(first, publisher, "asset", 3000)
        assertEquals(JobState.FAILED_FINAL, second.state)
        assertEquals("auth.expired", second.lastErrorCode)
    }

    @Test
    fun `fake publisher is idempotent on the key`() {
        val publisher = FakePlatformPublisher(Platform.THREADS)
        val approved = job(platform = Platform.THREADS).copy(state = JobState.APPROVED)
        val request = PayloadBuilder.build(approved, "asset", 1000)
        val first = publisher.publish(request, 1000)
        val second = publisher.publish(request, 2000)
        assertEquals(first, second)
        assertEquals(2, publisher.publishCalls.size)
    }

    @Test
    fun `payload builder maps fields per platform`() {
        val reelsJob =
            job().copy(
                caption = caption(Platform.INSTAGRAM_REELS).copy(firstComment = "#habitos"),
            )
        val request = PayloadBuilder.build(reelsJob, "asset-9", nowEpochSecond = 1000)
        assertEquals("Hook\n\nGuardalo #habitos", request.field("caption"))
        assertEquals("REELS", request.field("media_type"))
        assertEquals("#habitos", request.field("first_comment"))
        assertNotNull(request.field("scheduled_publish_time"))
        assertTrue(request.render().contains("platform=instagram_reels"))
        // Threads has no native scheduling: no schedule field is emitted.
        val threadsRequest =
            PayloadBuilder.build(
                job(platform = Platform.THREADS),
                "asset",
                nowEpochSecond = 1000,
            )
        assertNull(threadsRequest.field("scheduled_at"))
        assertEquals("VIDEO", threadsRequest.field("media_type"))
    }

    @Test
    fun `error classification prefers keywords over status`() {
        assertEquals(
            "policy.copyright_claim",
            PublishErrors.classify(400, "Copyright claim on audio").code,
        )
        assertEquals("quota.rate_limited", PublishErrors.classify(429, "").code)
        assertEquals("auth.expired", PublishErrors.classify(401, "").code)
        assertEquals("server.unavailable", PublishErrors.classify(503, "").code)
        assertTrue(PublishErrors.isRetryable("network.timeout"))
        assertFalse(PublishErrors.isRetryable("policy.spam_flagged"))
        assertEquals("unknown", PublishErrors.of("no.such.code").code)
    }

    @Test
    fun `queue scheduler is fair and respects capacity`() {
        val now = 1_800_000_000L
        val jobs =
            (1..6).map { index ->
                PublishJob(
                    id = "job-$index",
                    videoId = "video-$index",
                    target =
                        PublishTarget(
                            if (index % 2 == 0) "acc-b" else "acc-a",
                            Platform.TIKTOK,
                            "@x",
                        ),
                    caption = caption(Platform.TIKTOK),
                    scheduledEpochSecond = now - 3600 + index * 60,
                    state = JobState.APPROVED,
                )
            }
        val result =
            QueueScheduler.select(
                jobs,
                now,
                WorkerCapacity(maxConcurrent = 2, perAccountConcurrent = 1),
            )
        assertEquals(2, result.selected.size)
        assertEquals(
            setOf("acc-a", "acc-b"),
            result.selected.map { it.target.accountId }.toSet(),
        )
        assertEquals(4, result.deferred.size)
        val health = QueueScheduler.health(jobs, now)
        assertEquals(6, health.due)
        assertTrue(health.oldestDueAgeSeconds > 3000)
    }

    @Test
    fun `audit log renders stable lines`() {
        val log = AuditLog()
        val approved =
            ApprovalGate.approve(
                ApprovalGate.submit(job(), GateReport(emptyList()), 100, "creator"),
                "jessica",
                200,
            )
        for (transition in approved.history) log.recordTransition(approved, transition)
        assertEquals(2, log.forJob(approved.id).size)
        assertTrue(log.render().contains("job.draft->pending_approval"))
        assertEquals(1, log.byActor("jessica").size)
    }
}
