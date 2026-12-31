package com.rotalex.videostudio.core.engine.collab

/**
 * Approval gates: the rule that decides when a version may ship. Approvals
 * bind to a version hash, expire, and can be blocked by open blockers or
 * change requests. Evaluation is a pure function returning full reasons.
 */

enum class GateKind {
    /** Every required approver must approve. */
    ALL_REQUIRED,

    /** Any single approver suffices. */
    ANY_ONE,

    /** Strictly more than half of approvers. */
    MAJORITY,

    /** At least [ApprovalGate.threshold] approvers. */
    QUORUM_N,

    /** Sum of approver weights reaches [ApprovalGate.threshold]. */
    WEIGHTED,
}

enum class GateDecision { APPROVED, REJECTED, CHANGES_REQUESTED, ABSTAINED }

enum class GateStatus { PENDING, PASSED, FAILED, BLOCKED, EXPIRED }

data class Approver(
    val userId: UserId,
    val role: Role,
    val required: Boolean = true,
    val weight: Int = 1,
) {
    init {
        require(weight in 1..100) { "weight outside 1..100" }
    }
}

data class ApprovalRecord(
    val userId: UserId,
    val decision: GateDecision,
    val atMicros: Long,
    val versionHash: String,
    val note: String? = null,
)

data class ApprovalGate(
    val id: GateId,
    val name: String,
    val kind: GateKind,
    val approvers: List<Approver>,
    val threshold: Int = 1,
    val expiresAtMicros: Long? = null,
    /** Approvals for an older version hash do not count. */
    val requireFreshVersion: Boolean = true,
    val blockOnOpenBlockers: Boolean = true,
    val blockOnChangeRequests: Boolean = true,
    /** A single rejection fails the gate immediately. */
    val rejectionFails: Boolean = true,
    val approvals: List<ApprovalRecord> = emptyList(),
    val createdAtMicros: Long = 0L,
) {
    init {
        require(name.isNotBlank()) { "gate name must not be blank" }
        require(approvers.isNotEmpty()) { "gate needs approvers" }
        require(approvers.map { it.userId }.distinct().size == approvers.size) { "duplicate approvers" }
        require(threshold >= 1) { "threshold must be positive" }
        if (kind == GateKind.QUORUM_N) {
            require(threshold <= approvers.size) {
                "quorum larger than approver count"
            }
        }
        if (kind == GateKind.WEIGHTED) {
            require(threshold <= approvers.sumOf { it.weight }) {
                "weight threshold unreachable"
            }
        }
    }

    fun approver(userId: UserId): Approver? = approvers.firstOrNull { it.userId == userId }

    val totalWeight: Int get() = approvers.sumOf { it.weight }
    val requiredApprovers: List<Approver> get() = approvers.filter { it.required }

    /** Latest record per approver for [versionHash] (or any, if not fresh). */
    fun effectiveApprovals(versionHash: String): Map<UserId, ApprovalRecord> {
        val relevant =
            approvals.filter {
                approver(it.userId) != null && (!requireFreshVersion || it.versionHash == versionHash)
            }
        return relevant
            .groupBy { it.userId }
            .mapValues { (_, records) -> records.maxBy { it.atMicros } }
    }

    fun withApproval(record: ApprovalRecord): Outcome<ApprovalGate> {
        if (approver(record.userId) == null) {
            return err(CollabError.Forbidden(Role.GUEST, Capability.APPROVE_GATE))
        }
        return ok(copy(approvals = approvals + record))
    }

    /** Approvals that no longer count because the version moved on. */
    fun staleApprovals(versionHash: String): List<ApprovalRecord> =
        if (!requireFreshVersion) {
            emptyList()
        } else {
            approvals.filter { it.versionHash != versionHash }
        }
}

data class GateContext(
    val versionHash: String,
    val nowMicros: Long,
    val openBlockers: Int = 0,
    val openChangeRequests: Int = 0,
    val openIssues: Int = 0,
)

data class GateOutcome(
    val status: GateStatus,
    val reasons: List<String>,
    val missingApprovers: List<UserId>,
    val approvedBy: List<UserId>,
    val rejectedBy: List<UserId>,
    /** Progress toward passing, permille. */
    val progressPermille: Int,
    val score: Int,
    val neededScore: Int,
) {
    val passed: Boolean get() = status == GateStatus.PASSED

    fun describe(): String = "$status (${progressPermille / 10}%): ${reasons.joinToString("; ")}"
}

