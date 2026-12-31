package com.rotalex.videostudio.core.engine.platform

/**
 * Number 101 — authorization: RBAC with attribute conditions and explicit
 * deny override, plus the factory permission catalog.
 *
 * Decision order is fixed and explainable: an explicit deny wins over every
 * allow, an allow needs role grant + satisfied conditions, and anything else
 * is denied by default. Every decision carries the reasons that produced it
 * so the UI/audit log can answer "why was this refused?" without re-running
 * the policy.
 */

/** Sensitivity of a permission; drives step-up auth and audit requirements. */
public enum class PermissionRisk { LOW, MEDIUM, HIGH, CRITICAL }

/** One grantable permission, e.g. `project.render`. */
public data class Permission(
    public val id: String,
    public val resource: String,
    public val action: String,
    public val risk: PermissionRisk,
    public val description: String,
    public val requiresStepUp: Boolean,
    public val audited: Boolean,
) {
    init {
        platformRequire(id == "$resource.$action", "permission.id", "id '$id' must be resource.action")
    }
}

/** A role: a named bundle of permissions, optionally inheriting another role. */
public data class Role(
    public val id: String,
    public val displayName: String,
    public val permissions: Set<String>,
    public val inherits: String? = null,
    public val systemRole: Boolean = false,
) {
    init {
        PlatformIds.requireValid(id, "role")
    }
}

/** Who is asking: a user, an API token, an AI agent (MCP) or the system itself. */
public enum class PrincipalKind { USER, API_TOKEN, AI_AGENT, SYSTEM, ANONYMOUS }

/** The authenticated actor a decision is made for. */
public data class Principal(
    public val id: String,
    public val kind: PrincipalKind,
    public val accountId: String,
    public val roleIds: Set<String>,
    public val directGrants: Set<String> = emptySet(),
    public val directDenies: Set<String> = emptySet(),
    public val attributes: Map<String, String> = emptyMap(),
    public val stepUpVerifiedAtMs: Long? = null,
) {
    init {
        platformRequire(id.isNotBlank(), "principal.id", "principal id must not be blank")
        platformRequire(accountId.isNotBlank(), "principal.account", "account id must not be blank")
    }
}

/** What is being acted on; [ownerAccountId] enables cross-account isolation. */
public data class ResourceRef(
    public val resource: String,
    public val id: String,
    public val ownerAccountId: String,
    public val attributes: Map<String, String> = emptyMap(),
)

/** Attribute condition attached to a policy rule. */
public sealed interface PolicyCondition {
    public fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean

    public fun describe(): String
}

/** Principal and resource belong to the same account (tenant isolation). */
public object SameAccountCondition : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = principal.accountId == resource.ownerAccountId

    override fun describe(): String = "same-account"
}

/** Principal attribute equals a fixed value, e.g. plan=trial. */
public data class PrincipalAttributeEquals(
    public val key: String,
    public val value: String,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = principal.attributes[key] == value

    override fun describe(): String = "principal.$key=$value"
}

/** Resource attribute equals a fixed value, e.g. visibility=public. */
public data class ResourceAttributeEquals(
    public val key: String,
    public val value: String,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = resource.attributes[key] == value

    override fun describe(): String = "resource.$key=$value"
}

/** Principal attribute equals resource attribute, e.g. teamId == ownerTeamId. */
public data class AttributeMatchesResource(
    public val principalKey: String,
    public val resourceKey: String,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean {
        val left = principal.attributes[principalKey] ?: return false
        val right = resource.attributes[resourceKey] ?: return false
        return left == right
    }

    override fun describe(): String = "principal.$principalKey=resource.$resourceKey"
}

/** Step-up authentication happened within [maxAgeMs] (for destructive actions). */
public data class RecentStepUpCondition(
    public val maxAgeMs: Long,
) : PolicyCondition {
    init {
        platformRequire(maxAgeMs > 0, "policy.step_up", "max age must be positive")
    }

    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean {
        val verifiedAt = principal.stepUpVerifiedAtMs ?: return false
        return nowMs - verifiedAt in 0..maxAgeMs
    }

    override fun describe(): String = "step-up-within-${maxAgeMs}ms"
}

