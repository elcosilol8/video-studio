package com.rotalex.videostudio.core.engine.factory

/**
 * Attribute-based policies layered over role permissions. A policy matches
 * when every condition holds; matching DENY policies block, matching ALLOW
 * policies can only narrow (never widen beyond role permissions).
 * Example uses: "AI agents may only render 9:16", "no publishing on
 * weekends", "exports require review when the project is client-owned".
 */
enum class PolicyEffect { ALLOW, DENY }

enum class ConditionOperator { EQUALS, NOT_EQUALS, IN, NOT_IN, GREATER_THAN, LESS_THAN, CONTAINS, EXISTS }

data class PolicyCondition(
    val attribute: String,
    val operator: ConditionOperator,
    val value: String? = null,
    val values: List<String> = emptyList(),
) {
    init {
        require(attribute.isNotBlank()) { "attribute required" }
        when (operator) {
            ConditionOperator.IN, ConditionOperator.NOT_IN ->
                require(values.isNotEmpty()) { "$operator needs values" }
            ConditionOperator.EXISTS -> Unit
            else -> require(value != null) { "$operator needs a value" }
        }
    }

    fun matches(attributes: Map<String, String>): Boolean {
        val actual = attributes[attribute]
        return when (operator) {
            ConditionOperator.EXISTS -> actual != null
            ConditionOperator.EQUALS -> actual == value
            ConditionOperator.NOT_EQUALS -> actual != value
            ConditionOperator.IN -> actual != null && actual in values
            ConditionOperator.NOT_IN -> actual == null || actual !in values
            ConditionOperator.CONTAINS -> actual != null && value != null && actual.contains(value)
            ConditionOperator.GREATER_THAN -> {
                val a = actual?.toDoubleOrNull()
                val b = value?.toDoubleOrNull()
                a != null && b != null && a > b
            }
            ConditionOperator.LESS_THAN -> {
                val a = actual?.toDoubleOrNull()
                val b = value?.toDoubleOrNull()
                a != null && b != null && a < b
            }
        }
    }

    fun describe(): String =
        when (operator) {
            ConditionOperator.IN, ConditionOperator.NOT_IN ->
                "$attribute $operator ${values.joinToString(",", "[", "]")}"
            ConditionOperator.EXISTS -> "$attribute EXISTS"
            else -> "$attribute $operator $value"
        }
}

data class FactoryPolicy(
    val id: String,
    val accountId: String,
    val name: String,
    val effect: PolicyEffect,
    val permissions: Set<Permission>,
    val conditions: List<PolicyCondition>,
    val enabled: Boolean = true,
    val priority: Int = 0,
    val createdByUserId: String,
    val createdAtEpochSec: Long,
) {
    init {
        require(IdFactory.isWellFormed(id, IdKind.POLICY)) { "malformed policy id" }
        require(name.isNotBlank()) { "policy name required" }
        require(permissions.isNotEmpty()) { "policy must target at least one permission" }
    }

    fun appliesTo(
        permission: Permission,
        attributes: Map<String, String>,
    ): Boolean = enabled && permission in permissions && conditions.all { it.matches(attributes) }

    fun describe(): String =
        "$effect ${permissions.joinToString { it.key() }} when " +
            conditions.joinToString(" AND ") { it.describe() }
}

data class PolicyDecision(
    val allowed: Boolean,
    val matchedPolicies: List<FactoryPolicy>,
    val reason: String,
)

object PolicyEngine {
    /**
     * Evaluates policies for one permission. DENY wins; if any ALLOW policy
     * targets the permission, at least one must match (allowlist mode).
     */
    fun evaluate(
        policies: List<FactoryPolicy>,
        permission: Permission,
        attributes: Map<String, String>,
    ): PolicyDecision {
        val targeting =
            policies
                .filter { it.enabled && permission in it.permissions }
                .sortedByDescending { it.priority }
        val matched =
            targeting.filter { policy ->
                policy.conditions.all { it.matches(attributes) }
            }
        val matchedDeny = matched.filter { it.effect == PolicyEffect.DENY }
        if (matchedDeny.isNotEmpty()) {
            return PolicyDecision(
                false,
                matchedDeny,
                "blocked by policy '${matchedDeny.first().name}'",
            )
        }
        val allowPolicies = targeting.filter { it.effect == PolicyEffect.ALLOW }
        if (allowPolicies.isNotEmpty()) {
            val matchedAllow = matched.filter { it.effect == PolicyEffect.ALLOW }
            return if (matchedAllow.isNotEmpty()) {
                PolicyDecision(true, matchedAllow, "allowed by policy '${matchedAllow.first().name}'")
            } else {
                PolicyDecision(
                    false,
                    emptyList(),
                    "no allow policy matched for ${permission.key()}",
                )
            }
        }
        return PolicyDecision(true, emptyList(), "no policy restricts ${permission.key()}")
    }

