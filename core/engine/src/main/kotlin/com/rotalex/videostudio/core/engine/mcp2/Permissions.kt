package com.rotalex.videostudio.core.engine.mcp2

/**
 * Permission model for AI-driven operations.
 *
 * An MCP client is a confused-deputy risk: a model with a broad token can be
 * talked into destructive calls by untrusted content. The defenses layered
 * here, in evaluation order:
 *  1. Scopes are narrow (`videos:write`, `renders:enqueue`, `publish:write`)
 *     and never implied by broader ones except through explicit role bundles.
 *  2. Grants are bound to an account and optionally to specific projects;
 *     cross-account access is impossible by construction.
 *  3. Deny rules beat allow rules, always.
 *  4. Destructive and publishing actions need a risk tier the grant allows,
 *     and above a threshold they need a human approval (see Approvals.kt).
 *  5. Delegation only attenuates: a grant derived from another can never
 *     exceed its parent in scope, projects, expiry or risk tier.
 *  6. Time is a parameter ([nowMs] everywhere); nothing reads the wall clock,
 *     so policy evaluation is deterministic and replayable from audit logs.
 */

/** Risk tier of an operation; higher tiers need stronger grants and approvals. */
enum class RiskTier(
    val level: Int,
    val label: String,
) {
    READ(0, "read"),
    WRITE(1, "write"),
    EXPENSIVE(2, "expensive"), // renders, batch jobs: burns quota/money
    DESTRUCTIVE(3, "destructive"), // deletes, overwrites published work
    PUBLISH(4, "publish"), // leaves the factory: public distribution
    ADMIN(5, "admin"), // members, billing, tokens
    ;

    fun atLeast(other: RiskTier): Boolean = level >= other.level

    companion object {
        fun fromLabel(label: String): RiskTier? = entries.firstOrNull { it.label == label }
    }
}

/**
 * A scope string `resource:action`, e.g. `videos:write`. Wildcards are only
 * allowed as a whole segment (`videos:*`, `*:read`) and never both.
 */
data class Scope(
    val resource: String,
    val action: String,
) {
    init {
        require(resource.matches(SEGMENT)) { "invalid scope resource: $resource" }
        require(action.matches(SEGMENT)) { "invalid scope action: $action" }
        require(!(resource == "*" && action == "*")) { "scope *:* is forbidden; enumerate scopes explicitly" }
    }

    /** True when this (granted) scope covers [required]. */
    fun covers(required: Scope): Boolean =
        (resource == "*" || resource == required.resource) &&
            (action == "*" || action == required.action)

    override fun toString(): String = "$resource:$action"

    companion object {
        private val SEGMENT = Regex("\\*|[a-z][a-z0-9_-]*")

        fun parse(text: String): Scope {
            val parts = text.split(":")
            require(parts.size == 2) { "scope must be resource:action, got '$text'" }
            return Scope(parts[0], parts[1])
        }

        fun parseOrNull(text: String): Scope? =
            try {
                parse(text)
            } catch (e: IllegalArgumentException) {
                null
            }
    }
}

/** Canonical scope names for the factory surface. */
object Scopes {
    val ACCOUNT_READ = Scope("account", "read")
    val ACCOUNT_ADMIN = Scope("account", "admin")
    val MEMBERS_READ = Scope("members", "read")
    val MEMBERS_WRITE = Scope("members", "write")
    val PROJECTS_READ = Scope("projects", "read")
    val PROJECTS_WRITE = Scope("projects", "write")
    val PROJECTS_DELETE = Scope("projects", "delete")
    val VIDEOS_READ = Scope("videos", "read")
    val VIDEOS_WRITE = Scope("videos", "write")
    val VIDEOS_DELETE = Scope("videos", "delete")
    val SCENES_WRITE = Scope("scenes", "write")
    val ASSETS_READ = Scope("assets", "read")
    val ASSETS_WRITE = Scope("assets", "write")
    val ASSETS_DELETE = Scope("assets", "delete")
    val PRESETS_READ = Scope("presets", "read")
    val PRESETS_WRITE = Scope("presets", "write")
    val TEMPLATES_READ = Scope("templates", "read")
    val TEMPLATES_WRITE = Scope("templates", "write")
    val RENDERS_READ = Scope("renders", "read")
    val RENDERS_ENQUEUE = Scope("renders", "enqueue")
    val RENDERS_CANCEL = Scope("renders", "cancel")
    val PUBLISH_READ = Scope("publish", "read")
    val PUBLISH_WRITE = Scope("publish", "write")
    val ANALYTICS_READ = Scope("analytics", "read")
    val AUDIT_READ = Scope("audit", "read")
    val RECIPES_READ = Scope("recipes", "read")
    val RECIPES_WRITE = Scope("recipes", "write")
    val RECIPES_RUN = Scope("recipes", "run")
    val APPROVALS_READ = Scope("approvals", "read")
    val APPROVALS_DECIDE = Scope("approvals", "decide")
    val TOKENS_ADMIN = Scope("tokens", "admin")
    val BILLING_READ = Scope("billing", "read")
    val BILLING_ADMIN = Scope("billing", "admin")

