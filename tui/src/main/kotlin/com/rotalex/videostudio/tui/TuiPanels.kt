package com.rotalex.videostudio.tui

import java.util.Locale

/** The five focusable panels of the interactive dashboard, in tab order. */
enum class TuiPanel(
    val title: String,
) {
    Board("Board"),
    Jobs("Jobs"),
    Accounts("Accounts"),
    Actions("Actions"),
    Alerts("Alerts"),
    ;

    /** The next panel in tab order, wrapping at the end. */
    fun next(): TuiPanel = entries[(ordinal + 1) % entries.size]

    /** The previous panel in tab order, wrapping at the start. */
    fun previous(): TuiPanel = entries[(ordinal + entries.size - 1) % entries.size]
}

/** Visual weight of one panel row; the renderer maps it to color and style. */
enum class TuiRowKind {
    Normal,
    Header,
    Ok,
    Warning,
    Error,
    Disabled,
    Muted,
}

/**
 * One selectable line inside a panel.
 *
 * [refId] carries the domain id behind the row (job id, account id or
 * action id) so Enter can act on the exact selection instead of guessing
 * from the rendered text.
 */
data class TuiRow(
    val text: String,
    val kind: TuiRowKind = TuiRowKind.Normal,
    val refId: String? = null,
)

private val TERMINAL_JOB_STATES = setOf("done", "failed", "cancelled", "canceled")
private val FAILED_JOB_STATES = setOf("failed", "cancelled", "canceled")

/** True when [state] is a terminal job state that can no longer be cancelled. */
fun isTerminalJobState(state: String): Boolean = state.lowercase() in TERMINAL_JOB_STATES

/** The rows of [panel] for [snapshot]; every panel always has at least one row. */
fun panelRows(
    panel: TuiPanel,
    snapshot: TuiSnapshot,
): List<TuiRow> =
    when (panel) {
        TuiPanel.Board -> boardRows(snapshot)
        TuiPanel.Jobs -> jobRows(snapshot)
        TuiPanel.Accounts -> accountRows(snapshot)
        TuiPanel.Actions -> actionRows(snapshot)
        TuiPanel.Alerts -> alertRows(snapshot)
    }

/** Board rows: matrix, protection gates, findings, tanda and hardware. */
fun boardRows(snapshot: TuiSnapshot): List<TuiRow> =
    buildList {
        val board = snapshot.board
        if (board == null) {
            add(TuiRow("(board unavailable)", TuiRowKind.Warning))
        } else {
            add(
                TuiRow(
                    "Matrix: ${board.accounts} accounts · ${board.scripts} scripts · " +
                        "${board.currentPackages} with current package",
                    TuiRowKind.Header,
                ),
            )
            if (board.withoutPackage.isNotEmpty()) {
                add(
                    TuiRow(
                        "Without package: ${board.withoutPackage.joinToString(", ")}",
                        TuiRowKind.Warning,
                    ),
                )
            }
            for ((tool, fails) in board.protection.entries.sortedBy { it.key }) {
                add(
                    TuiRow(
                        "Protection $tool: ${if (fails == 0) "OK" else "$fails FAIL"}",
                        if (fails == 0) TuiRowKind.Ok else TuiRowKind.Error,
                    ),
                )
            }
            if (board.findings.isEmpty()) {
                add(TuiRow("No open failures.", TuiRowKind.Ok))
            } else {
                for (finding in board.findings) {
                    add(
                        TuiRow(
                            "${finding.severity} ${finding.rule} — ${finding.detail}",
                            if (finding.severity.equals("FAIL", ignoreCase = true)) {
                                TuiRowKind.Error
                            } else {
                                TuiRowKind.Warning
                            },
                        ),
                    )
                }
            }
        }
        addAll(tandaRows(snapshot))
        addAll(hardwareRows(snapshot))
    }

private fun tandaRows(snapshot: TuiSnapshot): List<TuiRow> =
    buildList {
        snapshot.tanda?.let { tanda ->
            add(TuiRow("Tanda: ${tanda.upToDate} up to date · ${tanda.pending} pending"))
            for (warning in tanda.warnings) {
                add(TuiRow("WARNING: $warning", TuiRowKind.Warning))
            }
        }
    }

