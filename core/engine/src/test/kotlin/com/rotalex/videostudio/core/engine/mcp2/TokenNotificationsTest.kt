package com.rotalex.videostudio.core.engine.mcp2

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TokenNotificationsTest {
    private val now = 1_700_000_000_000L

    @Test
    fun `issued token verifies once shown and hash only stored`() {
        val store = TokenStore()
        val issued = store.issue("acc_1", "agent_1", "grant_1", "laptop agent", now)
        assertTrue(TokenStore.looksLikeToken(issued.plaintext))
        assertFalse(
            issued.record
                .toJson()
                .canonical()
                .contains(issued.plaintext),
        )
        assertFalse(
            issued.record
                .toJson()
                .canonical()
                .contains(issued.record.tokenHash),
        )
        val verified = store.verify(issued.plaintext, now + 1_000)
        assertTrue(verified.isOk)
        assertEquals(1L, verified.valueOrNull()!!.useCount)
    }

    @Test
    fun `invalid revoked and expired tokens share one error`() {
        val store = TokenStore()
        val issued =
            store.issue(
                "acc_1",
                "agent_1",
                "grant_1",
                "temp",
                now,
                expiresAtMs = now + 10_000,
            )
        val wrong = store.verify("vsf_" + "a".repeat(32) + "_000000", now)
        val expired = store.verify(issued.plaintext, now + 20_000)
        store.revoke(issued.record.id, now)
        val revoked = store.verify(issued.plaintext, now)
        for (outcome in listOf(wrong, expired, revoked)) {
            assertFalse(outcome.isOk)
            assertEquals("invalid_token", outcome.failureOrNull()!!.code)
        }
        assertEquals(null, TokenStore.fromAuthorizationHeader("Basic abc"))
        assertEquals("tok", TokenStore.fromAuthorizationHeader("Bearer tok"))
    }

    @Test
    fun `rotation with grace keeps predecessor briefly`() {
        val store = TokenStore()
        val original = store.issue("acc_1", "agent_1", "grant_1", "agent", now)
        val rotated = store.rotate(original.record.id, now, graceMs = 60_000).getOrThrow()
        assertTrue(store.verify(original.plaintext, now + 30_000).isOk)
        assertFalse(store.verify(original.plaintext, now + 61_000).isOk)
        assertTrue(store.verify(rotated.plaintext, now + 61_000).isOk)
        assertEquals(original.record.id, rotated.record.rotatedFromId)

        val leaked = store.issue("acc_1", "agent_1", "grant_1", "leaked", now)
        store.rotate(leaked.record.id, now, graceMs = 0).getOrThrow()
        assertFalse(store.verify(leaked.plaintext, now).isOk)
    }

    @Test
    fun `hygiene report flags unused and non expiring tokens`() {
        val store = TokenStore()
        store.issue("acc_1", "agent_1", "grant_1", "old", now - 100 * 86_400_000L)
        val report = store.hygieneReport("acc_1", now, idleMs = 30 * 86_400_000L)
        assertEquals(1, report.size)
        val issues = report.first().stringList("issues")!!
        assertTrue("never used" in issues)
        assertTrue("no expiry" in issues)
    }

    @Test
    fun `notification hub routes by account and subscription`() {
        val executor = OperationExecutor()
        val seed = executor.state.seedDemo(now)
        val grantA =
            Grant.forRole(
                "g_a",
                seed.accountId,
                "agent_1",
                PrincipalKind.AI_AGENT,
                Role.VIEWER,
                issuedAtMs = now - 1,
            )
        val grantB =
            Grant.forRole(
                "g_b",
                "acc_other",
                "agent_2",
                PrincipalKind.AI_AGENT,
                Role.VIEWER,
                issuedAtMs = now - 1,
            )
        val sessionA =
            McpSession("ses_a", grantA, now).apply {
                stateReadyForTest(now)
                subscribe("videostudio://videos/${seed.videoId}")
            }
        val sessionB = McpSession("ses_b", grantB, now).apply { stateReadyForTest(now) }
        val hub = NotificationHub()
        val delivered =
            hub.publish(
                FactoryNotification.resourceUpdated(
                    seed.accountId,
                    "videostudio://videos/${seed.videoId}",
                    now,
                ),
                listOf(sessionA, sessionB),
            )
        assertEquals(1, delivered)
        assertEquals(1, hub.drain("ses_a").size)
        assertEquals(0, hub.drain("ses_b").size)

        // Unsubscribed resource updates are not delivered.
        val delivered2 =
            hub.publish(
                FactoryNotification.resourceUpdated(
                    seed.accountId,
                    "videostudio://videos/vid_other",
                    now,
                ),
                listOf(sessionA),
            )
        assertEquals(0, delivered2)
    }

    @Test
    fun `queue sheds droppable before critical`() {
        val queue = NotificationQueue(capacity = 16)
        repeat(16) {
            queue.offer(
                FactoryNotification.progress("acc_1", jStr("tok"), it.toDouble(), 100.0, null, now),
            )
        }
        // Full of droppable progress; a critical event makes room.
        val accepted =
            queue.offer(
                FactoryNotification.approvalDecided(
                    "acc_1",
                    "apr_1",
                    ApprovalStatus.APPROVED,
                    "videos.delete",
                    now,
                ),
            )
        assertTrue(accepted)
        assertEquals(1L, queue.droppedDroppable)
        assertEquals(0L, queue.droppedCritical)
        // A droppable event into a full queue is shed.
        assertFalse(
            queue.offer(
                FactoryNotification.progress("acc_1", jStr("tok"), 99.0, 100.0, null, now),
            ),
        )
    }

    @Test
    fun `progress reporter is monotonic and throttled`() {
        val reporter = ProgressReporter("acc_1", jStr("render_1"), total = 100.0)
        assertTrue(reporter.update(0.0, "start", now) != null)
        assertEquals(null, reporter.update(0.5, null, now + 10)) // too soon, tiny delta
        assertTrue(reporter.update(50.0, "half", now + 1_000) != null)
        assertEquals(null, reporter.update(40.0, "backwards", now + 2_000))
        assertTrue(reporter.update(100.0, "done", now + 2_100) != null)
        assertTrue(reporter.isComplete())
        assertEquals(1.0, reporter.fraction())
    }

    private fun McpSession.stateReadyForTest(nowMs: Long) {
        initialize(
            jObj(
                "protocolVersion" to jStr("2025-06-18"),
                "capabilities" to JsonObject.EMPTY,
                "clientInfo" to jObj("name" to jStr("test"), "version" to jStr("1")),
            ),
            nowMs,
        )
        markReady(nowMs)
    }
}
