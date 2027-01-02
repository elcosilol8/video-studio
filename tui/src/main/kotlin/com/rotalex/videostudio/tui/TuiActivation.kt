package com.rotalex.videostudio.tui

internal fun activateAction(
    state: TuiUiState,
    snapshot: TuiSnapshot,
): TuiKeyResult {
    val action = snapshot.actions.getOrNull(state.selected)
    return when {
        action == null -> {
            TuiKeyResult(state.copy(status = "No action selected"))
        }

        !action.enabled -> {
            TuiKeyResult(
                state.copy(status = "${action.label} is unavailable: ${action.detail}"),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(status = "Running ${action.label}…"),
                TuiEffect.Activate(
                    actionId = action.id,
                    jobId =
                        if (action.id == "open-job" || action.id == "cancel-job") {
                            snapshot.jobs
                                .firstOrNull {
                                    it.state.lowercase() !in TERMINAL_JOB_STATES
                                }?.id ?: snapshot.jobs.firstOrNull()?.id
                        } else {
                            null
                        },
                ),
            )
        }
    }
}

internal fun activateJob(
    state: TuiUiState,
    snapshot: TuiSnapshot,
): TuiKeyResult {
    val job = snapshot.jobs.getOrNull(state.selected)
    return if (job == null) {
        TuiKeyResult(state.copy(status = "No job selected"))
    } else {
        TuiKeyResult(
            state.copy(status = "Opening job ${job.id}…"),
            TuiEffect.Activate(actionId = "open-job", jobId = job.id),
        )
    }
}

private val TERMINAL_JOB_STATES = setOf("done", "failed", "cancelled", "canceled")
