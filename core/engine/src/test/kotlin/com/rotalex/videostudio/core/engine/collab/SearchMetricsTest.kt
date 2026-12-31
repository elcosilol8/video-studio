package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SearchMetricsTest {
    private val threads =
        listOf(
            Fixtures.thread(id = "a", title = "Audio dip in intro", body = "the audio drops @editor"),
            Fixtures.thread(
                id = "b",
                title = "Color grade too warm",
                kind = CommentKind.SUGGESTION,
                body = "skin tones look orange",
                tags = setOf("color"),
            ),
            Fixtures.thread(
                id = "c",
                title = "Audio sync offset",
                kind = CommentKind.BLOCKER,
                body = "lip sync is off by frames",
                tags = setOf("audio", "sync"),
            ),
            Fixtures.thread(
                id = "d",
                title = "Nice transition",
                kind = CommentKind.PRAISE,
                status = ThreadStatus.RESOLVED,
                body = "love it",
                tags = emptySet(),
            ),
        )

    @Test fun `text search ranks title hits first`() {
        val page = ThreadSearch.search(threads, ThreadQuery(text = "audio"))
        assertEquals(2, page.totalMatches)
        assertEquals(
            "a",
            page.hits
                .first()
                .thread.id.value,
        )
        assertTrue(page.hits.first().score > page.hits.last().score)
        assertTrue("audio" in page.hits.first().matchedTerms)
    }

    @Test fun `filters combine`() {
        val blockers =
            ThreadSearch.search(
                threads,
                ThreadQuery(
                    kinds = setOf(CommentKind.BLOCKER),
                    unresolvedOnly = true,
                ),
            )
        assertEquals(listOf("c"), blockers.hits.map { it.thread.id.value })

        val tagged = ThreadSearch.search(threads, ThreadQuery(tagsAll = setOf("audio", "sync")))
        assertEquals(1, tagged.totalMatches)

        val mentioned =
            ThreadSearch.search(
                threads,
                ThreadQuery(mentionedUserId = Fixtures.editor),
            )
        assertTrue(mentioned.hits.any { it.thread.id.value == "a" })

        val overlap =
            ThreadSearch.search(
                threads,
                ThreadQuery(anchorOverlap = FrameRange(150, 200)),
            )
        assertEquals(4, overlap.totalMatches) // all fixtures anchor 100..160
        val noOverlap =
            ThreadSearch.search(
                threads,
                ThreadQuery(anchorOverlap = FrameRange(500, 600)),
            )
        assertEquals(0, noOverlap.totalMatches)
    }

    @Test fun `pagination`() {
        val page1 = ThreadSearch.search(threads, ThreadQuery(limit = 2, offset = 0))
        assertEquals(4, page1.totalMatches)
        assertTrue(page1.hasMore)
        assertEquals(2, page1.pageCount)
        val page2 = ThreadSearch.search(threads, ThreadQuery(limit = 2, offset = 2))
        assertFalse(page2.hasMore)
        val ids = (page1.hits + page2.hits).map { it.thread.id }.toSet()
        assertEquals(4, ids.size)
    }

    @Test fun `facets`() {
        val facets = ThreadSearch.facets(threads, ThreadQuery(unresolvedOnly = true))
        assertEquals(3, facets.byStatus[ThreadStatus.OPEN])
        assertEquals(1, facets.byKind[CommentKind.BLOCKER])
        assertEquals(2, facets.byTag["audio"])
    }

    @Test fun `tokenize drops stopwords and highlights`() {
        assertEquals(listOf("audio", "intro"), ThreadSearch.tokenize("The audio in the intro"))
        val ranges = ThreadSearch.highlightRanges("Audio audio AUDIO", listOf("audio"))
        assertEquals(3, ranges.size)
        assertEquals(0..4, ranges.first())
    }

    @Test fun `saved views`() {
        assertEquals(Fixtures.editor, ThreadSearch.Views.myQueue(Fixtures.editor).assigneeId)
        assertTrue(ThreadSearch.Views.blockers().unresolvedOnly)
        val atFrame = ThreadSearch.Views.atFrame(120, windowFrames = 10)
        assertEquals(FrameRange(110, 130), atFrame.anchorOverlap)
    }

    // -- metrics ---------------------------------------------------------------

    @Test fun `percentiles nearest rank`() {
        val values = (1L..100L).toList()
        assertEquals(50L, Percentiles.median(values))
        assertEquals(90L, Percentiles.p90(values))
        assertEquals(100L, Percentiles.of(values, 1000))
        assertNull(Percentiles.median(emptyList()))
        assertEquals(5L, Percentiles.mean(listOf(2L, 4L, 9L)))
    }

    @Test fun `resolution stats and reopen rate`() {
        val resolvedFast = Fixtures.thread(id = "a", status = ThreadStatus.RESOLVED)
        val reopened = Fixtures.thread(id = "b", status = ThreadStatus.REOPENED)
        val open = Fixtures.thread(id = "c")
        val stats = ReviewMetrics.resolutionStats(listOf(resolvedFast, reopened, open))
        assertEquals(1, stats.resolvedCount)
        assertEquals(TimeUnits.hours(2), stats.medianMicros)
        assertEquals(500, stats.reopenRatePermille)
    }

    @Test fun `first response and reviewer stats`() {
        var thread = Fixtures.thread()
        thread =
            thread.withComment(
                Comment(
                    id = CommentId("c2"),
                    threadId = thread.id,
                    authorId = Fixtures.editor,
                    body = "on it",
                    createdAtMicros = Fixtures.T0 + TimeUnits.hours(1),
                ),
            )
        assertEquals(TimeUnits.hours(1), ReviewMetrics.firstResponseMicros(thread))
        val stats = ReviewMetrics.reviewerStats(listOf(thread), emptyList(), emptyList())
        val editor = stats.first { it.userId == Fixtures.editor }
        assertEquals(1, editor.commentsPosted)
        assertEquals(TimeUnits.hours(1), editor.medianFirstResponseMicros)
        assertEquals(1, editor.assignedOpen)
    }

    @Test fun `heatmap buckets`() {
        val many =
            (0 until 10).map { i ->
                Fixtures.thread(id = "t$i", anchor = Anchor.FrameAnchor(i * 100L))
            } +
                Fixtures.thread(
                    id = "blocker",
                    kind = CommentKind.BLOCKER,
                    anchor = Anchor.FrameAnchor(50),
                )
        val buckets = ReviewMetrics.heatmap(many, timelineFrames = 1000, bucketCount = 10)
        assertEquals(10, buckets.size)
        assertEquals(2, buckets[0].threadCount)
        assertEquals(1, buckets[0].blockerCount)
        assertEquals(0, ReviewMetrics.hottestBucket(many, 1000, 10))
        assertNull(ReviewMetrics.hottestBucket(emptyList(), 1000, 10))
    }

    @Test fun `stale threads and density`() {
        val stale = Fixtures.thread(id = "old", createdAt = Fixtures.T0 - TimeUnits.days(10))
        val fresh = Fixtures.thread(id = "new", createdAt = Fixtures.T0)
        val result =
            ReviewMetrics.staleThreads(
                listOf(stale, fresh),
                Fixtures.T0,
                TimeUnits.days(3),
            )
        assertEquals(listOf("old"), result.map { it.id.value })
        // 2 comments in a 60s video = 2 per minute = 2000 milli.
        assertEquals(
            2000L,
            ReviewMetrics.commentsPerMinuteMilli(
                listOf(stale, fresh),
                TimeUnits.minutes(1),
            ),
        )
    }

    @Test fun `gate and round stats`() {
        val gate =
            GatePolicies
                .solo(GateId("g"), Fixtures.owner)
                .withApproval(ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        val stats = ReviewMetrics.gateStats(listOf(gate), GateContext("hash-v1", Fixtures.T0))
        assertEquals(1, stats.passed)
        assertEquals(1000, stats.passRatePermille)

        val roundStats = ReviewMetrics.roundStats(listOf(Fixtures.round()), Fixtures.T0)
        assertEquals(1, roundStats.totalRounds)
        assertEquals(0, roundStats.avgCompletionPermille)
    }

    @Test fun `weekly activity buckets`() {
        val events =
            listOf(
                ActivityEvent("a", Fixtures.video, Fixtures.editor, ActivityKind.COMMENTED, Fixtures.T0),
                ActivityEvent(
                    "b",
                    Fixtures.video,
                    Fixtures.editor,
                    ActivityKind.COMMENTED,
                    Fixtures.T0 - TimeUnits.days(6),
                ),
                ActivityEvent(
                    "c",
                    Fixtures.video,
                    Fixtures.editor,
                    ActivityKind.COMMENTED,
                    Fixtures.T0 - TimeUnits.days(30),
                ),
            )
        val weekly = ReviewMetrics.weeklyActivity(events, Fixtures.T0)
        assertEquals(7, weekly.size)
        assertEquals(1, weekly.first())
        assertEquals(1, weekly.last())
        assertEquals(2, weekly.sum())
    }
}
