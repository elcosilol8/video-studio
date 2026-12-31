package com.rotalex.videostudio.core.engine.androidapp

/**
 * Navigation model for the Android app.
 *
 * The model owns the back stack as plain data (the Navigation 3 philosophy:
 * the app owns its back stack, the UI only renders it), so every transition
 * is unit-testable without Compose. A thin adapter maps [Destination] onto
 * Nav3 `NavKey`s or Decompose configurations in the Android shell; neither
 * library leaks into this package. See docs/numero-92.md for the library
 * comparison that led to keeping the stack as data.
 */

/** Top-level tabs. Order is the order shown in the bottom bar / rail. */
public enum class Tab(
    public val route: String,
    public val label: String,
) {
    HOME("home", "Home"),
    PROJECTS("projects", "Projects"),
    RENDERS("renders", "Renders"),
    LIBRARY("library", "Library"),
    ACCOUNT("account", "Account"),
}

/** Every screen the app can show, with its arguments as typed data. */
public sealed interface Destination {
    public val route: String
    public val tab: Tab
    public val requiresAuth: Boolean get() = true

    /** Modal destinations are shown as sheets/dialogs above the stack. */
    public val isModal: Boolean get() = false

    public data object Splash : Destination {
        override val route: String = "splash"
        override val tab: Tab = Tab.HOME
        override val requiresAuth: Boolean = false
    }

    public data object Onboarding : Destination {
        override val route: String = "onboarding"
        override val tab: Tab = Tab.HOME
        override val requiresAuth: Boolean = false
    }

    public data class SignIn(
        public val returnTo: String? = null,
    ) : Destination {
        override val route: String = "sign-in"
        override val tab: Tab = Tab.ACCOUNT
        override val requiresAuth: Boolean = false
    }

    public data object Home : Destination {
        override val route: String = "home"
        override val tab: Tab = Tab.HOME
    }

    public data class ProjectList(
        public val accountId: AccountId,
        public val filter: ProjectFilter = ProjectFilter.ALL,
        public val query: String = "",
    ) : Destination {
        override val route: String = "projects"
        override val tab: Tab = Tab.PROJECTS
    }

    public data class ProjectDetail(
        public val projectId: ProjectId,
        public val section: ProjectSection = ProjectSection.VIDEOS,
    ) : Destination {
        override val route: String = "project"
        override val tab: Tab = Tab.PROJECTS
    }

    public data class Editor(
        public val projectId: ProjectId,
        public val videoId: VideoId,
        public val startMs: Long = 0,
    ) : Destination {
        override val route: String = "editor"
        override val tab: Tab = Tab.PROJECTS
    }

    public data class PresetGallery(
        public val projectId: ProjectId,
        public val family: String? = null,
    ) : Destination {
        override val route: String = "presets"
        override val tab: Tab = Tab.PROJECTS
    }

    public data class RenderQueue(
        public val highlightJobId: RenderJobId? = null,
    ) : Destination {
        override val route: String = "renders"
        override val tab: Tab = Tab.RENDERS
    }

    public data class RenderDetail(
        public val jobId: RenderJobId,
    ) : Destination {
        override val route: String = "render"
        override val tab: Tab = Tab.RENDERS
    }

    public data class VideoPlayer(
        public val videoId: VideoId,
        public val startMs: Long = 0,
        public val autoplay: Boolean = true,
    ) : Destination {
        override val route: String = "player"
        override val tab: Tab = Tab.LIBRARY
    }

    public data class AssetLibrary(
        public val accountId: AccountId,
        public val kind: AssetKindFilter = AssetKindFilter.ALL,
    ) : Destination {
        override val route: String = "library"
        override val tab: Tab = Tab.LIBRARY
    }

    public data class AssetDetail(
        public val assetId: AssetId,
    ) : Destination {
        override val route: String = "asset"
        override val tab: Tab = Tab.LIBRARY
    }

    public data object AccountHome : Destination {
        override val route: String = "account"
        override val tab: Tab = Tab.ACCOUNT
    }

    public data object Settings : Destination {
        override val route: String = "settings"
        override val tab: Tab = Tab.ACCOUNT
    }

    public data class SettingsSection(
        public val section: SettingsSectionId,
    ) : Destination {
        override val route: String = "settings-section"
        override val tab: Tab = Tab.ACCOUNT
    }

