package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CollabServiceTest {
    @Test fun `full review flow end to end`() {
        val clock = ManualClock(Fixtures.T0)
        val service = Fixtures.service(clock)
        val gate = GatePolicies.clientApproval(GateId("gate-1"), Fixtures.client, Fixtures.editor)
        val round =
            service
                .createRound(
                    Fixtures.video,
                    Fixtures.editor,
                    "v1",
                    "hash-v1",
                    "First cut",
                    reviewers = listOf(Fixtures.reviewer to Role.REVIEWER, Fixtures.client to Role.REVIEWER),
                    deadlineMicros = Fixtures.T0 + TimeUnits.days(2),
                    gate = gate,
                ).valueOrNull()!!
        assertTrue(service.openRound(round.id, Fixtures.editor).isOk)
        // Reviewers were notified.
        assertTrue(service.inbox.unreadCount(Fixtures.reviewer) >= 1)

        clock.advance(TimeUnits.hours(1))
        val thread =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.reviewer,
                    CollabService.NewThread(
                        anchor = Anchor.RangeAnchor(FrameRange(100, 160)),
                        title = "Audio dip",
                        body = "Dip here @editor",
                        kind = CommentKind.BLOCKER,
                        assigneeId = Fixtures.editor,
                        roundId = round.id,
                    ),
                ).valueOrNull()!!
        assertTrue(
            service.inbox
                .unreadFor(Fixtures.editor)
                .any { it.kind == NotificationKind.MENTION },
        )

        // Gate blocked by open blocker even after approvals.
        service.decide(round.id, Fixtures.reviewer, ParticipantDecision.APPROVED)
        service.decide(round.id, Fixtures.client, ParticipantDecision.APPROVED)
        service.approveGate(
            GateId("gate-1"),
            Fixtures.video,
            Fixtures.editor,
            GateDecision.APPROVED,
            "hash-v1",
        )
        var outcome =
            service
                .evaluateGate(GateId("gate-1"), Fixtures.video, "hash-v1")
                .valueOrNull()!!
        assertEquals(GateStatus.BLOCKED, outcome.status)

        // Editor fixes, resolves; gate passes.
        service.reply(thread.id, Fixtures.editor, "Fixed in v2")
        service.resolveThread(thread.id, Fixtures.editor)
        outcome =
            service
                .evaluateGate(GateId("gate-1"), Fixtures.video, "hash-v1")
                .valueOrNull()!!
        assertTrue(outcome.passed, outcome.describe())

        // Audit chain intact and covers the flow.
        assertTrue(service.audit.verify().valid)
        val actions = service.audit.countsByAction()
        assertEquals(1, actions[AuditAction.ROUND_OPENED])
        assertEquals(1, actions[AuditAction.THREAD_RESOLVED])
        assertEquals(1, actions[AuditAction.GATE_PASSED])
    }

    @Test fun `capabilities enforced`() {
        val service = Fixtures.service()
        // Guest cannot comment.
        val guestPost =
            service.postThread(
                Fixtures.video,
                Fixtures.guest,
                CollabService.NewThread(Anchor.GlobalAnchor, "hi", "hello"),
            )
        assertTrue(guestPost is Outcome.Err)
        assertTrue((guestPost as Outcome.Err).error is CollabError.Forbidden)
        // Reviewer cannot create rounds or edit timeline.
        assertTrue(
            service.createRound(
                Fixtures.video,
                Fixtures.reviewer,
                "v1",
                "h",
                "t",
                listOf(Fixtures.client to Role.REVIEWER),
            ) is Outcome.Err,
        )
        assertTrue(
            service.applyTimelineEdits(
                Fixtures.video,
                Fixtures.reviewer,
                listOf(TimelineEdit.InsertFrames(0, 10)),
            ) is Outcome.Err,
        )
        // Unknown user cannot act.
        assertTrue(
            service.postThread(
                Fixtures.video,
                UserId("stranger"),
                CollabService.NewThread(Anchor.GlobalAnchor, "hi", "hello"),
            ) is Outcome.Err,
        )
    }

    @Test fun `invite and role change guards`() {
        val service = Fixtures.service()
        assertTrue(
            service.invite(
                Fixtures.video,
                Fixtures.editor,
                Participant(UserId("new"), "New", Role.VIEWER),
            ) is Outcome.Err,
        )
        assertTrue(
            service
                .invite(
                    Fixtures.video,
                    Fixtures.owner,
                    Participant(UserId("new"), "New", Role.VIEWER),
                ).isOk,
        )
        assertTrue(
            service.invite(
                Fixtures.video,
                Fixtures.owner,
                Participant(UserId("new"), "New", Role.VIEWER),
            ) is Outcome.Err,
        )
        // Cannot demote the only owner.
        assertTrue(
            service.changeRole(
                Fixtures.video,
                Fixtures.owner,
                Fixtures.owner,
                Role.ADMIN,
            ) is Outcome.Err,
        )
        assertTrue(
            service
                .changeRole(
                    Fixtures.video,
                    Fixtures.owner,
                    UserId("new"),
                    Role.REVIEWER,
                ).isOk,
        )
    }

    @Test fun `timeline edits remap anchors through service`() {
        val service = Fixtures.service()
        val thread =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.reviewer,
                    CollabService.NewThread(
                        Anchor.RangeAnchor(FrameRange(100, 160)),
                        "note",
                        "check this",
                    ),
                ).valueOrNull()!!
        val report =
            service
                .applyTimelineEdits(
                    Fixtures.video,
                    Fixtures.editor,
                    listOf(TimelineEdit.InsertFrames(0, 50)),
                    timelineFrames = 1000,
                ).valueOrNull()!!
        assertEquals(1, report.moved)
        assertEquals(
            FrameRange(150, 210),
            service.store
                .thread(thread.id)!!
                .anchor.range,
        )
    }

    @Test fun `change request raised once per thread`() {
        val service = Fixtures.service()
        val thread =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.reviewer,
                    CollabService.NewThread(
                        Anchor.GlobalAnchor,
                        "broken",
                        "it breaks",
                        kind = CommentKind.ISSUE,
                        assigneeId = Fixtures.editor,
                    ),
                ).valueOrNull()!!
        val first = service.raiseChangeRequest(thread.id, Fixtures.reviewer).valueOrNull()!!
        val second = service.raiseChangeRequest(thread.id, Fixtures.reviewer).valueOrNull()!!
        assertEquals(first.id, second.id)
        assertEquals(Severity.MAJOR, first.severity)
        val moved =
            service
                .transitionChangeRequest(
                    first.id,
                    Fixtures.editor,
                    ChangeRequestStatus.IN_PROGRESS,
                ).valueOrNull()!!
        assertEquals(ChangeRequestStatus.IN_PROGRESS, moved.status)
    }

    @Test fun `digest through service respects rule`() {
        val clock = ManualClock(Fixtures.T0)
        val service = Fixtures.service(clock)
        service.store.putDigestRule(DigestRule(Fixtures.editor, windowMinutes = 30))
        service.postThread(
            Fixtures.video,
            Fixtures.reviewer,
            CollabService.NewThread(Anchor.GlobalAnchor, "ping", "hey @editor"),
        )
        assertNull(service.digestFor(Fixtures.editor)) // window not elapsed
        clock.advance(TimeUnits.minutes(31))
        val digest = service.digestFor(Fixtures.editor)
        assertNotNull(digest)
        assertTrue(digest!!.notifications.isNotEmpty())
    }

    @Test fun `presence and summary`() {
        val service = Fixtures.service()
        service.joinPresence(
            PresenceSession(
                SessionId("s1"),
                Fixtures.editor,
                Fixtures.video,
                joinedAtMicros = Fixtures.T0,
                lastHeartbeatMicros = Fixtures.T0,
            ),
        )
        service.postThread(
            Fixtures.video,
            Fixtures.reviewer,
            CollabService.NewThread(
                Anchor.GlobalAnchor,
                "note",
                "hello",
                kind = CommentKind.BLOCKER,
            ),
        )
        val summary = service.summary(Fixtures.video)
        assertEquals(1, summary.presentUsers)
        assertEquals(1, summary.threadStats.blockersOpen)
        assertEquals(0, summary.activeRounds)
    }

    @Test fun `conflict reporting notifies both actors`() {
        val service = Fixtures.service()
        val conflict =
            ConflictDetector.detect(
                listOf(
                    EditOperation.SetField(
                        "thread-1",
                        EntityKind.THREAD,
                        "title",
                        "A",
                        Fixtures.editor,
                        Fixtures.T0,
                        VersionVector(),
                    ),
                ),
                listOf(
                    EditOperation.SetField(
                        "thread-1",
                        EntityKind.THREAD,
                        "title",
                        "B",
                        Fixtures.reviewer,
                        Fixtures.T0,
                        VersionVector(),
                    ),
                ),
            )
        assertEquals(1, service.reportConflicts(Fixtures.video, conflict))
        assertTrue(
            service.inbox
                .unreadFor(Fixtures.editor)
                .any { it.kind == NotificationKind.CONFLICT },
        )
        assertTrue(
            service.inbox
                .unreadFor(Fixtures.reviewer)
                .any { it.kind == NotificationKind.CONFLICT },
        )
    }
}
