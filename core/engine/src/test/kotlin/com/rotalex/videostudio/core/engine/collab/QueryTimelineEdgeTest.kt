package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class QueryTimelineEdgeTest {
    @Test fun `query dsl parses operators`() {
        val parsed =
            QueryParser.parse(
                "audio dip tag:color status:open kind:blocker assignee:editor @client #sync is:orphaned sort:queue",
            )
        assertTrue(parsed.isValid, parsed.errors.toString())
        val query = parsed.query
        assertEquals("audio dip", query.text)
        assertEquals(setOf(ThreadStatus.OPEN), query.statuses)
        assertEquals(setOf(CommentKind.BLOCKER), query.kinds)
        assertEquals(Fixtures.editor, query.assigneeId)
        assertEquals(Fixtures.client, query.mentionedUserId)
        assertEquals(setOf("color", "sync"), query.tagsAny)
        assertTrue(query.orphanedOnly)
        assertEquals(ThreadSort.QUEUE, query.sort)
    }

    @Test fun `query dsl reports errors and quoted phrases`() {
        val parsed = QueryParser.parse("\"audio dip\" status:bogus what:ever")
        assertFalse(parsed.isValid)
        assertEquals(2, parsed.errors.size)
        assertEquals("audio dip", parsed.query.text)
    }

    @Test fun `query dsl round trip`() {
        val original =
            ThreadQuery(
                text = "audio",
                statuses = setOf(ThreadStatus.OPEN),
                kinds = setOf(CommentKind.ISSUE),
                assigneeId = Fixtures.editor,
                tagsAny = setOf("sync"),
                unresolvedOnly = true,
                sort = ThreadSort.NEWEST,
            )
        val rendered = QueryParser.render(original)
        val reparsed = QueryParser.parse(rendered)
        assertTrue(reparsed.isValid, rendered)
        assertEquals(original.text, reparsed.query.text)
        assertEquals(original.statuses, reparsed.query.statuses)
        assertEquals(original.kinds, reparsed.query.kinds)
        assertEquals(original.assigneeId, reparsed.query.assigneeId)
        assertEquals(original.tagsAny, reparsed.query.tagsAny)
        assertEquals(original.sort, reparsed.query.sort)
    }

    @Test fun `parsed query actually searches`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", title = "Audio dip", kind = CommentKind.BLOCKER),
                Fixtures.thread(id = "b", title = "Audio fine", kind = CommentKind.NOTE),
            )
        val parsed = QueryParser.parse("audio kind:blocker")
        val page = ThreadSearch.search(threads, parsed.query)
        assertEquals(listOf("a"), page.hits.map { it.thread.id.value })
    }

    @Test fun `thread timeline merges comments audit reactions`() {
        val service = Fixtures.service()
        val thread =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.reviewer,
                    CollabService.NewThread(Anchor.GlobalAnchor, "note", "hello @editor"),
                ).valueOrNull()!!
        service.reply(thread.id, Fixtures.editor, "hi back")
        val updated = service.store.thread(thread.id)!!
        val withReaction =
            updated.copy(
                comments =
                    updated.comments.mapIndexed { index, comment ->
                        if (index == 0) {
                            comment.toggleReaction(Fixtures.client, "👍", Fixtures.T0 + 5000)
                        } else {
                            comment
                        }
                    },
            )
        val timeline = ThreadTimeline.build(withReaction, service.audit)
        assertTrue(timeline.any { it is TimelineEntry.Posted })
        assertTrue(timeline.any { it is TimelineEntry.ReactionSummary })
        assertTrue(timeline.zipWithNext().all { (a, b) -> a.atMicros <= b.atMicros })
        assertTrue(ThreadTimeline.activityByDay(timeline).values.sum() == timeline.size)
    }

    @Test fun `notification presets and preview`() {
        val samples =
            listOf(
                Notification(
                    NotificationId("n1"),
                    Fixtures.reviewer,
                    Fixtures.editor,
                    NotificationKind.REPLY,
                    Fixtures.T0,
                ),
                Notification(
                    NotificationId("n2"),
                    Fixtures.reviewer,
                    Fixtures.editor,
                    NotificationKind.MENTION,
                    Fixtures.T0,
                ),
                Notification(
                    NotificationId("n3"),
                    Fixtures.reviewer,
                    Fixtures.editor,
                    NotificationKind.DEADLINE_SOON,
                    Fixtures.T0,
                ),
            )
        val all =
            NotificationPresets.preview(
                NotificationPresets.all(Fixtures.reviewer),
                samples,
                Fixtures.T0,
            )
        assertEquals(3, all.immediate)
        val quiet =
            NotificationPresets.preview(
                NotificationPresets.quiet(Fixtures.reviewer),
                samples,
                Fixtures.T0,
            )
        assertTrue(quiet.suppressed >= 1) // reply suppressed in quiet mode
        assertNotNull(NotificationPresets.byName("balanced", Fixtures.reviewer, -180))
        assertNull(NotificationPresets.byName("nope", Fixtures.reviewer))
        assertEquals(4, NotificationPresets.presetNames().size)
    }

    // -- edge cases across modules ---------------------------------------------

    @Test fun `empty collections behave`() {
        assertEquals(0, ThreadSearch.search(emptyList(), ThreadQuery(text = "x")).totalMatches)
        assertEquals(1000, ThreadStats.of(emptyList(), 0).resolutionRatePermille)
        assertTrue(MarkerBuilder.build(emptyList()).isEmpty())
        assertEquals(0, ReviewPlaylist(emptyList()).size)
        assertNull(ReviewPlaylist(emptyList()).next())
        assertTrue(
            EscalationEngine
                .sweep(
                    emptyList(),
                    emptyList(),
                    emptyList(),
                    EscalationPolicy(),
                    Fixtures.T0,
                ).isEmpty(),
        )
        assertEquals(0, CoReviewAnalytics.peakConcurrency(emptyList()).viewers)
    }

    @Test fun `frame zero and huge frames`() {
        val rate = FrameRate.FPS_60
        assertEquals("00:00:00:00", rate.timecode(0))
        val huge = 60L * 60 * 60 * 24 // 24h at 60fps
        assertEquals("24:00:00:00", rate.timecode(huge))
        assertEquals(huge, rate.parseTimecode("24:00:00:00"))
        val anchor = Anchor.FrameAnchor(0)
        val moved = AnchorRemapper.remap(anchor, TimelineEdit.InsertFrames(0, 10))
        assertEquals(10L, moved.anchor.range!!.start)
    }

    @Test fun `gate abstain does not block all-required`() {
        var gate = GatePolicies.clientApproval(GateId("g"), Fixtures.client, Fixtures.editor)
        gate =
            gate
                .withApproval(
                    ApprovalRecord(
                        Fixtures.client,
                        GateDecision.ABSTAINED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        gate =
            gate
                .withApproval(
                    ApprovalRecord(
                        Fixtures.editor,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        assertTrue(GateEvaluator.evaluate(gate, GateContext("hash-v1", Fixtures.T0)).passed)
    }

    @Test fun `version vector merge is idempotent and commutative`() {
        val a = VersionVector().increment(Fixtures.editor)
        val b = VersionVector().increment(Fixtures.reviewer).increment(Fixtures.reviewer)
        assertEquals(a.merge(b), b.merge(a))
        assertEquals(a.merge(b), a.merge(b).merge(a).merge(b))
    }

    @Test fun `audit with unicode and separators in details`() {
        val log = AuditLog()
        log.append(
            "a1",
            Fixtures.T0,
            Fixtures.editor,
            AuditAction.COMMENT_POSTED,
            EntityKind.COMMENT,
            "c1",
            Fixtures.video,
            mapOf("note" to "hola|chau;con=signos\ny ñandú"),
        )
        assertTrue(log.verify().valid)
        assertEquals(log.fingerprint(), log.fingerprint())
    }

    @Test fun `digest at exact window boundary`() {
        val rule = DigestRule(Fixtures.reviewer, windowMinutes = 60)
        val pending =
            listOf(
                Notification(
                    NotificationId("n1"),
                    Fixtures.reviewer,
                    Fixtures.editor,
                    NotificationKind.REPLY,
                    Fixtures.T0,
                    threadId = ThreadId("t1"),
                ),
            )
        assertNull(
            DigestEngine.buildIfDue(
                pending,
                rule,
                Fixtures.T0 + TimeUnits.minutes(60) - 1,
            ),
        )
        assertNotNull(
            DigestEngine.buildIfDue(
                pending,
                rule,
                Fixtures.T0 + TimeUnits.minutes(60),
            ),
        )
    }

    @Test fun `presence heartbeat from past rejected`() {
        val registry = PresenceRegistry()
        registry.join(
            PresenceSession(
                SessionId("s"),
                Fixtures.editor,
                Fixtures.video,
                joinedAtMicros = Fixtures.T0,
                lastHeartbeatMicros = Fixtures.T0 + 1000,
            ),
        )
        assertTrue(registry.heartbeat(SessionId("s"), Fixtures.T0) is Outcome.Err)
        assertTrue(registry.heartbeat(SessionId("missing"), Fixtures.T0) is Outcome.Err)
    }

    @Test fun `merge with identical replicas is clean`() {
        val thread = Fixtures.thread()
        val result = MergeEngine.mergeThread(thread, thread, thread)
        assertTrue(result.clean)
        assertEquals(thread.title, result.merged.title)
        assertEquals(thread.comments.size, result.merged.comments.size)
    }

    @Test fun `search index update replaces old terms`() {
        val index = ThreadSearchIndex()
        index.index(Fixtures.thread(id = "a", title = "audio problem"))
        index.index(Fixtures.thread(id = "a", title = "color problem", body = "color is warm", tags = setOf("color")))
        assertEquals(0, index.search(ThreadQuery(text = "audio")).totalMatches)
        assertEquals(1, index.search(ThreadQuery(text = "color")).totalMatches)
        assertEquals(1, index.size)
    }
}
