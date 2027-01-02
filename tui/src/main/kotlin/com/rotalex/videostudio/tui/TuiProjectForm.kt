package com.rotalex.videostudio.tui

internal fun handleProjectFormKey(
    state: TuiUiState,
    key: String,
): TuiKeyResult =
    when (key) {
        "Escape" -> {
            TuiKeyResult(
                state.copy(creatingProject = null, status = "Create project cancelled"),
            )
        }

        "Tab" -> {
            TuiKeyResult(
                state.copy(
                    creatingProject =
                        if (state.creatingProject == TuiProjectField.Name) {
                            TuiProjectField.Account
                        } else {
                            TuiProjectField.Name
                        },
                ),
            )
        }

        "Enter" -> {
            submitProjectForm(state)
        }

        "Backspace", "Delete" -> {
            TuiKeyResult(
                if (state.creatingProject == TuiProjectField.Name) {
                    state.copy(projectNameDraft = state.projectNameDraft.dropLast(1))
                } else {
                    state.copy(projectAccountDraft = state.projectAccountDraft.dropLast(1))
                },
            )
        }

        else -> {
            if (key.length == 1) {
                TuiKeyResult(
                    if (state.creatingProject == TuiProjectField.Name) {
                        state.copy(projectNameDraft = state.projectNameDraft + key)
                    } else {
                        state.copy(projectAccountDraft = state.projectAccountDraft + key)
                    },
                )
            } else {
                TuiKeyResult(state)
            }
        }
    }

private fun submitProjectForm(state: TuiUiState): TuiKeyResult =
    when {
        state.projectNameDraft.isBlank() -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = TuiProjectField.Name,
                    status = "Project name is required",
                ),
            )
        }

        state.creatingProject == TuiProjectField.Name -> {
            TuiKeyResult(
                state.copy(creatingProject = TuiProjectField.Account, status = null),
            )
        }

        state.projectAccountDraft.isBlank() -> {
            TuiKeyResult(state.copy(status = "Account is required"))
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = null,
                    status = "Creating project…",
                ),
                TuiEffect.CreateProject(
                    name = state.projectNameDraft.trim(),
                    account = state.projectAccountDraft.trim(),
                ),
            )
        }
    }

internal fun openProjectForm(
    state: TuiUiState,
    snapshot: TuiSnapshot,
    localMode: Boolean,
): TuiKeyResult =
    when {
        state.section != TuiSection.Projects -> {
            TuiKeyResult(state)
        }

        localMode -> {
            TuiKeyResult(
                state.copy(
                    status =
                        "Projects live on the server — restart without --local " +
                            "to create one",
                ),
            )
        }

        else -> {
            TuiKeyResult(
                state.copy(
                    creatingProject = TuiProjectField.Name,
                    projectNameDraft = "",
                    projectAccountDraft =
                        snapshot
                            .accounts
                            .firstOrNull()
                            ?.id
                            .orEmpty(),
                    status = null,
                    detail = null,
                ),
            )
        }
    }