    public data object StorageManager : Destination {
        override val route: String = "storage"
        override val tab: Tab = Tab.ACCOUNT
    }

    public data object NotificationsInbox : Destination {
        override val route: String = "inbox"
        override val tab: Tab = Tab.HOME
    }

    public data class PublishComposer(
        public val videoId: VideoId,
        public val platform: String? = null,
    ) : Destination {
        override val route: String = "publish"
        override val tab: Tab = Tab.LIBRARY
    }

    public data class ShareSheet(
        public val videoId: VideoId,
    ) : Destination {
        override val route: String = "share"
        override val tab: Tab = Tab.LIBRARY
        override val isModal: Boolean = true
    }

    public data class ConfirmDialog(
        public val dialogId: String,
        public val title: String,
        public val destructive: Boolean = false,
    ) : Destination {
        override val route: String = "confirm"
        override val tab: Tab = Tab.HOME
        override val isModal: Boolean = true
    }

    public data class PermissionRationale(
        public val permission: AppPermission,
    ) : Destination {
        override val route: String = "permission"
        override val tab: Tab = Tab.HOME
        override val isModal: Boolean = true
        override val requiresAuth: Boolean = false
    }

    public data class WebView(
        public val url: String,
        public val title: String,
    ) : Destination {
        override val route: String = "web"
        override val tab: Tab = Tab.ACCOUNT
        override val requiresAuth: Boolean = false
    }
}

public enum class ProjectFilter { ALL, RECENT, FAVORITES, SHARED, ARCHIVED, TRASH }

public enum class ProjectSection { VIDEOS, ASSETS, ACTIVITY, SETTINGS }

public enum class AssetKindFilter { ALL, VIDEO, AUDIO, IMAGE, FONT, TEMPLATE }

public enum class SettingsSectionId { GENERAL, RENDER, STORAGE, NOTIFICATIONS, OFFLINE, ACCESSIBILITY, ABOUT }

public enum class AppPermission {
    NOTIFICATIONS,
    MEDIA_IMAGES,
    MEDIA_VIDEO,
    MEDIA_AUDIO,
    CAMERA,
    MICROPHONE,
    EXACT_ALARM,
}

/** Root destination of each tab, used when a tab is (re)selected. */
public fun tabRoot(
    tab: Tab,
    accountId: AccountId?,
): Destination =
    when (tab) {
        Tab.HOME -> Destination.Home
        Tab.PROJECTS -> accountId?.let { Destination.ProjectList(it) } ?: Destination.Home
        Tab.RENDERS -> Destination.RenderQueue()
        Tab.LIBRARY -> accountId?.let { Destination.AssetLibrary(it) } ?: Destination.Home
        Tab.ACCOUNT -> Destination.AccountHome
    }

/** How a navigation request should modify the stack. */
public enum class LaunchMode {
    /** Always push a new entry. */
    STANDARD,

    /** If the top entry has the same route, replace its arguments. */
    SINGLE_TOP,

    /** Pop until an entry with the same route, then replace it. */
    SINGLE_TASK,

    /** Clear the whole stack; the destination becomes the only entry. */
    CLEAR_ALL,
}

public sealed interface NavResult {
    public data class Applied(
        public val state: NavState,
    ) : NavResult

    public data class RedirectedToSignIn(
        public val state: NavState,
        public val pending: Destination,
    ) : NavResult

    public data class Blocked(
        public val reason: String,
        public val state: NavState,
    ) : NavResult

    public data class ExitApp(
        public val state: NavState,
    ) : NavResult
}

/**
 * Immutable navigation state: one stack per tab (the pattern Android users
 * expect from a bottom bar), the selected tab, and a pending destination
 * waiting for sign-in. Every operation returns a new state.
 */
