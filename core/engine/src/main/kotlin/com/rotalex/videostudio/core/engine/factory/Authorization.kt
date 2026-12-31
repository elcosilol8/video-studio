package com.rotalex.videostudio.core.engine.factory

/** Who is acting, in which account, with which memberships and teams. */
data class ActorContext(
    val userId: String,
    val accountId: String,
    val membership: Membership?,
    val customRole: CustomRole? = null,
    val teamIds: Set<String> = emptySet(),
    val isAiAgent: Boolean = false,
    val apiKeyScopes: Set<Permission>? = null,
    val sessionElevatedUntilEpochSec: Long? = null,
) {
    val role: Role? get() = membership?.takeIf { it.isActive }?.role

    fun isMember(): Boolean = membership?.isActive == true

    fun isOwner(): Boolean = role == Role.OWNER

    fun isElevated(nowEpochSec: Long): Boolean = (sessionElevatedUntilEpochSec ?: 0L) > nowEpochSec
}

data class AuthorizationDecision(
    val allowed: Boolean,
    val permission: Permission,
    val reason: String,
    val matchedGrant: PermissionGrant? = null,
    val requiresConfirmation: Boolean = false,
) {
    fun requireAllowed() {
        if (!allowed) throw FactoryException(FactoryErrorCode.FORBIDDEN, reason)
    }
}

/**
 * Permission evaluation with a fixed precedence, most specific first:
 * explicit deny > explicit allow > custom role > built-in role default.
 * API-key scopes intersect everything: a key can never exceed its scopes,
 * even when the owning member could. Critical permissions additionally
 * require an elevated (recently re-authenticated) session for humans.
 */
object Authorization {
    fun evaluate(
        actor: ActorContext,
        permission: Permission,
        scope: PermissionScope = PermissionScope.AccountWide,
        nowEpochSec: Long,
        requireElevationForCritical: Boolean = true,
    ): AuthorizationDecision {
        val membership =
            actor.membership
                ?: return deny(permission, "not a member of this account")
        if (membership.accountId != actor.accountId) {
            return deny(permission, "membership belongs to another account")
        }
        if (!membership.isActive) {
            return deny(permission, "membership is ${membership.status}")
        }
        if (actor.apiKeyScopes != null && permission !in actor.apiKeyScopes) {
            return deny(permission, "api key scope does not include ${permission.key()}")
        }
        val grants =
            collectGrants(actor)
                .filter { it.permission == permission && it.isActive(nowEpochSec) }
                .filter { it.scope.covers(scope) || it.scope == scope }
                .sortedWith(
                    compareByDescending<PermissionGrant> { it.scope.specificity }
                        .thenBy { if (it.effect == GrantEffect.DENY) 0 else 1 },
                )
        val top = grants.firstOrNull()
        if (top != null && top.effect == GrantEffect.DENY) {
            return AuthorizationDecision(
                false,
                permission,
                "explicit deny: ${top.describe()}",
                top,
            )
        }
        val baseAllowed = permission.grantedTo(membership.role)
        val customAllowed =
            actor.customRole
                ?.effectivePermissions(nowEpochSec)
                ?.contains(permission) == true
        val allowed = top?.effect == GrantEffect.ALLOW || customAllowed || baseAllowed
        if (!allowed) {
            return deny(
                permission,
                "role ${membership.role} lacks ${permission.key()}",
            )
        }
        if (requireElevationForCritical &&
            permission.risk == RiskLevel.CRITICAL &&
            !actor.isAiAgent &&
            actor.apiKeyScopes == null &&
            !actor.isElevated(nowEpochSec)
        ) {
            return AuthorizationDecision(
                false,
                permission,
                "critical permission ${permission.key()} requires re-authentication",
                top,
                requiresConfirmation = true,
            )
        }
        val source =
            when {
                top?.effect == GrantEffect.ALLOW -> "explicit grant ${top.describe()}"
                customAllowed && !baseAllowed -> "custom role ${actor.customRole?.name}"
                else -> "role ${membership.role}"
            }
        return AuthorizationDecision(
            true,
            permission,
            "allowed by $source",
            top,
            requiresConfirmation = permission.requiresConfirmation(),
        )
    }

