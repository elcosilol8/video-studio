package com.rotalex.videostudio.core.engine.collab

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class NotificationsTest {
    private fun notification(
        id: String,
        kind: NotificationKind = NotificationKind.REPLY,
        at: Long = Fixtures.T0,
        actor: UserId? = Fixtures.editor,
        recipient: UserId = Fixtures.reviewer,
        thread: String? = "thread-1",
    ) = Notification(
        id = NotificationId(id),
        recipientId = recipient,
        actorId = actor,
        kind = kind,
        createdAtMicros = at,
        videoId = Fixtures.video,
        threadId = thread?.let { ThreadId(it) },
        summary = "update $id",
    )

    @Test fun `quiet hours wrap midnight`() {
        // 22:00-07:00 local, UTC offset 0. T0 chosen at a known minute:
        // build times from a day boundary instead of trusting T0.
        val dayStart = (Fixtures.T0 / TimeUnits.MICROS_PER_DAY) * TimeUnits.MICROS_PER_DAY
        val rule = DigestRule(Fixtures.reviewer, quietStartMinute = 22 * 60, quietEndMinute = 7 * 60)
        assertTrue(rule.inQuietHours(dayStart + TimeUnits.hours(23)))
        assertTrue(rule.inQuietHours(dayStart + TimeUnits.hours(3)))
        assertFalse(rule.inQuietHours(dayStart + TimeUnits.hours(12)))
        assertFalse(rule.inQuietHours(dayStart + TimeUnits.hours(7)))
        val ends = rule.quietEndsAt(dayStart + TimeUnits.hours(23))
        assertEquals(dayStart + TimeUnits.days(1) + TimeUnits.hours(7), ends)
    }

    @Test fun `quiet hours respect utc offset`() {
        val dayStart = (Fixtures.T0 / TimeUnits.MICROS_PER_DAY) * TimeUnits.MICROS_PER_DAY
        // UTC-3 (Argentina): 02:00 UTC is 23:00 local previous day.
        val rule =
            DigestRule(
                Fixtures.reviewer,
                quietStartMinute = 22 * 60,
                quietEndMinute = 7 * 60,
                utcOffsetMinutes = -180,
            )
        assertTrue(rule.inQuietHours(dayStart + TimeUnits.hours(2)))
        assertFalse(rule.inQuietHours(dayStart + TimeUnits.hours(15))) // 12:00 local
        assertEquals(23 * 60, rule.localMinuteOfDay(dayStart + TimeUnits.hours(2)))
    }

    @Test fun `routing decisions`() {
        val rule = DigestRule(Fixtures.reviewer, windowMinutes = 60)
        val normal = NotificationRouter.plan(notification("n1"), rule, Fixtures.T0)
        assertEquals(DeliveryDecision.DIGEST, normal.decision)
        assertEquals(Fixtures.T0 + TimeUnits.minutes(60), normal.deliverAtMicros)

        val urgent =
            NotificationRouter.plan(
                notification("n2", NotificationKind.DEADLINE_SOON),
                rule,
                Fixtures.T0,
            )
        assertEquals(DeliveryDecision.IMMEDIATE, urgent.decision)

        val own =
            NotificationRouter.plan(
                notification("n3", actor = Fixtures.reviewer),
                rule,
                Fixtures.T0,
            )
        assertEquals(DeliveryDecision.SUPPRESSED, own.decision)

        val muted = DigestRule(Fixtures.reviewer, mutedKinds = setOf(NotificationKind.REPLY))
        assertEquals(
            DeliveryDecision.SUPPRESSED,
            NotificationRouter.plan(notification("n4"), muted, Fixtures.T0).decision,
        )

        val immediate = DigestRule(Fixtures.reviewer, windowMinutes = 0)
        assertEquals(
            DeliveryDecision.IMMEDIATE,
            NotificationRouter.plan(notification("n5"), immediate, Fixtures.T0).decision,
        )
    }

    @Test fun `quiet deferral and urgent breakthrough`() {
        val dayStart = (Fixtures.T0 / TimeUnits.MICROS_PER_DAY) * TimeUnits.MICROS_PER_DAY
        val night = dayStart + TimeUnits.hours(23)
        val rule = DigestRule(Fixtures.reviewer, quietStartMinute = 22 * 60, quietEndMinute = 7 * 60)
        val deferred = NotificationRouter.plan(notification("n1", at = night), rule, night)
        assertEquals(DeliveryDecision.DEFER_QUIET, deferred.decision)
        assertEquals(dayStart + TimeUnits.days(1) + TimeUnits.hours(7), deferred.deliverAtMicros)

        val urgent =
            NotificationRouter.plan(
                notification("n2", NotificationKind.CONFLICT, at = night),
                rule,
                night,
            )
        assertEquals(DeliveryDecision.IMMEDIATE, urgent.decision)

        val strict = rule.copy(urgentBreaksQuiet = false)
        assertEquals(
            DeliveryDecision.DEFER_QUIET,
            NotificationRouter
                .plan(
                    notification("n3", NotificationKind.CONFLICT, at = night),
                    strict,
                    night,
                ).decision,
        )
    }

    @Test fun `digest due by window batch and urgent`() {
        val rule = DigestRule(Fixtures.reviewer, windowMinutes = 60, minBatchToFlush = 3)
        val one = listOf(notification("n1"))
        assertNull(DigestEngine.buildIfDue(one, rule, Fixtures.T0 + TimeUnits.minutes(30)))
        val byWindow = DigestEngine.buildIfDue(one, rule, Fixtures.T0 + TimeUnits.minutes(61))
        assertNotNull(byWindow)
        assertEquals(1, byWindow!!.notifications.size)

        val three =
            listOf(
                notification("a", thread = "t1"),
                notification("b", thread = "t2"),
                notification("c", thread = "t3"),
            )
        assertNotNull(DigestEngine.buildIfDue(three, rule, Fixtures.T0 + TimeUnits.minutes(1)))

        val urgent = listOf(notification("u", NotificationKind.DEADLINE_SOON, thread = "t9"))
        assertNotNull(DigestEngine.buildIfDue(urgent, rule, Fixtures.T0))
    }

    @Test fun `digest dedupes and renders subject`() {
        val rule = DigestRule(Fixtures.reviewer)
        val pending =
            listOf(
                notification("old", at = Fixtures.T0, thread = "t1"),
                notification("new", at = Fixtures.T0 + 1000, thread = "t1"),
                notification("mention", NotificationKind.MENTION, thread = "t2"),
            )
        val deduped = DigestEngine.dedupe(pending)
        assertEquals(2, deduped.size)
        assertTrue(deduped.any { it.id == NotificationId("new") })

        val digest = DigestEngine.build(deduped, rule, Fixtures.T0)
        assertTrue(digest.subject.contains("2 updates"))
        assertEquals(2, digest.bodyLines.size)
        // Mention (high) sorts before reply (normal).
        assertEquals(NotificationKind.MENTION, digest.notifications.first().kind)
    }

    @Test fun `only mentions mode and channels per kind`() {
        val rule =
            DigestRule(
                Fixtures.reviewer,
                onlyMentionsAndAssignments = true,
                channelsByKind = mapOf(NotificationKind.MENTION to setOf(NotificationChannel.PUSH)),
            )
        assertTrue(rule.accepts(NotificationKind.MENTION))
        assertFalse(rule.accepts(NotificationKind.REPLY))
        assertEquals(setOf(NotificationChannel.PUSH), rule.channelsFor(NotificationKind.MENTION))
        assertEquals(rule.defaultChannels, rule.channelsFor(NotificationKind.ASSIGNED))
    }

    @Test fun `deadline warnings target pending reviewers`() {
        val round = Fixtures.round(deadline = Fixtures.T0 + TimeUnits.hours(2))
        val warnings =
            DigestEngine.deadlineWarnings(
                listOf(round),
                Fixtures.T0,
                TimeUnits.hours(6),
                SequentialIdGenerator(),
            )
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { it.kind == NotificationKind.DEADLINE_SOON })
        assertTrue(warnings.all { it.summary.contains("2h") })
    }

    @Test fun `inbox unread mark read prune`() {
        val inbox = NotificationInbox()
        assertTrue(inbox.add(notification("n1")))
        assertFalse(inbox.add(notification("n1")))
        inbox.add(notification("n2", NotificationKind.MENTION, thread = "t2"))
        inbox.add(notification("n3", recipient = Fixtures.client, thread = "t3"))
        assertEquals(2, inbox.unreadCount(Fixtures.reviewer))
        assertEquals(1, inbox.unreadByKind(Fixtures.reviewer)[NotificationKind.MENTION])
        // High priority first.
        assertEquals(NotificationId("n2"), inbox.unreadFor(Fixtures.reviewer).first().id)
        assertTrue(inbox.markRead(NotificationId("n2"), Fixtures.T0 + 1))
        assertEquals(1, inbox.markAllRead(Fixtures.reviewer, Fixtures.T0 + 2))
        assertEquals(0, inbox.unreadCount(Fixtures.reviewer))
        val pruned = inbox.prune(Fixtures.T0 + TimeUnits.days(40), TimeUnits.days(30))
        assertEquals(2, pruned)
        assertEquals(1, inbox.size())
    }

    @Test fun `invalid digest rules rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            DigestRule(Fixtures.reviewer, quietStartMinute = 100)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DigestRule(Fixtures.reviewer, windowMinutes = 2000)
        }
        assertThrows(IllegalArgumentException::class.java) {
            DigestRule(Fixtures.reviewer, utcOffsetMinutes = 900)
        }
    }
}
