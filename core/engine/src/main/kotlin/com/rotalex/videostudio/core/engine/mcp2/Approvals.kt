package com.rotalex.videostudio.core.engine.mcp2

/**
 * Human approval workflow for high-risk AI operations.
 *
 * Publishing, deleting and administering on behalf of an account should not
 * happen because a model decided so. A call that needs approval is frozen
 * into an [ApprovalRequest] carrying the exact tool, effective arguments,
 * planned effects and cost; a human (never the requester) approves or rejects
 * that frozen payload. Approval is bound to the argument fingerprint, so
 * approving one call cannot be replayed for a different one, and it expires.
 */
enum class ApprovalStatus(
    val label: String,
) {
    PENDING("pending"),
    APPROVED("approved"),
    REJECTED("rejected"),
    EXPIRED("expired"),
    CONSUMED("consumed"),
    CANCELLED("cancelled"),
    ;

    companion object {
        fun fromLabel(label: String): ApprovalStatus? = entries.firstOrNull { it.label == label }
    }
}

data class ApprovalDecision(
    val approverId: String,
    val approved: Boolean,
    val note: String,
    val atMs: Long,
)

data class ApprovalRequest(
    val id: String,
    val accountId: String,
    val requestedBy: String,
    val requestedByKind: PrincipalKind,
    val toolName: String,
    val arguments: JsonObject,
    val argumentsFingerprint: String,
    val effects: List<PlannedEffect>,
    val costUnits: Long,
    val riskTier: RiskTier,
    val reason: String,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    val quorum: Int = 1,
    val decisions: List<ApprovalDecision> = emptyList(),
    val status: ApprovalStatus = ApprovalStatus.PENDING,
    val consumedAtMs: Long? = null,
) {
    init {
        require(quorum in 1..5) { "quorum must be 1..5" }
        require(expiresAtMs > createdAtMs) { "approval must expire after creation" }
    }

    fun approvalsCount(): Int = decisions.count { it.approved }

    fun hasRejection(): Boolean = decisions.any { !it.approved }

    /** Effective status at [nowMs]; a pending request past expiry reads expired. */
    fun statusAt(nowMs: Long): ApprovalStatus =
        if (status == ApprovalStatus.PENDING && nowMs >= expiresAtMs) ApprovalStatus.EXPIRED else status

    fun isExecutableAt(nowMs: Long): Boolean = statusAt(nowMs) == ApprovalStatus.APPROVED

    fun summaryForHuman(): String =
        buildString {
            append(toolName).append(" (").append(riskTier.label).append(", ")
            append(costUnits).append(" cost units) requested by ").append(requestedBy)
            append(": ").append(reason)
            if (effects.isNotEmpty()) {
                append("\nEffects:")
                effects.forEach { append("\n- ").append(it.summary) }
            }
        }

    fun toJson(nowMs: Long): JsonObject =
        jObj(
            "id" to jStr(id),
            "accountId" to jStr(accountId),
            "requestedBy" to jStr(requestedBy),
            "requestedByKind" to jStr(requestedByKind.label),
            "toolName" to jStr(toolName),
            "arguments" to (Redactor.redactJson(arguments) as JsonObject),
            "argumentsFingerprint" to jStr(argumentsFingerprint),
            "effects" to JsonArray(effects.map { it.toJson() }),
            "costUnits" to jNum(costUnits),
            "riskTier" to jStr(riskTier.label),
            "reason" to jStr(reason),
            "createdAtMs" to jNum(createdAtMs),
            "expiresAtMs" to jNum(expiresAtMs),
            "quorum" to jNum(quorum),
            "approvals" to jNum(approvalsCount()),
            "status" to jStr(statusAt(nowMs).label),
            "summary" to jStr(summaryForHuman()),
            "decisions" to
                JsonArray(
                    decisions.map {
                        jObj(
                            "approverId" to jStr(it.approverId),
                            "approved" to jBool(it.approved),
                            "note" to jStr(it.note),
                            "atMs" to jNum(it.atMs),
                        )
                    },
                ),
        )
}

/** Which calls need approval, and with what quorum/expiry. */
data class ApprovalPolicy(
    val requireAbove: RiskTier = RiskTier.DESTRUCTIVE,
    val quorumByTier: Map<RiskTier, Int> =
        mapOf(
            RiskTier.DESTRUCTIVE to 1,
            RiskTier.PUBLISH to 1,
            RiskTier.ADMIN to 2,
        ),
    val expiryMs: Long = 24 * 60 * 60 * 1_000L,
    /** Cost above which even a WRITE call needs approval. */
    val costThreshold: Long = 5_000,
) {
    fun needsApproval(
        tier: RiskTier,
        costUnits: Long,
        grant: Grant,
    ): Boolean {
        val grantFloor = grant.requireApprovalAbove
        if (grantFloor != null && tier.level >= grantFloor.level) return true
        if (grant.principalKind == PrincipalKind.AI_AGENT && tier.level >= requireAbove.level) return true
        if (costUnits >= costThreshold && tier != RiskTier.READ) return true
        return false
    }

    fun quorumFor(tier: RiskTier): Int = quorumByTier[tier] ?: 1
}

