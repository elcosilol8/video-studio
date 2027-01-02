@file:Suppress("TooManyFunctions")

package com.rotalex.videostudio.shared
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rotalex.videostudio.core.domain.Account
import com.rotalex.videostudio.core.domain.AccountBundle
import com.rotalex.videostudio.core.domain.StudioProject
import com.rotalex.videostudio.core.domain.StudioProjectDraft
import com.rotalex.videostudio.core.domain.StyleBible
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val COMPACT_MAX_WIDTH_DP: Int = 600
private const val EXPANDED_MIN_WIDTH_DP: Int = 1100
private const val DRAWER_WIDTH_DP: Int = 280
private const val SUPPORT_PANE_WIDTH_DP: Int = 340
private const val STAGE_PANE_WEIGHT: Float = 1.15f
internal const val CONTENT_MAX_WIDTH_DP: Int = 720
internal const val PREVIEW_MAX_WIDTH_DP: Int = 400
internal const val PERCENT_FACTOR: Int = 100
private const val HTTP_BAD_REQUEST: Int = 400
private const val HTTP_UNAUTHORIZED: Int = 401
private const val HTTP_NOT_FOUND: Int = 404
private const val HTTP_CONFLICT: Int = 409
private const val HTTP_TOO_MANY_REQUESTS: Int = 429
private const val HTTP_SERVICE_UNAVAILABLE: Int = 503

/**
 * Primary destinations. Settings is deliberately not one of
 * them: it lives in the top app bar overflow menu.
 */
internal enum class EditorSection(
    val label: String,
    val icon: ImageVector,
) {
    Projects("Proyectos", StudioIcons.Folder),
    Accounts("Cuentas", StudioIcons.Person),
    Editor("Editor", StudioIcons.PlayArrow),
}

/**
 * What the shell may show for a connection state. Clients
 * connect first: while the first load is in flight, or after
 * it failed, the whole content area is the connection
 * placeholder — never a half-empty studio. Seeded previews
 * and render tests (`loadOnStart = false`) show content.
 */
internal enum class ShellGate {
    Content,
    Connecting,
    Disconnected,
}

/** Resolves the [ShellGate] for one connection state. */
internal fun shellGate(
    connected: Boolean?,
    loadOnStart: Boolean,
): ShellGate =
    when {
        !loadOnStart -> ShellGate.Content
        connected == true -> ShellGate.Content
        connected == false -> ShellGate.Disconnected
        else -> ShellGate.Connecting
    }

/**
 * Optional knobs for [StudioEditorShell] beyond the API client.
 * The `initial*`/`openCreateProject` seeds exist for previews
 * and headless render tests; production clients leave them at
 * their defaults and load everything from the server.
 */
data class StudioEditorShellConfig(
    val initialState: StudioState = StudioState(),
    val loadOnStart: Boolean = true,
    val bundledAccounts: List<String> = listOf("estoico_diario"),
    val localThemeRoles: ((String) -> Map<String, String>)? = null,
    val serverLabel: String? = null,
    val onOpenSettings: (() -> Unit)? = null,
    val initialProjects: List<StudioProject> = emptyList(),
    val initialAccounts: List<Account> = emptyList(),
    val initialSectionName: String? = null,
    val initialShowSettings: Boolean = false,
    val openCreateProject: Boolean = false,
)

