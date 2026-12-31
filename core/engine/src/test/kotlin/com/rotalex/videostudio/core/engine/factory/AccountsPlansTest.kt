package com.rotalex.videostudio.core.engine.factory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccountsPlansTest {
    private val now = TestFixtures.NOW

    @Test
    fun `plan catalog is coherent`() {
        val plans = PlanCatalog.all()
        assertEquals(PlanTier.entries.size, plans.size)
        val studio = PlanCatalog.definition(PlanTier.STUDIO)
        assertEquals(Money(3900, "USD"), studio.monthlyPrice)
        assertEquals(Money(39000, "USD"), studio.annualPrice())
        assertTrue(studio.hasFeature(PlanFeature.TEAM_ROLES))
        assertFalse(
            PlanCatalog
                .definition(PlanTier.FREE)
                .hasFeature(PlanFeature.API_ACCESS),
        )
        assertTrue(
            PlanCatalog
                .definition(PlanTier.INTERNAL)
                .hasFeature(PlanFeature.SSO),
        )
    }

    @Test
    fun `cheapest plan for requirements`() {
        val plan =
            PlanCatalog.cheapestFor(
                seats = 5,
                projects = 50,
                features = setOf(PlanFeature.TEAM_ROLES),
            )
        assertNotNull(plan)
        assertEquals(PlanTier.STUDIO, plan!!.tier)
        assertEquals(
            PlanTier.FREE,
            PlanCatalog.cheapestFor(seats = 1, projects = 2)!!.tier,
        )
        assertNull(PlanCatalog.cheapestFor(seats = 10_000))
    }

    @Test
    fun `downgrade blocked by usage`() {
        val usage =
            AccountUsageSnapshot(
                seats = 8,
                projects = 100,
                storageBytes = 10_000_000_000L,
            )
        val assessment =
            PlanCatalog.assessChange(
                PlanTier.STUDIO,
                PlanTier.CREATOR,
                usage,
            )
        assertFalse(assessment.allowed)
        assertFalse(assessment.isUpgrade)
        assertTrue(assessment.blockers.any { it.contains("seats") })
        assertTrue(assessment.lost.contains(PlanFeature.TEAM_ROLES))
        val upgrade =
            PlanCatalog.assessChange(
                PlanTier.CREATOR,
                PlanTier.STUDIO,
                usage,
            )
        assertTrue(upgrade.allowed)
        assertTrue(upgrade.unlocked.contains(PlanFeature.TEAM_ROLES))
        assertEquals(Money(2700, "USD"), upgrade.monthlyDelta)
    }

    @Test
    fun `proration is proportional to remaining period`() {
        val period = TimeWindow(now, now + 30 * 86_400L)
        val half =
            PlanCatalog.proratedCharge(
                PlanTier.CREATOR,
                PlanTier.STUDIO,
                period,
                now + 15 * 86_400L,
            )
        assertEquals(1350L, half.minorUnits)
        val atEnd =
            PlanCatalog.proratedCharge(
                PlanTier.CREATOR,
                PlanTier.STUDIO,
                period,
                period.endEpochSec,
            )
        assertEquals(0L, atEnd.minorUnits)
    }

    @Test
    fun `account lifecycle transitions`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val account = created.account
        assertEquals(AccountStatus.TRIALING, account.status)
        val active = account.transitionTo(AccountStatus.ACTIVE, now + 10)
        assertTrue(active.status.canRender())
        assertThrows(FactoryException::class.java) {
            active.transitionTo(AccountStatus.DELETED, now + 20)
        }
        val suspended =
            active.transitionTo(
                AccountStatus.SUSPENDED,
                now + 30,
                reason = "abuse review",
            )
        assertFalse(suspended.status.canRender())
        assertEquals("abuse review", suspended.suspendedReason)
        val back = suspended.transitionTo(AccountStatus.ACTIVE, now + 40)
        assertNull(back.suspendedReason)
    }

    @Test
    fun `pending deletion schedules and cancels`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val ownerActor =
            world.accounts.actorContext(
                created.account.id,
                created.owner.id,
            )
        val (pending, request) =
            AccountLifecycle.requestDeletion(
                created.account,
                ownerActor,
                now,
                reason = "closing",
            )
        assertEquals(AccountStatus.PENDING_DELETION, pending.status)
        assertEquals(30L, request.daysRemaining(now))
        assertFalse(request.isDue(now))
        assertTrue(request.isDue(now + 31 * 86_400L))
        assertFalse(request.withLegalHold(true).isDue(now + 31 * 86_400L))
        val restored = AccountLifecycle.cancelDeletion(pending, ownerActor, now + 100)
        assertEquals(AccountStatus.ACTIVE, restored.status)
        assertNull(restored.deletionScheduledAtEpochSec)
    }

    @Test
    fun `slug allocator avoids collisions and reserved words`() {
        assertEquals("hazlo-ahora", SlugAllocator.allocate("Hazlo Ahora", emptySet()))
        assertEquals(
            "hazlo-ahora-2",
            SlugAllocator.allocate("Hazlo Ahora", setOf("hazlo-ahora")),
        )
        assertEquals("admin-2", SlugAllocator.allocate("admin", emptySet()))
        assertFalse(SlugAllocator.isAvailable("api", emptySet()))
        assertTrue(SlugAllocator.isAvailable("mi-cuenta", emptySet()))
    }

    @Test
    fun `brand kit contrast checks`() {
        val good = BrandKit()
        assertTrue(good.contrastProblems().isEmpty(), good.contrastProblems().toString())
        val bad = BrandKit(textColor = "#0A1128", backgroundColor = "#0A1128")
        assertTrue(bad.contrastProblems().isNotEmpty())
        assertEquals("#FFC300", good.normalized().accentColor)
        assertThrows(IllegalArgumentException::class.java) {
            BrandKit(primaryColor = "blue")
        }
    }

    @Test
    fun `feature overrides beat plan`() {
        val world = TestFixtures.World()
        val account = world.createAccount(PlanTier.FREE).account
        assertFalse(account.hasFeature(PlanFeature.API_ACCESS))
        val overridden =
            account.copy(
                featureOverrides = mapOf(PlanFeature.API_ACCESS to true),
            )
        assertTrue(overridden.hasFeature(PlanFeature.API_ACCESS))
        val denied =
            world
                .createAccount(
                    PlanTier.STUDIO,
                    email = "two@example.com",
                    name = "Second",
                ).account
                .copy(
                    featureOverrides = mapOf(PlanFeature.API_ACCESS to false),
                )
        assertFalse(denied.hasFeature(PlanFeature.API_ACCESS))
        assertEquals(
            setOf(PlanFeature.API_ACCESS),
            FeatureGate.missing(denied, setOf(PlanFeature.API_ACCESS)),
        )
    }

    @Test
    fun `account service creates owner membership and audit`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        assertEquals(Role.OWNER, created.membership.role)
        assertEquals("hazlo-ahora", created.account.slug)
        assertEquals(1, world.audit.size())
        assertEquals(-1, world.audit.verifyChain())
        val events = world.accounts.drainOutbox()
        assertEquals(1, events.size)
        assertEquals("account.created", events[0].type)
        assertTrue(world.accounts.integrityProblems().isEmpty())
        val overview = world.accountService.overview(created.account.id, now)
        assertEquals(1, overview.memberCount)
        assertEquals(mapOf(Role.OWNER to 1), overview.roleCounts)
    }

    @Test
    fun `duplicate slug gets suffix, duplicate email reuses user`() {
        val world = TestFixtures.World()
        val first = world.createAccount()
        val second =
            world.accountService.createAccount(
                "owner@example.com",
                "Owner User",
                "Hazlo Ahora",
                AccountKind.PERSONAL,
                PlanTier.FREE,
                now,
            )
        assertEquals(first.owner.id, second.owner.id)
        assertEquals("hazlo-ahora-2", second.account.slug)
    }

    @Test
    fun `change plan through service refreshes quotas`() {
        val world = TestFixtures.World()
        val created = world.createAccount(PlanTier.CREATOR)
        val updated =
            world.accountService.changePlan(
                created.account.id,
                created.owner.id,
                PlanTier.STUDIO,
                AccountUsageSnapshot(seats = 2),
                now,
            )
        assertEquals(PlanTier.STUDIO, updated.planTier)
        val engine = world.accountService.quotaEngine(updated)
        assertEquals(200L, engine.limits.limit(QuotaDimension.PROJECTS))
    }

    @Test
    fun `seat accounting and last owner guard`() {
        val world = TestFixtures.World()
        val created = world.createAccount(PlanTier.CREATOR)
        val memberships = world.accounts.membershipsOf(created.account.id)
        assertEquals(1, SeatAccounting.billableCount(memberships))
        assertEquals(
            1,
            SeatAccounting.seatsAvailable(created.account.plan(), memberships),
        )
        val guard =
            SeatAccounting.guardLastOwner(
                memberships,
                created.owner.id,
            )
        assertFalse(guard.isOk)
        assertEquals(FactoryErrorCode.LAST_OWNER, guard.errorOrNull()!!.code)
    }

    @Test
    fun `ownership transfer swaps roles`() {
        val world = TestFixtures.World()
        val created = world.createAccount()
        val member =
            world.addMember(
                created.account.id,
                created.owner.id,
                "member@example.com",
                Role.ADMIN,
            )
        val ownerActor =
            world.accounts.actorContext(
                created.account.id,
                created.owner.id,
            )
        val transfer =
            OwnershipService.initiate(
                world.ids,
                created.account,
                ownerActor,
                member,
                world.accounts.membershipsOf(created.account.id),
                now,
            )
        val outcome =
            OwnershipService.apply(
                transfer,
                created.account,
                world.accounts.membershipsOf(created.account.id),
                now + 100,
            )
        assertEquals(member.userId, outcome.account.ownerUserId)
        val roles = outcome.memberships.associate { it.userId to it.role }
        assertEquals(Role.OWNER, roles[member.userId])
        assertEquals(Role.ADMIN, roles[created.owner.id])
    }

    @Test
    fun `onboarding plan depends on kind and plan`() {
        val personal = OnboardingPlan.stepsFor(AccountKind.PERSONAL, PlanTier.FREE)
        val agency = OnboardingPlan.stepsFor(AccountKind.AGENCY, PlanTier.STUDIO)
        assertTrue(agency.size > personal.size)
        assertTrue(agency.any { it.kind == OnboardingStepKind.INVITE_TEAMMATE })
        assertFalse(personal.any { it.kind == OnboardingStepKind.SET_UP_BILLING })
        var progress = OnboardingProgress("acc_x", startedAtEpochSec = now)
        progress = progress.complete(OnboardingStepKind.CREATE_ACCOUNT, now)
        assertTrue(progress.fraction(personal) > 0.0)
        assertEquals(
            OnboardingStepKind.VERIFY_EMAIL,
            progress.nextStep(personal)!!.kind,
        )
    }
}
