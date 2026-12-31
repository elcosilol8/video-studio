package com.rotalex.videostudio.tui

/**
 * Whether the dashboard shows live workspace data or the placeholder.
 *
 * Placeholder mode is a complete dashboard, not an error screen: every
 * panel renders with example data that is labelled as example, keyboard
 * navigation and help work, and every action is disabled with the exact
 * reason instead of failing when pressed.
 */
sealed interface TuiMode {
    /** Live data read from a real workspace. */
    data object Live : TuiMode

    /** Example data because no workspace or server is available yet. */
    data class Placeholder(
        val reason: String,
    ) : TuiMode
}

/** One snapshot plus the mode it must be presented in. */
data class TuiSource(
    val snapshot: TuiSnapshot,
    val mode: TuiMode,
)

/**
 * Builds the complete placeholder dashboard for [reason].
 *
 * The example values are deliberately obvious (`example-*` ids, an
 * `(example)` marker on labels) so nobody mistakes them for real
 * accounts, jobs or gate results. Actions mirror the live catalog with
 * `enabled = false` and the reason as their detail.
 */
fun placeholderSnapshot(
    reason: String,
    workspaceRoot: String = "(no workspace)",
    generatedAtEpochMs: Long = System.currentTimeMillis(),
): TuiSnapshot =
    TuiSnapshot(
        workspaceRoot = workspaceRoot,
        generatedAtEpochMs = generatedAtEpochMs,
        accounts =
            listOf(
                TuiAccount(id = "example-account", label = "Example account (example)", status = "active"),
                TuiAccount(id = "example-account-2", label = "Second account (example)", status = "paused"),
            ),
        board =
            TuiBoard(
                accounts = 2,
                scripts = 3,
                currentPackages = 1,
                withoutPackage = listOf("example-account-2"),
                protection = mapOf("example-gate" to 0),
                findings =
                    listOf(
                        TuiFinding(
                            severity = "WARN",
                            rule = "example-finding",
                            detail = "example finding — connect a workspace for real results",
                        ),
                    ),
            ),
        tanda =
            TuiTanda(
                upToDate = 1,
                pending = 1,
                warnings = listOf("example warning (example)"),
            ),
        jobs =
            listOf(
                TuiJob(id = "example-job", state = "running", target = "local", session = "example"),
                TuiJob(id = "example-job-done", state = "done", target = "local"),
            ),
        hardware =
            TuiHardware(
                os = "Example OS",
                arch = "example",
                cpuCores = 8,
                ramGb = 16.0,
                devices = listOf("Example GPU (example)"),
            ),
        gateAlerts = listOf("example alert — no workspace connected (example)"),
        errors = emptyList(),
        actions = placeholderActions(reason),
    )

/** The live action catalog, disabled with [reason] as every detail. */
fun placeholderActions(reason: String): List<TuiAction> =
    listOf(
        TuiAction(id = "pipeline-daily", label = "Start pipeline daily", enabled = false, detail = reason),
        TuiAction(id = "board", label = "View board", enabled = false, detail = reason),
        TuiAction(id = "open-job", label = "Open job", enabled = false, detail = reason),
        TuiAction(id = "cancel-job", label = "Cancel job", enabled = false, detail = reason),
        TuiAction(id = "open-studio", label = "Open studio in browser", enabled = false, detail = reason),
    )

/** The placeholder [TuiSource] for [reason]; see [placeholderSnapshot]. */
fun placeholderSource(
    reason: String,
    workspaceRoot: String = "(no workspace)",
    generatedAtEpochMs: Long = System.currentTimeMillis(),
): TuiSource =
    TuiSource(
        snapshot = placeholderSnapshot(reason, workspaceRoot, generatedAtEpochMs),
        mode = TuiMode.Placeholder(reason),
    )
