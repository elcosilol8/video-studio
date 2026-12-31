package com.rotalex.videostudio.core.engine.factory

/** Domain event emitted by factory mutations; drained by the outbox relay. */
data class FactoryEvent(
    val type: String,
    val accountId: String,
    val resourceId: String?,
    val actorUserId: String?,
    val atEpochSec: Long,
    val payload: Map<String, String> = emptyMap(),
)

/**
 * In-memory account store with optimistic concurrency. This is the reference
 * implementation of the repository contract; a SQL adapter must preserve the
 * same revision checks and outbox semantics.
 */
class AccountRepository {
    private val accounts = mutableMapOf<String, Account>()
    private val users = mutableMapOf<String, UserProfile>()
    private val memberships = mutableMapOf<String, Membership>()
    private val teams = mutableMapOf<String, Team>()
    private val customRoles = mutableMapOf<String, CustomRole>()
    private val invitations = mutableMapOf<String, Invitation>()
    private val apiKeys = mutableMapOf<String, ApiKey>()
    private val outbox = mutableListOf<FactoryEvent>()

    fun emit(event: FactoryEvent) {
        outbox += event
    }

    fun drainOutbox(): List<FactoryEvent> {
        val drained = outbox.toList()
        outbox.clear()
        return drained
    }

    fun pendingEvents(): List<FactoryEvent> = outbox.toList()

