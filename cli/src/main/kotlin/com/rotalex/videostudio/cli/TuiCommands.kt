package com.rotalex.videostudio.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.help
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import com.rotalex.videostudio.core.accounts.FileAccountStore
import com.rotalex.videostudio.core.data.Workspace
import com.rotalex.videostudio.tui.TuiActionExecutor
import com.rotalex.videostudio.tui.TuiActionResult
import com.rotalex.videostudio.tui.TuiAppConfig
import com.rotalex.videostudio.tui.TuiMode
import com.rotalex.videostudio.tui.TuiSnapshotService
import com.rotalex.videostudio.tui.TuiSource
import com.rotalex.videostudio.tui.placeholderSource
import com.rotalex.videostudio.tui.printTuiPlain
import com.rotalex.videostudio.tui.runTuiMosaic
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path

private const val EXIT_WORKSPACE = 5
private const val EXIT_USAGE = 2
private const val DEFAULT_REFRESH_SECONDS = 5
private const val MILLIS_PER_SECOND = 1_000L

/**
 * `video-studio tui` — the §11 terminal UI.
 *
 * Default runs the interactive Mosaic dashboard on a terminal: Tab
 * switches panels (Board, Jobs, Accounts, Actions, Alerts), arrows or
 * j/k move, Enter runs the selected action, `c` cancels the selected
 * job after confirmation, `r` refreshes (it also refreshes itself),
 * `?` shows help and `q` quits.
 *
 * Without a workspace the dashboard still opens complete, in
 * placeholder mode: every panel shows labelled example data, navigation
 * works and actions are disabled with their reason; if the workspace
 * appears, the next refresh turns it live. `--no-tui` (and
 * non-interactive terminals) print the same dashboard as plain text,
 * `--json` prints the shared snapshot, and `--action` executes one
 * catalog action. The machine-facing `--json`/`--action` paths keep
 * exit code 5 (§10.3) for a missing workspace instead of placeholder
 * data, so scripts never consume example values as real ones.
 */
class TuiCommand : CliktCommand(name = "tui") {
    override fun help(context: Context): String = "Interactive terminal dashboard (Mosaic, with Mordant fallback)."

    private val legacy by option("--legacy").path()
    private val noTui by option("--no-tui").flag()
    private val json by option("--json").flag()
    private val action by option("--action")
        .help("Execute one snapshot action instead of rendering: pipeline-daily, board, open-job, cancel-job, open-studio")
    private val job by option("--job").help("Job id for the open-job/cancel-job actions")
    private val refreshSeconds by option("--refresh-seconds")
        .int()
        .default(DEFAULT_REFRESH_SECONDS)
        .help("Seconds between automatic dashboard refreshes (interactive mode)")

    override fun run() {
        if (refreshSeconds < 1) {
            echo("--refresh-seconds must be at least 1", err = true)
            throw ProgramResult(EXIT_USAGE)
        }
        val workspace = Workspace.detect()
        val payload = legacy ?: workspace.root
        val machineFacing = json || action != null
        if (machineFacing && !Files.isDirectory(payload)) {
            echo("Workspace not found: $payload", err = true)
            throw ProgramResult(EXIT_WORKSPACE)
        }
        val requestedAction = action
        if (requestedAction != null) {
            runAction(workspace.root, payload, requestedAction)
            return
        }
        val source = loadSource(workspace.root, payload)
        when {
            json ->
                echo(
                    Json {
                        prettyPrint = true
                        encodeDefaults = true
                    }.encodeToString(source.snapshot),
                )
            noTui || System.console() == null -> {
                if (!noTui) {
                    echo("(non-interactive terminal — plain rendering)")
                }
                printTuiPlain(source.snapshot, source.mode)
            }
            else ->
                runTuiMosaic(
                    TuiAppConfig(
                        initial = source,
                        snapshotProvider = { loadSource(workspace.root, payload) },
                        actionExecutor = { actionId, jobId ->
                            executeAction(workspace.root, payload, actionId, jobId)
                        },
                        refreshIntervalMs = refreshSeconds * MILLIS_PER_SECOND,
                    ),
                )
        }
    }

    private fun loadSource(
        workspaceRoot: Path,
        payload: Path,
    ): TuiSource =
        if (Files.isDirectory(payload)) {
            TuiSource(
                snapshot =
                    TuiSnapshotService(
                        workspaceRoot = workspaceRoot,
                        accountStore = FileAccountStore(workspaceRoot),
                        payloadRoot = payload,
                    ).snapshot(),
                mode = TuiMode.Live,
            )
        } else {
            placeholderSource(
                reason = "workspace not found: $payload — create it or pass --legacy <dir>",
                workspaceRoot = payload.toString(),
            )
        }

    private fun executeAction(
        workspaceRoot: Path,
        payload: Path,
        actionId: String,
        jobId: String?,
    ): TuiActionResult =
        if (Files.isDirectory(payload)) {
            TuiActionExecutor(
                workspaceRoot = workspaceRoot,
                accountStore = FileAccountStore(workspaceRoot),
                payloadRoot = payload,
            ).execute(actionId, jobId)
        } else {
            TuiActionResult(
                actionId = actionId,
                ok = false,
                message =
                    "Actions are disabled in placeholder mode: " +
                        "workspace not found: $payload",
            )
        }

    private fun runAction(
        workspaceRoot: Path,
        payload: Path,
        requestedAction: String,
    ) {
        val result = executeAction(workspaceRoot, payload, requestedAction, job)
        if (json) {
            echo(
                Json {
                    prettyPrint = true
                    encodeDefaults = true
                }.encodeToString(result),
            )
        } else {
            echo(result.message)
            if (result.detail.isNotBlank()) echo(result.detail)
        }
        if (!result.ok) throw ProgramResult(EXIT_WORKSPACE)
    }
}
