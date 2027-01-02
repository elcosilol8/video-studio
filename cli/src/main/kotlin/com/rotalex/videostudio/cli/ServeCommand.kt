package com.rotalex.videostudio.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.help
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.path
import com.rotalex.videostudio.core.data.Workspace
import com.rotalex.videostudio.studio.server.CloudflareTunnel
import com.rotalex.videostudio.studio.server.DEFAULT_MAX_QUEUED_JOBS
import com.rotalex.videostudio.studio.server.ProcessTunnelLauncher
import com.rotalex.videostudio.studio.server.RateLimitConfig
import com.rotalex.videostudio.studio.server.StudioServer
import com.rotalex.videostudio.studio.server.StudioTokenStore
import com.rotalex.videostudio.studio.server.WebAppDelivery
import kotlinx.coroutines.runBlocking
import java.nio.file.Path

/** Exit code for configuration errors (CLI contract). */
internal const val EXIT_CONFIG_ERROR: Int = 5

/**
 * Ensures the web client bundle (local developer build, then
 * per-version cache, then verified Release download) and
 * returns its directory, or null with the reason echoed.
 * Delivery failures are reported, never fatal to the API.
 */
@Suppress("TooGenericExceptionCaught")
internal fun ensureWebAssets(
    workspaceRoot: Path,
    webAssets: Path?,
    echo: (String) -> Unit,
): Path? {
    val localAssets = webAssets ?: StudioAssets.findAssets(workspaceRoot)
    val assetsDir =
        try {
            runBlocking {
                WebAppDelivery.create(AppVersion.VERSION).ensureInstalled(localAssets)
            }
        } catch (error: Exception) {
            echo("studio web unavailable: ${error.message}")
            null
        }
    if (assetsDir != null) {
        echo("studio web bundle: $assetsDir")
    }
    return assetsDir
}

/**
 * `serve` — the whole studio in one process on one port
 * (default http://127.0.0.1:8080): the API plus the compiled
 * web client, which receives the same token via `/config.js`.
 * The token is persistent: generated on first run, stored in
 * the user config directory, reused on every restart, and
 * printed with the URL so Android/desktop can copy it.
 * `--token` overrides without storing, `--rotate-token`
 * replaces the stored token, `--api-only` skips the web
 * client. `--lan` binds all interfaces (token never
 * injected into the page then); `--tunnel` stays on loopback
 * behind cloudflared. `--with-web`/`--web-port` are accepted
 * for compatibility; the web client shares `--port`.
 */