    val ALL: List<Scope> =
        listOf(
            ACCOUNT_READ,
            ACCOUNT_ADMIN,
            MEMBERS_READ,
            MEMBERS_WRITE,
            PROJECTS_READ,
            PROJECTS_WRITE,
            PROJECTS_DELETE,
            VIDEOS_READ,
            VIDEOS_WRITE,
            VIDEOS_DELETE,
            SCENES_WRITE,
            ASSETS_READ,
            ASSETS_WRITE,
            ASSETS_DELETE,
            PRESETS_READ,
            PRESETS_WRITE,
            TEMPLATES_READ,
            TEMPLATES_WRITE,
            RENDERS_READ,
            RENDERS_ENQUEUE,
            RENDERS_CANCEL,
            PUBLISH_READ,
            PUBLISH_WRITE,
            ANALYTICS_READ,
            AUDIT_READ,
            RECIPES_READ,
            RECIPES_WRITE,
            RECIPES_RUN,
            APPROVALS_READ,
            APPROVALS_DECIDE,
            TOKENS_ADMIN,
            BILLING_READ,
            BILLING_ADMIN,
        )

    /** Read-only bundle: safe default for an AI assistant that only inspects. */
    val READ_ONLY: Set<Scope> = ALL.filter { it.action == "read" }.toSet()

    /** Creator bundle: build and render, but not publish, delete or administer. */
    val CREATOR: Set<Scope> =
        READ_ONLY +
            setOf(
                PROJECTS_WRITE,
                VIDEOS_WRITE,
                SCENES_WRITE,
                ASSETS_WRITE,
                PRESETS_WRITE,
                TEMPLATES_WRITE,
                RENDERS_ENQUEUE,
                RENDERS_CANCEL,
                RECIPES_WRITE,
                RECIPES_RUN,
            )

    /** Publisher bundle: creator plus distribution, still no admin/billing. */
    val PUBLISHER: Set<Scope> = CREATOR + setOf(PUBLISH_WRITE, VIDEOS_DELETE, ASSETS_DELETE)

    /** Owner bundle: everything enumerated. Still not a wildcard. */
    val OWNER: Set<Scope> = ALL.toSet()
}

enum class Role(
    val label: String,
    val scopes: Set<Scope>,
    val maxRiskTier: RiskTier,
) {
    VIEWER("viewer", Scopes.READ_ONLY, RiskTier.READ),
    CREATOR("creator", Scopes.CREATOR, RiskTier.EXPENSIVE),
    PUBLISHER("publisher", Scopes.PUBLISHER, RiskTier.PUBLISH),
    ADMIN("admin", Scopes.OWNER - setOf(Scopes.BILLING_ADMIN, Scopes.TOKENS_ADMIN), RiskTier.DESTRUCTIVE),
    OWNER("owner", Scopes.OWNER, RiskTier.ADMIN),
    ;

    companion object {
        fun fromLabel(label: String): Role? = entries.firstOrNull { it.label == label }
    }
}

/**
 * A grant of authority to one principal (human, AI agent, CI job) inside one
 * account. [projectIds] empty means "all projects in the account"; non-empty
 * restricts every project-scoped operation to that set.
 */
