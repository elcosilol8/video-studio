package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Multi-actor scenarios exercising several subsystems together, the way a
 * real review unfolds over days.
 */
class IntegrationScenariosTest {
    @Test fun `client review across two versions`() {
        val clock = ManualClock(Fixtures.T0)
        val service = Fixtures.service(clock)
        val gate = GatePolicies.clientApproval(GateId("gate"), Fixtures.client, Fixtures.editor)
        val round1 =
            service
                .createRound(
                    Fixtures.video,
                    Fixtures.editor,
                    "v1",
                    "hash-v1",
                    "Client review v1",
                    listOf(Fixtures.client to Role.REVIEWER, Fixtures.reviewer to Role.REVIEWER),
                    deadlineMicros = Fixtures.T0 + TimeUnits.days(3),
                    gate = gate,
                ).valueOrNull()!!
        service.openRound(round1.id, Fixtures.editor)

        val blocker =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.client,
                    CollabService.NewThread(
                        Anchor.RangeAnchor(FrameRange(0, 75)),
                        "Logo wrong",
                        "Old logo in intro @editor",
                        kind = CommentKind.BLOCKER,
                        assigneeId = Fixtures.editor,
                        roundId = round1.id,
                    ),
                ).valueOrNull()!!
        val nit =
            service
                .postThread(
                    Fixtures.video,
                    Fixtures.reviewer,
                    CollabService.NewThread(
                        Anchor.FrameAnchor(300),
                        "Caption typo",
                        "teh -> the",
                        kind = CommentKind.NOTE,
                        roundId = round1.id,
                    ),
                ).valueOrNull()!!

        service.decide(
            round1.id,
            Fixtures.client,
            ParticipantDecision.CHANGES_REQUESTED,
            "fix the logo",
        )
        service.decide(round1.id, Fixtures.reviewer, ParticipantDecision.APPROVED)
        assertEquals(
            RoundStatus.CHANGES_REQUESTED,
            service.store.round(round1.id)!!.status,
        )

        val cr = service.raiseChangeRequest(blocker.id, Fixtures.client).valueOrNull()!!
        assertEquals(Severity.BLOCKER, cr.severity)

        // Editor ships v2: timeline insert shifts anchors, blocker resolved.
        clock.advance(TimeUnits.days(1))
        val remap =
            service
                .applyTimelineEdits(
                    Fixtures.video,
                    Fixtures.editor,
                    listOf(TimelineEdit.InsertFrames(0, 25)),
                    timelineFrames = 5000,
                ).valueOrNull()!!
        assertEquals(2, remap.moved)
        assertEquals(
            FrameRange(25, 100),
            service.store
                .thread(blocker.id)!!
                .anchor.range,
        )

        service.reply(blocker.id, Fixtures.editor, "New logo in v2")
        service.resolveThread(blocker.id, Fixtures.client)
        service.transitionChangeRequest(
            cr.id,
            Fixtures.editor,
            ChangeRequestStatus.IN_PROGRESS,
        )
        // Checklist from thread body is empty, DONE allowed with version.
        service.transitionChangeRequest(
            cr.id,
            Fixtures.editor,
            ChangeRequestStatus.DONE,
            resolvedInVersion = "v2",
        )
        service.transitionChangeRequest(
            cr.id,
            Fixtures.client,
            ChangeRequestStatus.VERIFIED,
        )