internal class EditorShellState(
    val apiClient: StudioApiClient,
    config: StudioEditorShellConfig,
    val scope: CoroutineScope,
) {
    var state by mutableStateOf(config.initialState)
    var projects by mutableStateOf(config.initialProjects)
    var accounts by mutableStateOf(config.initialAccounts)
    var bundled by mutableStateOf(config.bundledAccounts)
    var themeRoles by mutableStateOf<Map<String, String>>(emptyMap())
    var errorText by mutableStateOf<String?>(null)
    var noticeText by mutableStateOf<String?>(null)
    var draft by mutableStateOf("")
    var loading by mutableStateOf(false)
    var connected by mutableStateOf<Boolean?>(null)

    val autosave =
        AutosaveController(
            save = { proj -> apiClient.saveProject(proj) },
            scope = scope,
            onError = { noteFailure(it) },
        )

    val selectedCue get() = state.project?.cues?.firstOrNull { it.beatId == state.selectedBeatId }
    val themeAccount get() = themeAccountFor(state.themeAccount ?: state.project?.account, bundled)

    /**
     * Manual reload: a successful list probe clears any earlier
     * error, a failed one replaces the studio with the
     * connection placeholder (see [shellGate]).
     */
    fun refresh() {
        scope.launch { refreshNow() }
    }

    /**
     * Reloads accounts and projects and records whether the
     * server answered. [preservedError] is a mutation failure
     * the reload must not erase: listing can succeed right
     * after a rejected create, update or delete (for example a
     * duplicate account answering 409), and the user still has
     * to see why the change did not happen. A failed reload
     * wins over the preserved error, since it describes the
     * current connection state.
     */
    private suspend fun refreshNow(preservedError: String? = null) {
        loading = true
        try {
            val accountsResult = runCatching { apiClient.listAccounts() }
            val projectsResult = runCatching { apiClient.listProjects() }
            accountsResult.onSuccess { accounts = it }
            projectsResult.onSuccess { projects = it }
            val failure = accountsResult.exceptionOrNull() ?: projectsResult.exceptionOrNull()
            connected = failure == null
            if (failure != null) {
                noticeText = null
            }
            errorText = failure?.let { friendlyError(it) } ?: preservedError
        } finally {
            loading = false
        }
    }

    /**
     * Spanish, status-specific message for a failed call. Only
     * transport failures blame the connection; an answered
     * request says what the server decided, so a validation or
     * conflict error never reads as a connectivity problem.
     * Local [IllegalStateException] messages are already
     * user-facing copy (for example a record deleted elsewhere).
     */
    private fun friendlyError(error: Throwable): String {
        val api = error as? StudioApiException
        return when (api?.status) {
            HTTP_BAD_REQUEST -> "El servidor rechazó los datos. Revisá los valores e intentá de nuevo."
            HTTP_UNAUTHORIZED -> "Token rechazado. Revisá el token en Ajustes."
            HTTP_NOT_FOUND -> "Ese registro ya no existe en el servidor."
            HTTP_CONFLICT -> "Ya existe un registro con ese identificador."
            HTTP_TOO_MANY_REQUESTS -> "Demasiadas solicitudes. Esperá un momento e intentá de nuevo."
            HTTP_SERVICE_UNAVAILABLE -> "El servidor no está disponible por ahora. Intentá de nuevo en un momento."
            null ->
                (error as? IllegalStateException)?.message?.takeIf { it.isNotBlank() }
                    ?: "No se pudo consultar el servidor. Revisá la conexión en Ajustes."
            else -> "El servidor respondió ${api?.status}. Intentá de nuevo."
        }
    }

    /**
     * Records a failed call outside the list probe (mutation,
     * autosave, project load). An unauthorized answer flips the
     * shell to the disconnected placeholder immediately, where
     * retry and server/token settings are the actions, instead
     * of leaving a stale studio behind a banner.
     */
    private fun noteFailure(error: Throwable) {
        noticeText = null
        errorText = friendlyError(error)
        if ((error as? StudioApiException)?.status == HTTP_UNAUTHORIZED) {
            connected = false
        }
    }

    /**
     * Runs one create, update or delete, then reloads the
     * libraries from the server. The mutation outcome survives
     * that reload: success shows [notice], failure keeps its
     * message even when listing works again.
     */
    private fun runCrud(
        notice: String,
        block: suspend () -> Unit,
    ) {
        scope.launch {
            loading = true
            val result = runCatching { block() }
            result.onSuccess {
                noticeText = notice
                errorText = null
                connected = true
            }
            val preservedError =
                result.exceptionOrNull()?.let { failure ->
                    noteFailure(failure)
                    friendlyError(failure)
                }
            refreshNow(preservedError)
        }
    }

    fun createProject(
        name: String,
        account: String,
    ) {
        runCrud("Proyecto creado.") {
            val created = apiClient.createProject(StudioProjectDraft(name, account))
            projects = projects + created
            state = state.load(created)
        }
    }

    fun updateProject(
        project: StudioProject,
        name: String,
        account: String,
    ) {
        runCrud("Proyecto actualizado.") {
            val saved = apiClient.saveProject(project.copy(name = name, account = account))
            projects = projects.map { if (it.id == saved.id) saved else it }
        }
    }

    fun deleteProject(project: StudioProject) {
        runCrud("Proyecto eliminado.") {
            if (!apiClient.deleteProject(project.id)) {
                error("El proyecto ya no existe en el servidor.")
            }
            projects = projects.filterNot { it.id == project.id }
        }
    }

    fun createAccount(form: AccountForm) {
        runCrud("Cuenta creada.") {
            val account =
                Account(
                    id = form.id,
                    label = form.label,
                    seed = form.seed,
                    variant = form.variant,
                    voiceId = form.voiceId,
                    status = form.status,
                )
            val bundle =
                AccountBundle(
                    account = account,
                    bible = StyleBible(account = form.id, name = form.label),
                )
            accounts = accounts + apiClient.createAccount(bundle).account
        }
    }

    fun updateAccount(
        account: Account,
        form: AccountForm,
    ) {
        runCrud("Cuenta actualizada.") {
            val existing =
                apiClient.getAccount(account.id)
                    ?: error("La cuenta ya no existe en el servidor.")
            val updated =
                existing.account.copy(
                    label = form.label,
                    seed = form.seed,
                    variant = form.variant,
                    voiceId = form.voiceId,
                    status = form.status,
                )
            val saved = apiClient.updateAccount(existing.copy(account = updated)).account
            accounts = accounts.map { if (it.id == saved.id) saved else it }
        }
    }

    fun deleteAccount(account: Account) {
        runCrud("Cuenta eliminada.") {
            if (!apiClient.deleteAccount(account.id)) {
                error("La cuenta ya no existe en el servidor.")
            }
            accounts = accounts.filterNot { it.id == account.id }
        }
    }

    /**
     * Opens [project] from the server. A project deleted
     * elsewhere answers 404: say so and reload the library
     * instead of silently keeping the previous project open.
     */
    fun loadProject(
        project: StudioProject,
        scope: CoroutineScope,
    ) {
        scope.launch {
            val result = runCatching { apiClient.getProject(project.id) }
            val failure = result.exceptionOrNull()
            val loaded = result.getOrNull()
            when {
                failure != null -> {
                    noteFailure(failure)
                }

                loaded != null -> {
                    state = state.load(loaded)
                }

                else -> {
                    val message = "El proyecto ya no existe en el servidor."
                    noticeText = null
                    errorText = message
                    refreshNow(preservedError = message)
                }
            }
        }
    }
}