data class Grant(
    val id: String,
    val accountId: String,
    val principalId: String,
    val principalKind: PrincipalKind,
    val scopes: Set<Scope>,
    val maxRiskTier: RiskTier,
    val projectIds: Set<String> = emptySet(),
    val issuedAtMs: Long,
    val expiresAtMs: Long? = null,
    val revokedAtMs: Long? = null,
    /** Parent grant this was attenuated from, when delegated. */
    val parentGrantId: String? = null,
    /** Human-readable purpose, shown in approval prompts and audit. */
    val purpose: String = "",
    /** When true, every non-read call needs a dry-run plan token first. */
    val requireDryRun: Boolean = false,
    /** When true, publish/destructive calls always need human approval. */
    val requireApprovalAbove: RiskTier? = null,
) {
    init {
        require(id.isNotBlank() && accountId.isNotBlank() && principalId.isNotBlank()) {
            "grant ids must not be blank"
        }
        require(expiresAtMs == null || expiresAtMs > issuedAtMs) { "grant expires before it is issued" }
    }

    fun isActiveAt(nowMs: Long): Boolean = revokedAtMs == null && nowMs >= issuedAtMs && (expiresAtMs == null || nowMs < expiresAtMs)

    fun coversScope(required: Scope): Boolean = scopes.any { it.covers(required) }

    fun coversProject(projectId: String?): Boolean = projectId == null || projectIds.isEmpty() || projectId in projectIds

    fun toJson(): JsonObject =
        jObj(
            "id" to jStr(id),
            "accountId" to jStr(accountId),
            "principalId" to jStr(principalId),
            "principalKind" to jStr(principalKind.label),
            "scopes" to scopes.map { it.toString() }.sorted().toJsonArray(),
            "maxRiskTier" to jStr(maxRiskTier.label),
            "projectIds" to projectIds.sorted().toJsonArray(),
            "issuedAtMs" to jNum(issuedAtMs),
            "expiresAtMs" to (expiresAtMs?.let { jNum(it) } ?: JsonNull),
            "revokedAtMs" to (revokedAtMs?.let { jNum(it) } ?: JsonNull),
            "parentGrantId" to parentGrantId.toJson(),
            "purpose" to jStr(purpose),
            "requireDryRun" to jBool(requireDryRun),
            "requireApprovalAbove" to (requireApprovalAbove?.label).toJson(),
        )

    companion object {
        fun forRole(
            id: String,
            accountId: String,
            principalId: String,
            principalKind: PrincipalKind,
            role: Role,
            issuedAtMs: Long,
            expiresAtMs: Long? = null,
            projectIds: Set<String> = emptySet(),
            purpose: String = "",
        ): Grant =
            Grant(
                id = id,
                accountId = accountId,
                principalId = principalId,
                principalKind = principalKind,
                scopes = role.scopes,
                maxRiskTier = role.maxRiskTier,
                projectIds = projectIds,
                issuedAtMs = issuedAtMs,
                expiresAtMs = expiresAtMs,
                purpose = purpose,
                // AI principals get the stricter defaults; humans decide for themselves.
                requireDryRun = principalKind == PrincipalKind.AI_AGENT,
                requireApprovalAbove = if (principalKind == PrincipalKind.AI_AGENT) RiskTier.DESTRUCTIVE else null,
            )
    }
}

enum class PrincipalKind(
    val label: String,
) {
    HUMAN("human"),
    AI_AGENT("ai_agent"),
    CI_JOB("ci_job"),
    SERVICE("service"),
    ;

    companion object {
        fun fromLabel(label: String): PrincipalKind? = entries.firstOrNull { it.label == label }
    }
}

/** An explicit deny rule; evaluated before any allow. */
data class DenyRule(
    val id: String,
    val accountId: String,
    /** Null principal means the rule applies to everyone in the account. */
    val principalId: String? = null,
    val scope: Scope? = null,
    val toolName: String? = null,
    val projectId: String? = null,
    val reason: String,
    val createdAtMs: Long,
    val expiresAtMs: Long? = null,
) {
    fun matches(
        request: AccessRequest,
        nowMs: Long,
    ): Boolean {
        if (expiresAtMs != null && nowMs >= expiresAtMs) return false
        if (accountId != request.accountId) return false
        if (principalId != null && principalId != request.principalId) return false
        if (scope != null && !scope.covers(request.requiredScope)) return false
        if (toolName != null && toolName != request.toolName) return false
        if (projectId != null && projectId != request.projectId) return false
        return true
    }
}

data class AccessRequest(
    val accountId: String,
    val principalId: String,
    val toolName: String,
    val requiredScope: Scope,
    val riskTier: RiskTier,
    val projectId: String? = null,
    /** Estimated cost units of the call, for budget-aware policy. */
    val estimatedCostUnits: Long = 0,
)

