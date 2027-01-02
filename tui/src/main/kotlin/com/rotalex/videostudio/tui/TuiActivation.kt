package com.rotalex.videostudio.tui

/**
 * Activates the action under the Actions cursor. Job actions act
 * on the job selected in Jobs ([TuiUiState.selectedJobId]) and
 * never fall back to the first active job: without a selection,
 * or with a stale or terminal one, they only explain what to do.
 * Cancelling additionally requires the explicit confirmation in
 * [handleCancelConfirmation] before any effect is requested.
 */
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

        action.id == "cancel-job" -> {
            requestJobCancel(state, snapshot)
        }

        action.id == "open-job" -> {
            openSelectedJob(state, snapshot, action.label)
        }

        else -> {
            TuiKeyResult(
                state.copy(status = "Running ${action.label}…"),
                TuiEffect.Activate(actionId = action.id),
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
            state.copy(
                status = "Opening job ${job.id}…",
                selectedJobId = job.id,
            ),
            TuiEffect.Activate(actionId = "open-job", jobId = job.id),
        )
    }
}

/**
 * Asks for confirmation to cancel the selected job: the job
 * under the cursor in Jobs, or the remembered Jobs selection
 * from Actions. Only the prompt is produced here; the cancel
 * effect exists solely after [handleCancelConfirmation] sees
 * the confirm key.
 */
internal fun requestJobCancel(
    state: TuiUiState,
    snapshot: TuiSnapshot,
): TuiKeyResult {
    val job =
        if (state.section == TuiSection.Jobs) {
            snapshot.jobs.getOrNull(state.selected)
        } else {
            snapshot.jobs.firstOrNull { it.id == state.selectedJobId }
        }
    return when {
        job == null && state.section == TuiSection.Jobs -> {
            TuiKeyResult(state.copy(status = "No job selected"))
        }

        job == null && state.selectedJobId == null -> {
            TuiKeyResult(
                state.copy(
                    status = "Select a job in Jobs first (press 4), then cancel it",
                ),
            )
        }

        job == null -> {
            TuiKeyResult(
                state.copy(
                    status =
                        "Selected job ${state.selectedJobId} is no longer listed — " +
                            "pick one in Jobs (press 4)",
                ),
            )
        }

        job.state.lowercase() in TERMINAL_JOB_STATES -> {
            TuiKeyResult(
                state.copy(
                    status = "Job ${job.id} is already ${job.state} — nothing to cancel",
                    selectedJobId = job.id,
                ),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    status =
                        "Cancel job ${job.id} (${job.state})? " +
                            "y confirm · n/Esc keep it",
                    selectedJobId = job.id,
                    pendingCancelJobId = job.id,
                ),
            )
        }
    }
}

/**
 * Resolves a pending cancel confirmation. `y` is the only key
 * that requests the cancel effect; `n` and Escape abort, and
 * every other key (including Enter and `q`) keeps waiting so a
 * stray press can neither cancel the job nor quit past it.
 */
internal fun handleCancelConfirmation(
    state: TuiUiState,
    key: String,
): TuiKeyResult {
    val jobId = state.pendingCancelJobId
    return when {
        jobId == null -> {
            TuiKeyResult(state)
        }

        key == "y" || key == "Y" -> {
            TuiKeyResult(
                state.copy(
                    status = "Cancelling job $jobId…",
                    pendingCancelJobId = null,
                ),
                TuiEffect.Activate(actionId = "cancel-job", jobId = jobId),
            )
        }

        key == "n" || key == "N" || key == "Escape" -> {
            TuiKeyResult(
                state.copy(
                    status = "Kept job $jobId — cancel aborted",
                    pendingCancelJobId = null,
                ),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    status = "Cancel job $jobId? y confirm · n/Esc keep it",
                ),
            )
        }
    }
}

private fun openSelectedJob(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    label: String,
): TuiKeyResult {
    val job = snapshot.jobs.firstOrNull { it.id == state.selectedJobId }
    return when {
        job != null -> {
            TuiKeyResult(
                state.copy(status = "Running $label…"),
                TuiEffect.Activate(actionId = "open-job", jobId = job.id),
            )
        }

        state.selectedJobId == null -> {
            TuiKeyResult(
                state.copy(
                    status = "Select a job in Jobs first (press 4), then open it",
                ),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    status =
                        "Selected job ${state.selectedJobId} is no longer listed — " +
                            "pick one in Jobs (press 4)",
                ),
            )
        }
    }
}

private val TERMINAL_JOB_STATES = setOf("done", "failed", "cancelled", "canceled")