private fun hardwareRows(snapshot: TuiSnapshot): List<TuiRow> =
    buildList {
        snapshot.hardware?.let { hardware ->
            val ram = String.format(Locale.ROOT, "%.1f", hardware.ramGb)
            add(
                TuiRow(
                    "Hardware: ${hardware.os} ${hardware.arch} · ${hardware.cpuCores} cores · $ram GB RAM",
                    TuiRowKind.Muted,
                ),
            )
            if (hardware.devices.isNotEmpty()) {
                add(TuiRow("Devices: ${hardware.devices.joinToString(", ")}", TuiRowKind.Muted))
            }
        }
    }

/** Job rows, one per recorded job, colored by state. */
fun jobRows(snapshot: TuiSnapshot): List<TuiRow> {
    if (snapshot.jobs.isEmpty()) {
        return listOf(TuiRow("(no jobs recorded)", TuiRowKind.Muted))
    }
    return snapshot.jobs.map { job ->
        val session = job.session?.let { "  session=$it" }.orEmpty()
        TuiRow(
            text = "${job.id}  ${job.state}  ${job.target}$session",
            kind =
                when (job.state.lowercase()) {
                    "done" -> TuiRowKind.Ok
                    in FAILED_JOB_STATES -> TuiRowKind.Error
                    else -> TuiRowKind.Normal
                },
            refId = job.id,
        )
    }
}

/** Account rows, or the exact commands that create the first account. */
fun accountRows(snapshot: TuiSnapshot): List<TuiRow> {
    if (snapshot.accounts.isEmpty()) {
        return listOf(
            TuiRow("(no accounts yet)", TuiRowKind.Muted),
            TuiRow("Create one with: account add ID", TuiRowKind.Muted),
            TuiRow("Import one with: account import FILE.zip", TuiRowKind.Muted),
        )
    }
    return snapshot.accounts.map { account ->
        TuiRow(
            text = "${account.id}  ${account.label}  [${account.status}]",
            kind =
                if (account.status.equals("active", ignoreCase = true)) {
                    TuiRowKind.Normal
                } else {
                    TuiRowKind.Warning
                },
            refId = account.id,
        )
    }
}

/** Action rows from the snapshot catalog; disabled actions say why in the detail. */
fun actionRows(snapshot: TuiSnapshot): List<TuiRow> {
    if (snapshot.actions.isEmpty()) {
        return listOf(TuiRow("(no actions declared)", TuiRowKind.Muted))
    }
    return snapshot.actions.map { action ->
        TuiRow(
            text = "${if (action.enabled) "[x]" else "[ ]"} ${action.label} — ${action.detail}",
            kind = if (action.enabled) TuiRowKind.Normal else TuiRowKind.Disabled,
            refId = action.id,
        )
    }
}

/** Alert rows: gate alerts first, then recorded snapshot errors. */
fun alertRows(snapshot: TuiSnapshot): List<TuiRow> =
    buildList {
        for (alert in snapshot.gateAlerts) {
            add(TuiRow("ALERT $alert", TuiRowKind.Error))
        }
        for (error in snapshot.errors) {
            add(TuiRow("ERROR $error", TuiRowKind.Error))
        }
        if (isEmpty()) {
            add(TuiRow("(no gate alerts)", TuiRowKind.Ok))
        }
    }

/** The keyboard help lines shown by the `?` overlay. */
fun helpLines(): List<String> =
    listOf(
        "Tab / Shift+Tab   next / previous panel",
        "1-5               jump to Board / Jobs / Accounts / Actions / Alerts",
        "h l / Left Right  previous / next panel",
        "j k / Up Down     move selection",
        "g / G, Home / End first / last row",
        "PageUp / PageDown move by a page",
        "Enter             run the selected action, open the selected job,",
        "                  or show the selected row in the status line",
        "c                 cancel the selected job (asks for confirmation)",
        "r                 refresh now (the dashboard also refreshes itself)",
        "?                 this help",
        "Esc               close help / cancel a pending confirmation",
        "q                 quit",
        "",
        "Cancelling a job always asks first: y confirms, n or Esc aborts.",
        "In placeholder mode every action is disabled and says why;",
        "navigation, help and refresh keep working so the layout is",
        "fully explorable before a workspace or server exists.",
    )
