package com.rotalex.videostudio.core.engine.publish.distribution

import com.rotalex.videostudio.core.engine.publish.captions.AdaptedCaption
import com.rotalex.videostudio.core.engine.publish.captions.CaptionAdapter
import com.rotalex.videostudio.core.engine.publish.captions.CaptionDraft
import com.rotalex.videostudio.core.engine.publish.core.textDigest
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CrosspostInboxTest {
    private fun planAt(
        epoch: Long,
        stagger: Long = 0,
    ): ReleasePlan {
        val draft =
            CaptionDraft(
                hook = "Hook",
                body = "Cuerpo del caption con sustancia suficiente",
                callToAction = "Guardalo",
                hashtags = listOf("#habitos"),
            )
        val platforms = listOf(Platform.INSTAGRAM_REELS, Platform.THREADS, Platform.TIKTOK)
        return FanoutPlanner.plan(
            releaseId = "rel-1",
            videoId = "video-1",
            targets = platforms.map { PublishTarget("acc-1", it, "@hazlo") },
            captions =
                platforms.associateWith {
                    CaptionAdapter.adapt(
                        draft,
                        com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles
                            .of(it),
                    )
                },
            scheduledEpochSecond = epoch,
            staggerSeconds = stagger,
        )
    }

    @Test
    fun `crosspost checker flags missing stagger and duplicates`() {
        val now = 1_800_000_000L
        val plan = planAt(now, stagger = 0)
        val issues = CrosspostChecker.check(plan, CrosspostPolicy(), emptyList(), now)
        assertTrue(issues.any { it.code == "crosspost.stagger" }, issues.toString())
        val staggered = planAt(now, stagger = 3600)
        val clean = CrosspostChecker.check(staggered, CrosspostPolicy(), emptyList(), now)
        assertFalse(clean.any { it.code == "crosspost.stagger" })

        val recent =
            listOf(
                RecentPublish(
                    accountId = "acc-1",
                    platform = Platform.TIKTOK,
                    videoId = "video-1",
                    publishedEpochSecond = now - 86400,
                    captionDigest = textDigest("x"),
                ),
            )
        val duplicate = CrosspostChecker.check(staggered, CrosspostPolicy(), recent, now)
        assertTrue(duplicate.any { it.code == "crosspost.duplicate" && it.blocker })
        val oldRecent = recent.map { it.copy(publishedEpochSecond = now - 60 * 86400) }
        val notDuplicate = CrosspostChecker.check(staggered, CrosspostPolicy(), oldRecent, now)
        assertFalse(notDuplicate.any { it.code == "crosspost.duplicate" })
    }

    @Test
    fun `stagger schedule spreads platforms`() {
        val schedule =
            CrosspostChecker.staggerSchedule(
                listOf(Platform.INSTAGRAM_REELS, Platform.THREADS),
                firstEpochSecond = 1000,
                policy = CrosspostPolicy(minStaggerMinutes = 30),
            )
        assertEquals(1000L, schedule[Platform.INSTAGRAM_REELS])
        assertEquals(2800L, schedule[Platform.THREADS])
    }

    private fun pendingJob(
        id: String,
        scheduled: Long,
        submittedAt: Long,
    ): PublishJob {
        val draft =
            PublishJob(
                id = id,
                videoId = "video-$id",
                target = PublishTarget("acc-1", Platform.INSTAGRAM_REELS, "@hazlo"),
                caption =
                    AdaptedCaption(
                        Platform.INSTAGRAM_REELS,
                        "Hook",
                        null,
                        null,
                        emptyList(),
                        false,
                        false,
                    ),
                scheduledEpochSecond = scheduled,
            )
        return ApprovalGate.submit(draft, GateReport(emptyList()), submittedAt, "creator")
    }

    @Test
    fun `inbox summary groups and escalates`() {
        val now = 1_800_000_000L
        val jobs =
            listOf(
                pendingJob("a", now - 3600, now - 20 * 3600),
                pendingJob("b", now + 3600, now - 3600),
                pendingJob("c", now + 3 * 86400, now - 1800),
            )
        val summary = ApprovalInbox.summarize(jobs, now)
        assertEquals(3, summary.pendingCount)
        assertEquals(1, summary.overdueCount)
        assertEquals(1, summary.dueWithin24hCount)
        assertEquals(1, summary.groups.size)
        assertTrue(summary.oldestPendingAgeHours >= 19.0)
        val escalations = ApprovalInbox.escalations(jobs, now, slaHours = 12.0)
        assertEquals(listOf("a", "b"), escalations.map { it.id })
        val digest = ApprovalInbox.digest(jobs, now)
        assertTrue(digest.contains("3 post(s) awaiting approval"))
        assertTrue(digest.contains("overdue"))
        assertEquals("Approval inbox empty.", ApprovalInbox.digest(emptyList(), now))
    }

    @Test
    fun `approval batches respect size`() {
        val now = 1_800_000_000L
        val jobs = (1..7).map { pendingJob("job-$it", now + it * 3600, now) }
        val batches = ApprovalInbox.batches(jobs, batchSize = 3)
        assertEquals(listOf(3, 3, 1), batches.map { it.size })
    }
}
