package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class StoreValidationTest {
    @Test fun `store indexes stay consistent on update and remove`() {
        val store = InMemoryCollabStore()
        val thread = Fixtures.thread(id = "a", tags = setOf("audio"))
        store.putThread(thread)
        assertEquals(1, store.threadsAssignedTo(Fixtures.editor).size)
        assertEquals(1, store.threadsWithTag("AUDIO").size)
        assertEquals(1, store.threadsWithStatus(ThreadStatus.OPEN).size)

        val resolved =
            thread
                .resolve(Fixtures.editor, Fixtures.T0 + 1)
                .valueOrNull()!!
                .assign(Fixtures.client)
                .withoutTag("audio")
        store.putThread(resolved)
        assertEquals(0, store.threadsAssignedTo(Fixtures.editor).size)
        assertEquals(1, store.threadsAssignedTo(Fixtures.client).size)
        assertEquals(0, store.threadsWithTag("audio").size)
        assertEquals(1, store.threadsWithStatus(ThreadStatus.RESOLVED).size)

        assertTrue(store.removeThread(thread.id))
        assertFalse(store.removeThread(thread.id))
        assertEquals(0, store.counts().threads)
    }

    @Test fun `store rounds gates participants rules`() {
        val store = InMemoryCollabStore()
        store.putRound(Fixtures.round(id = "r2").copy(roundNumber = 2))
        store.putRound(Fixtures.round(id = "r1"))
        assertEquals(
            listOf("r1", "r2"),
            store.roundsForVideo(Fixtures.video).map { it.id.value },
        )
        store.putParticipant(Fixtures.video, Participant(Fixtures.owner, "O", Role.OWNER))
        assertEquals(Role.OWNER, store.participant(Fixtures.video, Fixtures.owner)!!.role)
        store.putDigestRule(DigestRule(Fixtures.editor, windowMinutes = 15))
        assertEquals(15, store.digestRule(Fixtures.editor)!!.windowMinutes)
        assertNull(store.digestRule(Fixtures.client))
    }

    @Test fun `fake transport records events`() {
        val transport = FakeTransport()
        transport.broadcast(
            Fixtures.video,
            CollabEvent.ThreadChanged(Fixtures.video, ThreadId("t1"), ThreadStatus.OPEN),
        )
        transport.sendTo(
            Fixtures.editor,
            CollabEvent.PresenceChanged(Fixtures.video, Fixtures.reviewer, PresenceState.ONLINE),
        )
        assertEquals(1, transport.broadcasts.size)
        assertEquals(Fixtures.editor, transport.direct.first().first)
        transport.clear()
        assertTrue(transport.broadcasts.isEmpty())
    }

    private fun participants() =
        listOf(
            Participant(Fixtures.owner, "Owner", Role.OWNER),
            Participant(Fixtures.editor, "Editor", Role.EDITOR),
            Participant(Fixtures.reviewer, "Reviewer", Role.REVIEWER),
            Participant(Fixtures.client, "Client", Role.REVIEWER),
        )

    @Test fun `validation passes on coherent review`() {
        val report =
            CollabValidation.validateVideoReview(
                Fixtures.video,
                participants(),
                threads = listOf(Fixtures.thread()),
                rounds = listOf(Fixtures.round()),
                gates = emptyList(),
                changeRequests = emptyList(),
                timelineFrames = 10_000,
                nowMicros = Fixtures.T0,
            )
        assertTrue(report.isValid, report.describe())
    }

    @Test fun `validation catches anchor beyond timeline and missing gate`() {
        val report =
            CollabValidation.validateVideoReview(
                Fixtures.video,
                participants(),
                threads = listOf(Fixtures.thread(anchor = Anchor.RangeAnchor(FrameRange(900, 2000)))),
                rounds = listOf(Fixtures.round(gateId = GateId("missing"))),
                gates = emptyList(),
                changeRequests = emptyList(),
                timelineFrames = 1000,
                nowMicros = Fixtures.T0,
            )
        assertFalse(report.isValid)
        assertTrue(report.errors.any { it.code == "anchor-beyond-timeline" })
        assertTrue(report.errors.any { it.code == "round-gate-missing" })
    }

    @Test fun `validation warns on unassigned blocker and multiple rounds`() {
        val cr =
            ChangeRequest(
                id = ChangeRequestId("cr-1"),
                videoId = Fixtures.video,
                title = "blocker",
                severity = Severity.BLOCKER,
                reporterId = Fixtures.reviewer,
                assigneeId = null,
                createdAtMicros = Fixtures.T0,
            )
        val report =
            CollabValidation.validateVideoReview(
                Fixtures.video,
                participants(),
                threads = emptyList(),
                rounds = listOf(Fixtures.round(id = "r1"), Fixtures.round(id = "r2")),
                gates = emptyList(),
                changeRequests = listOf(cr),
                nowMicros = Fixtures.T0,
            )
        assertTrue(report.errors.any { it.code == "blocker-unassigned" })
        assertTrue(report.warnings.any { it.code == "multiple-active-rounds" })
    }

    @Test fun `digest rule validation`() {
        val guestRule = DigestRule(Fixtures.guest)
        assertTrue(CollabValidation.validateDigestRule(guestRule, Role.GUEST).isNotEmpty())
        val flushy = DigestRule(Fixtures.editor, windowMinutes = 60, minBatchToFlush = 1)
        assertTrue(
            CollabValidation
                .validateDigestRule(flushy, Role.EDITOR)
                .any { it.code == "digest-flushes-always" },
        )
    }
}
