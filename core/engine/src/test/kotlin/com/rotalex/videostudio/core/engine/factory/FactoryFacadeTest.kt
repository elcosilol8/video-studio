package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FactoryFacadeTest {
    private val now = TestFixtures.NOW

    @Test
    fun `bootstrap creates scaffolding starters and onboarding`() {
        val factory = FactoryFacade(seed = 42L)
        val result =
            factory.bootstrapAccount(
                "owner@example.com",
                "Owner",
                "Hazlo Ahora",
                AccountKind.TEAM,
                PlanTier.STUDIO,
                now,
            )
        assertEquals(1, result.projects.size)
        assertTrue(result.starterTemplatesInstalled >= 40)
        assertTrue(result.onboardingPlan.isNotEmpty())
        assertTrue(factory.catalog.foldersOf(result.account.id).isNotEmpty())
        val health = factory.health()
        assertTrue(health.healthy, health.describe())
        assertEquals(1, health.accountCount)
        assertTrue(health.searchDocuments > 0)
        assertEquals(1, factory.inbox.unreadCount(result.owner.id))
    }

    @Test
    fun `bootstrap on free plan caps starter templates at quota`() {
        val factory = FactoryFacade(seed = 43L)
        val result =
            factory.bootstrapAccount(
                "free@example.com",
                "Free",
                "Cuenta gratis",
                AccountKind.PERSONAL,
                PlanTier.FREE,
                now,
            )
        val limit = PlanCatalog.definition(PlanTier.FREE).maxTemplates
        assertEquals(limit, result.starterTemplatesInstalled)
        assertEquals(
            limit,
            factory.catalog.templatesOf(result.account.id).size,
        )
    }

    @Test
    fun `end to end factory flow`() {
        val factory = FactoryFacade(seed = 44L)
        val boot =
            factory.bootstrapAccount(
                "owner@example.com",
                "Owner",
                "Estudio",
                AccountKind.AGENCY,
                PlanTier.AGENCY,
                now,
            )
        val accountId = boot.account.id
        val ownerId = boot.owner.id
        // Invite an editor, who creates a video from a starter template.
        val (_, token) =
            factory.accountService.inviteMember(
                accountId,
                ownerId,
                "editor@example.com",
                Role.EDITOR,
                nowEpochSec = now,
            )
        val editor =
            factory.accountService.acceptInvitation(
                token,
                "editor@example.com",
                "Editora",
                now + 60,
            )
        val template =
            factory.catalog
                .templatesOf(accountId)
                .first { it.slug == "pas-story" }
        val project = boot.projects.first()
        val (video, _) =
            factory.catalogService.createVideoFromTemplate(
                accountId,
                editor.userId,
                project.id,
                template.id,
                mapOf("title" to "Dejá de postergar"),
                now + 120,
            )
        // Review by owner, then publish path.
        val review =
            ReviewRequest(
                id = factory.ids.next(IdKind.REVIEW),
                accountId = accountId,
                videoId = video.id,
                versionId = video.currentVersionId!!,
                requestedByUserId = editor.userId,
                reviewerUserIds = setOf(ownerId),
                createdAtEpochSec = now + 180,
            )
        factory.catalog.saveReview(review)
        val approved = review.approve(ownerId, now + 240, "ok")
        factory.catalog.saveReview(approved)
        assertEquals(ReviewStatus.APPROVED, approved.status)
        factory.catalogService.transitionVideo(
            accountId,
            editor.userId,
            video.id,
            VideoStatus.RENDERING,
            now + 300,
        )
        factory.catalogService.transitionVideo(
            accountId,
            editor.userId,
            video.id,
            VideoStatus.READY,
            now + 360,
        )
        val published =
            factory.catalogService.transitionVideo(
                accountId,
                editor.userId,
                video.id,
                VideoStatus.APPROVED,
                now + 420,
            )
        assertEquals(VideoStatus.APPROVED, published.status)
        // Search, overview, maintenance, switcher all agree.
        val found =
            factory.catalogService.search(
                accountId,
                SearchQuery(text = "postergar", accountId = accountId),
                now + 500,
            )
        assertEquals(1, found.totalMatches)
        val overview = factory.catalogService.overview(accountId, now + 500)
        assertEquals(1, overview.counts["videos"])
        val maintenance = factory.maintenance(accountId, now + 500)
        assertEquals(0, maintenance.expiredReservations)
        assertEquals(1, factory.accountSwitcher(ownerId).size)
        val access = factory.accessReview(accountId, now + 500)
        assertEquals(2, access.members.size)
        assertTrue(factory.health().healthy)
    }

    @Test
    fun `deterministic bootstrap with same seed`() {
        fun run(): String {
            val factory = FactoryFacade(seed = 99L)
            val result =
                factory.bootstrapAccount(
                    "a@example.com",
                    "A",
                    "Cuenta",
                    AccountKind.PERSONAL,
                    PlanTier.CREATOR,
                    now,
                )
            return result.account.id + "|" + result.owner.id + "|" +
                result.projects.first().id
        }
        assertEquals(run(), run())
    }
}
