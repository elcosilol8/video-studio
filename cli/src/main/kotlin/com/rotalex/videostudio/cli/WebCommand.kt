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
import com.rotalex.videostudio.core.data.Workspace
import com.rotalex.videostudio.studio.server.DEFAULT_MAX_QUEUED_JOBS
import com.rotalex.videostudio.studio.server.StudioServer
import com.rotalex.videostudio.studio.server.StudioWebServer
import com.rotalex.videostudio.studio.server.generateStudioToken

/**
 * `web` — the web client only: serves the Compose Wasm bundle
 * (blocking) as a client of an API server it does not start.
 * The client connects to `--api-url` (default the local
 * `video-studio serve`) and the user can change server and
 * token in its settings. `--with-server` additionally starts
 * the API server in the same execution on `--server-port`,
 * with the same token, so one command runs the whole studio.
 * `--public` binds the web client (and the API server, when
 * started) on all interfaces; the token is never injected
 * into a publicly served page.
 */
class WebCommand : CliktCommand(name = "web") {
    override fun help(context: Context): String =
        "Serve the web client (Compose Wasm); " +
            "--with-server also starts the API."

    private val port by option("--port")
        .int()
        .default(StudioServer.DEFAULT_WEB_PORT)
        .help("Port of the web client.")
    private val public by option("--public").flag()
    private val apiUrl by option("--api-url")
        .help("API server the web client connects to (default http://127.0.0.1:8080).")
    private val token by option("--token")
        .help("Studio token: injected as the client default on loopback, and the API token with --with-server.")
    private val webAssets by option("--web-assets").path().help("Web client assets directory.")
    private val withServer by option("--with-server")
        .flag()
        .help("Also start the API server in this execution.")
    private val serverPort by option("--server-port")
        .int()
        .default(StudioServer.DEFAULT_PORT)
        .help("Port of the API server when --with-server is set.")
    private val concurrency by option("--concurrency").int().default(1)
    private val maxQueuedJobs by option("--max-queued-jobs").int().default(DEFAULT_MAX_QUEUED_JOBS)
    private val colab by option("--colab").flag()

    override fun run() {
        val resolvedApiUrl = validate()
        val workspaceRoot = Workspace.detect().root
        val host = if (public) "0.0.0.0" else StudioServer.DEFAULT_HOST
        val assetsDir = ensureWebAssets(workspaceRoot, webAssets) { echo(it) }
        if (assetsDir == null) {
            echo("web client bundle unavailable; build it with :webApp:wasmJsBrowserDistribution or pass --web-assets")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (withServer) {
            runWithServer(workspaceRoot, host, assetsDir)
        } else {
            echo("studio web client: http://127.0.0.1:$port (API server: $resolvedApiUrl)")
            echo("start the API server separately with: video-studio serve")
            StudioWebServer(
                assetsDir = assetsDir,
                host = host,
                port = port,
                apiBase = resolvedApiUrl,
                token = token,
            ).start()
        }
    }

    private fun validate(): String {
        if (withServer && serverPort == port) {
            echo("--server-port must differ from --port: $port")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (concurrency < 1) {
            echo("--concurrency must be >= 1: $concurrency")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (maxQueuedJobs < 1) {
            echo("--max-queued-jobs must be >= 1: $maxQueuedJobs")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        val resolvedApiUrl =
            (apiUrl ?: "http://127.0.0.1:$serverPort").trim().trimEnd('/')
        if (!resolvedApiUrl.startsWith("http://") && !resolvedApiUrl.startsWith("https://")) {
            echo("--api-url must start with http:// or https://: $resolvedApiUrl")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (withServer && apiUrl != null && resolvedApiUrl != "http://127.0.0.1:$serverPort") {
            echo("--api-url must match the API server started by --with-server, or drop --with-server")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        return resolvedApiUrl
    }

    private fun runWithServer(
        workspaceRoot: java.nio.file.Path,
        host: String,
        assetsDir: java.nio.file.Path,
    ) {
        val generated = token == null
        val resolvedToken = token ?: generateStudioToken()
        echo("studio API server: http://127.0.0.1:$serverPort")
        echo("studio web client: http://127.0.0.1:$port (consumes the API server above)")
        if (generated) {
            echo("studio token: $resolvedToken")
        }
        StudioServer(
            workspaceRoot = workspaceRoot,
            port = serverPort,
            host = host,
            authToken = resolvedToken,
            assetsDir = assetsDir,
            jobConcurrency = concurrency,
            colabEnabled = colab,
            maxQueuedJobs = maxQueuedJobs,
            webPort = port,
            withWeb = true,
        ).start()
    }
}
