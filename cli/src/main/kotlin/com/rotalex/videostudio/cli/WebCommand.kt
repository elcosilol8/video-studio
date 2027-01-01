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
import com.rotalex.videostudio.studio.server.StudioTokenStore
import com.rotalex.videostudio.studio.server.StudioWebServer

/**
 * `web` — the web client only: serves the Compose Wasm bundle
 * (blocking) as a client of an API server it does not start.
 * The client connects to `--api-url` (default the local
 * `video-studio serve`) and the user can change server and
 * token in its settings. `--with-server` runs the whole
 * studio (API + web) in one process on `--port`, the same
 * shape as `video-studio serve`.
 * `--lan` binds the web client (and the API server, when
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
    private val lan by option("--lan", "--public")
        .flag()
        .help("Bind the LAN (Wi-Fi, token required); --public is a deprecated alias.")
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
        .help("Deprecated: with --with-server the API shares --port.")
    private val concurrency by option("--concurrency").int().default(1)
    private val maxQueuedJobs by option("--max-queued-jobs").int().default(DEFAULT_MAX_QUEUED_JOBS)
    private val colab by option("--colab").flag()

    override fun run() {
        val resolvedApiUrl = validate()
        val workspaceRoot = Workspace.detect().root
        val host = if (lan) "0.0.0.0" else StudioServer.DEFAULT_HOST
        val assetsDir = ensureWebAssets(workspaceRoot, webAssets) { echo(it) }
        if (assetsDir == null) {
            configError(
                "web client bundle unavailable; build it with " +
                    ":webApp:wasmJsBrowserDistribution or pass --web-assets",
            )
        }
        if (withServer) {
            runWithServer(workspaceRoot, host, assetsDir)
        } else {
            echo("studio web client: http://127.0.0.1:$port (API server: $resolvedApiUrl)")
            echo(serveAccessLine(lan = lan, tunnel = false))
            if (lan) {
                echo(
                    "studio LAN: http://${lanAddress() ?: "<this-machine-ip>"}:$port " +
                        "(Wi-Fi devices; token entered manually, not injected)",
                )
            }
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

    private fun configError(message: String): Nothing {
        echo(message)
        throw ProgramResult(EXIT_CONFIG_ERROR)
    }

    private fun validate(): String {
        if (withServer && serverPort != null && serverPort != port) {
            configError("--server-port is deprecated: API and web share --port $port")
        }
        if (concurrency < 1) {
            configError("--concurrency must be >= 1: $concurrency")
        }
        if (maxQueuedJobs < 1) {
            configError("--max-queued-jobs must be >= 1: $maxQueuedJobs")
        }
        val resolvedApiUrl =
            (apiUrl ?: "http://127.0.0.1:${serverPort ?: StudioServer.DEFAULT_PORT}").trim().trimEnd('/')
        if (!resolvedApiUrl.startsWith("http://") && !resolvedApiUrl.startsWith("https://")) {
            configError("--api-url must start with http:// or https://: $resolvedApiUrl")
        }
        if (withServer && apiUrl != null && resolvedApiUrl != "http://127.0.0.1:$port") {
            configError("--api-url must match the API server started by --with-server, or drop --with-server")
        }
        return resolvedApiUrl
    }

    private fun runWithServer(
        workspaceRoot: java.nio.file.Path,
        host: String,
        assetsDir: java.nio.file.Path,
    ) {
        val resolved = StudioTokenStore().resolve(token)
        echo("studio: http://127.0.0.1:$port (API + web, one process)")
        echo(serveAccessLine(lan = lan, tunnel = false))
        val lanHost = if (lan) lanAddress() else null
        if (lan) {
            echo(
                "studio LAN: http://${lanHost ?: "<this-machine-ip>"}:$port " +
                    "(Wi-Fi devices; token required, not injected)",
            )
        }
        echo("studio token: ${resolved.token}")
        val pairingBase =
            if (lanHost != null) "http://$lanHost:$port" else "http://127.0.0.1:$port"
        val pairingUrl = java.net.URLEncoder.encode(pairingBase, "UTF-8")
        val pairingToken = java.net.URLEncoder.encode(resolved.token, "UTF-8")
        echo("studio pairing: videostudio://connect?url=$pairingUrl&token=$pairingToken")
        StudioServer(
            workspaceRoot = workspaceRoot,
            port = port,
            host = host,
            authToken = resolved.token,
            assetsDir = assetsDir,
            jobConcurrency = concurrency,
            colabEnabled = colab,
            maxQueuedJobs = maxQueuedJobs,
            webPort = port,
        ).start()
    }
}