object GateEvaluator {
    fun evaluate(
        gate: ApprovalGate,
        context: GateContext,
    ): GateOutcome {
        val effective = gate.effectiveApprovals(context.versionHash)
        val approved = effective.filterValues { it.decision == GateDecision.APPROVED }.keys
        val rejected =
            effective
                .filterValues {
                    it.decision == GateDecision.REJECTED || it.decision == GateDecision.CHANGES_REQUESTED
                }.keys
        val abstained = effective.filterValues { it.decision == GateDecision.ABSTAINED }.keys
        val missing =
            gate.requiredApprovers
                .map { it.userId }
                .filter { it !in effective.keys }

        val (score, needed) = score(gate, approved, abstained)
        val progress = if (needed == 0) 1000 else (score * 1000 / needed).coerceIn(0, 1000)
        val reasons = mutableListOf<String>()

        if (gate.expiresAtMicros != null && context.nowMicros > gate.expiresAtMicros) {
            reasons.add("gate expired at ${gate.expiresAtMicros}")
            return GateOutcome(
                GateStatus.EXPIRED,
                reasons,
                missing,
                approved.sortedBy { it.value },
                rejected.sortedBy { it.value },
                progress,
                score,
                needed,
            )
        }
        if (gate.rejectionFails && rejected.isNotEmpty()) {
            reasons.add("rejected by ${rejected.joinToString(", ") { it.value }}")
            return GateOutcome(
                GateStatus.FAILED,
                reasons,
                missing,
                approved.sortedBy { it.value },
                rejected.sortedBy { it.value },
                progress,
                score,
                needed,
            )
        }
        val blocked = mutableListOf<String>()
        if (gate.blockOnOpenBlockers && context.openBlockers > 0) {
            blocked.add("${context.openBlockers} open blocker(s)")
        }
        if (gate.blockOnChangeRequests && context.openChangeRequests > 0) {
            blocked.add("${context.openChangeRequests} open change request(s)")
        }

        val quorumMet =
            when (gate.kind) {
                GateKind.ALL_REQUIRED ->
                    gate.requiredApprovers.all { it.userId in approved || it.userId in abstained } &&
                        gate.requiredApprovers.any { it.userId in approved }
                GateKind.ANY_ONE -> approved.isNotEmpty()
                GateKind.MAJORITY -> approved.size * 2 > gate.approvers.size - abstained.size
                GateKind.QUORUM_N -> approved.size >= gate.threshold
                GateKind.WEIGHTED -> score >= needed
            }

        return when {
            quorumMet && blocked.isEmpty() -> {
                reasons.add("quorum met ($score/$needed)")
                GateOutcome(
                    GateStatus.PASSED,
                    reasons,
                    missing,
                    approved.sortedBy { it.value },
                    rejected.sortedBy { it.value },
                    1000,
                    score,
                    needed,
                )
            }
            quorumMet -> {
                reasons.add("quorum met but blocked: ${blocked.joinToString(", ")}")
                GateOutcome(
                    GateStatus.BLOCKED,
                    reasons,
                    missing,
                    approved.sortedBy { it.value },
                    rejected.sortedBy { it.value },
                    progress,
                    score,
                    needed,
                )
            }
            else -> {
                if (missing.isNotEmpty()) {
                    reasons.add("waiting on ${missing.joinToString(", ") { it.value }}")
                }
                reasons.add("score $score/$needed")
                if (blocked.isNotEmpty()) reasons.add("blocked: ${blocked.joinToString(", ")}")
                GateOutcome(
                    if (blocked.isNotEmpty()) GateStatus.BLOCKED else GateStatus.PENDING,
                    reasons,
                    missing,
                    approved.sortedBy { it.value },
                    rejected.sortedBy { it.value },
                    progress,
                    score,
                    needed,
                )
            }
        }
    }