public data class NavState(
    public val stacks: Map<Tab, List<Destination>>,
    public val selectedTab: Tab = Tab.HOME,
    public val pendingAfterSignIn: Destination? = null,
    public val signedIn: Boolean = false,
) {
    init {
        require(stacks.isNotEmpty()) { "at least one tab stack" }
        require(stacks.values.all { it.isNotEmpty() }) { "tab stacks are never empty" }
        require(stacks.containsKey(selectedTab)) { "selected tab has no stack" }
    }

    public val currentStack: List<Destination> get() = stacks.getValue(selectedTab)
    public val current: Destination get() = currentStack.last()
    public val canGoBack: Boolean get() = currentStack.size > 1 || selectedTab != Tab.HOME
    public val depth: Int get() = currentStack.size
    public val totalDepth: Int get() = stacks.values.sumOf { it.size }

    public fun stackFor(tab: Tab): List<Destination> = stacks[tab] ?: emptyList()

    private fun withStack(
        tab: Tab,
        stack: List<Destination>,
    ): NavState = copy(stacks = stacks + (tab to stack))

    /**
     * Navigates to [destination]. Unauthenticated navigation to a protected
     * destination redirects to sign-in and remembers where to continue.
     */
    public fun navigate(
        destination: Destination,
        mode: LaunchMode = LaunchMode.STANDARD,
    ): NavResult {
        if (destination.requiresAuth && !signedIn) {
            val signIn = Destination.SignIn(returnTo = RouteCodec.encode(destination))
            val accountStack = listOf<Destination>(Destination.AccountHome, signIn)
            val next =
                copy(
                    stacks = stacks + (Tab.ACCOUNT to accountStack),
                    selectedTab = Tab.ACCOUNT,
                    pendingAfterSignIn = destination,
                )
            return NavResult.RedirectedToSignIn(next, destination)
        }
        val tab = destination.tab
        val existing = stacks[tab] ?: listOf(tabRoot(tab, null))
        val newStack =
            when (mode) {
                LaunchMode.STANDARD -> existing + destination
                LaunchMode.SINGLE_TOP ->
                    if (existing.last().route == destination.route) {
                        existing.dropLast(1) + destination
                    } else {
                        existing + destination
                    }
                LaunchMode.SINGLE_TASK -> {
                    val index = existing.indexOfLast { it.route == destination.route }
                    if (index >= 0) existing.take(index) + destination else existing + destination
                }
                LaunchMode.CLEAR_ALL -> listOf(destination)
            }
        if (newStack.size > MAX_STACK_DEPTH) {
            return NavResult.Blocked("stack depth limit", this)
        }
        return NavResult.Applied(withStack(tab, newStack).copy(selectedTab = tab))
    }

    /** Selects a tab; reselecting the current tab pops it to its root. */
    public fun selectTab(
        tab: Tab,
        accountId: AccountId?,
    ): NavState {
        if (tab == selectedTab) {
            val root = currentStack.first()
            return withStack(tab, listOf(root))
        }
        val stacksWithTab =
            if (stacks.containsKey(tab)) {
                stacks
            } else {
                stacks + (tab to listOf(tabRoot(tab, accountId)))
            }
        return copy(stacks = stacksWithTab, selectedTab = tab)
    }

    /**
     * Back behaviour, in order: dismiss modal, pop within tab, fall back to
     * the Home tab, then exit. Mirrors predictive-back expectations.
     */
    public fun goBack(): NavResult {
        val stack = currentStack
        if (stack.size > 1) {
            return NavResult.Applied(withStack(selectedTab, stack.dropLast(1)))
        }
        if (selectedTab != Tab.HOME && stacks.containsKey(Tab.HOME)) {
            return NavResult.Applied(copy(selectedTab = Tab.HOME))
        }
        return NavResult.ExitApp(this)
    }

    /** Pops until [route] is on top (inclusive=false) or also removes it. */
    public fun popTo(
        route: String,
        inclusive: Boolean = false,
    ): NavResult {
        val stack = currentStack
        val index = stack.indexOfLast { it.route == route }
        if (index < 0) return NavResult.Blocked("route not in stack: $route", this)
        val keep = if (inclusive) index else index + 1
        if (keep <= 0) return NavResult.Blocked("cannot empty the stack", this)
        return NavResult.Applied(withStack(selectedTab, stack.take(keep)))
    }

    /** Replaces the top entry (e.g. Splash -> Home) without growing the stack. */
    public fun replaceTop(destination: Destination): NavResult {
        if (destination.requiresAuth && !signedIn) {
            return NavResult.Blocked("requires sign-in", this)
        }
        val tab = destination.tab
        val stack = stacks[tab] ?: listOf(destination)
        val replaced =
            if (tab == selectedTab) {
                stack.dropLast(1) + destination
            } else {
                stack + destination
            }
        return NavResult.Applied(withStack(tab, replaced).copy(selectedTab = tab))
    }

    /** Called after a successful sign-in: resumes the pending destination. */
    public fun onSignedIn(accountId: AccountId): NavState {
        val signed = copy(signedIn = true, pendingAfterSignIn = null)
        val pending = pendingAfterSignIn
        if (pending != null) {
            return when (val result = signed.navigate(pending, LaunchMode.SINGLE_TASK)) {
                is NavResult.Applied -> result.state
                else -> signed.copy(selectedTab = Tab.HOME)
            }
        }
        val home = signed.stacks[Tab.HOME] ?: listOf(Destination.Home)
        val projects = signed.stacks[Tab.PROJECTS] ?: listOf(Destination.ProjectList(accountId))
        val library = signed.stacks[Tab.LIBRARY] ?: listOf(Destination.AssetLibrary(accountId))
        return signed.copy(
            stacks =
                signed.stacks +
                    mapOf(
                        Tab.HOME to home,
                        Tab.PROJECTS to projects,
                        Tab.LIBRARY to library,
                    ),
            selectedTab = Tab.HOME,
        )
    }

    /** Sign-out resets every stack to a signed-out root; no account data leaks. */
    public fun onSignedOut(): NavState =
        NavState(
            stacks =
                mapOf(
                    Tab.HOME to listOf(Destination.Home),
                    Tab.ACCOUNT to listOf(Destination.AccountHome, Destination.SignIn()),
                ),
            selectedTab = Tab.ACCOUNT,
            signedIn = false,
        )

    /** True when [destination] (by route and identity args) is already on top. */
    public fun isCurrent(destination: Destination): Boolean = current == destination

    public fun containsRoute(route: String): Boolean = stacks.values.any { stack -> stack.any { it.route == route } }

    public fun findInCurrentStack(route: String): Destination? = currentStack.lastOrNull { it.route == route }

    public companion object {
        public const val MAX_STACK_DEPTH: Int = 32

        public fun initial(
            signedIn: Boolean,
            onboardingDone: Boolean,
        ): NavState {
            val first: Destination =
                when {
                    !onboardingDone -> Destination.Onboarding
                    else -> Destination.Home
                }
            return NavState(
                stacks = mapOf(Tab.HOME to listOf(first)),
                selectedTab = Tab.HOME,
                signedIn = signedIn,
            )
        }
    }
}