/**
 * The canvas-first adaptive studio editor: the 9:16 stage stays
 * visible in the Editor destination at every width class, with
 * transport and the timeline anchored under it — editing never
 * scrolls the preview away. One state/API wiring, laid out by
 * available width with genuine Material 3 navigation:
 *
 * - compact (< 600dp): [NavigationBar]; the Editor destination
 *   is project strip + stage + transport + timeline + cue.
 * - medium (600–1099dp): [NavigationRail]; stage column beside
 *   a scrollable support panel (cue, platform, band).
 * - expanded (>= 1100dp): [PermanentNavigationDrawer], stage
 *   column, support panel always visible (340dp).
 *
 * Settings is not a destination: the top app bar overflow menu
 * (MoreVert) opens it, with back navigation returning here.
 *
 * Theme roles come from the API by default; desktop passes
 * [StudioEditorShellConfig.localThemeRoles] to resolve them from
 * bundled token packs instead (shared cannot depend on the
 * JVM-only engine loader).
 */
@Composable
fun StudioEditorShell(
    apiClient: StudioApiClient,
    modifier: Modifier = Modifier,
    config: StudioEditorShellConfig = StudioEditorShellConfig(),
) {
    val scope = rememberCoroutineScope()
    val holder = remember(apiClient, config) { EditorShellState(apiClient, config, scope) }

    LaunchedEffect(holder.state) {
        holder.autosave.submit(holder.state)
    }
    LaunchedEffect(apiClient, config.loadOnStart) {
        if (config.loadOnStart) holder.refresh()
        if (config.localThemeRoles == null) {
            runCatching { apiClient.listThemeAccounts() }
                .onSuccess { if (it.isNotEmpty()) holder.bundled = it }
        }
    }
    val themeAccount = holder.themeAccount
    LaunchedEffect(apiClient, themeAccount) {
        holder.themeRoles =
            if (config.localThemeRoles != null) {
                config.localThemeRoles(themeAccount)
            } else {
                runCatching { apiClient.themeTokens(themeAccount) }
                    .getOrNull()
                    ?.let { paletteRolesFromTokens(it) }
                    .orEmpty()
            }
    }
    LaunchedEffect(holder.state.selectedBeatId, holder.state.project) {
        holder.draft = holder.selectedCue?.onText.orEmpty()
    }

    var section by remember {
        mutableStateOf(
            EditorSection.entries.firstOrNull { it.name == config.initialSectionName }
                ?: EditorSection.Projects,
        )
    }
    var showSettings by remember { mutableStateOf(config.initialShowSettings) }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        ShellLayout(
            holder = holder,
            config = config,
            scope = scope,
            section = section,
            showSettings = showSettings,
            maxWidth = maxWidth,
            onSelect = { section = it },
            onShowSettings = { showSettings = it },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
private fun ShellLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    scope: CoroutineScope,
    section: EditorSection,
    showSettings: Boolean,
    maxWidth: Dp,
    onSelect: (EditorSection) -> Unit,
    onShowSettings: (Boolean) -> Unit,
) {
    val compact = maxWidth < COMPACT_MAX_WIDTH_DP.dp
    val gate = shellGate(holder.connected, config.loadOnStart)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            ShellTopBar(
                holder = holder,
                scope = scope,
                showSettings = showSettings,
                onBack = { onShowSettings(false) },
                onOpenSettings = { onShowSettings(true) },
            )
        },
        bottomBar = {
            if (compact && !showSettings && gate == ShellGate.Content) {
                CompactNavigationBar(section = section, onSelect = onSelect)
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
        ) {
            if (gate == ShellGate.Content) {
                ConnectionBanner(holder)
            }
            when {
                gate != ShellGate.Content -> {
                    ConnectionPlaceholder(holder, config, gate, Modifier.weight(1f))
                }

                showSettings -> {
                    SettingsSectionContent(holder, config, Modifier.weight(1f))
                }

                maxWidth >= EXPANDED_MIN_WIDTH_DP.dp -> {
                    ExpandedLayout(holder, config, section, onSelect, Modifier.weight(1f))
                }

                maxWidth >= COMPACT_MAX_WIDTH_DP.dp -> {
                    MediumLayout(holder, config, section, onSelect, Modifier.weight(1f))
                }

                else -> {
                    CompactLayout(holder, config, section, onSelect, Modifier.weight(1f))
                }
            }
        }
    }
}

