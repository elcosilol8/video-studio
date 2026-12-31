package com.rotalex.videostudio.core.engine.factory

enum class OwnershipTransferStatus { PENDING, ACCEPTED, DECLINED, EXPIRED, CANCELED }

data class OwnershipTransfer(
    val id: String,
    val accountId: String,
    val fromUserId: String,
    val toUserId: String,
    val initiatedAtEpochSec: Long,
    val expiresAtEpochSec: Long,
    val status: OwnershipTransferStatus = OwnershipTransferStatus.PENDING,
    val resolvedAtEpochSec: Long? = null,
    val keepPreviousOwnerAsAdmin: Boolean = true,
) {
    init {
        require(fromUserId != toUserId) { "cannot transfer ownership to yourself" }
        require(expiresAtEpochSec > initiatedAtEpochSec) { "transfer must expire later" }
    }

    fun effectiveStatus(nowEpochSec: Long): OwnershipTransferStatus =
        if (status == OwnershipTransferStatus.PENDING && nowEpochSec >= expiresAtEpochSec) {
            OwnershipTransferStatus.EXPIRED
        } else {
            status
        }

    fun accept(nowEpochSec: Long): OwnershipTransfer {
        check(effectiveStatus(nowEpochSec) == OwnershipTransferStatus.PENDING) {
            "transfer is ${effectiveStatus(nowEpochSec)}"
        }
        return copy(status = OwnershipTransferStatus.ACCEPTED, resolvedAtEpochSec = nowEpochSec)
    }

    fun decline(nowEpochSec: Long): OwnershipTransfer {
        check(effectiveStatus(nowEpochSec) == OwnershipTransferStatus.PENDING) {
            "transfer is ${effectiveStatus(nowEpochSec)}"
        }
        return copy(status = OwnershipTransferStatus.DECLINED, resolvedAtEpochSec = nowEpochSec)
    }

    fun cancel(nowEpochSec: Long): OwnershipTransfer {
        check(effectiveStatus(nowEpochSec) == OwnershipTransferStatus.PENDING) {
            "transfer is ${effectiveStatus(nowEpochSec)}"
        }
        return copy(status = OwnershipTransferStatus.CANCELED, resolvedAtEpochSec = nowEpochSec)
    }
}

object OwnershipService {
    fun initiate(
        ids: IdFactory,
        account: Account,
        actor: ActorContext,
        targetMembership: Membership,
        memberships: List<Membership>,
        nowEpochSec: Long,
        ttlDays: Int = 7,
    ): OwnershipTransfer {
        if (!actor.isOwner()) {
            throw FactoryException(
                FactoryErrorCode.OWNERSHIP_REQUIRED,
                "only the owner can transfer ownership",
            )
        }
        require(targetMembership.accountId == account.id && targetMembership.isActive) {
            "target must be an active member"
        }
        require(targetMembership.role != Role.GUEST && targetMembership.role != Role.AI_AGENT) {
            "guests and AI agents cannot own accounts"
        }
        require(ttlDays in 1..30) { "ttl must be 1..30 days" }
        check(memberships.any { it.userId == actor.userId && it.role == Role.OWNER }) {
            "actor is not an owner in membership list"
        }
        return OwnershipTransfer(
            id = ids.next(IdKind.GRANT),
            accountId = account.id,
            fromUserId = actor.userId,
            toUserId = targetMembership.userId,
            initiatedAtEpochSec = nowEpochSec,
            expiresAtEpochSec = nowEpochSec + ttlDays * 86_400L,
        )
    }

    data class TransferOutcome(
        val account: Account,
        val memberships: List<Membership>,
    )