/** Only the listed principal kinds (e.g. AI agents may not publish directly). */
public data class PrincipalKindIn(
    public val kinds: Set<PrincipalKind>,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = principal.kind in kinds

    override fun describe(): String = "kind-in-${kinds.joinToString(",") { it.name.lowercase() }}"
}

/** All nested conditions must hold. */
public data class AllConditions(
    public val conditions: List<PolicyCondition>,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = conditions.all { it.evaluate(principal, resource, nowMs) }

    override fun describe(): String = conditions.joinToString(" AND ") { it.describe() }
}

/** At least one nested condition must hold. */
public data class AnyCondition(
    public val conditions: List<PolicyCondition>,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = conditions.any { it.evaluate(principal, resource, nowMs) }

    override fun describe(): String = conditions.joinToString(" OR ") { it.describe() }
}

/** Negation of a nested condition. */
public data class NotCondition(
    public val condition: PolicyCondition,
) : PolicyCondition {
    override fun evaluate(
        principal: Principal,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = !condition.evaluate(principal, resource, nowMs)

    override fun describe(): String = "NOT(${condition.describe()})"
}

/** One allow/deny rule. [permissionPattern] may end in `.*` for a whole resource. */
public data class PolicyRule(
    public val id: String,
    public val effect: Effect,
    public val permissionPattern: String,
    public val roleIds: Set<String> = emptySet(),
    public val principalKinds: Set<PrincipalKind> = emptySet(),
    public val condition: PolicyCondition? = null,
    public val reason: String,
) {
    public enum class Effect { ALLOW, DENY }

    init {
        PlatformIds.requireValid(id, "policy rule")
        platformRequire(reason.isNotBlank(), "policy.reason", "rule '$id' needs a human reason")
    }

    public fun matchesPermission(permissionId: String): Boolean =
        if (permissionPattern.endsWith(".*")) {
            permissionId.startsWith(permissionPattern.dropLast(1))
        } else {
            permissionPattern == permissionId || permissionPattern == "*"
        }

    public fun matchesPrincipal(principal: Principal): Boolean {
        if (roleIds.isNotEmpty() && principal.roleIds.intersect(roleIds).isEmpty()) return false
        if (principalKinds.isNotEmpty() && principal.kind !in principalKinds) return false
        return true
    }
}

/** The outcome of an authorization check, with human-readable reasons. */
public data class AuthorizationDecision(
    public val allowed: Boolean,
    public val permissionId: String,
    public val reasons: List<String>,
    public val matchedRuleIds: List<String>,
    public val requiresStepUp: Boolean,
    public val audited: Boolean,
) {
    /** One-line explanation for logs and error responses. */
    public fun explain(): String = (if (allowed) "ALLOW " else "DENY ") + permissionId + ": " + reasons.joinToString("; ")
}

/**
 * Policy engine over a fixed permission catalog, role set and rule list.
 * Role inheritance is resolved once at construction; cycles are rejected.
 */
public class PolicyEngine(
    permissions: List<Permission>,
    roles: List<Role>,
    private val rules: List<PolicyRule>,
) {
    private val permissionsById: Map<String, Permission> = permissions.associateBy { it.id }
    private val rolesById: Map<String, Role> = roles.associateBy { it.id }
    private val expandedRolePermissions: Map<String, Set<String>>

    init {
        platformRequire(permissionsById.size == permissions.size, "policy.duplicate_permission", "duplicate permission id")
        platformRequire(rolesById.size == roles.size, "policy.duplicate_role", "duplicate role id")
        for (role in roles) {
            for (permissionId in role.permissions) {
                platformRequire(
                    permissionId in permissionsById,
                    "policy.unknown_permission",
                    "role '${role.id}' grants unknown '$permissionId'",
                )
            }
            if (role.inherits != null) {
                platformRequire(role.inherits in rolesById, "policy.unknown_role", "role '${role.id}' inherits unknown '${role.inherits}'")
            }
        }
        expandedRolePermissions = roles.associate { it.id to expandRole(it.id, HashSet()) }
    }

    private fun expandRole(
        roleId: String,
        visiting: MutableSet<String>,
    ): Set<String> {
        platformRequire(visiting.add(roleId), "policy.role_cycle", "role inheritance cycle at '$roleId'")
        val role = rolesById.getValue(roleId)
        val inherited = role.inherits?.let { expandRole(it, visiting) } ?: emptySet()
        visiting.remove(roleId)
        return inherited + role.permissions
    }

    /** All permissions a principal holds through roles plus direct grants, minus denies. */
    public fun effectivePermissions(principal: Principal): Set<String> {
        val granted = HashSet<String>()
        for (roleId in principal.roleIds) {
            expandedRolePermissions[roleId]?.let { granted.addAll(it) }
        }
        granted.addAll(principal.directGrants)
        granted.removeAll(principal.directDenies)
        return granted
    }

    /**
     * Decides whether [principal] may perform [permissionId] on [resource]
     * at [nowMs]. Deny rules and direct denies win; unknown permissions and
     * cross-account access are denied unless a rule explicitly allows them.
     */
    public fun authorize(
        principal: Principal,
        permissionId: String,
        resource: ResourceRef,
        nowMs: Long,
    ): AuthorizationDecision {
        val permission =
            permissionsById[permissionId]
                ?: return AuthorizationDecision(
                    allowed = false,
                    permissionId = permissionId,
                    reasons = listOf("unknown permission"),
                    matchedRuleIds = emptyList(),
                    requiresStepUp = false,
                    audited = true,
                )
        val reasons = ArrayList<String>()
        val matched = ArrayList<String>()
        if (permissionId in principal.directDenies) {
            return deny(permission, listOf("explicit direct deny on principal"), matched)
        }
        val applicable = rules.filter { it.matchesPermission(permissionId) && it.matchesPrincipal(principal) }
        for (rule in applicable) {
            val conditionHolds = rule.condition?.evaluate(principal, resource, nowMs) ?: true
            if (rule.effect == PolicyRule.Effect.DENY && conditionHolds) {
                matched.add(rule.id)
                reasons.add("deny rule '${rule.id}': ${rule.reason}")
                return deny(permission, reasons, matched)
            }
        }
        val held = effectivePermissions(principal)
        val grantedByRoleOrDirect = permissionId in held
        var allowedByRule = false
        for (rule in applicable) {
            if (rule.effect != PolicyRule.Effect.ALLOW) continue
            val conditionHolds = rule.condition?.evaluate(principal, resource, nowMs) ?: true
            if (conditionHolds) {
                matched.add(rule.id)
                reasons.add("allow rule '${rule.id}': ${rule.reason}")
                allowedByRule = true
            } else {
                reasons.add("allow rule '${rule.id}' condition not met (${rule.condition?.describe()})")
            }
        }
        if (principal.accountId != resource.ownerAccountId && !allowedByRule) {
            reasons.add("cross-account access without an explicit allow rule")
            return deny(permission, reasons, matched)
        }
        if (!grantedByRoleOrDirect && !allowedByRule) {
            reasons.add("principal does not hold the permission")
            return deny(permission, reasons, matched)
        }
        if (permission.requiresStepUp) {
            val stepUp = RecentStepUpCondition(STEP_UP_MAX_AGE_MS)
            if (!stepUp.evaluate(principal, resource, nowMs)) {
                reasons.add("step-up authentication required and not recent")
                return AuthorizationDecision(false, permissionId, reasons, matched, true, permission.audited)
            }
            reasons.add("step-up authentication is recent")
        }
        if (grantedByRoleOrDirect) reasons.add("granted by role/direct grant")
        return AuthorizationDecision(true, permissionId, reasons, matched, permission.requiresStepUp, permission.audited)
    }

    private fun deny(
        permission: Permission,
        reasons: List<String>,
        matched: List<String>,
    ): AuthorizationDecision = AuthorizationDecision(false, permission.id, reasons, matched, permission.requiresStepUp, permission.audited)

    /** Convenience boolean form of [authorize]. */
    public fun isAllowed(
        principal: Principal,
        permissionId: String,
        resource: ResourceRef,
        nowMs: Long,
    ): Boolean = authorize(principal, permissionId, resource, nowMs).allowed

    /** Permissions from [permissionIds] the principal may perform on [resource]. */
    public fun filterAllowed(
        principal: Principal,
        permissionIds: Collection<String>,
        resource: ResourceRef,
        nowMs: Long,
    ): List<String> = permissionIds.filter { isAllowed(principal, it, resource, nowMs) }

    public companion object {
        public const val STEP_UP_MAX_AGE_MS: Long = 5 * 60 * 1000L
    }
}

/** Quota check result: used/limit plus how much headroom remains. */
public data class QuotaStatus(
    public val quotaId: String,
    public val used: Long,
    public val limit: Long,
) {
    init {
        platformRequire(used >= 0 && limit >= 0, "quota.negative", "quota values must not be negative")
    }

    public val remaining: Long get() = maxOf(0L, limit - used)
    public val exceeded: Boolean get() = used > limit
    public val fractionUsed: Double get() = if (limit == 0L) 1.0 else used.toDouble() / limit.toDouble()

    public fun wouldExceed(additional: Long): Boolean = used + additional > limit

    public fun warnAt(thresholdFraction: Double): Boolean = fractionUsed >= clamp01(thresholdFraction)
}

/**
 * The factory permission catalog. Risk drives defaults: HIGH and CRITICAL
 * are audited, CRITICAL additionally requires recent step-up authentication.
 */
public object FactoryPermissions {
    public val all: List<Permission> =
        listOf(
            Permission(
                id = "account.view",
                resource = "account",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view account profile and plan",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "account.edit",
                resource = "account",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit account profile",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "account.manage-billing",
                resource = "account",
                action = "manage-billing",
                risk = PermissionRisk.CRITICAL,
                description = "change plan and payment method",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "account.delete",
                resource = "account",
                action = "delete",
                risk = PermissionRisk.CRITICAL,
                description = "delete the account and all data",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "account.export",
                resource = "account",
                action = "export",
                risk = PermissionRisk.HIGH,
                description = "export all account data",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "account.transfer-ownership",
                resource = "account",
                action = "transfer-ownership",
                risk = PermissionRisk.CRITICAL,
                description = "transfer account ownership",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "team.view",
                resource = "team",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view team members",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "team.invite",
                resource = "team",
                action = "invite",
                risk = PermissionRisk.MEDIUM,
                description = "invite a team member",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "team.remove-member",
                resource = "team",
                action = "remove-member",
                risk = PermissionRisk.HIGH,
                description = "remove a team member",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "team.manage-roles",
                resource = "team",
                action = "manage-roles",
                risk = PermissionRisk.HIGH,
                description = "assign roles to members",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "team.delete",
                resource = "team",
                action = "delete",
                risk = PermissionRisk.CRITICAL,
                description = "delete the team",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "project.view",
                resource = "project",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view a project",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "project.create",
                resource = "project",
                action = "create",
                risk = PermissionRisk.MEDIUM,
                description = "create a project",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "project.edit",
                resource = "project",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit project content",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "project.delete",
                resource = "project",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete a project",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "project.duplicate",
                resource = "project",
                action = "duplicate",
                risk = PermissionRisk.MEDIUM,
                description = "duplicate a project",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "project.share",
                resource = "project",
                action = "share",
                risk = PermissionRisk.HIGH,
                description = "share a project outside the account",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "project.render",
                resource = "project",
                action = "render",
                risk = PermissionRisk.MEDIUM,
                description = "enqueue a render",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "project.export",
                resource = "project",
                action = "export",
                risk = PermissionRisk.MEDIUM,
                description = "export a project bundle",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "video.view",
                resource = "video",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view a video",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "video.edit",
                resource = "video",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit video metadata",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "video.delete",
                resource = "video",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete a video",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "video.download",
                resource = "video",
                action = "download",
                risk = PermissionRisk.MEDIUM,
                description = "download rendered output",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "video.publish",
                resource = "video",
                action = "publish",
                risk = PermissionRisk.HIGH,
                description = "publish to a connected channel",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "video.schedule",
                resource = "video",
                action = "schedule",
                risk = PermissionRisk.MEDIUM,
                description = "schedule publication",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "template.view",
                resource = "template",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view templates",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "template.create",
                resource = "template",
                action = "create",
                risk = PermissionRisk.MEDIUM,
                description = "create a template",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "template.edit",
                resource = "template",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit a template",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "template.delete",
                resource = "template",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete a template",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "template.publish",
                resource = "template",
                action = "publish",
                risk = PermissionRisk.HIGH,
                description = "publish a template to the gallery",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "preset.view",
                resource = "preset",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view presets",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "preset.create",
                resource = "preset",
                action = "create",
                risk = PermissionRisk.MEDIUM,
                description = "create a preset",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "preset.edit",
                resource = "preset",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit a preset",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "preset.delete",
                resource = "preset",
                action = "delete",
                risk = PermissionRisk.MEDIUM,
                description = "delete a preset",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "preset.install",
                resource = "preset",
                action = "install",
                risk = PermissionRisk.MEDIUM,
                description = "install a preset pack",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "character.view",
                resource = "character",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view characters",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "character.create",
                resource = "character",
                action = "create",
                risk = PermissionRisk.MEDIUM,
                description = "create a character",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "character.edit",
                resource = "character",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit rig/face/behavior",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "character.delete",
                resource = "character",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete a character",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "character.export",
                resource = "character",
                action = "export",
                risk = PermissionRisk.MEDIUM,
                description = "export a character pack",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "asset.view",
                resource = "asset",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view assets",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "asset.upload",
                resource = "asset",
                action = "upload",
                risk = PermissionRisk.MEDIUM,
                description = "upload an asset",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "asset.delete",
                resource = "asset",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete an asset",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "asset.license-check",
                resource = "asset",
                action = "license-check",
                risk = PermissionRisk.LOW,
                description = "view asset license status",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "render.enqueue",
                resource = "render",
                action = "enqueue",
                risk = PermissionRisk.MEDIUM,
                description = "enqueue a render job",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "render.cancel",
                resource = "render",
                action = "cancel",
                risk = PermissionRisk.MEDIUM,
                description = "cancel a render job",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "render.view-logs",
                resource = "render",
                action = "view-logs",
                risk = PermissionRisk.LOW,
                description = "view render logs",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "render.priority",
                resource = "render",
                action = "priority",
                risk = PermissionRisk.HIGH,
                description = "raise render priority above quota",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "backup.create",
                resource = "backup",
                action = "create",
                risk = PermissionRisk.HIGH,
                description = "create a backup",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "backup.restore",
                resource = "backup",
                action = "restore",
                risk = PermissionRisk.CRITICAL,
                description = "restore from a backup",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "backup.delete",
                resource = "backup",
                action = "delete",
                risk = PermissionRisk.CRITICAL,
                description = "delete a backup",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "backup.download",
                resource = "backup",
                action = "download",
                risk = PermissionRisk.HIGH,
                description = "download a backup archive",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "backup.schedule",
                resource = "backup",
                action = "schedule",
                risk = PermissionRisk.MEDIUM,
                description = "change backup schedule",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "migration.plan",
                resource = "migration",
                action = "plan",
                risk = PermissionRisk.LOW,
                description = "plan a schema migration",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "migration.apply",
                resource = "migration",
                action = "apply",
                risk = PermissionRisk.CRITICAL,
                description = "apply a schema migration",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "migration.rollback",
                resource = "migration",
                action = "rollback",
                risk = PermissionRisk.CRITICAL,
                description = "roll back a schema migration",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "import.preview",
                resource = "import",
                action = "preview",
                risk = PermissionRisk.LOW,
                description = "preview an import bundle",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "import.apply",
                resource = "import",
                action = "apply",
                risk = PermissionRisk.HIGH,
                description = "apply an import bundle",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "import.overwrite",
                resource = "import",
                action = "overwrite",
                risk = PermissionRisk.CRITICAL,
                description = "import overwriting existing entities",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "export.create",
                resource = "export",
                action = "create",
                risk = PermissionRisk.MEDIUM,
                description = "create an export bundle",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "export.download",
                resource = "export",
                action = "download",
                risk = PermissionRisk.HIGH,
                description = "download an export bundle",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "update.check",
                resource = "update",
                action = "check",
                risk = PermissionRisk.LOW,
                description = "check for updates",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "update.install",
                resource = "update",
                action = "install",
                risk = PermissionRisk.HIGH,
                description = "install an update",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "update.rollback",
                resource = "update",
                action = "rollback",
                risk = PermissionRisk.HIGH,
                description = "roll back an update",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "update.manage-channel",
                resource = "update",
                action = "manage-channel",
                risk = PermissionRisk.HIGH,
                description = "change update channel/rollout",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "api-token.view",
                resource = "api-token",
                action = "view",
                risk = PermissionRisk.MEDIUM,
                description = "view API tokens",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "api-token.create",
                resource = "api-token",
                action = "create",
                risk = PermissionRisk.HIGH,
                description = "create an API token",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "api-token.revoke",
                resource = "api-token",
                action = "revoke",
                risk = PermissionRisk.HIGH,
                description = "revoke an API token",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "mcp.connect",
                resource = "mcp",
                action = "connect",
                risk = PermissionRisk.MEDIUM,
                description = "connect an AI agent via MCP",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "mcp.dry-run",
                resource = "mcp",
                action = "dry-run",
                risk = PermissionRisk.LOW,
                description = "run MCP operations in dry-run",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "mcp.execute",
                resource = "mcp",
                action = "execute",
                risk = PermissionRisk.HIGH,
                description = "execute MCP operations",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "mcp.approve",
                resource = "mcp",
                action = "approve",
                risk = PermissionRisk.HIGH,
                description = "approve pending MCP operations",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "audit.view",
                resource = "audit",
                action = "view",
                risk = PermissionRisk.MEDIUM,
                description = "view the audit log",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "audit.export",
                resource = "audit",
                action = "export",
                risk = PermissionRisk.HIGH,
                description = "export the audit log",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "audit.verify",
                resource = "audit",
                action = "verify",
                risk = PermissionRisk.LOW,
                description = "verify audit chain integrity",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "security.view",
                resource = "security",
                action = "view",
                risk = PermissionRisk.MEDIUM,
                description = "view security settings",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "security.manage-sessions",
                resource = "security",
                action = "manage-sessions",
                risk = PermissionRisk.HIGH,
                description = "revoke sessions",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "security.manage-keys",
                resource = "security",
                action = "manage-keys",
                risk = PermissionRisk.CRITICAL,
                description = "rotate encryption keys",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "security.manage-policy",
                resource = "security",
                action = "manage-policy",
                risk = PermissionRisk.CRITICAL,
                description = "edit authorization policy",
                requiresStepUp = true,
                audited = true,
            ),
            Permission(
                id = "publish.connect-channel",
                resource = "publish",
                action = "connect-channel",
                risk = PermissionRisk.HIGH,
                description = "connect a publishing channel",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "publish.disconnect-channel",
                resource = "publish",
                action = "disconnect-channel",
                risk = PermissionRisk.HIGH,
                description = "disconnect a publishing channel",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "publish.view-analytics",
                resource = "publish",
                action = "view-analytics",
                risk = PermissionRisk.LOW,
                description = "view publishing analytics",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "design.view-tokens",
                resource = "design",
                action = "view-tokens",
                risk = PermissionRisk.LOW,
                description = "view design tokens",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "design.edit-tokens",
                resource = "design",
                action = "edit-tokens",
                risk = PermissionRisk.MEDIUM,
                description = "edit design tokens",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "design.run-check",
                resource = "design",
                action = "run-check",
                risk = PermissionRisk.LOW,
                description = "run the design check",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "design.override-check",
                resource = "design",
                action = "override-check",
                risk = PermissionRisk.HIGH,
                description = "override a failing design check",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "director.view",
                resource = "director",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view director plans",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "director.edit",
                resource = "director",
                action = "edit",
                risk = PermissionRisk.MEDIUM,
                description = "edit shot plans",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "director.auto-direct",
                resource = "director",
                action = "auto-direct",
                risk = PermissionRisk.MEDIUM,
                description = "run automatic directing",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "quota.view",
                resource = "quota",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view quota usage",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "quota.raise",
                resource = "quota",
                action = "raise",
                risk = PermissionRisk.HIGH,
                description = "raise a quota limit",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "plugin.view",
                resource = "plugin",
                action = "view",
                risk = PermissionRisk.LOW,
                description = "view installed plugins",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "plugin.install",
                resource = "plugin",
                action = "install",
                risk = PermissionRisk.HIGH,
                description = "install a plugin",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "plugin.remove",
                resource = "plugin",
                action = "remove",
                risk = PermissionRisk.HIGH,
                description = "remove a plugin",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "plugin.configure",
                resource = "plugin",
                action = "configure",
                risk = PermissionRisk.MEDIUM,
                description = "configure a plugin",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "webhook.view",
                resource = "webhook",
                action = "view",
                risk = PermissionRisk.MEDIUM,
                description = "view webhooks",
                requiresStepUp = false,
                audited = false,
            ),
            Permission(
                id = "webhook.create",
                resource = "webhook",
                action = "create",
                risk = PermissionRisk.HIGH,
                description = "create a webhook",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "webhook.delete",
                resource = "webhook",
                action = "delete",
                risk = PermissionRisk.HIGH,
                description = "delete a webhook",
                requiresStepUp = false,
                audited = true,
            ),
            Permission(
                id = "webhook.test",
                resource = "webhook",
                action = "test",
                risk = PermissionRisk.MEDIUM,
                description = "send a webhook test event",
                requiresStepUp = false,
                audited = false,
            ),
        )

    private val byId: Map<String, Permission> = all.associateBy { it.id }

    public fun find(id: String): Permission? = byId[id]

    public fun require(id: String): Permission = byId[id] ?: throw PlatformException("permission.unknown", "unknown permission '$id'")

    public fun forResource(resource: String): List<Permission> = all.filter { it.resource == resource }

    public fun resources(): Set<String> = all.map { it.resource }.toSet()

    public fun atLeastRisk(risk: PermissionRisk): List<Permission> = all.filter { it.risk.ordinal >= risk.ordinal }
}

/** Built-in roles. Custom roles are data; these ship with every account. */
public object FactoryRoles {
    private fun ids(
        resource: String,
        vararg actions: String,
    ): Set<String> = actions.map { "$resource.$it" }.toSet()

    private fun allOf(vararg resources: String): Set<String> =
        FactoryPermissions.all
            .filter { it.resource in resources }
            .map { it.id }
            .toSet()

    public val viewer: Role =
        Role(
            id = "viewer",
            displayName = "Viewer",
            permissions =
                FactoryPermissions.all
                    .filter {
                        it.action in
                            setOf(
                                "view",
                                "view-logs",
                                "view-tokens",
                                "view-analytics",
                                "license-check",
                                "check",
                                "plan",
                                "preview",
                                "verify",
                                "run-check",
                                "dry-run",
                            )
                    }.map { it.id }
                    .toSet(),
            systemRole = true,
        )

    public val editor: Role =
        Role(
            id = "editor",
            displayName = "Editor",
            permissions =
                (
                    allOf("project", "template", "preset", "character", "asset", "design", "director") -
                        setOf("template.publish")
                ) +
                    ids("video", "view", "edit", "download") +
                    ids("render", "enqueue", "cancel") +
                    ids("export", "create") +
                    ids("import", "preview") +
                    ids("account", "view") +
                    ids("team", "view") +
                    ids("quota", "view"),
            inherits = "viewer",
            systemRole = true,
        )

    public val publisher: Role =
        Role(
            id = "publisher",
            displayName = "Publisher",
            permissions =
                ids("video", "publish", "schedule") +
                    ids("publish", "view-analytics") +
                    ids("template", "publish"),
            inherits = "editor",
            systemRole = true,
        )

    public val admin: Role =
        Role(
            id = "admin",
            displayName = "Admin",
            permissions =
                FactoryPermissions.all
                    .filter { it.risk != PermissionRisk.CRITICAL }
                    .map { it.id }
                    .toSet(),
            inherits = "publisher",
            systemRole = true,
        )

    public val owner: Role =
        Role(
            id = "owner",
            displayName = "Owner",
            permissions = FactoryPermissions.all.map { it.id }.toSet(),
            inherits = "admin",
            systemRole = true,
        )

    /** Least-privilege role for AI agents driving the factory over MCP. */
    public val aiAgent: Role =
        Role(
            id = "ai-agent",
            displayName = "AI agent",
            permissions =
                ids("project", "view", "create", "edit", "render") +
                    ids("video", "view") +
                    ids("template", "view") +
                    ids("preset", "view") +
                    ids("character", "view", "edit") +
                    ids("director", "view", "edit", "auto-direct") +
                    ids("design", "view-tokens", "run-check") +
                    ids("mcp", "dry-run") +
                    ids("render", "enqueue", "view-logs"),
            systemRole = true,
        )

    public val all: List<Role> = listOf(viewer, editor, publisher, admin, owner, aiAgent)
}

/**
 * Default guard rules shipped with the factory. Accounts may add rules, but
 * these encode invariants: AI agents never publish or delete directly, and
 * anonymous principals can do nothing.
 */
public object FactoryPolicy {
    public val defaultRules: List<PolicyRule> =
        listOf(
            PolicyRule(
                id = "deny-anonymous",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "*",
                principalKinds = setOf(PrincipalKind.ANONYMOUS),
                reason = "anonymous principals have no factory access",
            ),
            PolicyRule(
                id = "deny-ai-publish",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "video.publish",
                principalKinds = setOf(PrincipalKind.AI_AGENT),
                reason = "AI agents prepare publications; a human publishes",
            ),
            PolicyRule(
                id = "deny-ai-delete",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "project.delete",
                principalKinds = setOf(PrincipalKind.AI_AGENT),
                reason = "AI agents cannot delete projects",
            ),
            PolicyRule(
                id = "deny-ai-security",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "security.*",
                principalKinds = setOf(PrincipalKind.AI_AGENT),
                reason = "AI agents cannot touch security settings",
            ),
            PolicyRule(
                id = "deny-ai-backup-restore",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "backup.restore",
                principalKinds = setOf(PrincipalKind.AI_AGENT),
                reason = "restores are human-only",
            ),
            PolicyRule(
                id = "deny-token-account-delete",
                effect = PolicyRule.Effect.DENY,
                permissionPattern = "account.delete",
                principalKinds = setOf(PrincipalKind.API_TOKEN),
                reason = "account deletion needs an interactive session",
            ),
            PolicyRule(
                id = "allow-public-template-view",
                effect = PolicyRule.Effect.ALLOW,
                permissionPattern = "template.view",
                condition = ResourceAttributeEquals("visibility", "public"),
                reason = "public gallery templates are viewable cross-account",
            ),
            PolicyRule(
                id = "allow-public-preset-view",
                effect = PolicyRule.Effect.ALLOW,
                permissionPattern = "preset.view",
                condition = ResourceAttributeEquals("visibility", "public"),
                reason = "public preset packs are viewable cross-account",
            ),
        )

    /** Engine wired with the factory catalog, roles and default rules. */
    public fun engine(extraRules: List<PolicyRule> = emptyList()): PolicyEngine =
        PolicyEngine(FactoryPermissions.all, FactoryRoles.all, defaultRules + extraRules)
}