/** Compact widths: the Material 3 navigation bar over the primary destinations. */
@Composable
private fun CompactNavigationBar(
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
) {
    NavigationBar {
        EditorSection.entries.forEach { target ->
            NavigationBarItem(
                selected = section == target,
                onClick = { onSelect(target) },
                icon = {
                    Icon(
                        imageVector = target.icon,
                        contentDescription = target.label,
                    )
                },
                label = { Text(target.label) },
                modifier = Modifier.testTag("nav-${target.name}"),
            )
        }
    }
}

/**
 * Full connection placeholder: the only content while
 * connecting or disconnected, with retry as the primary
 * action and manual server/token settings as secondary.
 * The top app bar stays; navigation and studio content do
 * not show until the server answers.
 */
@Composable
private fun ConnectionPlaceholder(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    gate: ShellGate,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        if (gate == ShellGate.Connecting) {
            CircularProgressIndicator()
        } else {
            Icon(
                StudioIcons.Link,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp),
            )
        }
        Text(
            if (gate == ShellGate.Connecting) "Conectando…" else "Sin conexión",
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            holder.errorText
                ?: config.serverLabel
                ?: "Consultando el servidor…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
        )
        if (gate == ShellGate.Disconnected) {
            ConnectionPlaceholderActions(
                onRetry = { holder.refresh() },
                onOpenSettings = config.onOpenSettings,
            )
        }
    }
}

/**
 * Connection feedback as a Material banner surface: error
 * container for failures, secondary container for notices,
 * with retry and dismiss as the only actions. Settings stays
 * reachable from the top app bar overflow, never from here.
 */
@Composable
private fun ConnectionBanner(holder: EditorShellState) {
    val message = holder.errorText
    val notice = holder.noticeText
    if (message == null && notice == null) return
    Surface(
        color =
            if (message != null) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.secondaryContainer
            },
        contentColor =
            if (message != null) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSecondaryContainer
            },
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        ) {
            Text(
                message ?: notice.orEmpty(),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (message != null) {
                TextButton(onClick = { holder.refresh() }) { Text("Reintentar") }
            }
            IconButton(onClick = {
                holder.errorText = null
                holder.noticeText = null
            }) {
                Icon(StudioIcons.Close, contentDescription = "Cerrar aviso")
            }
        }
    }
}

