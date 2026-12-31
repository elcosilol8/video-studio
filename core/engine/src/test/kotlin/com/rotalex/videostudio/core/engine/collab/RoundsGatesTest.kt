package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RoundsGatesTest {
    @Test fun `round lifecycle and derived status`() {
        val draft = Fixtures.round(status = RoundStatus.DRAFT)
        val opened = RoundEngine.open(draft, Fixtures.T0).valueOrNull()!!
        assertEquals(RoundStatus.OPEN, opened.status)
        assertEquals(Fixtures.T0, opened.openedAtMicros)

        val oneApproved =
            RoundEngine
                .recordDecision(
                    opened,
                    Fixtures.reviewer,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 1000,
                ).valueOrNull()!!
        assertEquals(RoundStatus.IN_REVIEW, oneApproved.status)
        assertEquals(500, oneApproved.completionPermille())
        assertEquals(listOf(Fixtures.client), oneApproved.pendingRequired.map { it.userId })

        val allApproved =
            RoundEngine
                .recordDecision(
                    oneApproved,
                    Fixtures.client,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 2000,
                ).valueOrNull()!!
        assertEquals(RoundStatus.APPROVED, allApproved.status)
        assertEquals(1000, allApproved.completionPermille())

        val closed =
            RoundEngine
                .transition(allApproved, RoundStatus.CLOSED, Fixtures.T0 + 3000)
                .valueOrNull()!!
        assertEquals(Fixtures.T0 + 3000, closed.closedAtMicros)
        assertTrue(RoundEngine.transition(closed, RoundStatus.OPEN, Fixtures.T0) is Outcome.Err)
    }

    @Test fun `changes requested derived when all responded`() {
        var round = Fixtures.round()
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.reviewer,
                    ParticipantDecision.CHANGES_REQUESTED,
                    Fixtures.T0 + 1,
                ).valueOrNull()!!
        assertEquals(RoundStatus.IN_REVIEW, round.status) // client still pending
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.client,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 2,
                ).valueOrNull()!!
        assertEquals(RoundStatus.CHANGES_REQUESTED, round.status)
    }

    @Test fun `decision guards`() {
        val round = Fixtures.round()
        assertTrue(
            RoundEngine.recordDecision(
                round,
                Fixtures.guest,
                ParticipantDecision.APPROVED,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        assertTrue(
            RoundEngine.recordDecision(
                round,
                Fixtures.reviewer,
                ParticipantDecision.PENDING,
                Fixtures.T0,
            ) is Outcome.Err,
        )
        val late = round.deadlineMicros!! + 1
        assertTrue(
            RoundEngine.recordDecision(
                round,
                Fixtures.reviewer,
                ParticipantDecision.APPROVED,
                late,
            ) is Outcome.Err,
        )
        // Commenting after deadline is still allowed.
        assertTrue(
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.reviewer,
                    ParticipantDecision.COMMENTED,
                    late,
                ).isOk,
        )
    }

    @Test fun `next round carries participants resets decisions`() {
        var round = Fixtures.round()
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.reviewer,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + 1,
                ).valueOrNull()!!
        assertTrue(
            RoundEngine.nextRound(round, RoundId("r2"), "v2", "hash-v1", Fixtures.T0)
                is Outcome.Err,
        ) // same hash
        val next =
            RoundEngine
                .nextRound(round, RoundId("r2"), "v2", "hash-v2", Fixtures.T0 + 10)
                .valueOrNull()!!
        assertEquals(2, next.roundNumber)
        assertEquals(round.id, next.supersedesRoundId)
        assertTrue(next.participants.all { it.decision == ParticipantDecision.PENDING })
        assertEquals(RoundStatus.DRAFT, next.status)
    }

    @Test fun `reminders expiry and median response`() {
        val soon = Fixtures.round(id = "soon", deadline = Fixtures.T0 + TimeUnits.hours(3))
        val later = Fixtures.round(id = "later", deadline = Fixtures.T0 + TimeUnits.days(5))
        val overdue =
            Fixtures
                .round(id = "over", deadline = Fixtures.T0 + TimeUnits.days(1))
                .copy(
                    createdAtMicros = Fixtures.T0 - TimeUnits.days(3),
                    deadlineMicros = Fixtures.T0 - 1,
                )
        val rounds = listOf(soon, later, overdue)
        assertEquals(
            listOf(soon.id),
            RoundEngine.needingReminder(rounds, Fixtures.T0, TimeUnits.hours(6)).map { it.id },
        )
        assertEquals(listOf(overdue.id), RoundEngine.expired(rounds, Fixtures.T0).map { it.id })

        var round = Fixtures.round()
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.reviewer,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + TimeUnits.hours(2),
                ).valueOrNull()!!
        round =
            RoundEngine
                .recordDecision(
                    round,
                    Fixtures.client,
                    ParticipantDecision.APPROVED,
                    Fixtures.T0 + TimeUnits.hours(4),
                ).valueOrNull()!!
        assertEquals(TimeUnits.hours(3), RoundEngine.medianResponseMicros(round))
    }

    @Test fun `round validation catches guest reviewer`() {
        val round =
            Fixtures.round().copy(
                participants =
                    listOf(
                        RoundParticipant(Fixtures.guest, Role.GUEST, required = true),
                    ),
            )
        assertTrue(RoundEngine.validate(round).isNotEmpty())
        assertTrue(RoundEngine.validate(Fixtures.round()).isEmpty())
    }

    // -- gates ---------------------------------------------------------------

    private fun context(
        blockers: Int = 0,
        crs: Int = 0,
        hash: String = "hash-v1",
    ) = GateContext(hash, Fixtures.T0, openBlockers = blockers, openChangeRequests = crs)

    @Test fun `all required gate`() {
        var gate = GatePolicies.clientApproval(GateId("g1"), Fixtures.client, Fixtures.editor)
        var outcome = GateEvaluator.evaluate(gate, context())
        assertEquals(GateStatus.PENDING, outcome.status)
        assertEquals(2, outcome.missingApprovers.size)

        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.client, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        outcome = GateEvaluator.evaluate(gate, context())
        assertEquals(GateStatus.PENDING, outcome.status)
        assertEquals(listOf(Fixtures.editor), outcome.missingApprovers)
        assertEquals(500, outcome.progressPermille)

        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.editor, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        outcome = GateEvaluator.evaluate(gate, context())
        assertTrue(outcome.passed)
        assertEquals(1000, outcome.progressPermille)
    }

    @Test fun `stale version approvals do not count`() {
        var gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertTrue(GateEvaluator.evaluate(gate, context(hash = "hash-v1")).passed)
        assertFalse(GateEvaluator.evaluate(gate, context(hash = "hash-v2")).passed)
        assertEquals(1, gate.staleApprovals("hash-v2").size)
    }

    @Test fun `blockers and change requests block a met quorum`() {
        var gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertEquals(GateStatus.BLOCKED, GateEvaluator.evaluate(gate, context(blockers = 1)).status)
        assertEquals(GateStatus.BLOCKED, GateEvaluator.evaluate(gate, context(crs = 2)).status)
        val lax = gate.copy(blockOnOpenBlockers = false, blockOnChangeRequests = false)
        assertTrue(GateEvaluator.evaluate(lax, context(blockers = 3, crs = 3)).passed)
    }

    @Test fun `rejection fails and expiry wins`() {
        var gate =
            GatePolicies.team(
                GateId("g"),
                listOf(
                    Fixtures.reviewer to Role.REVIEWER,
                    Fixtures.client to Role.REVIEWER,
                    Fixtures.editor to Role.EDITOR,
                ),
            )
        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.client, GateDecision.REJECTED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertEquals(GateStatus.FAILED, GateEvaluator.evaluate(gate, context()).status)

        val expiring =
            GatePolicies
                .solo(GateId("g2"), Fixtures.owner)
                .copy(expiresAtMicros = Fixtures.T0 - 1)
        assertEquals(GateStatus.EXPIRED, GateEvaluator.evaluate(expiring, context()).status)
    }

    @Test fun `majority quorum and weighted math`() {
        var team =
            GatePolicies.team(
                GateId("t"),
                listOf(
                    Fixtures.reviewer to Role.REVIEWER,
                    Fixtures.client to Role.REVIEWER,
                    Fixtures.editor to Role.EDITOR,
                ),
            )
        team =
            team
                .withApproval(ApprovalRecord(Fixtures.reviewer, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertFalse(GateEvaluator.evaluate(team, context()).passed)
        team =
            team
                .withApproval(ApprovalRecord(Fixtures.client, GateDecision.APPROVED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertTrue(GateEvaluator.evaluate(team, context()).passed)

        val legal = GatePolicies.legalWeighted(GateId("l"), Fixtures.owner, listOf(Fixtures.editor))
        val legalOnly =
            legal
                .withApproval(
                    ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0, "hash-v1"),
                ).valueOrNull()!!
        assertFalse(GateEvaluator.evaluate(legalOnly, context()).passed) // 3 < 5
        val both =
            legalOnly
                .withApproval(
                    ApprovalRecord(Fixtures.editor, GateDecision.APPROVED, Fixtures.T0, "hash-v1"),
                ).valueOrNull()!!
        assertTrue(GateEvaluator.evaluate(both, context()).passed) // 3+2 = 5
    }

    @Test fun `latest decision per approver wins`() {
        var gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.owner, GateDecision.CHANGES_REQUESTED, Fixtures.T0, "hash-v1"))
                .valueOrNull()!!
        assertEquals(GateStatus.FAILED, GateEvaluator.evaluate(gate, context()).status)
        gate =
            gate
                .withApproval(ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0 + 10, "hash-v1"))
                .valueOrNull()!!
        assertTrue(GateEvaluator.evaluate(gate, context()).passed)
    }

    @Test fun `non approver cannot approve and chain evaluation`() {
        val gate = GatePolicies.solo(GateId("g"), Fixtures.owner)
        assertTrue(
            gate.withApproval(
                ApprovalRecord(Fixtures.guest, GateDecision.APPROVED, Fixtures.T0, "hash-v1"),
            ) is Outcome.Err,
        )
        val approved =
            gate
                .withApproval(
                    ApprovalRecord(Fixtures.owner, GateDecision.APPROVED, Fixtures.T0, "hash-v1"),
                ).valueOrNull()!!
        val pending = GatePolicies.solo(GateId("g2"), Fixtures.editor)
        val chain = GateEvaluator.evaluateChain(listOf(approved, pending), context())
        assertFalse(chain.passed)
        assertEquals(GateId("g2"), chain.firstBlockingGate)
        assertEquals(listOf(Fixtures.editor), GateEvaluator.nudges(pending, "hash-v1"))
    }

    @Test fun `gate config validation`() {
        assertThrows(IllegalArgumentException::class.java) {
            ApprovalGate(
                GateId("x"),
                "x",
                GateKind.QUORUM_N,
                listOf(Approver(Fixtures.owner, Role.OWNER)),
                threshold = 5,
            )
        }
        val vacuous =
            ApprovalGate(
                GateId("x"),
                "x",
                GateKind.ALL_REQUIRED,
                listOf(Approver(Fixtures.owner, Role.OWNER, required = false)),
            )
        assertTrue(GatePolicies.validate(vacuous).isNotEmpty())
    }
}
