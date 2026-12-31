package com.rotalex.videostudio.core.engine.factory

enum class InvitationStatus { PENDING, ACCEPTED, REVOKED, EXPIRED }

data class Invitation(
    val id: String,
    val accountId: String,
    val email: String,
    val role: Role,
    val teamIds: Set<String> = emptySet(),
    val tokenHash: String,
    val invitedByUserId: String,
    val createdAtEpochSec: Long,
    val expiresAtEpochSec: Long,
    val status: InvitationStatus = InvitationStatus.PENDING,
    val acceptedByUserId: String? = null,
    val acceptedAtEpochSec: Long? = null,
    val resendCount: Int = 0,
    val lastSentAtEpochSec: Long = createdAtEpochSec,
    val message: String = "",
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.INVITATION)) { "malformed invitation id" }
        require(TextRules.isEmail(email)) { "invalid invitation email" }
        require(expiresAtEpochSec > createdAtEpochSec) { "invitation must expire after creation" }
        require(role != Role.AI_AGENT) { "AI agents are provisioned, not invited" }
        require(message.length <= 500) { "invitation message too long" }
    }

    fun isExpired(nowEpochSec: Long): Boolean = status == InvitationStatus.PENDING && nowEpochSec >= expiresAtEpochSec

    fun effectiveStatus(nowEpochSec: Long): InvitationStatus = if (isExpired(nowEpochSec)) InvitationStatus.EXPIRED else status

    fun matchesToken(rawToken: String): Boolean = constantTimeEquals(tokenHash, hashToken(rawToken))

    fun accept(
        userId: String,
        userEmail: String,
        nowEpochSec: Long,
    ): Invitation {
        when (effectiveStatus(nowEpochSec)) {
            InvitationStatus.EXPIRED -> throw FactoryException(
                FactoryErrorCode.INVITATION_EXPIRED,
                "invitation expired",
            )
            InvitationStatus.ACCEPTED -> throw FactoryException(
                FactoryErrorCode.INVITATION_ALREADY_USED,
                "invitation already accepted",
            )
            InvitationStatus.REVOKED -> throw FactoryException(
                FactoryErrorCode.FORBIDDEN,
                "invitation revoked",
            )
            InvitationStatus.PENDING -> Unit
        }
        require(TextRules.normalizeEmail(userEmail) == TextRules.normalizeEmail(email)) {
            "invitation was issued for a different email"
        }
        return copy(
            status = InvitationStatus.ACCEPTED,
            acceptedByUserId = userId,
            acceptedAtEpochSec = nowEpochSec,
        )
    }

    fun revoke(): Invitation {
        check(status == InvitationStatus.PENDING) { "only pending invitations can be revoked" }
        return copy(status = InvitationStatus.REVOKED)
    }

    /** Resend with cooldown and a hard cap; returns the updated invitation. */
    fun resend(
        nowEpochSec: Long,
        cooldownSec: Long = 3_600,
        maxResends: Int = 5,
    ): Invitation {
        check(effectiveStatus(nowEpochSec) == InvitationStatus.PENDING) {
            "only pending invitations can be resent"
        }
        if (resendCount >= maxResends) {
            throw FactoryException(FactoryErrorCode.RATE_LIMITED, "resend limit reached")
        }
        if (nowEpochSec - lastSentAtEpochSec < cooldownSec) {
            throw FactoryException(
                FactoryErrorCode.RATE_LIMITED,
                "wait ${cooldownSec - (nowEpochSec - lastSentAtEpochSec)}s before resending",
            )
        }
        return copy(resendCount = resendCount + 1, lastSentAtEpochSec = nowEpochSec)
    }

    fun extend(
        days: Int,
        nowEpochSec: Long,
    ): Invitation {
        require(days in 1..30) { "extension must be 1..30 days" }
        check(status == InvitationStatus.PENDING) { "only pending invitations can be extended" }
        return copy(expiresAtEpochSec = maxOf(expiresAtEpochSec, nowEpochSec) + days * 86_400L)
    }

    companion object {
        fun hashToken(rawToken: String): String = fnv1a64Hex("invitation:$rawToken")
    }
}

/** Constant-time string equality for token hash comparison. */
fun constantTimeEquals(
    a: String,
    b: String,
): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
    return diff == 0
}

