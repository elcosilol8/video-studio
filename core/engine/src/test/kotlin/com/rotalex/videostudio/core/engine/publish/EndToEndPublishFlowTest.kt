package com.rotalex.videostudio.core.engine.publish

import com.rotalex.videostudio.core.engine.publish.calendar.CadencePolicy
import com.rotalex.videostudio.core.engine.publish.calendar.CalendarPlanner
import com.rotalex.videostudio.core.engine.publish.calendar.CalendarSlotRule
import com.rotalex.videostudio.core.engine.publish.calendar.RecurrenceRule
import com.rotalex.videostudio.core.engine.publish.captions.CaptionAdapter
import com.rotalex.videostudio.core.engine.publish.captions.CaptionDraft
import com.rotalex.videostudio.core.engine.publish.captions.CaptionLinter
import com.rotalex.videostudio.core.engine.publish.captions.LintContext
import com.rotalex.videostudio.core.engine.publish.compliance.DisclosureKind
import com.rotalex.videostudio.core.engine.publish.compliance.DisclosurePolicy
import com.rotalex.videostudio.core.engine.publish.core.CivilDate
import com.rotalex.videostudio.core.engine.publish.core.CivilTime
import com.rotalex.videostudio.core.engine.publish.core.EpochWindow
import com.rotalex.videostudio.core.engine.publish.core.ZoneRules
import com.rotalex.videostudio.core.engine.publish.decision.AccountSnapshot
import com.rotalex.videostudio.core.engine.publish.decision.RecommendationEngine
import com.rotalex.videostudio.core.engine.publish.decision.Vigilance
import com.rotalex.videostudio.core.engine.publish.decision.VigilanceObservation
import com.rotalex.videostudio.core.engine.publish.decision.VigilancePolicy
import com.rotalex.videostudio.core.engine.publish.distribution.ApprovalGate
import com.rotalex.videostudio.core.engine.publish.distribution.AuditLog
import com.rotalex.videostudio.core.engine.publish.distribution.FakePlatformPublisher
import com.rotalex.videostudio.core.engine.publish.distribution.FanoutPlanner
import com.rotalex.videostudio.core.engine.publish.distribution.GateReport
import com.rotalex.videostudio.core.engine.publish.distribution.GateResult
import com.rotalex.videostudio.core.engine.publish.distribution.JobState
import com.rotalex.videostudio.core.engine.publish.distribution.PublishExecutor
import com.rotalex.videostudio.core.engine.publish.distribution.PublishTarget
import com.rotalex.videostudio.core.engine.publish.distribution.RemotePostSnapshot
import com.rotalex.videostudio.core.engine.publish.metrics.MetricAggregator
import com.rotalex.videostudio.core.engine.publish.metrics.MetricSnapshot
import com.rotalex.videostudio.core.engine.publish.metrics.MetricStore
import com.rotalex.videostudio.core.engine.publish.packaging.AssetKind
import com.rotalex.videostudio.core.engine.publish.packaging.Checksums
import com.rotalex.videostudio.core.engine.publish.packaging.CoverSpec
import com.rotalex.videostudio.core.engine.publish.packaging.PackageAsset
import com.rotalex.videostudio.core.engine.publish.packaging.PublishPackage
import com.rotalex.videostudio.core.engine.publish.platforms.MediaSpec
import com.rotalex.videostudio.core.engine.publish.platforms.MediaValidator
import com.rotalex.videostudio.core.engine.publish.platforms.Platform
import com.rotalex.videostudio.core.engine.publish.platforms.PlatformProfiles
import com.rotalex.videostudio.core.engine.publish.reporting.ReportBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * End-to-end: calendar slot -> caption adaptation -> gates -> package ->
 * approval -> fanout publish (fake) -> verification -> metrics -> decision.
 * This is the whole number-95 pipeline in one deterministic walk.
 */