open class ServeCommand(
    name: String = "serve",
) : CliktCommand(name = name) {
    override fun help(context: Context): String = "Serve the studio: API + web client, one port."

    private val port by option("--port").int().default(StudioServer.DEFAULT_PORT)
    private val token by option("--token")
    private val lan by option("--lan", "--public")
        .flag()
        .help("Bind the LAN (Wi-Fi, token required); --public is a deprecated alias.")
    private val concurrency by option("--concurrency").int().default(1)
    private val maxQueuedJobs by option("--max-queued-jobs").int().default(DEFAULT_MAX_QUEUED_JOBS)
    private val rateLimitIp by option("--rate-limit-ip").int().default(RateLimitConfig().perIpPerMinute)
    private val rateLimitToken by option("--rate-limit-token").int().default(RateLimitConfig().perTokenPerMinute)
    private val rateLimitAuth by option("--rate-limit-auth").int().default(RateLimitConfig().failedAuthPerMinute)
    private val trustProxy by option("--trust-proxy").flag().help("Trust a proxy that overwrites X-Forwarded-For.")
    private val tunnel by option("--tunnel").help("Cloudflare tunnel mode: quick or named.")
    private val tunnelName by option("--tunnel-name").help("Name of the named Cloudflare tunnel.")
    private val withWeb by option("--with-web")
        .flag()
        .help("Compatibility no-op: the web client is served by default on --port.")
    private val apiOnly by option("--api-only")
        .flag()
        .help("Serve only the API, without the web client.")
    private val injectWebToken by option("--inject-web-token")
        .flag()
        .help("Inject the token into /config.js even on non-loopback binds (trusted local Docker only).")
    private val rotateToken by option("--rotate-token")
        .flag()
        .help("Replace the stored studio token with a new one.")
    private val tokenFile by option("--token-file")
        .path()
        .help("Studio token file (default: user config directory).")
    private val webAssets by option("--web-assets").path().help("Web client assets directory.")
    private val webPort by option("--web-port")
        .int()
        .help("Deprecated: the web client shares --port; a different value is an error.")
    private val webOrigins by option("--web-origin")
        .multiple()
        .help("Browser origin allowed to call this API (repeatable).")
    private val colab by option("--colab").flag()

    override fun run() {
        if (concurrency < 1) {
            echo("--concurrency must be >= 1: $concurrency")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (maxQueuedJobs < 1) {
            echo("--max-queued-jobs must be >= 1: $maxQueuedJobs")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (rateLimitIp < 1 || rateLimitToken < 1 || rateLimitAuth < 1) {
            echo(
                "--rate-limit-ip/--rate-limit-token/--rate-limit-auth must be >= 1: " +
                    "ip=$rateLimitIp token=$rateLimitToken auth=$rateLimitAuth",
            )
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (tunnel != null && tunnel !in setOf("quick", "named")) {
            echo("--tunnel must be quick or named: $tunnel")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (tunnel == "named" && tunnelName.isNullOrBlank()) {
            echo("--tunnel named requires --tunnel-name")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        val serveWeb = !apiOnly || (withWeb && !apiOnly)
        if (webPort != null && webPort != port) {
            echo("--web-port is deprecated: web and API share one port; use --port $port only")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        if (apiOnly && webAssets != null) {
            echo("--api-only cannot be combined with --web-assets")
            throw ProgramResult(EXIT_CONFIG_ERROR)
        }
        val workspaceRoot = Workspace.detect().root
        val projectsDir = workspaceRoot.resolve("projects")
        val host = resolveServeHost(public = lan, tunnel = tunnel != null)
        val resolved =
            if (tokenFile != null) {
                StudioTokenStore(tokenFile!!).resolve(token ?: System.getenv("VIDEO_STUDIO_TOKEN"), rotateToken)
            } else {
                StudioTokenStore().resolve(token ?: System.getenv("VIDEO_STUDIO_TOKEN"), rotateToken)
            }
        val resolvedToken = resolved.token
        echo("studio: http://127.0.0.1:$port (API + web, one process)")
        echo(serveAccessLine(lan = lan, tunnel = tunnel != null))
        val lanHost = if (lan && tunnel == null) lanAddress() else null
        if (lan && tunnel == null) {
            echo(
                "studio LAN: http://${lanHost ?: "<this-machine-ip>"}:$port " +
                    "(Wi-Fi devices; token required, not injected)",
            )
        }
        echo("studio API: http://127.0.0.1:$port/api (projects: $projectsDir, concurrency: $concurrency)")
        echo("studio token: $resolvedToken")
        val pairingBase =
            if (lanHost != null) "http://$lanHost:$port" else "http://127.0.0.1:$port"
        val pairingUrl = java.net.URLEncoder.encode(pairingBase, "UTF-8")
        val pairingToken = java.net.URLEncoder.encode(resolvedToken, "UTF-8")
        echo("studio pairing: videostudio://connect?url=$pairingUrl&token=$pairingToken")
        echo(
            "studio token source: ${resolved.source.name.lowercase()}" +
                (resolved.file?.let { " ($it)" } ?: " (--token, not stored)") +
                "; same token for web, Android and desktop",
        )
        echo(
            "studio rate limits per minute: ip=$rateLimitIp token=$rateLimitToken " +
                "failedAuth=$rateLimitAuth trustProxy=$trustProxy",
        )
        val assetsDir = if (serveWeb) ensureWebAssets(workspaceRoot, webAssets) { echo(it) } else null
        val tunnelRunner =
            tunnel?.let { mode ->
                try {
                    val runner = CloudflareTunnel(ProcessTunnelLauncher(), workspaceRoot)
                    val info =
                        runner.start(mode, port, tunnelName) { url ->
                            echo("studio tunnel: $url")
                            echo("warning: public URL; studio token required (--rotate-token replaces it)")
                            val tunnelPairingUrl =
                                java.net.URLEncoder.encode(url, "UTF-8")
                            echo(
                                "studio pairing: videostudio://connect" +
                                    "?url=$tunnelPairingUrl&token=$pairingToken",
                            )
                        }
                    if (info.url == null) {
                        echo("studio tunnel: started without a detected URL (mode=$mode)")
                    }
                    Runtime.getRuntime().addShutdownHook(Thread { runner.close() })
                    runner
                } catch (error: Exception) {
                    echo("studio tunnel unavailable: ${error.message}")
                    null
                }
            }
        try {
            StudioServer(
                workspaceRoot = workspaceRoot,
                port = port,
                host = host,
                authToken = resolvedToken,
                assetsDir = assetsDir,
                jobConcurrency = concurrency,
                colabEnabled = colab,
                maxQueuedJobs = maxQueuedJobs,
                webPort = port,
                webOrigins = webOrigins.toSet(),
                injectWebToken = if (injectWebToken) true else null,
                rateLimit =
                    RateLimitConfig(
                        perIpPerMinute = rateLimitIp,
                        perTokenPerMinute = rateLimitToken,
                        failedAuthPerMinute = rateLimitAuth,
                        trustProxy = trustProxy,
                    ),
            ).start()
        } finally {
            tunnelRunner?.close()
        }
    }
}

/**
 * `studio serve` — same API server as the top-level `serve`
 * command, grouped under `studio` per the §10.1 command tree.
 */
class StudioServeCommand : ServeCommand("serve") {
    override fun help(context: Context): String = "Serve the studio: API + web client, one port (studio group)."
}

/**
 * Distribution bind decision: local loopback by default,
 * `--lan` binds the LAN (0.0.0.0) for Wi-Fi devices with
 * the token, and `--tunnel` keeps loopback behind Cloudflare.
 * There is no VPS mode.
 */
internal fun resolveServeHost(
    public: Boolean,
    tunnel: Boolean,
): String =
    when {
        tunnel -> StudioServer.DEFAULT_HOST
        public -> "0.0.0.0"
        else -> StudioServer.DEFAULT_HOST
    }

/**
 * Who can reach the server, printed at startup for every
 * serve shape: local by default, Wi-Fi devices with `--lan`,
 * anyone with the link with `--tunnel`.
 */
internal fun serveAccessLine(
    lan: Boolean,
    tunnel: Boolean,
): String =
    "access: " +
        when {
            tunnel -> "anyone with the tunnel link (token required)"
            lan -> "devices on your Wi-Fi network (token required)"
            else -> "only this machine"
        }

/** First private IPv4 address of this machine, for LAN pairing. */
internal fun lanAddress(): String? {
    val addresses =
        runCatching {
            java.net.NetworkInterface
                .getNetworkInterfaces()
                .toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .filterIsInstance<java.net.Inet4Address>()
                .mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
    return pickLanAddress(addresses)
}

/** Picks the first private (RFC 1918) IPv4 address, if any. */
internal fun pickLanAddress(addresses: List<String>): String? =
    addresses.firstOrNull { address ->
        address.startsWith("192.168.") ||
            address.startsWith("10.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(address)
    }
