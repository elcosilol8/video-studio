package com.rotalex.videostudio.core.engine.factory

/** Shared deterministic fixtures for the factory test suite. */
object TestFixtures {
    const val NOW: Long = 1_800_000_000L // 2027-01-15T08:00:00Z approx

    class World(
        val ids: IdFactory = IdFactory(42L),
        val rng: SeededRandom = SeededRandom(7L),
        val accounts: AccountRepository = AccountRepository(),
        val catalog: CatalogRepository = CatalogRepository(),
        val audit: AuditLog = AuditLog(IdFactory(99L)),
        val activity: ActivityFeed = ActivityFeed(),
    ) {
        val accountService: AccountService =
            AccountService(accounts, ids, rng, audit)
        val catalogService: CatalogService =
            CatalogService(
                catalog,
                accounts,
                accountService,
                ids,
                audit,
                activity,
            )

        fun createAccount(
            plan: PlanTier = PlanTier.STUDIO,
            kind: AccountKind = AccountKind.TEAM,
            name: String = "Hazlo Ahora",
            email: String = "owner@example.com",
        ): AccountService.CreatedAccount =
            accountService.createAccount(
                email,
                "Owner User",
                name,
                kind,
                plan,
                NOW,
            )

        fun addMember(
            accountId: String,
            ownerUserId: String,
            email: String,
            role: Role,
            name: String = "Member",
        ): Membership {
            val (_, rawToken) =
                accountService.inviteMember(
                    accountId,
                    ownerUserId,
                    email,
                    role,
                    nowEpochSec = NOW,
                )
            return accountService.acceptInvitation(rawToken, email, name, NOW + 60)
        }
    }

    fun membership(
        ids: IdFactory,
        accountId: String,
        userId: String,
        role: Role,
        status: MembershipStatus = MembershipStatus.ACTIVE,
        grants: List<PermissionGrant> = emptyList(),
    ): Membership =
        Membership(
            id = ids.next(IdKind.MEMBERSHIP),
            accountId = accountId,
            userId = userId,
            role = role,
            status = status,
            joinedAtEpochSec = NOW,
            extraGrants = grants,
        )

    fun actor(
        accountId: String,
        userId: String,
        role: Role,
        grants: List<PermissionGrant> = emptyList(),
        customRole: CustomRole? = null,
        elevated: Boolean = false,
        apiKeyScopes: Set<Permission>? = null,
    ): ActorContext {
        val ids = IdFactory(1234L)
        return ActorContext(
            userId = userId,
            accountId = accountId,
            membership = membership(ids, accountId, userId, role, grants = grants),
            customRole = customRole,
            isAiAgent = role == Role.AI_AGENT,
            apiKeyScopes = apiKeyScopes,
            sessionElevatedUntilEpochSec = if (elevated) NOW + 3600 else null,
        )
    }
}