class EndToEndPublishFlowTest {
    @Test
    fun `full pipeline from slot to decision`() {
        val zone = ZoneRules.BUENOS_AIRES
        val platforms = listOf(Platform.INSTAGRAM_REELS, Platform.THREADS)

        // 1. Calendar: weekday 19:00 slots, place one video.
        val slotRule =
            CalendarSlotRule(
                id = "weekday-19",
                accountId = "acc-1",
                platforms = platforms.toSet(),
                startDate = CivilDate(2026, 12, 28),
                localTime = CivilTime(19, 0),
                rule = RecurrenceRule.weekdays(),
            )
        val week = EpochWindow.civilWeek(CivilDate(2026, 12, 30), zone)
        val slots = slotRule.occurrences(week, zone)
        assertEquals(5, slots.size)
        val placement =
            CalendarPlanner.place(
                videoIdsInOrder = listOf("video-1"),
                targetPlatforms = mapOf("video-1" to platforms.toSet()),
                slots = slots,
                existing = emptyList(),
                blackouts = emptyList(),
                policy = CadencePolicy(),
                zone = zone,
                accountId = "acc-1",
            )
        assertEquals(1, placement.placed.size)
        val scheduledAt = placement.placed.first().epochSecond

        // 2. Caption: master draft adapted per platform, disclosure ensured.
        val draft =
            CaptionDraft(
                hook = "3 formas de empezar sin fuerza de voluntad",
                body = "Achicá la tarea hasta que sea imposible decir que no.",
                callToAction = "Guardalo para hoy",
                hashtags = listOf("#habitos", "#foco"),
                link = "https://example.com/guia",
                language = "es",
            )
        val captions =
            platforms.associateWith { platform ->
                val adapted = CaptionAdapter.adapt(draft, PlatformProfiles.of(platform))
                adapted.copy(
                    text =
                        DisclosurePolicy.ensureWording(
                            adapted.text,
                            setOf(DisclosureKind.AI_ASSISTED),
                            platform,
                            "es",
                        ),
                )
            }
        for ((platform, caption) in captions) {
            val report =
                CaptionLinter.lint(
                    caption.text,
                    PlatformProfiles.of(platform),
                    LintContext(aiGenerated = true, requireCallToAction = true),
                )
            assertTrue(report.isPublishable, "$platform: ${report.findings}")
        }

        // 3. Media gate + package.
        val media = MediaSpec(1080, 1920, 45.0, 20_000_000, "h264", "aac", 30.0, true, -14.2)
        for (platform in platforms) {
            assertTrue(
                MediaValidator.validate(media, PlatformProfiles.of(platform)).isPublishable,
            )
        }
        val pkg =
            PublishPackage(
                packageId = "pkg-1",
                videoId = "video-1",
                accountId = "acc-1",
                media = media,
                captions = captions,
                assets =
                    listOf(
                        PackageAsset(
                            "video",
                            AssetKind.VIDEO,
                            "video.mp4",
                            20_000_000,
                            Checksums.sha256Hex("video-bytes"),
                        ),
                        PackageAsset(
                            "cover",
                            AssetKind.COVER,
                            "cover.jpg",
                            200_000,
                            Checksums.sha256Hex("cover-bytes"),
                        ),
                    ),
                cover = CoverSpec(1080, 1920, 200_000, "jpg", "Empezá chico", true),
                createdAtEpochSecond = scheduledAt - 86400,
            )
        assertTrue(pkg.completenessIssues().isEmpty())
        assertTrue(pkg.manifestText().contains(pkg.contentChecksum()))

        // 4. Fanout + approval (per post) + publish through fakes.
        val plan =
            FanoutPlanner.plan(
                releaseId = "rel-1",
                videoId = "video-1",
                targets = platforms.map { PublishTarget("acc-1", it, "@hazlo.ahora._") },
                captions = captions,
                scheduledEpochSecond = scheduledAt,
                staggerSeconds = 1800,
                coverAssetId = "cover",
            )
        val audit = AuditLog()
        val gates =
            GateReport(
                listOf(GateResult("media", true), GateResult("caption", true)),
            )
        val verifiedJobs =
            plan.jobs.map { job ->
                val pending = ApprovalGate.submit(job, gates, scheduledAt - 3600, "creator")
                val approved = ApprovalGate.approve(pending, "jessica", scheduledAt - 1800)
                val publisher = FakePlatformPublisher(job.target.platform)
                val published =
                    PublishExecutor.attempt(
                        approved,
                        publisher,
                        "video",
                        job.scheduledEpochSecond,
                    )
                assertEquals(JobState.PUBLISHED, published.state)
                publisher.registerSnapshot(
                    RemotePostSnapshot(
                        remotePostId = published.remotePostId!!,
                        captionText = job.caption.text,
                        coverPresent = true,
                        visibility = "public",
                        publishedEpochSecond = job.scheduledEpochSecond,
                    ),
                )
                val (verified, report) =
                    PublishExecutor.verify(
                        published,
                        publisher,
                        job.scheduledEpochSecond + 600,
                    )
                assertTrue(report.isClean, report.findings.toString())
                for (transition in verified.history) audit.recordTransition(verified, transition)
                verified
            }
        assertTrue(verifiedJobs.all { it.state == JobState.VERIFIED })
        assertTrue(audit.render().contains("jessica"))

        // 5. Metrics come back, aggregate, vigilance and recommendations.
        val store = MetricStore()
        for ((index, job) in verifiedJobs.withIndex()) {
            store.ingest(
                MetricSnapshot(
                    platform = job.target.platform,
                    remotePostId = job.remotePostId!!,
                    videoId = "video-1",
                    accountId = "acc-1",
                    observedAtEpochSecond = scheduledAt + 7 * 86400,
                    values =
                        mapOf(
                            "views" to (5000.0 + index * 1000),
                            "likes" to 400.0,
                            "comments" to 30.0,
                            "shares" to 50.0,
                            "saves" to 70.0,
                            "completion_rate" to 0.55,
                        ),
                ),
            )
        }
        val aggregate =
            MetricAggregator.aggregateLatestPerPost(
                store.snapshotsForVideo("video-1"),
                "acc-1",
            )
        assertEquals(11000.0, aggregate.views)
        val vigilance =
            Vigilance.evaluate(
                VigilancePolicy(),
                VigilanceObservation(
                    viewsInWindow = aggregate.views.toLong(),
                    interactionsInWindow = aggregate.interactions.toLong(),
                ),
            )
        assertTrue(vigilance.shouldAlert)
        val recommendations =
            RecommendationEngine.recommend(
                AccountSnapshot(
                    postsAnalyzed = 20,
                    totalViews = aggregate.views.toLong(),
                    medianHookRetention = 0.8,
                    medianCompletionRate = 0.55,
                ),
            )
        assertTrue(recommendations.none { it.code == "rec.data.no_metrics" })

        // 6. Report renders.
        val digest =
            ReportBuilder.weeklyDigest(
                accountLabel = "@hazlo.ahora._",
                windowLabel = "Semana del 2026-12-28",
                aggregate = aggregate,
                comparison = null,
                recommendations = recommendations,
                language = "es",
            )
        assertTrue(digest.contains("11.0k"))
    }
}