object InvitationPolicy {
    const val DEFAULT_TTL_DAYS: Int = 7
    const val MAX_PENDING_PER_ACCOUNT: Int = 100

    data class IssueRequest(
        val email: String,
        val role: Role,
        val teamIds: Set<String> = emptySet(),
        val message: String = "",
    )

    fun validateIssue(
        account: Account,
        actor: ActorContext,
        request: IssueRequest,
        existing: List<Invitation>,
        memberships: List<Membership>,
        nowEpochSec: Long,
    ): FResult<Unit> {
        if (!TextRules.isEmail(request.email)) {
            return fErr(FactoryErrorCode.VALIDATION, "invalid email")
        }
        if (request.role == Role.OWNER && !actor.isOwner()) {
            return fErr(FactoryErrorCode.FORBIDDEN, "only the owner can invite another owner")
        }
        Authorization
            .evaluate(actor, Permission.MEMBER_INVITE, nowEpochSec = nowEpochSec)
            .let { if (!it.allowed) return fErr(FactoryErrorCode.FORBIDDEN, it.reason) }
        val normalized = TextRules.normalizeEmail(request.email)
        val duplicatePending =
            existing.any {
                it.effectiveStatus(nowEpochSec) == InvitationStatus.PENDING &&
                    TextRules.normalizeEmail(it.email) == normalized
            }
        if (duplicatePending) {
            return fErr(FactoryErrorCode.DUPLICATE, "a pending invitation already exists for $normalized")
        }
        val pending = existing.count { it.effectiveStatus(nowEpochSec) == InvitationStatus.PENDING }
        if (pending >= MAX_PENDING_PER_ACCOUNT) {
            return fErr(FactoryErrorCode.QUOTA_EXCEEDED, "too many pending invitations")
        }
        if (request.role != Role.GUEST) {
            SeatAccounting
                .canInvite(account.plan(), memberships)
                .let { if (!it.isOk) return it }
        }
        return fOk(Unit)
    }

    fun issue(
        ids: IdFactory,
        rng: SeededRandom,
        account: Account,
        actor: ActorContext,
        request: IssueRequest,
        existing: List<Invitation>,
        memberships: List<Membership>,
        nowEpochSec: Long,
        ttlDays: Int = DEFAULT_TTL_DAYS,
    ): Pair<Invitation, String> {
        validateIssue(account, actor, request, existing, memberships, nowEpochSec).getOrThrow()
        require(ttlDays in 1..30) { "ttl must be 1..30 days" }
        val rawToken = rng.token(32)
        val invitation =
            Invitation(
                id = ids.next(IdKind.INVITATION),
                accountId = account.id,
                email = TextRules.normalizeEmail(request.email),
                role = request.role,
                teamIds = request.teamIds,
                tokenHash = Invitation.hashToken(rawToken),
                invitedByUserId = actor.userId,
                createdAtEpochSec = nowEpochSec,
                expiresAtEpochSec = nowEpochSec + ttlDays * 86_400L,
                message = request.message,
            )
        return invitation to rawToken
    }

    /** Bulk invite: validates every row, reports per-row outcomes. */
    fun validateBulk(
        account: Account,
        actor: ActorContext,
        requests: List<IssueRequest>,
        existing: List<Invitation>,
        memberships: List<Membership>,
        nowEpochSec: Long,
    ): List<Pair<IssueRequest, FResult<Unit>>> {
        val seen = mutableSetOf<String>()
        return requests.map { request ->
            val normalized = TextRules.normalizeEmail(request.email)
            val result =
                if (!seen.add(normalized)) {
                    fErr(FactoryErrorCode.DUPLICATE, "duplicate email in batch")
                } else {
                    validateIssue(account, actor, request, existing, memberships, nowEpochSec)
                }
            request to result
        }
    }

    fun expiringSoon(
        invitations: List<Invitation>,
        nowEpochSec: Long,
        withinSec: Long,
    ): List<Invitation> =
        invitations
            .filter { it.effectiveStatus(nowEpochSec) == InvitationStatus.PENDING }
            .filter { it.expiresAtEpochSec - nowEpochSec in 0..withinSec }
            .sortedBy { it.expiresAtEpochSec }
}