/**
 * Route string codec: `editor?projectId=..&videoId=..&startMs=..`.
 * Used for deep links, saved state and the sign-in return target. Decoding
 * is total: unknown routes and bad arguments return null, never throw.
 */
public object RouteCodec {
    public fun encode(destination: Destination): String {
        val params = LinkedHashMap<String, String>()
        when (destination) {
            is Destination.SignIn -> destination.returnTo?.let { params["returnTo"] = it }
            is Destination.ProjectList -> {
                params["accountId"] = destination.accountId.value
                if (destination.filter != ProjectFilter.ALL) params["filter"] = destination.filter.name
                if (destination.query.isNotEmpty()) params["query"] = destination.query
            }
            is Destination.ProjectDetail -> {
                params["projectId"] = destination.projectId.value
                if (destination.section != ProjectSection.VIDEOS) params["section"] = destination.section.name
            }
            is Destination.Editor -> {
                params["projectId"] = destination.projectId.value
                params["videoId"] = destination.videoId.value
                if (destination.startMs != 0L) params["startMs"] = destination.startMs.toString()
            }
            is Destination.PresetGallery -> {
                params["projectId"] = destination.projectId.value
                destination.family?.let { params["family"] = it }
            }
            is Destination.RenderQueue ->
                destination.highlightJobId?.let { params["highlight"] = it.value }
            is Destination.RenderDetail -> params["jobId"] = destination.jobId.value
            is Destination.VideoPlayer -> {
                params["videoId"] = destination.videoId.value
                if (destination.startMs != 0L) params["startMs"] = destination.startMs.toString()
                if (!destination.autoplay) params["autoplay"] = "0"
            }
            is Destination.AssetLibrary -> {
                params["accountId"] = destination.accountId.value
                if (destination.kind != AssetKindFilter.ALL) params["kind"] = destination.kind.name
            }
            is Destination.AssetDetail -> params["assetId"] = destination.assetId.value
            is Destination.SettingsSection -> params["section"] = destination.section.name
            is Destination.PublishComposer -> {
                params["videoId"] = destination.videoId.value
                destination.platform?.let { params["platform"] = it }
            }
            is Destination.ShareSheet -> params["videoId"] = destination.videoId.value
            is Destination.ConfirmDialog -> {
                params["dialogId"] = destination.dialogId
                params["title"] = destination.title
                if (destination.destructive) params["destructive"] = "1"
            }
            is Destination.PermissionRationale -> params["permission"] = destination.permission.name
            is Destination.WebView -> {
                params["url"] = destination.url
                params["title"] = destination.title
            }
            Destination.Splash, Destination.Onboarding, Destination.Home,
            Destination.AccountHome, Destination.Settings, Destination.StorageManager,
            Destination.NotificationsInbox,
            -> Unit
        }
        return if (params.isEmpty()) {
            destination.route
        } else {
            destination.route + "?" + UrlCodec.buildQuery(params)
        }
    }

