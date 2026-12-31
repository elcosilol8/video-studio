package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuditRatePolicyTest {
    private val now = TestFixtures.NOW

    @Test
    fun `audit hash chain verifies and detects tampering`() {
        val audit = AuditLog(IdFactory(71L))
        repeat(5) { index ->
            audit.record(
                "acc_test",
                "usr_a",
                category = AuditCategory.VIDEO,
                action = "video.created",
                resourceId = "vid_$index",
                summary = "Video $index",
                atEpochSec = now + index,
            )
        }
        assertEquals(-1, audit.verifyChain())
        val tampered = audit.all().toMutableList()
        tampered[2] = tampered[2].copy(summary = "edited history")
        assertFalse(tampered[2].verifyHash())
        val queried =
            audit.query(
                AuditLog.AuditQuery(
                    accountId = "acc_test",
                    category = AuditCategory.VIDEO,
                    limit = 3,
                ),
            )
        assertEquals(3, queried.size)
        assertEquals("vid_4", queried[0].resourceId)
        val csv = audit.exportCsv("acc_test")
        assertTrue(csv.lines().size >= 6)
        assertEquals(
            mapOf(AuditCategory.VIDEO to 5),
            audit.countByCategory("acc_test"),
        )
    }

    @Test
    fun `audit prune keeps checkpoint`() {
        val audit = AuditLog(IdFactory(72L))
        repeat(4) { index ->
            audit.record(
                "acc_test",
                "usr_a",
                category = AuditCategory.ACCOUNT,
                action = "account.updated",
                resourceId = null,
                summary = "update $index",
                atEpochSec = now + index * 86_400L,
            )
        }
        val (removed, checkpoint) = audit.pruneBefore(now + 2 * 86_400L)
        assertEquals(2, removed)
        assertEquals(2, audit.size())
        assertTrue(checkpoint.length == 16)
    }

    @Test
    fun `token bucket refill and retry`() {
        val bucket =
            TokenBucket(
                capacity = 10,
                refillPerSecond = 1.0,
                lastRefillEpochSec = now,
            )
        repeat(10) {
            assertTrue(bucket.tryAcquire(1, now).allowed)
        }
        val denied = bucket.tryAcquire(1, now)
        assertFalse(denied.allowed)
        assertEquals(1L, denied.retryAfterSec)
        assertTrue(bucket.tryAcquire(1, now + 5).allowed)
        assertEquals(4.0, bucket.available(now + 5), 0.001)
    }

    @Test
    fun `sliding window limiter`() {
        val limiter = SlidingWindowLimiter(maxEvents = 3, windowSec = 60)
        assertTrue(limiter.tryAcquire(now))
        assertTrue(limiter.tryAcquire(now + 10))
        assertTrue(limiter.tryAcquire(now + 20))
        assertFalse(limiter.tryAcquire(now + 30))
        assertEquals(30L, limiter.retryAfterSec(now + 30))
        assertTrue(limiter.tryAcquire(now + 61))
        assertEquals(3, limiter.count(now + 61))
    }

    @Test
    fun `rate limiter registry per plan`() {
        val registry =
            RateLimiterRegistry.forPlan(
                PlanCatalog.definition(PlanTier.FREE),
            )
        val key = RateLimiterRegistry.key("acc", "usr", "render")
        repeat(120) {
            assertTrue(registry.tryAcquire(key, 1, now).allowed)
        }
        assertFalse(registry.tryAcquire(key, 1, now).allowed)
        assertTrue(registry.activeKeys().contains(key))
        assertEquals(1, registry.evictIdle(now + 10_000))
    }

    @Test
    fun `backoff schedule`() {
        assertEquals(listOf(1L, 2L, 4L, 8L, 16L), Backoff.schedule(5))
        assertEquals(300L, Backoff.delaySec(20))
        val jittered = Backoff.delayWithJitterSec(3, SeededRandom(1L))
        assertTrue(jittered in 8..12)
    }

    @Test
    fun `notification preferences quiet hours and digest`() {
        val prefs =
            NotificationPreferences(
                userId = "usr_a",
                quietHoursStart = 22,
                quietHoursEnd = 8,
                timezoneOffsetMinutes = -180,
            )
        // NOW is 2027-01-15T08:00Z -> 05:00 in Buenos Aires: quiet.
        assertTrue(prefs.inQuietHours(now))
        assertEquals(
            setOf(NotificationChannel.IN_APP),
            prefs.channelsFor(NotificationKind.RENDER_COMPLETED, now),
        )
        // Urgent kinds bypass quiet hours.
        assertTrue(
            prefs
                .channelsFor(NotificationKind.PAYMENT_FAILED, now)
                .contains(NotificationChannel.EMAIL),
        )
        val disabled = prefs.withKind(NotificationKind.RENDER_COMPLETED, false)
        assertFalse(disabled.isEnabled(NotificationKind.RENDER_COMPLETED))
        val digest = prefs.withKind(NotificationKind.WEEKLY_DIGEST, true)
        assertTrue(digest.isEnabled(NotificationKind.WEEKLY_DIGEST))
        assertTrue(digest.nextDigestAt(now) > now)
    }

    @Test
    fun `notification inbox`() {
        val ids = IdFactory(73L)
        val inbox = NotificationInbox()
        repeat(3) { index ->
            inbox.add(
                FactoryNotification(
                    id = ids.next(IdKind.NOTIFICATION),
                    accountId = "acc_test",
                    userId = "usr_a",
                    kind = NotificationKind.RENDER_COMPLETED,
                    title = "Listo $index",
                    body = "ok",
                    createdAtEpochSec = now + index,
                ),
            )
        }
        assertEquals(3, inbox.unreadCount("usr_a"))
        assertEquals(3, inbox.markAllRead("usr_a", now + 100))
        assertEquals(0, inbox.unreadCount("usr_a"))
        assertEquals(
            mapOf(NotificationKind.RENDER_COMPLETED to 3),
            inbox.digestSummary("usr_a", now - 10),
        )
    }

    @Test
    fun `webhook signing and delivery retry`() {
        val payload =
            WebhookSigner.payload(
                WebhookEventType.VIDEO_PUBLISHED,
                "acc_test",
                "vid_1",
                now,
                mapOf("title" to "Hola"),
            )
        val signature = WebhookSigner.sign("secret", now, payload)
        assertTrue(
            WebhookSigner.verify("secret", now, payload, signature, now + 60),
        )
        assertFalse(
            WebhookSigner.verify("secret", now, payload, signature, now + 10_000),
        )
        assertFalse(
            WebhookSigner.verify("wrong", now, payload, signature, now),
        )
        val delivery =
            WebhookDelivery(
                id = "dlv_1",
                endpointId = "wh_1",
                event = WebhookEventType.VIDEO_PUBLISHED,
                payloadJson = payload,
                attempt = 1,
                scheduledAtEpochSec = now,
                responseStatus = 500,
            )
        assertFalse(delivery.succeeded)
        assertEquals(now + 120, delivery.nextRetryAt())
        val endpoint =
            WebhookEndpoint(
                id = "wh_1",
                accountId = "acc_test",
                url = "https://example.com/hook",
                events = setOf(WebhookEventType.VIDEO_PUBLISHED),
                secretHash = "hash",
                createdByUserId = "usr",
                createdAtEpochSec = now,
            )
        assertTrue(endpoint.shouldDeliver(WebhookEventType.VIDEO_PUBLISHED))
        var failing = endpoint
        repeat(WebhookEndpoint.MAX_FAILURES) {
            failing = failing.recordFailure(now)
        }
        assertTrue(failing.isAutoDisabled())
        assertFalse(failing.shouldDeliver(WebhookEventType.VIDEO_PUBLISHED))
        assertTrue(failing.reenable().shouldDeliver(WebhookEventType.VIDEO_PUBLISHED))
    }

    @Test
    fun `consent ledger and data requests`() {
        val ledger = ConsentLedger()
        ledger.record(
            ConsentRecord(
                "usr_a",
                ConsentKind.TERMS_OF_SERVICE,
                "2026-01",
                true,
                now,
            ),
        )
        assertTrue(
            ledger.hasConsent("usr_a", ConsentKind.TERMS_OF_SERVICE, "2026-01"),
        )
        ledger.record(
            ConsentRecord(
                "usr_a",
                ConsentKind.MARKETING_EMAIL,
                "2026-01",
                false,
                now,
            ),
        )
        assertFalse(ledger.hasConsent("usr_a", ConsentKind.MARKETING_EMAIL))
        assertEquals(
            listOf(ConsentKind.PRIVACY_POLICY),
            ledger.missingConsents(
                "usr_a",
                mapOf(
                    ConsentKind.TERMS_OF_SERVICE to "2026-01",
                    ConsentKind.PRIVACY_POLICY to "2026-01",
                ),
            ),
        )
        val request =
            DataSubjectRequest(
                id = "dsr_1",
                accountId = "acc_test",
                userId = "usr_a",
                kind = DataRequestKind.EXPORT,
                receivedAtEpochSec = now,
            )
        assertFalse(request.isOverdue(now + 10 * 86_400L))
        assertTrue(request.isOverdue(now + 31 * 86_400L))
        assertFalse(request.complete(now).isOverdue(now + 60 * 86_400L))
    }

    @Test
    fun `sso config and scim sync plan`() {
        val sso =
            SsoConfiguration(
                accountId = "acc_test",
                protocol = "oidc",
                issuerUrl = "https://idp.example.com",
                clientId = "client",
                emailDomains = setOf("example.com"),
                groupRoleMapping = mapOf("editors" to Role.EDITOR),
            )
        assertTrue(sso.coversEmail("a@example.com"))
        assertFalse(sso.coversEmail("a@other.com"))
        assertEquals(Role.EDITOR, sso.roleForGroups(setOf("editors")))
        assertEquals(Role.CREATOR, sso.roleForGroups(setOf("unknown")))

        val ids = IdFactory(74L)
        val owner =
            UserProfile(
                id = ids.next(IdKind.USER),
                email = "owner@example.com",
                displayName = "Owner",
                createdAtEpochSec = now,
            )
        val gone =
            UserProfile(
                id = ids.next(IdKind.USER),
                email = "gone@example.com",
                displayName = "Gone",
                createdAtEpochSec = now,
            )
        val memberships =
            listOf(
                TestFixtures.membership(ids, "acc_test", owner.id, Role.OWNER),
                TestFixtures.membership(ids, "acc_test", gone.id, Role.CREATOR),
            )
        val plan =
            ScimSync.plan(
                scimUsers =
                    listOf(
                        ScimUser("ext1", "owner@example.com", "Owner", true),
                        ScimUser("ext2", "new@example.com", "New", true),
                    ),
                memberships = memberships,
                usersById = mapOf(owner.id to owner, gone.id to gone),
                sso = sso,
            )
        assertEquals(1, plan.toCreate.size)
        assertEquals(1, plan.toDeactivate.size)
        assertEquals(gone.id, plan.toDeactivate[0].userId)
    }

    @Test
    fun `regions catalog`() {
        val argentina = Regions.byCode("AR")!!
        assertEquals("es-AR", argentina.defaultLocale)
        assertEquals(-180, argentina.timezoneOffsetMinutes)
        assertTrue(Regions.spanishSpeaking().size >= 10)
        assertEquals(argentina, Regions.byLocale("es-ar"))
    }
}
