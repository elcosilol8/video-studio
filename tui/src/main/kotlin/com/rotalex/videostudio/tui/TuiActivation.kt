package com.rotalex.videostudio.tui

/**
 * Enter and cancel-job activation for the dashboard.
 *
 * Split from [TuiReducer] so navigation/modal handling and action
 * activation stay separate concerns. Every execution path re-checks
 * placeholder mode and the action's enabled flag, and cancelling a job
 * only ever produces a pending confirmation, never an execution.
 */
internal object TuiActivation {
    fun activate(state: TuiState): TuiTransition =
        when (state.panel) {
            TuiPanel.Actions -> activateAction(state)
            TuiPanel.Jobs -> activateJob(state)
            TuiPanel.Board -> execute(state, "board", jobId = null)
            TuiPanel.Accounts, TuiPanel.Alerts ->
                TuiTransition(
                    state.copy(
                        status = state.selectedRow().text,
                        statusIsError = state.selectedRow().kind == TuiRowKind.Error,
                        detailLines = emptyList(),
                    ),
                )
        }

    private fun activateAction(state: TuiState): TuiTransition {
        val actionId = state.selectedRow().refId
        val action = state.snapshot.actions.firstOrNull { it.id == actionId }
        return when {
            action == null -> TuiTransition(state)
            state.isPlaceholder -> disabledPlaceholder(state)
            !action.enabled -> disabled(state, action)
            action.id == "cancel-job" -> requestCancelJob(state)
            action.id == "open-job" -> execute(state, action.id, state.selectedJobId())
            else -> execute(state, action.id, jobId = null)
        }
    }

    private fun activateJob(state: TuiState): TuiTransition {
        val jobId = state.selectedRow().refId
        return if (jobId == null) {
            TuiTransition(
                state.copy(status = "No job selected.", statusIsError = true),
            )
        } else {
            execute(state, "open-job", jobId)
        }
    }

    fun requestCancelJob(state: TuiState): TuiTransition {
        val jobId = state.selectedJobId()
        val job = state.snapshot.jobs.firstOrNull { it.id == jobId }
        return when {
            state.isPlaceholder -> disabledPlaceholder(state)
            job == null ->
                TuiTransition(
                    state.copy(status = "No active job selected to cancel.", statusIsError = true),
                )
            isTerminalJobState(job.state) ->
                TuiTransition(
                    state.copy(
                        status = "Job ${job.id} is already ${job.state}; nothing to cancel.",
                        statusIsError = true,
                    ),
                )
            else ->
                TuiTransition(
                    state.copy(
                        pendingConfirmation =
                            TuiPendingConfirmation(
                                actionId = "cancel-job",
                                jobId = job.id,
                                prompt = "Cancel job ${job.id} (${job.state}, ${job.target})?",
                            ),
                    ),
                )
        }
    }

    private fun execute(
        state: TuiState,
        actionId: String,
        jobId: String?,
    ): TuiTransition {
        val action = state.snapshot.actions.firstOrNull { it.id == actionId }
        return when {
            state.isPlaceholder -> disabledPlaceholder(state)
            action != null && !action.enabled -> disabled(state, action)
            else ->
                TuiTransition(
                    state.copy(status = "Working…", statusIsError = false, detailLines = emptyList()),
                    TuiEffect.Execute(actionId, jobId),
                )
        }
    }

    private fun disabled(
        state: TuiState,
        action: TuiAction,
    ): TuiTransition =
        TuiTransition(
            state.copy(
                status = "${action.label} is disabled: ${action.detail}",
                statusIsError = true,
            ),
        )

    private fun disabledPlaceholder(state: TuiState): TuiTransition {
        val reason = (state.mode as? TuiMode.Placeholder)?.reason ?: "no workspace connected"
        return TuiTransition(
            state.copy(
                status = "Actions are disabled in placeholder mode: $reason",
                statusIsError = true,
            ),
        )
    }
}

/** Panel focus and selection movement for [TuiReducer]. */
internal object TuiNavigation {
    fun focus(
        state: TuiState,
        panel: TuiPanel,
    ): TuiTransition = TuiTransition(state.copy(panel = panel))

    fun move(
        state: TuiState,
        delta: Int,
    ): TuiTransition = moveTo(state, state.selectedIndex() + delta)

    fun moveTo(
        state: TuiState,
        index: Int,
    ): TuiTransition {
        val last = panelRows(state.panel, state.snapshot).lastIndex.coerceAtLeast(0)
        val clamped = index.coerceIn(0, last)
        return TuiTransition(
            state.copy(selections = state.selections + (state.panel to clamped)),
        )
    }
}