    public fun decode(route: String): Destination? {
        val path = route.substringBefore('?').trim().trim('/')
        val params = UrlCodec.parseQuery(route.substringAfter('?', ""))

        fun project(): ProjectId? = projectIdOrNull(params["projectId"])

        fun video(): VideoId? = videoIdOrNull(params["videoId"])

        fun account(): AccountId? = accountIdOrNull(params["accountId"])
        return when (path) {
            "splash" -> Destination.Splash
            "onboarding" -> Destination.Onboarding
            "sign-in" -> Destination.SignIn(params["returnTo"])
            "home" -> Destination.Home
            "projects" ->
                account()?.let {
                    Destination.ProjectList(
                        accountId = it,
                        filter = enumOrNull<ProjectFilter>(params["filter"]) ?: ProjectFilter.ALL,
                        query = params["query"] ?: "",
                    )
                }
            "project" ->
                project()?.let {
                    Destination.ProjectDetail(
                        it,
                        enumOrNull<ProjectSection>(params["section"]) ?: ProjectSection.VIDEOS,
                    )
                }
            "editor" -> {
                val p = project()
                val v = video()
                if (p == null || v == null) {
                    null
                } else {
                    Destination.Editor(
                        p,
                        v,
                        params["startMs"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                    )
                }
            }
            "presets" -> project()?.let { Destination.PresetGallery(it, params["family"]) }
            "renders" -> Destination.RenderQueue(renderJobIdOrNull(params["highlight"]))
            "render" -> renderJobIdOrNull(params["jobId"])?.let { Destination.RenderDetail(it) }
            "player" ->
                video()?.let {
                    Destination.VideoPlayer(
                        it,
                        params["startMs"]?.toLongOrNull()?.coerceAtLeast(0) ?: 0,
                        autoplay = params["autoplay"] != "0",
                    )
                }
            "library" ->
                account()?.let {
                    Destination.AssetLibrary(
                        it,
                        enumOrNull<AssetKindFilter>(params["kind"]) ?: AssetKindFilter.ALL,
                    )
                }
            "asset" ->
                params["assetId"]
                    ?.takeIf(::isValidId)
                    ?.let { Destination.AssetDetail(AssetId(it)) }
            "account" -> Destination.AccountHome
            "settings" -> Destination.Settings
            "settings-section" ->
                enumOrNull<SettingsSectionId>(params["section"])
                    ?.let { Destination.SettingsSection(it) }
            "storage" -> Destination.StorageManager
            "inbox" -> Destination.NotificationsInbox
            "publish" -> video()?.let { Destination.PublishComposer(it, params["platform"]) }
            "share" -> video()?.let { Destination.ShareSheet(it) }
            "confirm" -> {
                val id = params["dialogId"]
                val title = params["title"]
                if (id.isNullOrBlank() || title == null) {
                    null
                } else {
                    Destination.ConfirmDialog(id, title, params["destructive"] == "1")
                }
            }
            "permission" ->
                enumOrNull<AppPermission>(params["permission"])
                    ?.let { Destination.PermissionRationale(it) }
            "web" -> {
                val url = params["url"]
                if (url.isNullOrBlank() || !(url.startsWith("https://"))) {
                    null
                } else {
                    Destination.WebView(url, params["title"] ?: "")
                }
            }
            else -> null
        }
    }

    private inline fun <reified T : Enum<T>> enumOrNull(name: String?): T? = name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() }
}

