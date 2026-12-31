package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class BulkGateSnapshotTest {
    @Test fun `bulk resolve reports per item failures`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a"),
                Fixtures.thread(id = "b", status = ThreadStatus.RESOLVED),
                Fixtures.thread(id = "c"),
            )
        val result = BulkOperations.resolveAll(threads, Fixtures.editor, Fixtures.T0 + 1)
        assertEquals(2, result.successCount)
        assertEquals(1, result.failureCount)
        assertEquals(ThreadId("b"), result.failures.first().first)
        assertFalse(result.allSucceeded)
    }

    @Test fun `bulk assign tag prioritise and selection`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", anchor = Anchor.FrameAnchor(10)),
                Fixtures.thread(id = "b", anchor = Anchor.FrameAnchor(500), assignee = null),
            )
        val assigned = BulkOperations.assignAll(threads, Fixtures.client)
        assertTrue(assigned.updated.all { it.assigneeId == Fixtures.client })
        val tagged = BulkOperations.tagAll(threads, "urgent-review")
        assertTrue(tagged.updated.all { "urgent-review" in it.tags })
        val prioritised = BulkOperations.reprioritiseAll(threads, Priority.URGENT)
        assertTrue(prioritised.updated.all { it.priority == Priority.URGENT })
        assertEquals(1, BulkOperations.selectInRange(threads, FrameRange(0, 100)).size)
        assertEquals(1, BulkOperations.selectByAssignee(threads, null).size)
        assertEquals(2, BulkOperations.selectOpen(threads).size)
    }

    private fun context(
        blockers: Int = 0,
        crs: Int = 0,
    ) = GateContext("hash-v1", Fixtures.T0, openBlockers = blockers, openChangeRequests = crs)

    @Test fun `gate simulation finds pivotal approver`() {
        var gate = GatePolicies.clientApproval(GateId("g"), Fixtures.client, Fixtures.editor)
        gate =
            gate
                .withApproval(
                    ApprovalRecord(
                        Fixtures.client,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        val simulation = GateSimulator.simulate(gate, context())
        assertEquals(listOf(Fixtures.editor), simulation.pivotalApprovers)
        assertTrue(GateSimulator.nextStep(simulation).contains("editor approves"))
    }

    @Test fun `gate simulation blockers as only obstacle`() {
        var gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        gate =
            gate
                .withApproval(
                    ApprovalRecord(
                        Fixtures.owner,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        val simulation = GateSimulator.simulate(gate, context(blockers = 2, crs = 1))
        assertEquals(GateStatus.BLOCKED, simulation.current.status)
        val step = GateSimulator.nextStep(simulation)
        assertTrue(step.contains("resolve 2 blocker"))
        assertTrue(step.contains("close 1 change request"))
    }

    @Test fun `gate simulation pair of approvals`() {
        val gate = GatePolicies.clientApproval(GateId("g"), Fixtures.client, Fixtures.editor)
        val simulation = GateSimulator.simulate(gate, context())
        assertTrue(simulation.pivotalApprovers.isEmpty())
        assertEquals(1, simulation.unblockSets.size)
        assertEquals(2, simulation.unblockSets.first().size)
    }

    @Test fun `gate simulation passed gate`() {
        var gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        gate =
            gate
                .withApproval(
                    ApprovalRecord(
                        Fixtures.owner,
                        GateDecision.APPROVED,
                        Fixtures.T0,
                        "hash-v1",
                    ),
                ).valueOrNull()!!
        val simulation = GateSimulator.simulate(gate, context())
        assertEquals("gate already passed", GateSimulator.nextStep(simulation))
    }

    @Test fun `snapshot round trip and tamper detection`() {
        val store = InMemoryCollabStore()
        store.putThread(Fixtures.thread(id = "a"))
        store.putThread(Fixtures.thread(id = "b", title = "Second"))
        store.putRound(Fixtures.round())
        val audit = AuditLog()
        audit.append(
            "audit-1",
            Fixtures.T0,
            Fixtures.editor,
            AuditAction.THREAD_CREATED,
            EntityKind.THREAD,
            "a",
            Fixtures.video,
        )
        val snapshot = SnapshotCodec.capture(store, audit, Fixtures.video, Fixtures.T0)
        val encoded = SnapshotCodec.encode(snapshot)
        val decoded = SnapshotCodec.decode(encoded).valueOrNull()!!
        assertEquals(2, decoded.threads.size)
        assertEquals(1, decoded.rounds.size)
        assertEquals(snapshot.fingerprint(), decoded.fingerprint())

        val tampered = encoded.replace("Second", "Hacked")
        assertTrue(SnapshotCodec.decode(tampered) is Outcome.Err)
        assertTrue(SnapshotCodec.decode("") is Outcome.Err)
        assertTrue(SnapshotCodec.decode("garbage") is Outcome.Err)
    }

    @Test fun `snapshot restore guards differing data`() {
        val store = InMemoryCollabStore()
        store.putThread(Fixtures.thread(id = "a", title = "Original"))
        val snapshot =
            ReviewSnapshot(
                Fixtures.video,
                Fixtures.T0,
                threads = listOf(Fixtures.thread(id = "a", title = "Different")),
                rounds = emptyList(),
                auditFingerprint = "",
                auditSize = 0,
            )
        assertTrue(SnapshotCodec.restoreInto(snapshot, store) is Outcome.Err)
        assertTrue(SnapshotCodec.restoreInto(snapshot, store, overwrite = true).isOk)
        assertEquals("Different", store.thread(ThreadId("a"))!!.title)
    }

    @Test fun `co-review analytics`() {
        val intervals =
            listOf(
                PresenceInterval(Fixtures.editor, Fixtures.video, 0, 100),
                PresenceInterval(Fixtures.reviewer, Fixtures.video, 50, 150),
                PresenceInterval(Fixtures.client, Fixtures.video, 60, 70),
            )
        val coPresence = CoReviewAnalytics.coPresence(intervals)
        assertEquals(50L, coPresence[Fixtures.editor to Fixtures.reviewer])
        assertEquals(100L, CoReviewAnalytics.totalPresenceByUser(intervals)[Fixtures.editor])
        val peak = CoReviewAnalytics.peakConcurrency(intervals)
        assertEquals(3, peak.viewers)
        assertEquals(60L, peak.atMicros)
    }

    @Test fun `attention coverage and unreviewed spans`() {
        val threads =
            listOf(
                Fixtures.thread(id = "a", anchor = Anchor.RangeAnchor(FrameRange(0, 99))),
                Fixtures.thread(id = "b", anchor = Anchor.RangeAnchor(FrameRange(400, 499))),
            )
        assertEquals(
            200,
            CoReviewAnalytics.attentionCoveragePermille(
                threads,
                emptyList(),
                timelineFrames = 1000,
            ),
        )
        val spans = CoReviewAnalytics.unreviewedSpans(threads, 1000, minSpanFrames = 100)
        assertEquals(listOf(FrameRange(100, 399), FrameRange(500, 999)), spans)
        assertTrue(CoReviewAnalytics.unreviewedSpans(threads, 1000, 600).isEmpty())
    }
}