/**
 * The one top app bar — the only toolbar in the app: project
 * identity ("Video Studio" on every destination; the
 * navigation item already says where you are), save only
 * while dirty, and everything else
 * (refresh, settings) inside the MoreVert overflow menu. No
 * server link, URL or status line sits on top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongParameterList")
@Composable
private fun ShellTopBar(
    holder: EditorShellState,
    scope: CoroutineScope,
    showSettings: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    TopAppBar(
        title = {
            Text(
                text = "Video Studio",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("app-title"),
            )
        },
        navigationIcon = {
            if (showSettings) {
                IconButton(onClick = onBack) {
                    Icon(StudioIcons.ArrowBack, contentDescription = "Volver")
                }
            }
        },
        actions = {
            if (!showSettings && holder.state.project != null && holder.state.dirty) {
                SaveButton(holder, scope)
            }
            if (!showSettings) {
                ShellOverflowMenu(holder, onOpenSettings)
            }
        },
    )
}

/** Save action, visible only while the project is dirty. */
@Composable
private fun SaveButton(
    holder: EditorShellState,
    scope: CoroutineScope,
) {
    FilledTonalButton(
        onClick = {
            scope.launch { holder.state = holder.autosave.flushNow(holder.state) }
        },
        modifier = Modifier.testTag("save"),
    ) {
        Icon(
            StudioIcons.Check,
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize),
        )
        Spacer(modifier = Modifier.size(ButtonDefaults.IconSpacing))
        Text("Guardar")
    }
}

/** MoreVert overflow: settings and refresh, nothing else. */
@Composable
private fun ShellOverflowMenu(
    holder: EditorShellState,
    onOpenSettings: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier = Modifier.testTag("overflow-menu"),
        ) {
            Icon(StudioIcons.MoreVert, contentDescription = "Más opciones")
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
        ) {
            DropdownMenuItem(
                text = { Text("Ajustes") },
                leadingIcon = {
                    Icon(StudioIcons.Settings, contentDescription = null)
                },
                onClick = {
                    menuExpanded = false
                    onOpenSettings()
                },
                modifier = Modifier.testTag("menu-settings"),
            )
            DropdownMenuItem(
                text = { Text("Actualizar") },
                leadingIcon = {
                    Icon(StudioIcons.Refresh, contentDescription = null)
                },
                onClick = {
                    menuExpanded = false
                    holder.refresh()
                },
            )
        }
    }
}

/** Medium widths: the Material navigation rail. */
@Composable
private fun StudioNavigationRail(
    current: EditorSection,
    onSelect: (EditorSection) -> Unit,
) {
    NavigationRail {
        Spacer(modifier = Modifier.height(12.dp))
        EditorSection.entries.forEach { target ->
            NavigationRailItem(
                selected = current == target,
                onClick = { onSelect(target) },
                icon = { Icon(target.icon, contentDescription = target.label) },
                label = { Text(target.label) },
                modifier = Modifier.testTag("nav-${target.name}"),
            )
        }
    }
}