    private fun score(
        gate: ApprovalGate,
        approved: Set<UserId>,
        abstained: Set<UserId>,
    ): Pair<Int, Int> =
        when (gate.kind) {
            GateKind.ALL_REQUIRED -> {
                val done = gate.requiredApprovers.count { it.userId in approved || it.userId in abstained }
                done to gate.requiredApprovers.size.coerceAtLeast(1)
            }
            GateKind.ANY_ONE -> (if (approved.isEmpty()) 0 else 1) to 1
            GateKind.MAJORITY -> {
                val pool = (gate.approvers.size - abstained.size).coerceAtLeast(1)
                approved.size to (pool / 2 + 1)
            }
            GateKind.QUORUM_N -> approved.size to gate.threshold
            GateKind.WEIGHTED ->
                gate.approvers.filter { it.userId in approved }.sumOf { it.weight } to gate.threshold
        }

    /** Evaluates a chain: all gates must pass; reports the first blocker. */
    data class ChainOutcome(
        val passed: Boolean,
        val outcomes: List<Pair<GateId, GateOutcome>>,
        val firstBlockingGate: GateId?,
    )

    fun evaluateChain(
        gates: List<ApprovalGate>,
        context: GateContext,
    ): ChainOutcome {
        val outcomes = gates.map { it.id to evaluate(it, context) }
        val firstBlocking = outcomes.firstOrNull { !it.second.passed }?.first
        return ChainOutcome(firstBlocking == null, outcomes, firstBlocking)
    }

    /** Who should be nudged: required approvers who have not acted. */
    fun nudges(
        gate: ApprovalGate,
        versionHash: String,
    ): List<UserId> {
        val effective = gate.effectiveApprovals(versionHash)
        return gate.requiredApprovers.map { it.userId }.filter { it !in effective.keys }
    }
}

/** Ready-made gate policies for common review shapes. */
object GatePolicies {
    fun solo(
        id: GateId,
        owner: UserId,
        nowMicros: Long = 0L,
    ): ApprovalGate =
        ApprovalGate(
            id,
            "solo",
            GateKind.ANY_ONE,
            listOf(Approver(owner, Role.OWNER)),
            createdAtMicros = nowMicros,
        )

    fun team(
        id: GateId,
        members: List<Pair<UserId, Role>>,
        nowMicros: Long = 0L,
    ): ApprovalGate {
        require(members.isNotEmpty()) { "team gate needs members" }
        return ApprovalGate(
            id,
            "team-majority",
            GateKind.MAJORITY,
            members.map { Approver(it.first, it.second, required = false) },
            createdAtMicros = nowMicros,
        )
    }

    fun clientApproval(
        id: GateId,
        client: UserId,
        producer: UserId,
        nowMicros: Long = 0L,
        expiresAtMicros: Long? = null,
    ): ApprovalGate =
        ApprovalGate(
            id,
            "client",
            GateKind.ALL_REQUIRED,
            listOf(
                Approver(client, Role.REVIEWER, required = true),
                Approver(producer, Role.EDITOR, required = true),
            ),
            expiresAtMicros = expiresAtMicros,
            createdAtMicros = nowMicros,
        )

    fun legalWeighted(
        id: GateId,
        legal: UserId,
        editors: List<UserId>,
        nowMicros: Long = 0L,
    ): ApprovalGate {
        require(editors.isNotEmpty()) { "needs at least one editor" }
        // Legal alone (weight 3) cannot pass; legal + one editor (3+2) can,
        // and all editors without legal cannot reach 5 unless there are 3+.
        return ApprovalGate(
            id,
            "legal-weighted",
            GateKind.WEIGHTED,
            listOf(Approver(legal, Role.ADMIN, required = true, weight = 3)) +
                editors.map { Approver(it, Role.EDITOR, required = false, weight = 2) },
            threshold = 5,
            createdAtMicros = nowMicros,
        )
    }

    fun validate(gate: ApprovalGate): List<String> {
        val problems = mutableListOf<String>()
        if (gate.kind == GateKind.ALL_REQUIRED && gate.requiredApprovers.isEmpty()) {
            problems.add("ALL_REQUIRED gate with no required approvers passes vacuously")
        }
        if (gate.approvers.any { it.role == Role.GUEST }) {
            problems.add("guest approver cannot approve")
        }
        if (gate.expiresAtMicros != null && gate.expiresAtMicros <= gate.createdAtMicros) {
            problems.add("expiry not after creation")
        }
        return problems
    }
}