    // -- accounts ---------------------------------------------------------
    fun saveAccount(
        account: Account,
        expectedRevision: Revision? = null,
    ): Account {
        val existing = accounts[account.id]
        if (existing != null &&
            expectedRevision != null &&
            existing.revision != expectedRevision
        ) {
            throw FactoryException(
                FactoryErrorCode.VERSION_CONFLICT,
                "account revision conflict: expected $expectedRevision, " +
                    "found ${existing.revision}",
            )
        }
        val slugClash =
            accounts.values.any {
                it.id != account.id &&
                    it.slug == account.slug &&
                    it.status != AccountStatus.DELETED
            }
        if (slugClash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "slug '${account.slug}' already taken",
            )
        }
        accounts[account.id] = account
        return account
    }

    fun account(id: String): Account? = accounts[id]

    fun accountOrThrow(id: String): Account =
        accounts[id]
            ?: throw FactoryException(FactoryErrorCode.NOT_FOUND, "account not found: $id")

    fun accountBySlug(slug: String): Account? = accounts.values.firstOrNull { it.slug == slug }

    fun allAccounts(): List<Account> = accounts.values.sortedBy { it.createdAtEpochSec }

    fun takenSlugs(): Set<String> =
        accounts.values
            .filter { it.status != AccountStatus.DELETED }
            .map { it.slug }
            .toSet()

    // -- users ------------------------------------------------------------
    fun saveUser(user: UserProfile): UserProfile {
        val emailClash =
            users.values.any {
                it.id != user.id && it.normalizedEmail() == user.normalizedEmail()
            }
        if (emailClash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "email already registered",
            )
        }
        users[user.id] = user
        return user
    }

    fun user(id: String): UserProfile? = users[id]

    fun userByEmail(email: String): UserProfile? = users.values.firstOrNull { it.normalizedEmail() == TextRules.normalizeEmail(email) }

    // -- memberships ------------------------------------------------------
    fun saveMembership(membership: Membership): Membership {
        val duplicate =
            memberships.values.any {
                it.id != membership.id &&
                    it.accountId == membership.accountId &&
                    it.userId == membership.userId &&
                    it.status != MembershipStatus.REMOVED
            }
        if (duplicate) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "user already a member of this account",
            )
        }
        memberships[membership.id] = membership
        return membership
    }

    fun membership(
        accountId: String,
        userId: String,
    ): Membership? =
        memberships.values.firstOrNull {
            it.accountId == accountId &&
                it.userId == userId &&
                it.status != MembershipStatus.REMOVED
        }

    fun membershipsOf(accountId: String): List<Membership> =
        memberships.values
            .filter { it.accountId == accountId }
            .sortedBy { it.joinedAtEpochSec }

    fun membershipsOfUser(userId: String): List<Membership> =
        memberships.values.filter {
            it.userId == userId && it.status == MembershipStatus.ACTIVE
        }

    // -- teams / roles ----------------------------------------------------
    fun saveTeam(team: Team): Team {
        val slugClash =
            teams.values.any {
                it.id != team.id && it.accountId == team.accountId && it.slug == team.slug
            }
        if (slugClash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "team slug '${team.slug}' already taken",
            )
        }
        teams[team.id] = team
        return team
    }

    fun team(id: String): Team? = teams[id]

    fun teamsOf(
        accountId: String,
        includeArchived: Boolean = false,
    ): List<Team> =
        teams.values
            .filter {
                it.accountId == accountId && (includeArchived || !it.archived)
            }.sortedBy { it.name }

    fun teamsOfUser(
        accountId: String,
        userId: String,
    ): List<Team> = teamsOf(accountId).filter { userId in it.memberUserIds }

    fun saveCustomRole(role: CustomRole): CustomRole {
        val problems = role.escalationProblems()
        if (problems.isNotEmpty()) {
            throw FactoryException(
                FactoryErrorCode.FORBIDDEN,
                problems.joinToString("; "),
            )
        }
        val nameClash =
            customRoles.values.any {
                it.id != role.id &&
                    it.accountId == role.accountId &&
                    it.name.equals(role.name, ignoreCase = true)
            }
        if (nameClash) {
            throw FactoryException(
                FactoryErrorCode.DUPLICATE,
                "custom role name already exists",
            )
        }
        customRoles[role.id] = role
        return role
    }

    fun customRole(id: String): CustomRole? = customRoles[id]

    fun customRolesOf(accountId: String): List<CustomRole> = customRoles.values.filter { it.accountId == accountId }.sortedBy { it.name }

    fun deleteCustomRole(id: String): Boolean {
        val inUse = memberships.values.any { it.customRoleId == id && it.isActive }
        if (inUse) {
            throw FactoryException(
                FactoryErrorCode.DEPENDENCY_BLOCKED,
                "custom role is assigned to active members",
            )
        }
        return customRoles.remove(id) != null
    }

    // -- invitations / api keys ------------------------------------------
    fun saveInvitation(invitation: Invitation): Invitation {
        invitations[invitation.id] = invitation
        return invitation
    }

    fun invitation(id: String): Invitation? = invitations[id]

    fun invitationByToken(rawToken: String): Invitation? = invitations.values.firstOrNull { it.matchesToken(rawToken) }

    fun invitationsOf(accountId: String): List<Invitation> =
        invitations.values
            .filter { it.accountId == accountId }
            .sortedByDescending { it.createdAtEpochSec }

    fun saveApiKey(key: ApiKey): ApiKey {
        apiKeys[key.id] = key
        return key
    }

    fun apiKey(id: String): ApiKey? = apiKeys[id]

    fun apiKeysOf(accountId: String): List<ApiKey> =
        apiKeys.values
            .filter { it.accountId == accountId }
            .sortedByDescending { it.createdAtEpochSec }

    fun allApiKeys(): List<ApiKey> = apiKeys.values.toList()

    fun actorContext(
        accountId: String,
        userId: String,
    ): ActorContext {
        val membership = membership(accountId, userId)
        val customRole = membership?.customRoleId?.let { customRoles[it] }
        val user = users[userId]
        return ActorContext(
            userId = userId,
            accountId = accountId,
            membership = membership,
            customRole = customRole,
            teamIds = teamsOfUser(accountId, userId).map { it.id }.toSet(),
            isAiAgent =
                user?.isAiAgent == true ||
                    membership?.role == Role.AI_AGENT,
        )
    }

    /** Referential integrity report; empty means the store is consistent. */
    fun integrityProblems(): List<String> {
        val problems = mutableListOf<String>()
        for (membership in memberships.values) {
            if (membership.accountId !in accounts) {
                problems += "membership ${membership.id} references missing account"
            }
            if (membership.userId !in users) {
                problems += "membership ${membership.id} references missing user"
            }
            if (membership.customRoleId?.let { it !in customRoles } == true) {
                problems += "membership ${membership.id} references missing custom role"
            }
        }
        for (account in accounts.values) {
            val owners =
                membershipsOf(account.id)
                    .filter { it.isActive && it.role == Role.OWNER }
            if (account.status != AccountStatus.DELETED && owners.isEmpty()) {
                problems += "account ${account.id} has no active owner"
            }
            if (owners.none { it.userId == account.ownerUserId } &&
                account.status != AccountStatus.DELETED
            ) {
                problems += "account ${account.id} owner pointer not an owner member"
            }
        }
        for (team in teams.values) {
            val memberIds =
                membershipsOf(team.accountId)
                    .filter { it.isActive }
                    .map { it.userId }
                    .toSet()
            val strangers = team.memberUserIds - memberIds
            if (strangers.isNotEmpty()) {
                problems += "team ${team.id} contains non-members: $strangers"
            }
        }
        return problems
    }
}