sealed interface AccessDecision {
    data object Allowed : AccessDecision

    data class Denied(
        val reason: String,
        val ruleId: String? = null,
    ) : AccessDecision

    /** Allowed only after a human approves; carries why approval is needed. */
    data class NeedsApproval(
        val reason: String,
    ) : AccessDecision

    /** Allowed only with a fresh dry-run plan token. */
    data class NeedsDryRun(
        val reason: String,
    ) : AccessDecision

    val isAllowed: Boolean get() = this is Allowed
}

/**
 * Policy evaluator. Pure function of (grant, deny rules, request, now) so an
 * audit replay reproduces the exact decision that was made live.
 */
class PolicyEngine(
    private val denyRules: List<DenyRule> = emptyList(),
) {
    fun evaluate(
        grant: Grant,
        request: AccessRequest,
        nowMs: Long,
        hasPlanToken: Boolean = false,
    ): AccessDecision {
        if (grant.accountId != request.accountId) {
            return AccessDecision.Denied("grant belongs to a different account")
        }
        if (grant.principalId != request.principalId) {
            return AccessDecision.Denied("grant belongs to a different principal")
        }
        if (grant.revokedAtMs != null) return AccessDecision.Denied("grant was revoked")
        if (nowMs < grant.issuedAtMs) return AccessDecision.Denied("grant is not yet valid")
        if (grant.expiresAtMs != null && nowMs >= grant.expiresAtMs) {
            return AccessDecision.Denied("grant expired at ${grant.expiresAtMs}")
        }
        for (rule in denyRules) {
            if (rule.matches(request, nowMs)) {
                return AccessDecision.Denied("denied by rule ${rule.id}: ${rule.reason}", rule.id)
            }
        }
        if (!grant.coversScope(request.requiredScope)) {
            return AccessDecision.Denied("missing scope ${request.requiredScope}")
        }
        if (!grant.coversProject(request.projectId)) {
            return AccessDecision.Denied("project ${request.projectId} is outside the grant")
        }
        if (request.riskTier.level > grant.maxRiskTier.level) {
            return AccessDecision.Denied(
                "risk tier ${request.riskTier.label} exceeds grant maximum ${grant.maxRiskTier.label}",
            )
        }
        val approvalFloor = grant.requireApprovalAbove
        if (approvalFloor != null && request.riskTier.level >= approvalFloor.level) {
            return AccessDecision.NeedsApproval(
                "${request.riskTier.label} operations require human approval for this grant",
            )
        }
        if (grant.requireDryRun && request.riskTier != RiskTier.READ && !hasPlanToken) {
            return AccessDecision.NeedsDryRun("this grant requires a dry-run plan before writing")
        }
        return AccessDecision.Allowed
    }

    /** Tools from [catalog] the grant could call at all (ignoring approval/dry-run gates). */
    fun visibleTools(
        grant: Grant,
        catalog: List<OperationDescriptor>,
        nowMs: Long,
    ): List<OperationDescriptor> =
        catalog.filter { op ->
            val decision =
                evaluate(
                    grant,
                    AccessRequest(grant.accountId, grant.principalId, op.name, op.scope, op.riskTier),
                    nowMs,
                    hasPlanToken = true,
                )
            decision !is AccessDecision.Denied
        }
}

/**
 * Delegation with attenuation. A derived grant is valid only if every axis is
 * a subset of the parent; anything else is rejected with all violations
 * listed, so an operator fixing a delegation sees the full picture at once.
 */
