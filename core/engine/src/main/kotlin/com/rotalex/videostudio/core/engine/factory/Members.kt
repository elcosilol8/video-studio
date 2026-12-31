package com.rotalex.videostudio.core.engine.factory

enum class MembershipStatus { INVITED, ACTIVE, SUSPENDED, REMOVED }

data class UserProfile(
    val id: String,
    val email: String,
    val displayName: String,
    val avatarAssetId: String? = null,
    val locale: String = "es-AR",
    val timezoneOffsetMinutes: Int = -180,
    val createdAtEpochSec: Long,
    val emailVerified: Boolean = false,
    val isAiAgent: Boolean = false,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.USER)) { "malformed user id" }
        require(TextRules.isEmail(email)) { "invalid email" }
        require(displayName.isNotBlank() && displayName.length <= 120) { "invalid display name" }
        require(timezoneOffsetMinutes in -720..840) { "timezone offset out of range" }
    }

    fun normalizedEmail(): String = TextRules.normalizeEmail(email)

    fun initials(): String = TextRules.initials(displayName)

    fun maskedEmail(): String = TextRules.maskEmail(email)
}

data class Membership(
    val id: String,
    val accountId: String,
    val userId: String,
    val role: Role,
    val customRoleId: String? = null,
    val status: MembershipStatus = MembershipStatus.ACTIVE,
    val joinedAtEpochSec: Long,
    val lastActiveAtEpochSec: Long? = null,
    val invitedByUserId: String? = null,
    val extraGrants: List<PermissionGrant> = emptyList(),
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.MEMBERSHIP)) { "malformed membership id" }
        require(joinedAtEpochSec >= 0) { "joined time must not be negative" }
    }

    val isActive: Boolean get() = status == MembershipStatus.ACTIVE

    fun withRole(newRole: Role): Membership = copy(role = newRole, customRoleId = null, revision = revision.next())

    fun withCustomRole(
        customRoleId: String,
        baseRole: Role,
    ): Membership = copy(role = baseRole, customRoleId = customRoleId, revision = revision.next())

    fun suspend(): Membership = copy(status = MembershipStatus.SUSPENDED, revision = revision.next())

    fun reactivate(): Membership = copy(status = MembershipStatus.ACTIVE, revision = revision.next())

    fun remove(): Membership = copy(status = MembershipStatus.REMOVED, revision = revision.next())

    fun touch(nowEpochSec: Long): Membership = copy(lastActiveAtEpochSec = nowEpochSec)

    fun inactiveDays(nowEpochSec: Long): Long {
        val last = lastActiveAtEpochSec ?: joinedAtEpochSec
        return maxOf(0L, (nowEpochSec - last) / 86_400L)
    }
}

data class Team(
    val id: String,
    val accountId: String,
    val name: String,
    val slug: String,
    val description: String = "",
    val memberUserIds: Set<String> = emptySet(),
    val leadUserId: String? = null,
    val defaultRole: Role = Role.CREATOR,
    val createdAtEpochSec: Long,
    val archived: Boolean = false,
    val revision: Revision = Revision.INITIAL,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.TEAM)) { "malformed team id" }
        require(name.isNotBlank() && name.length <= 80) { "invalid team name" }
        require(TextRules.isSlug(slug)) { "invalid team slug" }
        require(leadUserId == null || leadUserId in memberUserIds) { "lead must be a member" }
        require(defaultRole != Role.OWNER && defaultRole != Role.ADMIN) {
            "team default role cannot be ADMIN/OWNER"
        }
    }

    fun addMember(userId: String): Team = copy(memberUserIds = memberUserIds + userId, revision = revision.next())

    fun removeMember(userId: String): Team =
        copy(
            memberUserIds = memberUserIds - userId,
            leadUserId = if (leadUserId == userId) null else leadUserId,
            revision = revision.next(),
        )

    fun withLead(userId: String?): Team {
        require(userId == null || userId in memberUserIds) { "lead must be a member" }
        return copy(leadUserId = userId, revision = revision.next())
    }

    fun archive(): Team = copy(archived = true, revision = revision.next())

    val size: Int get() = memberUserIds.size
}

/** Seat accounting against the plan, counting only billable members. */
object SeatAccounting {
    fun billableCount(memberships: List<Membership>): Int =
        memberships.count {
            it.status == MembershipStatus.ACTIVE && it.role != Role.GUEST && it.role != Role.AI_AGENT
        }

    fun pendingInvites(memberships: List<Membership>): Int = memberships.count { it.status == MembershipStatus.INVITED }

    fun seatsAvailable(
        plan: PlanDefinition,
        memberships: List<Membership>,
    ): Int = plan.includedSeats - billableCount(memberships) - pendingInvites(memberships)

    fun canInvite(
        plan: PlanDefinition,
        memberships: List<Membership>,
    ): FResult<Unit> =
        if (seatsAvailable(plan, memberships) > 0) {
            fOk(Unit)
        } else {
            fErr(
                FactoryErrorCode.PLAN_LIMIT,
                "no seats available on ${plan.displayName} (${plan.includedSeats} included)",
            )
        }

    fun roleCounts(memberships: List<Membership>): Map<Role, Int> = memberships.filter { it.isActive }.groupingBy { it.role }.eachCount()

    fun owners(memberships: List<Membership>): List<Membership> = memberships.filter { it.isActive && it.role == Role.OWNER }

    /** The last owner can neither leave nor be demoted/removed. */
    fun guardLastOwner(
        memberships: List<Membership>,
        targetUserId: String,
    ): FResult<Unit> {
        val target =
            memberships.firstOrNull { it.userId == targetUserId && it.isActive }
                ?: return fErr(FactoryErrorCode.NOT_FOUND, "membership not found")
        if (target.role != Role.OWNER) return fOk(Unit)
        return if (owners(memberships).size <= 1) {
            fErr(FactoryErrorCode.LAST_OWNER, "account must keep at least one owner")
        } else {
            fOk(Unit)
        }
    }

    fun inactiveMembers(
        memberships: List<Membership>,
        nowEpochSec: Long,
        thresholdDays: Long,
    ): List<Membership> =
        memberships
            .filter { it.isActive && it.inactiveDays(nowEpochSec) >= thresholdDays }
            .sortedByDescending { it.inactiveDays(nowEpochSec) }
}
