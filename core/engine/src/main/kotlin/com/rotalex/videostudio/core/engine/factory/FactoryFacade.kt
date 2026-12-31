package com.rotalex.videostudio.core.engine.factory

/**
 * Composition root for the factory package: wires repositories, services,
 * audit, activity, notifications and rate limiting with one seed, and
 * exposes the cross-cutting operations transports need (health, account
 * bootstrap with scaffolding + starter templates, access review).
 * Deterministic given the seed; "now" is always a parameter.
 */
class FactoryFacade(
    seed: Long = 42L,
) {
    val ids: IdFactory = IdFactory(seed)
    val rng: SeededRandom = SeededRandom(seed xor 0x5DEECE66DL)
    val accounts: AccountRepository = AccountRepository()
    val catalog: CatalogRepository = CatalogRepository()
    val audit: AuditLog = AuditLog(IdFactory(seed + 1))
    val activity: ActivityFeed = ActivityFeed()
    val inbox: NotificationInbox = NotificationInbox()
    val consent: ConsentLedger = ConsentLedger()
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

    data class BootstrapResult(
        val account: Account,
        val owner: UserProfile,
        val projects: List<Project>,
        val starterTemplatesInstalled: Int,
        val onboardingPlan: List<OnboardingStep>,
    )

    /**
     * Full account bootstrap: account + owner, folder/project scaffolding
     * for the account kind, starter templates, default policies recorded in
     * audit, and the onboarding plan for the UI checklist.
     */
    fun bootstrapAccount(
        ownerEmail: String,
        ownerName: String,
        accountName: String,
        kind: AccountKind,
        planTier: PlanTier,
        nowEpochSec: Long,
        installStarters: Boolean = true,
    ): BootstrapResult {
        val created =
            accountService.createAccount(
                ownerEmail,
                ownerName,
                accountName,
                kind,
                planTier,
                nowEpochSec,
            )
        val projects =
            AccountScaffolding.apply(
                catalog,
                catalogService,
                created.account.id,
                created.owner.id,
                kind,
                ids,
                nowEpochSec,
            )
        val starters =
            if (installStarters &&
                catalog.templatesOf(created.account.id).size <
                accountService
                    .quotaEngine(created.account)
                    .limits
                    .limit(QuotaDimension.TEMPLATES)
                    .let {
                        if (it < 0) Int.MAX_VALUE else it.toInt()
                    }
            ) {
                // Starter install respects the template quota by capping at it.
                val limit =
                    accountService
                        .quotaEngine(created.account)
                        .limits
                        .limit(QuotaDimension.TEMPLATES)
                val cap = if (limit < 0) Int.MAX_VALUE else limit.toInt()
                var installed = 0
                for (starter in StarterTemplates.ALL) {
                    if (installed >= cap) break
                    if (starter.slug in catalog.templateSlugs(created.account.id)) {
                        continue
                    }
                    val (template, version) =
                        starter.materialize(
                            ids,
                            created.account.id,
                            created.owner.id,
                            nowEpochSec,
                        )
                    catalog.saveTemplate(template)
                    catalog.saveTemplateVersion(version)
                    installed += 1
                }
                installed
            } else {
                0
            }
        val policies =
            PolicyEngine.templates(
                ids,
                created.account.id,
                created.owner.id,
                nowEpochSec,
            )
        audit.record(
            created.account.id,
            created.owner.id,
            category = AuditCategory.ACCOUNT,
            action = "account.bootstrapped",
            resourceId = created.account.id,
            summary =
                "Bootstrap: ${projects.size} projects, " +
                    "$starters starter templates, ${policies.size} default policies",
            atEpochSec = nowEpochSec,
        )
        notify(
            created.account.id,
            created.owner.id,
            NotificationKind.WEEKLY_DIGEST,
            "Bienvenido a video-studio",
            "Tu cuenta ${created.account.displayName} está lista.",
            created.account.id,
            nowEpochSec,
        )
        return BootstrapResult(
            account = created.account,
            owner = created.owner,
            projects = projects,
            starterTemplatesInstalled = starters,
            onboardingPlan = OnboardingPlan.stepsFor(kind, planTier),
        )
    }

    fun notify(
        accountId: String,
        userId: String,
        kind: NotificationKind,
        title: String,
        body: String,
        resourceId: String?,
        nowEpochSec: Long,
    ): FactoryNotification {
        val notification =
            FactoryNotification(
                id = ids.next(IdKind.NOTIFICATION),
                accountId = accountId,
                userId = userId,
                kind = kind,
                title = title,
                body = body,
                resourceId = resourceId,
                createdAtEpochSec = nowEpochSec,
            )
        inbox.add(notification)
        return notification
    }

    data class HealthReport(
        val accountCount: Int,
        val integrityProblems: List<String>,
        val auditChainValid: Boolean,
        val auditEvents: Int,
        val pendingOutboxEvents: Int,
        val searchDocuments: Int,
    ) {
        val healthy: Boolean
            get() = integrityProblems.isEmpty() && auditChainValid

        fun describe(): String =
            "accounts=$accountCount auditEvents=$auditEvents " +
                "chainValid=$auditChainValid outbox=$pendingOutboxEvents " +
                "searchDocs=$searchDocuments problems=${integrityProblems.size}"
    }

    fun health(): HealthReport =
        HealthReport(
            accountCount = accounts.allAccounts().size,
            integrityProblems = accounts.integrityProblems(),
            auditChainValid = audit.verifyChain() == -1,
            auditEvents = audit.size(),
            pendingOutboxEvents = accounts.pendingEvents().size,
            searchDocuments = catalog.index.size(),
        )

    fun accessReview(
        accountId: String,
        nowEpochSec: Long,
    ): AccessReview.ReviewReport {
        val account = accounts.accountOrThrow(accountId)
        return AccessReview.review(
            account = account,
            memberships = accounts.membershipsOf(accountId),
            customRolesById =
                accounts
                    .customRolesOf(accountId)
                    .associateBy { it.id },
            apiKeys = accounts.apiKeysOf(accountId),
            nowEpochSec = nowEpochSec,
        )
    }

    /** Accounts a user can switch to, owner-first then recent activity. */
    fun accountSwitcher(userId: String): List<AccountLifecycle.AccountAccess> {
        val accesses =
            accounts.membershipsOfUser(userId).mapNotNull { membership ->
                accounts.account(membership.accountId)?.let { account ->
                    AccountLifecycle.AccountAccess(
                        account,
                        membership.role,
                        membership.lastActiveAtEpochSec,
                    )
                }
            }
        return AccountLifecycle.switcherOrder(accesses)
    }

    /**
     * Sweeps time-based maintenance for one account: expired reservations,
     * expiring invitations/keys/links are reported (not silently deleted),
     * trash past grace is listed for purge.
     */
    data class MaintenanceReport(
        val expiredReservations: Int,
        val expiringInvitations: List<Invitation>,
        val expiringApiKeys: List<ApiKey>,
        val expiringShareLinks: List<ShareLink>,
        val purgeCandidates: List<RetentionPolicy.RetentionCandidate>,
    )

    fun maintenance(
        accountId: String,
        nowEpochSec: Long,
    ): MaintenanceReport {
        val account = accounts.accountOrThrow(accountId)
        val engine = accountService.quotaEngine(account)
        val swept = engine.sweepExpired(nowEpochSec)
        val trash =
            catalog
                .videosOf(accountId, includeTrashed = true)
                .filter { it.status == VideoStatus.TRASHED }
                .mapNotNull { video ->
                    video.trashedAtEpochSec?.let { trashedAt ->
                        RetentionPolicy.RetentionCandidate(
                            "video",
                            video.id,
                            trashedAt,
                            video.storageBytes,
                        )
                    }
                }
        return MaintenanceReport(
            expiredReservations = swept,
            expiringInvitations =
                InvitationPolicy.expiringSoon(
                    accounts.invitationsOf(accountId),
                    nowEpochSec,
                    withinSec = 2 * 86_400L,
                ),
            expiringApiKeys =
                ApiKeyService.expiringSoon(
                    accounts.apiKeysOf(accountId),
                    nowEpochSec,
                    withinDays = 14,
                ),
            expiringShareLinks =
                SharingService.expiringLinks(
                    catalog.shareLinksOf(accountId),
                    nowEpochSec,
                    withinDays = 7,
                ),
            purgeCandidates = RetentionPolicy.purgePlan(trash, nowEpochSec),
        )
    }
}
