package com.rotalex.videostudio.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.help
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.path
import com.rotalex.videostudio.core.accounts.FileAccountStore
import com.rotalex.videostudio.core.data.Workspace
import com.rotalex.videostudio.studio.server.StudioTokenStore
import com.rotalex.videostudio.tui.TuiActionExecutor
import com.rotalex.videostudio.tui.TuiSnapshotService
import com.rotalex.videostudio.tui.printTuiPlain
import com.rotalex.videostudio.tui.probeTuiConnection
import com.rotalex.videostudio.tui.runTuiMosaic
import java.nio.file.Files
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * `video-studio tui` — the §11 terminal UI.
 *
 * Default runs the interactive Mosaic TUI on a terminal:
 * section tabs, cursor navigation, action execution, refresh,
 * and manual server/token editing. Like every other client it
 * connects to a separate API server first (`--url`/`--token`,
 * `VIDEO_STUDIO_API_URL`/`VIDEO_STUDIO_TOKEN`, then the
 * persistent token `serve` prints); while disconnected it
 * shows only the full connection placeholder. `--local` skips
 * the server gate for the local workspace dashboard.
 * `--no-tui` (and non-interactive terminals) fall back to the same
 * information printed as plain text through Mordant, `--json` prints
 * the shared snapshot. Exit code 5 follows §10.3 for a missing
 * workspace/payload directory.
 */
class TuiCommand : CliktCommand(name = "tui") {
    override fun help(context: Context): String = "Terminal dashboard (Mosaic, with Mordant fallback)."

    private val legacy by option("--legacy").path()
    private val noTui by option("--no-tui").flag()
    private val json by option("--json").flag()
    private val action by option("--action")
        .help("Execute one snapshot action instead of rendering: pipeline-daily, board, open-job, cancel-job, open-studio")
    private val job by option("--job").help("Job id for the open-job/cancel-job actions")
    private val url by option("--url")
        .help("Studio API server the TUI connects to (default http://127.0.0.1:8080).")
    private val token by option("--token")
        .help("Studio token (default: VIDEO_STUDIO_TOKEN, then the persistent serve token).")
    private val local by option("--local").flag()
        .help("Local workspace dashboard without connecting to a server.")

    override fun run() {
        val workspace = Workspace.detect()
        val payload = legacy ?: workspace.root
        if (!Files.isDirectory(payload)) {
            echo("Workspace not found: $payload", err = true)
            throw ProgramResult(5)
        }
        val store = FileAccountStore(workspace.root)
        val requestedAction = action
        if (requestedAction != null) {
            val result = TuiActionExecutor(
                workspaceRoot = workspace.root,
                accountStore = store,
                payloadRoot = payload,
            ).execute(requestedAction, job)
            if (json) {
                echo(
                    Json { prettyPrint = true; encodeDefaults = true }
                        .encodeToString(result),
                )
            } else {
                echo(result.message)
                if (result.detail.isNotBlank()) echo(result.detail)
            }
            if (!result.ok) throw ProgramResult(5)
            return
        }
        val snapshot = TuiSnapshotService(
            workspaceRoot = workspace.root,
            accountStore = store,
            payloadRoot = payload,
        ).snapshot()

        when {
            json -> echo(
                Json { prettyPrint = true; encodeDefaults = true }
                    .encodeToString(snapshot),
            )
            noTui || System.console() == null -> {
                if (!noTui) {
                    echo("(non-interactive terminal — plain rendering)")
                }
                printTuiPlain(snapshot)
            }
            else -> {
                val service = TuiSnapshotService(
                    workspaceRoot = workspace.root,
                    accountStore = store,
                    payloadRoot = payload,
                )
                val executor = TuiActionExecutor(
                    workspaceRoot = workspace.root,
                    accountStore = store,
                    payloadRoot = payload,
                )
                val serverUrl =
                    url ?: System.getenv("VIDEO_STUDIO_API_URL")?.takeIf { it.isNotBlank() }
                        ?: "http://127.0.0.1:8080"
                val resolvedToken =
                    token ?: System.getenv("VIDEO_STUDIO_TOKEN")?.takeIf { it.isNotBlank() }
                        ?: StudioTokenStore().resolve(null).token
                runTuiMosaic(
                    initialSnapshot = snapshot,
                    initialConnection =
                        if (local) {
                            null
                        } else {
                            probeTuiConnection(serverUrl, resolvedToken)
                        },
                    onRefresh = { service.snapshot() },
                    onActivate = { actionId, jobId -> executor.execute(actionId, jobId) },
                    onReconnect = { editedUrl, editedToken ->
                        probeTuiConnection(editedUrl, editedToken)
                    },
                )
            }
        }
    }
}