/** Serialises the whole navigation state for process-death restore. */
public object NavStateCodec {
    private const val VERSION = "1"

    public fun encode(state: NavState): String {
        val map = LinkedHashMap<String, String>()
        map["version"] = VERSION
        map["selectedTab"] = state.selectedTab.name
        map["signedIn"] = if (state.signedIn) "1" else "0"
        state.pendingAfterSignIn?.let { map["pending"] = RouteCodec.encode(it) }
        for ((tab, stack) in state.stacks) {
            map["stack.${tab.name}.size"] = stack.size.toString()
            stack.forEachIndexed { index, destination ->
                map["stack.${tab.name}.$index"] = RouteCodec.encode(destination)
            }
        }
        return LineCodec.encodeMap(map)
    }

    public fun decode(text: String): NavState? {
        val map = LineCodec.decodeMap(text) ?: return null
        if (map["version"] != VERSION) return null
        val selected =
            runCatching { Tab.valueOf(map["selectedTab"] ?: return null) }
                .getOrNull() ?: return null
        val stacks = LinkedHashMap<Tab, List<Destination>>()
        for (tab in Tab.entries) {
            val size = map["stack.${tab.name}.size"]?.toIntOrNull() ?: continue
            if (size !in 1..NavState.MAX_STACK_DEPTH) return null
            val stack = ArrayList<Destination>(size)
            for (index in 0 until size) {
                val raw = map["stack.${tab.name}.$index"] ?: return null
                stack += RouteCodec.decode(raw) ?: return null
            }
            stacks[tab] = stack
        }
        if (!stacks.containsKey(selected)) return null
        val pending = map["pending"]?.let { RouteCodec.decode(it) ?: return null }
        return NavState(
            stacks = stacks,
            selectedTab = selected,
            pendingAfterSignIn = pending,
            signedIn = map["signedIn"] == "1",
        )
    }
}

/** Breadcrumb trail derived from the current stack, for large-screen chrome. */
public data class Breadcrumb(
    public val label: String,
    public val route: String,
)

public fun breadcrumbs(state: NavState): List<Breadcrumb> =
    state.currentStack.map { destination ->
        Breadcrumb(label = destinationLabel(destination), route = destination.route)
    }

public fun destinationLabel(destination: Destination): String =
    when (destination) {
        Destination.Splash -> "Loading"
        Destination.Onboarding -> "Welcome"
        is Destination.SignIn -> "Sign in"
        Destination.Home -> "Home"
        is Destination.ProjectList -> "Projects"
        is Destination.ProjectDetail -> "Project"
        is Destination.Editor -> "Editor"
        is Destination.PresetGallery -> "Presets"
        is Destination.RenderQueue -> "Renders"
        is Destination.RenderDetail -> "Render"
        is Destination.VideoPlayer -> "Player"
        is Destination.AssetLibrary -> "Library"
        is Destination.AssetDetail -> "Asset"
        Destination.AccountHome -> "Account"
        Destination.Settings -> "Settings"
        is Destination.SettingsSection ->
            destination.section.name
                .lowercase()
                .replaceFirstChar { it.uppercase() }
        Destination.StorageManager -> "Storage"
        Destination.NotificationsInbox -> "Notifications"
        is Destination.PublishComposer -> "Publish"
        is Destination.ShareSheet -> "Share"
        is Destination.ConfirmDialog -> destination.title
        is Destination.PermissionRationale -> "Permission"
        is Destination.WebView -> destination.title.ifBlank { "Web" }
    }

/**
 * Guard that keeps the editor from being left with unsaved changes without
 * asking. The UI asks [decisionFor] before applying a back/pop request.
 */
public enum class LeaveDecision { ALLOW, ASK_DISCARD, SAVE_FIRST }

public fun leaveDecision(
    current: Destination,
    editorDirty: Boolean,
    autosaveEnabled: Boolean,
): LeaveDecision {
    if (current !is Destination.Editor || !editorDirty) return LeaveDecision.ALLOW
    return if (autosaveEnabled) LeaveDecision.SAVE_FIRST else LeaveDecision.ASK_DISCARD
}