/** Connection identity and actions as Material list items. */
@Composable
private fun SettingsConnectionItems(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
) {
    Text(
        "Conexión",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
    ListItem(
        headlineContent = {
            Text(config.serverLabel ?: "Servidor configurado en esta app")
        },
        supportingContent = {
            Text(
                when (holder.connected) {
                    true -> "Conectado"
                    false -> "Sin conexión"
                    null -> "Consultando…"
                },
            )
        },
        leadingContent = {
            Icon(StudioIcons.Link, contentDescription = null)
        },
    )
    ListItem(
        headlineContent = { Text("Probar y actualizar") },
        leadingContent = {
            Icon(StudioIcons.Refresh, contentDescription = null)
        },
        modifier = Modifier.clickable(role = Role.Button) { holder.refresh() },
    )
    config.onOpenSettings?.let { open ->
        ListItem(
            headlineContent = { Text("Cambiar servidor y token") },
            supportingContent = { Text("Dirección del servidor y token de acceso") },
            leadingContent = {
                Icon(StudioIcons.Settings, contentDescription = null)
            },
            modifier = Modifier.clickable(role = Role.Button) { open() },
        )
    }
}

/**
 * Settings destination, reached only from the top app bar
 * overflow menu: connection identity and actions as Material
 * list items, then the style fields.
 */
@Composable
internal fun SettingsSectionContent(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp)
                .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        SettingsConnectionItems(holder, config)
        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
        Text(
            "Estilo",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        StyleFields(holder, modifier = Modifier.padding(horizontal = 16.dp))
        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun CompactLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (section == EditorSection.Editor) {
        // Canvas-first on compact: the stage is measured in a
        // bounded slot above the scroll region, never inside it
        // (infinite-height measure crashes scrollable subtrees).
        Column(modifier = modifier.fillMaxSize()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                ProjectStrip(holder)
                StageOnly(holder)
                TransportRow(holder)
                StudioTimeline(
                    state = holder.state,
                    onStateChange = { holder.state = it },
                    modifier = Modifier.fillMaxWidth().testTag("timeline"),
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp),
            ) {
                SelectedCueCard(holder)
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            when (section) {
                EditorSection.Editor -> {
                    Unit
                }

                EditorSection.Projects -> {
                    ProjectsLibrary(
                        holder,
                        openCreateOnStart = config.openCreateProject,
                    ) { onSelect(EditorSection.Editor) }
                }

                EditorSection.Accounts -> {
                    AccountsLibrary(holder)
                }
            }
        }
    }
}

@Composable
private fun MediumLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier) {
        StudioNavigationRail(section, onSelect)
        SectionContent(holder, config, section, onSelect, Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExpandedLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    PermanentNavigationDrawer(
        modifier = modifier,
        drawerContent = {
            PermanentDrawerSheet(modifier = Modifier.width(DRAWER_WIDTH_DP.dp)) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    "Video Studio",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 8.dp),
                )
                EditorSection.entries.forEach { target ->
                    NavigationDrawerItem(
                        label = { Text(target.label) },
                        selected = section == target,
                        onClick = { onSelect(target) },
                        icon = { Icon(target.icon, contentDescription = target.label) },
                        modifier =
                            Modifier
                                .padding(horizontal = 12.dp)
                                .testTag("nav-${target.name}"),
                    )
                }
            }
        },
    ) {
        SectionContent(holder, config, section, onSelect, Modifier.fillMaxSize())
    }
}

@Composable
private fun SectionContent(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        when (section) {
            EditorSection.Editor -> {
                TwoPaneLayout(holder, Modifier.fillMaxSize())
            }

            EditorSection.Projects -> {
                ProjectsLibrary(
                    holder,
                    openCreateOnStart = config.openCreateProject,
                ) { onSelect(EditorSection.Editor) }
            }

            EditorSection.Accounts -> {
                AccountsLibrary(holder)
            }
        }
    }
}

@Composable
private fun TwoPaneLayout(
    holder: EditorShellState,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier) {
        StageColumn(holder, Modifier.weight(STAGE_PANE_WEIGHT))
        VerticalDivider()
        SupportPanel(holder, Modifier.width(SUPPORT_PANE_WIDTH_DP.dp))
    }
}

@Composable
private fun StageColumn(
    holder: EditorShellState,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.padding(16.dp),
    ) {
        ProjectStrip(holder)
        StageSurface(holder)
        TransportRow(holder)
        StudioTimeline(
            state = holder.state,
            onStateChange = { holder.state = it },
            modifier = Modifier.fillMaxWidth().testTag("timeline"),
        )
    }
}

@Composable
private fun StageOnly(holder: EditorShellState) {
    StageSurface(holder)
}

/** The 9:16 stage framed by a tonal Material surface. */
@Composable
private fun StageSurface(holder: EditorShellState) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        ZoomedStagePreview(
            state = holder.state,
            themeAccount = holder.themeAccount,
            themeRoles = holder.themeRoles,
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
        )
    }
}

/** Playhead position and zoom as Material icon actions. */
@Composable
private fun TransportRow(holder: EditorShellState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(
            StudioIcons.PlayArrow,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            "Fotograma ${holder.state.playheadFrame}",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f).testTag("playhead-label"),
        )
        FilledTonalIconButton(onClick = { holder.state = holder.state.zoomOut() }) {
            Icon(StudioIcons.Remove, contentDescription = "Alejar")
        }
        Text(
            "${(holder.state.zoom * PERCENT_FACTOR).toInt()}%",
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.width(48.dp),
        )
        FilledTonalIconButton(onClick = { holder.state = holder.state.zoomIn() }) {
            Icon(StudioIcons.Add, contentDescription = "Acercar")
        }
    }
}

@Composable
private fun SupportPanel(
    holder: EditorShellState,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            modifier
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
    ) {
        SelectedCueCard(holder)
        Text("Estilo", style = MaterialTheme.typography.titleMedium)
        StyleFields(holder)
    }
}
