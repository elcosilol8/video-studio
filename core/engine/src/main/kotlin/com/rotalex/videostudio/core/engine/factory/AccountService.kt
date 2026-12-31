package com.rotalex.videostudio.core.engine.factory

/**
 * Facade for number 88: accounts, teams, permissions and quotas wired
 * together with audit + outbox emission on every mutation. Transport layers
 * (web, CLI, MCP) call this service; they never touch repositories directly.
 */
class AccountService(
    private val repo: AccountRepository,
    private val ids: IdFactory,
    private val rng: SeededRandom,
    private val audit: AuditLog,
) {
    private val quotaEngines = mutableMapOf<String, QuotaEngine>()

    fun quotaEngine(account: Account): QuotaEngine =
        quotaEngines.getOrPut(account.id) {
            QuotaEngine(ids, account.id, QuotaLimits.fromPlan(account.plan()))
        }

    fun refreshQuotaLimits(account: Account) {
        quotaEngine(account).limits = QuotaLimits.fromPlan(account.plan())
    }

    data class CreatedAccount(
        val account: Account,
        val owner: UserProfile,
        val membership: Membership,
    )

    fun createAccount(
        ownerEmail: String,
        ownerName: String,
        accountName: String,
        kind: AccountKind,
        planTier: PlanTier,
        nowEpochSec: Long,
        slug: String? = null,
    ): CreatedAccount {
        val report = ValidationReport()
        report.check(TextRules.isEmail(ownerEmail), "email", "invalid email")
        report.check(ownerName.isNotBlank(), "ownerName", "required")
        report.check(accountName.isNotBlank(), "accountName", "required")
        report.throwIfInvalid()
        val existingUser = repo.userByEmail(ownerEmail)
        val owner =
            existingUser ?: repo.saveUser(
                UserProfile(
                    id = ids.next(IdKind.USER),
                    email = TextRules.normalizeEmail(ownerEmail),
                    displayName = ownerName.trim(),
                    createdAtEpochSec = nowEpochSec,
                ),
            )
        val allocatedSlug =
            SlugAllocator.allocate(
                slug ?: accountName,
                repo.takenSlugs(),
            )
        val account =
            repo.saveAccount(
                Account(
                    id = ids.next(IdKind.ACCOUNT),
                    slug = allocatedSlug,
                    displayName = accountName.trim(),
                    kind = kind,
                    status =
                        if (planTier == PlanTier.FREE) {
                            AccountStatus.ACTIVE
                        } else {
                            AccountStatus.TRIALING
                        },
                    planTier = planTier,
                    ownerUserId = owner.id,
                    createdAtEpochSec = nowEpochSec,
                    updatedAtEpochSec = nowEpochSec,
                ),
            )
        val membership =
            repo.saveMembership(
                Membership(
                    id = ids.next(IdKind.MEMBERSHIP),
                    accountId = account.id,
                    userId = owner.id,
                    role = Role.OWNER,
                    joinedAtEpochSec = nowEpochSec,
                ),
            )
        audit.record(
            account.id,
            owner.id,
            category = AuditCategory.ACCOUNT,
            action = "account.created",
            resourceId = account.id,
            summary = "Account '${account.displayName}' created on ${account.plan().displayName}",
            atEpochSec = nowEpochSec,
        )
        repo.emit(
            FactoryEvent(
                "account.created",
                account.id,
                account.id,
                owner.id,
                nowEpochSec,
                mapOf("slug" to account.slug, "plan" to planTier.name),
            ),
        )
        return CreatedAccount(account, owner, membership)
    }

    fun inviteMember(
        accountId: String,
        actorUserId: String,
        email: String,
        role: Role,
        teamIds: Set<String> = emptySet(),
        message: String = "",
        nowEpochSec: Long,
    ): Pair<Invitation, String> {
        val account = repo.accountOrThrow(accountId)
        val actor = repo.actorContext(accountId, actorUserId)
        val (invitation, rawToken) =
            InvitationPolicy.issue(
                ids,
                rng,
                account,
                actor,
                InvitationPolicy.IssueRequest(email, role, teamIds, message),
                repo.invitationsOf(accountId),
                repo.membershipsOf(accountId),
                nowEpochSec,
            )
        repo.saveInvitation(invitation)
        audit.record(
            accountId,
            actorUserId,
            category = AuditCategory.MEMBERSHIP,
            action = "member.invited",
            resourceId = invitation.id,
            summary = "Invited ${TextRules.maskEmail(email)} as $role",
            atEpochSec = nowEpochSec,
        )
        repo.emit(
            FactoryEvent(
                "member.invited",
                accountId,
                invitation.id,
                actorUserId,
                nowEpochSec,
                mapOf("role" to role.name),
            ),
        )
        return invitation to rawToken
    }

    fun acceptInvitation(
        rawToken: String,
        userEmail: String,
        displayName: String,
        nowEpochSec: Long,
    ): Membership {
        val invitation =
            repo.invitationByToken(rawToken)
                ?: throw FactoryException(
                    FactoryErrorCode.NOT_FOUND,
                    "invitation not found",
                )
        val user =
            repo.userByEmail(userEmail) ?: repo.saveUser(
                UserProfile(
                    id = ids.next(IdKind.USER),
                    email = TextRules.normalizeEmail(userEmail),
                    displayName = displayName.trim(),
                    createdAtEpochSec = nowEpochSec,
                    emailVerified = true,
                ),
            )
        val accepted = invitation.accept(user.id, userEmail, nowEpochSec)
        repo.saveInvitation(accepted)
        val membership =
            repo.saveMembership(
                Membership(
                    id = ids.next(IdKind.MEMBERSHIP),
                    accountId = invitation.accountId,
                    userId = user.id,
                    role = invitation.role,
                    joinedAtEpochSec = nowEpochSec,
                    invitedByUserId = invitation.invitedByUserId,
                ),
            )
        for (teamId in invitation.teamIds) {
            repo.team(teamId)?.let { team ->
                if (team.accountId == invitation.accountId) {
                    repo.saveTeam(team.addMember(user.id))
                }
            }
        }
        audit.record(
            invitation.accountId,
            user.id,
            category = AuditCategory.MEMBERSHIP,
            action = "member.joined",
            resourceId = membership.id,
            summary = "${user.displayName} joined as ${invitation.role}",
            atEpochSec = nowEpochSec,
        )
        repo.emit(
            FactoryEvent(
                "member.joined",
                invitation.accountId,
                membership.id,
                user.id,
                nowEpochSec,
            ),
        )
        return membership
    }

    fun changeRole(
        accountId: String,
        actorUserId: String,
        targetUserId: String,
        newRole: Role,
        nowEpochSec: Long,
    ): Membership {
        val actor = repo.actorContext(accountId, actorUserId)
        val target =
            repo.membership(accountId, targetUserId)
                ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "member not found")
        Authorization
            .canAssignRole(
                actor,
                target,
                newRole,
                repo.membershipsOf(accountId),
            ).getOrThrow()
        val updated = repo.saveMembership(target.withRole(newRole))
        audit.record(
            accountId,
            actorUserId,
            category = AuditCategory.ROLE,
            action = "member.role_changed",
            resourceId = target.id,
            summary = "Role of $targetUserId: ${target.role} -> $newRole",
            atEpochSec = nowEpochSec,
        )
        return updated
    }

    fun removeMember(
        accountId: String,
        actorUserId: String,
        targetUserId: String,
        nowEpochSec: Long,
    ): Membership {
        val actor = repo.actorContext(accountId, actorUserId)
        Authorization.require(
            actor,
            Permission.MEMBER_REMOVE,
            nowEpochSec = nowEpochSec,
        )
        val target =
            repo.membership(accountId, targetUserId)
                ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "member not found")
        SeatAccounting
            .guardLastOwner(repo.membershipsOf(accountId), targetUserId)
            .getOrThrow()
        val removed = repo.saveMembership(target.remove())
        for (team in repo.teamsOfUser(accountId, targetUserId)) {
            repo.saveTeam(team.removeMember(targetUserId))
        }
        audit.record(
            accountId,
            actorUserId,
            category = AuditCategory.MEMBERSHIP,
            action = "member.removed",
            resourceId = target.id,
            summary = "Removed member $targetUserId",
            atEpochSec = nowEpochSec,
        )
        repo.emit(
            FactoryEvent(
                "member.removed",
                accountId,
                target.id,
                actorUserId,
                nowEpochSec,
            ),
        )
        return removed
    }

    fun createTeam(
        accountId: String,
        actorUserId: String,
        name: String,
        description: String = "",
        memberUserIds: Set<String> = emptySet(),
        nowEpochSec: Long,
    ): Team {
        val actor = repo.actorContext(accountId, actorUserId)
        Authorization.require(
            actor,
            Permission.TEAM_CREATE,
            nowEpochSec = nowEpochSec,
        )
        val account = repo.accountOrThrow(accountId)
        val engine = quotaEngine(account)
        val teamCount = repo.teamsOf(accountId).size.toLong()
        val limit = engine.limits.limit(QuotaDimension.TEAMS)
        if (limit >= 0 && teamCount >= limit) {
            throw FactoryException(
                FactoryErrorCode.PLAN_LIMIT,
                "team limit reached for ${account.plan().displayName} ($limit)",
            )
        }
        val activeMemberIds =
            repo
                .membershipsOf(accountId)
                .filter { it.isActive }
                .map { it.userId }
                .toSet()
        val strangers = memberUserIds - activeMemberIds
        require(strangers.isEmpty()) { "team members must belong to the account: $strangers" }
        val slug =
            SlugAllocator.allocate(
                name,
                repo.teamsOf(accountId, includeArchived = true).map { it.slug }.toSet(),
            )
        val team =
            repo.saveTeam(
                Team(
                    id = ids.next(IdKind.TEAM),
                    accountId = accountId,
                    name = name.trim(),
                    slug = slug,
                    description = description,
                    memberUserIds = memberUserIds,
                    createdAtEpochSec = nowEpochSec,
                ),
            )
        audit.record(
            accountId,
            actorUserId,
            category = AuditCategory.MEMBERSHIP,
            action = "team.created",
            resourceId = team.id,
            summary = "Team '${team.name}' created with ${team.size} members",
            atEpochSec = nowEpochSec,
        )
        return team
    }

    fun changePlan(
        accountId: String,
        actorUserId: String,
        newTier: PlanTier,
        usage: AccountUsageSnapshot,
        nowEpochSec: Long,
    ): Account {
        val account = repo.accountOrThrow(accountId)
        val actor = repo.actorContext(accountId, actorUserId)
        Authorization.require(
            actor,
            Permission.BILLING_CHANGE_PLAN,
            nowEpochSec = nowEpochSec,
        )
        val assessment = PlanCatalog.assessChange(account.planTier, newTier, usage)
        if (!assessment.allowed) {
            throw FactoryException(
                FactoryErrorCode.PLAN_LIMIT,
                "plan change blocked: ${assessment.blockers.joinToString("; ")}",
            )
        }
        val updated =
            repo.saveAccount(
                account.withPlan(newTier, nowEpochSec),
                expectedRevision = account.revision,
            )
        refreshQuotaLimits(updated)
        audit.record(
            accountId,
            actorUserId,
            category = AuditCategory.BILLING,
            action = "plan.changed",
            resourceId = accountId,
            summary = "Plan ${account.planTier} -> $newTier",
            metadata =
                mapOf(
                    "monthlyDelta" to assessment.monthlyDelta.format(),
                    "unlocked" to assessment.unlocked.joinToString(",") { it.name },
                ),
            atEpochSec = nowEpochSec,
        )
        repo.emit(
            FactoryEvent(
                "plan.changed",
                accountId,
                accountId,
                actorUserId,
                nowEpochSec,
                mapOf("from" to account.planTier.name, "to" to newTier.name),
            ),
        )
        return updated
    }

    data class AccountOverview(
        val account: Account,
        val memberCount: Int,
        val teamCount: Int,
        val pendingInvitations: Int,
        val quotaStatuses: List<QuotaStatus>,
        val roleCounts: Map<Role, Int>,
    )

    fun overview(
        accountId: String,
        nowEpochSec: Long,
    ): AccountOverview {
        val account = repo.accountOrThrow(accountId)
        val memberships = repo.membershipsOf(accountId)
        return AccountOverview(
            account = account,
            memberCount = memberships.count { it.isActive },
            teamCount = repo.teamsOf(accountId).size,
            pendingInvitations =
                repo.invitationsOf(accountId).count {
                    it.effectiveStatus(nowEpochSec) == InvitationStatus.PENDING
                },
            quotaStatuses = quotaEngine(account).allStatuses(nowEpochSec),
            roleCounts = SeatAccounting.roleCounts(memberships),
        )
    }
}