    /** Full check: role permission first, then policies narrow it. */
    fun authorize(
        actor: ActorContext,
        permission: Permission,
        scope: PermissionScope,
        policies: List<FactoryPolicy>,
        attributes: Map<String, String>,
        nowEpochSec: Long,
    ): AuthorizationDecision {
        val base = Authorization.evaluate(actor, permission, scope, nowEpochSec)
        if (!base.allowed) return base
        val enriched =
            attributes +
                mapOf(
                    "actor.role" to (actor.role?.name ?: "NONE"),
                    "actor.isAiAgent" to actor.isAiAgent.toString(),
                    "actor.accountId" to actor.accountId,
                    "time.hourUtc" to FactoryTime.fromEpochSec(nowEpochSec).hour.toString(),
                    "time.dayOfWeek" to
                        FactoryTime
                            .fromEpochSec(nowEpochSec)
                            .date
                            .dayOfWeek()
                            .toString(),
                    "permission.risk" to permission.risk.name,
                )
        val policy = evaluate(policies, permission, enriched)
        return if (policy.allowed) {
            base.copy(reason = base.reason + "; " + policy.reason)
        } else {
            AuthorizationDecision(false, permission, policy.reason)
        }
    }

    /** Built-in policy templates accounts can enable with one click. */
    fun templates(
        ids: IdFactory,
        accountId: String,
        createdBy: String,
        nowEpochSec: Long,
    ): List<FactoryPolicy> =
        listOf(
            FactoryPolicy(
                id = ids.next(IdKind.POLICY),
                accountId = accountId,
                name = "AI agents cannot publish",
                effect = PolicyEffect.DENY,
                permissions = setOf(Permission.VIDEO_PUBLISH, Permission.PUBLISH_SCHEDULE),
                conditions =
                    listOf(
                        PolicyCondition("actor.isAiAgent", ConditionOperator.EQUALS, "true"),
                    ),
                createdByUserId = createdBy,
                createdAtEpochSec = nowEpochSec,
            ),
            FactoryPolicy(
                id = ids.next(IdKind.POLICY),
                accountId = accountId,
                name = "No weekend publishing",
                effect = PolicyEffect.DENY,
                permissions = setOf(Permission.PUBLISH_SCHEDULE),
                conditions =
                    listOf(
                        PolicyCondition(
                            "time.dayOfWeek",
                            ConditionOperator.IN,
                            values = listOf("5", "6"),
                        ),
                    ),
                enabled = false,
                createdByUserId = createdBy,
                createdAtEpochSec = nowEpochSec,
            ),
            FactoryPolicy(
                id = ids.next(IdKind.POLICY),
                accountId = accountId,
                name = "Client projects require review to export",
                effect = PolicyEffect.DENY,
                permissions = setOf(Permission.EXPORT_CREATE),
                conditions =
                    listOf(
                        PolicyCondition("project.kind", ConditionOperator.EQUALS, "CLIENT"),
                        PolicyCondition("video.reviewStatus", ConditionOperator.NOT_EQUALS, "APPROVED"),
                    ),
                createdByUserId = createdBy,
                createdAtEpochSec = nowEpochSec,
            ),
            FactoryPolicy(
                id = ids.next(IdKind.POLICY),
                accountId = accountId,
                name = "Guests only see shared resources",
                effect = PolicyEffect.DENY,
                permissions = setOf(Permission.PROJECT_READ, Permission.VIDEO_READ),
                conditions =
                    listOf(
                        PolicyCondition("actor.role", ConditionOperator.EQUALS, "GUEST"),
                        PolicyCondition("resource.sharedWithActor", ConditionOperator.NOT_EQUALS, "true"),
                    ),
                createdByUserId = createdBy,
                createdAtEpochSec = nowEpochSec,
            ),
        )
}
