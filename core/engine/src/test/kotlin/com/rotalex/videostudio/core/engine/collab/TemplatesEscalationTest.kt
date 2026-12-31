package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TemplatesEscalationTest {
    @Test fun `checklist templates per kind`() {
        val reel = ChecklistTemplates.forKind(VideoKind.REEL).map { it.id }
        assertTrue("hook" in reel && "captions" in reel && "audio" in reel)
        assertFalse("brand" in reel)
        val combined = ChecklistTemplates.combinedChecklist(VideoKind.REEL)
        assertEquals(combined.map { it.id }.distinct().size, combined.size)
        assertTrue(ChecklistTemplates.audio.markdown().contains("- [ ]"))
    }

    @Test fun `round blueprints`() {
        assertEquals(RoundBlueprints.reelReview, RoundBlueprints.suggestedFor(VideoKind.SHORT))
        assertEquals(RoundBlueprints.clientReview, RoundBlueprints.suggestedFor(VideoKind.AD))
        val qa = RoundBlueprints.finalQa
        assertEquals(Fixtures.T0 + TimeUnits.hours(12), qa.deadlineFrom(Fixtures.T0))
        assertTrue(qa.checklist().size > 10)
        assertThrows(IllegalArgumentException::class.java) {
            RoundBlueprint("x", "x", "", 1, GateKind.ANY_ONE, listOf("nope"))
        }
    }

    @Test fun `sla policies`() {
        val cr =
            ChangeRequest(
                id = ChangeRequestId("cr"),
                videoId = Fixtures.video,
                title = "t",
                severity = Severity.BLOCKER,
                reporterId = Fixtures.reviewer,
                createdAtMicros = Fixtures.T0,
            )
        assertFalse(SlaPolicy.standard.isBreached(cr, Fixtures.T0 + TimeUnits.hours(7)))
        assertTrue(SlaPolicy.strict.isBreached(cr, Fixtures.T0 + TimeUnits.hours(3)))
        assertFalse(SlaPolicy.relaxed.isBreached(cr, Fixtures.T0 + TimeUnits.hours(20)))
    }

    @Test fun `escalation levels by elapsed fraction`() {
        val policy = EscalationPolicy()
        assertEquals(EscalationLevel.NONE, policy.levelFor(100))
        assertEquals(EscalationLevel.REMIND, policy.levelFor(500))
        assertEquals(EscalationLevel.ESCALATE_ASSIGNEE_MANAGER, policy.levelFor(950))
        assertEquals(EscalationLevel.ESCALATE_OWNER, policy.levelFor(1300))
        assertEquals(EscalationLevel.AUTO_EXPIRE, policy.levelFor(2500))
        assertEquals(500, EscalationEngine.elapsedPermille(0, 1000, 500))
    }

    @Test fun `round escalation respects cooldown and pending`() {
        val policy = EscalationPolicy()
        val round = Fixtures.round(deadline = Fixtures.T0 + TimeUnits.hours(10))
        val halfway = Fixtures.T0 + TimeUnits.hours(6)
        val action = EscalationEngine.forRound(round, policy, halfway, Fixtures.owner)
        assertNotNull(action)
        assertEquals(EscalationLevel.REMIND, action!!.level)
        assertEquals(2, action.notifyUsers.size)
        // Cooldown suppresses repeat reminders.
        assertNull(
            EscalationEngine.forRound(
                round,
                policy,
                halfway,
                Fixtures.owner,
                lastReminderAtMicros = halfway - TimeUnits.hours(1),
            ),
        )
        // Early: nothing.
        assertNull(EscalationEngine.forRound(round, policy, Fixtures.T0 + TimeUnits.hours(1)))
        // Overdue past owner threshold escalates to owner.
        val late =
            EscalationEngine.forRound(
                round,
                policy,
                Fixtures.T0 + TimeUnits.hours(14),
                Fixtures.owner,
            )
        assertEquals(EscalationLevel.ESCALATE_OWNER, late!!.level)
        assertTrue(Fixtures.owner in late.notifyUsers)
    }

    @Test fun `blocker change requests escalate earlier`() {
        val policy = EscalationPolicy()
        val blocker =
            ChangeRequest(
                id = ChangeRequestId("b"),
                videoId = Fixtures.video,
                title = "boom",
                severity = Severity.BLOCKER,
                reporterId = Fixtures.reviewer,
                assigneeId = Fixtures.editor,
                createdAtMicros = Fixtures.T0,
            )
        // 40% of 8h SLA: normal would be NONE, blocker adjustment pushes to REMIND.
        val action =
            EscalationEngine.forChangeRequest(
                blocker,
                policy,
                Fixtures.T0 + TimeUnits.hours(3) + TimeUnits.minutes(12),
            )
        assertNotNull(action)
        assertEquals(EscalationLevel.REMIND, action!!.level)
    }

    @Test fun `sweep sorts severe first and converts to notifications`() {
        val policy = EscalationPolicy()
        val round = Fixtures.round(deadline = Fixtures.T0 + TimeUnits.hours(10))
        val stale = Fixtures.thread(id = "stale", createdAt = Fixtures.T0 - TimeUnits.days(20))
        val actions =
            EscalationEngine.sweep(
                listOf(round),
                emptyList(),
                listOf(stale),
                policy,
                Fixtures.T0 + TimeUnits.hours(14),
                Fixtures.owner,
            )
        assertTrue(actions.isNotEmpty())
        assertEquals(EscalationLevel.ESCALATE_OWNER, actions.first().level)
        val notifications =
            EscalationEngine.toNotifications(
                actions,
                Fixtures.T0,
                SequentialIdGenerator(),
            )
        assertTrue(notifications.any { it.priority == Priority.URGENT })
    }

    @Test fun `next escalation instant`() {
        val policy = EscalationPolicy()
        val round = Fixtures.round(deadline = Fixtures.T0 + TimeUnits.hours(10))
        val next = EscalationEngine.nextEscalationAt(listOf(round), policy, Fixtures.T0)
        assertEquals(Fixtures.T0 + TimeUnits.hours(5), next)
        assertNull(
            EscalationEngine.nextEscalationAt(
                listOf(round),
                policy,
                Fixtures.T0 + TimeUnits.days(30),
            ),
        )
    }

    // -- access control ---------------------------------------------------------

    @Test fun `share link lifecycle`() {
        val store = ShareLinkStore()
        val created =
            store.create(
                Fixtures.video,
                Fixtures.owner,
                ShareScope.COMMENT,
                Fixtures.T0,
                tokenEntropy = "0123456789abcdef-entropy",
                expiresAtMicros = Fixtures.T0 + TimeUnits.days(7),
                maxUses = 2,
            )
        assertFalse(created.link.tokenHash.contains(created.rawToken))
        val redeemed = store.redeem(created.rawToken, Fixtures.T0 + 1)
        assertTrue(redeemed.isOk)
        assertEquals(1, redeemed.valueOrNull()!!.uses)
        assertTrue(store.redeem(created.rawToken, Fixtures.T0 + 2).isOk)
        // Use limit reached.
        assertTrue(store.redeem(created.rawToken, Fixtures.T0 + 3) is Outcome.Err)
        // Wrong token.
        val other =
            store.create(
                Fixtures.video,
                Fixtures.owner,
                ShareScope.VIEW,
                Fixtures.T0,
                tokenEntropy = "fedcba9876543210-entropy",
            )
        assertTrue(store.redeem(other.link.id + ".wrong", Fixtures.T0) is Outcome.Err)
        // Expiry and revocation.
        assertTrue(store.redeem(other.rawToken, Fixtures.T0 + TimeUnits.days(30)).isOk)
        assertTrue(store.revoke(other.link.id))
        assertTrue(store.redeem(other.rawToken, Fixtures.T0) is Outcome.Err)
        assertEquals(0, store.activeLinks(Fixtures.video, Fixtures.T0).size)
    }

    @Test fun `access resolution picks strongest and honours mute`() {
        val link =
            ShareLink(
                "l1",
                Fixtures.video,
                "hash",
                ShareScope.EDIT,
                Fixtures.owner,
                Fixtures.T0,
            )
        val viewer = Participant(Fixtures.reviewer, "R", Role.VIEWER)
        assertEquals(Role.EDITOR, AccessResolver.resolve(viewer, link)!!.role)
        val muted = viewer.copy(role = Role.EDITOR, muted = true)
        assertEquals(Role.VIEWER, AccessResolver.resolveWithMute(muted, link)!!.role)
        assertNull(AccessResolver.resolve(null, null))
        assertTrue(ShareLinkStore.constantTimeEquals("abc", "abc"))
        assertFalse(ShareLinkStore.constantTimeEquals("abc", "abd"))
        assertFalse(ShareLinkStore.constantTimeEquals("abc", "abcd"))
    }
}
