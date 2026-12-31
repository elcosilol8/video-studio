package com.rotalex.videostudio.core.engine.androidapp

/**
 * Deep-link parsing and routing.
 *
 * Supported shapes (app links + custom scheme):
 *   https://videostudio.app/p/{projectId}
 *   https://videostudio.app/p/{projectId}/v/{videoId}/edit?t=12000
 *   https://videostudio.app/v/{videoId}            (player)
 *   https://videostudio.app/renders/{jobId}
 *   https://videostudio.app/renders
 *   https://videostudio.app/library?kind=audio
 *   https://videostudio.app/invite/{code}          (team invite)
 *   https://videostudio.app/auth/callback?code=..  (OAuth return)
 *   videostudio://editor?projectId=..&videoId=..
 *
 * Parsing is total and side-effect free; the caller decides what to do with
 * an [DeepLinkResult] (navigate, redeem invite, complete sign-in, ignore).
 */
public sealed interface DeepLinkResult {
    public data class Navigate(
        public val destination: Destination,
    ) : DeepLinkResult

    public data class Invite(
        public val code: String,
    ) : DeepLinkResult

    public data class AuthCallback(
        public val code: String,
        public val state: String?,
    ) : DeepLinkResult

    public data class PasswordReset(
        public val token: String,
    ) : DeepLinkResult

    public data class Rejected(
        public val reason: String,
    ) : DeepLinkResult
}

public object DeepLinks {
    public const val HOST: String = "videostudio.app"
    public const val SCHEME: String = "videostudio"

    private val inviteCodePattern = Regex("[A-Za-z0-9-]{6,64}")

    public fun parse(rawUrl: String): DeepLinkResult {
        val url = rawUrl.trim()
        if (url.isEmpty()) return DeepLinkResult.Rejected("empty url")
        if (url.length > 2048) return DeepLinkResult.Rejected("url too long")

        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return DeepLinkResult.Rejected("missing scheme")
        val scheme = url.substring(0, schemeEnd).lowercase()
        val rest = url.substring(schemeEnd + 3)

        val authority: String
        val pathAndQuery: String
        if (scheme == SCHEME) {
            // videostudio://editor?projectId=.. -> authority is the route.
            authority = ""
            pathAndQuery = rest
        } else if (scheme == "https" || scheme == "http") {
            val slash = rest.indexOf('/')
            if (slash < 0) {
                authority = rest
                pathAndQuery = ""
            } else {
                authority = rest.substring(0, slash)
                pathAndQuery = rest.substring(slash + 1)
            }
            val host = authority.substringBefore(':').lowercase()
            if (host != HOST && host != "www.$HOST") {
                return DeepLinkResult.Rejected("foreign host")
            }
            if (scheme == "http") return DeepLinkResult.Rejected("http not allowed")
        } else {
            return DeepLinkResult.Rejected("unsupported scheme")
        }

        val path = pathAndQuery.substringBefore('?').substringBefore('#')
        val query =
            UrlCodec.parseQuery(
                pathAndQuery.substringAfter('?', "").substringBefore('#'),
            )
        val segments =
            path
                .split('/')
                .filter { it.isNotEmpty() }
                .map { UrlCodec.decode(it) ?: return DeepLinkResult.Rejected("bad encoding") }

        return route(segments, query, scheme == SCHEME)
    }

    private fun route(
        segments: List<String>,
        query: Map<String, String>,
        customScheme: Boolean,
    ): DeepLinkResult {
        if (segments.isEmpty()) {
            return DeepLinkResult.Navigate(Destination.Home)
        }
        return when (segments[0]) {
            "p", "project", "projects" -> projectRoute(segments, query)
            "v", "video", "player" -> videoRoute(segments, query)
            "editor" -> editorRoute(segments, query)
            "renders", "render" -> renderRoute(segments, query)
            "library" -> {
                val account = accountIdOrNull(query["accountId"])
                if (account == null) {
                    DeepLinkResult.Rejected("library link needs accountId")
                } else {
                    val kind =
                        query["kind"]?.uppercase()?.let {
                            runCatching { AssetKindFilter.valueOf(it) }.getOrNull()
                        } ?: AssetKindFilter.ALL
                    DeepLinkResult.Navigate(Destination.AssetLibrary(account, kind))
                }
            }
            "presets" -> {
                val project = projectIdOrNull(segments.getOrNull(1) ?: query["projectId"])
                if (project == null) {
                    DeepLinkResult.Rejected("presets link needs project")
                } else {
                    DeepLinkResult.Navigate(Destination.PresetGallery(project, query["family"]))
                }
            }
            "invite" -> {
                val code = segments.getOrNull(1) ?: query["code"]
                if (code == null || !inviteCodePattern.matches(code)) {
                    DeepLinkResult.Rejected("bad invite code")
                } else {
                    DeepLinkResult.Invite(code)
                }
            }
            "auth" -> authRoute(segments, query)
            "settings" -> {
                val section =
                    segments.getOrNull(1)?.uppercase()?.let {
                        runCatching { SettingsSectionId.valueOf(it) }.getOrNull()
                    }
                if (section == null) {
                    DeepLinkResult.Navigate(Destination.Settings)
                } else {
                    DeepLinkResult.Navigate(Destination.SettingsSection(section))
                }
            }
            "inbox", "notifications" -> DeepLinkResult.Navigate(Destination.NotificationsInbox)
            "home" -> DeepLinkResult.Navigate(Destination.Home)
            "account" -> DeepLinkResult.Navigate(Destination.AccountHome)
            "storage" -> DeepLinkResult.Navigate(Destination.StorageManager)
            else -> {
                // Custom-scheme links may carry a raw route: videostudio://editor?…
                if (customScheme) {
                    val joined =
                        segments.joinToString("/") +
                            if (query.isEmpty()) "" else "?" + UrlCodec.buildQuery(query)
                    RouteCodec.decode(joined)?.let { DeepLinkResult.Navigate(it) }
                        ?: DeepLinkResult.Rejected("unknown route")
                } else {
                    DeepLinkResult.Rejected("unknown path")
                }
            }
        }
    }

