package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionsMarketplaceTest {
    private val now = TestFixtures.NOW

    @Test
    fun `session issue rotate and reuse detection`() {
        val ids = IdFactory(81L)
        val rng = SeededRandom(81L)
        val issued =
            SessionService.issue(
                ids,
                rng,
                "usr_a",
                "acc_test",
                SessionKind.WEB,
                now,
                deviceLabel = "Chrome",
            )
        assertTrue(issued.session.isActive(now))
        assertTrue(issued.session.matchesToken(issued.rawToken))
        val rotated =
            SessionService.rotate(
                issued.session,
                issued.rawRefreshToken,
                rng,
                now + 3600,
            )
        assertEquals(1, rotated.session.rotationCount)
        assertThrows(FactoryException::class.java) {
            SessionService.rotate(
                rotated.session,
                issued.rawRefreshToken,
                rng,
                now + 7200,
            )
        }
        val elevated = rotated.session.elevate(now + 7200)
        assertTrue(elevated.isElevated(now + 7300))
        assertFalse(elevated.isElevated(now + 7200 + 16 * 60))
        assertFalse(rotated.session.revoke().isActive(now))
    }

    @Test
    fun `session cap revokes oldest`() {
        val ids = IdFactory(82L)
        val rng = SeededRandom(82L)
        val sessions =
            (0 until 5).map { index ->
                SessionService
                    .issue(
                        ids,
                        rng,
                        "usr_a",
                        null,
                        SessionKind.WEB,
                        now + index * 100L,
                    ).session
            }
        val capped = SessionService.enforceCap(sessions, "usr_a", 3, now + 1000)
        assertEquals(
            3,
            SessionService.activeSessions(capped, "usr_a", now + 1000).size,
        )
    }

    @Test
    fun `login guard lockout escalates`() {
        val guard = LoginGuard(maxAttempts = 3, windowSec = 900, lockoutSec = 60)
        assertTrue(guard.check("a@example.com", now).allowed)
        guard.recordFailure("a@example.com", now)
        guard.recordFailure("a@example.com", now + 1)
        val locked = guard.recordFailure("a@example.com", now + 2)
        assertFalse(locked.allowed)
        assertFalse(guard.check("a@example.com", now + 30).allowed)
        assertTrue(guard.check("a@example.com", now + 100).allowed)
        guard.recordSuccess("a@example.com")
        assertEquals(0, guard.failuresInWindow("a@example.com", now + 100))
    }

    private fun publicTemplate(
        ids: IdFactory,
        name: String,
        category: TemplateCategory,
        useCount: Int,
        ratingSum: Int,
        ratingCount: Int,
        createdAt: Long = now - 86_400L,
    ): CatalogTemplate =
        CatalogTemplate(
            id = ids.next(IdKind.TEMPLATE),
            accountId = "acc_test",
            name = name,
            slug = TextRules.slugify(name),
            description = "Descripción suficientemente larga para publicar.",
            category = category,
            status = TemplateStatus.PUBLISHED,
            visibility = TemplateVisibility.PUBLIC,
            tags = setOf("uno", "dos"),
            currentVersionId = "tpv_x",
            useCount = useCount,
            ratingSum = ratingSum,
            ratingCount = ratingCount,
            thumbnailAssetId = "ast_x",
            ownerUserId = "usr_a",
            createdAtEpochSec = createdAt,
            updatedAtEpochSec = createdAt,
        )

    @Test
    fun `marketplace ranking and featured diversity`() {
        val ids = IdFactory(83L)
        val templates =
            listOf(
                publicTemplate(ids, "Hook educativo", TemplateCategory.EDUCATION, 500, 450, 100),
                publicTemplate(ids, "Otro hook", TemplateCategory.EDUCATION, 400, 400, 100),
                publicTemplate(ids, "Meme viral", TemplateCategory.MEME, 300, 350, 100),
                publicTemplate(ids, "Sin uso", TemplateCategory.NEWS, 0, 0, 0),
            )
        val ranked = TemplateMarketplace.rank(templates, now)
        assertEquals("Hook educativo", ranked[0].template.name)
        val featured = TemplateMarketplace.featured(templates, now, limit = 3)
        assertEquals(3, featured.size)
        assertTrue(
            featured.map { it.template.category }.distinct().size >= 2,
        )
        val trending =
            TemplateMarketplace.trending(
                templates,
                mapOf(templates[3].id to 100),
                now,
            )
        assertTrue(trending.isNotEmpty())
        assertTrue(
            TemplateMarketplace.publishableProblems(templates[0]).isEmpty(),
        )
        assertTrue(
            TemplateMarketplace.moderationFlags(templates[0], now).isEmpty(),
        )
    }

    @Test
    fun `account health bands`() {
        val healthy =
            AccountHealth.score(
                AccountHealth.Signals(
                    daysSinceLastVideo = 2,
                    videosLast30Days = 30,
                    videosPrevious30Days = 20,
                    activeMembers = 4,
                    totalMembers = 5,
                    quotaFractionUsed = 0.8,
                    paymentFailures = 0,
                    supportTicketsOpen = 0,
                ),
            )
        assertEquals(AccountHealth.HealthBand.HEALTHY, healthy.band)
        val critical =
            AccountHealth.score(
                AccountHealth.Signals(
                    daysSinceLastVideo = 90,
                    videosLast30Days = 0,
                    videosPrevious30Days = 20,
                    activeMembers = 1,
                    totalMembers = 5,
                    quotaFractionUsed = 0.01,
                    paymentFailures = 2,
                    supportTicketsOpen = 4,
                ),
            )
        assertEquals(AccountHealth.HealthBand.CRITICAL, critical.band)
        assertTrue(critical.factors.isNotEmpty())
        assertTrue(critical.score in 0..100)
    }
}