    /** Applies an accepted transfer: roles swap, account owner pointer moves. */
    fun apply(
        transfer: OwnershipTransfer,
        account: Account,
        memberships: List<Membership>,
        nowEpochSec: Long,
    ): TransferOutcome {
        val accepted = transfer.accept(nowEpochSec)
        check(accepted.accountId == account.id) { "transfer for another account" }
        val updated =
            memberships.map { membership ->
                when (membership.userId) {
                    transfer.toUserId -> membership.withRole(Role.OWNER)
                    transfer.fromUserId ->
                        membership.withRole(
                            if (transfer.keepPreviousOwnerAsAdmin) Role.ADMIN else Role.EDITOR,
                        )
                    else -> membership
                }
            }
        val updatedAccount =
            account.copy(
                ownerUserId = transfer.toUserId,
                updatedAtEpochSec = nowEpochSec,
                revision = account.revision.next(),
            )
        return TransferOutcome(updatedAccount, updated)
    }
}

/** Account deletion lifecycle with grace period and legal hold support. */
data class DeletionRequest(
    val accountId: String,
    val requestedByUserId: String,
    val requestedAtEpochSec: Long,
    val scheduledAtEpochSec: Long,
    val reason: String = "",
    val legalHold: Boolean = false,
    val exportCompletedAtEpochSec: Long? = null,
    val canceledAtEpochSec: Long? = null,
) {
    fun isDue(nowEpochSec: Long): Boolean = canceledAtEpochSec == null && !legalHold && nowEpochSec >= scheduledAtEpochSec

    fun daysRemaining(nowEpochSec: Long): Long = maxOf(0L, (scheduledAtEpochSec - nowEpochSec) / 86_400L)

    fun cancel(nowEpochSec: Long): DeletionRequest {
        check(canceledAtEpochSec == null) { "already canceled" }
        return copy(canceledAtEpochSec = nowEpochSec)
    }

    fun withLegalHold(hold: Boolean): DeletionRequest = copy(legalHold = hold)

    fun markExportCompleted(nowEpochSec: Long): DeletionRequest = copy(exportCompletedAtEpochSec = nowEpochSec)

    fun blockers(nowEpochSec: Long): List<String> {
        val result = mutableListOf<String>()
        if (legalHold) result += "legal hold in place"
        if (canceledAtEpochSec != null) result += "deletion canceled"
        if (nowEpochSec < scheduledAtEpochSec) {
            result += "grace period ends ${FactoryTime.formatEpochSec(scheduledAtEpochSec)}"
        }
        return result
    }
}

object AccountLifecycle {
    const val DELETION_GRACE_DAYS: Int = 30

    fun requestDeletion(
        account: Account,
        actor: ActorContext,
        nowEpochSec: Long,
        reason: String = "",
    ): Pair<Account, DeletionRequest> {
        if (!actor.isOwner()) {
            throw FactoryException(
                FactoryErrorCode.OWNERSHIP_REQUIRED,
                "only the owner can delete the account",
            )
        }
        val updated =
            account.transitionTo(
                AccountStatus.PENDING_DELETION,
                nowEpochSec,
                deletionGraceDays = DELETION_GRACE_DAYS,
            )
        val request =
            DeletionRequest(
                accountId = account.id,
                requestedByUserId = actor.userId,
                requestedAtEpochSec = nowEpochSec,
                scheduledAtEpochSec = updated.deletionScheduledAtEpochSec!!,
                reason = reason,
            )
        return updated to request
    }

    fun cancelDeletion(
        account: Account,
        actor: ActorContext,
        nowEpochSec: Long,
    ): Account {
        check(account.status == AccountStatus.PENDING_DELETION) {
            "account is not pending deletion"
        }
        if (!actor.isOwner()) {
            throw FactoryException(
                FactoryErrorCode.OWNERSHIP_REQUIRED,
                "only the owner can cancel deletion",
            )
        }
        return account.transitionTo(AccountStatus.ACTIVE, nowEpochSec)
    }

    /** Multi-account membership summary for account switchers. */
    data class AccountAccess(
        val account: Account,
        val role: Role,
        val lastActiveAtEpochSec: Long?,
    ) {
        fun sortKey(): Long = lastActiveAtEpochSec ?: account.createdAtEpochSec
    }

    fun switcherOrder(accesses: List<AccountAccess>): List<AccountAccess> =
        accesses.sortedWith(
            compareByDescending<AccountAccess> { it.role == Role.OWNER }
                .thenByDescending { it.sortKey() },
        )
}