object Delegation {
    fun attenuate(
        parent: Grant,
        newId: String,
        principalId: String,
        principalKind: PrincipalKind,
        scopes: Set<Scope>,
        maxRiskTier: RiskTier,
        projectIds: Set<String>,
        issuedAtMs: Long,
        expiresAtMs: Long?,
        purpose: String,
    ): Outcome<Grant> {
        val problems = ArrayList<String>()
        for (scope in scopes) {
            if (!parent.coversScope(scope)) problems.add("scope $scope is not held by the parent grant")
        }
        if (maxRiskTier.level > parent.maxRiskTier.level) {
            problems.add("risk tier ${maxRiskTier.label} exceeds parent ${parent.maxRiskTier.label}")
        }
        if (parent.projectIds.isNotEmpty()) {
            if (projectIds.isEmpty()) {
                problems.add("parent is project-restricted; child must name its projects")
            } else {
                val outside = projectIds - parent.projectIds
                if (outside.isNotEmpty()) problems.add("projects outside parent grant: ${outside.sorted()}")
            }
        }
        if (parent.expiresAtMs != null && (expiresAtMs == null || expiresAtMs > parent.expiresAtMs)) {
            problems.add("child must expire no later than the parent")
        }
        if (problems.isNotEmpty()) {
            return Outcome.err(
                McpFailure(
                    kind = ErrorKind.PERMISSION_DENIED,
                    code = "delegation_widens_grant",
                    message = "delegation would widen authority: " + problems.joinToString("; "),
                    details = jObj("problems" to problems.toJsonArray()),
                ),
            )
        }
        return Outcome.ok(
            Grant(
                id = newId,
                accountId = parent.accountId,
                principalId = principalId,
                principalKind = principalKind,
                scopes = scopes,
                maxRiskTier = maxRiskTier,
                projectIds = projectIds,
                issuedAtMs = issuedAtMs,
                expiresAtMs = expiresAtMs,
                parentGrantId = parent.id,
                purpose = purpose,
                // Stricter parent settings are inherited, never relaxed.
                requireDryRun = parent.requireDryRun || principalKind == PrincipalKind.AI_AGENT,
                requireApprovalAbove = stricterApproval(parent.requireApprovalAbove, principalKind),
            ),
        )
    }

    private fun stricterApproval(
        parent: RiskTier?,
        childKind: PrincipalKind,
    ): RiskTier? {
        val childDefault = if (childKind == PrincipalKind.AI_AGENT) RiskTier.DESTRUCTIVE else null
        return when {
            parent == null -> childDefault
            childDefault == null -> parent
            else -> if (parent.level <= childDefault.level) parent else childDefault
        }
    }

    /** Verifies a chain of grants from root to leaf; returns the first broken link. */
    fun verifyChain(chain: List<Grant>): Outcome<Unit> {
        if (chain.isEmpty()) return Outcome.err(McpFailure.invalidParams("empty grant chain"))
        for (i in 1 until chain.size) {
            val parent = chain[i - 1]
            val child = chain[i]
            if (child.parentGrantId != parent.id) {
                return Outcome.err(McpFailure.conflict("grant ${child.id} does not name ${parent.id} as parent"))
            }
            val check =
                attenuate(
                    parent,
                    child.id,
                    child.principalId,
                    child.principalKind,
                    child.scopes,
                    child.maxRiskTier,
                    child.projectIds,
                    child.issuedAtMs,
                    child.expiresAtMs,
                    child.purpose,
                )
            if (check is Outcome.Err) return check
        }
        return Outcome.ok(Unit)
    }
}

/** In-memory grant store with revocation; the real store is a factory table. */
class GrantStore {
    private val grants = LinkedHashMap<String, Grant>()

    fun put(grant: Grant) {
        grants[grant.id] = grant
    }

    fun get(id: String): Grant? = grants[id]

    fun revoke(
        id: String,
        nowMs: Long,
    ): Grant? {
        val grant = grants[id] ?: return null
        if (grant.revokedAtMs != null) return grant
        val revoked = grant.copy(revokedAtMs = nowMs)
        grants[id] = revoked
        return revoked
    }

    /** Revokes a grant and everything delegated from it, transitively. */
    fun revokeTree(
        id: String,
        nowMs: Long,
    ): List<String> {
        val revoked = ArrayList<String>()
        val queue = ArrayDeque<String>()
        queue.add(id)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            val grant = grants[current] ?: continue
            if (grant.revokedAtMs == null) {
                grants[current] = grant.copy(revokedAtMs = nowMs)
                revoked.add(current)
            }
            grants.values.filter { it.parentGrantId == current }.forEach { queue.add(it.id) }
        }
        return revoked
    }

    fun activeForPrincipal(
        accountId: String,
        principalId: String,
        nowMs: Long,
    ): List<Grant> =
        grants.values.filter {
            it.accountId == accountId && it.principalId == principalId && it.isActiveAt(nowMs)
        }

    fun expiringWithin(
        nowMs: Long,
        windowMs: Long,
    ): List<Grant> =
        grants.values
            .filter {
                it.revokedAtMs == null &&
                    it.expiresAtMs != null &&
                    it.expiresAtMs in nowMs..(nowMs + windowMs)
            }.sortedBy { it.expiresAtMs }

    fun all(): List<Grant> = grants.values.toList()
}
