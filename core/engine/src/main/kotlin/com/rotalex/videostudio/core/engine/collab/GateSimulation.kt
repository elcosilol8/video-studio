package com.rotalex.videostudio.core.engine.collab

/**
 * Gate what-if simulation: which single actions would unblock a gate,
 * and how sensitive the outcome is to each approver. Powers "what is
 * missing to ship?" answers without mutating state.
 */

sealed interface UnblockAction {
    data class Approve(
        val userId: UserId,
    ) : UnblockAction

    data class ResolveBlockers(
        val count: Int,
    ) : UnblockAction

    data class CloseChangeRequests(
        val count: Int,
    ) : UnblockAction

    data class WithdrawRejection(
        val userId: UserId,
    ) : UnblockAction

    data class ExtendExpiry(
        val currentExpiryMicros: Long,
    ) : UnblockAction
}

data class GateSimulation(
    val current: GateOutcome,
    /** Minimal action sets (each inner list applied together passes). */
    val unblockSets: List<List<UnblockAction>>,
    /** Approvers whose approval alone changes the outcome. */
    val pivotalApprovers: List<UserId>,
)

object GateSimulator {
    fun simulate(
        gate: ApprovalGate,
        context: GateContext,
    ): GateSimulation {
        val current = GateEvaluator.evaluate(gate, context)
        if (current.passed) return GateSimulation(current, listOf(emptyList()), emptyList())

        val effective = gate.effectiveApprovals(context.versionHash)
        val pendingApprovers =
            gate.approvers
                .map { it.userId }
                .filter { effective[it]?.decision != GateDecision.APPROVED }
        val rejecters =
            effective
                .filterValues {
                    it.decision == GateDecision.REJECTED ||
                        it.decision == GateDecision.CHANGES_REQUESTED
                }.keys

        val pivotal = mutableListOf<UserId>()
        val unblockSets = mutableListOf<List<UnblockAction>>()

        // Try single approvals first.
        for (user in pendingApprovers) {
            val simulated = withDecision(gate, user, GateDecision.APPROVED, context)
            val outcome = GateEvaluator.evaluate(simulated, context)
            if (outcome.passed) {
                pivotal.add(user)
                unblockSets.add(listOf(UnblockAction.Approve(user)))
            }
        }

        // Blocking counts may be the only obstacle.
        val clearedContext = context.copy(openBlockers = 0, openChangeRequests = 0)
        if (GateEvaluator.evaluate(gate, clearedContext).passed) {
            val actions = mutableListOf<UnblockAction>()
            if (context.openBlockers > 0 && gate.blockOnOpenBlockers) {
                actions.add(UnblockAction.ResolveBlockers(context.openBlockers))
            }
            if (context.openChangeRequests > 0 && gate.blockOnChangeRequests) {
                actions.add(UnblockAction.CloseChangeRequests(context.openChangeRequests))
            }
            if (actions.isNotEmpty()) unblockSets.add(actions)
        }

        // Rejection withdrawal.
        for (user in rejecters) {
            val simulated = withDecision(gate, user, GateDecision.ABSTAINED, context)
            if (GateEvaluator.evaluate(simulated, context).passed) {
                unblockSets.add(listOf(UnblockAction.WithdrawRejection(user)))
            }
            val approvedInstead = withDecision(gate, user, GateDecision.APPROVED, context)
            if (GateEvaluator.evaluate(approvedInstead, context).passed &&
                user !in pivotal
            ) {
                pivotal.add(user)
                unblockSets.add(listOf(UnblockAction.Approve(user)))
            }
        }

        // Pairs of approvals when no single action suffices.
        if (unblockSets.isEmpty() && pendingApprovers.size in 2..8) {
            outer@ for (i in pendingApprovers.indices) {
                for (j in i + 1 until pendingApprovers.size) {
                    var simulated =
                        withDecision(
                            gate,
                            pendingApprovers[i],
                            GateDecision.APPROVED,
                            context,
                        )
                    simulated =
                        withDecision(
                            simulated,
                            pendingApprovers[j],
                            GateDecision.APPROVED,
                            context,
                        )
                    if (GateEvaluator.evaluate(simulated, clearedContext).passed) {
                        val actions =
                            mutableListOf<UnblockAction>(
                                UnblockAction.Approve(pendingApprovers[i]),
                                UnblockAction.Approve(pendingApprovers[j]),
                            )
                        if (context.openBlockers > 0 && gate.blockOnOpenBlockers) {
                            actions.add(UnblockAction.ResolveBlockers(context.openBlockers))
                        }
                        if (context.openChangeRequests > 0 && gate.blockOnChangeRequests) {
                            actions.add(UnblockAction.CloseChangeRequests(context.openChangeRequests))
                        }
                        unblockSets.add(actions)
                        break@outer
                    }
                }
            }
        }

        if (current.status == GateStatus.EXPIRED && gate.expiresAtMicros != null) {
            unblockSets.add(listOf(UnblockAction.ExtendExpiry(gate.expiresAtMicros)))
        }

        return GateSimulation(current, unblockSets, pivotal.sortedBy { it.value })
    }

    private fun withDecision(
        gate: ApprovalGate,
        userId: UserId,
        decision: GateDecision,
        context: GateContext,
    ): ApprovalGate =
        gate.copy(
            approvals =
                gate.approvals +
                    ApprovalRecord(
                        userId,
                        decision,
                        context.nowMicros + 1,
                        context.versionHash,
                    ),
        )

    /** Human-readable next step, shortest unblock set first. */
    fun nextStep(simulation: GateSimulation): String {
        if (simulation.current.passed) return "gate already passed"
        val shortest =
            simulation.unblockSets.minByOrNull { it.size }
                ?: return "no small action set unblocks this gate: " +
                    simulation.current.reasons.joinToString("; ")
        if (shortest.isEmpty()) return "gate already passed"
        return shortest.joinToString(" + ") { action ->
            when (action) {
                is UnblockAction.Approve -> "${action.userId} approves"
                is UnblockAction.ResolveBlockers -> "resolve ${action.count} blocker(s)"
                is UnblockAction.CloseChangeRequests -> "close ${action.count} change request(s)"
                is UnblockAction.WithdrawRejection -> "${action.userId} withdraws rejection"
                is UnblockAction.ExtendExpiry -> "extend gate expiry"
            }
        }
    }
}
