package com.rotalex.videostudio.tui

internal fun projectLines(
    snapshot: TuiSnapshot,
    state: TuiUiState,
    connection: TuiConnection?,
): List<String> =
    when {
        connection == null -> {
            listOf(
                "  (projects live on the server — restart without --local)",
            )
        }

        snapshot.projects.isEmpty() -> {
            listOf("  (no projects yet — press n to create one)")
        }

        else -> {
            snapshot.projects.mapIndexed { index, project ->
                "${cursor(index, state)}${project.id}  ${project.name}  " +
                    "account=${project.account}  cues=${project.cueCount}"
            }
        }
    }

internal fun projectFormLines(state: TuiUiState): List<String> {
    val nameCursor = if (state.creatingProject == TuiProjectField.Name) ">" else " "
    val accountCursor = if (state.creatingProject == TuiProjectField.Account) ">" else " "
    return buildList {
        add("Video Studio — TUI")
        add("")
        add("Create project")
        add("")
        add("$nameCursor Name:    ${state.projectNameDraft}")
        add("$accountCursor Account: ${state.projectAccountDraft}")
        state.status?.let { status ->
            add("")
            add(status)
        }
        add("")
        add("Type to edit · Enter next/create · Tab switch field · Esc cancel")
    }
}