        // Round 2 with fresh gate approvals for the new hash.
        val round2 =
            service
                .createRound(
                    Fixtures.video,
                    Fixtures.editor,
                    "v2",
                    "hash-v2",
                    "Client review v2",
                    listOf(Fixtures.client to Role.REVIEWER, Fixtures.reviewer to Role.REVIEWER),
                    gate = GatePolicies.clientApproval(GateId("gate2"), Fixtures.client, Fixtures.editor),
                ).valueOrNull()!!
        assertEquals(2, round2.roundNumber)
        service.openRound(round2.id, Fixtures.editor)
        service.decide(round2.id, Fixtures.client, ParticipantDecision.APPROVED)
        service.decide(round2.id, Fixtures.reviewer, ParticipantDecision.APPROVED)
        service.approveGate(
            GateId("gate2"),
            Fixtures.video,
            Fixtures.editor,
            GateDecision.APPROVED,
            "hash-v2",
        )
        val outcome =
            service
                .evaluateGate(GateId("gate2"), Fixtures.video, "hash-v2")
                .valueOrNull()!!
        // Nit thread is open but does not block; CR verified.
        assertTrue(outcome.passed, outcome.describe())
        assertEquals(ThreadStatus.OPEN, service.store.thread(nit.id)!!.status)
        assertTrue(service.audit.verify().valid)
    }

    @Test fun `offline replicas merge after concurrent review`() {
        val base =
            listOf(
                Fixtures.thread(id = "a", title = "Audio"),
                Fixtures.thread(id = "b", title = "Color"),
            )
        // Replica 1: resolves a, replies to b.
        val localA = base[0].resolve(Fixtures.editor, Fixtures.T0 + 100).valueOrNull()!!
        val localB =
            base[1].withComment(
                Comment(
                    CommentId("lb"),
                    base[1].id,
                    Fixtures.editor,
                    "warmer please",
                    Fixtures.T0 + 100,
                ),
            )
        // Replica 2: replies to a, retitles b.
        val remoteA =
            base[0].withComment(
                Comment(
                    CommentId("ra"),
                    base[0].id,
                    Fixtures.client,
                    "still hearing it",
                    Fixtures.T0 + 200,
                ),
            )
        val remoteB = base[1].copy(title = "Color grade")
        val merged =
            MergeEngine.mergeReplicas(
                base,
                listOf(localA, localB),
                listOf(remoteA, remoteB),
                emptyList(),
                emptyList(),
                emptyList(),
            )
        assertTrue(merged.conflicts.isEmpty(), merged.conflicts.toString())
        val a = merged.threads.first { it.id == ThreadId("a") }
        assertEquals(ThreadStatus.RESOLVED, a.status)
        assertEquals(2, a.comments.size)
        val b = merged.threads.first { it.id == ThreadId("b") }
        assertEquals("Color grade", b.title)
        assertEquals(2, b.comments.size)
    }

    @Test fun `moderation flow with guest reports`() {
        val queue = ModerationQueue()
        val thread = Fixtures.thread()
        for ((index, reporter) in listOf(Fixtures.editor, Fixtures.reviewer, Fixtures.client)
            .withIndex()) {
            assertTrue(
                queue
                    .report(
                        ContentReport(
                            "rep-$index",
                            reporter,
                            thread.id,
                            reason = ReportReason.SPAM,
                            createdAtMicros = Fixtures.T0 + index,
                        ),
                    ).isOk,
            )
        }
        assertTrue(queue.shouldAutoHide(thread.id))
        // Same reporter cannot report twice.
        assertTrue(
            queue.report(
                ContentReport(
                    "rep-x",
                    Fixtures.editor,
                    thread.id,
                    reason = ReportReason.SPAM,
                    createdAtMicros = Fixtures.T0,
                ),
            ) is Outcome.Err,
        )
        queue.setState(thread.id.value, ModerationState.HIDDEN)
        assertTrue(
            ModerationFilter
                .visibleThreads(
                    listOf(thread),
                    queue,
                    viewerIsModerator = false,
                ).isEmpty(),
        )
        assertEquals(
            1,
            ModerationFilter
                .visibleThreads(
                    listOf(thread),
                    queue,
                    viewerIsModerator = true,
                ).size,
        )
        val resolved = queue.resolveReport("rep-0", Fixtures.owner, Fixtures.T0 + 10, "hidden")
        assertTrue(resolved.isOk)
        assertEquals(2, queue.openReports().size)
        assertEquals(2, queue.countsByReason()[ReportReason.SPAM])

        queue.enableSlowMode(Fixtures.guest, Fixtures.T0 + TimeUnits.days(1))
        assertTrue(
            queue.slowModeWaitMicros(
                Fixtures.guest,
                Fixtures.T0,
                Fixtures.T0 + TimeUnits.minutes(1),
            ) > 0,
        )
        assertEquals(
            0,
            queue.slowModeWaitMicros(
                Fixtures.guest,
                Fixtures.T0,
                Fixtures.T0 + TimeUnits.minutes(10),
            ),
        )
    }

    @Test fun `weekly digest reflects activity`() {
        val clock = ManualClock(Fixtures.T0)
        val service = Fixtures.service(clock)
        service.postThread(
            Fixtures.video,
            Fixtures.reviewer,
            CollabService.NewThread(
                Anchor.GlobalAnchor,
                "audio issue",
                "audio audio",
                kind = CommentKind.BLOCKER,
            ),
        )
        service.postThread(
            Fixtures.video,
            Fixtures.client,
            CollabService.NewThread(Anchor.GlobalAnchor, "audio again", "more audio"),
        )
        clock.advance(TimeUnits.days(1))
        val digest =
            WeeklyDigestBuilder.build(
                Fixtures.video,
                service.store.threadsForVideo(Fixtures.video),
                service.store.roundsForVideo(Fixtures.video),
                service.store.allGates(),
                service.store.changeRequestsForVideo(Fixtures.video),
                service.activity.latest(Fixtures.video, 100),
                clock.nowMicros(),
            )
        assertEquals(2, digest.threadsCreated)
        assertEquals(1, digest.blockersOpen)
        assertTrue(digest.render("Video").contains("Weekly review digest"))
        assertTrue(digest.readinessPermille < 1000)
    }

    @Test fun `share link guest comments within scope`() {
        val links = ShareLinkStore()
        val created =
            links.create(
                Fixtures.video,
                Fixtures.owner,
                ShareScope.COMMENT,
                Fixtures.T0,
                tokenEntropy = "entropy-0123456789abcdef",
                expiresAtMicros = Fixtures.T0 + TimeUnits.days(1),
            )
        val redeemed = links.redeem(created.rawToken, Fixtures.T0 + 100).valueOrNull()!!
        val access = AccessResolver.resolve(null, redeemed)!!
        assertTrue(access.can(Capability.POST_COMMENT))
        assertFalse(access.can(Capability.EDIT_TIMELINE))
        assertTrue(
            links.redeem(
                created.rawToken,
                Fixtures.T0 + TimeUnits.days(2),
            ) is Outcome.Err,
        )
    }

    @Test fun `escalation sweep to digest notifications`() {
        val round = Fixtures.round(deadline = Fixtures.T0 + TimeUnits.hours(4))
        val actions =
            EscalationEngine.sweep(
                listOf(round),
                emptyList(),
                emptyList(),
                EscalationPolicy(),
                Fixtures.T0 + TimeUnits.hours(5),
                Fixtures.owner,
            )
        assertTrue(actions.isNotEmpty())
        val notifications =
            EscalationEngine.toNotifications(
                actions,
                Fixtures.T0 + TimeUnits.hours(5),
                SequentialIdGenerator(),
            )
        val inbox = NotificationInbox()
        notifications.forEach { inbox.add(it) }
        assertTrue(inbox.unreadCount(Fixtures.reviewer) >= 1)
    }
}