    private fun deny(
        permission: Permission,
        reason: String,
    ): AuthorizationDecision = AuthorizationDecision(false, permission, reason)

    private fun collectGrants(actor: ActorContext): List<PermissionGrant> {
        val fromMembership = actor.membership?.extraGrants ?: emptyList()
        val fromCustomRole = actor.customRole?.grants ?: emptyList()
        return fromMembership + fromCustomRole
    }

    fun can(
        actor: ActorContext,
        permission: Permission,
        scope: PermissionScope = PermissionScope.AccountWide,
        nowEpochSec: Long,
    ): Boolean = evaluate(actor, permission, scope, nowEpochSec).allowed

    fun require(
        actor: ActorContext,
        permission: Permission,
        scope: PermissionScope = PermissionScope.AccountWide,
        nowEpochSec: Long,
    ) {
        evaluate(actor, permission, scope, nowEpochSec).requireAllowed()
    }

    /** Effective permission set at account scope (for UI capability flags). */
    fun effectivePermissions(
        actor: ActorContext,
        nowEpochSec: Long,
    ): Set<Permission> {
        val membership = actor.membership?.takeIf { it.isActive } ?: return emptySet()
        var result = Permission.forRole(membership.role)
        actor.customRole?.let { result = result + it.effectivePermissions(nowEpochSec) }
        for (grant in collectGrants(actor).filter { it.isActive(nowEpochSec) }) {
            if (grant.scope == PermissionScope.AccountWide) {
                result =
                    if (grant.effect == GrantEffect.ALLOW) {
                        result + grant.permission
                    } else {
                        result - grant.permission
                    }
            }
        }
        actor.apiKeyScopes?.let { result = result intersect it }
        return result
    }

    /** Capability flags grouped by resource, e.g. for rendering toolbars. */
    fun capabilitiesByResource(
        actor: ActorContext,
        nowEpochSec: Long,
    ): Map<Resource, Set<Action>> =
        effectivePermissions(actor, nowEpochSec)
            .groupBy { it.resource }
            .mapValues { (_, perms) -> perms.map { it.action }.toSet() }

    /**
     * Delegation guard: an actor may only grant permissions they hold, and
     * never owner-only or critical ones unless they are the owner.
     */
    fun canDelegate(
        actor: ActorContext,
        grant: PermissionGrant,
        nowEpochSec: Long,
    ): FResult<Unit> {
        if (!can(actor, grant.permission, grant.scope, nowEpochSec)) {
            return fErr(
                FactoryErrorCode.FORBIDDEN,
                "cannot delegate ${grant.permission.key()} you do not hold",
            )
        }
        if (grant.permission.risk == RiskLevel.CRITICAL && !actor.isOwner()) {
            return fErr(
                FactoryErrorCode.FORBIDDEN,
                "only the owner can delegate critical permissions",
            )
        }
        if ((grant.expiresAtEpochSec ?: Long.MAX_VALUE) <= nowEpochSec) {
            return fErr(FactoryErrorCode.VALIDATION, "grant already expired")
        }
        return fOk(Unit)
    }

    /** Role assignment guard mirroring [Role.assignableBy] plus last-owner. */
    fun canAssignRole(
        actor: ActorContext,
        target: Membership,
        newRole: Role,
        allMemberships: List<Membership>,
    ): FResult<Unit> {
        val actorRole =
            actor.role
                ?: return fErr(FactoryErrorCode.FORBIDDEN, "not a member")
        if (newRole !in Role.assignableBy(actorRole)) {
            return fErr(
                FactoryErrorCode.FORBIDDEN,
                "$actorRole cannot assign role $newRole",
            )
        }
        if (target.userId == actor.userId && !actor.isOwner()) {
            return fErr(FactoryErrorCode.FORBIDDEN, "cannot change your own role")
        }
        if (target.role == Role.OWNER && newRole != Role.OWNER) {
            return SeatAccounting.guardLastOwner(allMemberships, target.userId)
        }
        return fOk(Unit)
    }
}
