@file:Suppress("TooManyFunctions")

package com.rotalex.videostudio.shared
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
private const val SIDE_NAV_WIDTH_DP: Int = 200
private const val WIDE_SIDE_NAV_WIDTH_DP: Int = 240
private const val SUPPORT_PANE_WIDTH_DP: Int = 340
private const val STAGE_PANE_WEIGHT: Float = 1.15f
internal const val CONTENT_MAX_WIDTH_DP: Int = 720
internal const val PREVIEW_MAX_WIDTH_DP: Int = 400
internal const val PERCENT_FACTOR: Int = 100

internal enum class EditorSection(val label: String, val glyph: String) {
    Projects("Proyectos", "▦"),
    Accounts("Cuentas", "◎"),
    Editor("Editor", "▶"),
    Settings("Ajustes", "⚙"),
}

/** Optional knobs for [StudioEditorShell] beyond the API client. */
data class StudioEditorShellConfig(
    val initialState: StudioState = StudioState(),
    val loadOnStart: Boolean = true,
    val bundledAccounts: List<String> = listOf("estoico_diario"),
    val localThemeRoles: ((String) -> Map<String, String>)? = null,
    val serverLabel: String? = null,
    val onOpenSettings: (() -> Unit)? = null,
)

internal class EditorShellState(
    val apiClient: StudioApiClient,
    config: StudioEditorShellConfig,
    val scope: CoroutineScope,
) {
    var state by mutableStateOf(config.initialState)
    var projects by mutableStateOf<List<StudioProject>>(emptyList())
    var accounts by mutableStateOf<List<Account>>(emptyList())
    var bundled by mutableStateOf(config.bundledAccounts)
    var themeRoles by mutableStateOf<Map<String, String>>(emptyMap())
    var errorText by mutableStateOf<String?>(null)
    var noticeText by mutableStateOf<String?>(null)
    var draft by mutableStateOf("")
    var loading by mutableStateOf(false)
    var connected by mutableStateOf<Boolean?>(null)

    val autosave = AutosaveController(
        save = { proj -> apiClient.saveProject(proj) },
        scope = scope,
        onError = { errorText = it.message },
    )

    val selectedCue get() = state.project?.cues?.firstOrNull { it.beatId == state.selectedBeatId }
    val themeAccount get() = themeAccountFor(state.themeAccount ?: state.project?.account, bundled)

    fun refresh() {
        scope.launch {
            loading = true
            val accountsResult = runCatching { apiClient.listAccounts() }
            val projectsResult = runCatching { apiClient.listProjects() }
            accountsResult.onSuccess { accounts = it }
            projectsResult.onSuccess { projects = it }
            val failure = accountsResult.exceptionOrNull() ?: projectsResult.exceptionOrNull()
            connected = failure == null
            errorText = failure?.let { friendlyError(it) }
            loading = false
        }
    }

    private fun friendlyError(error: Throwable): String {
        val api = error as? StudioApiException
        return when (api?.status) {
            401 -> "Token rechazado (401). Revisá el token en Ajustes."
            409 -> "Ya existe un registro con ese id (409)."
            else -> error.message ?: "No se pudo consultar el servidor."
        }
    }

    private fun runCrud(notice: String, block: suspend () -> Unit) {
        scope.launch {
            loading = true
            runCatching { block() }
                .onSuccess {
                    noticeText = notice
                    errorText = null
                    connected = true
                }
                .onFailure { errorText = friendlyError(it) }
            loading = false
            refresh()
        }
    }

    fun createProject(name: String, account: String) {
        runCrud("Proyecto creado.") {
            val created = apiClient.createProject(StudioProjectDraft(name, account))
            projects = projects + created
            state = state.load(created)
        }
    }

    fun updateProject(project: StudioProject, name: String, account: String) {
        runCrud("Proyecto actualizado.") {
            val saved = apiClient.saveProject(project.copy(name = name, account = account))
            projects = projects.map { if (it.id == saved.id) saved else it }
        }
    }

    fun deleteProject(project: StudioProject) {
        runCrud("Proyecto eliminado.") {
            apiClient.deleteProject(project.id)
            projects = projects.filterNot { it.id == project.id }
        }
    }

    fun createAccount(form: AccountForm) {
        runCrud("Cuenta creada.") {
            val account = Account(
                id = form.id,
                label = form.label,
                seed = form.seed,
                variant = form.variant,
                voiceId = form.voiceId,
                status = form.status,
            )
            val bundle = AccountBundle(
                account = account,
                bible = StyleBible(account = form.id, name = form.label),
            )
            accounts = accounts + apiClient.createAccount(bundle).account
        }
    }

    fun updateAccount(account: Account, form: AccountForm) {
        runCrud("Cuenta actualizada.") {
            val existing = apiClient.getAccount(account.id)
                ?: error("La cuenta ya no existe en el servidor.")
            val updated = existing.account.copy(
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
            apiClient.deleteAccount(account.id)
            accounts = accounts.filterNot { it.id == account.id }
        }
    }

    fun loadProject(project: StudioProject, scope: CoroutineScope) {
        scope.launch {
            runCatching { apiClient.getProject(project.id) }
                .onSuccess { loaded -> if (loaded != null) state = state.load(loaded) }
                .onFailure { errorText = it.message }
        }
    }
}

/**
 * The canvas-first adaptive studio editor (design variant A,
 * chosen from the 2026-12 design gallery): the 9:16 stage stays
 * visible in every section and width class, with transport and
 * the timeline anchored under it — editing never scrolls the
 * preview away. One state/API wiring, laid out by available
 * width:
 *
 * - compact (< 600dp): bottom navigation bar; the Editor tab is
 *   project strip + stage + transport + timeline + selected cue.
 * - medium (600–1099dp): side navigation (200dp); stage column
 *   beside a scrollable support panel (cue, platform, band).
 * - expanded (>= 1100dp): wide side navigation (240dp), stage
 *   column, support panel always visible (340dp).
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
        holder.themeRoles = if (config.localThemeRoles != null) {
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

    var section by remember { mutableStateOf(EditorSection.Projects) }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        ShellLayout(holder, config, scope, section, maxWidth) { section = it }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    scope: CoroutineScope,
    section: EditorSection,
    maxWidth: Dp,
    onSelect: (EditorSection) -> Unit,
) {
    val compact = maxWidth < COMPACT_MAX_WIDTH_DP.dp
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = { ShellTopBar(holder, scope) },
        bottomBar = {
            if (compact) {
                NavigationBar {
                    EditorSection.entries.forEach { target ->
                        NavigationBarItem(
                            selected = section == target,
                            onClick = { onSelect(target) },
                            icon = { Text(target.glyph) },
                            label = { Text(target.label) },
                            modifier = Modifier.testTag("nav-${target.name}"),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            ConnectionBanner(holder, config)
            when {
                maxWidth >= EXPANDED_MIN_WIDTH_DP.dp ->
                    ExpandedLayout(holder, config, section, onSelect, Modifier.weight(1f))
                maxWidth >= COMPACT_MAX_WIDTH_DP.dp ->
                    MediumLayout(holder, config, section, onSelect, Modifier.weight(1f))
                else -> CompactLayout(holder, config, section, onSelect, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ConnectionBanner(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
) {
    val message = holder.errorText
    val notice = holder.noticeText
    if (message == null && notice == null) return
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(12.dp),
        ) {
            Text(
                message ?: notice.orEmpty(),
                color = if (message != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.weight(1f),
            )
            if (message != null) {
                OutlinedButton(onClick = { holder.refresh() }) { Text("Reintentar") }
                config.onOpenSettings?.let { open ->
                    Button(onClick = open) { Text("Ajustes") }
                }
            }
            TextButton(onClick = {
                holder.errorText = null
                holder.noticeText = null
            }) { Text("Cerrar") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShellTopBar(holder: EditorShellState, scope: CoroutineScope) {
    TopAppBar(
        title = {
            Column {
                Text(
                    text = holder.state.project?.name ?: "Video Studio",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("app-title"),
                )
                Text(
                    when (holder.connected) {
                        true -> "Conectado al servidor"
                        false -> "Sin conexión con el servidor"
                        null -> "Consultando el servidor…"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        actions = {
            TextButton(onClick = { holder.refresh() }) { Text("Actualizar") }
            if (holder.state.project != null) {
                TextButton(
                    onClick = { holder.state = holder.state.undo() },
                    enabled = holder.state.undoStack.isNotEmpty(),
                    modifier = Modifier.testTag("undo"),
                ) { Text("Deshacer") }
                Button(
                    onClick = {
                        scope.launch { holder.state = holder.autosave.flushNow(holder.state) }
                    },
                    enabled = holder.state.dirty,
                    modifier = Modifier.testTag("save"),
                ) { Text(if (holder.state.dirty) "Guardar" else "Guardado") }
            }
        },
    )
}

@Composable
private fun SideNav(
    current: EditorSection,
    onSelect: (EditorSection) -> Unit,
    wide: Boolean = false,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .width(if (wide) WIDE_SIDE_NAV_WIDTH_DP.dp else SIDE_NAV_WIDTH_DP.dp)
            .fillMaxHeight()
            .padding(12.dp),
    ) {
        Text(
            "Video Studio",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        EditorSection.entries.forEach { target ->
            val label = "${target.glyph}  ${target.label}"
            if (current == target) {
                FilledTonalButton(
                    onClick = { onSelect(target) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            } else {
                OutlinedButton(
                    onClick = { onSelect(target) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(label) }
            }
        }
    }
}

@Composable
internal fun SettingsSectionContent(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .widthIn(max = CONTENT_MAX_WIDTH_DP.dp),
    ) {
        Text("Ajustes", style = MaterialTheme.typography.headlineSmall)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(16.dp),
            ) {
                Text("Conexión", style = MaterialTheme.typography.titleMedium)
                Text(
                    config.serverLabel ?: "Servidor configurado en esta app",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    when (holder.connected) {
                        true -> "Estado: conectado"
                        false -> "Estado: sin conexión"
                        null -> "Estado: consultando…"
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { holder.refresh() }) { Text("Probar y actualizar") }
                    config.onOpenSettings?.let { open ->
                        OutlinedButton(onClick = open) { Text("Cambiar servidor y token") }
                    }
                }
            }
        }
        StyleSectionContent(holder, scrollable = false)
        Spacer(modifier = Modifier.height(72.dp))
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
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                SelectedCueCard(holder)
            }
        }
    } else {
        Box(modifier = modifier.fillMaxSize()) {
            when (section) {
                EditorSection.Editor -> Unit
                EditorSection.Projects -> ProjectsLibrary(holder) { onSelect(EditorSection.Editor) }
                EditorSection.Accounts -> AccountsLibrary(holder)
                EditorSection.Settings -> SettingsSectionContent(holder, config)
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
        SideNav(section, onSelect)
        VerticalDivider()
        when (section) {
            EditorSection.Editor -> TwoPaneLayout(holder, Modifier.weight(1f))
            EditorSection.Projects -> Box(modifier = Modifier.weight(1f)) {
                ProjectsLibrary(holder) { onSelect(EditorSection.Editor) }
            }
            EditorSection.Accounts -> Box(modifier = Modifier.weight(1f)) {
                AccountsLibrary(holder)
            }
            EditorSection.Settings -> Box(modifier = Modifier.weight(1f)) {
                SettingsSectionContent(holder, config)
            }
        }
    }
}

@Composable
private fun ExpandedLayout(
    holder: EditorShellState,
    config: StudioEditorShellConfig,
    section: EditorSection,
    onSelect: (EditorSection) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier) {
        SideNav(section, onSelect, wide = true)
        VerticalDivider()
        when (section) {
            EditorSection.Editor -> TwoPaneLayout(holder, Modifier.weight(1f))
            EditorSection.Projects -> Box(modifier = Modifier.weight(1f)) {
                ProjectsLibrary(holder) { onSelect(EditorSection.Editor) }
            }
            EditorSection.Accounts -> Box(modifier = Modifier.weight(1f)) {
                AccountsLibrary(holder)
            }
            EditorSection.Settings -> Box(modifier = Modifier.weight(1f)) {
                SettingsSectionContent(holder, config)
            }
        }
    }
}

@Composable
private fun TwoPaneLayout(holder: EditorShellState, modifier: Modifier = Modifier) {
    Row(modifier = modifier) {
        StageColumn(holder, Modifier.weight(STAGE_PANE_WEIGHT))
        VerticalDivider()
        SupportPanel(holder, Modifier.width(SUPPORT_PANE_WIDTH_DP.dp))
    }
}

@Composable
private fun StageColumn(holder: EditorShellState, modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier.padding(16.dp),
    ) {
        ZoomedStagePreview(
            state = holder.state,
            themeAccount = holder.themeAccount,
            themeRoles = holder.themeRoles,
            modifier = Modifier.fillMaxWidth(),
        )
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
    ZoomedStagePreview(
        state = holder.state,
        themeAccount = holder.themeAccount,
        themeRoles = holder.themeRoles,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TransportRow(holder: EditorShellState) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "Playhead frame ${holder.state.playheadFrame}",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("playhead-label"),
        )
        OutlinedButton(onClick = { holder.state = holder.state.zoomOut() }) { Text("Zoom −") }
        Text("${(holder.state.zoom * PERCENT_FACTOR).toInt()}%")
        OutlinedButton(onClick = { holder.state = holder.state.zoomIn() }) { Text("Zoom +") }
    }
}

@Composable
private fun SupportPanel(holder: EditorShellState, modifier: Modifier = Modifier) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        SelectedCueCard(holder)
        Text("Style", style = MaterialTheme.typography.titleMedium)
        StyleFields(holder)
    }
}