class ApprovalStore(
    private val seed: Long = 11L,
) {
    private val requests = LinkedHashMap<String, ApprovalRequest>()
    private val rng = SeededRng(seed)
    private var sequence = 0L

    fun create(
        accountId: String,
        requestedBy: String,
        requestedByKind: PrincipalKind,
        toolName: String,
        arguments: JsonObject,
        effects: List<PlannedEffect>,
        costUnits: Long,
        riskTier: RiskTier,
        reason: String,
        nowMs: Long,
        expiryMs: Long,
        quorum: Int,
    ): ApprovalRequest {
        sequence++
        val request =
            ApprovalRequest(
                id = "apr_${sequence.toString(36).padStart(4, '0')}${rng.nextHex(6)}",
                accountId = accountId,
                requestedBy = requestedBy,
                requestedByKind = requestedByKind,
                toolName = toolName,
                arguments = arguments,
                argumentsFingerprint = Sha256.fingerprint(arguments),
                effects = effects,
                costUnits = costUnits,
                riskTier = riskTier,
                reason = reason,
                createdAtMs = nowMs,
                expiresAtMs = nowMs + expiryMs,
                quorum = quorum,
            )
        requests[request.id] = request
        return request
    }

    fun get(
        accountId: String,
        id: String,
    ): ApprovalRequest? = requests[id]?.takeIf { it.accountId == accountId }

    fun list(
        accountId: String,
        status: ApprovalStatus?,
        nowMs: Long,
        limit: Int = 50,
    ): List<ApprovalRequest> =
        requests.values
            .filter { it.accountId == accountId && (status == null || it.statusAt(nowMs) == status) }
            .sortedByDescending { it.createdAtMs }
            .take(limit)

    /**
     * Records a decision. Rules: only pending requests; the requester can
     * never decide (separation of duties); one decision per approver; a
     * single rejection settles the request; approvals settle at quorum.
     */
    fun decide(
        accountId: String,
        id: String,
        approverId: String,
        approved: Boolean,
        note: String,
        nowMs: Long,
    ): Outcome<ApprovalRequest> {
        val request =
            get(accountId, id)
                ?: return Outcome.err(McpFailure.notFound("approval", id))
        if (request.statusAt(nowMs) != ApprovalStatus.PENDING) {
            return Outcome.err(
                McpFailure.conflict("approval $id is ${request.statusAt(nowMs).label}, not pending"),
            )
        }
        if (approverId == request.requestedBy) {
            return Outcome.err(
                McpFailure.permissionDenied(
                    "decide approval $id",
                    "the requester cannot approve their own request",
                ),
            )
        }
        if (request.decisions.any { it.approverId == approverId }) {
            return Outcome.err(McpFailure.conflict("approver $approverId already decided on $id"))
        }
        val updated =
            request.copy(
                decisions = request.decisions + ApprovalDecision(approverId, approved, note, nowMs),
            )
        val settled =
            when {
                updated.hasRejection() -> updated.copy(status = ApprovalStatus.REJECTED)
                updated.approvalsCount() >= updated.quorum -> updated.copy(status = ApprovalStatus.APPROVED)
                else -> updated
            }
        requests[id] = settled
        return Outcome.ok(settled)
    }

    fun cancel(
        accountId: String,
        id: String,
        byPrincipalId: String,
        nowMs: Long,
    ): Outcome<ApprovalRequest> {
        val request =
            get(accountId, id)
                ?: return Outcome.err(McpFailure.notFound("approval", id))
        if (request.requestedBy != byPrincipalId) {
            return Outcome.err(
                McpFailure.permissionDenied("cancel approval $id", "only the requester can cancel it"),
            )
        }
        if (request.statusAt(nowMs) != ApprovalStatus.PENDING) {
            return Outcome.err(McpFailure.conflict("approval $id is not pending"))
        }
        val cancelled = request.copy(status = ApprovalStatus.CANCELLED)
        requests[id] = cancelled
        return Outcome.ok(cancelled)
    }

    /**
     * Consumes an approved request for exactly the call it approved. The
     * fingerprint check is the point: approval for "delete video A" must not
     * execute "delete video B" because arguments changed after approval.
     */
    fun consume(
        accountId: String,
        id: String,
        toolName: String,
        arguments: JsonObject,
        nowMs: Long,
    ): Outcome<ApprovalRequest> {
        val request =
            get(accountId, id)
                ?: return Outcome.err(McpFailure.notFound("approval", id))
        if (!request.isExecutableAt(nowMs)) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.APPROVAL_REQUIRED,
                    "approval_not_executable",
                    "approval $id is ${request.statusAt(nowMs).label}, not approved",
                    details = jObj("approvalId" to jStr(id), "status" to jStr(request.statusAt(nowMs).label)),
                ),
            )
        }
        if (request.toolName != toolName ||
            request.argumentsFingerprint != Sha256.fingerprint(arguments)
        ) {
            return Outcome.err(
                McpFailure(
                    ErrorKind.APPROVAL_REQUIRED,
                    "approval_mismatch",
                    "approval $id was granted for a different call than the one being executed",
                    details = jObj("approvalId" to jStr(id), "approvedTool" to jStr(request.toolName)),
                    hint = "Request a fresh approval for the exact arguments you intend to run.",
                ),
            )
        }
        val consumed = request.copy(status = ApprovalStatus.CONSUMED, consumedAtMs = nowMs)
        requests[id] = consumed
        return Outcome.ok(consumed)
    }

    /** Pending requests expiring within [windowMs], for reminder surfaces. */
    fun expiringSoon(
        accountId: String,
        nowMs: Long,
        windowMs: Long,
    ): List<ApprovalRequest> =
        requests.values
            .filter {
                it.accountId == accountId &&
                    it.statusAt(nowMs) == ApprovalStatus.PENDING &&
                    it.expiresAtMs - nowMs <= windowMs
            }.sortedBy { it.expiresAtMs }

    fun pendingCount(
        accountId: String,
        nowMs: Long,
    ): Int = requests.values.count { it.accountId == accountId && it.statusAt(nowMs) == ApprovalStatus.PENDING }
}
