package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ChangePresenceTest {
    private fun cr(
        id: String = "cr-1",
        severity: Severity = Severity.MAJOR,
        assignee: UserId? = Fixtures.editor,
        checklist: List<CrChecklistItem> = listOf(CrChecklistItem("i1", "fix it")),
    ) = ChangeRequest(
        id = ChangeRequestId(id),
        videoId = Fixtures.video,
        title = "Fix audio",
        severity = severity,
        reporterId = Fixtures.reviewer,
        assigneeId = assignee,
        createdAtMicros = Fixtures.T0,
        checklist = checklist,
        estimateMinutes = 60,
    )

    @Test fun `change request lifecycle with guards`() {
        var request = cr()
        assertTrue(
            ChangeRequestEngine.transition(
                request,
                ChangeRequestStatus.DONE,
                Fixtures.editor,
                Fixtures.T0,
                resolvedInVersion = "v2",
            ) is Outcome.Err,
        ) // not in progress
        request =
            ChangeRequestEngine
                .transition(
                    request,
                    ChangeRequestStatus.IN_PROGRESS,
                    Fixtures.editor,
                    Fixtures.T0,
                ).valueOrNull()!!
        // Checklist incomplete blocks DONE.
        assertTrue(
            ChangeRequestEngine.transition(
                request,
                ChangeRequestStatus.DONE,
                Fixtures.editor,
                Fixtures.T0,
                resolvedInVersion = "v2",
            ) is Outcome.Err,
        )
        request =
            ChangeRequestEngine
                .setChecklistItem(request, "i1", true, Fixtures.editor)
                .valueOrNull()!!
        // DONE needs the fixing version.
        assertTrue(
            ChangeRequestEngine.transition(
                request,
                ChangeRequestStatus.DONE,
                Fixtures.editor,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        request =
            ChangeRequestEngine
                .transition(
                    request,
                    ChangeRequestStatus.DONE,
                    Fixtures.editor,
                    Fixtures.T0,
                    resolvedInVersion = "v2",
                    actualMinutes = 90,
                ).valueOrNull()!!
        assertEquals("v2", request.resolvedInVersion)
        // Assignee cannot verify own fix.
        assertTrue(
            ChangeRequestEngine.transition(
                request,
                ChangeRequestStatus.VERIFIED,
                Fixtures.editor,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        request =
            ChangeRequestEngine
                .transition(
                    request,
                    ChangeRequestStatus.VERIFIED,
                    Fixtures.reviewer,
                    Fixtures.T0,
                ).valueOrNull()!!
        assertEquals(Fixtures.reviewer, request.verifiedBy)
        assertEquals(3, request.history.size)
    }

    @Test fun `rejection needs reason`() {
        assertTrue(
            ChangeRequestEngine.transition(
                cr(),
                ChangeRequestStatus.REJECTED,
                Fixtures.editor,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        val rejected =
            ChangeRequestEngine
                .transition(
                    cr(),
                    ChangeRequestStatus.REJECTED,
                    Fixtures.editor,
                    Fixtures.T0,
                    note = "by design",
                ).valueOrNull()!!
        assertEquals("by design", rejected.rejectionReason)
        val reopened =
            ChangeRequestEngine
                .transition(
                    rejected,
                    ChangeRequestStatus.OPEN,
                    Fixtures.reviewer,
                    Fixtures.T0,
                ).valueOrNull()!!
        assertTrue(reopened.status.isOpen)
    }

    @Test fun `sla from severity and explicit due date`() {
        val blocker = cr(severity = Severity.BLOCKER)
        assertEquals(Fixtures.T0 + TimeUnits.hours(8), blocker.effectiveDueMicros)
        assertTrue(blocker.isOverdueAt(Fixtures.T0 + TimeUnits.hours(9)))
        val explicit = blocker.copy(dueAtMicros = Fixtures.T0 + TimeUnits.days(3))
        assertFalse(explicit.isOverdueAt(Fixtures.T0 + TimeUnits.hours(9)))
    }

    @Test fun `from thread derivation`() {
        val thread =
            Fixtures.thread(
                kind = CommentKind.BLOCKER,
                body = "Broken:\n- [ ] fix audio\n- [x] check levels",
            )
        val derived =
            ChangeRequestEngine
                .fromThread(
                    ChangeRequestId("cr-9"),
                    thread,
                    Fixtures.T0,
                ).valueOrNull()!!
        assertEquals(Severity.BLOCKER, derived.severity)
        assertEquals(2, derived.checklist.size)
        assertEquals(thread.id, derived.threadId)
        val praise = Fixtures.thread(kind = CommentKind.PRAISE)
        assertTrue(
            ChangeRequestEngine.fromThread(
                ChangeRequestId("cr-10"),
                praise,
                Fixtures.T0,
            ) is Outcome.Err,
        )
    }

    @Test fun `triage queue summary workload`() {
        val crs =
            listOf(
                cr(id = "nit", severity = Severity.NIT),
                cr(id = "blocker", severity = Severity.BLOCKER, assignee = null),
                cr(id = "major", severity = Severity.MAJOR),
            )
        val queue = ChangeRequestEngine.triageQueue(crs, Fixtures.T0)
        assertEquals("blocker", queue.first().id.value)
        val summary = ChangeRequestEngine.summarize(crs, Fixtures.T0 + TimeUnits.days(30))
        assertEquals(3, summary.open)
        assertEquals(3, summary.overdue)
        assertEquals(1, summary.blockersOpen)
        assertEquals(1, summary.unassigned)
        assertEquals(180, summary.estimateMinutesOpen)
        assertEquals(
            Fixtures.client,
            ChangeRequestEngine.suggestAssignee(crs, listOf(Fixtures.editor, Fixtures.client)),
        )
    }

    @Test fun `estimate accuracy`() {
        val done =
            cr().copy(
                status = ChangeRequestStatus.VERIFIED,
                estimateMinutes = 60,
                actualMinutes = 90,
            )
        assertEquals(1500, ChangeRequestEngine.estimateAccuracyPermille(listOf(done)))
        assertNull(ChangeRequestEngine.estimateAccuracyPermille(listOf(cr())))
    }

    // -- presence -------------------------------------------------------------

    private fun session(
        id: String,
        user: UserId,
        heartbeat: Long = Fixtures.T0,
        cursor: CursorPosition? = null,
        selection: Selection = Selection(),
    ) = PresenceSession(
        id = SessionId(id),
        userId = user,
        videoId = Fixtures.video,
        joinedAtMicros = Fixtures.T0,
        lastHeartbeatMicros = heartbeat,
        cursor = cursor,
        selection = selection,
    )

    @Test fun `presence join heartbeat expire`() {
        val registry = PresenceRegistry(ttlMicros = TimeUnits.minutes(2))
        assertTrue(registry.join(session("s1", Fixtures.editor)).isOk)
        assertTrue(registry.join(session("s1", Fixtures.editor)) is Outcome.Err)
        val later = Fixtures.T0 + TimeUnits.minutes(1)
        assertTrue(
            registry
                .heartbeat(
                    SessionId("s1"),
                    later,
                    cursor = CursorPosition(120),
                ).isOk,
        )
        assertTrue(registry.isPresent(Fixtures.editor, Fixtures.video, later))
        val staleAt = later + TimeUnits.minutes(3)
        assertFalse(registry.isPresent(Fixtures.editor, Fixtures.video, staleAt))
        assertEquals(1, registry.expireStale(staleAt).size)
        assertEquals(0, registry.count())
    }

    @Test fun `present users collapse sessions freshest wins`() {
        val registry = PresenceRegistry()
        registry.join(
            session(
                "s1",
                Fixtures.editor,
                heartbeat = Fixtures.T0,
                cursor = CursorPosition(10),
            ),
        )
        registry.join(
            session(
                "s2",
                Fixtures.editor,
                heartbeat = Fixtures.T0 + 1000,
                cursor = CursorPosition(99),
            ),
        )
        registry.join(session("s3", Fixtures.reviewer))
        val present = registry.presentUsers(Fixtures.video, Fixtures.T0 + 1000)
        assertEquals(2, present.size)
        assertEquals(99L, present.first { it.userId == Fixtures.editor }.cursor!!.frame)
    }

    @Test fun `viewers near and selection collisions`() {
        val registry = PresenceRegistry()
        registry.join(
            session(
                "s1",
                Fixtures.editor,
                cursor = CursorPosition(100),
                selection = Selection(range = FrameRange(90, 120), elementIds = setOf("title")),
            ),
        )
        registry.join(
            session(
                "s2",
                Fixtures.reviewer,
                cursor = CursorPosition(130),
                selection = Selection(elementIds = setOf("title")),
            ),
        )
        registry.join(session("s3", Fixtures.client, cursor = CursorPosition(900)))
        val near = registry.viewersNear(Fixtures.video, frame = 110, windowFrames = 30, Fixtures.T0)
        assertEquals(setOf(Fixtures.editor, Fixtures.reviewer), near.map { it.userId }.toSet())
        val collisions = registry.selectionCollisions(Fixtures.video, Fixtures.T0)
        assertEquals(listOf(Fixtures.editor to Fixtures.reviewer), collisions)
    }

    @Test fun `away state and colours`() {
        val s = session("s1", Fixtures.editor)
        assertEquals(PresenceState.ONLINE, s.effectiveState(Fixtures.T0, TimeUnits.minutes(5)))
        assertEquals(
            PresenceState.AWAY,
            s.effectiveState(Fixtures.T0 + TimeUnits.minutes(10), TimeUnits.minutes(5)),
        )
        assertEquals(
            PresenceColors.colorFor(Fixtures.editor),
            PresenceColors.colorFor(Fixtures.editor),
        )
        assertTrue(PresenceColors.colorFor(Fixtures.editor) in PresenceColors.palette)
        assertEquals("JR", PresenceColors.initials("Jessica Rios"))
        assertEquals("JE", PresenceColors.initials("Jessica"))
    }

    @Test fun `activity feed coalescing and bounds`() {
        val feed = ActivityFeed(capacity = 5)
        for (i in 0 until 7) {
            feed.record(
                ActivityEvent(
                    "a$i",
                    Fixtures.video,
                    Fixtures.editor,
                    ActivityKind.COMMENTED,
                    Fixtures.T0 + i * 1000,
                ),
            )
        }
        assertEquals(5, feed.size())
        val coalesced = feed.coalesced(Fixtures.video, windowMicros = TimeUnits.minutes(1))
        assertEquals(1, coalesced.size)
        assertEquals(5, coalesced.first().count)
        assertEquals(5, feed.countsByKind(Fixtures.video)[ActivityKind.COMMENTED])
        assertEquals(5, feed.latest(Fixtures.video).size)
        assertTrue(feed.since(Fixtures.video, Fixtures.T0 + 5500).isNotEmpty())
    }
}