    private fun projectRoute(
        segments: List<String>,
        query: Map<String, String>,
    ): DeepLinkResult {
        // /projects (list) vs /p/{id} (detail) vs /p/{id}/v/{vid}/edit
        if (segments[0] == "projects" && segments.size == 1) {
            val account =
                accountIdOrNull(query["accountId"])
                    ?: return DeepLinkResult.Rejected("projects link needs accountId")
            return DeepLinkResult.Navigate(Destination.ProjectList(account))
        }
        val project =
            projectIdOrNull(segments.getOrNull(1) ?: query["projectId"])
                ?: return DeepLinkResult.Rejected("bad project id")
        if (segments.size >= 4 && (segments[2] == "v" || segments[2] == "video")) {
            val video =
                videoIdOrNull(segments[3])
                    ?: return DeepLinkResult.Rejected("bad video id")
            val atMs = query["t"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0
            return if (segments.getOrNull(4) == "edit") {
                DeepLinkResult.Navigate(Destination.Editor(project, video, atMs))
            } else {
                DeepLinkResult.Navigate(Destination.VideoPlayer(video, atMs))
            }
        }
        val section =
            query["section"]?.uppercase()?.let {
                runCatching { ProjectSection.valueOf(it) }.getOrNull()
            } ?: ProjectSection.VIDEOS
        return DeepLinkResult.Navigate(Destination.ProjectDetail(project, section))
    }

    private fun videoRoute(
        segments: List<String>,
        query: Map<String, String>,
    ): DeepLinkResult {
        val video =
            videoIdOrNull(segments.getOrNull(1) ?: query["videoId"])
                ?: return DeepLinkResult.Rejected("bad video id")
        val atMs = query["t"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        return if (segments.getOrNull(2) == "publish") {
            DeepLinkResult.Navigate(Destination.PublishComposer(video, query["platform"]))
        } else {
            DeepLinkResult.Navigate(
                Destination.VideoPlayer(video, atMs, autoplay = query["autoplay"] != "0"),
            )
        }
    }

    private fun editorRoute(
        segments: List<String>,
        query: Map<String, String>,
    ): DeepLinkResult {
        val project =
            projectIdOrNull(segments.getOrNull(1) ?: query["projectId"])
                ?: return DeepLinkResult.Rejected("editor link needs project")
        val video =
            videoIdOrNull(segments.getOrNull(2) ?: query["videoId"])
                ?: return DeepLinkResult.Rejected("editor link needs video")
        val atMs = (query["t"] ?: query["startMs"])?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        return DeepLinkResult.Navigate(Destination.Editor(project, video, atMs))
    }

    private fun renderRoute(
        segments: List<String>,
        query: Map<String, String>,
    ): DeepLinkResult {
        val job = renderJobIdOrNull(segments.getOrNull(1) ?: query["jobId"])
        return if (job == null) {
            if (segments.size == 1) {
                DeepLinkResult.Navigate(Destination.RenderQueue())
            } else {
                DeepLinkResult.Rejected("bad render job id")
            }
        } else {
            DeepLinkResult.Navigate(Destination.RenderDetail(job))
        }
    }

    private fun authRoute(
        segments: List<String>,
        query: Map<String, String>,
    ): DeepLinkResult =
        when (segments.getOrNull(1)) {
            "callback" -> {
                val code = query["code"]
                if (code.isNullOrBlank()) {
                    DeepLinkResult.Rejected("missing auth code")
                } else {
                    DeepLinkResult.AuthCallback(code, query["state"])
                }
            }
            "reset" -> {
                val token = query["token"] ?: segments.getOrNull(2)
                if (token.isNullOrBlank()) {
                    DeepLinkResult.Rejected("missing reset token")
                } else {
                    DeepLinkResult.PasswordReset(token)
                }
            }
            else -> DeepLinkResult.Rejected("unknown auth path")
        }

    /** Canonical shareable URL for a destination (inverse of [parse]). */
    public fun build(destination: Destination): String? =
        when (destination) {
            is Destination.ProjectDetail ->
                "https://$HOST/p/${destination.projectId.value}"
            is Destination.Editor ->
                "https://$HOST/p/${destination.projectId.value}/v/${destination.videoId.value}/edit" +
                    if (destination.startMs > 0) "?t=${destination.startMs}" else ""
            is Destination.VideoPlayer ->
                "https://$HOST/v/${destination.videoId.value}" +
                    if (destination.startMs > 0) "?t=${destination.startMs}" else ""
            is Destination.RenderDetail ->
                "https://$HOST/renders/${destination.jobId.value}"
            is Destination.RenderQueue -> "https://$HOST/renders"
            is Destination.PresetGallery ->
                "https://$HOST/presets/${destination.projectId.value}" +
                    (destination.family?.let { "?family=${UrlCodec.encode(it)}" } ?: "")
            Destination.Home -> "https://$HOST/"
            Destination.NotificationsInbox -> "https://$HOST/inbox"
            else -> null
        }

    public fun inviteUrl(code: String): String = "https://$HOST/invite/$code"
}

/**
 * Applies a parsed deep link to navigation state. Auth-gated destinations go
 * through the normal sign-in redirect; invite/auth results are returned to
 * the caller as side effects instead of navigating.
 */
public sealed interface DeepLinkOutcome {
    public data class Navigated(
        public val state: NavState,
    ) : DeepLinkOutcome

    public data class NeedsSignIn(
        public val state: NavState,
        public val pending: Destination,
    ) : DeepLinkOutcome

    public data class SideEffect(
        public val result: DeepLinkResult,
        public val state: NavState,
    ) : DeepLinkOutcome

    public data class Ignored(
        public val reason: String,
        public val state: NavState,
    ) : DeepLinkOutcome
}

public fun applyDeepLink(
    state: NavState,
    rawUrl: String,
): DeepLinkOutcome =
    when (val parsed = DeepLinks.parse(rawUrl)) {
        is DeepLinkResult.Navigate ->
            when (val nav = state.navigate(parsed.destination)) {
                is NavResult.Applied -> DeepLinkOutcome.Navigated(nav.state)
                is NavResult.RedirectedToSignIn -> DeepLinkOutcome.NeedsSignIn(nav.state, nav.pending)
                is NavResult.Blocked -> DeepLinkOutcome.Ignored(nav.reason, state)
                is NavResult.ExitApp -> DeepLinkOutcome.Ignored("exit", state)
            }
        is DeepLinkResult.Rejected -> DeepLinkOutcome.Ignored(parsed.reason, state)
        else -> DeepLinkOutcome.SideEffect(parsed, state)
    }

/**
 * Android App Links verification model: the assetlinks.json content the
 * website must serve, and the intent-filter summary the manifest declares.
 * Kept as data so a test can pin them against accidental edits.
 */
public data class AppLinkConfig(
    public val packageName: String,
    public val sha256Fingerprints: List<String>,
    public val host: String = DeepLinks.HOST,
    public val pathPrefixes: List<String> =
        listOf(
            "/p/",
            "/v/",
            "/renders",
            "/invite/",
            "/auth/",
            "/presets/",
            "/inbox",
        ),
) {
    init {
        require(packageName.contains('.')) { "package name must be qualified" }
        require(sha256Fingerprints.isNotEmpty()) { "at least one signing fingerprint" }
        require(sha256Fingerprints.all { isFingerprint(it) }) { "bad fingerprint format" }
    }

    public fun assetLinksJson(): String {
        val fingerprints = sha256Fingerprints.joinToString(",") { "\"$it\"" }
        return """[{"relation":["delegate_permission/common.handle_all_urls"],""" +
            """"target":{"namespace":"android_app","package_name":"$packageName",""" +
            """"sha256_cert_fingerprints":[$fingerprints]}}]"""
    }

    public fun handlesPath(path: String): Boolean = pathPrefixes.any { prefix -> path == prefix.trimEnd('/') || path.startsWith(prefix) }

    public companion object {
        public fun isFingerprint(value: String): Boolean {
            val parts = value.split(':')
            return parts.size == 32 &&
                parts.all { part ->
                    part.length == 2 && part.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' }
                }
        }
    }
}
